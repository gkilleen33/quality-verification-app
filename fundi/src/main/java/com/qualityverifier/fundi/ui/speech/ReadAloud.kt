package com.qualityverifier.fundi.ui.speech

import android.speech.tts.TextToSpeech
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import java.util.Locale

/**
 * Reads text aloud with the phone's own voice (UI revamp, December 2026: "let people listen
 * instead of read"; Google Lookout, PlantVillage Nuru). Offline once the phone has the voice.
 *
 * [available] is false until the engine is ready, and stays false when the phone has no voice
 * for the language: the Listen button is then not shown, rather than reading Kiswahili in an
 * English voice.
 */
class ReadAloud internal constructor() {
    internal var engine: TextToSpeech? = null
    var available by mutableStateOf(false)
        internal set
    var speaking by mutableStateOf(false)
        internal set

    fun speak(text: String) {
        val tts = engine ?: return
        if (speaking) {
            tts.stop()
            speaking = false
            return
        }
        speaking = tts.speak(text, TextToSpeech.QUEUE_FLUSH, null, "fundi-read-aloud") == TextToSpeech.SUCCESS
    }
}

/** A [ReadAloud] in [languageCode] ("en" or "sw"), shut down when it leaves the screen. */
@Composable
fun rememberReadAloud(languageCode: String): ReadAloud {
    val context = LocalContext.current
    val reader = remember(languageCode) { ReadAloud() }
    DisposableEffect(reader) {
        var tts: TextToSpeech? = null
        tts = TextToSpeech(context.applicationContext) { status ->
            val engine = tts ?: return@TextToSpeech
            if (status != TextToSpeech.SUCCESS) return@TextToSpeech
            val locale = if (languageCode.trim().lowercase().startsWith("sw")) Locale("sw", "KE") else Locale.UK
            val result = engine.setLanguage(locale)
            reader.available = result != TextToSpeech.LANG_MISSING_DATA && result != TextToSpeech.LANG_NOT_SUPPORTED
            engine.setOnUtteranceProgressListener(object : android.speech.tts.UtteranceProgressListener() {
                override fun onStart(utteranceId: String?) {}
                override fun onDone(utteranceId: String?) { reader.speaking = false }
                @Deprecated("Deprecated in Java")
                override fun onError(utteranceId: String?) { reader.speaking = false }
            })
        }
        reader.engine = tts
        onDispose {
            tts?.stop()
            tts?.shutdown()
            reader.engine = null
        }
    }
    return reader
}
