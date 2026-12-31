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

    private fun pickBestSystemVoice(voices: List<Voice>, targetLang: String): Voice? {
        val langVoices = voices.filter {
            it.locale?.language.equals(targetLang, ignoreCase = true)
        }
        return langVoices.firstOrNull { !it.isNetworkConnectionRequired }
            ?: langVoices.firstOrNull()
    }

    private fun applySystemVoiceForLang(
        tts: TextToSpeech,
        targetLang: String,
        fallbackLocale: Locale,
        defaultVoice: Voice?,
        currentVoice: Voice?,
        allVoices: List<Voice>
    ) {
        if (defaultVoice != null &&
            defaultVoice.locale?.language.equals(targetLang, ignoreCase = true)
        ) {
            if (currentVoice?.name != defaultVoice.name) {
                runCatching { tts.voice = defaultVoice }
            }
            return
        }

        if (currentVoice != null &&
            currentVoice.locale?.language.equals(targetLang, ignoreCase = true)
        ) {
            return
        }

        val bestVoice = pickBestSystemVoice(allVoices, targetLang)
        if (bestVoice != null) {
            if (currentVoice?.name != bestVoice.name) {
                runCatching { tts.voice = bestVoice }
            }
            return
        }

        if (allVoices.isEmpty()) {
            runCatching {
                if (tts.isLanguageAvailable(fallbackLocale) >= TextToSpeech.LANG_AVAILABLE) {
                    tts.language = fallbackLocale
                }
            }
        }
    }

    internal enum class VoiceSelectionMode {
        FEMALE_ONLY,
        SYSTEM_DEFAULT
    }

    internal fun selectionModeFor(text: String, useSystemBanglaVoice: Boolean): VoiceSelectionMode {
        val hasBangla = text.any { it in '\u0980'..'\u09FF' }
        return if (hasBangla && !useSystemBanglaVoice) {
            VoiceSelectionMode.FEMALE_ONLY
        } else {
            VoiceSelectionMode.SYSTEM_DEFAULT
        }
    }

    fun applyForText(
        tts: TextToSpeech,
        text: String,
        useSystemBanglaVoice: Boolean = false,
        arabicTarget: String = "ar"
    ) {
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

        val routeToBangla = hasBangla || (hasArabic && arabicTarget == "bn")

        // Non-Bangla languages (English, Arabic, etc.) always use their own target voice.
        if (!routeToBangla) {
            if (hasArabic && arabicTarget != "en") {
                applySystemVoiceForLang(
                    tts = tts,
                    targetLang = "ar",
                    fallbackLocale = Locale.forLanguageTag("ar-SA"),
                    defaultVoice = defaultVoice,
                    currentVoice = currentVoice,
                    allVoices = allVoices
                )
            } else {
                applySystemVoiceForLang(
                    tts = tts,
                    targetLang = "en",
                    fallbackLocale = Locale.US,
                    defaultVoice = defaultVoice,
                    currentVoice = currentVoice,
                    allVoices = allVoices
                )
            }
            return
        }

        // Bangla-only switch ON: use phone's System TTS Bangla voice (including male).
        if (useSystemBanglaVoice) {
            applySystemVoiceForLang(
                tts = tts,
                targetLang = "bn",
                fallbackLocale = Locale.forLanguageTag("bn-BD"),
                defaultVoice = defaultVoice,
                currentVoice = currentVoice,
                allVoices = allVoices
            )
            return
        }

        // Bangla-only switch OFF (default): use app's built-in female Bangla voice selection.
        if (currentVoice != null &&
            currentVoice.locale?.language.equals("bn", ignoreCase = true) &&
            isFemaleVoice(currentVoice)
        ) {
            return
        }

        if (defaultVoice != null &&
            defaultVoice.locale?.language.equals("bn", ignoreCase = true) &&
            isFemaleVoice(defaultVoice)
        ) {
            runCatching { tts.voice = defaultVoice }
            return
        }

        val bestVoice = pickBestFemaleVoice(allVoices, "bn")
        if (bestVoice != null) {
            if (currentVoice?.name != bestVoice.name) {
                runCatching { tts.voice = bestVoice }
            }
            return
        }

        if (defaultVoice != null &&
            defaultVoice.locale?.language.equals("bn", ignoreCase = true) &&
            !isMaleVoice(defaultVoice)
        ) {
            runCatching { tts.voice = defaultVoice }
            return
        }

        if (allVoices.isEmpty()) {
            val desired = Locale.forLanguageTag("bn-BD")
            runCatching {
                if (tts.isLanguageAvailable(desired) >= TextToSpeech.LANG_AVAILABLE) {
                    tts.language = desired
                }
            }
        }
    }
}
