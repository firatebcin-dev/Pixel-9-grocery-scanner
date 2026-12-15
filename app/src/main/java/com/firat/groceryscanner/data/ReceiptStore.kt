package com.firat.groceryscanner.data

import android.content.Context
import com.firat.groceryscanner.model.Receipt
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json

/**
 * Receipt reading v1 (2026-12-15) — on-device store for saved
 * receipts, following the [LocalScanStore] pattern: a JSON list in
 * SharedPreferences. Read-and-store only for now; matching lines
 * to stock and spend analytics come later, and will read from here.
 */
class ReceiptStore(context: Context) {
    private val prefs = context.getSharedPreferences("receipts", Context.MODE_PRIVATE)
    private val json = Json { ignoreUnknownKeys = true }

    /** Newest first. */
    fun load(): List<Receipt> {
        val raw = prefs.getString(KEY_RECEIPTS, null) ?: return emptyList()
        return try {
            json.decodeFromString(ListSerializer(Receipt.serializer()), raw)
                .sortedByDescending { it.id }
        } catch (e: Exception) {
            emptyList()
        }
    }

    fun add(receipt: Receipt) {
        save(load().filterNot { it.id == receipt.id } + receipt)
        // A receipt that exists again is no longer deleted.
        val deleted = loadDeletedIds().toMutableSet()
        if (deleted.remove(receipt.id)) {
            prefs.edit()
                .putStringSet(KEY_DELETED, deleted.map { it.toString() }.toSet())
                .apply()
        }
    }

    /** 0.7.0 sync: replace a receipt with a newer server copy. */
    fun replace(receipt: Receipt) {
        save(load().map { if (it.id == receipt.id) receipt else it })
    }

    fun remove(id: Long) {
        save(load().filterNot { it.id == id })
        // Remember the deletion so sync can soft-delete the server
        // row (deleted_at) and pull does not resurrect it.
        val deleted = loadDeletedIds().toMutableSet()
        deleted += id
        prefs.edit()
            .putStringSet(KEY_DELETED, deleted.map { it.toString() }.toSet())
            .apply()
    }

    /**
     * 0.8.1 fresh start: Firat asked to clear everything from
     * before 2026-12-15, receipts included, so dashboard spend
     * starts from that day. Receipts dated before [cutoff]
     * (yyyy-MM-dd) are removed locally and their ids recorded
     * in the deleted set, so sync keeps the server tombstone
     * and pull cannot resurrect them. The receipt date decides;
     * when it is missing, the saved-at date is used, and when
     * both are missing the receipt is kept (unknown is not old).
     * Returns the purged ids.
     */
    fun purgeBefore(cutoff: String): Set<Long> {
        val all = load()
        val old = all.filter { receipt ->
            val day = receipt.date?.take(10)
                ?: receipt.savedAt?.take(10)
            day != null && day < cutoff
        }
        if (old.isEmpty()) return emptySet()
        val oldIds = old.map { it.id }.toSet()
        save(all.filterNot { it.id in oldIds })
        val deleted = loadDeletedIds().toMutableSet()
        deleted += oldIds
        prefs.edit()
            .putStringSet(KEY_DELETED, deleted.map { it.toString() }.toSet())
            .apply()
        return oldIds
    }

    fun loadDeletedIds(): Set<Long> {
        return prefs.getStringSet(KEY_DELETED, emptySet())?.mapNotNull { it.toLongOrNull() }
            ?.toSet() ?: emptySet()
    }

    private fun save(receipts: List<Receipt>) {
        prefs.edit()
            .putString(
                KEY_RECEIPTS,
                json.encodeToString(ListSerializer(Receipt.serializer()), receipts),
            )
            .apply()
    }

    companion object {
        private const val KEY_RECEIPTS = "receipts_json"
        private const val KEY_DELETED = "deleted_receipt_ids"
    }
}
