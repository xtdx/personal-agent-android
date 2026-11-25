package com.pagent.app.platform

import android.content.Context
import android.speech.tts.TextToSpeech
import java.util.Locale

class TtsManager(context: Context) {
    private var tts: TextToSpeech? = TextToSpeech(context) { }
    private var ready = false

    init {
        tts?.setLanguage(Locale.CHINA)
        tts?.setOnUtteranceProgressListener(null)
        ready = true
    }

    fun speak(text: String) {
        if (!ready) return
        val clean = text.replace(Regex("[#*`>]"), " ").take(600)
        tts?.speak(clean, TextToSpeech.QUEUE_FLUSH, null, "pa")
    }

    fun shutdown() {
        runCatching { tts?.stop(); tts?.shutdown() }
        tts = null
        ready = false
    }
}
