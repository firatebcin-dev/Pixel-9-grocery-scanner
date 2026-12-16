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
    private val localScanStore: LocalScanStore? = null,
    private val overrides: StockOverrides? = null,
    private val history: ScanHistory? = null,
) {
    private val json = Json { ignoreUnknownKeys = true }

    /**
     * 0.7.0 sync hook: invoked after every local stock change
     * (scan save, edit, use-up, delete, correction). MainActivity
     * wires it to SupabaseSync.requestSync(); null / not signed in
     * means purely local behaviour, exactly as before.
     */
    var onLocalChange: (() -> Unit)? = null

    data class StockSnapshot(
        val activeItems: List<StockItem>,
        val finishedItems: List<StockItem>,
        val rules: List<LocationRule>,
    )

    suspend fun load(): StockSnapshot {
        // Local stores are always the immediate source of truth.
        // Supabase sync (0.7.0) merges server rows into those same
        // local stores in the background, so load() never blocks
        // on the network and an empty server can never blank stock.
        val base = loadFromMigration()
        // M2: scanned items saved on-device join the active list.
        val scanned = localScanStore?.load().orEmpty()
        val merged = if (scanned.isEmpty()) base else base.copy(
            activeItems = base.activeItems + scanned,
        )
        // M4: apply Firat's edits on top. The bundled migration file
        // is read-only, so edits live in StockOverrides and are
        // applied here on every load — edited items replace their
        // original by id, finished ids move to the finished list.
        val edited = overrides?.loadEdited().orEmpty()
        val finishedIds = overrides?.loadFinishedIds().orEmpty()
        val tombstones = overrides?.loadFinishedItems().orEmpty()
        val combined = if (
            edited.isEmpty() && finishedIds.isEmpty() && tombstones.isEmpty()
        ) {
            merged
        } else {
            val active = merged.activeItems.mapNotNull { item ->
                when {
                    item.id in finishedIds -> null
                    else -> edited[item.id] ?: item
                }
            }
            val finishedById = linkedMapOf<Long, StockItem>()
            merged.finishedItems.forEach { finishedById[it.id] = edited[it.id] ?: it }
            merged.activeItems.filter { it.id in finishedIds }.forEach {
                finishedById[it.id] =
                    (edited[it.id] ?: it).copy(status = "finished", quantity = 0.0)
            }
            // Tombstones last: they are the newest copy of a used-up /
            // deleted item (including scanned items gone from elsewhere).
            tombstones.values.forEach { finishedById[it.id] = it }
            val activeIds = active.map { it.id }.toSet()
            val finished = finishedById.values.filterNot { it.id in activeIds }
            merged.copy(activeItems = active, finishedItems = finished)
        }
        // 0.8.1 fresh start (Firat, 2026-12-15): nothing that was
        // in stock before 2026-12-15 shows any more — not in
        // active stock, not in finished history, and therefore
        // not in the dashboard food-wastage section. That covers
        // the bundled migration items (all added 2026-12-07),
        // which otherwise reappear on every load. Items added
        // on/after the cutoff are untouched, so finished items
        // and wastage accumulate normally from 2026-12-15 on.
        return combined.copy(
            activeItems = combined.activeItems.filterNot { isBeforeFreshStart(it) },
            finishedItems = combined.finishedItems.filterNot { isBeforeFreshStart(it) },
        )
    }

    /**
     * 0.8.1 fresh-start purge: physically clear pre-2026-12-15
     * stock from the on-device stores (scanned items, edited
     * copies, finished tombstones, finished markers, old events),
     * recording every purged id in the deleted set so sync keeps
     * the server tombstones and nothing resurrects on later
     * syncs or reinstalls. Idempotent and date-bounded: it only
     * ever removes items/events dated before [FRESH_START_DATE],
     * so running it on every app start / sync is safe and items
     * added from 2026-12-15 onwards are never touched.
     * Returns the purged stock ids.
     */
    fun purgePreFreshStart(): Set<Long> {
        val candidates = loadFromMigration().let { it.activeItems + it.finishedItems } +
            localScanStore?.load().orEmpty() +
            overrides?.loadEdited()?.values.orEmpty() +
            overrides?.loadFinishedItems()?.values.orEmpty()
        val oldIds = candidates
            .filter { isBeforeFreshStart(it) }
            .map { it.id }
            .toSet()
        if (oldIds.isNotEmpty()) {
            localScanStore?.removeIds(oldIds)
            overrides?.removeEditedItems(oldIds)
            overrides?.removeFinishedItems(oldIds)
            overrides?.clearFinishedIds(oldIds)
            overrides?.addDeletedIds(oldIds)
        }
        val events = overrides?.loadEvents().orEmpty()
        val keptEvents = events.filterNot { it.createdAt.take(10) < FRESH_START_DATE }
        if (keptEvents.size != events.size) overrides?.replaceEvents(keptEvents)
        return oldIds
    }

    /** True when [item] was added before the 2026-12-15 fresh start. */
    fun isBeforeFreshStart(item: StockItem): Boolean =
        item.dateAdded.take(10) < FRESH_START_DATE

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
        // Tie-break on the location name: without it every location
        // outside [order] compares equal (all rank 99) and the sorted
        // map merges them into one group under the first such name —
        // e.g. Bathroom sink items showing under Baby wardrobe.
        return items.groupBy { it.location }
            .toSortedMap(
                compareBy<String> { order.indexOf(it).takeIf { idx -> idx >= 0 } ?: 99 }
                    .thenBy { it }
            )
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
     * ([realExpiryDate] — read by ML Kit OCR) is saved as-is with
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
        onLocalChange?.invoke()
        return item
    }

    // ---- M4: editing, use-up, corrections ---------------------------------
    //
    // All three write through the same two places: the scanned-item
    // store (when the item was scanned in the app) and the overrides
    // store (which is how edits to bundled migration items persist,
    // and the record a future Supabase sync would upload). Every
    // change also logs a StockEvent, so "what happened to the milk"
    // is answerable from the event log, not from memory.

    /** Save an edited item (quantity / expiry / location / name). */
    fun updateItem(item: StockItem): StockItem {
        localScanStore?.replace(item)
        overrides?.saveEdited(item)
        overrides?.unmarkFinished(item.id)
        onLocalChange?.invoke()
        return item
    }

    /**
     * Use up part or all of an item. [remainingQuantity] is what is
     * LEFT (0.0 = used all). Returns the updated item, or null when
     * it is finished and leaves the active list. The caller speaks
     * the confirmation; the event log records the detail.
     */
    fun useUpItem(item: StockItem, remainingQuantity: Double, detail: String): StockItem? {
        return if (remainingQuantity <= 0.0) {
            localScanStore?.remove(item.id)
            overrides?.markFinished(item.id)
            overrides?.removeEdited(item.id)
            overrides?.saveFinishedItem(item, deleted = false)
            recordEvent("used_all", item.name, detail)
            onLocalChange?.invoke()
            null
        } else {
            val updated = item.copy(quantity = remainingQuantity)
            localScanStore?.replace(updated)
            overrides?.saveEdited(updated)
            recordEvent("used_partial", item.name, detail)
            onLocalChange?.invoke()
            updated
        }
    }

    /** Delete an item from active stock (kept in finished as history). */
    fun deleteItem(item: StockItem) {
        localScanStore?.remove(item.id)
        overrides?.markFinished(item.id)
        overrides?.removeEdited(item.id)
        overrides?.saveFinishedItem(item, deleted = true)
        recordEvent("corrected", item.name, "removed from stock")
        onLocalChange?.invoke()
    }

    /**
     * Correct a scanned product's name / brand. The correction is
     * remembered per barcode in [ScanHistory], so the next scan of
     * the same barcode comes back right, and the stock row itself
     * is updated too. Items with no barcode can still be renamed;
     * only the per-barcode memory is skipped.
     */
    fun correctProduct(item: StockItem, name: String, brand: String?): StockItem {
        item.barcode?.let { history?.correct(it, name, brand) }
        val updated = item.copy(name = name, brand = brand)
        localScanStore?.replace(updated)
        overrides?.saveEdited(updated)
        recordEvent("corrected", item.name, "renamed to $name")
        onLocalChange?.invoke()
        return updated
    }

    // ---- 0.7.0 sync-facing helpers ---------------------------------------
    // SupabaseSync reads local state via load()/loadEvents() and
    // merges server rows back through these, so all local-store
    // knowledge stays in the repository.

    /** Ids deleted outright locally (sync pushes deleted_at). */
    fun deletedItemIds(): Set<Long> = overrides?.loadDeletedIds().orEmpty()

    /** Every remembered barcode correction, for sync push. */
    fun barcodeCorrections(): Map<String, OpenFoodFactsClient.ProductInfo> =
        history?.allEntries().orEmpty()

    /**
     * Merge a server stock row that is missing locally (e.g. after
     * a reinstall). Finished rows are stored as tombstones so they
     * stay out of the active list but remain as history.
     */
    fun restoreServerItem(item: StockItem) {
        if (item.status == "finished") {
            overrides?.markFinished(item.id)
            overrides?.saveFinishedItem(item, deleted = false)
        } else {
            localScanStore?.add(item)
            overrides?.unmarkFinished(item.id)
        }
    }

    /** Apply a newer server copy over the local one. */
    fun applyServerItem(item: StockItem) {
        if (item.status == "finished") {
            localScanStore?.remove(item.id)
            overrides?.markFinished(item.id)
            overrides?.removeEdited(item.id)
            overrides?.saveFinishedItem(item, deleted = false)
        } else {
            localScanStore?.replace(item)
            overrides?.saveEdited(item)
            overrides?.unmarkFinished(item.id)
        }
    }

    /** Server row was soft-deleted: mirror that locally. */
    fun applyServerDeletion(item: StockItem) {
        localScanStore?.remove(item.id)
        overrides?.markFinished(item.id)
        overrides?.removeEdited(item.id)
        overrides?.saveFinishedItem(item, deleted = true)
    }

    /**
     * Usage / edit / correction events, oldest first. Events
     * before the 2026-12-15 fresh start are excluded (and are
     * physically purged by [purgePreFreshStart]), so dashboard
     * usage / recent activity start from that day.
     */
    fun loadEvents(): List<com.firat.groceryscanner.model.StockEvent> =
        overrides?.loadEvents().orEmpty()
            .filterNot { it.createdAt.take(10) < FRESH_START_DATE }

    private fun recordEvent(kind: String, itemName: String, detail: String?) {
        val events = overrides?.loadEvents().orEmpty()
        overrides?.addEvent(
            com.firat.groceryscanner.model.StockEvent(
                id = (events.maxOfOrNull { it.id } ?: 0L) + 1,
                kind = kind,
                itemName = itemName,
                detail = detail,
                createdAt = Instant.now().toString(),
            ),
        )
    }

    companion object {
        /**
         * 0.8.1 fresh start: Firat asked on 2026-12-15 to clear
         * the food-wastage history and get rid of anything that
         * was in stock before that day. Stock, finished items,
         * events and receipts dated before this day are purged /
         * hidden; everything from this day onwards behaves
         * exactly as before.
         */
        const val FRESH_START_DATE = "2026-12-15"
    }
}
