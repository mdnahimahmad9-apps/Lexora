package com.lexora.app.voice.zonos

import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.Locale
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sqrt

/**
 * Phonetically rich 5-to-8 second calibration prompt selected for the user's
 * active System TTS voice language so non-English engines never mispronounce
 * an English reference sentence.
 */
data class CalibrationPrompt(
    val languageCode: String,
    val localeTag: String,
    val text: String,
    val isFallback: Boolean = false
)

/**
 * Pure-Kotlin locale-aware calibration prompt catalog for ZONOS3-Mini speaker profiling.
 */
object CalibrationPrompts {

    private val promptsByLanguage: Map<String, CalibrationPrompt> = mapOf(
        "bn" to CalibrationPrompt(
            languageCode = "bn",
            localeTag = "bn-BD",
            text = "আসসালামু আলাইকুম, আমি আপনার স্মার্ট সহকারী। আজকের আবহাওয়া সুন্দর এবং শান্ত। " +
                "আপনার গুরুত্বপূর্ণ বার্তা ও সময়সূচি আমি পরিষ্কার ও স্বাভাবিক কণ্ঠে পড়ে শোনাতে প্রস্তুত।"
        ),
        "ar" to CalibrationPrompt(
            languageCode = "ar",
            localeTag = "ar-SA",
            text = "السَّلَامُ عَلَيْكُمْ وَرَحْمَةُ اللَّهِ، أَنَا مُسَاعِدُكَ الذَّكِيُّ. " +
                "الطَّقْسُ الْيَوْمَ هَادِئٌ وَجَمِيلٌ، وَأَنَا مُسْتَعِدٌّ لِقِرَاءَةِ جَمِيعِ رَسَائِلِكَ " +
                "وَتَنْبِيهَاتِكَ بِصَوْتٍ وَاضِحٍ وَطَبِيعِيٍّ."
        ),
        "en" to CalibrationPrompt(
            languageCode = "en",
            localeTag = "en-US",
            text = "Good day, I am your personal voice assistant. The weather outside is calm, " +
                "bright, and refreshing today. I am ready to read all your important messages " +
                "and reminders with a clear, warm, and natural voice."
        ),
        "hi" to CalibrationPrompt(
            languageCode = "hi",
            localeTag = "hi-IN",
            text = "नमस्ते, मैं आपका स्मार्ट वॉयस असिस्टेंट हूँ। आज का मौसम शांत और सुहावना है। " +
                "मैं आपके सभी ज़रूरी संदेश और सूचनाएँ स्पष्ट और स्वाभाविक आवाज़ में पढ़कर सुनाने के लिए तैयार हूँ।"
        ),
        "ur" to CalibrationPrompt(
            languageCode = "ur",
            localeTag = "ur-PK",
            text = "السلام علیکم، میں آپ کا اسمارٹ وائس اسسٹنٹ ہوں۔ آج کا موسم خوشگوار اور پرسکون ہے۔ " +
                "میں آپ کے تمام اہم پیغامات اور یاددہانیاں صاف اور قدرتی آواز میں پڑھ کر سنانے کے لیے تیار ہوں۔"
        ),
        "es" to CalibrationPrompt(
            languageCode = "es",
            localeTag = "es-ES",
            text = "Hola, soy tu asistente personal de voz. Hoy el día está tranquilo y agradable. " +
                "Estoy listo para leer todos tus mensajes y recordatorios importantes con una voz " +
                "clara, cálida y natural."
        ),
        "fr" to CalibrationPrompt(
            languageCode = "fr",
            localeTag = "fr-FR",
            text = "Bonjour, je suis votre assistant vocal personnel. Le temps est calme et " +
                "agréable aujourd'hui. Je suis prêt à lire tous vos messages et rappels importants " +
                "d'une voix claire et naturelle."
        ),
        "de" to CalibrationPrompt(
            languageCode = "de",
            localeTag = "de-DE",
            text = "Guten Tag, ich bin Ihr persönlicher Sprachassistent. Das Wetter ist heute " +
                "ruhig und angenehm. Ich bin bereit, alle Ihre wichtigen Nachrichten und Erinnerungen " +
                "mit klarer und natürlicher Stimme vorzulesen."
        ),
        "id" to CalibrationPrompt(
            languageCode = "id",
            localeTag = "id-ID",
            text = "Halo, saya asisten suara pribadi Anda. Cuaca hari ini tenang dan menyenangkan. " +
                "Saya siap membacakan semua pesan dan pengingat penting Anda dengan suara yang jelas dan alami."
        ),
        "tr" to CalibrationPrompt(
            languageCode = "tr",
            localeTag = "tr-TR",
            text = "Merhaba, ben kişisel sesli asistanınızım. Bugün hava sakin ve güzel. " +
                "Tüm önemli mesajlarınızı ve hatırlatmalarınızı net, sıcak ve doğal bir sesle okumaya hazırım."
        )
    )

