package com.firat.groceryscanner.data

import com.firat.groceryscanner.model.LocationRule
import com.firat.groceryscanner.model.StockItem
import io.github.jan-tennert.supabase.createSupabaseClient
import io.github.jan-tennert.supabase.postgrest.Postgrest
import io.github.jan-tennert.supabase.postgrest.from
import io.github.jan-tennert.supabase.storage.Storage

/**
 * Supabase backend layer — M1.
 *
 * Backend choice (decided 2026-12-07, cloud over home-only): Supabase —
 * Postgres database, file storage for label/receipt photos, and an API
 * Muse can query. The Pixel 9 and Muse never talk directly; both read
 * and write the same backend.
 *
 * NO REAL CREDENTIALS ARE IN THIS PROJECT. See config/supabase.properties.example
 * and README.md: copy the example to local.properties (git-ignored) and
 * fill in SUPABASE_URL and SUPABASE_ANON_KEY from the Supabase project
 * Firat / Muse creates. Until then, StockRepository falls back to the
 * bundled migration file (data/migration/stock-and-rules.json) so the
 * M1 exit check — "app opens to your real stock" — can still be verified
 * with real migrated data.
 *
 * Expected tables (create in Supabase before going live):
 *   products, stock_items, location_rules, stock_events, receipts
 * with the columns matching model/Models.kt.
 */
object SupabaseConfig {
    /** Placeholder values. Replaced at build time from local.properties. */
    const val URL: String = "https://YOUR_PROJECT.supabase.co"
    const val ANON_KEY: String = "YOUR_SUPABASE_ANON_KEY"

    val isConfigured: Boolean
        get() = !URL.contains("YOUR_PROJECT") && !ANON_KEY.contains("YOUR_")
}

class SupabaseBackend(url: String = SupabaseConfig.URL, anonKey: String = SupabaseConfig.ANON_KEY) {
    private val client = createSupabaseClient(url, anonKey) {
        install(Postgrest)
        install(Storage)
    }

    suspend fun fetchActiveStock(): List<StockItem> =
        client.from("stock_items").select {
            filter { eq("status", "active") }
        }.decodeList()

    suspend fun fetchRules(): List<LocationRule> =
        client.from("location_rules").select().decodeList()

    /** File storage bucket for label / receipt photos (used from M3). */
    val storageBucket: String = "scanner-photos"
}
