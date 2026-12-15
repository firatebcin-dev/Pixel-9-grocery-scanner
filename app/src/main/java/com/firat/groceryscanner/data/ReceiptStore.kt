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
        save(load() + receipt)
    }

    fun remove(id: Long) {
        save(load().filterNot { it.id == id })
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
    }
}