    private val fallbackPrompt: CalibrationPrompt =
        promptsByLanguage.getValue("en").copy(isFallback = true)

    fun supportedLanguages(): Set<String> = promptsByLanguage.keys

    fun normalizeLanguageCode(raw: String?): String {
        if (raw.isNullOrBlank()) return ""
        val primary = raw.trim()
            .replace('_', '-')
            .substringBefore('-')
            .lowercase(Locale.ROOT)
        return when (primary) {
            "in" -> "id" // Legacy Java ISO code for Indonesian
            "iw" -> "he" // Legacy Java ISO code for Hebrew
            "ji" -> "yi" // Legacy Java ISO code for Yiddish
            else -> primary
        }
    }

    fun selectForLocale(locale: Locale?): CalibrationPrompt {
        if (locale == null) return fallbackPrompt
        val code = normalizeLanguageCode(locale.language)
        return promptsByLanguage[code] ?: fallbackPrompt
    }

    fun selectForLanguageTag(languageTag: String?): CalibrationPrompt {
        val code = normalizeLanguageCode(languageTag)
        return promptsByLanguage[code] ?: fallbackPrompt
    }
}

/**
 * Snapshot metadata identifying the active System TTS voice and parameters used to
 * synthesize `ref_system_voice.wav`. Persisted as `voice_signature.json`.
 *
 * Uses pure-Kotlin JSON serialization so it runs identically on Android and JVM unit tests
 * without depending on `org.json` stubs.
 */
