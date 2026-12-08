package com.firat.groceryscanner.ui

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.firat.groceryscanner.data.StockRepository
import com.firat.groceryscanner.model.StockItem
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * M4 — the Stock screen's ViewModel.
 *
 * Stock is no longer view-only. This class owns:
 * - the voice-command loop on the Stock screen ("Start scanning",
 *   and use-up by voice — "I've used all the milk", "there's only
 *   half left"),
 * - matching a spoken item name to real stock (fuzzy, never a
 *   silent guess — ambiguous or missing means the phone asks),
 * - the edit / correct dialogs' state, and writing edits back
 *   through [StockRepository] so the list updates immediately,
 * - the session summary handed back after a scan session.
 *
 * Voice loop shape (same one-utterance pattern as M3's
 * [VoiceListener]): one listen at a time, a fresh recogniser per
 * listen, never continuous recording. The loop re-arms itself
 * while the Stock screen is showing and listening is on, and stops
 * the moment the screen leaves or Firat turns listening off.
 * The microphone is therefore only open while this screen is in
 * the foreground — never in the background, never while scanning.
 */
class StockViewModel(
    private val repository: StockRepository,
    private val voice: VoicePrompter,
    private val voiceListener: VoiceListener,
) : ViewModel() {

    var items by mutableStateOf<List<StockItem>>(emptyList())
        private set
    /**
     * M4 fix — true once the list has been loaded from a snapshot.
     * MainActivity groups the list from [items] only after this is
     * true; before that it groups from the snapshot, so the first
     * frame still shows stock instead of flashing empty.
     */
    var itemsLoaded by mutableStateOf(false)
        private set
    /** True while the command loop is armed and the mic may be open. */
    var listening by mutableStateOf(false)
        private set
    /** Last utterance heard, shown on screen so Firat can see what the phone heard. */
    var lastHeard by mutableStateOf<String?>(null)
        private set
    /** One-line status: confirmation, question, or "couldn't find it". */
    var voiceMessage by mutableStateOf<String?>(null)
        private set
    /** Set when a use-up matched two or more items equally well. */
    var disambiguation by mutableStateOf<Disambiguation?>(null)
        private set
    /** Item open in the edit dialog, if any. */
    var editingItem by mutableStateOf<StockItem?>(null)
        private set
    /** Item open in the correct-name dialog, if any. */
    var correctingItem by mutableStateOf<StockItem?>(null)
        private set
    /** Summary of the last scan session, shown after "Done scanning". */
    var sessionSummary by mutableStateOf<String?>(null)
        private set

    data class Disambiguation(
        val parsed: VoiceCommandParser.ParsedUseUp,
        val rawText: String,
        val candidates: List<StockItem>,
    )

    private var listenGeneration = 0
    private var pendingAmountItem: StockItem? = null
    private var pendingAmountParsed: VoiceCommandParser.ParsedUseUp? = null
    private var onStartScanning: (() -> Unit)? = null

    fun loadItems(newItems: List<StockItem>) {
        items = newItems
        itemsLoaded = true
    }

    fun showSessionSummary(summary: String?) {
        sessionSummary = summary
    }

    fun dismissSummary() {
        sessionSummary = null
    }

    // ---- Voice command loop ------------------------------------------------

    /** Start listening for "Start scanning" / use-up, on the Stock screen. */
    fun startListening(onStartScanning: () -> Unit) {
        this.onStartScanning = onStartScanning
        if (!voiceListener.canListen()) {
            voiceMessage = "Microphone isn't available — tap Start scanning instead."
            voice.speak("Microphone isn't available, so tap Start scanning instead.")
            return
        }
        if (listening) return
        listening = true
        voiceMessage = "Listening — say “Start scanning”, or “I've used all the milk”."
        armListen()
    }

    fun stopListening() {
        listenGeneration++
        listening = false
        voiceListener.stopListening()
        voiceMessage = null
    }

    private fun armListen() {
        if (!listening) return
        val generation = ++listenGeneration
        viewModelScope.launch {
            // Let any spoken prompt finish before opening the mic,
            // so the recogniser never hears the phone's own voice.
            delay(COMMAND_LISTEN_DELAY_MS)
            if (generation != listenGeneration || !listening) return@launch
            voiceListener.listenOnce(
                onResult = { text -> onHeard(text) },
                onNoResult = {
                    // Silence: re-arm quietly. The loop only ends
                    // when the screen leaves or Firat turns it off.
                    if (generation == listenGeneration && listening) armListen()
                },
            )
        }
    }

    private fun onHeard(text: String) {
        lastHeard = text
        if (!listening) return
        // A follow-up naming one of the disambiguation candidates.
        disambiguation?.let { pending ->
            val chosen = pending.candidates.firstOrNull {
                it.name.lowercase() in text.lowercase() ||
                    text.lowercase() in it.name.lowercase()
            }
            if (chosen != null) {
                disambiguation = null
                applyUseUp(chosen, pending.parsed, pending.rawText)
                if (listening) armListen()
                return
            }
        }
        // A follow-up giving the amount for a use-up with no amount.
        if (pendingAmountItem != null) {
            val item = pendingAmountItem!!
            val parsed = pendingAmountParsed!!
            val amount = parseAmountOnly(text.lowercase())
            if (amount != null) {
                pendingAmountItem = null
                pendingAmountParsed = null
                applyUseUpWithRemaining(item, amount, parsed)
                if (listening) armListen()
                return
            }
            voice.speak("Sorry — how much of the ${item.name} is left? Say all of it, half, or a number.")
            voiceMessage = "How much of the ${item.name} is left?"
            if (listening) armListen()
            return
        }
        // A fresh command supersedes a pending "did you mean" —
        // the card goes away instead of lingering under new input.
        disambiguation = null
        when (val command = VoiceCommandParser.parse(text)) {
            is VoiceCommandParser.Command.StartScanning -> {
                stopListening()
                onStartScanning?.invoke()
            }
            is VoiceCommandParser.Command.DoneScanning -> {
                voice.speak("You're not scanning right now.")
                voiceMessage = "You're not scanning right now."
                if (listening) armListen()
            }
            is VoiceCommandParser.Command.UseUp -> {
                resolveUseUp(command.parsed, text)
                if (listening) armListen()
            }
            VoiceCommandParser.Command.Unknown -> {
                voiceMessage = "I didn't catch that — try “Start scanning”."
                if (listening) armListen()
            }
        }
    }

    /** "all of it" / "half" / "a quarter" / a number, as a bare amount answer. */
    private fun parseAmountOnly(lower: String): Double? {
        if ("all" in lower || "everything" in lower || "whole" in lower ||
            "finished" in lower || "none" in lower || "nothing" in lower
        ) return 0.0
        if ("three quarter" in lower) return 0.75
        if ("quarter" in lower) return 0.25
        if ("third" in lower) return 1.0 / 3.0
        if ("half" in lower) return 0.5
        Regex("""\d+(?:\.\d+)?""").find(lower)?.value?.toDoubleOrNull()?.let { return it }
        return null
    }

    // ---- Use-up ------------------------------------------------------------

    private fun resolveUseUp(parsed: VoiceCommandParser.ParsedUseUp, rawText: String) {
        val candidates = matchCandidates(parsed.itemQuery, items)
        when {
            candidates.isEmpty() -> {
                voiceMessage = "I couldn't find “${parsed.itemQuery}” in your stock."
                voice.speak("I couldn't find ${parsed.itemQuery} in your stock.")
            }
            candidates.size > 1 -> {
                disambiguation = Disambiguation(parsed, rawText, candidates.map { it.first })
                val names = candidates.joinToString(" or ") { it.first.name }
                voiceMessage = "Did you mean $names?"
                voice.speak("Did you mean $names?")
            }
            else -> applyUseUp(candidates.single().first, parsed, rawText)
        }
    }

    /** Called from the disambiguation row when Firat taps an item. */
    fun chooseDisambiguation(item: StockItem) {
        val pending = disambiguation ?: return
        disambiguation = null
        applyUseUp(item, pending.parsed, pending.rawText)
    }

    fun dismissDisambiguation() {
        disambiguation = null
    }

    private fun applyUseUp(
        item: StockItem,
        parsed: VoiceCommandParser.ParsedUseUp,
        rawText: String,
    ) {
        val lower = rawText.lowercase()
        if (VoiceCommandParser.isUseAll(parsed, lower)) {
            repository.useUpItem(item, 0.0, "used all — by voice")
            items = items.filterNot { it.id == item.id }
            voiceMessage = "All the ${item.name} is used up."
            voice.speak("All the ${item.name} is used up.")
            return
        }
        parsed.remainingFraction?.let { fractionLeft ->
            applyUseUpWithRemaining(item, item.quantity * fractionLeft, parsed)
            return
        }
        parsed.countLeft?.let { count ->
            applyUseUpWithRemaining(item, count, parsed)
            return
        }
        parsed.countUsed?.let { count ->
            applyUseUpWithRemaining(item, (item.quantity - count).coerceAtLeast(0.0), parsed)
            return
        }
        // Heard the item, but no amount: ask, don't guess. The next
        // utterance is treated as the amount (see onHeard).
        pendingAmountItem = item
        pendingAmountParsed = parsed
        voiceMessage = "How much of the ${item.name} is left?"
        voice.speak("How much of the ${item.name} is left? Say all of it, half, or a number.")
    }

    private fun applyUseUpWithRemaining(
        item: StockItem,
        remaining: Double,
        parsed: VoiceCommandParser.ParsedUseUp,
    ) {
        val updated = repository.useUpItem(item, remaining, "by voice: ${parsed.itemQuery}")
        items = if (updated == null) {
            items.filterNot { it.id == item.id }
        } else {
            items.map { if (it.id == item.id) updated else it }
        }
        if (updated == null) {
            voiceMessage = "All the ${item.name} is used up."
            voice.speak("All the ${item.name} is used up.")
        } else {
            val left = formatQuantity(updated.quantity)
            voiceMessage = "$left of the ${item.name} left."
            voice.speak("$left of the ${item.name} left.")
        }
    }

    /**
     * Fuzzy match, best first. Exact name wins outright; otherwise
     * every query word found in the name scores, with a small bonus
     * for a brand match. Words are compared stemmed (a trailing "s"
     * is ignored), so "milk" matches "milks" and "egg" matches
     * "eggs". Two or more items within [AMBIGUITY_MARGIN] of the
     * top score count as ambiguous — the phone asks, never guesses.
     */
    fun matchCandidates(query: String, stock: List<StockItem>): List<Pair<StockItem, Int>> {
        val q = query.lowercase().trim()
        if (q.isBlank()) return emptyList()
        val qWords = q.split(" ").map { stem(it) }.filter { it.isNotBlank() }
        val scored = stock.map { item ->
            val name = item.name.lowercase()
            val nameWords = name.split(" ").map { stem(it) }
            var score = 0
            if (name == q) score = 100
            if (qWords.isNotEmpty() && qWords.all { it in nameWords }) score = maxOf(score, 80)
            score += qWords.count { it in nameWords } * 20
            if (item.brand != null && qWords.any { it in item.brand.lowercase() }) score += 10
            if (qWords.any { it in name }) score = maxOf(score, 20)
            item to score
        }.filter { it.second >= 40 }
            .sortedByDescending { it.second }
        if (scored.isEmpty()) return emptyList()
        val top = scored.first().second
        return scored.filter { it.second >= top - AMBIGUITY_MARGIN }
    }

    private fun stem(word: String): String {
        val w = word.trim(',', '.', '\'')
        return if (w.length > 3 && w.endsWith("s")) w.dropLast(1) else w
    }

    // ---- Edit / correct / delete -------------------------------------------

    fun openEdit(item: StockItem) {
        editingItem = item
    }

    fun closeEdit() {
        editingItem = null
    }

    fun saveEdit(updated: StockItem) {
        repository.updateItem(updated)
        items = items.map { if (it.id == updated.id) updated else it }
        editingItem = null
        voiceMessage = "${updated.name} updated."
        voice.speak("${updated.name} updated.")
    }

    fun deleteItem(item: StockItem) {
        repository.deleteItem(item)
        items = items.filterNot { it.id == item.id }
        editingItem = null
        voiceMessage = "${item.name} removed from stock."
        voice.speak("${item.name} removed from stock.")
    }

    /** "Mark used up" from the edit dialog — same path as voice use-up. */
    fun markUsedUp(item: StockItem) {
        repository.useUpItem(item, 0.0, "marked used up in Stock")
        items = items.filterNot { it.id == item.id }
        editingItem = null
        voiceMessage = "All the ${item.name} is used up."
        voice.speak("All the ${item.name} is used up.")
    }

    fun openCorrect(item: StockItem) {
        correctingItem = item
    }

    fun closeCorrect() {
        correctingItem = null
    }

    /**
     * Save a name / brand correction. The barcode memory is updated
     * in the repository, so the next scan of this barcode comes back
     * with the corrected name — the M&S bread lesson, fixed once.
     */
    fun saveCorrection(item: StockItem, name: String, brand: String?) {
        val updated = repository.correctProduct(item, name, brand)
        items = items.map { if (it.id == item.id) updated else it }
        correctingItem = null
        voiceMessage = "Corrected to $name — I'll remember that for next time."
        voice.speak("Corrected to $name. I'll remember that for next time.")
    }

    override fun onCleared() {
        listenGeneration++
        voiceListener.stopListening()
        super.onCleared()
    }

    companion object {
        /** Wait for the spoken prompt to finish before opening the mic. */
        private const val COMMAND_LISTEN_DELAY_MS = 1_500L
        /** Two matches this close together count as ambiguous. */
        private const val AMBIGUITY_MARGIN = 20
    }
}

class StockViewModelFactory(
    private val repository: StockRepository,
    private val voice: VoicePrompter,
    private val voiceListener: VoiceListener,
) : ViewModelProvider.Factory {
    @Suppress("UNCHECKED_CAST")
    override fun <T : ViewModel> create(modelClass: Class<T>): T {
        if (modelClass.isAssignableFrom(StockViewModel::class.java)) {
            return StockViewModel(repository, voice, voiceListener) as T
        }
        throw IllegalArgumentException("Unknown ViewModel class: ${modelClass.name}")
    }
}

private fun formatQuantity(q: Double): String =
    if (q == q.toLong().toDouble()) q.toLong().toString() else q.toString()
