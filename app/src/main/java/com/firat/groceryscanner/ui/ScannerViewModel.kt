package com.firat.groceryscanner.ui

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.firat.groceryscanner.data.OpenFoodFactsClient
import com.firat.groceryscanner.data.ScanHistory
import com.firat.groceryscanner.data.StockRepository
import com.firat.groceryscanner.model.LocationRule
import com.firat.groceryscanner.model.StockItem
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * Scan session state machine.
 *
 * Phases: READY ("Show me the barcode") -> LOOKING_UP (barcode read,
 * Open Food Facts lookup running) -> READING_EXPIRY ("Show me the
 * expiry date", ML Kit text recognition) -> CONFIRMED (item saved,
 * shown on screen, spoken aloud) -> READY again, immediately, with
 * no tap.
 *
 * Voice input was removed on 2026-12-15 (Firat's decision: voice
 * control was too ambitious). Spoken prompts stay: the phone still
 * tells Firat what to show next. Starting and ending a session are
 * taps ("Start scanning" / "Done scanning"); barcode and expiry
 * capture stay hands-free auto-capture. If OCR cannot read a date
 * within the 12s window, the expiry is auto-estimated and flagged
 * ESTIMATED straight away — there is no listening phase and no
 * silence wait.
 *
 * Trust rule (Scope p.5): a date is never saved unless it was read
 * confidently, or — failing that — explicitly estimated and flagged
 * ESTIMATED. A low-confidence date is never saved silently.
 */
