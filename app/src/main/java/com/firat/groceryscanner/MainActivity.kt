package com.firat.groceryscanner

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import com.firat.groceryscanner.data.LocalScanStore
import com.firat.groceryscanner.data.StockRepository
import com.firat.groceryscanner.data.SupabaseBackend
import com.firat.groceryscanner.data.SupabaseConfig
import com.firat.groceryscanner.ui.ScannerScreen
import com.firat.groceryscanner.ui.StockScreen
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
 */
class MainActivity : ComponentActivity() {

    private enum class Screen { STOCK, SCAN }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val repository = StockRepository(
            context = applicationContext,
            backend = if (SupabaseConfig.isConfigured) SupabaseBackend() else null,
            localScanStore = LocalScanStore(applicationContext),
        )
        setContent {
            MaterialTheme {
                Surface(modifier = Modifier.fillMaxSize()) {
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
                    when {
                        error != null -> androidx.compose.material3.Text(
                            "Could not load stock: $error",
                        )
                        snapshot == null -> androidx.compose.material3.Text("Loading your stock…")
                        screen == Screen.SCAN -> ScannerScreen(
                            repository = repository,
                            snapshot = snapshot!!,
                            onDone = {
                                refreshKey++
                                screen = Screen.STOCK
                            },
                            onBackToStock = { screen = Screen.STOCK },
                        )
                        else -> StockScreen(
                            grouped = repository.groupByLocation(snapshot!!.activeItems),
                            onStartScanning = { screen = Screen.SCAN },
                        )
                    }
                }
            }
        }
    }
}
