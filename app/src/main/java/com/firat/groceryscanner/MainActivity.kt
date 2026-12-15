package com.firat.groceryscanner

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.viewmodel.compose.viewModel
import com.firat.groceryscanner.data.LocalScanStore
import com.firat.groceryscanner.data.ReceiptStore
import com.firat.groceryscanner.data.ScanHistory
import com.firat.groceryscanner.data.StockOverrides
import com.firat.groceryscanner.data.StockRepository
import com.firat.groceryscanner.data.SupabaseSync
import com.firat.groceryscanner.ui.DashboardScreen
import com.firat.groceryscanner.ui.ReceiptsScreen
import com.firat.groceryscanner.ui.ReceiptsViewModel
import com.firat.groceryscanner.ui.ReceiptsViewModelFactory
import com.firat.groceryscanner.ui.ScannerScreen
import com.firat.groceryscanner.ui.StockScreen
import com.firat.groceryscanner.ui.StockViewModel
import com.firat.groceryscanner.ui.StockViewModelFactory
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
 * Editable stock, tap start/stop.
 * - One shared [VoicePrompter] is owned here for spoken prompts on
 *   the Stock screen (the scanner screen creates its own while
 *   scanning). Voice input was removed on 2026-12-15 — Firat decided
 *   voice control was too ambitious — so there is no microphone use
 *   anywhere in the app; "Start scanning" and "Done scanning" are
 *   taps, and using things up is tap-to-edit.
 * - The scanner's "Done scanning" tap hands its session summary
 *   back here, and Stock shows it once.
 * - Receipts (2026-12-15): read-and-store only. No
 *   matching/analytics yet.
 * - Supabase live sync (0.7.0, 2026-12-15): sign-in + Sync now
 *   on the Stock screen; stock/receipts push after local changes
 *   and pull/merge on start. Offline behaviour unchanged when
 *   not configured or not signed in.
 * - Navigation (2026-12-15): Firat asked to go back and forth
 *   between the pages, so a bottom navigation bar (Stock / Scan
 *   / Receipts / Dashboard) is visible on every main screen.
 *   Saved receipts and the stock list live in their
 *   ViewModels/stores, so switching pages loses neither; leaving
 *   Scan reloads Stock, and opening Dashboard reloads its data.
 */
class MainActivity : ComponentActivity() {

