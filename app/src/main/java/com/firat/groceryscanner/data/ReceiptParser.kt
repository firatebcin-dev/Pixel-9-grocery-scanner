package com.firat.groceryscanner.data

import com.firat.groceryscanner.model.ReceiptLine
import java.text.Normalizer
import java.time.LocalDate

/**
 * Receipt reading — parse OCR text from a receipt photo into
 * editable lines. Read-and-store only: no matching to stock and
 * no spend analytics in this round (Firat's decision, 2026-12-15).
 *
 * v1.1 fix (2026-12-15, Firat's first real test, an M&S receipt):
 * the date read well, but every OCR line landed in the item list —
 * shop name, total, header and footer included — while the shop
 * and total fields stayed blank. So now:
 *  - shop is detected in the first lines against known UK shops
 *    with OCR-tolerant matching ("M&S" on its own line works),
 *    and that line never also appears as an item;
 *  - total is detected from TOTAL / BALANCE TO PAY / TO PAY /
 *    AMOUNT DUE / CARD PAYMENT style lines, amount on the same
 *    line or the next, and that line never appears as an item;
 *  - items are ONLY priced lines (or a price-only line paired
 *    with the item name just before it, for column-split OCR).
 *    Header, address, date/time, payment, loyalty, promo and
 *    footer lines are excluded, as is everything after the total.
 *    If no priced lines are found the item list is empty rather
 *    than dumping every OCR line into it — the review screen can
 *    add lines by hand, and the raw OCR text is still stored.
 *  - clearly-priced discount lines (savings / offers / meal-deal
 *    reductions) are kept as negative lines so the items can
 *    still add up to the total; payment/change lines are not.
 *
 * Date extraction is unchanged from v1 — it worked. Everything
 * parsed here is shown on the review screen for editing before
 * saving; nothing is stored silently.
 *
 * Sanity checks (mirrored in Python, 2026-12-15 — no Kotlin
 * compiler in the VM): synthetic Tesco, Sainsbury's, Aldi and
 * the exact M&S shape Firat tested (see RECEIPTS.md) all parse
 * to the right shop, date, total and item count.
 *
 * v1.2 fix (2026-12-15, Firat's retest of the same M&S
 * receipt): real ML Kit output is column-ordered, so the
 * capture screen now reconstructs visual rows from bounding
 * boxes first (see OcrRowReconstructor) and hands them to
 * [parseRows]. The parser is also hardened for garbled real
 * output: diacritics are stripped before matching ("VÂT" ->
 * "VAT"), header/address fragments can never become items,
 * shop evidence is also taken from website/loyalty lines
 * ("marksandspencer.com", Sparks -> M&S) when the header logo
 * is unreadable, the total amount may sit on an adjacent row
 * to its label, cash tendered/due amounts are excluded, and
 * when several total candidates exist the one the items
 * actually add up to wins.
 */
object ReceiptParser {

    data class ParsedReceipt(
        val shop: String?,
        val date: String?, // yyyy-MM-dd
        val totalPence: Int?,
        val lines: List<ReceiptLine>,
        val rawText: String,
    )

    // Canonical name -> aliases, matched on normalised words
    // (see normWords), so "M&S", "M & S" and "Marks & Spencer"
    // all land on "M&S", and OCR slips like "TESC0" still match.
    private val knownShops: List<Pair<String, List<String>>> = listOf(
        "Tesco" to listOf("TESCO"),
        "Sainsbury's" to listOf("SAINSBURYS", "SAINSBURY"),
        "Asda" to listOf("ASDA"),
        "Morrisons" to listOf("MORRISONS", "MORRISON"),
        "Aldi" to listOf("ALDI"),
        "Lidl" to listOf("LIDL"),
        "Waitrose" to listOf("WAITROSE"),
        "M&S" to listOf("M S", "MS", "MARKS AND SPENCER", "MARKS SPENCER"),
        "Co-op" to listOf("CO OP", "COOP"),
        "Iceland" to listOf("ICELAND"),
        "Ocado" to listOf("OCADO"),
        "Boots" to listOf("BOOTS"),
        "Superdrug" to listOf("SUPERDRUG"),
        "Spar" to listOf("SPAR"),
        "Londis" to listOf("LONDIS"),
        "Costcutter" to listOf("COSTCUTTER"),
        "Farmfoods" to listOf("FARMFOODS"),
        "Heron Foods" to listOf("HERON FOODS"),
        "B&M" to listOf("B M", "BM"),
        "Home Bargains" to listOf("HOME BARGAINS"),
        "Poundland" to listOf("POUNDLAND"),
    )