class ScannerViewModel(
    private val repository: StockRepository,
    private val lookup: OpenFoodFactsClient,
    private val history: ScanHistory,
    private val voice: VoicePrompter,
) : ViewModel() {

    enum class Phase { READY, LOOKING_UP, READING_EXPIRY, CONFIRMED }

    var phase by mutableStateOf(Phase.READY)
        private set
    var prompt by mutableStateOf("Show me the barcode")
        private set
    var lastItem by mutableStateOf<StockItem?>(null)
        private set
    var lastProduct by mutableStateOf<OpenFoodFactsClient.ProductInfo?>(null)
        private set
    /** The product whose expiry date is being read, if any. */
    var pendingProduct by mutableStateOf<OpenFoodFactsClient.ProductInfo?>(null)
        private set
    var scannedCount by mutableStateOf(0)
        private set
    var coaching by mutableStateOf<String?>(null)
        private set
    /**
     * Summary of the session just ended, built by [onDone]: how many
     * items, what went where, and how many dates were estimated. The
     * screen reads it after onDone() and hands it to Stock, where it
     * is shown (and spoken) once.
     */
    var lastSessionSummary by mutableStateOf<String?>(null)
        private set
    /**
     * Set by [onDone] (tap) so the screen navigates back to Stock
     * exactly once. The screen clears it with [acknowledgeSessionEnd].
     */
    var sessionEnded by mutableStateOf(false)
        private set

    private var rules: List<LocationRule> = emptyList()
    private var existingItems: List<StockItem> = emptyList()
    private val savedThisSession = mutableListOf<StockItem>()
    private var lastActivityAtMs = System.currentTimeMillis()
    private var lastCoachedAtMs = 0L
    private var coachIndex = 0
    private var lastFailedBarcode: String? = null
    private var lastFailedAtMs = 0L

    private var pendingBarcode: String? = null
    private var expiryTimeoutJob: Job? = null

    fun startSession(rules: List<LocationRule>, existingItems: List<StockItem>) {
        this.rules = rules
        this.existingItems = existingItems
        lastActivityAtMs = System.currentTimeMillis()
        sessionEnded = false
        lastSessionSummary = null
        voice.speak("Ready. Show me the first barcode.")
    }

    /** Called by the analyser with a barcode confirmed in two frames. */
    fun onBarcode(barcode: String) {
        lastActivityAtMs = System.currentTimeMillis()
        if (phase != Phase.READY) return
        if (barcode == lastFailedBarcode &&
            System.currentTimeMillis() - lastFailedAtMs < FAILED_RETRY_MS
        ) return
        coaching = null
        phase = Phase.LOOKING_UP
        prompt = "Looking that up…"
        viewModelScope.launch {
            val info = history.lookup(barcode)
                ?: lookup.lookup(barcode)?.also { history.remember(barcode, it) }
            if (info == null) {
                lastFailedBarcode = barcode
                lastFailedAtMs = System.currentTimeMillis()
                phase = Phase.READY
                prompt = "Show me the barcode"
                voice.speak("I couldn't look that one up. Try the next item.")
                return@launch
            }
            enterExpiryPhase(info, barcode)
        }
    }

    /**
     * The date is read AFTER the barcode, hands-free. The screen
     * switches its analyser to text recognition when this phase
     * starts. If no confident date arrives within
     * [EXPIRY_TIMEOUT_MS], the item is saved with an auto-estimated
     * expiry, flagged ESTIMATED.
     */
    private fun enterExpiryPhase(info: OpenFoodFactsClient.ProductInfo, barcode: String) {
        pendingProduct = info
        pendingBarcode = barcode
        coaching = null
        lastCoachedAtMs = 0L
        coachIndex = 0
        phase = Phase.READING_EXPIRY
        prompt = "Show me the expiry date"
        lastActivityAtMs = System.currentTimeMillis()
        voice.speak("Show me the expiry date.")
        expiryTimeoutJob?.cancel()
        expiryTimeoutJob = viewModelScope.launch {
            delay(EXPIRY_TIMEOUT_MS)
            if (phase == Phase.READING_EXPIRY) {
                val pending = pendingProduct ?: return@launch
                val pendingCode = pendingBarcode ?: return@launch
                saveItem(pending, pendingCode, realDate = null)
            }
        }
    }

    /** Called by the analyser with a date confirmed in two frames. */
    fun onExpiryDate(date: LocalDate) {
        if (phase != Phase.READING_EXPIRY) return
        val info = pendingProduct ?: return
        val barcode = pendingBarcode ?: return
        expiryTimeoutJob?.cancel()
        saveItem(info, barcode, realDate = date)
    }

    /**
     * Save the pending item. A real date (read by OCR) is saved with
     * expiryEstimated=false; a null date means the v9 auto-estimate,
     * always flagged ESTIMATED and always said out loud as an
     * estimate — never silently.
     */
    private fun saveItem(
        info: OpenFoodFactsClient.ProductInfo,
        barcode: String,
        realDate: LocalDate?,
    ) {
        // Guard against a double save (OCR read racing the timeout).
        if (phase == Phase.CONFIRMED) return
        expiryTimeoutJob?.cancel()
        val item = repository.addScannedItem(
            info = info,
            barcode = barcode,
            rules = rules,
            existingItems = existingItems + savedThisSession,
            realExpiryDate = realDate,
        )
        savedThisSession += item
        lastItem = item
        lastProduct = info
        scannedCount++
        phase = Phase.CONFIRMED
        prompt = "Saved — show me the next barcode"
        voice.beep()
        val pack = info.packSize?.let { ", $it" } ?: ""
        if (realDate != null) {
            voice.speak("${info.name}$pack, expires ${speakDate(realDate)}, going in the ${item.location}.")
        } else {
            val estimated = item.expiryDate?.let { runCatching { LocalDate.parse(it) }.getOrNull() }
            val estimatedSpoken = estimated?.let { speakDate(it) } ?: "soon"
            voice.speak("No date I could read, so I've estimated $estimatedSpoken, going in the ${item.location}.")
        }
        voice.speak("Next item.")
        viewModelScope.launch {
            delay(CONFIRMED_SHOW_MS)
            if (phase == Phase.CONFIRMED) {
                pendingProduct = null
                pendingBarcode = null
                phase = Phase.READY
                prompt = "Show me the barcode"
                lastActivityAtMs = System.currentTimeMillis()
            }
        }
    }

    /** Called every couple of seconds by the screen while waiting. */
    fun maybeCoach() {
        val now = System.currentTimeMillis()
        when (phase) {
            Phase.READY -> {
                if (now - lastActivityAtMs < COACH_AFTER_MS) return
                if (now - lastCoachedAtMs < COACH_AFTER_MS) return
                lastCoachedAtMs = now
                val text = COACHING_PROMPTS[coachIndex % COACHING_PROMPTS.size]
                coachIndex++
                coaching = text
                voice.speak(text)
            }
            Phase.READING_EXPIRY -> {
                // The expiry phase only lasts 12 seconds, so coach
                // sooner than the barcode phase or it never fires.
                if (now - lastActivityAtMs < EXPIRY_COACH_AFTER_MS) return
                if (now - lastCoachedAtMs < EXPIRY_COACH_AFTER_MS) return
                lastCoachedAtMs = now
                val text = EXPIRY_COACHING_PROMPTS[coachIndex % EXPIRY_COACHING_PROMPTS.size]
                coachIndex++
                coaching = text
                voice.speak(text)
            }
            else -> return
        }
    }

    /** Loose item with no barcode: set it aside, keep the flow moving. */
    fun onNoBarcode() {
        lastActivityAtMs = System.currentTimeMillis()
        coaching = null
        voice.speak("No barcode on this one — set it aside and show me the next barcode.")
    }

    /** Tap "Done scanning" — ends the session with a summary. */
    fun onDone() {
        cancelPendingExpiryWork()
        val noun = if (scannedCount == 1) "item" else "items"
        lastSessionSummary = buildSessionSummary()
        voice.speak("Done scanning. $scannedCount $noun scanned.")
        lastSessionSummary?.let { voice.speak(it) }
        sessionEnded = true
    }

    /** The screen has navigated back to Stock after onDone(). */
    fun acknowledgeSessionEnd() {
        sessionEnded = false
    }

    /**
     * One short summary of the session: count, where things went,
     * and how many dates were estimated rather than read. Nothing
     * is hidden: an estimated date is called an estimate.
     */
    fun buildSessionSummary(): String? {
        if (savedThisSession.isEmpty()) return null
        val byLocation = savedThisSession.groupBy { it.location }
            .entries.sortedByDescending { it.value.size }
            .joinToString(", ") { (location, items) ->
                val n = items.size
                "$n to the ${location.lowercase()}"
            }
        val estimated = savedThisSession.count { it.expiryEstimated }
        val estimatedPart = when (estimated) {
            0 -> "all with dates read from the pack"
            savedThisSession.size -> "all with estimated dates"
            else -> "$estimated with estimated dates"
        }
        val noun = if (savedThisSession.size == 1) "item" else "items"
        return "Scanned ${savedThisSession.size} $noun: $byLocation, $estimatedPart."
    }

    /**
     * The scanner screen is leaving (Back to stock / Done). Drop any
     * half-read item — it was never confirmed, so it is not saved.
     * Called from the screen's onDispose.
     */
    fun onLeave() {
        cancelPendingExpiryWork()
    }

    private fun cancelPendingExpiryWork() {
        expiryTimeoutJob?.cancel()
        if (phase == Phase.READING_EXPIRY) {
            phase = Phase.READY
            prompt = "Show me the barcode"
        }
        pendingProduct = null
        pendingBarcode = null
    }

    /** "12 December" this year, "12 December 2026" otherwise. */
    private fun speakDate(date: LocalDate): String {
        val pattern = if (date.year == LocalDate.now().year) "d MMMM" else "d MMMM yyyy"
        return date.format(DateTimeFormatter.ofPattern(pattern, Locale.UK))
    }

    companion object {
        private const val CONFIRMED_SHOW_MS = 2_500L
        private const val COACH_AFTER_MS = 8_000L
        private const val EXPIRY_COACH_AFTER_MS = 4_000L
        private const val FAILED_RETRY_MS = 10_000L
        /** No confident OCR date in this long -> auto-estimate, flagged. */
        private const val EXPIRY_TIMEOUT_MS = 12_000L
        private val COACHING_PROMPTS = listOf(
            "Hold it steady",
            "Move it a bit closer",
            "Tilt it away from the light",
        )
        private val EXPIRY_COACHING_PROMPTS = listOf(
            "Hold it steady",
            "Move it a bit closer",
            "Tilt it away from the light",
            "I can't read that date — try the other side",
        )
    }
}

class ScannerViewModelFactory(
    private val repository: StockRepository,
    private val lookup: OpenFoodFactsClient,
    private val history: ScanHistory,
    private val voice: VoicePrompter,
) : ViewModelProvider.Factory {
    @Suppress("UNCHECKED_CAST")
    override fun <T : ViewModel> create(modelClass: Class<T>): T {
        if (modelClass.isAssignableFrom(ScannerViewModel::class.java)) {
            return ScannerViewModel(repository, lookup, history, voice) as T
        }
        throw IllegalArgumentException("Unknown ViewModel class: ${modelClass.name}")
    }
}
