package com.firat.groceryscanner.ui

/**
 * M4 — spoken commands, pure Kotlin (no Android dependency).
 *
 * Turns one recognised utterance into a command. The recogniser
 * returns plain text; this class decides what Firat meant. It never
 * guesses silently about *which item* a use-up refers to — that
 * decision lives in [StockViewModel], which asks Firat when the
 * match is ambiguous or missing.
 *
 * Commands understood:
 * - "start scanning" — open / start a scan session.
 * - "done scanning" / "stop scanning" / "finish scanning" — end it.
 * - "I've used all the milk" / "I've used the milk" / "used up the
 *   milk" — use-up, whole item.
 * - "there's only half left" / "there's only half the milk left" /
 *   "half the milk left" — use-up, a fraction left (see below).
 * - "I've used a quarter of the squash" — use-up, a fraction used.
 *
 * Use-up amounts. Firat talks about what is LEFT ("there's only
 * half left") and about what he USED ("I've used half the milk").
 * Both are parsed, and the two mean opposite things, so the parser
 * keeps them distinct:
 * - [UseUp.fractionLeft] — e.g. "half left" means half REMAINS.
 * - [UseUp.fractionUsed] — e.g. "used half" means half is GONE.
 * "Used all" / "finished" / "used up" means nothing remains.
 * A bare number ("used 2 of the eggs", "3 left") is a count used /
 * left. Word numbers ("two", "half", "a quarter") are understood.
 */
object VoiceCommandParser {

    sealed class Command {
        object StartScanning : Command()
        object DoneScanning : Command()
        data class UseUp(val parsed: ParsedUseUp) : Command()
        object Unknown : Command()
    }

    /** What was said, before it is matched against real stock. */
    data class ParsedUseUp(
        /** The words describing the item, e.g. "milk", "robinsons squash". */
        val itemQuery: String,
        /** Fraction of the item that REMAINS, 0.0..1.0, if stated as "left". */
        val fractionLeft: Double? = null,
        /** Fraction of the item that was USED, 0.0..1.0, if stated as "used". */
        val fractionUsed: Double? = null,
        /** A count that remains / was used, when Firat gave a number. */
        val countLeft: Double? = null,
        val countUsed: Double? = null,
    ) {
        /** Fraction remaining after this use-up, if it can be worked out. */
        val remainingFraction: Double?
            get() = fractionLeft ?: fractionUsed?.let { 1.0 - it }
    }

    private val NUMBER_WORDS = mapOf(
        "one" to 1.0, "two" to 2.0, "three" to 3.0, "four" to 4.0,
        "five" to 5.0, "six" to 6.0, "seven" to 7.0, "eight" to 8.0,
        "nine" to 9.0, "ten" to 10.0, "eleven" to 11.0, "twelve" to 12.0,
        "half" to 0.5, "quarter" to 0.25,
    )

    fun parse(text: String): Command {
        val lower = text.lowercase().trim()
        if (lower.isBlank()) return Command.Unknown
        if ("start scanning" in lower || "start scan" in lower) return Command.StartScanning
        if ("done scanning" in lower || "stop scanning" in lower ||
            "finish scanning" in lower || "finished scanning" in lower
        ) return Command.DoneScanning
        parseUseUp(lower)?.let { return Command.UseUp(it) }
        return Command.Unknown
    }

    /**
     * A use-up is any utterance about using, finishing, or having
     * some left of something. Returns null when it is not a use-up
     * at all, so the caller can treat it as an unknown command
     * instead of a half-understood one.
     */
    fun parseUseUp(lower: String): ParsedUseUp? {
        val hasUseVerb = listOf(
            "used", "use up", "used up", "finished", "finish",
            "gone", "left", "remaining", "remains", "only",
        ).any { it in lower }
        if (!hasUseVerb) return null
        // "only half left" / "half left" — a fraction remains.
        val leftFraction = fractionWord(lower, "left")
        // "used half" / "used a quarter" — a fraction was used.
        val usedFraction = fractionWord(lower, "used")
        val count = numberIn(lower)
        val query = extractItemQuery(lower)
        if (query.isBlank()) return null
        return ParsedUseUp(
            itemQuery = query,
            fractionLeft = leftFraction,
            fractionUsed = usedFraction,
            countLeft = if (leftFraction == null && "left" in lower) count else null,
            countUsed = if (usedFraction == null && "used" in lower) count else null,
        )
    }

    /**
     * "all" / "everything" / "the whole thing" / "finished it" /
     * "used it up" with no fraction and no count means nothing left.
     */
    fun isUseAll(parsed: ParsedUseUp, rawLower: String): Boolean {
        if (parsed.remainingFraction == 0.0) return true
        if (parsed.fractionLeft == null && parsed.fractionUsed == null &&
            parsed.countLeft == null && parsed.countUsed == null
        ) {
            return listOf("all", "everything", "whole", "finished", "used up", "gone")
                .any { it in rawLower }
        }
        return false
    }

    /** "half" / "a quarter" / "three quarters" near [anchor] ("left"/"used"). */
    private fun fractionWord(lower: String, anchor: String): Double? {
        val idx = lower.indexOf(anchor)
        if (idx < 0) return null
        // Look at the words just before the anchor, and just after it.
        val before = lower.substring(0, idx).trim().split(" ").takeLast(3)
        val after = lower.substring(idx + anchor.length).trim().split(" ").take(2)
        val near = (before + after).map { it.trim(',', '.') }
        if ("three" in near && "quarter" in near) return 0.75
        if ("quarter" in near) return 0.25
        if ("third" in near) return 1.0 / 3.0
        if ("half" in near) return 0.5
        return null
    }

    /** A digit ("2") or a number word ("two") anywhere in the text. */
    private fun numberIn(lower: String): Double? {
        Regex("""\d+(?:\.\d+)?""").find(lower)?.value?.toDoubleOrNull()?.let { return it }
        return lower.split(" ").firstNotNullOfOrNull { NUMBER_WORDS[it.trim(',', '.')] }
    }

    /**
     * Strip the command scaffolding and leave the item words.
     * "i've used all the milk" -> "milk"; "there's only half the
     * robinsons squash left" -> "robinsons squash".
     */
    private fun extractItemQuery(lower: String): String {
        var s = lower
        val stripPhrases = listOf(
            "i've used", "i have used", "i used", "i've finished", "i have finished",
            "i finished", "we've used", "we used", "there's only", "there is only",
            "there are only", "there's", "there is", "used up", "use up", "used",
            "finished", "finish", "all of", "all the", "the whole", "everything",
            "half of", "half the", "half", "a quarter of", "quarter of", "a quarter",
            "quarter", "three quarters of", "three quarters", "a third of", "third of",
            "only", "left", "remaining", "remains", "gone", "of the", "of",
        )
        // Longest first, so "i've used" goes before "used".
        stripPhrases.sortedByDescending { it.length }.forEach { phrase ->
            s = s.replace(phrase, " ")
        }
        // Drop a stray leading number ("2 of the eggs" -> "eggs").
        s = s.replace(Regex("""^\s*\d+(?:\.\d+)?\s+"""), " ")
        // Drop number words left at the edges.
        val words = s.split(" ").map { it.trim(',', '.') }.filter { it.isNotBlank() }
            .filterNot { it in setOf("the", "a", "an", "it", "them", "some", "my") }
            .filterNot { NUMBER_WORDS.containsKey(it) }
        return words.joinToString(" ")
    }
}
