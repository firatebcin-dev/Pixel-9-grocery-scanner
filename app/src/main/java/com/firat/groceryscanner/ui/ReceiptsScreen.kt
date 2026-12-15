package com.firat.groceryscanner.ui

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.provider.Settings
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageCapture
import androidx.camera.core.ImageCaptureException
import androidx.camera.core.ImageProxy
import androidx.camera.core.Preview
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.listSaver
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
import com.firat.groceryscanner.data.OcrRowReconstructor
import com.firat.groceryscanner.data.ReceiptParser
import com.firat.groceryscanner.model.Receipt
import com.firat.groceryscanner.model.ReceiptLine
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.text.Text
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.latin.TextRecognizerOptions
import java.time.Instant
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlin.math.roundToInt

/**
 * Receipts — read and store only (v1, 2026-12-15, Firat's decision:
 * "Just read and store receipts for now"). No matching to stock and
 * no spend analytics in this round.
 *
 * Tap "Scan receipt", tap to photograph it (a tap is fine here —
 * receipts are long and need framing, unlike barcodes), ML Kit
 * reads the text on-device, and the review screen shows the parsed
 * shop / date / total / lines for editing before anything is saved.
 * Saved receipts live on-device via ReceiptStore.
 *
 * Spoken prompts confirm "Receipt saved"; there is no voice input
 * anywhere in the app (removed 2026-12-15).
 *
 * Navigation (2026-12-15): Firat asked to go back and forth
 * between the pages. A bottom navigation bar (Stock / Scan /
 * Receipts, in MainActivity) is always visible; on top of that
 * every Receipts sub-screen has a clear Back button, and the
 * system back gesture/button goes sub-screen -> list -> Stock.
 * Draft review state is saveable, so switching pages and coming
 * back does not lose an unsaved receipt review; saved receipts
 * live in the store and are never lost by navigating.
 */