data class VoiceSignature(
    val enginePackage: String,
    val voiceName: String,
    val localeTag: String,
    val pitch: Float,
    val speechRate: Float,
    val calibrationLanguage: String,
    val needsEmbeddingExtraction: Boolean = true,
    val sampledAtEpochMs: Long = 0L,
    val sampleRateHz: Int = 0,
    val durationMs: Long = 0L,
    val rmsEnergy: Double = 0.0
) {
    /**
     * Returns true if [saved] is null or differs in any voice/synthesis setting that
     * changes the speaker timbre, language, pitch, or speech cadence.
     */
    fun needsResample(saved: VoiceSignature?): Boolean {
        if (saved == null) return true
        return !matchesVoiceSettings(saved)
    }

    fun matchesVoiceSettings(other: VoiceSignature): Boolean {
        if (enginePackage.trim() != other.enginePackage.trim()) return false
        if (voiceName.trim() != other.voiceName.trim()) return false
        if (localeTag.trim().lowercase(Locale.ROOT) != other.localeTag.trim().lowercase(Locale.ROOT)) {
            return false
        }
        if (calibrationLanguage.trim().lowercase(Locale.ROOT) !=
            other.calibrationLanguage.trim().lowercase(Locale.ROOT)
        ) {
            return false
        }
        if (abs(pitch - other.pitch) > FLOAT_EPSILON) return false
        if (abs(speechRate - other.speechRate) > FLOAT_EPSILON) return false
        return true
    }

    fun toJson(): String {
        val sb = StringBuilder(256)
        sb.append("{\n")
        sb.append("  \"enginePackage\": \"").append(escapeJson(enginePackage)).append("\",\n")
        sb.append("  \"voiceName\": \"").append(escapeJson(voiceName)).append("\",\n")
        sb.append("  \"localeTag\": \"").append(escapeJson(localeTag)).append("\",\n")
        sb.append("  \"pitch\": ").append(formatFloat(pitch)).append(",\n")
        sb.append("  \"speechRate\": ").append(formatFloat(speechRate)).append(",\n")
        sb.append("  \"calibrationLanguage\": \"").append(escapeJson(calibrationLanguage)).append("\",\n")
        sb.append("  \"needsEmbeddingExtraction\": ").append(needsEmbeddingExtraction).append(",\n")
        sb.append("  \"sampledAtEpochMs\": ").append(sampledAtEpochMs).append(",\n")
        sb.append("  \"sampleRateHz\": ").append(sampleRateHz).append(",\n")
        sb.append("  \"durationMs\": ").append(durationMs).append(",\n")
        sb.append("  \"rmsEnergy\": ").append(String.format(Locale.ROOT, "%.6f", rmsEnergy)).append("\n")
        sb.append("}")
        return sb.toString()
    }

    companion object {
        const val FLOAT_EPSILON = 0.01f

        private fun formatFloat(value: Float): String =
            String.format(Locale.ROOT, "%.3f", value)

        private fun escapeJson(s: String): String {
            val sb = StringBuilder(s.length + 8)
            for (c in s) {
                when (c) {
                    '\\' -> sb.append("\\\\")
                    '"' -> sb.append("\\\"")
                    '\b' -> sb.append("\\b")
                    '\u000C' -> sb.append("\\f")
                    '\n' -> sb.append("\\n")
                    '\r' -> sb.append("\\r")
                    '\t' -> sb.append("\\t")
                    else -> {
                        if (c.code < 0x20) {
                            sb.append(String.format(Locale.ROOT, "\\u%04x", c.code))
                        } else {
                            sb.append(c)
                        }
                    }
                }
            }
            return sb.toString()
        }

        fun fromJson(raw: String?): VoiceSignature? {
            if (raw.isNullOrBlank()) return null
            val fields = parseFlatJsonObject(raw) ?: return null
            val engine = fields["enginePackage"] as? String ?: return null
            val voice = fields["voiceName"] as? String ?: ""
            val locale = fields["localeTag"] as? String ?: ""
            val pitch = (fields["pitch"] as? Number)?.toFloat() ?: 1.0f
            val rate = (fields["speechRate"] as? Number)?.toFloat() ?: 1.0f
            val calLang = fields["calibrationLanguage"] as? String ?: ""
            val needsEmbed = fields["needsEmbeddingExtraction"] as? Boolean ?: true
            val sampledAt = (fields["sampledAtEpochMs"] as? Number)?.toLong() ?: 0L
            val sampleRate = (fields["sampleRateHz"] as? Number)?.toInt() ?: 0
            val durationMs = (fields["durationMs"] as? Number)?.toLong() ?: 0L
            val rms = (fields["rmsEnergy"] as? Number)?.toDouble() ?: 0.0
            if (!pitch.isFinite() || !rate.isFinite() || !rms.isFinite()) return null
            return VoiceSignature(
                enginePackage = engine,
                voiceName = voice,
                localeTag = locale,
                pitch = pitch,
                speechRate = rate,
                calibrationLanguage = calLang,
                needsEmbeddingExtraction = needsEmbed,
                sampledAtEpochMs = sampledAt,
                sampleRateHz = sampleRate,
                durationMs = durationMs,
                rmsEnergy = rms
            )
        }

        private fun parseFlatJsonObject(input: String): Map<String, Any?>? {
            var i = 0
            val n = input.length

            fun skipWs() {
                while (i < n && input[i].isWhitespace()) i++
            }

            fun parseString(): String? {
                if (i >= n || input[i] != '"') return null
                i++
                val sb = StringBuilder()
                while (i < n) {
                    val c = input[i++]
                    when (c) {
                        '"' -> return sb.toString()
                        '\\' -> {
                            if (i >= n) return null
                            when (input[i++]) {
                                '"' -> sb.append('"')
                                '\\' -> sb.append('\\')
                                '/' -> sb.append('/')
                                'b' -> sb.append('\b')
                                'f' -> sb.append('\u000C')
                                'n' -> sb.append('\n')
                                'r' -> sb.append('\r')
                                't' -> sb.append('\t')
                                'u' -> {
                                    if (i + 4 > n) return null
                                    val hex = input.substring(i, i + 4)
                                    val code = hex.toIntOrNull(16) ?: return null
                                    sb.append(code.toChar())
                                    i += 4
                                }
                                else -> return null
                            }
                        }
                        else -> sb.append(c)
                    }
                }
                return null
            }

            fun parseValue(): Pair<Boolean, Any?> {
                skipWs()
                if (i >= n) return false to null
                return when {
                    input[i] == '"' -> {
                        val s = parseString() ?: return false to null
                        true to s
                    }
                    input.startsWith("true", i) -> {
                        i += 4
                        true to true
                    }
                    input.startsWith("false", i) -> {
                        i += 5
                        true to false
                    }
                    input.startsWith("null", i) -> {
                        i += 4
                        true to null
                    }
                    input[i] == '-' || input[i].isDigit() -> {
                        val start = i
                        while (i < n && (input[i].isDigit() || input[i] in "-+.eE")) i++
                        val token = input.substring(start, i)
                        val num: Number? = if (token.contains('.') || token.contains('e') || token.contains('E')) {
                            token.toDoubleOrNull()
                        } else {
                            token.toLongOrNull() ?: token.toDoubleOrNull()
                        }
                        if (num == null) false to null else true to num
                    }
                    else -> false to null
                }
            }

            skipWs()
            if (i >= n || input[i] != '{') return null
            i++
            val result = LinkedHashMap<String, Any?>()
            skipWs()
            if (i < n && input[i] == '}') {
                i++
                return result
            }
            while (i < n) {
                skipWs()
                val key = parseString() ?: return null
                skipWs()
                if (i >= n || input[i] != ':') return null
                i++
                val (ok, value) = parseValue()
                if (!ok) return null
                result[key] = value
                skipWs()
                if (i >= n) return null
                when (input[i]) {
                    ',' -> i++
                    '}' -> {
                        i++
                        return result
                    }
                    else -> return null
                }
            }
            return null
        }
    }
}

