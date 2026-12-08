package com.firat.groceryscanner.data

import android.content.Context
import com.firat.groceryscanner.model.StockItem
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json

/**
 * M2 — on-device store for scanned items.
 *
 * This is the offline queue from the scope: scans made without Wi-Fi
 * (or without a live Supabase backend — none exists yet, see M1) are
 * saved on the phone and merged into Stock by [StockRepository.load].
 * Nothing here touches the bundled migration snapshot; scanned items
 * are kept separately and only ever appended, never reseeding it.
 *
 * When the Supabase backend is connected, the same items are the ones
 * to sync up — the save path is deliberately the single place a
 * future sync step would read from.
 */
class LocalScanStore(context: Context) {
    private val prefs = context.getSharedPreferences("local_scans", Context.MODE_PRIVATE)
    private val json = Json { ignoreUnknownKeys = true }

    fun load(): List<StockItem> {
        val raw = prefs.getString(KEY_ITEMS, null) ?: return emptyList()
        return try {
            json.decodeFromString(ListSerializer(StockItem.serializer()), raw)
        } catch (e: Exception) {
            emptyList()
        }
    }

    fun add(item: StockItem) {
        val items = load() + item
        prefs.edit()
            .putString(KEY_ITEMS, json.encodeToString(ListSerializer(StockItem.serializer()), items))
            .apply()
    }

    companion object {
        private const val KEY_ITEMS = "scanned_items_json"
    }
}
