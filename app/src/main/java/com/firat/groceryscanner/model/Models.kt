package com.firat.groceryscanner.model

import kotlinx.serialization.Serializable

/**
 * Data models matching the browser prototype v9 exactly.
 * Source: Pixel 9 Grocery Scanner — System Design (Dec 2026) and
 * Native App Scope (Dec 2026), record tables on pages 6–7.
 *
 * Product: name, brand, barcode, category, pack size, home location,
 * minimum level, default shelf life.
 */
@Serializable
data class Product(
    val id: Long? = null,
    val name: String,
    val brand: String? = null,
    val barcode: String? = null,
    val category: String? = null,
    /** e.g. "2 litres", "500g". Part of product identity: 1L and 2L milk never merge. */
    val packSize: String? = null,
    val homeLocation: String? = null,
    val minimumLevel: Double? = null,
    /** Default shelf life in days, if set for this product. */
    val defaultShelfLifeDays: Int? = null,
)

/**
 * Stock entry: product, quantity (including fractions), expiry date,
 * estimated flag, location, date added, price paid.
 * expiryEstimated is the v9 flag: true when the date was auto-estimated
 * (rule first, then category default), false when read / typed for real.
 */
@Serializable
data class StockItem(
    val id: Long,
    val name: String,
    val brand: String? = null,
    val barcode: String? = null,
    val category: String? = null,
    val quantity: Double,
    val expiryDate: String? = null, // yyyy-MM-dd, or null
    val expiryEstimated: Boolean = false,
    val location: String,
    val dateAdded: String, // ISO-8601
    val pricePence: Int? = null,
    val status: String = "active", // active | finished
)

/**
 * Location / shelf-life rule: product or category, location,
 * shelf position, shelf-life days, priority.
 * matchType is "product" or "category"; matchValue is the product name
 * or the space-separated category keywords from the browser rules.
 */
@Serializable
data class LocationRule(
    val id: Long,
    val matchType: String,
    val matchValue: String,
    val location: String,
    val shelfPosition: String? = null,
    val shelfLifeDays: Int? = null,
    val priority: Int = 0,
)

/** Event log: scanned in, used up, partially used, expired, corrected, undone. */
@Serializable
data class StockEvent(
    val id: Long,
    val kind: String, // added | used_all | used_partial | expired | corrected | undone
    val itemName: String,
    val detail: String? = null,
    val createdAt: String, // ISO-8601
)

/**
 * One line read from a receipt: the item text as printed (editable
 * on the review screen) and its price, when one was found.
 *
 * Cleaned fields (0.7.1): Muse writes cleaned_* in Supabase
 * (e.g. "SCOT SPARK 2L" -> Scottish sparkling water, 2L) and sync
 * pulls them back here. All optional with defaults, so receipt
 * JSON saved by older versions still decodes. The raw [text] is
 * never replaced by the cleaned name; both are shown.
 */
@Serializable
data class ReceiptLine(
    val text: String,
    val pricePence: Int? = null,
    val cleanedName: String? = null,
    val cleanedBrand: String? = null,
    val cleanedCategory: String? = null,
    val packSize: String? = null,
    /** 0.0–1.0 confidence in the cleaned identification, if set. */
    val confidence: Double? = null,
)

/**
 * A saved receipt. Receipt reading v1 (2026-12-15) is read-and-store
 * only: lines are kept as read/edited, with the raw OCR text for
 * later matching. No stock matching or spend analytics yet.
 */
@Serializable
data class Receipt(
    val id: Long,
    val store: String? = null,
    val date: String? = null, // yyyy-MM-dd, or null if not read
    val totalPence: Int? = null,
    val photoPath: String? = null,
    val lines: List<ReceiptLine> = emptyList(),
    val rawText: String? = null,
    val savedAt: String? = null, // ISO-8601
)