/** Lightweight parsed RIFF/WAVE header summary. */
data class WavHeaderInfo(
    val audioFormat: Int,
    val channels: Int,
    val sampleRateHz: Int,
    val bitsPerSample: Int,
    val dataOffset: Int,
    val dataSize: Int
)

/** Outcome of validating and normalizing a synthesized reference WAV file. */
data class WavValidationResult(
    val valid: Boolean,
    val sampleRateHz: Int = 0,
    val channels: Int = 0,
    val bitsPerSample: Int = 0,
    val durationMs: Long = 0L,
    val rmsEnergy: Double = 0.0,
    val peakAmplitude: Double = 0.0,
    val trimmedLeadingMs: Long = 0L,
    val trimmedTrailingMs: Long = 0L,
    val errorReason: String? = null,
    val normalizedWavBytes: ByteArray? = null
)

/**
 * Pure-Kotlin RIFF/WAVE validator and normalizer for System TTS reference samples.
 *
 * Guarantees clean mono 16-bit signed little-endian PCM output with verified minimum
 * speech duration, non-silent RMS energy, and trimmed leading/trailing dead air.
 */
object WavAudioNormalizer {

    const val MIN_SPEECH_DURATION_MS = 2_000L
    const val MAX_SPEECH_DURATION_MS = 15_000L
    const val MIN_RMS_ENERGY = 0.008
    const val KEEP_EDGE_PADDING_MS = 80L
    const val FRAME_MS = 10

    private const val AUDIO_FORMAT_PCM = 1
    private const val AUDIO_FORMAT_IEEE_FLOAT = 3
    private const val AUDIO_FORMAT_EXTENSIBLE = 0xFFFE

    private const val ABS_SILENCE_FLOOR = 0.005
    private const val MAX_SILENCE_FLOOR = 0.03
    private const val PEAK_SILENCE_RATIO = 0.04

