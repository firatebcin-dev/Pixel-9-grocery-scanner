package com.firat.groceryscanner.ui

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.firat.groceryscanner.data.ExpiryDateParser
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
 * M3 — scan session state machine.
 *
 * Phases: READY ("Show me the barcode") → LOOKING_UP (barcode read,
 * Open Food Facts lookup running) → READING_EXPIRY ("Show me the
 * expiry date", ML Kit text recognition) → CONFIRMED (item saved,
 * shown on screen, spoken aloud) → READY again, immediately, with
 * no tap. M4 fix: READING_EXPIRY now listens for the date by voice
 * at the same time as the OCR is reading it, so Firat can say the
 * date or say "estimate it" while the label is being read — whichever
 * lands first (OCR read, spoken date, "estimate it") wins and saves
 * the item. Only if nothing lands in the 12s OCR window does
 * READING_EXPIRY hand over to LISTENING_FOR_DATE (voice fallback)
 * instead of CONFIRMED — see [enterListeningPhase].
 *
 * Nothing here taps a camera button: the only inputs are a barcode
 * the [BarcodeAnalyzer] has already confirmed in two consecutive
 * frames, a date the [ExpiryDateAnalyzer] has confirmed the same
 * way, or one spoken utterance. A barcode that fails lookup is
 * spoken about once and then ignored for a while, so a stubborn
 * unreadable item cannot spam prompts. Coaching prompts fire only
 * after a few seconds with no successful read.
 *
 * Trust rule (Scope p.5): a date is never saved unless it was read
 * confidently, heard and parsed cleanly, or — failing both —
 * explicitly estimated and flagged ESTIMATED. A low-confidence
 * date is never saved silently.
 */
