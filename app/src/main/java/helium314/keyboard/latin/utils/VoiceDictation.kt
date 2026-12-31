// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.latin.utils

import android.Manifest
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import androidx.core.content.ContextCompat
import helium314.keyboard.latin.LatinIME
import helium314.keyboard.latin.settings.Settings

/**
 * Background dictation: recognizes speech without showing the Google voice panel and types the result.
 * Keeps listening until there is no speech for [SILENCE_MS], or the user taps the microphone again.
 * A sentence start gets a capital letter, and 3 seconds of silence end the text with a period.
 */
object VoiceDictation {
    private const val SILENCE_MS = 3000L
    private const val START_TIMEOUT_MS = 8000L
    private const val RMS_THRESHOLD = 4f

    private val handler = Handler(Looper.getMainLooper())
    private var recognizer: SpeechRecognizer? = null
    private var ime: LatinIME? = null
    private var active = false
    private var spoke = false
    private var periodPending = false
    private var lastVoice = 0L

    /** called on the main thread when listening starts (true) or ends (false) */
    var onStateChanged: ((Boolean) -> Unit)? = null

    private val watchdog = object : Runnable {
        override fun run() {
            if (!active) return
            val limit = if (spoke) SILENCE_MS else START_TIMEOUT_MS
            if (SystemClock.elapsedRealtime() - lastVoice > limit) stop(withPeriod = spoke)
            else handler.postDelayed(this, 300)
        }
    }

    /** @return true if the click was handled, false to fall back to the old voice input */
    fun handle(context: Context): Boolean {
        var c: Context? = context
        while (c is ContextWrapper && c !is LatinIME) c = c.baseContext
        val service = c as? LatinIME ?: return false
        if (!SpeechRecognizer.isRecognitionAvailable(service)) return false
        if (active) {
            stop(withPeriod = false)
            return true
        }
        if (ContextCompat.checkSelfPermission(service, Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            val intent = Intent(service, VoicePermissionActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            service.startActivity(intent)
            return true
        }
        release()
        ime = service
        active = true
        spoke = false
        lastVoice = SystemClock.elapsedRealtime()
        onStateChanged?.invoke(true)
        handler.postDelayed(watchdog, 300)
        listen()
        return true
    }

    private fun listen() {
        val service = ime
        if (!active || service == null) return release()
        recognizer?.destroy()
        val r = SpeechRecognizer.createSpeechRecognizer(service)
        recognizer = r
        r.setRecognitionListener(object : RecognitionListener {
            override fun onReadyForSpeech(params: Bundle?) {}
            override fun onBufferReceived(buffer: ByteArray?) {}
            override fun onEndOfSpeech() {}
            override fun onEvent(eventType: Int, params: Bundle?) {}

            override fun onBeginningOfSpeech() {
                spoke = true
                lastVoice = SystemClock.elapsedRealtime()
            }

            override fun onRmsChanged(rmsdB: Float) {
                if (rmsdB > RMS_THRESHOLD) lastVoice = SystemClock.elapsedRealtime()
            }

            override fun onPartialResults(partialResults: Bundle?) {
                lastVoice = SystemClock.elapsedRealtime()
            }

            override fun onError(error: Int) {
                val recoverable = error == SpeechRecognizer.ERROR_NO_MATCH || error == SpeechRecognizer.ERROR_SPEECH_TIMEOUT
                if (active && recoverable) handler.post { listen() } else release()
            }

            override fun onResults(results: Bundle?) {
                val text = results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull()
                if (!text.isNullOrBlank()) service.onTextInput(prepare(service, text.trim()))
                if (active) handler.post { listen() } else release()
            }
        })
        val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH)
            .putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            .putExtra(RecognizerIntent.EXTRA_LANGUAGE, Settings.getValues().mLocale.toLanguageTag())
            .putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
            .putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_COMPLETE_SILENCE_LENGTH_MILLIS, SILENCE_MS)
            .putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_POSSIBLY_COMPLETE_SILENCE_LENGTH_MILLIS, SILENCE_MS)
        r.startListening(intent)
    }

    /** adds a leading space and a capital letter at the start of a sentence */
    private fun prepare(service: LatinIME, text: String): String {
        val before = service.currentInputConnection?.getTextBeforeCursor(3, 0)?.toString().orEmpty()
        val trimmed = before.trimEnd(' ')
        val sentenceStart = trimmed.isEmpty() || trimmed.last() in ".!?\n"
        val needSpace = before.isNotEmpty() && !before.last().isWhitespace()
        val body = if (sentenceStart) text.replaceFirstChar { it.uppercase() } else text
        return if (needSpace) " $body" else body
    }

    private fun addPeriodIfNeeded() {
        val service = ime ?: return
        val before = service.currentInputConnection?.getTextBeforeCursor(2, 0)?.toString().orEmpty()
        if (before.lastOrNull()?.isLetterOrDigit() == true) service.onTextInput(".")
    }

    /** ends listening; the text recognized so far is still typed */
    private fun stop(withPeriod: Boolean) {
        if (!active) return
        active = false
        periodPending = withPeriod
        handler.removeCallbacks(watchdog)
        onStateChanged?.invoke(false)
        recognizer?.stopListening()
        handler.postDelayed({ if (!active) release() }, 5000)
    }

    fun release() {
        val wasActive = active
        active = false
        spoke = false
        handler.removeCallbacksAndMessages(null)
        recognizer?.destroy()
        recognizer = null
        if (periodPending) {
            periodPending = false
            addPeriodIfNeeded()
        }
        if (wasActive) onStateChanged?.invoke(false)
    }
}
