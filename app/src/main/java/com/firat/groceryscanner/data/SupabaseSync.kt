package com.firat.groceryscanner.data

import android.content.Context
import com.firat.groceryscanner.BuildConfig
import com.firat.groceryscanner.model.LocationRule
import com.firat.groceryscanner.model.Receipt
import com.firat.groceryscanner.model.ReceiptLine
import com.firat.groceryscanner.model.StockEvent
import com.firat.groceryscanner.model.StockItem
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.time.Instant
import java.time.OffsetDateTime
import java.util.concurrent.TimeUnit

/**
 * Supabase live sync — 0.7.0 (M5, unparked by Firat 2026-12-15).
 *
 * Config comes from BuildConfig, injected at build time from the
 * SUPABASE_URL / SUPABASE_ANON_KEY environment variables (GitHub
 * Actions secrets). No keys live in this repo. When either value
 * is empty the app behaves exactly as before: fully offline,
 * local stores only.
 *
 * Transport choice: the Supabase Auth + PostgREST REST APIs over
 * the OkHttp client the app already ships, rather than adding
 * supabase-kt auth/postgrest modules. The endpoints used here
 * (password grant, refresh grant, table upsert/select/delete)
 * are stable, and this keeps the new-dependency / compile risk
 * at zero. Row Level Security is authenticated-only, so every
 * table request carries the signed-in user's access token; the
 * anon/publishable key alone can read nothing.
 *
 * Session: access + refresh tokens are kept in private
 * SharedPreferences and refreshed when close to expiry, so
 * sign-in survives app restarts. Signing out clears them.
 *
 * Merge policy (deliberately simple, documented):
 * - Pull first, then push, on Sync now / app start / local change.
 * - Server rows missing locally are added (reinstall restores
 *   stock and receipts). Locally deleted receipts/items are not
 *   resurrected: their ids are remembered as tombstones.
 * - Existing rows are overwritten from the server only when the
 *   server updated_at is newer than the last successful sync —
 *   i.e. someone (Muse cleaning data, another device) changed
 *   them since this phone last synced. On the very first sync
 *   nothing existing is overwritten; local data pushes up.
 * - Push upserts by client_id (the local id as a string).
 *   Receipt lines are replaced only when their raw text/prices
 *   actually differ from the server copy, so Muse's cleaned_*
 *   fields on unchanged receipts are never wiped by a sync.
 * - Cleaned receipt data flows back (0.7.1): pull merges
 *   cleaned_name/brand/category, pack_size and confidence into
 *   existing local receipts by line_no, even when the raw lines
 *   are unchanged. A line's cleaned fields are only applied
 *   when the server raw_text still matches the local raw text,
 *   so a local raw edit is never overwritten or mislabelled
 *   with cleaning done against the old text.
 * - Deleted stock/receipts push deleted_at (soft delete);
 *   used-up stock pushes status='finished'.
 * - Server deletions flow back (0.7.2): a stock/receipt row
 *   soft-deleted on the server since the last sync is removed
 *   locally on pull and its id remembered as a tombstone, so
 *   the push that follows cannot resurrect it. Pull also
 *   records every server-deleted id it sees and hands them to
 *   push, which re-pushes those ids as tombstones even when
 *   the timing guard above kept the local copy this round
 *   (e.g. first sync) — push never clears a server deleted_at.
 * - Any failure leaves local data untouched and is reported in
 *   the sync status line; scanning/editing never blocks on sync.
 */
object SupabaseConfig {
    val URL: String = BuildConfig.SUPABASE_URL.trim().trimEnd('/')
    val ANON_KEY: String = BuildConfig.SUPABASE_ANON_KEY.trim()

    val isConfigured: Boolean
        get() = URL.startsWith("https://") && ANON_KEY.isNotEmpty()
}

data class SyncState(
    val configured: Boolean = SupabaseConfig.isConfigured,
    val signedInEmail: String? = null,
    val busy: Boolean = false,
    val status: String = when {
        !SupabaseConfig.isConfigured -> "Sync not configured in this build."
        else -> "Not signed in."
    },
)

