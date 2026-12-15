package com.firat.groceryscanner.data

import android.content.Context
import org.json.JSONObject

/**
 * M2 — barcode-level memory (scope p.5, explicit MVP task).
 *
 * Lookup data can be wrong — the browser prototype's M&S bread came
 * back as Trader Joe's from the lookup database itself. Corrections
 * live in Stock, not in the scan flow, but a correction for a barcode
 * is remembered here so the same product never comes back wrong twice.
 * Successful Open Food Facts lookups are cached here too, so a repeat
 * scan of a known product works even with no Wi-Fi.
 *
 * Corrections are applied by remembering the corrected product under
 * its barcode; the scan flow only ever reads. The Stock correction UI
 * (M4) calls [remember] with the corrected details.
 */
class ScanHistory(context: Context) {
    private val prefs = context.getSharedPreferences("scan_history", Context.MODE_PRIVATE)

    fun lookup(barcode: String): OpenFoodFactsClient.ProductInfo? {
        val raw = prefs.getString(barcode, null) ?: return null
        return try {
            val o = JSONObject(raw)
            OpenFoodFactsClient.ProductInfo(
                name = o.getString("name"),
                brand = o.optString("brand").takeIf { it.isNotEmpty() },
                category = o.optString("category").takeIf { it.isNotEmpty() },
                packSize = o.optString("packSize").takeIf { it.isNotEmpty() },
            )
        } catch (e: Exception) {
            null
        }
    }

    /** Cache a lookup result, or remember a correction for this barcode. */
    fun remember(barcode: String, info: OpenFoodFactsClient.ProductInfo) {
        val o = JSONObject().apply {
            put("name", info.name)
            put("brand", info.brand ?: "")
            put("category", info.category ?: "")
            put("packSize", info.packSize ?: "")
        }
        prefs.edit().putString(barcode, o.toString()).apply()
    }

    /**
     * M4 — correct the name / brand remembered for a barcode, keeping
     * the category and pack size from the existing entry (a name
     * correction is not a new product). The next scan of this barcode
     * reads the corrected entry first — [ScannerViewModel.onBarcode]
     * checks [lookup] before Open Food Facts — so the same product
     * never comes back wrong twice. This is the M&S bread /
     * Trader Joe's fix: correct once in Stock, never again.
     */
    fun correct(barcode: String, name: String, brand: String?) {
        val existing = lookup(barcode)
        remember(
            barcode,
            OpenFoodFactsClient.ProductInfo(
                name = name,
                brand = brand,
                category = existing?.category,
                packSize = existing?.packSize,
            ),
        )
    }

    fun has(barcode: String): Boolean = prefs.contains(barcode)

    /** 0.7.0 sync: every remembered barcode -> product entry. */
    fun allEntries(): Map<String, OpenFoodFactsClient.ProductInfo> {
        val result = mutableMapOf<String, OpenFoodFactsClient.ProductInfo>()
        for (barcode in prefs.all.keys) {
            lookup(barcode)?.let { result[barcode] = it }
        }
        return result
    }
}
