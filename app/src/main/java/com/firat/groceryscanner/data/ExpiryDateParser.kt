package com.firat.groceryscanner.data

import java.time.LocalDate

/**
 * M3 — expiry-date parsing, shared by the OCR path and the spoken
 * voice-fallback path. Pure Kotlin, no Android dependency.
 *
 * Trust rule (Scope p.5): the system never guesses silently. A date
 * is only accepted when it parses cleanly AND is plausible:
 *   - year in 2025..2035 (a date outside that window is a misread,
 *     e.g. "2026" read as "2028" is still in range, but "1826" is not),
 *   - a real calendar date (31 February, month 13, day 0 all fail),
 *   - not in the past — a date before today is treated as NO
 *     confident date, never saved as valid stock (the scope says
 *     past expiry means assumed no longer in stock).
 * Anything else returns null, and the caller falls back — first to
 * the voice prompt, then to the auto-estimate, always flagged.
 *
 * UK day-first throughout: 15/12/2026 is 15 December, never
 * 12 December. The one exception is a numeric date where the
 * second number cannot be a month (e.g. 12/25/2026 on imported
 * packaging): then day/month are tried swapped, once.
 */
object ExpiryDateParser {

    private val MONTHS = mapOf(
        "jan" to 1, "january" to 1,
        "feb" to 2, "february" to 2,
        "mar" to 3, "march" to 3,
        "apr" to 4, "april" to 4,
        "may" to 5,
        "jun" to 6, "june" to 6,
        "jul" to 7, "july" to 7,
        "aug" to 8, "august" to 8,
        "sep" to 9, "sept" to 9, "september" to 9,
        "oct" to 10, "october" to 10,
        "nov" to 11, "november" to 11,
        "dec" to 12, "december" to 12,
    )

    /** Words the voice recogniser may return instead of digits. */
    private val NUMBER_WORDS = mapOf(
        "one" to 1, "two" to 2, "three" to 3, "four" to 4, "five" to 5,
        "six" to 6, "seven" to 7, "eight" to 8, "nine" to 9, "ten" to 10,
        "eleven" to 11, "twelve" to 12, "thirteen" to 13, "fourteen" to 14,
        "fifteen" to 15, "sixteen" to 16, "seventeen" to 17, "eighteen" to 18,
        "nineteen" to 19, "twenty" to 20, "thirty" to 30,
        "twenty-one" to 21, "twenty-two" to 22, "twenty-three" to 23,
        "twenty-four" to 24, "twenty-five" to 25, "twenty-six" to 26,
        "twenty-seven" to 27, "twenty-eight" to 28, "twenty-nine" to 29,
        "thirty-one" to 31,
        "first" to 1, "second" to 2, "third" to 3, "fourth" to 4, "fifth" to 5,
        "sixth" to 6, "seventh" to 7, "eighth" to 8, "ninth" to 9, "tenth" to 10,
        "eleventh" to 11, "twelfth" to 12, "thirteenth" to 13, "fourteenth" to 14,
        "fifteenth" to 15, "sixteenth" to 16, "seventeenth" to 17,
        "eighteenth" to 18, "nineteenth" to 19, "twentieth" to 20,
        "twenty-first" to 21, "twenty-second" to 22, "twenty-third" to 23,
        "twenty-fourth" to 24, "twenty-fifth" to 25, "twenty-sixth" to 26,
        "twenty-seventh" to 27, "twenty-eighth" to 28, "twenty-ninth" to 29,
        "thirtieth" to 30, "thirty-first" to 31,
    )

    private val LABEL_WORDS = listOf(
        "best before", "best before end", "use by", "bbe", "expiry", "expires",
        "exp", "display until", "best by",
    )

    private val MONTH_NAME = MONTHS.keys.joinToString("|") { Regex.escape(it) }

    /** 15/12/2026, 15-12-2026, 15.12.2026 — day first. Spaces
     * around the separators are tolerated ("15 / 12 / 2026"). */
    private val NUMERIC_DATE = Regex("""(\d{1,2})\s*[/\-.]\s*(\d{1,2})\s*[/\-.]\s*(\d{2,4})""")
    /** 2026-12-15 (ISO, rare on packaging, but unambiguous). */
    private val ISO_DATE = Regex("""(\d{4})-(\d{1,2})-(\d{1,2})""")
    /** 15 Dec 2026, 15th December 2026, 12 Dec. 26. */
    private val DAY_MONTH_YEAR =
        Regex("""(\d{1,2})(?:st|nd|rd|th)?\s*($MONTH_NAME)\.?\s*(\d{2,4})""", RegexOption.IGNORE_CASE)
    /** December 15th 2026, Dec 15, 2026. */
    private val MONTH_DAY_YEAR =
        Regex("""($MONTH_NAME)\.?\s*(\d{1,2})(?:st|nd|rd|th)?\s*,?\s*(\d{2,4})""", RegexOption.IGNORE_CASE)
    /** 15 Dec / December 15 — no year (spoken only, see parseSpoken). */
    private val DAY_MONTH_NO_YEAR =
        Regex("""(\d{1,2})(?:st|nd|rd|th)?\s*($MONTH_NAME)\.?""", RegexOption.IGNORE_CASE)
    private val MONTH_DAY_NO_YEAR =
        Regex("""($MONTH_NAME)\.?\s*(\d{1,2})(?:st|nd|rd|th)?""", RegexOption.IGNORE_CASE)
    /** 15/12 — day/month, no year (spoken only). The lookahead
     * makes sure this does not match the first two numbers of a
     * full date such as 15/12/2026. */
    private val NUMERIC_NO_YEAR = Regex("""(\d{1,2})\s*[/\-.]\s*(\d{1,2})(?!\s*[/\-.]\s*\d)""")