    // A price anywhere in a line: 1.25, £1.25, -0.50, -.50,
    // 0.50- (trailing minus), 12.99 A (VAT code after it).
    private val priceRegex = Regex(
        """(?<![\d.,])(-)?\s*£?\s*(?:(\d{1,4})[.,](\d{2})|\.(\d{2}))(-)?(?!\d)""",
    )

    // 14/12/2026, 14-12-26, 14.12.2026 — unchanged from v1.
    private val numericDate = Regex("""\b(\d{1,2})[/.\-](\d{1,2})[/.\-](\d{2,4})\b""")

    // 14 Dec 2026 / 14 December 26 — unchanged from v1.
    private val namedDate = Regex(
        """\b(\d{1,2})\s+(Jan|Feb|Mar|Apr|May|Jun|Jul|Aug|Sep|Oct|Nov|Dec)[a-z]*\.?\s+(\d{2,4})\b""",
        RegexOption.IGNORE_CASE,
    )

    private val monthNumbers = mapOf(
        "jan" to 1, "feb" to 2, "mar" to 3, "apr" to 4, "may" to 5,
        "jun" to 6, "jul" to 7, "aug" to 8, "sep" to 9, "oct" to 10,
        "nov" to 11, "dec" to 12,
    )

    private val postcode = Regex("""\b[A-Z]{1,2}\d[A-Z\d]?\s*\d[A-Z]{2}\b""")
    private val timeOfDay = Regex("""\b\d{1,2}:\d{2}(:\d{2})?\b""")
    private val longDigits = Regex("""\d[\d\s]{8,}\d""") // phone / barcode / card

    // Payment, loyalty, promo and footer wording — never shopping.
    // Clubcard/Nectar/Sparks/Member are NOT here: "CLUBCARD PRICE
    // MILK" is a priced item, and discount lines are handled
    // separately; loyalty promo lines still catch on POINTS.
    // Matched on normalised words, so OCR slips still catch.
    private val adminPhrases = listOf(
        "SUBTOTAL", "SUB TOTAL", "CHANGE", "CASH", "TENDERED",
        "CARD PAYMENT", "CARD NO", "DEBIT", "CREDIT CARD",
        "VISA", "MASTERCARD", "MAESTRO", "AMEX",
        "CONTACTLESS", "APPROVED", "AUTH", "AUTHORISATION",
        "AUTHORIZATION", "BALANCE", "DUE", "PAID", "PAYMENT",
        "VAT", "TAX", "POINTS", "LOYALTY", "THANK YOU", "THANKS", "PLEASE RETAIN",
        "RETAIN", "RECORDS", "TERMS", "CONDITIONS", "REFUND",
        "EXCHANGE", "RECEIPT", "SURVEY", "FEEDBACK", "TILL",
        "OPERATOR", "TRANSACTION", "STORE NO", "STORE NUMBER",
        "VAT NO", "VAT NUMBER", "REG NO", "TEL", "TELEPHONE",
        "WWW", "CO UK", "WELCOME", "PROMO", "PROMOTION",
        "SAVING", "SAVINGS", "COUPON", "VOUCHER",
        // "Items: 9" count lines, loyalty promo, footer pleas.
        "ITEMS", "JOIN", "DONATE", "CHARITY", "EXCLUSIVE",
        "OFFERS", "EARN", "REWARDS",
    )