    // Standard WAVEFORMATEXTENSIBLE subformat GUID tails (little-endian layout bytes 4..15)
    private val GUID_TAIL = byteArrayOf(
        0x00, 0x00, 0x00, 0x00, 0x10, 0x00, 0x80.toByte(), 0x00,
        0x00, 0xAA.toByte(), 0x00, 0x38, 0x9B.toByte(), 0x71
    )

    fun readHeaderInfo(wavBytes: ByteArray): WavHeaderInfo? {
        if (wavBytes.size < 44) return null
        if (!matchesAscii(wavBytes, 0, "RIFF") || !matchesAscii(wavBytes, 8, "WAVE")) {
            return null
        }

        val buf = ByteBuffer.wrap(wavBytes).order(ByteOrder.LITTLE_ENDIAN)
        var offset = 12
        var fmtFormat = -1
        var fmtChannels = -1
        var fmtSampleRate = -1
        var fmtBitsPerSample = -1
        var dataOffset = -1
        var dataSize = -1

        while (offset + 8 <= wavBytes.size) {
            val chunkId = String(wavBytes, offset, 4, Charsets.US_ASCII)
            val chunkSizeRaw = buf.getInt(offset + 4).toLong() and 0xFFFFFFFFL
            val chunkDataStart = offset + 8
            val available = (wavBytes.size - chunkDataStart).toLong().coerceAtLeast(0L)
            val chunkSize = chunkSizeRaw.coerceAtMost(available).toInt()

            when (chunkId) {
                "fmt " -> {
                    if (chunkSize < 16) return null
                    val rawFormat = buf.getShort(chunkDataStart).toInt() and 0xFFFF
                    fmtChannels = buf.getShort(chunkDataStart + 2).toInt() and 0xFFFF
                    fmtSampleRate = buf.getInt(chunkDataStart + 4)
                    fmtBitsPerSample = buf.getShort(chunkDataStart + 14).toInt() and 0xFFFF
                    fmtFormat = if (rawFormat == AUDIO_FORMAT_EXTENSIBLE && chunkSize >= 40) {
                        resolveExtensibleFormat(wavBytes, chunkDataStart + 24) ?: return null
                    } else {
                        rawFormat
                    }
                }
                "data" -> {
                    dataOffset = chunkDataStart
                    dataSize = chunkSize
                    // Stop as soon as both fmt and data chunks are located
                    if (fmtFormat > 0) break
                }
            }

            val paddedSize = chunkSizeRaw + (chunkSizeRaw and 1L)
            val nextOffset = chunkDataStart.toLong() + paddedSize
            if (nextOffset <= offset || nextOffset > wavBytes.size.toLong()) break
            offset = nextOffset.toInt()
        }

        if (fmtFormat !in setOf(AUDIO_FORMAT_PCM, AUDIO_FORMAT_IEEE_FLOAT)) return null
        if (fmtChannels <= 0 || fmtSampleRate <= 0 || fmtBitsPerSample <= 0) return null
        if (dataOffset < 0 || dataSize <= 0) return null

        return WavHeaderInfo(
            audioFormat = fmtFormat,
            channels = fmtChannels,
            sampleRateHz = fmtSampleRate,
            bitsPerSample = fmtBitsPerSample,
            dataOffset = dataOffset,
            dataSize = dataSize
        )
    }

    fun isValidNormalizedWavFile(file: File, minDurationMs: Long = MIN_SPEECH_DURATION_MS): Boolean {
        if (!file.exists() || !file.isFile || file.length() < 44L) return false
        return runCatching {
            val info = readHeaderInfo(file.readBytes()) ?: return false
            if (info.audioFormat != AUDIO_FORMAT_PCM || info.channels != 1 || info.bitsPerSample != 16) {
                return false
            }
            val frameCount = info.dataSize / 2
            val durationMs = (frameCount.toLong() * 1000L) / info.sampleRateHz.toLong()
            durationMs >= minDurationMs
        }.getOrDefault(false)
    }

