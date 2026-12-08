package com.firat.groceryscanner.ui

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.Preview
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLifecycleOwner
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.ContextCompat
import androidx.lifecycle.viewmodel.compose.viewModel
import com.firat.groceryscanner.data.OpenFoodFactsClient
import com.firat.groceryscanner.data.ScanHistory
import com.firat.groceryscanner.data.StockRepository
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext

/**
 * M2 — live hands-free camera screen.
 *
 * CameraX shows a continuous live preview; ML Kit analyses every
 * frame on-device. There is NO capture button and NO tap to scan:
 * when a barcode is confirmed, the phone beeps, looks the product up,
 * speaks its name and location, saves it to stock, and is immediately
 * ready for the next item. The camera is off until this screen opens
 * and is released when it closes — on-demand only, as agreed.
 *
 * Permission is asked once, on first entry. If it is denied, the
 * screen explains why the camera is needed and offers Settings —
 * it never loops the request. Coaching prompts appear in large text
 * and out loud when nothing has been read for a while.
 */
@Composable
fun ScannerScreen(
    repository: StockRepository,
    snapshot: StockRepository.StockSnapshot,
    onDone: () -> Unit,
    onBackToStock: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val voice = remember { VoicePrompter(context) }
    val viewModel: ScannerViewModel = viewModel(
        factory = ScannerViewModelFactory(
            repository = repository,
            lookup = remember { OpenFoodFactsClient() },
            history = remember { ScanHistory(context) },
            voice = voice,
        ),
    )
    val analyzer = remember { BarcodeAnalyzer { viewModel.onBarcode(it) } }
    var cameraProvider by remember { mutableStateOf<ProcessCameraProvider?>(null) }

    var permissionGranted by remember {
        mutableStateOf(
            ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) ==
                PackageManager.PERMISSION_GRANTED,
        )
    }
    var permissionAsked by rememberSaveable { mutableStateOf(false) }
    val permissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission(),
    ) { granted ->
        permissionGranted = granted
        if (!granted) {
            voice.speak("Camera permission is needed to scan. You can turn it on in Settings.")
        }
    }

    // Ask once, the first time this screen opens.
    LaunchedEffect(Unit) {
        if (!permissionGranted && !permissionAsked) {
            permissionAsked = true
            permissionLauncher.launch(Manifest.permission.CAMERA)
        }
    }

    // Start the session (and the "Ready" prompt) once the camera is allowed.
    LaunchedEffect(permissionGranted) {
        if (permissionGranted) {
            viewModel.startSession(snapshot.rules, snapshot.activeItems)
        }
    }

    // Coaching ticker: nudge only after 8 quiet seconds (guarded in the ViewModel).
    LaunchedEffect(Unit) {
        while (true) {
            delay(2_000)
            viewModel.maybeCoach()
        }
    }

    val previewView = remember {
        PreviewView(context).apply { scaleType = PreviewView.ScaleType.FILL_CENTER }
    }

    // Bind the camera when permission is granted; release everything on exit.
    LaunchedEffect(permissionGranted, lifecycleOwner) {
        if (!permissionGranted) return@LaunchedEffect
        val provider = withContext(Dispatchers.IO) {
            ProcessCameraProvider.getInstance(context).get()
        }
        cameraProvider = provider
        val preview = Preview.Builder().build()
            .also { it.setSurfaceProvider(previewView.surfaceProvider) }
        val analysis = ImageAnalysis.Builder()
            .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
            .build()
            .also { it.setAnalyzer(ContextCompat.getMainExecutor(context), analyzer) }
        try {
            provider.unbindAll()
            provider.bindToLifecycle(
                lifecycleOwner,
                CameraSelector.DEFAULT_BACK_CAMERA,
                preview,
                analysis,
            )
        } catch (e: Exception) {
            // Camera unavailable on this device — the prompt below explains.
            voice.speak("The camera isn't available right now.")
        }
    }
    DisposableEffect(Unit) {
        onDispose {
            cameraProvider?.unbindAll()
            analyzer.close()
            voice.shutdown()
        }
    }

    Box(modifier = modifier.fillMaxSize()) {
        if (permissionGranted) {
            AndroidView(factory = { previewView }, modifier = Modifier.fillMaxSize())
            // Centre viewfinder frame — a guide for where to hold the barcode.
            Box(
                modifier = Modifier
                    .align(Alignment.Center)
                    .size(280.dp, 180.dp)
                    .border(
                        width = 3.dp,
                        color = Color.White,
                        shape = RoundedCornerShape(16.dp),
                    ),
            )
        } else {
            PermissionDeniedContent(
                onOpenSettings = {
                    context.startActivity(
                        Intent(
                            Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                            Uri.fromParts("package", context.packageName, null),
                        ),
                    )
                },
                onBackToStock = onBackToStock,
            )
        }

        if (permissionGranted) {
            Column(
                modifier = Modifier
                    .align(Alignment.TopCenter)
                    .fillMaxWidth()
                    .background(Color.Black.copy(alpha = 0.55f))
                    .padding(16.dp),
            ) {
                Text(
                    text = when (viewModel.phase) {
                        ScannerViewModel.Phase.LOOKING_UP -> "Looking that up…"
                        ScannerViewModel.Phase.CONFIRMED -> "Saved — show me the next barcode"
                        ScannerViewModel.Phase.READY -> "Show me the barcode"
                    },
                    style = MaterialTheme.typography.headlineMedium,
                    color = Color.White,
                    textAlign = TextAlign.Center,
                    modifier = Modifier.fillMaxWidth(),
                )
                Text(
                    text = "Scanned this session: ${viewModel.scannedCount}",
                    style = MaterialTheme.typography.bodyMedium,
                    color = Color.White,
                    textAlign = TextAlign.Center,
                    modifier = Modifier.fillMaxWidth(),
                )
                viewModel.coaching?.let { coaching ->
                    Text(
                        text = coaching,
                        style = MaterialTheme.typography.headlineSmall,
                        color = Color(0xFFFFC107), // amber coaching, large text
                        textAlign = TextAlign.Center,
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(top = 8.dp),
                    )
                }
            }

            Column(
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .fillMaxWidth()
                    .background(Color.Black.copy(alpha = 0.55f))
                    .padding(16.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                if (viewModel.phase == ScannerViewModel.Phase.CONFIRMED) {
                    viewModel.lastItem?.let { item ->
                        StockCard(item)
                    }
                }
                Spacer(modifier = Modifier.height(12.dp))
                Button(
                    onClick = {
                        viewModel.onDone()
                        onDone()
                    },
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(56.dp),
                ) {
                    Text("Done scanning", style = MaterialTheme.typography.titleLarge)
                }
                Row(
                    horizontalArrangement = Arrangement.SpaceEvenly,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    TextButton(onClick = { viewModel.onNoBarcode() }) {
                        Text("No barcode on this item", color = Color.White)
                    }
                    TextButton(onClick = onBackToStock) {
                        Text("Back to stock", color = Color.White)
                    }
                }
            }
        }
    }
}

@Composable
private fun PermissionDeniedContent(
    onOpenSettings: () -> Unit,
    onBackToStock: () -> Unit,
) {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.background)
            .padding(24.dp),
        verticalArrangement = Arrangement.Center,
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Text(
            text = "Camera permission is needed to scan",
            style = MaterialTheme.typography.headlineMedium,
            textAlign = TextAlign.Center,
        )
        Spacer(modifier = Modifier.height(12.dp))
        Text(
            text = "The scanner reads barcodes with the camera — nothing is " +
                "recorded or sent anywhere, and the camera is only on while " +
                "you are scanning. Turn the permission on in Settings, then " +
                "come back and start scanning.",
            style = MaterialTheme.typography.bodyLarge,
            textAlign = TextAlign.Center,
        )
        Spacer(modifier = Modifier.height(24.dp))
        Button(onClick = onOpenSettings, modifier = Modifier.fillMaxWidth()) {
            Text("Open settings")
        }
        Spacer(modifier = Modifier.height(8.dp))
        TextButton(onClick = onBackToStock) {
            Text("Back to stock")
        }
    }
}
