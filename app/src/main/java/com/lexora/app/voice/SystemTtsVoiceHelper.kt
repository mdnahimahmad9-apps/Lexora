package com.lexora.app.voice

import android.speech.tts.TextToSpeech
import android.speech.tts.Voice
import java.util.Locale

/**
 * Ensures Lexora always uses a female voice across English, Bangla, and Arabic:
 * - Respects the user's Android System TTS default voice for English ONLY if it is
 *   actually an English non-male voice; otherwise selects a female English voice.
 * - Strictly blocks known male voices (Google TTS, Samsung TTS, generic tags)
 *   for English, Bangla, and Arabic, and prefers confirmed female voices.
 */
object SystemTtsVoiceHelper {

    private val maleWordRegex = Regex(
        "(^|[^a-z])(male|man|boy|kareem|omar|ali|david|mark|george|daniel|james|arthur|oliver|ryan|guy|eric|andrew|brian|christopher|roger|steffan)([^a-z]|$)",
        RegexOption.IGNORE_CASE
    )
    private val femaleWordRegex = Regex(
        "(^|[^a-z])(female|woman|girl|zira|hazel|susan|aria|jenny|ava|emma|sonia|libby|natasha|neerja|salma|zariyah|fatima|noor)([^a-z]|$)",
        RegexOption.IGNORE_CASE
    )
    private val samsungMaleRegex = Regex("(smt|tts)[_-]?m\\d+|[_-]m\\d+($|[_-])", RegexOption.IGNORE_CASE)
    private val samsungFemaleRegex = Regex("(smt|tts)[_-]?f\\d+|[_-]f\\d+($|[_-])", RegexOption.IGNORE_CASE)
    private val googleVoiceCodeRegex = Regex("-x-([a-z0-9]+)(?:-|$)", RegexOption.IGNORE_CASE)

    // Known Google TTS male voice codes (from -x-<code>- in voice name).
    private val knownMaleCodes = setOf(
        // Bangla
        "ban", "bnm", "bny",
        // Arabic
        "ard", "are", "arm", "arb",
        // English (US / GB / IN / AU)
        "iom", "iol", "tpd", "tpm", "gbb", "gbd", "rjs", "end", "ene", "aub", "aud"
    )

    // Known Google TTS female voice codes (from -x-<code>- in voice name).
    private val knownFemaleCodes = setOf(
        // Bangla
        "bng", "bnf", "bnx",
        // Arabic
        "arz", "arc", "ara",
        // English (US / GB / IN / AU)
        "sfg", "iob", "iog", "tpf", "tpc", "gba", "gbc", "fis", "ena", "enc", "aua", "auc"
    )

    internal fun isMaleVoiceMeta(voiceName: String, features: Set<String>? = null): Boolean {
        val name = voiceName.lowercase(Locale.ENGLISH)
        val feats = features?.joinToString(" ")?.lowercase(Locale.ENGLISH).orEmpty()
        if (femaleWordRegex.containsMatchIn(name) || femaleWordRegex.containsMatchIn(feats)) return false
        if (samsungFemaleRegex.containsMatchIn(name)) return false
        val code = googleVoiceCodeRegex.find(name)?.groupValues?.getOrNull(1)
        if (code != null) {
            if (code in knownFemaleCodes) return false
            if (code in knownMaleCodes) return true
        }
        if (maleWordRegex.containsMatchIn(name) || maleWordRegex.containsMatchIn(feats)) return true
        if (samsungMaleRegex.containsMatchIn(name)) return true
        return name.contains("-m-") || name.contains("_m_")
    }

    internal fun isFemaleVoiceMeta(voiceName: String, features: Set<String>? = null): Boolean {
        val name = voiceName.lowercase(Locale.ENGLISH)
        val feats = features?.joinToString(" ")?.lowercase(Locale.ENGLISH).orEmpty()
        if (femaleWordRegex.containsMatchIn(name) || femaleWordRegex.containsMatchIn(feats)) return true
        if (samsungFemaleRegex.containsMatchIn(name)) return true
        val code = googleVoiceCodeRegex.find(name)?.groupValues?.getOrNull(1)
        if (code != null && code in knownFemaleCodes) return true
        return name.contains("-f-") || name.contains("_f_")
    }

    fun isMaleVoice(v: Voice): Boolean = isMaleVoiceMeta(v.name, v.features)

