package com.lexora.app.voice

import android.speech.tts.TextToSpeech
import android.speech.tts.Voice
import com.lexora.app.data.LexoraPrefs
import java.util.Locale

/**
 * Decides which language a chunk of text is spoken in and which phone TTS
 * voice speaks it.
 *
 * Rules:
 * 1. Bangla script text is spoken in Bangla.
 * 2. Arabic script text is spoken in Arabic.
 * 3. Every other text is spoken in English.
 * 4. The phone's own TTS engine is always the base engine.
 * 5. From the up-to-3 voices picked in the in-app TTS browser, the voice
 *    that matches the text language is used (male or female, as picked).
 *    If none matches, the phone's own default voice for that language is used.
 * 6. The app-internal offline neural voice is used for Bangla and Arabic,
 *    and only when the user turns it on in the TTS browser.
 */
object TtsLanguageRouter {

    const val EN = "en"
    const val BN = "bn"
    const val AR = "ar"

    private fun hasBangla(text: String) = text.any { it in '\u0980'..'\u09FF' }
    private fun hasArabic(text: String) = text.any { it in '\u0600'..'\u06FF' }

    fun resolveLanguage(prefs: LexoraPrefs, text: String, banglaHint: Boolean = false): String {
        val banglaScript = banglaHint || hasBangla(text)
        return when {
            banglaScript -> BN
            hasArabic(text) -> AR
            else -> EN
        }
    }

    /**
     * True when the app-internal offline neural voice must speak this text.
     * Bangla and Arabic (the scripts the phone's own voice often lacks) use it
     * when the user turns it on; English keeps the phone voice.
     */
    fun useInternalVoice(prefs: LexoraPrefs, lang: String): Boolean {
        if (!prefs.useInternalNeuralVoice) return false
        val internal = lang.equals(BN, ignoreCase = true) || lang.equals(AR, ignoreCase = true)
        return internal && NeuralTtsEngine.isAvailable(lang)
    }

    /**
     * Returns the picked phone TTS voice for this language, or null when the
     * phone's own default voice for the language must be used.
     */
    fun pickSelectedVoice(engine: TextToSpeech?, prefs: LexoraPrefs, lang: String): Voice? {
        if (engine == null || !prefs.useSystemDefaultVoice) return null
        val names = prefs.getTtsVoiceNames()
        if (names.isEmpty()) return null
        val voices = runCatching { engine.voices?.toList().orEmpty() }.getOrDefault(emptyList())
        for (name in names) {
            val v = voices.firstOrNull { it.name == name } ?: continue
            if (v.locale.language.equals(lang, ignoreCase = true)) return v
        }
        return null
    }

    fun localeFor(lang: String): Locale = when (lang.lowercase(Locale.ENGLISH)) {
        BN -> Locale.forLanguageTag("bn-BD")
        AR -> Locale.forLanguageTag("ar-SA")
        else -> Locale.US
    }

    fun localeTagFor(lang: String): String = when (lang.lowercase(Locale.ENGLISH)) {
        BN -> "bn-BD"
        AR -> "ar-SA"
        else -> "en-US"
    }
}
