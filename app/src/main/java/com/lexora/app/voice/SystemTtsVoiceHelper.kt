package com.lexora.app.voice

import android.speech.tts.TextToSpeech
import android.speech.tts.Voice
import java.util.Locale

/**
 * Ensures Lexora always respects the user's Android System TTS default voice
 * (never overwriting it with Locale.US) and avoids male voices when switching
 * to Bangla or Arabic on multi-voice engines like Google TTS.
 */
object SystemTtsVoiceHelper {

    private val maleRegex = Regex("(^|[^a-z])(male|man|boy|kareem)([^a-z]|$)", RegexOption.IGNORE_CASE)
    private val femaleRegex = Regex("(^|[^a-z])(female|woman|girl)([^a-z]|$)", RegexOption.IGNORE_CASE)

    // Known Google TTS male voice IDs for bn / ar / en.
    private val knownMaleTokens = listOf("bny", "bnm", "ard", "are", "arm", "-m-", "_m_")
    // Known Google TTS female voice IDs for bn / ar.
    private val knownFemaleTokens = listOf("bnx", "bnf", "arz", "arc", "-f-", "_f_")

    private fun isMaleVoice(v: Voice): Boolean {
        val name = v.name.lowercase(Locale.ENGLISH)
        val feats = v.features?.joinToString(" ")?.lowercase(Locale.ENGLISH).orEmpty()
        if (femaleRegex.containsMatchIn(name) || femaleRegex.containsMatchIn(feats)) return false
        if (maleRegex.containsMatchIn(name) || maleRegex.containsMatchIn(feats)) return true
        return knownMaleTokens.any { name.contains(it) }
    }

    private fun isFemaleVoice(v: Voice): Boolean {
        val name = v.name.lowercase(Locale.ENGLISH)
        val feats = v.features?.joinToString(" ")?.lowercase(Locale.ENGLISH).orEmpty()
        if (femaleRegex.containsMatchIn(name) || femaleRegex.containsMatchIn(feats)) return true
        return knownFemaleTokens.any { name.contains(it) }
    }

    fun applyForText(tts: TextToSpeech, text: String) {
        val hasBangla = text.any { it in '\u0980'..'\u09FF' }
        val hasArabic = text.any { it in '\u0600'..'\u06FF' }
        val defaultVoice = runCatching { tts.defaultVoice }.getOrNull()

        if (!hasBangla && !hasArabic) {
            // Always restore the user's exact Android System TTS default voice for English/Latin.
            if (defaultVoice != null) {
                val curName = runCatching { tts.voice?.name }.getOrNull()
                if (curName != defaultVoice.name) {
                    runCatching { tts.voice = defaultVoice }
                }
            }
            return
        }

        val targetLang = if (hasBangla) "bn" else "ar"
        val currentVoice = runCatching { tts.voice }.getOrNull()
        if (currentVoice != null &&
            currentVoice.locale?.language.equals(targetLang, ignoreCase = true) &&
            !isMaleVoice(currentVoice)
        ) {
            return
        }

        // If the user's own default voice already speaks this language and is not male, keep it.
        if (defaultVoice != null &&
            defaultVoice.locale?.language.equals(targetLang, ignoreCase = true) &&
            !isMaleVoice(defaultVoice)
        ) {
            runCatching { tts.voice = defaultVoice }
            return
        }

        val allVoices = runCatching { tts.voices?.toList().orEmpty() }.getOrDefault(emptyList())
        val langVoices = allVoices.filter {
            it.locale?.language.equals(targetLang, ignoreCase = true)
        }
        val nonMaleVoices = langVoices.filter { !isMaleVoice(it) }

        val bestVoice = nonMaleVoices.firstOrNull { isFemaleVoice(it) && !it.isNetworkConnectionRequired }
            ?: nonMaleVoices.firstOrNull { isFemaleVoice(it) }
            ?: nonMaleVoices.firstOrNull { !it.isNetworkConnectionRequired }
            ?: nonMaleVoices.firstOrNull()

        if (bestVoice != null) {
            runCatching { tts.voice = bestVoice }
            return
        }

        // Fallback only if no voice list was returned by the engine.
        val desired = if (hasBangla) Locale.forLanguageTag("bn-BD") else Locale.forLanguageTag("ar-SA")
        runCatching {
            if (tts.isLanguageAvailable(desired) >= TextToSpeech.LANG_AVAILABLE) {
                tts.language = desired
            }
        }
    }
}
