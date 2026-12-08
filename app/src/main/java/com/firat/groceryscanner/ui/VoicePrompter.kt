package com.firat.groceryscanner.ui

import android.content.Context
import android.media.AudioManager
import android.media.ToneGenerator
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import android.speech.tts.Voice
import java.util.Locale
import java.util.UUID

/**
 * M2 — spoken prompts.
 *
 * The browser voice failed the brief ("really robotic and annoying"),
 * so the native app must use the most natural Google voice available
 * on the Pixel 9, at normal pitch and normal speed, with no artificial
 * lowering or effects. This class picks the best on-device English
 * voice — en-GB first, then any English, highest quality first,
 * preferring a Google voice — and speaks at pitch 1.0 / rate 1.0.
 * If the best on-device voice still sounds robotic in testing, that
 * is a defect to fix in M4, not something to accept and move on.
 *
 * Speech before TTS has finished initialising is queued, never
 * dropped. [beep] is the short confirmation tone on a confident
 * barcode read — the phone beeps, then speaks the product name.
 * Call [shutdown] when the scanner screen leaves.
 */
class VoicePrompter(context: Context) {

    private var tts: TextToSpeech? = null
    private var ready = false
    private val pending = ArrayDeque<String>()
    private var toneGenerator: ToneGenerator? = null

    init {
        tts = TextToSpeech(context.applicationContext) { status ->
            if (status != TextToSpeech.SUCCESS) return@TextToSpeech
            val engine = tts ?: return@TextToSpeech
            engine.language = Locale.UK
            pickBestVoice(engine)
            engine.setPitch(1.0f) // normal pitch — never lowered for effect
            engine.setSpeechRate(1.0f) // normal speed
            engine.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
                override fun onStart(utteranceId: String?) = Unit
                override fun onDone(utteranceId: String?) = Unit
                override fun onError(utteranceId: String?) = Unit
            })
            ready = true
            while (pending.isNotEmpty()) {
                speakQueued(pending.removeFirst())
            }
        }
    }

    /**
     * Most natural voice available on the device: en-GB first, then any
     * English voice; highest quality first; a Google voice first when
     * quality ties. Falls back to the engine default when no English
     * voice is installed at all.
     */
    private fun pickBestVoice(engine: TextToSpeech) {
        val english = engine.voices
            ?.filter { it.locale.language == "en" }
            ?: return
        if (english.isEmpty()) return
        val best = english.sortedWith(
            compareByDescending<Voice> { it.locale.country == "GB" }
                .thenByDescending { it.quality }
                .thenByDescending { "google" in it.name.lowercase() },
        ).firstOrNull() ?: return
        engine.voice = best
    }

    /** Speak, queuing after the previous prompt so guidance stays in order. */
    fun speak(text: String) {
        if (text.isBlank()) return
        if (!ready) {
            pending.addLast(text)
            return
        }
        speakQueued(text)
    }

    /** Queue a prompt behind whatever is currently being said. */
    private fun speakQueued(text: String) {
        tts?.speak(text, TextToSpeech.QUEUE_ADD, null, UUID.randomUUID().toString())
    }

    /** Interrupt whatever is being said and speak this instead. */
    fun speakNow(text: String) {
        tts?.speak(text, TextToSpeech.QUEUE_FLUSH, null, UUID.randomUUID().toString())
    }

    /** Short confirmation beep on a confident barcode read. Never crashes if audio is unavailable. */
    fun beep() {
        try {
            val generator = toneGenerator
                ?: ToneGenerator(AudioManager.STREAM_MUSIC, 100).also { toneGenerator = it }
            generator.startTone(ToneGenerator.TONE_PROP_BEEP, 150)
        } catch (e: Exception) {
            // No beep is a minor loss; the spoken confirmation still happens.
        }
    }

    fun shutdown() {
        try {
            toneGenerator?.release()
        } catch (e: Exception) {
        } finally {
            toneGenerator = null
        }
        tts?.shutdown()
        tts = null
        ready = false
    }
}