    fun validateAndNormalizeFile(
        inputFile: File,
        outputFile: File,
        minDurationMs: Long = MIN_SPEECH_DURATION_MS,
        minRmsEnergy: Double = MIN_RMS_ENERGY,
        trimSilence: Boolean = true
    ): WavValidationResult {
        if (!inputFile.exists() || !inputFile.isFile || inputFile.length() == 0L) {
            return WavValidationResult(valid = false, errorReason = "Synthesized WAV file is missing or empty")
        }
        val rawBytes = runCatching { inputFile.readBytes() }.getOrElse { e ->
            return WavValidationResult(valid = false, errorReason = "Failed to read WAV file: ${e.message}")
        }
        val result = validateAndNormalize(
            inputWavBytes = rawBytes,
            minDurationMs = minDurationMs,
            minRmsEnergy = minRmsEnergy,
            trimSilence = trimSilence
        )
        if (!result.valid || result.normalizedWavBytes == null) {
            return result
        }
        return runCatching {
            outputFile.parentFile?.mkdirs()
            val tempFile = File(outputFile.parentFile, "${outputFile.name}.tmp")
            tempFile.writeBytes(result.normalizedWavBytes)
            if (outputFile.exists()) outputFile.delete()
            if (!tempFile.renameTo(outputFile)) {
                tempFile.copyTo(outputFile, overwrite = true)
                tempFile.delete()
            }
            result
        }.getOrElse { e ->
            WavValidationResult(valid = false, errorReason = "Failed to write normalized WAV: ${e.message}")
        }
    }

    fun validateAndNormalize(
        inputWavBytes: ByteArray,
        minDurationMs: Long = MIN_SPEECH_DURATION_MS,
        minRmsEnergy: Double = MIN_RMS_ENERGY,
        trimSilence: Boolean = true
    ): WavValidationResult {
        val header = readHeaderInfo(inputWavBytes)
            ?: return WavValidationResult(valid = false, errorReason = "Invalid or unsupported RIFF/WAVE header")

        val monoSamples = decodeToMonoPcm16(inputWavBytes, header)
            ?: return WavValidationResult(
                valid = false,
                sampleRateHz = header.sampleRateHz,
                channels = header.channels,
                bitsPerSample = header.bitsPerSample,
                errorReason = "Unsupported PCM bit depth (${header.bitsPerSample}-bit, format ${header.audioFormat})"
            )

        if (monoSamples.isEmpty()) {
            return WavValidationResult(
                valid = false,
                sampleRateHz = header.sampleRateHz,
                errorReason = "WAV contains no audio samples"
            )
        }

        val sampleRate = header.sampleRateHz
        val rawPeak = computePeak(monoSamples)
        val rawRms = computeRms(monoSamples)
        if (rawRms < minRmsEnergy || rawPeak <= ABS_SILENCE_FLOOR) {
            return WavValidationResult(
                valid = false,
                sampleRateHz = sampleRate,
                channels = 1,
                bitsPerSample = 16,
                durationMs = samplesToDurationMs(monoSamples.size, sampleRate),
                rmsEnergy = rawRms,
                peakAmplitude = rawPeak,
                errorReason = String.format(
                    Locale.ROOT,
                    "Audio is silent or too quiet (rms=%.4f, min=%.4f)",
                    rawRms,
                    minRmsEnergy
                )
            )
        }

        var startIdx = 0
        var endIdx = monoSamples.size
        if (trimSilence) {
            val threshold = min(MAX_SILENCE_FLOOR, max(ABS_SILENCE_FLOOR, rawPeak * PEAK_SILENCE_RATIO))
            val bounds = findSpeechBounds(monoSamples, sampleRate, threshold)
            if (bounds != null) {
                val padSamples = ((sampleRate.toLong() * KEEP_EDGE_PADDING_MS) / 1000L).toInt()
                startIdx = max(0, bounds.first - padSamples)
                endIdx = min(monoSamples.size, bounds.second + padSamples)
            }
        }

        val maxSamples = ((sampleRate.toLong() * MAX_SPEECH_DURATION_MS) / 1000L).toInt()
        if (endIdx - startIdx > maxSamples) {
            endIdx = startIdx + maxSamples
        }

        val trimmed = if (startIdx == 0 && endIdx == monoSamples.size) {
            monoSamples
        } else {
            monoSamples.copyOfRange(startIdx, endIdx)
        }

        val trimmedLeadingMs = samplesToDurationMs(startIdx, sampleRate)
        val trimmedTrailingMs = samplesToDurationMs((monoSamples.size - endIdx).coerceAtLeast(0), sampleRate)
        val durationMs = samplesToDurationMs(trimmed.size, sampleRate)
        val trimmedRms = computeRms(trimmed)
        val trimmedPeak = computePeak(trimmed)

        if (durationMs < minDurationMs) {
            return WavValidationResult(
                valid = false,
                sampleRateHz = sampleRate,
                channels = 1,
                bitsPerSample = 16,
                durationMs = durationMs,
                rmsEnergy = trimmedRms,
                peakAmplitude = trimmedPeak,
                trimmedLeadingMs = trimmedLeadingMs,
                trimmedTrailingMs = trimmedTrailingMs,
                errorReason = "Active speech duration too short (${durationMs}ms < ${minDurationMs}ms)"
            )
        }

        if (trimmedRms < minRmsEnergy) {
            return WavValidationResult(
                valid = false,
                sampleRateHz = sampleRate,
                channels = 1,
                bitsPerSample = 16,
                durationMs = durationMs,
                rmsEnergy = trimmedRms,
                peakAmplitude = trimmedPeak,
                trimmedLeadingMs = trimmedLeadingMs,
                trimmedTrailingMs = trimmedTrailingMs,
                errorReason = String.format(
                    Locale.ROOT,
                    "Normalized speech energy too low (rms=%.4f, min=%.4f)",
                    trimmedRms,
                    minRmsEnergy
                )
            )
        }

        return WavValidationResult(
            valid = true,
            sampleRateHz = sampleRate,
            channels = 1,
            bitsPerSample = 16,
            durationMs = durationMs,
            rmsEnergy = trimmedRms,
            peakAmplitude = trimmedPeak,
            trimmedLeadingMs = trimmedLeadingMs,
            trimmedTrailingMs = trimmedTrailingMs,
            normalizedWavBytes = encodeMonoPcm16Wav(trimmed, sampleRate)
        )
    }

