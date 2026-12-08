package com.firat.groceryscanner.ui

import androidx.camera.core.ImageAnalysis
import androidx.camera.core.ImageProxy
import com.google.mlkit.vision.barcode.BarcodeScannerOptions
import com.google.mlkit.vision.barcode.BarcodeScanning
import com.google.mlkit.vision.barcode.common.Barcode
import com.google.mlkit.vision.common.InputImage

/**
 * M2 — continuous frame analysis.
 *
 * ML Kit decodes barcodes on-device, so this works offline. A barcode
 * only counts as a confident read when the SAME raw value is decoded
 * in two consecutive frames — that is the auto-capture confidence
 * gate: one stray frame never saves an item. After a read fires, the
 * same barcode is ignored for [COOLDOWN_MS] so holding one item in
 * front of the camera does not save it five times; scanning a second
 * identical item means holding it up again after the pause.
 *
 * Frames are only submitted while the previous frame is still being
 * processed, so the analyser never falls behind the camera.
 */
class BarcodeAnalyzer(
    private val onBarcode: (String) -> Unit,
) : ImageAnalysis.Analyzer {

    private val scanner = BarcodeScanning.getClient(
        BarcodeScannerOptions.Builder()
            .setBarcodeFormats(Barcode.FORMAT_ALL_FORMATS)
            .build(),
    )

    @Volatile
    private var processing = false
    private var lastValue: String? = null
    private var lastValueCount = 0
    private var lastFiredAtMs = 0L

    override fun analyze(imageProxy: ImageProxy) {
        if (processing) {
            imageProxy.close()
            return
        }
        val mediaImage = imageProxy.image
        if (mediaImage == null) {
            imageProxy.close()
            return
        }
        processing = true
        val image = InputImage.fromMediaImage(mediaImage, imageProxy.imageInfo.rotationDegrees)
        scanner.process(image)
            .addOnSuccessListener { barcodes ->
                val value = barcodes.firstOrNull { !it.rawValue.isNullOrBlank() }?.rawValue
                if (value != null) {
                    if (value == lastValue) lastValueCount++ else {
                        lastValue = value
                        lastValueCount = 1
                    }
                    val now = System.currentTimeMillis()
                    if (lastValueCount >= CONFIRM_FRAMES && now - lastFiredAtMs > COOLDOWN_MS) {
                        lastFiredAtMs = now
                        lastValueCount = 0
                        onBarcode(value)
                    }
                } else {
                    lastValue = null
                    lastValueCount = 0
                }
            }
            .addOnCompleteListener {
                processing = false
                imageProxy.close()
            }
    }

    fun close() {
        try {
            scanner.close()
        } catch (e: Exception) {
        }
    }

    companion object {
        /** Same barcode in this many consecutive frames = confident. */
        private const val CONFIRM_FRAMES = 2

        /** Ignore a barcode for this long after it fired (ms). */
        private const val COOLDOWN_MS = 5_000L
    }
}