    // Address/header wording. Treated as admin anywhere, not
    // just near the top: column-ordered OCR can move header
    // fragments anywhere in the line list (v1.2 — "4 Queens
    // Road" turned up as an item), and a grocery item name
    // containing "road"/"centre"/"shopping" is far rarer than
    // a header fragment. "PARK" is deliberately not here.
    private val headerPhrases = listOf(
        "ROAD", "STREET", "AVENUE", "LANE", "DRIVE", "CENTRE",
        "CENTER", "SHOPPING", "RETAIL", "ESTATE", "HIGH STREET",
        "UNIT", "FLOOR",
    )

    // Negative lines with this wording are real discounts and are
    // kept (as negative items) so items can add up to the total.
    private val discountPhrases = listOf(
        "SAVING", "SAVINGS", "DISCOUNT", "OFFER", "CLUBCARD",
        "NECTAR", "SPARKS", "MEAL DEAL", "PROMOTION", "REDUCED",
        "MULTIBUY", "MULTI BUY",
    )

    private data class PriceHit(val range: IntRange, val pence: Int)

    private data class TotalCandidate(
        val tier: Int,
        val index: Int,
        val consumedIndex: Int, // price line, if it was the next line
        val pence: Int,
    )

    /** An extracted item plus where it came from, for reconciliation. */
    private data class ExtractedItem(
        val line: ReceiptLine,
        val index: Int,
        val suspect: Boolean,
    )

    fun parse(rawText: String): ParsedReceipt =
        parseRows(rawText.lines(), rawText)

    /**
     * Parses visual rows reconstructed from OCR bounding boxes
     * (see OcrRowReconstructor). [rawTextForStorage] is kept
     * verbatim on the saved receipt — the capture screen passes
     * reconstructed rows plus ML Kit's original text, so both
     * survive for later matching/cleanup.
     */
    fun parseRows(rows: List<String>, rawTextForStorage: String): ParsedReceipt {
        val rawLines = rows
            .map { it.trim() }
            .filter { it.isNotEmpty() }

        val consumed = mutableSetOf<Int>()

        // --- Shop (header, else website/loyalty evidence) ---
        val (shop, shopIndex) = findShop(rawLines)
        if (shopIndex >= 0) consumed.add(shopIndex)

        // --- Total + items, reconciled against each other ---
        // Try every total candidate: the interpretation whose
        // items add up to the total wins over wording tier
        // alone, so a mispaired price or a cash amount cannot
        // quietly become the total (or an item).
        val candidates = findTotalCandidates(rawLines, consumed)
        var bestTotal: TotalCandidate? = null
        var bestItems: List<ExtractedItem> = emptyList()
        var bestScore = Int.MIN_VALUE
        for (candidate in candidates) {
            val items = reconcile(
                extractItems(rawLines, consumed + candidate.index + candidate.consumedIndex, candidate),
                candidate.pence,
            )
            val sum = items.sumOf { it.line.pricePence ?: 0 }
            val score = when {
                items.isNotEmpty() && sum == candidate.pence -> 1000
                items.isNotEmpty() && kotlin.math.abs(sum - candidate.pence) <= 5 -> 500
                else -> 0
            } + candidate.tier * 10 + candidate.index
            if (score > bestScore) {
                bestScore = score
                bestTotal = candidate
                bestItems = items
            }
        }
        if (bestTotal == null) {
            // No total label read at all. If the items add up
            // exactly to a lone amount printed after them, that
            // amount is almost certainly the total whose label
            // OCR split away — adopt it and consume that row so
            // it cannot also appear as an item.
            val items = extractItems(rawLines, consumed, null)
            val sum = items.sumOf { it.line.pricePence ?: 0 }
            val inferred = if (items.isNotEmpty() && sum > 0) {
                rawLines.indices
                    .filter { it !in consumed && it > (items.maxOfOrNull { item -> item.index } ?: -1) }
                    .firstOrNull { index ->
                        val prices = findPrices(rawLines[index])
                        prices.lastOrNull()?.pence == sum &&
                            cleanItemText(
                                rawLines[index].substring(0, prices.last().range.first),
                            ).count { it.isLetter() } < 2
                    }
            } else {
                null
            }
            bestItems = items
            if (inferred != null) {
                bestTotal = TotalCandidate(tier = 0, index = inferred, consumedIndex = inferred, pence = sum)
            }
        }

        return ParsedReceipt(
            shop = shop,
            date = findDate(rawTextForStorage),
            totalPence = bestTotal?.pence,
            lines = bestItems.map { it.line }.take(MAX_LINES),
            rawText = rawTextForStorage,
        )
    }

