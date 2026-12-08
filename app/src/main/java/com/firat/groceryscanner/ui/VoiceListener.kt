package com.firat.groceryscanner.ui

import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import java.util.Locale

/**
 * M3 — voice fallback for the expiry date: listen once, on-device.
 *
 * Used only when ML Kit could not read the date confidently: the
 * ViewModel has already spoken "I can't read that date — tell me
 * what it says, or say 'estimate it'." This class then listens for
 * ONE utterance and delivers exactly one callback — either the
 * recognised text, or no-result (error, no speech, timeout). It
 * never listens continuously and never keeps the microphone open
 * after the answer: the session is released as soon as it delivers.
 *
 * No speech recognition happens without the microphone permission:
 * [canListen] is false until the screen has been granted
 * RECORD_AUDIO (the screen sets [micGranted] from the permission
 * result), and false on a device with no recogniser installed. In
 * either case the caller falls straight back to the auto-estimate.
 *
 * A fresh recogniser is created for every listen, so a previous
 * session can never leak into the next one.
 */
class VoiceListener(context: Context) {

    private val appContext = context.applicationContext

    /** Set by the screen from the RECORD_AUDIO permission result. */
    var micGranted: Boolean = false

    private var recognizer: SpeechRecognizer? = null
    private var delivered = false
    private var onResult: ((String) -> Unit)? = null
    private var onNoResult: (() -> Unit)? = null

    fun canListen(): Boolean =
        micGranted && SpeechRecognizer.isRecognitionAvailable(appContext)

    /**
     * Listen once. Exactly one of the callbacks fires, at most once.
     * Call [stopListening] to end the session early (the ViewModel's
     * silence watchdog does this after ~8 seconds).
     */
    fun listenOnce(onResult: (String) -> Unit, onNoResult: () -> Unit) {
        if (!canListen()) {
            onNoResult()
            return
        }
        destroy()
        delivered = false
        this.onResult = onResult
        this.onNoResult = onNoResult
        try {
            val recognizer = SpeechRecognizer.createSpeechRecognizer(appContext)
                .also { this.recognizer = it }
            recognizer.setRecognitionListener(object : RecognitionListener {
                override fun onReadyForSpeech(params: Bundle?) = Unit
                override fun onBeginningOfSpeech() = Unit
                override fun onRmsChanged(rmsdB: Float) = Unit
                override fun onBufferReceived(buffer: ByteArray?) = Unit
                override fun onEndOfSpeech() = Unit
                override fun onPartialResults(partialResults: Bundle?) = Unit
                override fun onEvent(eventType: Int, params: Bundle?) = Unit
                override fun onError(error: Int) {
                    deliverNoResult()
                }

                override fun onResults(results: Bundle?) {
                    val text = results
                        ?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                        ?.firstOrNull { it.isNotBlank() }
                    if (text != null) deliverResult(text) else deliverNoResult()
                }
            })
            val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
                putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
                putExtra(RecognizerIntent.EXTRA_LANGUAGE, Locale.UK.toString())
                putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 1)
                putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, false)
            }
            recognizer.startListening(intent)
        } catch (e: Exception) {
            deliverNoResult()
        }
    }

    /** End the current listen early. The error callback may still fire; it is ignored. */
    fun stopListening() {
        try {
            recognizer?.stopListening()
        } catch (e: Exception) {
        }
    }

    /** Release the recogniser entirely. Safe to call when idle. */
    fun destroy() {
        try {
            recognizer?.cancel()
            recognizer?.destroy()
        } catch (e: Exception) {
        } finally {
            recognizer = null
            onResult = null
            onNoResult = null
        }
    }

    private fun deliverResult(text: String) {
        if (delivered) return
        delivered = true
        onResult?.invoke(text)
        onResult = null
        onNoResult = null
    }

    private fun deliverNoResult() {
        if (delivered) return
        delivered = true
        onNoResult?.invoke()
        onResult = null
        onNoResult = null
    }
}