    /**
     * Tokens that already look like a date with separators, allowing
     * the usual OCR confusions inside them: "12/12/2O26",
     * "l5/12/2026". Only O/o -> 0 and l/I -> 1 are repaired, and only
     * inside such a token, so ordinary words are never mangled.
     */
    private val OCR_DATE_TOKEN = Regex("""[0-9OolI]{1,2}[/\-.][0-9OolI]{1,2}[/\-.][0-9OolI]{2,4}""")

    private fun normaliseOcrDigits(text: String): String =
        OCR_DATE_TOKEN.replace(text) { match ->
            match.value
                .replace('O', '0').replace('o', '0')
                .replace('l', '1').replace('I', '1')
        }

    private fun fullYear(year: Int): Int = if (year < 100) 2000 + year else year

    /**
     * One plausibility gate for every parsed date. Returns the date
     * only if the year is in range, the day/month are real, and the
     * date is not in the past.
     */
    private fun validDate(day: Int, month: Int, year: Int, today: LocalDate): LocalDate? {
        val y = fullYear(year)
        if (y < 2025 || y > 2035) return null
        val date = try {
            LocalDate.of(y, month, day)
        } catch (e: Exception) {
            return null // e.g. 31 February, month 13, day 0
        }
        if (date.isBefore(today)) return null
        return date
    }

    private fun monthNumber(name: String): Int? = MONTHS[name.lowercase().trimEnd('.')]

    /**
     * Every date found in one piece of text, with a score. Numeric
     * dates are tried day-first, then swapped once when the second
     * number cannot be a month.
     */
    private fun findDatesIn(text: String, today: LocalDate, allowNoYear: Boolean): List<Pair<LocalDate, Int>> {
        val found = mutableListOf<Pair<LocalDate, Int>>()
        for (match in NUMERIC_DATE.findAll(text)) {
            val first = match.groupValues[1].toIntOrNull() ?: continue
            val second = match.groupValues[2].toIntOrNull() ?: continue
            val year = match.groupValues[3].toIntOrNull() ?: continue
            validDate(first, second, year, today)?.let { found += it to 0 }
                ?: validDate(second, first, year, today)?.let { found += it to 0 }
        }
        for (match in ISO_DATE.findAll(text)) {
            val year = match.groupValues[1].toIntOrNull() ?: continue
            val month = match.groupValues[2].toIntOrNull() ?: continue
            val day = match.groupValues[3].toIntOrNull() ?: continue
            validDate(day, month, year, today)?.let { found += it to 0 }
        }
        for (match in DAY_MONTH_YEAR.findAll(text)) {
            val day = match.groupValues[1].toIntOrNull() ?: continue
            val month = monthNumber(match.groupValues[2]) ?: continue
            val year = match.groupValues[3].toIntOrNull() ?: continue
            validDate(day, month, year, today)?.let { found += it to 0 }
        }
        for (match in MONTH_DAY_YEAR.findAll(text)) {
            val month = monthNumber(match.groupValues[1]) ?: continue
            val day = match.groupValues[2].toIntOrNull() ?: continue
            val year = match.groupValues[3].toIntOrNull() ?: continue
            validDate(day, month, year, today)?.let { found += it to 0 }
        }
        if (allowNoYear) {
            for (match in DAY_MONTH_NO_YEAR.findAll(text)) {
                val day = match.groupValues[1].toIntOrNull() ?: continue
                val month = monthNumber(match.groupValues[2]) ?: continue
                validDate(day, month, today.year, today)?.let { found += it to 0 }
                    ?: validDate(day, month, today.year + 1, today)?.let { found += it to 0 }
            }
            for (match in MONTH_DAY_NO_YEAR.findAll(text)) {
                val month = monthNumber(match.groupValues[1]) ?: continue
                val day = match.groupValues[2].toIntOrNull() ?: continue
                validDate(day, month, today.year, today)?.let { found += it to 0 }
                    ?: validDate(day, month, today.year + 1, today)?.let { found += it to 0 }
            }
            for (match in NUMERIC_NO_YEAR.findAll(text)) {
                val first = match.groupValues[1].toIntOrNull() ?: continue
                val second = match.groupValues[2].toIntOrNull() ?: continue
                validDate(first, second, today.year, today)?.let { found += it to 0 }
                    ?: validDate(first, second, today.year + 1, today)?.let { found += it to 0 }
            }
        }
        return found
    }