    /**
     * Items are priced rows before the total (everything after
     * it is payment, loyalty promo and footer). A price-only
     * row pairs only with an item-like name on the immediately
     * preceding row or two — row reconstruction has already
     * rejoined true columns, so a long queue of waiting names
     * is header noise, not items (v1.2: that queue is exactly
     * how "SWedon" and the VAT line acquired item prices).
     */
    private fun extractItems(
        rawLines: List<String>,
        consumed: Set<Int>,
        total: TotalCandidate?,
    ): List<ExtractedItem> {
        val itemCutoff = if (total != null && total.index >= 2) {
            total.index
        } else {
            rawLines.size
        }
        val items = mutableListOf<ExtractedItem>()
        var pendingName: String? = null
        var pendingIndex = -1

        for (index in rawLines.indices) {
            if (index >= itemCutoff) break
            if (index in consumed) continue
            val line = rawLines[index]
            val norm = normWords(line)
            val lastPrice = findPrices(line).lastOrNull()

            if (lastPrice == null) {
                if (isItemLikeName(line, norm, index)) {
                    pendingName = cleanItemText(line)
                    pendingIndex = index
                } else {
                    pendingName = null
                }
                continue
            }

            val textPart = cleanItemText(line.substring(0, lastPrice.range.first))
            val waitingName = pendingName
            val isDiscount = lastPrice.pence < 0 &&
                discountPhrases.any { containsPhrase(norm, it) } &&
                !containsPhrase(norm, "CHANGE") &&
                !containsPhrase(norm, "TENDERED")

            when {
                isDiscount && textPart.count { it.isLetter() } >= 2 -> {
                    items.add(
                        ExtractedItem(
                            ReceiptLine(text = textPart, pricePence = lastPrice.pence),
                            index,
                            suspect = false,
                        ),
                    )
                }
                isAdminLine(line, norm, index) -> {
                    // Payment/admin/header row with a price on
                    // it (cash tendered/due included): never an
                    // item, whatever price got paired with it.
                }
                textPart.count { it.isLetter() } >= 2 -> {
                    items.add(
                        ExtractedItem(
                            ReceiptLine(text = textPart, pricePence = lastPrice.pence),
                            index,
                            suspect = isSuspectItem(textPart, lastPrice.pence, total),
                        ),
                    )
                }
                waitingName != null && index - pendingIndex <= 2 -> {
                    items.add(
                        ExtractedItem(
                            ReceiptLine(text = waitingName, pricePence = lastPrice.pence),
                            pendingIndex,
                            suspect = isSuspectItem(waitingName, lastPrice.pence, total),
                        ),
                    )
                }
                // else: a lone price with no nearby name — drop
                // it rather than inventing an item. This is what
                // keeps total/cash amounts out of the item list
                // when their labels OCR onto another row.
            }
            pendingName = null
        }
        return items
    }

    /** Header-like text, or a price no single item should carry. */
    private fun isSuspectItem(text: String, pence: Int, total: TotalCandidate?): Boolean {
        val norm = normWords(text)
        if (headerPhrases.any { containsPhrase(norm, it) }) return true
        if (adminPhrases.any { containsPhrase(norm, it) }) return true
        if (total != null && pence >= total.pence && total.pence > 0) return true
        return false
    }

