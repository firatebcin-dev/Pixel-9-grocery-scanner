package com.firat.groceryscanner.data

import com.firat.groceryscanner.model.ReceiptLine
import java.time.LocalDate

/**
 * Receipt reading v1 (2026-12-15) — parse OCR text from a receipt
 * photo into editable lines. Read-and-store only: no matching to
 * stock and no spend analytics in this round (Firat's decision).
 *
 * Deliberately conservative: shop, date and total are only filled
 * when found with reasonable confidence, otherwise left blank for
 * the review screen. Receipt OCR is messy, so everything parsed
 * here is shown for editing before saving — nothing is stored
 * silently.
 */
object ReceiptParser {

    data class ParsedReceipt(
        val shop: String?,
        val date: String?, // yyyy-MM-dd
        val totalPence: Int?,
        val lines: List<ReceiptLine>,
        val rawText: String,
    )

    private val knownShops = listOf(
        "Tesco", "Sainsbury's", "Sainsburys", "Asda", "Morrisons",
        "Aldi", "Lidl", "Waitrose", "Co-op", "Marks & Spencer",
        "M&S", "Iceland", "Ocado", "Boots", "Superdrug",
    )

    // Price at the end of a line: 1.25, £1.25, -0.50, 12.99 A (VAT code).
    private val priceAtEnd = Regex("""(-?)\s*£?\s*(\d{1,4})[.,](\d{2})\s*[A-Z*]?\s*$""")

    // 14/12/2026, 14-12-26, 14.12.2026
    private val numericDate = Regex("""\b(\d{1,2})[/.\-](\d{1,2})[/.\-](\d{2,4})\b""")

    // 14 Dec 2026 / 14 December 26
    private val namedDate = Regex(
        """\b(\d{1,2})\s+(Jan|Feb|Mar|Apr|May|Jun|Jul|Aug|Sep|Oct|Nov|Dec)[a-z]*\.?\s+(\d{2,4})\b""",
        RegexOption.IGNORE_CASE,
    )

    private val monthNumbers = mapOf(
        "jan" to 1, "feb" to 2, "mar" to 3, "apr" to 4, "may" to 5,
        "jun" to 6, "jul" to 7, "aug" to 8, "sep" to 9, "oct" to 10,
        "nov" to 11, "dec" to 12,
    )

    // Lines that are payment/admin, not shopping.
    private val adminWords = listOf(
        "subtotal", "sub total", "change", "cash", "card", "visa",
        "mastercard", "maestro", "amex", "contactless", "balance",
        "vat", "tax", "points", "nectar", "clubcard", "thank you",
        "please keep", "receipt", "till", "operator", "auth code",
        "approved", "amount due", "total due",
    )

    fun parse(rawText: String): ParsedReceipt {
        val rawLines = rawText.lines()
            .map { it.trim() }
            .filter { it.isNotEmpty() }

        var totalPence: Int? = null
        val itemLines = mutableListOf<ReceiptLine>()

        for (line in rawLines) {
            val lower = line.lowercase()
            val priceMatch = priceAtEnd.find(line)
            val pricePence = priceMatch?.let { match ->
                val pounds = match.groupValues[2].toIntOrNull() ?: return@let null
                val pence = match.groupValues[3].toIntOrNull() ?: return@let null
                val value = pounds * 100 + pence
                if (match.groupValues[1] == "-") -value else value
            }
            val textPart = if (priceMatch != null) {
                line.substring(0, priceMatch.range.first).trim()
                    .trimEnd('£', '-', '.', ' ')
            } else {
                line
            }

            val isTotal = pricePence != null && pricePence > 0 &&
                ("total" in lower || "amount due" in lower || "balance due" in lower) &&
                "subtotal" !in lower && "sub total" !in lower
            if (isTotal) {
                // Last plausible total wins — receipts print it near the end.
                totalPence = pricePence
                continue
            }
            if (pricePence != null && textPart.isNotEmpty() &&
                adminWords.none { it in lower }
            ) {
                itemLines.add(ReceiptLine(text = textPart, pricePence = pricePence))
            }
        }

        // No priced lines found (poor photo / unusual layout): keep the
        // text lines so the review screen still has something to edit.
        val lines = if (itemLines.isNotEmpty()) {
            itemLines.take(MAX_LINES)
        } else {
            rawLines.take(MAX_LINES).map { ReceiptLine(text = it, pricePence = null) }
        }

        return ParsedReceipt(
            shop = findShop(rawLines),
            date = findDate(rawText),
            totalPence = totalPence,
            lines = lines,
            rawText = rawText,
        )
    }

    private fun findShop(rawLines: List<String>): String? {
        // Known shop names in the first few lines are a confident read.
        for (line in rawLines.take(6)) {
            for (shop in knownShops) {
                if (line.contains(shop, ignoreCase = true)) {
                    return if (shop == "Sainsburys") "Sainsbury's" else shop
                }
            }
        }
        // Otherwise the first line that looks like a name: mostly
        // letters, no price, no date, not a greeting.
        return rawLines.take(4).firstOrNull { line ->
            line.length in 3..40 &&
                line.count { it.isLetter() } >= 3 &&
                priceAtEnd.find(line) == null &&
                numericDate.find(line) == null &&
                "welcome" !in line.lowercase() &&
                "thank" !in line.lowercase()
        }
    }

    private fun findDate(rawText: String): String? {
        numericDate.find(rawText)?.let { match ->
            val day = match.groupValues[1].toIntOrNull() ?: return@let
            val month = match.groupValues[2].toIntOrNull() ?: return@let
            var year = match.groupValues[3].toIntOrNull() ?: return@let
            if (year < 100) year += 2000
            validDate(year, month, day)?.let { return it }
        }
        namedDate.find(rawText)?.let { match ->
            val day = match.groupValues[1].toIntOrNull() ?: return@let
            val month = monthNumbers[match.groupValues[2].lowercase()] ?: return@let
            var year = match.groupValues[3].toIntOrNull() ?: return@let
            if (year < 100) year += 2000
            validDate(year, month, day)?.let { return it }
        }
        return null
    }

    private fun validDate(year: Int, month: Int, day: Int): String? {
        if (year !in 2020..2035) return null
        return try {
            LocalDate.of(year, month, day).toString() // yyyy-MM-dd
        } catch (e: Exception) {
            null
        }
    }

    private const val MAX_LINES = 100
}
