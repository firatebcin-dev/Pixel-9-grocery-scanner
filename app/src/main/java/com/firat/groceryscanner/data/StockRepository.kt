package com.firat.groceryscanner.data

import android.content.Context
import com.firat.groceryscanner.model.LocationRule
import com.firat.groceryscanner.model.StockItem
import kotlinx.serialization.json.Json
import org.json.JSONObject
import java.time.Instant
import java.time.LocalDate

/**
 * M1 repository: stock + rules, grouped by location for the main screen.
 *
 * Source of truth is Supabase once configured (see SupabaseClient.kt).
 * Until Supabase credentials are supplied, it reads the bundled migration
 * file data/migration/stock-and-rules.json — the real stock and rules
 * exported from the browser prototype on 2026-12-07 — so the app still
 * opens to Firat's real stock. No reseeding, no demo data.
 *
 * M2: items scanned in the app are saved on-device by [LocalScanStore]
 * (the offline queue) and merged into the active list here, so a scan
 * shows in Stock immediately — with or without Wi-Fi, with or without
 * a live backend.
 */
class StockRepository(
    private val context: Context,
    private val backend: SupabaseBackend? = null,
    private val localScanStore: LocalScanStore? = null,
) {
    private val json = Json { ignoreUnknownKeys = true }

    data class StockSnapshot(
        val activeItems: List<StockItem>,
        val finishedItems: List<StockItem>,
        val rules: List<LocationRule>,
    )

    suspend fun load(): StockSnapshot {
        val live = backend?.takeIf { SupabaseConfig.isConfigured }
        val base = if (live != null) {
            StockSnapshot(
                activeItems = live.fetchActiveStock(),
                finishedItems = emptyList(),
                rules = live.fetchRules(),
            )
        } else {
            loadFromMigration()
        }
        // M2: scanned items saved on-device join the active list.
        val scanned = localScanStore?.load().orEmpty()
        return if (scanned.isEmpty()) base else base.copy(
            activeItems = base.activeItems + scanned,
        )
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

    /**
     * M2 — where a scanned product belongs.
     * Priority: a product rule for this exact name, then a category
     * rule whose keywords match the product category, then a category
     * default. Mirrors the 7 migrated rules (dairy → Fridge, frozen →
     * Freezer, tinned/pasta/rice → Pantry, bread → Counter, fruit/veg →
     * Fridge, meat/fish → Fridge, drinks → Fridge).
     */
    fun resolveLocation(
        productName: String,
        category: String?,
        rules: List<LocationRule>,
    ): String {
        rules.firstOrNull {
            it.matchType == "product" &&
                it.matchValue.equals(productName, ignoreCase = true)
        }?.let { return it.location }
        rules.firstOrNull {
            it.matchType == "category" && categoryMatches(it.matchValue, category)
        }?.let { return it.location }
        val c = (category ?: "").lowercase()
        return when {
            "frozen" in c -> "Freezer"
            "bread" in c || "bakery" in c -> "Counter"
            "milk" in c || "dairy" in c || "cheese" in c || "yoghurt" in c ||
                "yogurt" in c || "butter" in c || "cream" in c -> "Fridge"
            "fruit" in c || "vegetable" in c || "salad" in c || "fresh" in c -> "Fridge"
            "meat" in c || "fish" in c || "chicken" in c -> "Fridge"
            "drink" in c || "juice" in c || "soda" in c -> "Fridge"
            else -> "Pantry"
        }
    }

    private fun categoryMatches(ruleKeywords: String, category: String?): Boolean {
        if (category == null) return false
        val haystack = category.lowercase()
        return ruleKeywords.lowercase().split(" ").any { it.isNotBlank() && it in haystack }
    }

    /**
     * M2/M3 — save a scanned product to stock.
     *
     * Location comes from [resolveLocation]. Expiry: a real date
     * ([realExpiryDate] — read by ML Kit OCR in M3, or spoken by
     * Firat in the voice fallback) is saved as-is with
     * expiryEstimated=false. With no real date, expiry is the v9
     * auto-estimate ([ExpiryEstimator] — rule first, then category
     * default, including the 180-day drinks fix), always flagged
     * ESTIMATED. The item is persisted on-device via
     * [LocalScanStore] and merged into Stock on the next [load].
     * Quantity is 1; scanning the same barcode again after the
     * analyser cooldown saves another item (a second carton).
     */
    fun addScannedItem(
        info: OpenFoodFactsClient.ProductInfo,
        barcode: String,
        rules: List<LocationRule>,
        existingItems: List<StockItem>,
        realExpiryDate: LocalDate? = null,
    ): StockItem {
        val (expiryDate, expiryEstimated) = if (realExpiryDate != null) {
            realExpiryDate.toString() to false
        } else {
            val estimated = ExpiryEstimator.estimate(info.category, info.name, rules)
            estimated?.first?.toString() to true
        }
        val item = StockItem(
            id = (existingItems.maxOfOrNull { it.id } ?: 0L) + 1,
            name = info.name,
            brand = info.brand,
            barcode = barcode,
            category = info.category,
            quantity = 1.0,
            expiryDate = expiryDate,
            expiryEstimated = expiryEstimated,
            location = resolveLocation(info.name, info.category, rules),
            dateAdded = Instant.now().toString(),
            pricePence = null,
            status = "active",
        )
        localScanStore?.add(item)
        return item
    }
}
