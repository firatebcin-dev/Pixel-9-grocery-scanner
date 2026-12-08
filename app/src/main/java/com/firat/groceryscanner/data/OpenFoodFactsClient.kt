package com.firat.groceryscanner.data

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import java.util.concurrent.TimeUnit

/**
 * M2 — Open Food Facts product lookup.
 *
 * GET https://world.openfoodfacts.org/api/v2/product/{barcode}.json
 * Free, no key. Returns name, brand, category and pack size, or null
 * when the barcode is unknown, the network is down, or the response
 * cannot be parsed. A null result is NOT an error to show the user as
 * a failure — the scanner just coaches and moves on to the next item.
 *
 * The coarse [ProductInfo.category] is a single keyword string chosen
 * so the existing rule matching and [ExpiryEstimator] keep working
 * ("dairy", "bread", "oils", "fresh produce", "frozen", "staples").
 * Lookup data can be wrong (the M&S bread / Trader Joe's lesson from
 * the browser prototype) — the name and brand are read-only during
 * scanning, corrections live in Stock, and a correction is remembered
 * per barcode in [ScanHistory] so the same product never comes back
 * wrong twice.
 */
class OpenFoodFactsClient(
    private val http: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(8, TimeUnit.SECONDS)
        .readTimeout(8, TimeUnit.SECONDS)
        .build(),
) {
    data class ProductInfo(
        val name: String,
        val brand: String? = null,
        /** Coarse keyword category for rules / expiry estimate, e.g. "dairy". */
        val category: String? = null,
        /** e.g. "2 litres", "500g". Part of product identity. */
        val packSize: String? = null,
    )

    suspend fun lookup(barcode: String): ProductInfo? = withContext(Dispatchers.IO) {
        try {
            val request = Request.Builder()
                .url("https://world.openfoodfacts.org/api/v2/product/$barcode.json")
                .header("User-Agent", "Pixel9GroceryScanner/0.2 (Android)")
                .build()
            http.newCall(request).execute().use { response ->
                if (!response.isSuccessful) return@withContext null
                val body = response.body?.string() ?: return@withContext null
                parse(body)
            }
        } catch (e: Exception) {
            // Offline, timeout, bad JSON — all mean "unknown product", not a crash.
            null
        }
    }

    /** Visible for tests / callers that already hold a response body. */
    fun parse(body: String): ProductInfo? {
        val root = JSONObject(body)
        if (root.optInt("status", 0) != 1) return null
        val product = root.optJSONObject("product") ?: return null
        val name = product.optString("product_name")
            .takeIf { it.isNotBlank() }
            ?: product.optString("product_name_en").takeIf { it.isNotBlank() }
            ?: product.optString("generic_name").takeIf { it.isNotBlank() }
            ?: return null
        val brand = product.optString("brands")
            .takeIf { it.isNotBlank() }
            ?.split(",")?.firstOrNull()?.trim()
        val packSize = product.optString("quantity").takeIf { it.isNotBlank() }
        return ProductInfo(
            name = name,
            brand = brand,
            category = coarseCategory(product),
            packSize = packSize,
        )
    }

    private fun coarseCategory(product: JSONObject): String? {
        val tags = mutableListOf<String>()
        val categories = product.optJSONArray("categories_tags")
        if (categories != null) {
            for (i in 0 until categories.length()) {
                tags += categories.optString(i).lowercase().removePrefix("en:")
            }
        }
        tags += product.optString("categories").lowercase()
        val haystack = tags.joinToString(" ")
        return when {
            "frozen" in haystack -> "frozen"
            "bread" in haystack || "bakery" in haystack -> "bread"
            "oil" in haystack -> "oils"
            "milk" in haystack || "dair" in haystack || "cheese" in haystack ||
                "yogurt" in haystack || "yoghurt" in haystack ||
                "butter" in haystack || "cream" in haystack -> "dairy"
            "meat" in haystack || "fish" in haystack || "chicken" in haystack -> "meat"
            // Drinks first: squash / fruit juice must NOT fall through to
            // "fresh produce" (7 days). Robinsons squash was doing exactly
            // that — "fruit" in its tags beat "drink" — giving 15 Dec 2026
            // for a bottle scanned 8 Dec 2026. Drinks get 180 days.
            "drink" in haystack || "juice" in haystack || "soda" in haystack ||
                "squash" in haystack || "cordial" in haystack -> "drinks"
            "fruit" in haystack || "vegetable" in haystack || "salad" in haystack -> "fresh produce"
            "pasta" in haystack || "rice" in haystack || "cereal" in haystack ||
                "canned" in haystack || "tinned" in haystack || "flour" in haystack -> "staples"
            else -> null
        }
    }
}