@Composable
fun ReceiptsScreen(
    viewModel: ReceiptsViewModel,
    voice: VoicePrompter,
    onBackToStock: () -> Unit,
    modifier: Modifier = Modifier,
) {
    // Saveable so switching to Stock/Scan via the bottom bar and
    // coming back restores the sub-screen and any draft review.
    var modeName by rememberSaveable { mutableStateOf(ReceiptsMode.LIST.name) }
    val mode = ReceiptsMode.valueOf(modeName)
    fun goToMode(value: ReceiptsMode) { modeName = value.name }
    var selectedId by rememberSaveable { mutableStateOf<Long?>(null) }
    var draftRawText by rememberSaveable { mutableStateOf("") }
    var draftShop by rememberSaveable { mutableStateOf("") }
    var draftDate by rememberSaveable { mutableStateOf("") }
    var draftTotal by rememberSaveable { mutableStateOf("") }
    // Expected item count from "Items: 9" (-1 = not printed),
    // and parser correction notes, for review warnings.
    var draftExpectedCount by rememberSaveable { mutableStateOf(-1) }
    var draftNotes by rememberSaveable { mutableStateOf("") }
    val draftLines = rememberSaveable(
        saver = listSaver<androidx.compose.runtime.snapshots.SnapshotStateList<DraftLine>, String>(
            save = { lines ->
                lines.flatMap {
                    listOf(
                        it.text,
                        it.priceText,
                        it.cleanedName ?: "",
                        it.cleanedBrand ?: "",
                        it.cleanedCategory ?: "",
                        it.packSize ?: "",
                        it.confidence?.toString() ?: "",
                    )
                }
            },
            restore = { saved ->
                mutableStateListOf<DraftLine>().apply {
                    saved.chunked(7).forEach { fields ->
                        fun field(index: Int): String? =
                            fields.getOrElse(index) { "" }.takeIf { it.isNotEmpty() }
                        add(
                            DraftLine(
                                text = fields.getOrElse(0) { "" },
                                priceText = fields.getOrElse(1) { "" },
                                cleanedName = field(2),
                                cleanedBrand = field(3),
                                cleanedCategory = field(4),
                                packSize = field(5),
                                confidence = field(6)?.toDoubleOrNull(),
                            ),
                        )
                    }
                }
            },
        ),
    ) { mutableStateListOf<DraftLine>() }

    // System back: sub-screen -> receipts list -> Stock.
    BackHandler {
        if (mode == ReceiptsMode.LIST) {
            onBackToStock()
        } else {
            goToMode(ReceiptsMode.LIST)
        }
    }

    when (mode) {
        ReceiptsMode.LIST -> ReceiptListContent(
            viewModel = viewModel,
            onScanReceipt = { goToMode(ReceiptsMode.CAPTURE) },
            onOpenReceipt = { receipt ->
                selectedId = receipt.id
                goToMode(ReceiptsMode.DETAIL)
            },
            onBackToStock = onBackToStock,
            modifier = modifier,
        )
        ReceiptsMode.CAPTURE -> ReceiptCaptureContent(
            voice = voice,
            onRead = { parsed ->
                draftRawText = parsed.rawText
                draftShop = parsed.shop ?: ""
                draftDate = parsed.date ?: ""
                draftTotal = parsed.totalPence?.let { formatPounds(it) } ?: ""
                draftExpectedCount = parsed.expectedItemCount ?: -1
                draftNotes = parsed.notes.joinToString("\n")
                draftLines.clear()
                draftLines.addAll(
                    parsed.lines.map { line ->
                        DraftLine(
                            text = line.text,
                            priceText = line.pricePence?.let { formatPounds(it) } ?: "",
                            cleanedName = line.cleanedName,
                            cleanedBrand = line.cleanedBrand,
                            cleanedCategory = line.cleanedCategory,
                            packSize = line.packSize,
                            confidence = line.confidence,
                        )
                    },
                )
                goToMode(ReceiptsMode.REVIEW)
            },
            onCancel = { goToMode(ReceiptsMode.LIST) },
            onBackToStock = onBackToStock,
            modifier = modifier,
        )
        ReceiptsMode.REVIEW -> ReceiptReviewContent(
            shop = draftShop,
            onShopChange = { draftShop = it },
            date = draftDate,
            onDateChange = { draftDate = it },
            total = draftTotal,
            onTotalChange = { draftTotal = it },
            expectedItemCount = draftExpectedCount.takeIf { it >= 0 },
            notes = draftNotes.lines().filter { it.isNotBlank() },
            lines = draftLines,
            onSave = {
                viewModel.saveReceipt(
                    Receipt(
                        id = System.currentTimeMillis(),
                        store = draftShop.trim().ifBlank { null },
                        date = draftDate.trim().ifBlank { null },
                        totalPence = parsePounds(draftTotal),
                        lines = draftLines
                            .filter { it.text.isNotBlank() }
                            .map { line ->
                                ReceiptLine(
                                    text = line.text.trim(),
                                    pricePence = parsePounds(line.priceText),
                                    cleanedName = line.cleanedName,
                                    cleanedBrand = line.cleanedBrand,
                                    cleanedCategory = line.cleanedCategory,
                                    packSize = line.packSize,
                                    confidence = line.confidence,
                                )
                            },
                        rawText = draftRawText.ifBlank { null },
                        savedAt = Instant.now().toString(),
                    ),
                )
                goToMode(ReceiptsMode.LIST)
            },
            onDiscard = { goToMode(ReceiptsMode.LIST) },
            onBackToStock = onBackToStock,
            modifier = modifier,
        )
        ReceiptsMode.DETAIL -> {
            val receipt = viewModel.receipts.firstOrNull { it.id == selectedId }
            if (receipt == null) {
                // Deleted or gone — back to the list.
                LaunchedEffect(Unit) { goToMode(ReceiptsMode.LIST) }
            } else {
                ReceiptDetailContent(
                    receipt = receipt,
                    onDelete = {
                        viewModel.deleteReceipt(receipt)
                        goToMode(ReceiptsMode.LIST)
                    },
                    onBack = { goToMode(ReceiptsMode.LIST) },
                    onBackToStock = onBackToStock,
                    modifier = modifier,
                )
            }
        }
    }
}

