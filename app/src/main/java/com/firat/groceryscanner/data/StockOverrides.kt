package com.firat.groceryscanner.data

import android.content.Context
import com.firat.groceryscanner.model.StockEvent
import com.firat.groceryscanner.model.StockItem
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json

/**
 * M4 — on-device overrides for stock the user edits.
 *
 * Why this exists: the bundled stock comes from
 * `assets/stock-and-rules.json`, a read-only file baked into the
 * APK. It can never be rewritten on the phone, and until Supabase
 * is connected (M5 scope, not M4) there is no backend to write to
 * either. So edits do not rewrite the source — they are stored here,
 * in SharedPreferences, and [StockRepository.load] applies them on
 * top of whatever the source returned:
 * - an edited item replaces its original by id,
 * - a deleted / used-up item's id is recorded, and the original is
 *   dropped from the active list (and moved to finished),
 * - usage events (used all / used part / corrected / edited) are
 *   appended here, newest last.
 *
 * Scanned items live in [LocalScanStore] instead; an edit to a
 * scanned item is written back there by the repository, and also
 * recorded here so the edit survives even if the scan store is
 * rebuilt. The override is the single source of truth for "what
 * did Firat change", which is also what a future Supabase sync
 * would upload.
 */
class StockOverrides(context: Context) {
    private val prefs = context.getSharedPreferences("stock_overrides", Context.MODE_PRIVATE)
    private val json = Json { ignoreUnknownKeys = true }

    /** Edited copies, keyed by item id. */
    fun loadEdited(): Map<Long, StockItem> {
        val raw = prefs.getString(KEY_EDITED, null) ?: return emptyMap()
        return try {
            json.decodeFromString(ListSerializer(StockItem.serializer()), raw)
                .associateBy { it.id }
        } catch (e: Exception) {
            emptyMap()
        }
    }

    fun saveEdited(item: StockItem) {
        val all = loadEdited().toMutableMap()
        all[item.id] = item
        persistEdited(all.values.toList())
    }

    fun removeEdited(id: Long) {
        val all = loadEdited().toMutableMap()
        if (all.remove(id) == null) return
        persistEdited(all.values.toList())
    }

    private fun persistEdited(items: List<StockItem>) {
        prefs.edit()
            .putString(
                KEY_EDITED,
                json.encodeToString(ListSerializer(StockItem.serializer()), items),
            )
            .apply()
    }

    /** Ids Firat deleted or used up entirely (dropped from active). */
    fun loadFinishedIds(): Set<Long> {
        return prefs.getStringSet(KEY_FINISHED, emptySet())?.mapNotNull { it.toLongOrNull() }
            ?.toSet() ?: emptySet()
    }

    fun markFinished(id: Long) {
        val ids = loadFinishedIds().toMutableSet()
        ids += id
        prefs.edit().putStringSet(KEY_FINISHED, ids.map { it.toString() }.toSet()).apply()
    }

    /**
     * 0.7.0 sync: full copies of items used up / deleted, so sync
     * can push them as finished (or soft-deleted) even when the
     * item was a scanned item that no longer exists anywhere else
     * on the phone. Keyed by item id, newest copy wins.
     */
    fun loadFinishedItems(): Map<Long, StockItem> {
        val raw = prefs.getString(KEY_FINISHED_ITEMS, null) ?: return emptyMap()
        return try {
            json.decodeFromString(ListSerializer(StockItem.serializer()), raw)
                .associateBy { it.id }
        } catch (e: Exception) {
            emptyMap()
        }
    }

    fun saveFinishedItem(item: StockItem, deleted: Boolean) {
        val all = loadFinishedItems().toMutableMap()
        all[item.id] = item.copy(status = "finished", quantity = 0.0)
        prefs.edit()
            .putString(
                KEY_FINISHED_ITEMS,
                json.encodeToString(ListSerializer(StockItem.serializer()), all.values.toList()),
            )
            .apply()
        val deletedIds = loadDeletedIds().toMutableSet()
        if (deleted) deletedIds += item.id else deletedIds -= item.id
        prefs.edit().putStringSet(KEY_DELETED, deletedIds.map { it.toString() }.toSet()).apply()
    }

