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
 * M2/M3 — live hands-free camera screen.
 *
 * CameraX shows a continuous live preview; ML Kit analyses every
 * frame on-device. There is NO capture button and NO tap to scan:
 * when a barcode is confirmed, the phone beeps, looks the product up,
 * then asks for the expiry date and reads it with ML Kit text
 * recognition (M3) — or, if it cannot read it, asks Firat to say it
 * (voice fallback) before ever estimating. Only then does it save
 * the item to stock and get ready for the next one. The camera and
 * microphone are off until this screen opens and are released when
 * it closes — on-demand only, as agreed.
 *
 * Permissions are asked once, on first entry. The camera is
 * required; the microphone is optional — without it the voice
 * fallback is skipped and unreadable dates go straight to the
 * auto-estimate. If the camera is denied, the screen explains why
 * it is needed and offers Settings — it never loops the request.
 * Coaching prompts appear in large text and out loud when nothing
 * has been read for a while.
 */
@Composable
fun ScannerScreen(
    repository: StockRepository,
    snapshot: StockRepository.StockSnapshot,
    onDone: (String) -> Unit,
    onBackToStock: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val voice = remember { VoicePrompter(context) }
    val voiceListener = remember { VoiceListener(context) }
    val viewModel: ScannerViewModel = viewModel(
        factory = ScannerViewModelFactory(
            repository = repository,
            lookup = remember { OpenFoodFactsClient() },
            history = remember { ScanHistory(context) },
            voice = voice,
            voiceListener = voiceListener,
        ),
    )
    val analyzer = remember {
        ScannerAnalyzer(
            onBarcode = { viewModel.onBarcode(it) },
            onExpiryDate = { viewModel.onExpiryDate(it) },
        )
    }
    var cameraProvider by remember { mutableStateOf<ProcessCameraProvider?>(null) }

    var cameraGranted by remember {
        mutableStateOf(
            ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) ==
                PackageManager.PERMISSION_GRANTED,
        )
    }
    var micGranted by remember {
        mutableStateOf(
            ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) ==
                PackageManager.PERMISSION_GRANTED,
        )
    }
    var permissionAsked by rememberSaveable { mutableStateOf(false) }
    val permissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions(),
    ) { result ->
        cameraGranted = result[Manifest.permission.CAMERA] == true
        micGranted = result[Manifest.permission.RECORD_AUDIO] == true
        if (!cameraGranted) {
            voice.speak("Camera permission is needed to scan. You can turn it on in Settings.")
        }
    }

    // Ask once, the first time this screen opens: camera (required)
    // and microphone (optional — only for the M3 voice fallback).
    // Either one missing triggers the request, so an M2 install
    // that already granted the camera still gets asked for the mic.
    LaunchedEffect(Unit) {
        if ((!cameraGranted || !micGranted) && !permissionAsked) {
            permissionAsked = true
            permissionLauncher.launch(
                arrayOf(Manifest.permission.CAMERA, Manifest.permission.RECORD_AUDIO),
            )
        }
    }

    // Keep the voice listener in step with the mic permission.
    LaunchedEffect(micGranted) {
        voiceListener.micGranted = micGranted
    }

    // Switch the analyser between barcode and expiry-date reading
    // as the ViewModel moves through the two phases of a scan.
    // Re-runs when the camera is granted too, so the M4 voice loop
    // arms as soon as the session actually starts.
    LaunchedEffect(viewModel.phase, cameraGranted) {
        when (viewModel.phase) {
            ScannerViewModel.Phase.READING_EXPIRY -> {
                viewModel.stopCommandListening()
                analyzer.mode = ScannerAnalyzer.Mode.EXPIRY
                analyzer.resetExpiry()
            }
            ScannerViewModel.Phase.READY -> {
                analyzer.mode = ScannerAnalyzer.Mode.BARCODE
                // M4 — waiting for the next barcode: listen for
                // "Done scanning" / "Stop scanning" by voice.
                // Only once the camera is up, so a stray "done"
                // before the session starts cannot end it.
                if (cameraGranted) viewModel.startCommandListening()
            }
            else -> {
                viewModel.stopCommandListening()
                analyzer.mode = ScannerAnalyzer.Mode.BARCODE
            }
        }
    }

    // M4 — the session ended (tap or voice): hand the summary back
    // to Stock and navigate, exactly once.
    LaunchedEffect(viewModel.sessionEnded) {
        if (viewModel.sessionEnded) {
            viewModel.acknowledgeSessionEnd()
            onDone(viewModel.lastSessionSummary ?: "")
        }
    }

    // Start the session (and the "Ready" prompt) once the camera is allowed.
    LaunchedEffect(cameraGranted) {
        if (cameraGranted) {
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
    LaunchedEffect(cameraGranted, lifecycleOwner) {
        if (!cameraGranted) return@LaunchedEffect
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
            voiceListener.destroy()
            viewModel.onLeave()
        }
    }

    Box(modifier = modifier.fillMaxSize()) {
        if (cameraGranted) {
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

        if (cameraGranted) {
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
                        ScannerViewModel.Phase.READING_EXPIRY -> "Show me the expiry date — or say it"
                        ScannerViewModel.Phase.LISTENING_FOR_DATE -> "Tell me the date — or say 'estimate it'"
                        ScannerViewModel.Phase.CONFIRMED -> "Saved — show me the next barcode"
                        ScannerViewModel.Phase.READY -> "Show me the barcode"
                    },
                    style = MaterialTheme.typography.headlineMedium,
                    color = Color.White,
                    textAlign = TextAlign.Center,
                    modifier = Modifier.fillMaxWidth(),
                )
                // During the date phases, show which item the date belongs to.
                if (viewModel.phase == ScannerViewModel.Phase.READING_EXPIRY ||
                    viewModel.phase == ScannerViewModel.Phase.LISTENING_FOR_DATE
                ) {
                    viewModel.pendingProduct?.let { pending ->
                        Text(
                            text = pending.name,
                            style = MaterialTheme.typography.bodyMedium,
                            color = Color.White,
                            textAlign = TextAlign.Center,
                            modifier = Modifier.fillMaxWidth(),
                        )
                    }
                }
                Text(
                    text = "Scanned this session: ${viewModel.scannedCount}",
                    style = MaterialTheme.typography.bodyMedium,
                    color = Color.White,
                    textAlign = TextAlign.Center,
                    modifier = Modifier.fillMaxWidth(),
                )
                // M4 — show that the phone is listening for the stop command.
                if (viewModel.listeningForDone) {
                    Text(
                        text = "Listening for “Done scanning”…",
                        style = MaterialTheme.typography.bodySmall,
                        color = Color.White,
                        textAlign = TextAlign.Center,
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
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
                    onClick = { viewModel.onDone() },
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