    /** Encodes signed 16-bit mono PCM samples into a canonical 44-byte-header RIFF/WAVE array. */
    fun encodeMonoPcm16Wav(samples: ShortArray, sampleRateHz: Int): ByteArray {
        val dataBytes = samples.size * 2
        val out = ByteArrayOutputStream(44 + dataBytes)
        val header = ByteBuffer.allocate(44).order(ByteOrder.LITTLE_ENDIAN)
        header.put("RIFF".toByteArray(Charsets.US_ASCII))
        header.putInt(36 + dataBytes)
        header.put("WAVE".toByteArray(Charsets.US_ASCII))
        header.put("fmt ".toByteArray(Charsets.US_ASCII))
        header.putInt(16) // PCM fmt chunk size
        header.putShort(AUDIO_FORMAT_PCM.toShort())
        header.putShort(1) // mono
        header.putInt(sampleRateHz)
        header.putInt(sampleRateHz * 2) // byteRate
        header.putShort(2) // blockAlign
        header.putShort(16) // bitsPerSample
        header.put("data".toByteArray(Charsets.US_ASCII))
        header.putInt(dataBytes)
        out.write(header.array())

        val pcm = ByteBuffer.allocate(dataBytes).order(ByteOrder.LITTLE_ENDIAN)
        for (s in samples) pcm.putShort(s)
        out.write(pcm.array())
        return out.toByteArray()
    }

    private fun resolveExtensibleFormat(bytes: ByteArray, guidOffset: Int): Int? {
        if (guidOffset + 16 > bytes.size) return null
        val buf = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
        val subFormatCode = buf.getShort(guidOffset).toInt() and 0xFFFF
        val zeroHigh = buf.getShort(guidOffset + 2).toInt() and 0xFFFF
        if (zeroHigh != 0) return null
        for (k in GUID_TAIL.indices) {
            if (bytes[guidOffset + 4 + k] != GUID_TAIL[k]) return null
        }
        return when (subFormatCode) {
            AUDIO_FORMAT_PCM -> AUDIO_FORMAT_PCM
            AUDIO_FORMAT_IEEE_FLOAT -> AUDIO_FORMAT_IEEE_FLOAT
            else -> null
        }
    }