    /**
     * If items overshoot the total, try dropping up to three
     * suspect items (header fragments, total/cash amounts that
     * slipped in as items) — but only when dropping them makes
     * the items add up to the total exactly. Otherwise the
     * list is left untouched for the review screen.
     */
    private fun reconcile(items: List<ExtractedItem>, totalPence: Int): List<ExtractedItem> {
        val sum = items.sumOf { it.line.pricePence ?: 0 }
        if (sum == totalPence || sum < totalPence) return items
        val suspects = items.filter { it.suspect }
        if (suspects.isEmpty()) return items
        val excess = sum - totalPence
        // Small search: subsets of up to 3 suspects.
        for (size in 1..minOf(3, suspects.size)) {
            val combo = IntArray(size) { it }
            while (true) {
                val chosen = combo.map { suspects[it] }
                if (chosen.sumOf { it.line.pricePence ?: 0 } == excess) {
                    return items - chosen.toSet()
                }
                var pos = size - 1
                while (pos >= 0 && combo[pos] == suspects.size - size + pos) pos--
                if (pos < 0) break
                combo[pos]++
                for (k in pos + 1 until size) combo[k] = combo[k - 1] + 1
            }
        }
        return items
    }

    // ---- Shop ----------------------------------------------------

    /** Returns shop name and the line index it came from (-1 if none). */
    private fun findShop(rawLines: List<String>): Pair<String?, Int> {
        for (index in rawLines.indices.take(6)) {
            val norm = normWords(rawLines[index])
            for ((canonical, aliases) in knownShops) {
                if (aliases.any { aliasMatches(norm, it) }) {
                    return canonical to index
                }
            }
        }
        // Header logo unreadable (v1.2: "M&S" garbled away):
        // website and loyalty lines anywhere on the receipt are
        // strong shop evidence — marksandspencer.com / Sparks
        // for M&S, clubcard for Tesco, nectar for Sainsbury's,
        // and any known shop name in a www./.com line.
        for (index in rawLines.indices) {
            val norm = normWords(rawLines[index])
            val squashed = norm.replace(" ", "")
            when {
                squashed.contains("MARKSANDSPENCER") ||
                    containsPhrase(norm, "SPARKS") -> return "M&S" to index
                containsPhrase(norm, "CLUBCARD") -> return "Tesco" to index
                containsPhrase(norm, "NECTAR") -> return "Sainsbury's" to index
            }
            if (containsPhrase(norm, "WWW") || squashed.contains("COM") ||
                squashed.contains("COUK")
            ) {
                for ((canonical, aliases) in knownShops) {
                    if (aliases.any { alias ->
                            alias.length >= 4 && squashed.contains(alias.replace(" ", ""))
                        }
                    ) {
                        return canonical to index
                    }
                }
            }
        }
        // No known shop: first plausible name line near the top —
        // mostly letters, no price/date/postcode, not a greeting
        // or address line. It is consumed either way, so it can
        // never also appear as an item.
        for (index in rawLines.indices.take(4)) {
            val line = rawLines[index]
            val norm = normWords(line)
            if (line.length in 3..40 &&
                line.count { it.isLetter() } >= 3 &&
                findPrices(line).isEmpty() &&
                numericDate.find(line) == null &&
                postcode.find(line.uppercase()) == null &&
                !isAdminLine(line, norm, index)
            ) {
                return line.trim().trimEnd('.', ',') to index
            }
        }
        return null to -1
    }

    private fun aliasMatches(normLine: String, alias: String): Boolean {
        if (normLine == alias) return true
        if (containsPhrase(normLine, alias)) return true
        // Fuzzy single-word alias: one OCR slip in a longer name
        // ("SAINSBURYS" read as "SAINSBURY5" is already handled by
        // normWords; this catches e.g. "MORRISONS" -> "MORRIS0NS"
        // variants and dropped letters).
        if (!alias.contains(' ') && alias.length >= 4) {
            return normLine.split(' ').any { token ->
                token.length >= 4 && editDistanceAtMostOne(token, alias)
            }
        }
        return false
    }

