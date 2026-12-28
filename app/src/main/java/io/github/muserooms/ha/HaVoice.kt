package io.github.muserooms.ha

import android.content.Context
import android.speech.tts.TextToSpeech
import java.util.Locale

/** Speech feedback through Android TextToSpeech, in the system default locale. Created lazily, released with the screen. */
class HaVoice(context: Context) {
    private var ready = false
    private var pending: String? = null
    private var tts: TextToSpeech? = null

    init {
        tts = TextToSpeech(context.applicationContext) { status ->
            val engine = tts
            if (status == TextToSpeech.SUCCESS && engine != null) {
                val r = engine.setLanguage(Locale.getDefault())
                if (r == TextToSpeech.LANG_MISSING_DATA || r == TextToSpeech.LANG_NOT_SUPPORTED) {
                    engine.setLanguage(Locale.US)
                }
                ready = true
                pending?.let { engine.speak(it, TextToSpeech.QUEUE_FLUSH, null, "ha") }
                pending = null
            }
        }
    }

    fun speak(text: String) {
        if (text.isBlank()) return
        val engine = tts ?: return
        if (ready) engine.speak(text, TextToSpeech.QUEUE_FLUSH, null, "ha-" + System.nanoTime()) else pending = text
    }

    fun shutdown() {
        runCatching { tts?.stop(); tts?.shutdown() }
        tts = null
        ready = false
    }
}