    private enum class Screen { STOCK, SCAN, RECEIPTS, DASHBOARD }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val history = ScanHistory(applicationContext)
        val repository = StockRepository(
            context = applicationContext,
            localScanStore = LocalScanStore(applicationContext),
            overrides = StockOverrides(applicationContext),
            history = history,
        )
        val receiptStore = ReceiptStore(applicationContext)
        // 0.8.1 fresh start (Firat, 2026-12-15): clear stock,
        // finished history, events and receipts from before
        // 2026-12-15 out of the local stores before anything
        // loads, so Stock and the Dashboard (food wastage
        // included) start from that day. Idempotent and
        // date-bounded; today's items are never touched.
        repository.purgePreFreshStart()
        receiptStore.purgeBefore(StockRepository.FRESH_START_DATE)
        // 0.7.0 live sync. No-op unless the build carries
        // Supabase config (CI secrets) and Firat is signed in;
        // local stores stay the immediate source of truth.
        val sync = SupabaseSync(applicationContext, repository, receiptStore)
        repository.onLocalChange = { sync.requestSync() }
        setContent {
            MaterialTheme {
                Surface(modifier = Modifier.fillMaxSize()) {
                    val context = LocalContext.current
                    val voice = remember { VoicePrompter(context) }
                    val stockViewModel: StockViewModel = viewModel(
                        factory = StockViewModelFactory(repository, voice),
                    )
                    val receiptsViewModel: ReceiptsViewModel = viewModel(
                        factory = ReceiptsViewModelFactory(
                            receiptStore,
                            voice,
                        ),
                    )
                    receiptsViewModel.onLocalChange = { sync.requestSync() }
                    var screen by remember { mutableStateOf(Screen.STOCK) }
                    var snapshot by remember { mutableStateOf<StockRepository.StockSnapshot?>(null) }
                    var error by remember { mutableStateOf<String?>(null) }
                    // Bump after a scan session so Stock reloads with new items.
                    var refreshKey by remember { mutableStateOf(0) }
                    // After a sync merges server rows into the
                    // local stores, reload Stock and Receipts.
                    sync.onMerged = {
                        refreshKey++
                        receiptsViewModel.reload()
                    }
                    // Pull/push once on app start when signed in.
                    LaunchedEffect(Unit) { sync.syncNow() }
                    LaunchedEffect(refreshKey) {
                        snapshot = try {
                            withContext(Dispatchers.IO) { repository.load() }
                        } catch (e: Exception) {
                            error = e.message
                            null
                        }
                    }

                    // Keep the Stock ViewModel's list in step with loads.
                    LaunchedEffect(snapshot) {
                        snapshot?.let { stockViewModel.loadItems(it.activeItems) }
                    }

                    // Persistent bottom navigation: Firat can move
                    // back and forth between Stock, Scan and
                    // Receipts from any main screen.
                    val navigate: (Screen) -> Unit = { target ->
                        if (screen == Screen.SCAN && target != Screen.SCAN) {
                            // Leaving the scanner: reload Stock so
                            // anything just scanned shows up.
                            refreshKey++
                        }
                        if (target == Screen.DASHBOARD) {
                            // Dashboard reads finished items and
                            // events from the repository snapshot,
                            // so reload it (and receipts) on entry.
                            refreshKey++
                            receiptsViewModel.reload()
                        }
                        screen = target
                    }
                    val startScanning: () -> Unit = { navigate(Screen.SCAN) }

                    // System back from the scanner returns to Stock.
                    // Receipts handles its own back (sub-screen ->
                    // list -> Stock) inside ReceiptsScreen.
                    BackHandler(
                        enabled = screen == Screen.SCAN || screen == Screen.DASHBOARD,
                    ) {
                        navigate(Screen.STOCK)
                    }

                    Scaffold(
                        bottomBar = {
                            NavigationBar {
                                NavigationBarItem(
                                    selected = screen == Screen.STOCK,
                                    onClick = { navigate(Screen.STOCK) },
                                    icon = { Text("☰") },
                                    label = { Text("Stock") },
                                )
                                NavigationBarItem(
                                    selected = screen == Screen.SCAN,
                                    onClick = { navigate(Screen.SCAN) },
                                    icon = { Text("▣") },
                                    label = { Text("Scan") },
                                )
                                NavigationBarItem(
                                    selected = screen == Screen.RECEIPTS,
                                    onClick = { navigate(Screen.RECEIPTS) },
                                    icon = { Text("🧾") },
                                    label = { Text("Receipts") },
                                )
                                NavigationBarItem(
                                    selected = screen == Screen.DASHBOARD,
                                    onClick = { navigate(Screen.DASHBOARD) },
                                    icon = { Text("📊") },
                                    label = { Text("Dashboard") },
                                )
                            }
                        },
                    ) { padding ->
                    when {
                        screen == Screen.RECEIPTS -> ReceiptsScreen(
                            viewModel = receiptsViewModel,
                            voice = voice,
                            onBackToStock = { navigate(Screen.STOCK) },
                            modifier = Modifier.padding(padding),
                        )
                        error != null -> Text(
                            "Could not load stock: $error",
                            modifier = Modifier.padding(padding),
                        )
                        snapshot == null -> Text(
                            "Loading your stock…",
                            modifier = Modifier.padding(padding),
                        )
                        screen == Screen.DASHBOARD -> DashboardScreen(
                            activeItems = if (stockViewModel.itemsLoaded) {
                                stockViewModel.items
                            } else {
                                snapshot!!.activeItems
                            },
                            finishedItems = snapshot!!.finishedItems,
                            events = repository.loadEvents(),
                            receipts = receiptsViewModel.receipts,
                            modifier = Modifier.padding(padding),
                        )
                        screen == Screen.SCAN -> ScannerScreen(
                            repository = repository,
                            snapshot = snapshot!!,
                            onDone = { summary ->
                                stockViewModel.showSessionSummary(summary.ifBlank { null })
                                refreshKey++
                                screen = Screen.STOCK
                            },
                            onBackToStock = { navigate(Screen.STOCK) },
                            modifier = Modifier.padding(padding),
                        )
                        else -> StockScreen(
                            // Group from the ViewModel's list,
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
                            onStartScanning = startScanning,
                            sync = sync,
                            modifier = Modifier.padding(padding),
                        )
                    }
                    }
                }
            }
        }
    }
}