    private fun editDistanceAtMostOne(a: String, b: String): Boolean {
        if (a == b) return true
        if (kotlin.math.abs(a.length - b.length) > 1) return false
        var i = 0
        var j = 0
        var edits = 0
        while (i < a.length && j < b.length) {
            if (a[i] == b[j]) {
                i++; j++
            } else {
                edits++
                if (edits > 1) return false
                when {
                    a.length > b.length -> i++
                    b.length > a.length -> j++
                    else -> { i++; j++ }
                }
            }
        }
        if (i < a.length || j < b.length) edits++
        return edits <= 1
    }

    // ---- Total ---------------------------------------------------

    /**
     * Every plausible total, for reconciliation scoring in
     * [parseRows]. The amount may be on the label row itself
     * (normal after row reconstruction) or on an adjacent
     * price-only row when OCR split label and amount into
     * different blocks.
     */
    private fun findTotalCandidates(
        rawLines: List<String>,
        consumed: Set<Int>,
    ): List<TotalCandidate> {
        val candidates = mutableListOf<TotalCandidate>()
        for (index in rawLines.indices) {
            if (index in consumed) continue
            val norm = normWords(rawLines[index])
            val tier = totalTier(norm) ?: continue

            // Amount on the same line (last price wins, so
            // "Items: 9  Balance to Pay  £24.30" reads 24.30).
            val sameLine = findPrices(rawLines[index]).lastOrNull()
            if (sameLine != null && sameLine.pence > 0) {
                candidates.add(TotalCandidate(tier, index, index, sameLine.pence))
                continue
            }
            // Amount on an adjacent row (next row first, then
            // the row before, then two rows down), if that row
            // is just a price. A priced item row is never
            // stolen as the total amount.
            for (adjacent in listOf(index + 1, index - 1, index + 2)) {
                if (adjacent !in rawLines.indices || adjacent in consumed) continue
                val adjacentPrices = findPrices(rawLines[adjacent])
                val adjacentPrice = adjacentPrices.lastOrNull() ?: continue
                val adjacentText = cleanItemText(
                    rawLines[adjacent].substring(0, adjacentPrice.range.first),
                )
                if (adjacentPrice.pence > 0 &&
                    adjacentText.count { it.isLetter() } < 2
                ) {
                    candidates.add(
                        TotalCandidate(tier, index, adjacent, adjacentPrice.pence),
                    )
                    break
                }
            }
        }
        return candidates
    }

    /**
     * 3 = explicit amount-to-pay wording, 2 = plain TOTAL,
     * 1 = payment wording, null = not a total line.
     */
    private fun totalTier(norm: String): Int? {
        // Never a total, whatever else the line says.
        if (containsPhrase(norm, "SUBTOTAL") ||
            containsPhrase(norm, "SUB TOTAL") ||
            containsPhrase(norm, "TOTAL SAVING") ||
            containsPhrase(norm, "TOTAL SAVINGS") ||
            containsPhrase(norm, "TOTAL DISCOUNT") ||
            containsPhrase(norm, "TOTAL ITEMS") ||
            containsPhrase(norm, "TOTAL POINTS") ||
            containsPhrase(norm, "CHANGE") ||
            containsPhrase(norm, "TENDERED") ||
            containsPhrase(norm, "CASH DUE")
        ) {
            return null
        }
        val strong = listOf(
            "BALANCE TO PAY", "BALANCE DUE", "AMOUNT DUE",
            "TOTAL TO PAY", "TO PAY", "GRAND TOTAL", "TOTAL DUE",
            "PAYMENT DUE", "AMOUNT TO PAY",
        )
        if (strong.any { containsPhrase(norm, it) }) return 3
        // OCR variant T0TAL is normalised to TOTAL by normWords.
        if (containsPhrase(norm, "TOTAL")) return 2
        if (containsPhrase(norm, "CARD PAYMENT") ||
            containsPhrase(norm, "AMOUNT PAID") ||
            containsPhrase(norm, "PAYMENT")
        ) {
            return 1
        }
        return null
    }

