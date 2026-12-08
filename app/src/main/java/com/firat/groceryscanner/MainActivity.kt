package com.firat.groceryscanner

import android.Manifest
import android.content.pm.PackageManager
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.core.content.ContextCompat
import androidx.lifecycle.viewmodel.compose.viewModel
import com.firat.groceryscanner.data.LocalScanStore
import com.firat.groceryscanner.data.ScanHistory
import com.firat.groceryscanner.data.StockOverrides
import com.firat.groceryscanner.data.StockRepository
import com.firat.groceryscanner.data.SupabaseBackend
import com.firat.groceryscanner.data.SupabaseConfig
import com.firat.groceryscanner.ui.ScannerScreen
import com.firat.groceryscanner.ui.StockScreen
import com.firat.groceryscanner.ui.StockViewModel
import com.firat.groceryscanner.ui.StockViewModelFactory
import com.firat.groceryscanner.ui.VoiceListener
import com.firat.groceryscanner.ui.VoicePrompter
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * Milestone M1 — Project and link. Opens to real stock: Supabase when
 * configured, otherwise the bundled migration export from the browser
 * prototype (2026-12-07).
 *
 * Milestone M2 — Live hands-free camera. A "Start scanning" button on
 * the stock screen opens [ScannerScreen]: CameraX live preview with
 * ML Kit barcode analysis, auto-capture on a confident read, Open
 * Food Facts lookup, spoken confirmation, and the item saved to stock
 * with an estimated expiry. No camera button, no tap to capture.
 * The camera is only on while the scanner screen is open.
 *
 * Milestone M4 — Voice start/stop and editable stock.
 * - The Stock screen listens for "Start scanning" and for use-up by
 *   voice, through one shared [VoicePrompter] / [VoiceListener]
 *   pair owned here (the scanner screen still creates its own pair
 *   while scanning — the two never listen at the same time, because
 *   only one screen is showing). Listening starts when the Stock
 *   screen appears and the microphone is already granted (Firat
 *   granted it in M3 for the voice fallback); it stops the moment
 *   he leaves Stock, taps "tap to stop", or starts scanning. The
 *   microphone is only ever open while the app is in the foreground.
 * - The scanner's "Done scanning" (tap or voice) hands its session
 *   summary back here, and Stock shows it once.
 */
class MainActivity : ComponentActivity() {

    private enum class Screen { STOCK, SCAN }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val history = ScanHistory(applicationContext)
        val repository = StockRepository(
            context = applicationContext,
            backend = if (SupabaseConfig.isConfigured) SupabaseBackend() else null,
            localScanStore = LocalScanStore(applicationContext),
            overrides = StockOverrides(applicationContext),
            history = history,
        )
        setContent {
            MaterialTheme {
                Surface(modifier = Modifier.fillMaxSize()) {
                    val context = LocalContext.current
                    val voice = remember { VoicePrompter(context) }
                    val voiceListener = remember { VoiceListener(context) }
                    val stockViewModel: StockViewModel = viewModel(
                        factory = StockViewModelFactory(repository, voice, voiceListener),
                    )
                    var screen by remember { mutableStateOf(Screen.STOCK) }
                    var snapshot by remember { mutableStateOf<StockRepository.StockSnapshot?>(null) }
                    var error by remember { mutableStateOf<String?>(null) }
                    // Bump after a scan session so Stock reloads with new items.
                    var refreshKey by remember { mutableStateOf(0) }
                    LaunchedEffect(refreshKey) {
                        snapshot = try {
                            withContext(Dispatchers.IO) { repository.load() }
                        } catch (e: Exception) {
                            error = e.message
                            null
                        }
                    }

                    // M4 — microphone permission for the Stock screen's
                    // voice commands. Granted in M3 for most installs;
                    // if not, the "Speak" button asks for it.
                    var micGranted by remember {
                        mutableStateOf(
                            ContextCompat.checkSelfPermission(
                                context,
                                Manifest.permission.RECORD_AUDIO,
                            ) == PackageManager.PERMISSION_GRANTED,
                        )
                    }
                    val micLauncher = rememberLauncherForActivityResult(
                        ActivityResultContracts.RequestPermission(),
                    ) { granted ->
                        micGranted = granted
                    }
                    // Keep the listener's flag in step with the
                    // permission, so the Stock voice loop can start
                    // on first composition without waiting for an
                    // effect to run.
                    voiceListener.micGranted = micGranted

                    // Keep the Stock ViewModel's list in step with loads.
                    LaunchedEffect(snapshot) {
                        snapshot?.let { stockViewModel.loadItems(it.activeItems) }
                    }

                    // M4 — on Stock, listen for "Start scanning" / use-up.
                    // Stops when leaving Stock (scan screen owns the mic
                    // from then on). If the mic was never granted, the
                    // ViewModel says so and the Speak button asks first.
                    LaunchedEffect(screen, micGranted) {
                        if (screen == Screen.STOCK && micGranted) {
                            stockViewModel.startListening { screen = Screen.SCAN }
                        }
                    }

                    val startScanning: () -> Unit = {
                        stockViewModel.stopListening()
                        screen = Screen.SCAN
                    }

                    // M4 — the Speak button asks for the microphone
                    // when it was never granted (the launcher lives
                    // here so its result survives recomposition).
                    val requestMic: () -> Unit = {
                        micLauncher.launch(Manifest.permission.RECORD_AUDIO)
                    }

                    when {
                        error != null -> androidx.compose.material3.Text(
                            "Could not load stock: $error",
                        )
                        snapshot == null -> androidx.compose.material3.Text("Loading your stock…")
                        screen == Screen.SCAN -> ScannerScreen(
                            repository = repository,
                            snapshot = snapshot!!,
                            onDone = { summary ->
                                stockViewModel.showSessionSummary(summary.ifBlank { null })
                                refreshKey++
                                screen = Screen.STOCK
                            },
                            onBackToStock = { screen = Screen.STOCK },
                        )
                        else -> StockScreen(
                            // M4 fix — group from the ViewModel's list,
                            // not the snapshot: edits (save / delete /
                            // use-up / correct) update viewModel.items
                            // immediately, but the snapshot only reloads
                            // after a scan session, so grouping from it
                            // left edits invisible until the app was
                            // closed and reopened. Before the first load
                            // the snapshot is still the source, so the
                            // first frame shows stock, not an empty list.
                            grouped = repository.groupByLocation(
                                if (stockViewModel.itemsLoaded) stockViewModel.items
                                else snapshot!!.activeItems,
                            ),
                            viewModel = stockViewModel,
                            rules = snapshot!!.rules,
                            micGranted = micGranted,
                            onRequestMic = requestMic,
                            onStartScanning = startScanning,
                        )
                    }
                }
            }
        }
    }
}