private enum class ReceiptsMode { LIST, CAPTURE, REVIEW, DETAIL }

private data class DraftLine(
    val text: String,
    val priceText: String,
    // Cleaned fields (0.7.1) ride along if present; fresh OCR
    // drafts have none until Muse cleans the saved receipt.
    val cleanedName: String? = null,
    val cleanedBrand: String? = null,
    val cleanedCategory: String? = null,
    val packSize: String? = null,
    val confidence: Double? = null,
)

// ---- List ---------------------------------------------------------------

@Composable
private fun ReceiptListContent(
    viewModel: ReceiptsViewModel,
    onScanReceipt: () -> Unit,
    onOpenReceipt: (Receipt) -> Unit,
    onBackToStock: () -> Unit,
    modifier: Modifier = Modifier,
) {
    LazyColumn(modifier = modifier.padding(16.dp)) {
        item {
            OutlinedButton(
                onClick = onBackToStock,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Text("← Back to Stock")
            }
            Spacer(modifier = Modifier.height(12.dp))
            Text(
                "Receipts",
                style = MaterialTheme.typography.headlineMedium,
                modifier = Modifier.padding(bottom = 4.dp),
            )
            Text(
                "Photograph a receipt and the phone reads and stores it. " +
                    "You can check and fix the lines before saving.",
                style = MaterialTheme.typography.bodyMedium,
                modifier = Modifier.padding(bottom = 16.dp),
            )
            Button(
                onClick = onScanReceipt,
                modifier = Modifier
                    .fillMaxWidth()
                    .height(56.dp),
            ) {
                Text("Scan receipt", style = MaterialTheme.typography.titleLarge)
            }
            viewModel.statusMessage?.let { message ->
                Text(
                    message,
                    style = MaterialTheme.typography.bodyMedium,
                    modifier = Modifier.padding(top = 8.dp),
                )
            }
            if (viewModel.receipts.isEmpty()) {
                Text(
                    "No receipts saved yet.",
                    style = MaterialTheme.typography.bodyLarge,
                    modifier = Modifier.padding(top = 16.dp),
                )
            }
        }
        items(viewModel.receipts) { receipt ->
            Card(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(vertical = 4.dp),
                colors = CardDefaults.cardColors(
                    containerColor = MaterialTheme.colorScheme.surfaceVariant,
                ),
                onClick = { onOpenReceipt(receipt) },
            ) {
                Column(modifier = Modifier.padding(12.dp)) {
                    Text(
                        receipt.store ?: "Unknown shop",
                        style = MaterialTheme.typography.titleMedium,
                    )
                    Row {
                        Text(
                            (receipt.date ?: "No date") + "  •  ",
                            style = MaterialTheme.typography.bodyMedium,
                        )
                        Text(
                            receipt.totalPence?.let { "£" + formatPounds(it) }
                                ?: "No total",
                            style = MaterialTheme.typography.bodyMedium,
                        )
                        Text(
                            "  •  ${receipt.lines.size} lines",
                            style = MaterialTheme.typography.bodyMedium,
                        )
                    }
                }
            }
        }
    }
}

/**
 * ML Kit's plain text is column-ordered on receipts (codes,
 * then names, then prices), which mispaired every name and
 * price on Firat's M&S retest. So collect every OCR element
 * with its bounding box, rebuild the visual rows, and parse
 * those. Both the reconstructed rows and ML Kit's original
 * text are stored as the receipt's raw text. Falls back to
 * plain-text parsing if no bounding boxes are available.
 */
