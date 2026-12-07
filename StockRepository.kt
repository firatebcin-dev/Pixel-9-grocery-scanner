package com.firat.groceryscanner.data

import android.content.Context
import com.firat.groceryscanner.model.LocationRule
import com.firat.groceryscanner.model.StockItem
import kotlinx.serialization.json.Json
import org.json.JSONObject

/**
 * M1 repository: stock + rules, grouped by location for the main screen.
 *
 * Source of truth is Supabase once configured (see SupabaseClient.kt).
 * Until Supabase credentials are supplied, it reads the bundled migration
 * file data/migration/stock-and-rules.json — the real stock and rules
 * exported from the browser prototype on 2026-12-07 — so the app still
 * opens to Firat's real stock. No reseeding, no demo data.
 */
class StockRepository(
    private val context: Context,
    private val backend: SupabaseBackend? = null,
) {
    private val json = Json { ignoreUnknownKeys = true }

    data class StockSnapshot(
        val activeItems: List<StockItem>,
        val finishedItems: List<StockItem>,
        val rules: List<LocationRule>,
    )

    suspend fun load(): StockSnapshot {
        val live = backend?.takeIf { SupabaseConfig.isConfigured }
        if (live != null) {
            return StockSnapshot(
                activeItems = live.fetchActiveStock(),
                finishedItems = emptyList(),
                rules = live.fetchRules(),
            )
        }
        return loadFromMigration()
    }

    /** Reads the bundled migration export (assets copy of data/migration/). */
    fun loadFromMigration(): StockSnapshot {
        val text = context.assets.open("stock-and-rules.json")
            .bufferedReader().use { it.readText() }
        val root = JSONObject(text)
        val items = root.getJSONArray("items")
        val active = mutableListOf<StockItem>()
        val finished = mutableListOf<StockItem>()
        for (i in 0 until items.length()) {
            val o = items.getJSONObject(i)
            val item = StockItem(
                id = o.getLong("id"),
                name = o.getString("name"),
                brand = o.optString("brand").takeIf { it.isNotEmpty() },
                barcode = o.optString("barcode").takeIf { it.isNotEmpty() },
                category = o.optString("category").takeIf { it.isNotEmpty() },
                quantity = o.optDouble("quantity", 1.0),
                expiryDate = o.optString("expiryDate").takeIf { it.isNotEmpty() && it != "null" },
                expiryEstimated = o.optBoolean("expiryEstimated", false),
                location = o.getString("location"),
                dateAdded = o.getString("createdAt"),
                pricePence = if (o.isNull("pricePence")) null else o.optInt("pricePence"),
                status = o.optString("status", "active"),
            )
            if (item.status == "active") active += item else finished += item
        }
        val rulesJson = root.getJSONArray("rules")
        val rules = (0 until rulesJson.length()).map { i ->
            val o = rulesJson.getJSONObject(i)
            LocationRule(
                id = o.getLong("id"),
                matchType = o.getString("matchType"),
                matchValue = o.getString("matchValue"),
                location = o.getString("location"),
                shelfLifeDays = if (o.isNull("shelfLifeDays")) null else o.optInt("shelfLifeDays"),
            )
        }
        return StockSnapshot(active, finished, rules)
    }

    /** Groups active stock by location, in Fridge / Freezer / Pantry / Counter order. */
    fun groupByLocation(items: List<StockItem>): Map<String, List<StockItem>> {
        val order = listOf("Fridge", "Freezer", "Pantry", "Counter")
        return items.groupBy { it.location }
            .toSortedMap(compareBy { order.indexOf(it).takeIf { idx -> idx >= 0 } ?: 99 })
    }
}