    /**
     * OCR text from one camera frame. Dates on (or just after) a
     * "Best before" / "Use by" / "Expiry" line win over any other
     * date on the pack; with no label, the latest plausible date
     * wins — the expiry date is normally the later of the dates
     * printed (packed date vs. best-before date). Returns null when
     * nothing plausible is found.
     */
    fun parseOcr(text: String, today: LocalDate = LocalDate.now()): LocalDate? {
        val cleaned = normaliseOcrDigits(text)
        val lines = cleaned.lines()
        val scored = mutableListOf<Pair<LocalDate, Int>>()
        for ((index, line) in lines.withIndex()) {
            val lower = line.lowercase()
            var score = 0
            if (LABEL_WORDS.any { it in lower }) score = 3
            if (index > 0 && LABEL_WORDS.any { it in lines[index - 1].lowercase() }) score = maxOf(score, 2)
            for ((date, _) in findDatesIn(line, today, allowNoYear = false)) {
                scored += date to score
            }
        }
        if (scored.isEmpty()) {
            // No date on any single line (OCR may have split the date
            // across lines): try the whole block as one string.
            return findDatesIn(cleaned, today, allowNoYear = false)
                .maxByOrNull { it.first }?.first
        }
        return scored
            .sortedWith(compareByDescending<Pair<LocalDate, Int>> { it.second }.thenByDescending { it.first })
            .firstOrNull()?.first
    }

    /**
     * A spoken date, e.g. "15 December", "15th of December 2026",
     * "December 15th", "15 / 12 / 2026", "fifteenth of December".
     * The recogniser usually returns digits, but day words
     * ("fifteenth") and year words ("twenty twenty-six") are handled
     * too. A date with no year is taken to be this year, or next
     * year if this year's date has already passed. Returns null when
     * nothing plausible is heard — the caller re-asks once, then
     * estimates, never saving a guessed date.
     */
    fun parseSpoken(text: String, today: LocalDate = LocalDate.now()): LocalDate? {
        var cleaned = text.lowercase()
            .replace(" slash ", "/")
            .replace(" stroke ", "/")
            .replace(",", " ")
            .replace(" of ", " ")
            .trim()
        // "15 12 2026" (numbers with no separators at all) -> "15/12/2026".
        cleaned = Regex("""(\d{1,2}) +(\d{1,2}) +(\d{2,4})""").replace(cleaned, "$1/$2/$3")
        if (cleaned.isBlank()) return null
        val digitised = wordsToDigits(cleaned)
        // 1. An explicit year, digits as spoken ("15 December 2026").
        for (candidate in listOf(cleaned, digitised)) {
            findDatesIn(candidate, today, allowNoYear = false).firstOrNull()?.let { return it.first }
        }
        // 2. No year at all: this year, or next year if it has passed.
        // Skipped when a year WAS mentioned but failed validation
        // (e.g. "15 January 2026" heard in December 2026): rolling
        // that forward to 2027 would save a date Firat never said.
        if (!mentionsYear(cleaned) && !mentionsYear(digitised)) {
            for (candidate in listOf(cleaned, digitised)) {
                findDatesIn(candidate, today, allowNoYear = true).firstOrNull()?.let { return it.first }
            }
        }
        return null
    }

    /** True when the text contains a date pattern that carries a year. */
    private fun mentionsYear(text: String): Boolean =
        NUMERIC_DATE.containsMatchIn(text) ||
            ISO_DATE.containsMatchIn(text) ||
            DAY_MONTH_YEAR.containsMatchIn(text) ||
            MONTH_DAY_YEAR.containsMatchIn(text)

    /**
     * Turns day words ("fifteenth", "twenty-one") into digits and
     * folds a spoken year ("twenty twenty-six", "two thousand
     * twenty six") into a 4-digit year. Only the patterns below are
     * recognised; anything else is left alone and simply fails to
     * parse, which the caller treats as "didn't catch that".
     */
    private fun wordsToDigits(text: String): String {
        var result = text
        // Longest words first: "twenty-one" must be replaced before
        // "twenty", or \btwenty\b would match inside it ("20-one").
        for ((word, number) in NUMBER_WORDS.entries.sortedByDescending { it.key.length }) {
            result = result.replace(Regex("""\b$word\b"""), number.toString())
        }
        // "twenty twenty six" -> the digit form is "20 20 6": fold it.
        result = Regex("""\b20 20 (\d)\b""").replace(result, "202$1")
        result = Regex("""\b20 (\d{2})\b""").replace(result, "20$1")
        // "two thousand twenty six" -> digit form "2 thousand 20 6".
        result = Regex("""\b2 thousand 20 (\d)\b""").replace(result, "202$1")
        result = Regex("""\b2 thousand (\d{2})\b""").replace(result, "20$1")
        return result
    }
}