    fun isFemaleVoice(v: Voice): Boolean = isFemaleVoiceMeta(v.name, v.features)

    private fun pickBestFemaleVoice(voices: List<Voice>, targetLang: String): Voice? {
        val langVoices = voices.filter {
            it.locale?.language.equals(targetLang, ignoreCase = true)
        }
        val nonMaleVoices = langVoices.filter { !isMaleVoice(it) }
        return nonMaleVoices.firstOrNull { isFemaleVoice(it) && !it.isNetworkConnectionRequired }
            ?: nonMaleVoices.firstOrNull { isFemaleVoice(it) }
            ?: nonMaleVoices.firstOrNull { !it.isNetworkConnectionRequired }
            ?: nonMaleVoices.firstOrNull()
    }

    fun applyForText(tts: TextToSpeech, text: String) {
        val hasBangla = text.any { it in '\u0980'..'\u09FF' }
        val hasArabic = text.any {
            it in '\u0600'..'\u06FF' || it in '\u0750'..'\u077F' ||
                it in '\u08A0'..'\u08FF' || it in '\uFB50'..'\uFDFF' || it in '\uFE70'..'\uFEFF'
        }
        val defaultVoice = runCatching { tts.defaultVoice }.getOrNull()
        val currentVoice = runCatching { tts.voice }.getOrNull()
        val allVoices by lazy(LazyThreadSafetyMode.NONE) {
            runCatching { tts.voices?.toList().orEmpty() }.getOrDefault(emptyList())
        }

        if (!hasBangla && !hasArabic) {
            // Use the user's System TTS default voice ONLY if it is English and NOT male.
            if (defaultVoice != null &&
                defaultVoice.locale?.language.equals("en", ignoreCase = true) &&
                !isMaleVoice(defaultVoice)
            ) {
                if (currentVoice?.name != defaultVoice.name) {
                    runCatching { tts.voice = defaultVoice }
                }
                return
            }

            // If currentVoice is already a confirmed female English voice, keep it.
            if (currentVoice != null &&
                currentVoice.locale?.language.equals("en", ignoreCase = true) &&
                isFemaleVoice(currentVoice)
            ) {
                return
            }

            val bestEn = pickBestFemaleVoice(allVoices, "en")
            if (bestEn != null) {
                if (currentVoice?.name != bestEn.name) {
                    runCatching { tts.voice = bestEn }
                }
                return
            }

            // Only fall back to Locale.US if the engine exposed no voice list at all.
            if (allVoices.isEmpty()) {
                runCatching {
                    if (tts.isLanguageAvailable(Locale.US) >= TextToSpeech.LANG_AVAILABLE) {
                        tts.language = Locale.US
                    }
                }
            }
            return
        }

        val targetLang = if (hasBangla) "bn" else "ar"

        // Keep currentVoice only if it is already for targetLang AND confirmed female.
        if (currentVoice != null &&
            currentVoice.locale?.language.equals(targetLang, ignoreCase = true) &&
            isFemaleVoice(currentVoice)
        ) {
            return
        }

        // If the user's own default voice speaks targetLang and is not male, prefer it
        // unless a confirmed female voice exists when defaultVoice is unconfirmed.
        if (defaultVoice != null &&
            defaultVoice.locale?.language.equals(targetLang, ignoreCase = true) &&
            isFemaleVoice(defaultVoice)
        ) {
            runCatching { tts.voice = defaultVoice }
            return
        }

        val bestVoice = pickBestFemaleVoice(allVoices, targetLang)
        if (bestVoice != null) {
            if (currentVoice?.name != bestVoice.name) {
                runCatching { tts.voice = bestVoice }
            }
            return
        }

        // If defaultVoice speaks targetLang and is not male, use it before falling back.
        if (defaultVoice != null &&
            defaultVoice.locale?.language.equals(targetLang, ignoreCase = true) &&
            !isMaleVoice(defaultVoice)
        ) {
            runCatching { tts.voice = defaultVoice }
            return
        }

        // Fallback only if no voice list was returned by the engine.
        if (allVoices.isEmpty()) {
            val desired = if (hasBangla) Locale.forLanguageTag("bn-BD") else Locale.forLanguageTag("ar-SA")
            runCatching {
                if (tts.isLanguageAvailable(desired) >= TextToSpeech.LANG_AVAILABLE) {
                    tts.language = desired
                }
            }
        }
    }
}
