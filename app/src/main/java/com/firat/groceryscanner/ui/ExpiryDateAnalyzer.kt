package com.firat.groceryscanner.ui

import androidx.camera.core.ImageAnalysis
import androidx.camera.core.ImageProxy
import com.firat.groceryscanner.data.ExpiryDateParser
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.latin.TextRecognizerOptions
import java.time.LocalDate

/**
 * M3 — continuous frame analysis for expiry dates.
 *
 * ML Kit Text Recognition runs on-device, so this works offline.
 * A date only counts as a confident read when the SAME parsed date
 * comes out of two consecutive frames that produced a date — the
 * same confidence gate as [BarcodeAnalyzer]: one stray frame never
 * saves a date. A frame with no plausible date resets the count,
 * and [ExpiryDateParser] already rejects implausible or past dates,
 * so a low-confidence read can never be saved silently.
 *
 * After firing once, this analyser stays quiet until [reset] is
 * called (the screen resets it each time a new item's expiry phase
 * starts), so one item cannot save twice.
 *
 * Frames are only submitted while the previous frame is still being
 * processed, so the analyser never falls behind the camera.
 */
class ExpiryDateAnalyzer(
    private val onExpiryDate: (LocalDate) -> Unit,
) : ImageAnalysis.Analyzer {

    private val recognizer = TextRecognition.getClient(TextRecognizerOptions.DEFAULT_OPTIONS)

    @Volatile
    private var processing = false
    private var lastDate: LocalDate? = null
    private var lastDateCount = 0
    private var fired = false

    override fun analyze(imageProxy: ImageProxy) {
        if (processing || fired) {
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
        recognizer.process(image)
            .addOnSuccessListener { visionText ->
                val date = ExpiryDateParser.parseOcr(visionText.text)
                if (date != null) {
                    if (date == lastDate) lastDateCount++ else {
                        lastDate = date
                        lastDateCount = 1
                    }
                    if (lastDateCount >= CONFIRM_FRAMES) {
                        fired = true
                        lastDateCount = 0
                        onExpiryDate(date)
                    }
                } else {
                    lastDate = null
                    lastDateCount = 0
                }
            }
            .addOnCompleteListener {
                processing = false
                imageProxy.close()
            }
    }

    /** Ready for a new item's date. Called when the expiry phase starts. */
    fun reset() {
        lastDate = null
        lastDateCount = 0
        fired = false
    }

    fun close() {
        try {
            recognizer.close()
        } catch (e: Exception) {
        }
    }

    companion object {
        /** Same parsed date in this many consecutive frames = confident. */
        private const val CONFIRM_FRAMES = 2
    }
}
