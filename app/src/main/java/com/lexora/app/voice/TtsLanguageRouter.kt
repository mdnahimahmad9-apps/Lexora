package com.lexora.app.voice

import android.content.Context
import android.speech.tts.TextToSpeech
import android.speech.tts.Voice
import com.lexora.app.data.LexoraPrefs
import com.lexora.app.voice.zonos.ZonosNotificationEngine
import java.util.Locale

enum class SpeechRoute {
    SYSTEM_TTS,
    ZONOS3_MINI
}

/**
 * Decides which language a chunk of text is spoken in.
 *
 * Rules:
 * 1. Bangla script text is spoken in Bangla.
 * 2. Arabic script text is spoken in Arabic.
 * 3. Every other text is spoken in English.
 * 4. By default the phone's own System TTS voice is used. When the user turns ON
 *    the ZONOS3-Mini toggle and all 3 GGUF models are verified, speech routes
 *    through [ZonosNotificationEngine] with automatic fallback to System TTS.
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
     * True when speech should route through the opt-in unified ZONOS3-Mini engine
     * (1 cloned System TTS voice for EN / BN / AR). Returns false when toggled off
     * or when the GGUF models are missing/unverified.
     */
    fun useZonosVoice(context: Context, prefs: LexoraPrefs): Boolean =
        ZonosNotificationEngine.isReadyToRoute(context, prefs)

    /**
     * Resolves the active speech route, preserving Android System TTS whenever
     * ZONOS3-Mini is off or not ready.
     */
    fun resolveSpeechRoute(context: Context, prefs: LexoraPrefs): SpeechRoute =
        if (useZonosVoice(context, prefs)) SpeechRoute.ZONOS3_MINI else SpeechRoute.SYSTEM_TTS

    /**
     * Legacy per-language Piper VITS neural voice remains OFF so System TTS stays
     * the sole fallback/default when ZONOS3-Mini is not active.
     */
    @Suppress("UNUSED_PARAMETER")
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