    /** Ids deleted outright (sync pushes deleted_at), vs used up. */
    fun loadDeletedIds(): Set<Long> {
        return prefs.getStringSet(KEY_DELETED, emptySet())?.mapNotNull { it.toLongOrNull() }
            ?.toSet() ?: emptySet()
    }

    fun unmarkFinished(id: Long) {
        val ids = loadFinishedIds().toMutableSet()
        if (!ids.remove(id)) return
        prefs.edit().putStringSet(KEY_FINISHED, ids.map { it.toString() }.toSet()).apply()
    }

    // ---- 0.8.1 fresh-start purge --------------------------------------
    // Firat asked to clear everything in stock before 2026-12-15 and
    // the dashboard food-wastage history with it. The purge drops the
    // local copies but keeps the ids in the deleted set, so sync
    // pushes/keeps tombstones and nothing resurrects.

    /** Drop finished tombstone copies for [ids] (deleted ids are kept). */
    fun removeFinishedItems(ids: Set<Long>) {
        if (ids.isEmpty()) return
        val all = loadFinishedItems().toMutableMap()
        if (ids.none { all.remove(it) != null }) return
        prefs.edit()
            .putString(
                KEY_FINISHED_ITEMS,
                json.encodeToString(ListSerializer(StockItem.serializer()), all.values.toList()),
            )
            .apply()
    }

    /** Drop edited copies for [ids]. */
    fun removeEditedItems(ids: Set<Long>) {
        if (ids.isEmpty()) return
        val all = loadEdited().toMutableMap()
        if (ids.none { all.remove(it) != null }) return
        persistEdited(all.values.toList())
    }

    /** Forget finished markers for [ids] (the items themselves are gone). */
    fun clearFinishedIds(ids: Set<Long>) {
        if (ids.isEmpty()) return
        val current = loadFinishedIds().toMutableSet()
        if (!current.removeAll(ids)) return
        prefs.edit().putStringSet(KEY_FINISHED, current.map { it.toString() }.toSet()).apply()
    }

    /** Remember [ids] as deleted outright, so sync keeps tombstones. */
    fun addDeletedIds(ids: Set<Long>) {
        if (ids.isEmpty()) return
        val current = loadDeletedIds().toMutableSet()
        if (!current.addAll(ids)) return
        prefs.edit().putStringSet(KEY_DELETED, current.map { it.toString() }.toSet()).apply()
    }

    /** Replace the whole event log (fresh-start purge of old events). */
    fun replaceEvents(events: List<StockEvent>) {
        prefs.edit()
            .putString(
                KEY_EVENTS,
                json.encodeToString(ListSerializer(StockEvent.serializer()), events),
            )
            .apply()
    }

    /** Usage / edit / correction events, oldest first. */
    fun loadEvents(): List<StockEvent> {
        val raw = prefs.getString(KEY_EVENTS, null) ?: return emptyList()
        return try {
            json.decodeFromString(ListSerializer(StockEvent.serializer()), raw)
        } catch (e: Exception) {
            emptyList()
        }
    }

    fun addEvent(event: StockEvent) {
        val all = loadEvents() + event
        prefs.edit()
            .putString(
                KEY_EVENTS,
                json.encodeToString(ListSerializer(StockEvent.serializer()), all),
            )
            .apply()
    }

    companion object {
        private const val KEY_EDITED = "edited_items_json"
        private const val KEY_FINISHED = "finished_ids"
        private const val KEY_EVENTS = "stock_events_json"
        private const val KEY_FINISHED_ITEMS = "finished_items_json"
        private const val KEY_DELETED = "deleted_ids"
    }
}
