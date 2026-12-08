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
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * M2 — scan session state machine.
 *
 * Phases: READY ("Show me the barcode") → LOOKING_UP (barcode read,
 * Open Food Facts lookup running) → CONFIRMED (item saved, shown on
 * screen, spoken aloud) → READY again, immediately, with no tap.
 *
 * Nothing here taps a camera button: the only input is a barcode the
 * [BarcodeAnalyzer] has already confirmed in two consecutive frames.
 * A barcode that fails lookup is spoken about once and then ignored
 * for a while, so a stubborn unreadable item cannot spam prompts.
 * Coaching prompts fire only after 8 seconds with no successful read.
 */
class ScannerViewModel(
    private val repository: StockRepository,
    private val lookup: OpenFoodFactsClient,
    private val history: ScanHistory,
    private val voice: VoicePrompter,
) : ViewModel() {

    enum class Phase { READY, LOOKING_UP, CONFIRMED }

    var phase by mutableStateOf(Phase.READY)
        private set
    var prompt by mutableStateOf("Show me the barcode")
        private set
    var lastItem by mutableStateOf<StockItem?>(null)
        private set
    var lastProduct by mutableStateOf<OpenFoodFactsClient.ProductInfo?>(null)
        private set
    var scannedCount by mutableStateOf(0)
        private set
    var coaching by mutableStateOf<String?>(null)
        private set

    private var rules: List<LocationRule> = emptyList()
    private var existingItems: List<StockItem> = emptyList()
    private val savedThisSession = mutableListOf<StockItem>()
    private var lastActivityAtMs = System.currentTimeMillis()
    private var lastCoachedAtMs = 0L
    private var coachIndex = 0
    private var lastFailedBarcode: String? = null
    private var lastFailedAtMs = 0L

    fun startSession(rules: List<LocationRule>, existingItems: List<StockItem>) {
        this.rules = rules
        this.existingItems = existingItems
        lastActivityAtMs = System.currentTimeMillis()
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
            val item = repository.addScannedItem(
                info = info,
                barcode = barcode,
                rules = rules,
                existingItems = existingItems + savedThisSession,
            )
            savedThisSession += item
            lastItem = item
            lastProduct = info
            scannedCount++
            phase = Phase.CONFIRMED
            prompt = "Saved — show me the next barcode"
            voice.beep()
            val pack = info.packSize?.let { ", $it" } ?: ""
            voice.speak("${info.name}$pack, going in the ${item.location}.")
            voice.speak("Next item.")
            delay(CONFIRMED_SHOW_MS)
            if (phase == Phase.CONFIRMED) {
                phase = Phase.READY
                prompt = "Show me the barcode"
                lastActivityAtMs = System.currentTimeMillis()
            }
        }
    }

    /** Called every couple of seconds by the screen while waiting. */
    fun maybeCoach() {
        if (phase != Phase.READY) return
        val now = System.currentTimeMillis()
        if (now - lastActivityAtMs < COACH_AFTER_MS) return
        if (now - lastCoachedAtMs < COACH_AFTER_MS) return
        lastCoachedAtMs = now
        val text = COACHING_PROMPTS[coachIndex % COACHING_PROMPTS.size]
        coachIndex++
        coaching = text
        voice.speak(text)
    }

    /** Loose item with no barcode: set it aside, keep the flow moving. */
    fun onNoBarcode() {
        lastActivityAtMs = System.currentTimeMillis()
        coaching = null
        voice.speak("No barcode on this one — set it aside and show me the next barcode.")
    }

    fun onDone() {
        val noun = if (scannedCount == 1) "item" else "items"
        voice.speak("Done scanning. $scannedCount $noun scanned.")
    }

    companion object {
        private const val CONFIRMED_SHOW_MS = 2_500L
        private const val COACH_AFTER_MS = 8_000L
        private const val FAILED_RETRY_MS = 10_000L
        private val COACHING_PROMPTS = listOf(
            "Hold it steady",
            "Move it a bit closer",
            "Tilt it away from the light",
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
