// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.latin.utils

import android.Manifest
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Bundle
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.widget.Toast
import androidx.core.content.ContextCompat
import helium314.keyboard.latin.LatinIME
import helium314.keyboard.latin.settings.Settings

/** Background dictation: recognizes speech without showing the Google voice panel and types the result. */
object VoiceDictation {
    private var recognizer: SpeechRecognizer? = null
    private var listening = false

    /** @return true if the click was handled, false to fall back to the old voice input */
    fun handle(context: Context): Boolean {
        var c: Context? = context
        while (c is ContextWrapper && c !is LatinIME) c = c.baseContext
        val ime = c as? LatinIME ?: return false
        if (!SpeechRecognizer.isRecognitionAvailable(ime)) return false
        if (listening) {
            recognizer?.stopListening()
            return true
        }
        if (ContextCompat.checkSelfPermission(ime, Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            val intent = Intent(ime, VoicePermissionActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            ime.startActivity(intent)
            return true
        }
        start(ime)
        return true
    }

    private fun start(ime: LatinIME) {
        release()
        val r = SpeechRecognizer.createSpeechRecognizer(ime)
        recognizer = r
        r.setRecognitionListener(object : RecognitionListener {
            override fun onReadyForSpeech(params: Bundle?) {}
            override fun onBeginningOfSpeech() {}
            override fun onRmsChanged(rmsdB: Float) {}
            override fun onBufferReceived(buffer: ByteArray?) {}
            override fun onEndOfSpeech() {}
            override fun onPartialResults(partialResults: Bundle?) {}
            override fun onEvent(eventType: Int, params: Bundle?) {}
            override fun onError(error: Int) = release()
            override fun onResults(results: Bundle?) {
                val text = results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull()
                release()
                if (!text.isNullOrBlank()) ime.onTextInput("$text ")
            }
        })
        val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH)
            .putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            .putExtra(RecognizerIntent.EXTRA_LANGUAGE, Settings.getValues().mLocale.toLanguageTag())
            .putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, false)
        listening = true
        Toast.makeText(ime, "Слушаю…", Toast.LENGTH_SHORT).show()
        r.startListening(intent)
    }

    fun release() {
        listening = false
        recognizer?.destroy()
        recognizer = null
    }
}