private fun parseVisionText(visionText: Text): ReceiptParser.ParsedReceipt {
    val fragments = mutableListOf<OcrRowReconstructor.Fragment>()
    for (block in visionText.textBlocks) {
        for (line in block.lines) {
            val elements = line.elements
            if (elements.isEmpty()) {
                line.boundingBox?.let { box ->
                    fragments.add(
                        OcrRowReconstructor.Fragment(
                            text = line.text,
                            left = box.left,
                            top = box.top,
                            right = box.right,
                            bottom = box.bottom,
                        ),
                    )
                }
            } else {
                for (element in elements) {
                    element.boundingBox?.let { box ->
                        fragments.add(
                            OcrRowReconstructor.Fragment(
                                text = element.text,
                                left = box.left,
                                top = box.top,
                                right = box.right,
                                bottom = box.bottom,
                            ),
                        )
                    }
                }
            }
        }
    }
    val rows = OcrRowReconstructor.reconstruct(fragments)
    if (rows.isEmpty()) {
        return ReceiptParser.parse(visionText.text)
    }
    val storedRawText = rows.joinToString("\n") +
        "\n--- ML Kit original text ---\n" + visionText.text
    return ReceiptParser.parseRows(rows, storedRawText)
}

// ---- Capture ------------------------------------------------------------

@Composable
private fun ReceiptCaptureContent(
    voice: VoicePrompter,
    onRead: (ReceiptParser.ParsedReceipt) -> Unit,
    onCancel: () -> Unit,
    onBackToStock: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val recognizer = remember {
        TextRecognition.getClient(TextRecognizerOptions.DEFAULT_OPTIONS)
    }
    var cameraProvider by remember { mutableStateOf<ProcessCameraProvider?>(null) }
    var imageCapture by remember { mutableStateOf<ImageCapture?>(null) }
    var reading by remember { mutableStateOf(false) }
    var readError by remember { mutableStateOf<String?>(null) }

    var cameraGranted by remember {
        mutableStateOf(
            ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) ==
                PackageManager.PERMISSION_GRANTED,
        )
    }
    var permissionAsked by rememberSaveable { mutableStateOf(false) }
    val permissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission(),
    ) { granted ->
        cameraGranted = granted
        if (!cameraGranted) {
            voice.speak("Camera permission is needed to read a receipt. You can turn it on in Settings.")
        }
    }

    LaunchedEffect(Unit) {
        if (!cameraGranted && !permissionAsked) {
            permissionAsked = true
            permissionLauncher.launch(Manifest.permission.CAMERA)
        }
        if (cameraGranted) {
            voice.speak("Show me the receipt, then tap Capture.")
        }
    }

    val previewView = remember {
        PreviewView(context).apply { scaleType = PreviewView.ScaleType.FILL_CENTER }
    }

    LaunchedEffect(cameraGranted, lifecycleOwner) {
        if (!cameraGranted) return@LaunchedEffect
        val provider = withContext(Dispatchers.IO) {
            ProcessCameraProvider.getInstance(context).get()
        }
        cameraProvider = provider
        val preview = Preview.Builder().build()
            .also { it.setSurfaceProvider(previewView.surfaceProvider) }
        val capture = ImageCapture.Builder().build()
        imageCapture = capture
        try {
            provider.unbindAll()
            provider.bindToLifecycle(
                lifecycleOwner,
                CameraSelector.DEFAULT_BACK_CAMERA,
                preview,
                capture,
            )
        } catch (e: Exception) {
            voice.speak("The camera isn't available right now.")
            readError = "The camera isn't available right now."
        }
    }
    DisposableEffect(Unit) {
        onDispose {
            cameraProvider?.unbindAll()
            try {
                recognizer.close()
            } catch (e: Exception) {
            }
        }
    }

    fun captureReceipt() {
        val capture = imageCapture ?: return
        if (reading) return
        reading = true
        readError = null
        capture.takePicture(
            ContextCompat.getMainExecutor(context),
            object : ImageCapture.OnImageCapturedCallback() {
                override fun onCaptureSuccess(image: ImageProxy) {
                    val mediaImage = image.image
                    if (mediaImage == null) {
                        reading = false
                        readError = "That photo didn't come out — try again."
                        image.close()
                        return
                    }
                    val input = InputImage.fromMediaImage(
                        mediaImage,
                        image.imageInfo.rotationDegrees,
                    )
                    recognizer.process(input)
                        .addOnSuccessListener { visionText ->
                            reading = false
                            onRead(parseVisionText(visionText))
                        }
                        .addOnFailureListener {
                            reading = false
                            readError = "Couldn't read that receipt — try again " +
                                "with it flat and well lit."
                            voice.speak("Couldn't read that receipt. Try again.")
                        }
                        .addOnCompleteListener {
                            image.close()
                        }
                }

                override fun onError(exception: ImageCaptureException) {
                    reading = false
                    readError = "That photo didn't come out — try again."
                }
            },
        )
    }

    Box(modifier = modifier.fillMaxSize()) {
        if (cameraGranted) {
            AndroidView(factory = { previewView }, modifier = Modifier.fillMaxSize())
            Column(
                modifier = Modifier
                    .align(Alignment.TopCenter)
                    .fillMaxWidth()
                    .background(Color.Black.copy(alpha = 0.55f))
                    .padding(16.dp),
            ) {
                Text(
                    text = if (reading) "Reading the receipt…" else "Show me the receipt",
                    style = MaterialTheme.typography.headlineMedium,
                    color = Color.White,
                    textAlign = TextAlign.Center,
                    modifier = Modifier.fillMaxWidth(),
                )
                Text(
                    text = "Lay it flat, fill the screen, then tap Capture. " +
                        "Long receipts: photograph the part with the items and total.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = Color.White,
                    textAlign = TextAlign.Center,
                    modifier = Modifier.fillMaxWidth(),
                )
                readError?.let { error ->
                    Text(
                        text = error,
                        style = MaterialTheme.typography.bodyLarge,
                        color = Color(0xFFFFC107),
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
                Button(
                    onClick = { captureReceipt() },
                    enabled = !reading,
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(56.dp),
                ) {
                    Text(
                        if (reading) "Reading…" else "Capture receipt",
                        style = MaterialTheme.typography.titleLarge,
                    )
                }
                Row {
                    TextButton(onClick = onCancel) {
                        Text("← Back to receipts", color = Color.White)
                    }
                    TextButton(onClick = onBackToStock) {
                        Text("Back to Stock", color = Color.White)
                    }
                }
            }
        } else {
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(24.dp),
                verticalArrangement = Arrangement.Center,
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Text(
                    text = "Camera permission is needed to read a receipt",
                    style = MaterialTheme.typography.headlineMedium,
                    textAlign = TextAlign.Center,
                )
                Spacer(modifier = Modifier.height(12.dp))
                Text(
                    text = "The photo is read on the phone — nothing is sent " +
                        "anywhere. Turn the permission on in Settings, then " +
                        "come back and scan the receipt.",
                    style = MaterialTheme.typography.bodyLarge,
                    textAlign = TextAlign.Center,
                )
                Spacer(modifier = Modifier.height(24.dp))
                Button(
                    onClick = {
                        context.startActivity(
                            Intent(
                                Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                                Uri.fromParts("package", context.packageName, null),
                            ),
                        )
                    },
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text("Open settings")
                }
                Spacer(modifier = Modifier.height(8.dp))
                TextButton(onClick = onCancel) {
                    Text("← Back to receipts")
                }
                TextButton(onClick = onBackToStock) {
                    Text("Back to Stock")
                }
            }
        }
    }
}

