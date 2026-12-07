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
import com.firat.groceryscanner.data.StockRepository
import com.firat.groceryscanner.data.SupabaseBackend
import com.firat.groceryscanner.data.SupabaseConfig
import com.firat.groceryscanner.ui.StockScreen
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * Milestone M1 — Project and link.
 * Opens to real stock: Supabase when configured, otherwise the bundled
 * migration export from the browser prototype (2026-12-07).
 * No camera, no voice, no scanning in M1 — those are M2–M4.
 */
class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val repository = StockRepository(
            context = applicationContext,
            backend = if (SupabaseConfig.isConfigured) SupabaseBackend() else null,
        )
        setContent {
            MaterialTheme {
                Surface(modifier = Modifier.fillMaxSize()) {
                    var snapshot by remember { mutableStateOf<StockRepository.StockSnapshot?>(null) }
                    var error by remember { mutableStateOf<String?>(null) }
                    LaunchedEffect(Unit) {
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
                        else -> StockScreen(
                            grouped = repository.groupByLocation(snapshot!!.activeItems),
                        )
                    }
                }
            }
        }
    }
}