    // ---- Line classification --------------------------------------

    private fun isAdminLine(line: String, norm: String, index: Int): Boolean {
        if (adminPhrases.any { containsPhrase(norm, it) }) return true
        if (headerPhrases.any { containsPhrase(norm, it) }) return true
        if (postcode.find(line.uppercase()) != null) return true
        if (numericDate.find(line) != null) return true
        if (timeOfDay.find(line) != null && line.count { it.isLetter() } < 6) return true
        if (longDigits.find(line) != null && line.count { it.isLetter() } < 4) return true
        return false
    }

    private fun isItemLikeName(line: String, norm: String, index: Int): Boolean {
        if (line.count { it.isLetter() } < 3) return false
        if (isAdminLine(line, norm, index)) return false
        // Quantity/unit-price workings, e.g. "2 @ 1.25" (priced,
        // so rarely here) or "2 x" on its own.
        if (Regex("""^\d+\s*[xX@]\s*$""").matches(line.trim())) return false
        return true
    }

    // ---- Prices and text cleaning ---------------------------------

    private fun findPrices(line: String): List<PriceHit> =
        priceRegex.findAll(line).mapNotNull { match ->
            val pounds = match.groupValues[2].toIntOrNull() ?: 0
            val pencePart = (match.groupValues[3].ifEmpty { match.groupValues[4] })
                .toIntOrNull() ?: return@mapNotNull null
            var value = pounds * 100 + pencePart
            if (match.groupValues[1] == "-" || match.groupValues[5] == "-") {
                value = -value
            }
            // Plausible receipt amount: 1p to £1,000.
            if (value == 0 || kotlin.math.abs(value) > 100_000) {
                null
            } else {
                PriceHit(match.range, value)
            }
        }.toList()

    private fun cleanItemText(raw: String): String {
        var text = raw.trim()
        // Leading item/barcode codes: "00872607 SCOT SPARK 2L".
        text = text.replace(Regex("""^\d{5,}\s+"""), "")
        // Leading markers and trailing punctuation. (No trailing
        // single-letter strip: abbreviated names like
        // "4PT ORG ENG W" and "BERRY BLISS B" end that way.)
        text = text.trimStart('*', '#', '-', ' ', '£')
        text = text.trimEnd('.', '-', ':', ' ', '£')
        return text.replace(Regex("""\s+"""), " ").trim()
    }

    /**
     * Uppercase words with OCR digit-for-letter confusions undone
     * inside words that contain a letter: T0TAL -> TOTAL,
     * TESC0 -> TESCO, SAINSBURY5 -> SAINSBURYS. Pure-number
     * tokens (prices, quantities) are left alone.
     */
    private fun normWords(line: String): String =
        // Strip diacritics first: real OCR read "VAT" as "VÂT",
        // which used to split into "V T" and slip past every
        // admin-phrase check (v1.2).
        Normalizer.normalize(line, Normalizer.Form.NFD)
            .replace(Regex("""\p{Mn}+"""), "")
            .uppercase()
            .replace(Regex("""[^A-Z0-9]+"""), " ")
            .trim()
            .split(' ')
            .filter { it.isNotEmpty() }
            .joinToString(" ") { token ->
                if (token.any { it.isLetter() }) {
                    token
                        .replace('0', 'O')
                        .replace('1', 'I')
                        .replace('5', 'S')
                        .replace('8', 'B')
                } else {
                    token
                }
            }

    private fun containsPhrase(normLine: String, phrase: String): Boolean =
        (" $normLine ").contains(" $phrase ")

    // ---- Date (unchanged from v1 — it worked) ----------------------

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