class SupabaseSync(
    context: Context,
    private val repository: StockRepository,
    private val receiptStore: ReceiptStore,
) {
    private val prefs = context.getSharedPreferences("supabase_sync", Context.MODE_PRIVATE)
    private val http = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(30, TimeUnit.SECONDS)
        .build()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val mutex = Mutex()
    private var pendingSync = false

    private val _state = MutableStateFlow(
        SyncState(
            signedInEmail = prefs.getString(KEY_EMAIL, null),
            status = when {
                !SupabaseConfig.isConfigured -> "Sync not configured in this build."
                prefs.getString(KEY_EMAIL, null) != null ->
                    "Signed in as ${prefs.getString(KEY_EMAIL, null)}."
                else -> "Not signed in."
            },
        ),
    )
    val state: StateFlow<SyncState> = _state

    /** Called after a sync that may have merged server rows in. */
    var onMerged: (() -> Unit)? = null

    val isSignedIn: Boolean
        get() = prefs.getString(KEY_REFRESH_TOKEN, null) != null

    // ---- Public entry points -------------------------------------------

    fun signIn(email: String, password: String) {
        if (!SupabaseConfig.isConfigured) return
        scope.launch {
            setBusy("Signing in…")
            try {
                val body = JSONObject()
                    .put("email", email.trim())
                    .put("password", password)
                val response = authRequest("token?grant_type=password", body)
                saveSession(response)
                _state.value = _state.value.copy(
                    signedInEmail = prefs.getString(KEY_EMAIL, null),
                    status = "Signed in. Syncing…",
                )
                syncLocked()
            } catch (e: Exception) {
                _state.value = _state.value.copy(
                    busy = false,
                    status = "Sign-in failed: ${friendly(e)}",
                )
            }
        }
    }

    fun signOut() {
        scope.launch {
            try {
                val token = prefs.getString(KEY_ACCESS_TOKEN, null)
                if (token != null && SupabaseConfig.isConfigured) {
                    val request = Request.Builder()
                        .url("${SupabaseConfig.URL}/auth/v1/logout")
                        .header("apikey", SupabaseConfig.ANON_KEY)
                        .header("Authorization", "Bearer $token")
                        .post("{}".toRequestBody(JSON_MEDIA))
                        .build()
                    http.newCall(request).execute().use { /* best effort */ }
                }
            } catch (e: Exception) {
                // Local sign-out below still applies.
            }
            prefs.edit()
                .remove(KEY_ACCESS_TOKEN)
                .remove(KEY_REFRESH_TOKEN)
                .remove(KEY_EMAIL)
                .remove(KEY_EXPIRES_AT)
                .apply()
            _state.value = _state.value.copy(
                signedInEmail = null,
                busy = false,
                status = "Signed out. Local data stays on this phone.",
            )
        }
    }

    /** Sync now button / app start. No-op unless configured + signed in. */
    fun syncNow() = requestSync()

    /**
     * Fire-and-forget sync after a local change. Coalesces bursts
     * (e.g. several scans) into at most one extra run.
     */
    fun requestSync() {
        if (!SupabaseConfig.isConfigured || !isSignedIn) return
        scope.launch {
            if (mutex.isLocked) {
                pendingSync = true
                return@launch
            }
            syncLocked()
        }
    }

    // ---- Sync core ------------------------------------------------------

    private suspend fun syncLocked() {
        mutex.withLock {
            do {
                pendingSync = false
                setBusy("Syncing…")
                val startedAt = Instant.now()
                try {
                    val token = ensureAccessToken()
                    // 0.8.1 fresh start: clear pre-2026-12-15
                    // stock/receipts/events from the local stores
                    // first (ids stay in the deleted sets), so
                    // neither pull nor push can resurrect them.
                    repository.purgePreFreshStart()
                    receiptStore.purgeBefore(StockRepository.FRESH_START_DATE)
                    // Pull strictly before push: server deletions
                    // land locally (and as tombstones) first, so
                    // push cannot resurrect them.
                    val pullResult = pull(token)
                    push(token, pullResult)
                    val changed = pullResult.changed
                    prefs.edit().putString(KEY_LAST_SYNC, startedAt.toString()).apply()
                    _state.value = _state.value.copy(
                        busy = false,
                        status = "Synced ${timeNow()} — stock and receipts are in Supabase.",
                    )
                    if (changed) withContext(Dispatchers.Main) { onMerged?.invoke() }
                } catch (e: Exception) {
                    _state.value = _state.value.copy(
                        busy = false,
                        status = "Sync failed (local data safe): ${friendly(e)}",
                    )
                }
            } while (pendingSync)
        }
    }

    /**
     * Outcome of a pull: whether local stores changed, plus every
     * server-deleted stock/receipt id seen, so the following push
     * can re-push them as tombstones instead of resurrecting them.
     */
    private data class PullResult(
        val changed: Boolean,
        val serverDeletedStockIds: Set<Long>,
        val serverDeletedReceiptIds: Set<Long>,
    )

    private suspend fun pull(token: String): PullResult {
        var changed = false
        val serverDeletedStockIds = mutableSetOf<Long>()
        val serverDeletedReceiptIds = mutableSetOf<Long>()
        val lastSync = parseInstant(prefs.getString(KEY_LAST_SYNC, null))
        val snapshot = repository.load()
        val localStock = (snapshot.activeItems + snapshot.finishedItems)
            .associateBy { it.id }

        val stockRows = getArray(token, "stock_items?select=*")
        for (i in 0 until stockRows.length()) {
            val row = stockRows.getJSONObject(i)
            val deleted = !row.isNull("deleted_at")
            // Record the deletion even if the row itself does not
            // parse into a StockItem, so push cannot resurrect it.
            if (deleted) {
                row.optString("client_id").toLongOrNull()
                    ?.let { serverDeletedStockIds += it }
            }
            val item = stockItemFromRow(row) ?: continue
            val serverUpdated = parseInstant(row.optString("updated_at"))
            val local = localStock[item.id]
            // 0.8.1 fresh start: a pre-2026-12-15 server row is
            // never restored/applied, even if it is still live
            // server-side. Its id joins the server-deleted set
            // and any local copy is mirrored as deleted, so the
            // purge + push keep it gone for good.
            if (repository.isBeforeFreshStart(item)) {
                serverDeletedStockIds += item.id
                if (local != null) {
                    repository.applyServerDeletion(item)
                    changed = true
                }
                continue
            }
            when {
                local == null && !deleted -> {
                    repository.restoreServerItem(item)
                    changed = true
                }
                local != null && lastSync != null &&
                    serverUpdated != null && serverUpdated.isAfter(lastSync) -> {
                    if (deleted) repository.applyServerDeletion(item)
                    else repository.applyServerItem(item)
                    changed = true
                }
            }
        }

        val deletedReceiptIds = receiptStore.loadDeletedIds()
        val localReceipts = receiptStore.load().associateBy { it.id }
        val lineRows = getArray(
            token,
            "receipt_lines?select=receipt_id,line_no,raw_text,price_pence," +
                "cleaned_name,cleaned_brand,cleaned_category,pack_size,confidence" +
                "&order=line_no.asc",
        )
        val linesByReceiptUuid = mutableMapOf<String, MutableList<ReceiptLine>>()
        for (i in 0 until lineRows.length()) {
            val row = lineRows.getJSONObject(i)
            val uuid = row.optString("receipt_id")
            linesByReceiptUuid.getOrPut(uuid) { mutableListOf() } += ReceiptLine(
                text = row.optString("raw_text"),
                pricePence = if (row.isNull("price_pence")) null else row.optInt("price_pence"),
                cleanedName = row.optNullableString("cleaned_name"),
                cleanedBrand = row.optNullableString("cleaned_brand"),
                cleanedCategory = row.optNullableString("cleaned_category"),
                packSize = row.optNullableString("pack_size"),
                confidence = row.optNullableDouble("confidence"),
            )
        }
        val receiptRows = getArray(token, "receipts?select=*")
        for (i in 0 until receiptRows.length()) {
            val row = receiptRows.getJSONObject(i)
            val clientId = row.optString("client_id").toLongOrNull() ?: continue
            // 0.8.1 fresh start: a receipt dated before
            // 2026-12-15 is treated exactly like a server
            // deletion — never restored, local copy removed,
            // id kept as a tombstone for push.
            val receiptDay = row.optString("receipt_date").takeIf { it.isNotEmpty() }?.take(10)
                ?: row.optString("saved_at").takeIf { it.isNotEmpty() }?.take(10)
            if (receiptDay != null && receiptDay < StockRepository.FRESH_START_DATE) {
                serverDeletedReceiptIds += clientId
                if (clientId in localReceipts) changed = true
                receiptStore.remove(clientId)
                continue
            }
            if (!row.isNull("deleted_at")) {
                serverDeletedReceiptIds += clientId
                // Mirror stock deletion: a receipt soft-deleted on
                // the server since the last sync is removed from
                // the local store. ReceiptStore.remove also records
                // the id in the local deleted set, so the push
                // below re-sends the tombstone rather than
                // resurrecting the receipt with deleted_at=null.
                val serverUpdated = parseInstant(row.optString("updated_at"))
                if (lastSync != null && serverUpdated != null &&
                    serverUpdated.isAfter(lastSync)
                ) {
                    if (clientId in localReceipts) changed = true
                    receiptStore.remove(clientId)
                }
                continue
            }
            if (clientId in deletedReceiptIds) continue
            val receipt = Receipt(
                id = clientId,
                store = row.optString("store").takeIf { it.isNotEmpty() },
                date = row.optString("receipt_date").takeIf { it.isNotEmpty() },
                totalPence = if (row.isNull("total_pence")) null else row.optInt("total_pence"),
                lines = linesByReceiptUuid[row.optString("id")].orEmpty(),
                rawText = row.optString("raw_text").takeIf { it.isNotEmpty() },
                savedAt = row.optString("saved_at").takeIf { it.isNotEmpty() },
            )
            val local = localReceipts[clientId]
            val serverUpdated = parseInstant(row.optString("updated_at"))
            when {
                local == null -> {
                    receiptStore.add(receipt)
                    changed = true
                }
                else -> {
                    // Cleaned fields always merge (by line_no, raw
                    // text must still match), even if nothing else
                    // changed server-side. The rest of the server
                    // copy only replaces local when it is newer
                    // than the last sync AND the local raw lines
                    // still match the server's — a local raw edit
                    // is never overwritten by pull.
                    val localRaw = local.lines.map { it.text to it.pricePence }
                    val serverRaw = receipt.lines.map { it.text to it.pricePence }
                    val merged = if (
                        lastSync != null && serverUpdated != null &&
                        serverUpdated.isAfter(lastSync) && localRaw == serverRaw
                    ) {
                        receipt
                    } else {
                        local.copy(
                            lines = local.lines.mapIndexed { index, line ->
                                val serverLine = receipt.lines.getOrNull(index)
                                if (serverLine != null &&
                                    serverLine.text.trim() == line.text.trim()
                                ) {
                                    line.copy(
                                        cleanedName = serverLine.cleanedName,
                                        cleanedBrand = serverLine.cleanedBrand,
                                        cleanedCategory = serverLine.cleanedCategory,
                                        packSize = serverLine.packSize,
                                        confidence = serverLine.confidence,
                                    )
                                } else {
                                    line
                                }
                            },
                        )
                    }
                    if (merged != local) {
                        receiptStore.replace(merged)
                        changed = true
                    }
                }
            }
        }
        return PullResult(changed, serverDeletedStockIds, serverDeletedReceiptIds)
    }

    private suspend fun push(token: String, pullResult: PullResult) {
        val now = Instant.now().toString()
        val snapshot = repository.load()
        val deletedIds = repository.deletedItemIds()

        // One row per client_id (a duplicate in a single upsert
        // would fail in Postgres), finished/deleted winning over
        // active. An id the server has soft-deleted is always
        // pushed back as a finished tombstone with deleted_at
        // set — even if it is still active locally because the
        // pull timing guard kept it this round — so push can
        // never resurrect a server deletion by clearing
        // deleted_at. The bumped updated_at then lets the next
        // pull remove the local copy.
        val stockRowsById = linkedMapOf<Long, JSONObject>()
        for (item in snapshot.activeItems) {
            stockRowsById[item.id] = if (item.id in pullResult.serverDeletedStockIds) {
                stockRow(
                    item.copy(status = "finished", quantity = 0.0),
                    now,
                    deletedAt = now,
                )
            } else {
                stockRow(item, now, deletedAt = null)
            }
        }
        for (item in snapshot.finishedItems) {
            stockRowsById[item.id] = stockRow(
                item.copy(status = "finished"),
                now,
                deletedAt = if (
                    item.id in deletedIds ||
                    item.id in pullResult.serverDeletedStockIds
                ) {
                    now
                } else {
                    null
                },
            )
        }
        if (stockRowsById.isNotEmpty()) {
            val stockArray = JSONArray()
            stockRowsById.values.forEach { stockArray.put(it) }
            upsert(token, "stock_items", "client_id", stockArray)
        }

        if (snapshot.rules.isNotEmpty()) {
            val rules = JSONArray()
            for (rule in snapshot.rules) rules.put(ruleRow(rule, now))
            upsert(token, "location_rules", "client_id", rules)
        }

        val corrections = repository.barcodeCorrections()
        if (corrections.isNotEmpty()) {
            val array = JSONArray()
            for ((barcode, info) in corrections) {
                array.put(
                    JSONObject()
                        .put("barcode", barcode)
                        .put("name", info.name)
                        .putNullable("brand", info.brand)
                        .put("updated_at", now),
                )
            }
            upsert(token, "barcode_corrections", "barcode", array)
        }

        val events = repository.loadEvents()
        if (events.isNotEmpty()) {
            val array = JSONArray()
            for (event in events) array.put(eventRow(event))
            upsert(token, "stock_events", "client_id", array)
        }

        pushReceipts(token, now, pullResult.serverDeletedReceiptIds)
    }

    private fun pushReceipts(
        token: String,
        now: String,
        serverDeletedReceiptIds: Set<Long>,
    ) {
        // A receipt the server has soft-deleted is never pushed
        // back as a live row (deleted_at=null), even if it is
        // still in the local store because the pull timing guard
        // kept it this round; it goes up only as a tombstone.
        // The bumped updated_at then lets the next pull remove
        // the local copy. Normally pull has already removed it
        // and recorded the id in the local deleted set.
        val receipts = receiptStore.load()
            .filterNot { it.id in serverDeletedReceiptIds }
        val deletedIds = receiptStore.loadDeletedIds() + serverDeletedReceiptIds
        if (receipts.isEmpty() && deletedIds.isEmpty()) return

        // 0.8.1 fix for PGRST102 "All object keys must match"
        // (Firat's screenshot, 2026-12-15): PostgREST requires
        // every object in one bulk insert/upsert to carry the
        // identical set of keys. Live receipt rows have 8 keys,
        // tombstone rows only 3, so they must go up in two
        // separate homogeneous upserts — never one mixed array.
        // (Every other bulk upsert here is built by a single
        // row function with putNullable emitting explicit
        // nulls, so those arrays are already homogeneous.)
        val liveArray = JSONArray()
        for (receipt in receipts) {
            liveArray.put(
                JSONObject()
                    .put("client_id", receipt.id.toString())
                    .putNullable("store", receipt.store)
                    .putNullable("receipt_date", receipt.date?.takeIf { DATE_REGEX.matches(it) })
                    .putNullable("total_pence", receipt.totalPence)
                    .putNullable("raw_text", receipt.rawText)
                    .putNullable("saved_at", receipt.savedAt)
                    .put("updated_at", now)
                    .put("deleted_at", JSONObject.NULL),
            )
        }
        // return=representation so we learn each receipt's uuid.
        val saved = if (liveArray.length() > 0) {
            upsertReturning(token, "receipts", "client_id", liveArray)
        } else {
            JSONArray()
        }
        if (deletedIds.isNotEmpty()) {
            val tombstoneArray = JSONArray()
            for (id in deletedIds) {
                tombstoneArray.put(
                    JSONObject()
                        .put("client_id", id.toString())
                        .put("updated_at", now)
                        .put("deleted_at", now),
                )
            }
            upsert(token, "receipts", "client_id", tombstoneArray)
        }
        val uuidByClientId = mutableMapOf<String, String>()
        for (i in 0 until saved.length()) {
            val row = saved.getJSONObject(i)
            uuidByClientId[row.optString("client_id")] = row.optString("id")
        }

        // Existing server lines, to avoid wiping cleaned_* fields
        // on receipts whose lines have not changed.
        val existing = getArray(
            token,
            "receipt_lines?select=receipt_id,line_no,raw_text,price_pence&order=line_no.asc",
        )
        val existingByUuid = mutableMapOf<String, MutableList<Pair<String, Int?>>>()
        for (i in 0 until existing.length()) {
            val row = existing.getJSONObject(i)
            existingByUuid.getOrPut(row.optString("receipt_id")) { mutableListOf() } +=
                row.optString("raw_text") to
                if (row.isNull("price_pence")) null else row.optInt("price_pence")
        }

        for (receipt in receipts) {
            val uuid = uuidByClientId[receipt.id.toString()] ?: continue
            val localLines = receipt.lines.map { it.text to it.pricePence }
            if (existingByUuid[uuid].orEmpty() == localLines) continue
            deleteRows(token, "receipt_lines?receipt_id=eq.$uuid")
            if (receipt.lines.isEmpty()) continue
            val lines = JSONArray()
            receipt.lines.forEachIndexed { index, line ->
                lines.put(
                    JSONObject()
                        .put("receipt_id", uuid)
                        .put("line_no", index + 1)
                        .put("raw_text", line.text)
                        .putNullable("price_pence", line.pricePence)
                        // Preserve any cleaned data already pulled
                        // to this phone if lines ever need reinserting
                        // (e.g. server lines missing after a restore).
                        .putNullable("cleaned_name", line.cleanedName)
                        .putNullable("cleaned_brand", line.cleanedBrand)
                        .putNullable("cleaned_category", line.cleanedCategory)
                        .putNullable("pack_size", line.packSize)
                        .putNullable("confidence", line.confidence)
                        .put("updated_at", now),
                )
            }
            postRows(token, "receipt_lines", lines)
        }
    }

    // ---- Row mapping ----------------------------------------------------

    private fun stockRow(item: StockItem, now: String, deletedAt: String?): JSONObject =
        JSONObject()
            .put("client_id", item.id.toString())
            .put("name", item.name)
            .putNullable("brand", item.brand)
            .putNullable("barcode", item.barcode)
            .putNullable("category", item.category)
            .put("quantity", item.quantity)
            .putNullable(
                "expiry_date",
                item.expiryDate?.takeIf { DATE_REGEX.matches(it) },
            )
            .put("expiry_estimated", item.expiryEstimated)
            .put("location", item.location)
            .put("date_added", item.dateAdded)
            .putNullable("price_pence", item.pricePence)
            .put("status", if (item.status == "finished") "finished" else "active")
            .put("updated_at", now)
            .putNullable("deleted_at", deletedAt)

    private fun stockItemFromRow(row: JSONObject): StockItem? {
        val id = row.optString("client_id").toLongOrNull() ?: return null
        val name = row.optString("name").takeIf { it.isNotEmpty() } ?: return null
        return StockItem(
            id = id,
            name = name,
            brand = row.optString("brand").takeIf { it.isNotEmpty() },
            barcode = row.optString("barcode").takeIf { it.isNotEmpty() },
            category = row.optString("category").takeIf { it.isNotEmpty() },
            quantity = row.optDouble("quantity", 1.0),
            expiryDate = row.optString("expiry_date").takeIf { DATE_REGEX.matches(it) },
            expiryEstimated = row.optBoolean("expiry_estimated", false),
            location = row.optString("location").takeIf { it.isNotEmpty() } ?: "Pantry",
            dateAdded = row.optString("date_added").takeIf { it.isNotEmpty() }
                ?: Instant.now().toString(),
            pricePence = if (row.isNull("price_pence")) null else row.optInt("price_pence"),
            status = if (row.optString("status") == "finished") "finished" else "active",
        )
    }

    private fun ruleRow(rule: LocationRule, now: String): JSONObject =
        JSONObject()
            .put("client_id", rule.id.toString())
            .put("match_type", rule.matchType)
            .put("match_value", rule.matchValue)
            .put("location", rule.location)
            .putNullable("shelf_position", rule.shelfPosition)
            .putNullable("shelf_life_days", rule.shelfLifeDays)
            .put("priority", rule.priority)
            .put("updated_at", now)

    private fun eventRow(event: StockEvent): JSONObject =
        JSONObject()
            .put("client_id", event.id.toString())
            .put("kind", event.kind)
            .put("item_name", event.itemName)
            .putNullable("detail", event.detail)
            .put("created_at", event.createdAt)

    // ---- Auth -----------------------------------------------------------

    private fun saveSession(response: JSONObject) {
        val expiresIn = response.optLong("expires_in", 3600)
        val email = response.optJSONObject("user")?.optString("email")
            ?.takeIf { it.isNotEmpty() }
        prefs.edit()
            .putString(KEY_ACCESS_TOKEN, response.getString("access_token"))
            .putString(KEY_REFRESH_TOKEN, response.optString("refresh_token"))
            .putLong(KEY_EXPIRES_AT, System.currentTimeMillis() / 1000 + expiresIn)
            .apply {
                if (email != null) putString(KEY_EMAIL, email)
            }
            .apply()
    }

    private fun ensureAccessToken(): String {
        val access = prefs.getString(KEY_ACCESS_TOKEN, null)
        val expiresAt = prefs.getLong(KEY_EXPIRES_AT, 0)
        val nowSec = System.currentTimeMillis() / 1000
        if (access != null && expiresAt > nowSec + 60) return access
        val refresh = prefs.getString(KEY_REFRESH_TOKEN, null)
            ?: throw IllegalStateException("Not signed in.")
        val response = authRequest(
            "token?grant_type=refresh_token",
            JSONObject().put("refresh_token", refresh),
        )
        saveSession(response)
        return response.getString("access_token")
    }

    private fun authRequest(path: String, body: JSONObject): JSONObject {
        val request = Request.Builder()
            .url("${SupabaseConfig.URL}/auth/v1/$path")
            .header("apikey", SupabaseConfig.ANON_KEY)
            .post(body.toString().toRequestBody(JSON_MEDIA))
            .build()
        http.newCall(request).execute().use { response ->
            val text = response.body?.string().orEmpty()
            if (!response.isSuccessful) {
                throw IllegalStateException(authError(text, response.code))
            }
            return JSONObject(text)
        }
    }

    private fun authError(body: String, code: Int): String {
        val message = try {
            val json = JSONObject(body)
            json.optString("error_description")
                .ifEmpty { json.optString("msg") }
                .ifEmpty { json.optString("message") }
        } catch (e: Exception) {
            ""
        }
        return message.ifEmpty { "HTTP $code" }
    }

    // ---- PostgREST ------------------------------------------------------

    private fun restRequest(
        token: String,
        method: String,
        path: String,
        body: JSONArray? = null,
        prefer: String? = null,
    ): String {
        val builder = Request.Builder()
            .url("${SupabaseConfig.URL}/rest/v1/$path")
            .header("apikey", SupabaseConfig.ANON_KEY)
            .header("Authorization", "Bearer $token")
        if (prefer != null) builder.header("Prefer", prefer)
        when (method) {
            "GET" -> builder.get()
            "DELETE" -> builder.delete()
            else -> builder.method(
                method,
                (body?.toString() ?: "[]").toRequestBody(JSON_MEDIA),
            )
        }
        http.newCall(builder.build()).execute().use { response ->
            val text = response.body?.string().orEmpty()
            if (!response.isSuccessful) {
                throw IllegalStateException("HTTP ${response.code}: ${text.take(200)}")
            }
            return text
        }
    }

    private fun getArray(token: String, path: String): JSONArray {
        val text = restRequest(token, "GET", path)
        return if (text.isBlank()) JSONArray() else JSONArray(text)
    }

    private fun upsert(token: String, table: String, conflict: String, rows: JSONArray) {
        restRequest(
            token, "POST", "$table?on_conflict=$conflict", rows,
            prefer = "resolution=merge-duplicates,return=minimal",
        )
    }

    private fun upsertReturning(
        token: String,
        table: String,
        conflict: String,
        rows: JSONArray,
    ): JSONArray {
        val text = restRequest(
            token, "POST", "$table?on_conflict=$conflict", rows,
            prefer = "resolution=merge-duplicates,return=representation",
        )
        return if (text.isBlank()) JSONArray() else JSONArray(text)
    }

    private fun postRows(token: String, table: String, rows: JSONArray) {
        restRequest(token, "POST", table, rows, prefer = "return=minimal")
    }

    private fun deleteRows(token: String, path: String) {
        restRequest(token, "DELETE", path, prefer = "return=minimal")
    }

    // ---- Helpers --------------------------------------------------------

    private fun setBusy(status: String) {
        _state.value = _state.value.copy(busy = true, status = status)
    }

    private fun friendly(e: Exception): String =
        (e.message ?: e.javaClass.simpleName).take(160)

    private fun timeNow(): String {
        val now = java.time.LocalTime.now()
        return "%02d:%02d".format(now.hour, now.minute)
    }

    private fun parseInstant(value: String?): Instant? {
        if (value.isNullOrBlank()) return null
        return try {
            Instant.parse(value)
        } catch (e: Exception) {
            try {
                OffsetDateTime.parse(value).toInstant()
            } catch (e2: Exception) {
                null
            }
        }
    }

    private fun JSONObject.putNullable(name: String, value: Any?): JSONObject {
        put(name, value ?: JSONObject.NULL)
        return this
    }

    private fun JSONObject.optNullableString(name: String): String? =
        if (isNull(name)) null else optString(name).takeIf { it.isNotEmpty() }

    /** PostgREST numeric usually arrives as a JSON number, but
     *  tolerate a string form too. */
    private fun JSONObject.optNullableDouble(name: String): Double? {
        if (isNull(name)) return null
        val value = opt(name)
        return when (value) {
            is Number -> value.toDouble()
            is String -> value.toDoubleOrNull()
            else -> null
        }
    }

    companion object {
        private val JSON_MEDIA = "application/json".toMediaType()
        private val DATE_REGEX = Regex("""\d{4}-\d{2}-\d{2}""")
        private const val KEY_ACCESS_TOKEN = "access_token"
        private const val KEY_REFRESH_TOKEN = "refresh_token"
        private const val KEY_EMAIL = "email"
        private const val KEY_EXPIRES_AT = "expires_at_epoch_sec"
        private const val KEY_LAST_SYNC = "last_sync_at"
    }
}