class ScannerViewModel(
    private val repository: StockRepository,
    private val lookup: OpenFoodFactsClient,
    private val history: ScanHistory,
    private val voice: VoicePrompter,
    private val voiceListener: VoiceListener,
) : ViewModel() {

    enum class Phase { READY, LOOKING_UP, READING_EXPIRY, LISTENING_FOR_DATE, CONFIRMED }

    var phase by mutableStateOf(Phase.READY)
        private set
    var prompt by mutableStateOf("Show me the barcode")
        private set
    var lastItem by mutableStateOf<StockItem?>(null)
        private set
    var lastProduct by mutableStateOf<OpenFoodFactsClient.ProductInfo?>(null)
        private set
    /** The product whose expiry date is being read / listened for, if any. */
    var pendingProduct by mutableStateOf<OpenFoodFactsClient.ProductInfo?>(null)
        private set
    var scannedCount by mutableStateOf(0)
        private set
    var coaching by mutableStateOf<String?>(null)
        private set
    /**
     * M4 — summary of the session just ended, built by [onDone]:
     * how many items, what went where, and how many dates were
     * estimated. The screen reads it after onDone() and hands it to
     * Stock, where it is shown (and spoken) once.
     */
    var lastSessionSummary by mutableStateOf<String?>(null)
        private set
    /**
     * M4 — set by [onDone] (tap or voice) so the screen navigates
     * back to Stock exactly once, whichever way the session ended.
     * The screen clears it with [acknowledgeSessionEnd].
     */
    var sessionEnded by mutableStateOf(false)
        private set
    /**
     * M4 — true while the "Done scanning" voice loop is armed.
     * The screen shows this, so Firat can see the phone is
     * listening for the stop command.
     */
    var listeningForDone by mutableStateOf(false)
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
    // M4 fix — the voice listen that runs alongside the OCR in
    // READING_EXPIRY, so a spoken date or "estimate it" can win
    // before the 12s OCR window ends. Separate from listenJob,
    // which belongs to the LISTENING_FOR_DATE fallback phase.
    private var expiryListenJob: Job? = null
    private var expiryListenGeneration = 0
    private var listenJob: Job? = null
    private var listenTimeoutJob: Job? = null
    private var listenGeneration = 0
    private var listenAttempts = 0
    // M4 — "Done scanning" voice loop. One utterance at a time,
    // re-armed while the scanner is waiting for the next barcode.
    private var commandListenJob: Job? = null
    private var commandGeneration = 0

    /** M4 — arm the "Done scanning" voice loop (READY phase only). */
    fun startCommandListening() {
        if (!voiceListener.canListen()) return
        if (phase != Phase.READY) return
        stopCommandListening()
        listeningForDone = true
        val generation = ++commandGeneration
        commandListenJob = viewModelScope.launch {
            // Let the "Next item" prompt finish before opening the
            // mic, so the recogniser never hears the phone itself.
            delay(COMMAND_LISTEN_DELAY_MS)
            if (generation != commandGeneration || phase != Phase.READY) return@launch
            voiceListener.listenOnce(
                onResult = { text -> onCommandHeard(text, generation) },
                onNoResult = {
                    // Silence ends one listen, not the loop: re-arm
                    // while still waiting for the next barcode.
                    if (generation == commandGeneration && phase == Phase.READY) {
                        startCommandListening()
                    } else {
                        listeningForDone = false
                    }
                },
            )
        }
    }

    fun stopCommandListening() {
        commandGeneration++
        commandListenJob?.cancel()
        voiceListener.stopListening()
        listeningForDone = false
    }

    private fun onCommandHeard(text: String, generation: Int) {
        if (generation != commandGeneration || phase != Phase.READY) return
        val lower = text.lowercase()
        if ("done scanning" in lower || "stop scanning" in lower ||
            "finish scanning" in lower || "finished scanning" in lower
        ) {
            onDone()
            return
        }
        // Anything else (a stray word, a product name) is ignored —
        // the barcode flow is untouched — and the loop re-arms.
        if (phase == Phase.READY) startCommandListening()
    }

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
        stopCommandListening()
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
     * M3 — the date is read AFTER the barcode, hands-free. The
     * screen switches its analyser to text recognition when this
     * phase starts. If no confident date arrives within
     * [EXPIRY_TIMEOUT_MS], the voice fallback takes over instead of
     * an immediate estimate.
     *
     * M4 fix — the voice listen starts at the same time as the OCR
     * ([startExpiryListening]), instead of waiting for the 12s
     * window to end first. Firat can say the date or say
     * "estimate it" while the label is being read; whichever lands
     * first — OCR read, spoken date, "estimate it" — wins.
     */
    private fun enterExpiryPhase(info: OpenFoodFactsClient.ProductInfo, barcode: String) {
        pendingProduct = info
        pendingBarcode = barcode
        coaching = null
        lastCoachedAtMs = 0L
        coachIndex = 0
        phase = Phase.READING_EXPIRY
        prompt = "Show me the expiry date — or say it"
        lastActivityAtMs = System.currentTimeMillis()
        voice.speak("Show me the expiry date — or say the date, or say 'estimate it'.")
        expiryTimeoutJob?.cancel()
        expiryTimeoutJob = viewModelScope.launch {
            delay(EXPIRY_TIMEOUT_MS)
            if (phase == Phase.READING_EXPIRY) enterListeningPhase()
        }
        startExpiryListening()
    }

    /**
     * M4 fix — listen for the date while the OCR is still trying to
     * read it. Opens the mic a few seconds after the spoken prompt,
     * so the recogniser never hears the phone's own voice. Silence
     * just re-arms the listen while the OCR window is still open;
     * the 12s timeout still moves to the voice fallback if nothing
     * lands. A spoken date or "estimate it" is handled by
     * [onSpokenDate], which saves the item straight away.
     */
    private fun startExpiryListening() {
        if (phase != Phase.READING_EXPIRY) return
        // No mic / no recogniser: OCR alone, and the fallback phase
        // handles the no-mic case by estimating (see startListening).
        if (!voiceListener.canListen()) return
        val generation = ++expiryListenGeneration
        expiryListenJob?.cancel()
        expiryListenJob = viewModelScope.launch {
            delay(LISTEN_START_DELAY_MS)
            if (generation != expiryListenGeneration || phase != Phase.READING_EXPIRY) return@launch
            voiceListener.listenOnce(
                onResult = { text -> onSpokenDate(text) },
                onNoResult = {
                    if (generation == expiryListenGeneration && phase == Phase.READING_EXPIRY) {
                        startExpiryListening()
                    }
                },
            )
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
     * M3 voice fallback. The date could not be read, so — before
     * any estimate — the phone asks Firat to say it, or to say
     * "estimate it". Listening starts a few seconds after the
     * spoken prompt, so the recogniser does not hear the phone's
     * own voice. Silence for ~30 seconds, or no microphone /
     * recogniser on the device, falls back to the auto-estimate.
     */
    private fun enterListeningPhase() {
        if (phase != Phase.READING_EXPIRY) return
        // The OCR window is over: stop the concurrent listen — the
        // fallback phase below starts its own — so the two never
        // listen at the same time.
        expiryListenGeneration++
        expiryListenJob?.cancel()
        phase = Phase.LISTENING_FOR_DATE
        prompt = "Tell me the date — or say 'estimate it'"
        listenAttempts = 0
        startListening(firstTime = true)
    }

    private fun startListening(firstTime: Boolean) {
        if (phase != Phase.LISTENING_FOR_DATE) return
        if (!voiceListener.canListen()) {
            // No mic permission or no recogniser: do not wait —
            // estimate now and say so in saveItem.
            val info = pendingProduct ?: return
            val barcode = pendingBarcode ?: return
            saveItem(info, barcode, realDate = null)
            return
        }
        val generation = ++listenGeneration
        if (firstTime) {
            voice.speak("I can't read that date — tell me what it says, or say 'estimate it'.")
        }
        listenJob?.cancel()
        listenJob = viewModelScope.launch {
            delay(LISTEN_START_DELAY_MS)
            if (generation != listenGeneration || phase != Phase.LISTENING_FOR_DATE) return@launch
            voiceListener.listenOnce(
                onResult = { text -> onSpokenDate(text) },
                onNoResult = { onListenSilent() },
            )
            listenTimeoutJob?.cancel()
            listenTimeoutJob = viewModelScope.launch {
                delay(LISTEN_TIMEOUT_MS)
                if (generation == listenGeneration && phase == Phase.LISTENING_FOR_DATE) {
                    voiceListener.stopListening()
                    onListenSilent()
                }
            }
        }
    }

    /**
     * One spoken utterance arrived — from the concurrent listen in
     * READING_EXPIRY or from the LISTENING_FOR_DATE fallback.
     * A spoken date or "estimate it" saves the item straight away,
     * whichever phase it came from.
     */
    private fun onSpokenDate(text: String) {
        listenTimeoutJob?.cancel()
        if (phase != Phase.LISTENING_FOR_DATE && phase != Phase.READING_EXPIRY) return
        val info = pendingProduct ?: return
        val barcode = pendingBarcode ?: return
        if ("estimate" in text.lowercase()) {
            saveItem(info, barcode, realDate = null)
            return
        }
        val date = ExpiryDateParser.parseSpoken(text)
        if (date != null) {
            saveItem(info, barcode, realDate = date)
            return
        }
        // Heard something, but no date in it.
        if (phase == Phase.READING_EXPIRY) {
            // OCR is still running: say nothing and just keep
            // listening — the phone's own coaching prompts can be
            // misheard, so no "sorry" here. The 12s timeout still
            // moves to the voice fallback if nothing lands.
            startExpiryListening()
            return
        }
        // LISTENING_FOR_DATE: ask once more, then estimate rather
        // than looping forever.
        if (listenAttempts == 0) {
            listenAttempts = 1
            voice.speak("Sorry, I didn't catch that — tell me the date, or say 'estimate it'.")
            startListening(firstTime = false)
            return
        }
        saveItem(info, barcode, realDate = null)
    }

    /** Nothing heard (error, no speech, or the ~30s silence watchdog). */
    private fun onListenSilent() {
        listenTimeoutJob?.cancel()
        if (phase != Phase.LISTENING_FOR_DATE) return
        val info = pendingProduct ?: return
        val barcode = pendingBarcode ?: return
        saveItem(info, barcode, realDate = null)
    }

    /**
     * Save the pending item. A real date (read or spoken) is saved
     * with expiryEstimated=false; a null date means the v9
     * auto-estimate, always flagged ESTIMATED and always said out
     * loud as an estimate — never silently.
     */
    private fun saveItem(
        info: OpenFoodFactsClient.ProductInfo,
        barcode: String,
        realDate: LocalDate?,
    ) {
        // OCR and voice now race in READING_EXPIRY: the loser must
        // not save the item a second time.
        if (phase == Phase.CONFIRMED) return
        expiryTimeoutJob?.cancel()
        expiryListenGeneration++
        expiryListenJob?.cancel()
        listenJob?.cancel()
        listenTimeoutJob?.cancel()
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
        // Stop the microphone AFTER the phase has moved: a late
        // recogniser error callback then sees CONFIRMED and returns,
        // instead of re-entering the listen fallback and saving twice.
        voiceListener.stopListening()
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

    fun onDone() {
        stopCommandListening()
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
     * M4 — one short summary of the session: count, where things
     * went, and how many dates were estimated rather than read.
     * Nothing is hidden: an estimated date is called an estimate.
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
     * half-read item — it was never confirmed, so it is not saved —
     * and stop the microphone. Called from the screen's onDispose.
     */
    fun onLeave() {
        stopCommandListening()
        cancelPendingExpiryWork()
    }

    private fun cancelPendingExpiryWork() {
        expiryTimeoutJob?.cancel()
        expiryListenGeneration++
        expiryListenJob?.cancel()
        listenJob?.cancel()
        listenTimeoutJob?.cancel()
        // Move the phase first: a late recogniser error callback then
        // sees READY and returns, instead of saving the dropped item.
        if (phase == Phase.READING_EXPIRY || phase == Phase.LISTENING_FOR_DATE) {
            phase = Phase.READY
            prompt = "Show me the barcode"
        }
        voiceListener.stopListening()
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
        /** No confident OCR date in this long -> ask by voice. */
        private const val EXPIRY_TIMEOUT_MS = 12_000L
        /** Let the spoken prompt finish before opening the mic. */
        private const val LISTEN_START_DELAY_MS = 4_000L
        /** Silence this long after listening starts -> estimate. Firat asked 2026-12-08 for 30s, not 8s. */
        private const val LISTEN_TIMEOUT_MS = 30_000L
        /** M4 — let the "Next item" prompt finish before the "Done scanning" loop opens the mic. */
        private const val COMMAND_LISTEN_DELAY_MS = 1_500L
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
    private val voiceListener: VoiceListener,
) : ViewModelProvider.Factory {
    @Suppress("UNCHECKED_CAST")
    override fun <T : ViewModel> create(modelClass: Class<T>): T {
        if (modelClass.isAssignableFrom(ScannerViewModel::class.java)) {
            return ScannerViewModel(repository, lookup, history, voice, voiceListener) as T
        }
        throw IllegalArgumentException("Unknown ViewModel class: ${modelClass.name}")
    }
}
