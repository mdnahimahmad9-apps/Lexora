package com.lexora.app.voice

import android.speech.tts.TextToSpeech
import android.speech.tts.Voice
import com.lexora.app.data.LexoraPrefs
import java.util.Locale

/**
 * Decides which language a chunk of text is spoken in.
 *
 * Rules:
 * 1. Bangla script text is spoken in Bangla.
 * 2. Arabic script text is spoken in Arabic.
 * 3. Every other text is spoken in English.
 * 4. The phone's own default voice for each language is used. The old
 *    "pick up to 3 voices" browser is gone, so one persona is kept for the
 *    whole app: the voice the user already chose in Android system settings.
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
    /**
     * FORCED OFF: the app never uses its own neural voice. Only the phone's
     * system TTS voice is used, for every language. This guarantees the voice
     * the user picked in Android settings is the one that speaks.
     */
    fun useInternalVoice(prefs: LexoraPrefs, lang: String): Boolean = false

    /**
     * Always null: no in-app voice picking any more. Every caller then uses the
     * phone's own default voice for the language, which is the one persona the
     * user selected in Android system settings.
     */
    @Suppress("UNUSED_PARAMETER")
    fun pickSelectedVoice(engine: TextToSpeech?, prefs: LexoraPrefs, lang: String): Voice? = null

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
