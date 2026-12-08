package com.firat.groceryscanner.ui

import androidx.camera.core.ImageAnalysis
import androidx.camera.core.ImageProxy
import java.time.LocalDate

/**
 * M3 — one CameraX analyser that switches between the two M2/M3
 * phases of a scan.
 *
 * CameraX binds a single analyser to an ImageAnalysis use case, so
 * the barcode and expiry analysers cannot both be bound at once.
 * This wrapper owns both and forwards each frame to whichever one
 * the current phase needs. The screen sets [mode] from the
 * ViewModel phase: BARCODE while looking for the next item,
 * EXPIRY while reading that item's date. The barcode cooldown and
 * the expiry 2-frame gate both live in their own analysers and are
 * untouched by the switch.
 */
class ScannerAnalyzer(
    onBarcode: (String) -> Unit,
    onExpiryDate: (LocalDate) -> Unit,
) : ImageAnalysis.Analyzer {

    enum class Mode { BARCODE, EXPIRY }

    @Volatile
    var mode: Mode = Mode.BARCODE

    private val barcodeAnalyzer = BarcodeAnalyzer(onBarcode)
    private val expiryAnalyzer = ExpiryDateAnalyzer(onExpiryDate)

    override fun analyze(imageProxy: ImageProxy) {
        when (mode) {
            Mode.BARCODE -> barcodeAnalyzer.analyze(imageProxy)
            Mode.EXPIRY -> expiryAnalyzer.analyze(imageProxy)
        }
    }

    /** Ready for a new item's date. Called when the expiry phase starts. */
    fun resetExpiry() {
        expiryAnalyzer.reset()
    }

    fun close() {
        barcodeAnalyzer.close()
        expiryAnalyzer.close()
    }
}