    private fun decodeToMonoPcm16(bytes: ByteArray, header: WavHeaderInfo): ShortArray? {
        val bytesPerSample = header.bitsPerSample / 8
        if (header.bitsPerSample % 8 != 0 || bytesPerSample <= 0) return null
        val frameBytes = bytesPerSample * header.channels
        val frameCount = header.dataSize / frameBytes
        if (frameCount <= 0) return ShortArray(0)

        val buf = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
        val out = ShortArray(frameCount)
        val channels = header.channels

        for (frame in 0 until frameCount) {
            val frameOffset = header.dataOffset + frame * frameBytes
            var sum = 0.0
            for (ch in 0 until channels) {
                val sampleOffset = frameOffset + ch * bytesPerSample
                val normalized: Double = when (header.audioFormat) {
                    AUDIO_FORMAT_PCM -> when (header.bitsPerSample) {
                        8 -> ((bytes[sampleOffset].toInt() and 0xFF) - 128) / 128.0
                        16 -> buf.getShort(sampleOffset).toDouble() / 32768.0
                        24 -> {
                            val b0 = bytes[sampleOffset].toInt() and 0xFF
                            val b1 = bytes[sampleOffset + 1].toInt() and 0xFF
                            val b2 = bytes[sampleOffset + 2].toInt() // sign-extended
                            val sample24 = (b2 shl 16) or (b1 shl 8) or b0
                            sample24.toDouble() / 8_388_608.0
                        }
                        32 -> buf.getInt(sampleOffset).toDouble() / 2_147_483_648.0
                        else -> return null
                    }
                    AUDIO_FORMAT_IEEE_FLOAT -> when (header.bitsPerSample) {
                        32 -> {
                            val f = buf.getFloat(sampleOffset).toDouble()
                            if (f.isFinite()) f.coerceIn(-1.0, 1.0) else 0.0
                        }
                        else -> return null
                    }
                    else -> return null
                }
                sum += normalized
            }
            val avg = (sum / channels.toDouble()).coerceIn(-1.0, 1.0)
            out[frame] = (avg * 32767.0).roundToInt()
                .coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt())
                .toShort()
        }
        return out
    }

    private fun findSpeechBounds(
        samples: ShortArray,
        sampleRateHz: Int,
        rmsThreshold: Double
    ): Pair<Int, Int>? {
        val frameSize = max(1, (sampleRateHz * FRAME_MS) / 1000)
        var firstActive = -1
        var lastActive = -1

        var pos = 0
        while (pos < samples.size) {
            val end = min(samples.size, pos + frameSize)
            var sumSq = 0.0
            for (i in pos until end) {
                val norm = samples[i].toDouble() / 32768.0
                sumSq += norm * norm
            }
            val frameRms = sqrt(sumSq / (end - pos).toDouble())
            if (frameRms >= rmsThreshold) {
                if (firstActive < 0) firstActive = pos
                lastActive = end
            }
            pos = end
        }
        return if (firstActive >= 0 && lastActive > firstActive) firstActive to lastActive else null
    }

    private fun computeRms(samples: ShortArray): Double {
        if (samples.isEmpty()) return 0.0
        var sumSq = 0.0
        for (s in samples) {
            val norm = s.toDouble() / 32768.0
            sumSq += norm * norm
        }
        return sqrt(sumSq / samples.size.toDouble())
    }

    private fun computePeak(samples: ShortArray): Double {
        var peak = 0.0
        for (s in samples) {
            val amp = abs(s.toDouble() / 32768.0)
            if (amp > peak) peak = amp
        }
        return peak
    }

    private fun samplesToDurationMs(sampleCount: Int, sampleRateHz: Int): Long {
        if (sampleRateHz <= 0 || sampleCount <= 0) return 0L
        return (sampleCount.toLong() * 1000L) / sampleRateHz.toLong()
    }

    private fun matchesAscii(bytes: ByteArray, offset: Int, token: String): Boolean {
        if (offset + token.length > bytes.size) return false
        for (i in token.indices) {
            if (bytes[offset + i] != token[i].code.toByte()) return false
        }
        return true
    }
}