// ---- Review -------------------------------------------------------------

@Composable
private fun ReceiptReviewContent(
    shop: String,
    onShopChange: (String) -> Unit,
    date: String,
    onDateChange: (String) -> Unit,
    total: String,
    onTotalChange: (String) -> Unit,
    expectedItemCount: Int?,
    notes: List<String>,
    lines: MutableList<DraftLine>,
    onSave: () -> Unit,
    onDiscard: () -> Unit,
    onBackToStock: () -> Unit,
    modifier: Modifier = Modifier,
) {
    // Live count/sum warnings (v1.3): recomputed as Firat
    // edits, so fixing a missed/misread line clears them.
    // They never block saving.
    val foundCount = lines.count { it.text.isNotBlank() }
    val totalPence = parsePounds(total)
    val itemsSumPence = lines
        .filter { it.text.isNotBlank() }
        .sumOf { parsePounds(it.priceText) ?: 0 }
    val warnings = buildList {
        if (expectedItemCount != null && foundCount != expectedItemCount) {
            add(
                "Receipt says $expectedItemCount items, found $foundCount " +
                    "— check for a missed line.",
            )
        }
        if (totalPence != null && foundCount > 0 && itemsSumPence != totalPence) {
            add(
                "Items add up to £${formatPounds(itemsSumPence)}, total is " +
                    "£${formatPounds(totalPence)} — check for a missed " +
                    "or misread line.",
            )
        }
    }

    LazyColumn(modifier = modifier.padding(16.dp)) {
        item {
            Row {
                OutlinedButton(onClick = onDiscard) {
                    Text("← Back to receipts")
                }
                Spacer(modifier = Modifier.width(8.dp))
                OutlinedButton(onClick = onBackToStock) {
                    Text("Back to Stock")
                }
            }
            Spacer(modifier = Modifier.height(12.dp))
            Text(
                "Check the receipt",
                style = MaterialTheme.typography.headlineMedium,
                modifier = Modifier.padding(bottom = 4.dp),
            )
            Text(
                "Fix anything misread, delete lines that aren't shopping, " +
                    "then save. Blank shop, date or total is fine.",
                style = MaterialTheme.typography.bodyMedium,
                modifier = Modifier.padding(bottom = 16.dp),
            )
            OutlinedTextField(
                value = shop,
                onValueChange = onShopChange,
                label = { Text("Shop") },
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
            )
            Spacer(modifier = Modifier.height(8.dp))
            Row(modifier = Modifier.fillMaxWidth()) {
                OutlinedTextField(
                    value = date,
                    onValueChange = onDateChange,
                    label = { Text("Date (yyyy-mm-dd)") },
                    singleLine = true,
                    modifier = Modifier.weight(1f),
                )
                Spacer(modifier = Modifier.width(8.dp))
                OutlinedTextField(
                    value = total,
                    onValueChange = onTotalChange,
                    label = { Text("Total £") },
                    singleLine = true,
                    modifier = Modifier.width(120.dp),
                )
            }
            if (notes.isNotEmpty() || warnings.isNotEmpty()) {
                Spacer(modifier = Modifier.height(16.dp))
                Card(
                    colors = CardDefaults.cardColors(
                        containerColor = MaterialTheme.colorScheme.errorContainer,
                    ),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Column(modifier = Modifier.padding(12.dp)) {
                        for (note in notes) {
                            Text(
                                note,
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onErrorContainer,
                            )
                        }
                        for (warning in warnings) {
                            Text(
                                warning,
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onErrorContainer,
                            )
                        }
                    }
                }
            }
            Spacer(modifier = Modifier.height(16.dp))
            Text(
                "Lines (${lines.size})",
                style = MaterialTheme.typography.titleLarge,
                modifier = Modifier.padding(bottom = 8.dp),
            )
            if (lines.isEmpty()) {
                Text(
                    "No lines were read. Add them below, or discard and retake the photo.",
                    style = MaterialTheme.typography.bodyMedium,
                )
            }
        }
        itemsIndexed(lines) { index, line ->
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(vertical = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    // Raw text stays editable; cleaned name (when
                    // Muse has identified the product) shows as
                    // the primary label above it.
                    line.cleanedName?.takeIf { it.isNotBlank() }?.let { cleaned ->
                        Text(
                            cleaned,
                            style = MaterialTheme.typography.bodyLarge,
                        )
                        cleanedSubtitle(line.cleanedBrand, line.packSize)?.let {
                            Text(
                                it,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                    OutlinedTextField(
                        value = line.text,
                        onValueChange = { lines[index] = line.copy(text = it) },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
                Spacer(modifier = Modifier.width(8.dp))
                OutlinedTextField(
                    value = line.priceText,
                    onValueChange = { lines[index] = line.copy(priceText = it) },
                    label = { Text("£") },
                    singleLine = true,
                    modifier = Modifier.width(90.dp),
                )
                TextButton(onClick = { lines.removeAt(index) }) {
                    Text("Delete")
                }
            }
        }
        item {
            TextButton(onClick = { lines.add(DraftLine(text = "", priceText = "")) }) {
                Text("Add a line")
            }
            Spacer(modifier = Modifier.height(16.dp))
            Button(
                onClick = onSave,
                modifier = Modifier
                    .fillMaxWidth()
                    .height(56.dp),
            ) {
                Text("Save receipt", style = MaterialTheme.typography.titleLarge)
            }
            Spacer(modifier = Modifier.height(8.dp))
            OutlinedButton(
                onClick = onDiscard,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Text("Discard")
            }
        }
    }
}

// ---- Detail -------------------------------------------------------------

@Composable
private fun ReceiptDetailContent(
    receipt: Receipt,
    onDelete: () -> Unit,
    onBack: () -> Unit,
    onBackToStock: () -> Unit,
    modifier: Modifier = Modifier,
) {
    LazyColumn(modifier = modifier.padding(16.dp)) {
        item {
            Row {
                OutlinedButton(onClick = onBack) {
                    Text("← Back to receipts")
                }
                Spacer(modifier = Modifier.width(8.dp))
                OutlinedButton(onClick = onBackToStock) {
                    Text("Back to Stock")
                }
            }
            Spacer(modifier = Modifier.height(12.dp))
            Text(
                receipt.store ?: "Unknown shop",
                style = MaterialTheme.typography.headlineMedium,
                modifier = Modifier.padding(bottom = 4.dp),
            )
            Text(
                (receipt.date ?: "No date") + "  •  " +
                    (receipt.totalPence?.let { "£" + formatPounds(it) } ?: "No total"),
                style = MaterialTheme.typography.bodyLarge,
                modifier = Modifier.padding(bottom = 16.dp),
            )
        }
        items(receipt.lines) { line ->
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(vertical = 4.dp),
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    val cleaned = line.cleanedName?.takeIf { it.isNotBlank() }
                    if (cleaned != null) {
                        // Cleaned product name primary, raw receipt
                        // text kept as a smaller subtitle.
                        Text(
                            cleaned,
                            style = MaterialTheme.typography.bodyLarge,
                        )
                        cleanedSubtitle(line.cleanedBrand, line.packSize)?.let {
                            Text(
                                it,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        if (!cleaned.equals(line.text, ignoreCase = true)) {
                            Text(
                                line.text,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    } else {
                        Text(
                            line.text,
                            style = MaterialTheme.typography.bodyMedium,
                        )
                    }
                }
                line.pricePence?.let { price ->
                    Text(
                        "£" + formatPounds(price),
                        style = MaterialTheme.typography.bodyMedium,
                    )
                }
            }
        }
        item {
            Spacer(modifier = Modifier.height(24.dp))
            OutlinedButton(
                onClick = onDelete,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Text("Delete this receipt")
            }
            Spacer(modifier = Modifier.height(8.dp))
            TextButton(onClick = onBack) {
                Text("← Back to receipts")
            }
            TextButton(onClick = onBackToStock) {
                Text("Back to Stock")
            }
        }
    }
}

/** "Brand • pack size" subtitle for a cleaned line, if either
 *  is present. */
private fun cleanedSubtitle(brand: String?, packSize: String?): String? =
    listOfNotNull(
        brand?.takeIf { it.isNotBlank() },
        packSize?.takeIf { it.isNotBlank() },
    ).joinToString("  •  ").takeIf { it.isNotEmpty() }

// ---- Money helpers --------------------------------------------------------

private fun formatPounds(pence: Int): String {
    val sign = if (pence < 0) "-" else ""
    val absolute = kotlin.math.abs(pence)
    return sign + (absolute / 100).toString() + "." +
        (absolute % 100).toString().padStart(2, '0')
}

private fun parsePounds(text: String): Int? {
    val cleaned = text.trim().removePrefix("£").trim()
    if (cleaned.isEmpty()) return null
    val value = cleaned.toDoubleOrNull() ?: return null
    return (value * 100).roundToInt()
}
