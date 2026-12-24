package com.lexora.app

import com.lexora.app.voice.zonos.CalibrationPrompts
import com.lexora.app.voice.zonos.VoiceSignature
import com.lexora.app.voice.zonos.WavAudioNormalizer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.Locale
import kotlin.math.PI
import kotlin.math.roundToInt
import kotlin.math.sin

class SystemVoiceSamplerTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    // ----- Calibration Prompt Locale Mapping -----

    @Test
    fun selectsNativeCalibrationPromptsForSupportedLocales() {
        val bnBd = CalibrationPrompts.selectForLocale(Locale.forLanguageTag("bn-BD"))
        assertEquals("bn", bnBd.languageCode)
        assertFalse(bnBd.isFallback)
        assertTrue(bnBd.text.any { it in '\u0980'..'\u09FF' })

        val bnIn = CalibrationPrompts.selectForLanguageTag("bn_IN")
        assertEquals("bn", bnIn.languageCode)
        assertEquals(bnBd.text, bnIn.text)

        val arSa = CalibrationPrompts.selectForLocale(Locale.forLanguageTag("ar-SA"))
        assertEquals("ar", arSa.languageCode)
        assertFalse(arSa.isFallback)
        assertTrue(arSa.text.any { it in '\u0600'..'\u06FF' })

        val enGb = CalibrationPrompts.selectForLocale(Locale.UK)
        assertEquals("en", enGb.languageCode)
        assertFalse(enGb.isFallback)

        val hi = CalibrationPrompts.selectForLanguageTag("hi-IN")
        assertEquals("hi", hi.languageCode)
        assertTrue(hi.text.any { it in '\u0900'..'\u097F' })

        val ur = CalibrationPrompts.selectForLanguageTag("ur-PK")
        assertEquals("ur", ur.languageCode)
        assertTrue(ur.text.any { it in '\u0600'..'\u06FF' })

        // Legacy Java ISO code "in" must map to Indonesian "id"
        val idLegacy = CalibrationPrompts.selectForLanguageTag("in-ID")
        assertEquals("id", idLegacy.languageCode)
        assertFalse(idLegacy.isFallback)

        assertEquals("es", CalibrationPrompts.selectForLanguageTag("es-MX").languageCode)
        assertEquals("fr", CalibrationPrompts.selectForLanguageTag("fr-CA").languageCode)
        assertEquals("de", CalibrationPrompts.selectForLanguageTag("de-DE").languageCode)
        assertEquals("tr", CalibrationPrompts.selectForLanguageTag("tr-TR").languageCode)
    }

    @Test
    fun unsupportedOrNullLocaleFallsBackSmartlyToEnglish() {
        val ja = CalibrationPrompts.selectForLocale(Locale.JAPAN)
        assertEquals("en", ja.languageCode)
        assertTrue(ja.isFallback)

        val missing = CalibrationPrompts.selectForLocale(null)
        assertEquals("en", missing.languageCode)
        assertTrue(missing.isFallback)

        val blank = CalibrationPrompts.selectForLanguageTag("   ")
        assertEquals("en", blank.languageCode)
        assertTrue(blank.isFallback)
    }

    @Test
    fun calibrationPromptsHaveReasonableLengthAndNoDigits() {
        for (lang in CalibrationPrompts.supportedLanguages()) {
            val prompt = CalibrationPrompts.selectForLanguageTag(lang)
            assertTrue("Prompt too short for $lang", prompt.text.length >= 90)
            assertFalse("Prompt should not contain ASCII digits ($lang)", prompt.text.any { it in '0'..'9' })
        }
    }

    // ----- Voice Signature Metadata & Change Detection -----

    @Test
    fun voiceSignatureDetectsChangesAndIgnoresVolatileMetadata() {
        val baseline = VoiceSignature(
            enginePackage = "com.google.android.tts",
            voiceName = "bn-bd-x-ban-local",
            localeTag = "bn-BD",
            pitch = 1.0f,
            speechRate = 1.0f,
            calibrationLanguage = "bn",
            needsEmbeddingExtraction = false,
            sampledAtEpochMs = 1_000L,
            sampleRateHz = 24_000,
            durationMs = 6_200L,
            rmsEnergy = 0.12
        )

        // Null saved signature always triggers resample
        assertTrue(baseline.needsResample(null))

        // Different timestamp/stats/flag or tiny float drift must NOT trigger resample
        val sameSettings = baseline.copy(
            pitch = 1.003f,
            speechRate = 0.997f,
            localeTag = "bn-bd",
            needsEmbeddingExtraction = true,
            sampledAtEpochMs = 99_999L,
            durationMs = 5_100L
        )
        assertFalse(sameSettings.needsResample(baseline))

        // Any real change to engine, voice, locale, pitch, rate, or calibration language triggers resample
        assertTrue(baseline.copy(enginePackage = "com.samsung.SMT").needsResample(baseline))
        assertTrue(baseline.copy(voiceName = "bn-bd-x-other").needsResample(baseline))
        assertTrue(baseline.copy(localeTag = "en-US").needsResample(baseline))
        assertTrue(baseline.copy(calibrationLanguage = "en").needsResample(baseline))
        assertTrue(baseline.copy(pitch = 1.15f).needsResample(baseline))
        assertTrue(baseline.copy(speechRate = 0.85f).needsResample(baseline))
    }

    @Test
    fun voiceSignatureJsonRoundTripsAndRejectsCorruptInput() {
        val original = VoiceSignature(
            enginePackage = "com.example.tts",
            voiceName = "voice-\"quoted\"\\bangla",
            localeTag = "bn-BD",
            pitch = 1.12f,
            speechRate = 0.95f,
            calibrationLanguage = "bn",
            needsEmbeddingExtraction = true,
            sampledAtEpochMs = 1_766_536_000_000L,
            sampleRateHz = 24_000,
            durationMs = 5_840L,
            rmsEnergy = 0.11425
        )
        val json = original.toJson()
        val parsed = VoiceSignature.fromJson(json)
        assertNotNull(parsed)
        assertEquals(original.enginePackage, parsed!!.enginePackage)
        assertEquals(original.voiceName, parsed.voiceName)
        assertEquals(original.localeTag, parsed.localeTag)
        assertEquals(original.pitch, parsed.pitch, 0.001f)
        assertEquals(original.speechRate, parsed.speechRate, 0.001f)
        assertEquals(original.calibrationLanguage, parsed.calibrationLanguage)
        assertEquals(original.needsEmbeddingExtraction, parsed.needsEmbeddingExtraction)
        assertEquals(original.sampledAtEpochMs, parsed.sampledAtEpochMs)
        assertEquals(original.sampleRateHz, parsed.sampleRateHz)
        assertEquals(original.durationMs, parsed.durationMs)
        assertEquals(original.rmsEnergy, parsed.rmsEnergy, 0.0001)

        assertNull(VoiceSignature.fromJson(null))
        assertNull(VoiceSignature.fromJson(""))
        assertNull(VoiceSignature.fromJson("{broken json"))
        assertNull(VoiceSignature.fromJson("{\"voiceName\":\"missing-engine\"}"))
    }

    // ----- WAV Validation, Format Normalization & Silence Trimming -----

    @Test
    fun validMonoPcm16WavPassesAndKeepsFormat() {
        val sr = 16_000
        val samples = sineSamples(durationMs = 3_000L, sampleRate = sr, amplitude = 0.35)
        val wav = WavAudioNormalizer.encodeMonoPcm16Wav(samples, sr)

        val result = WavAudioNormalizer.validateAndNormalize(wav)
        assertTrue("Expected valid WAV, got: ${result.errorReason}", result.valid)
        assertEquals(sr, result.sampleRateHz)
        assertEquals(1, result.channels)
        assertEquals(16, result.bitsPerSample)
        assertTrue(result.durationMs in 2_900L..3_050L)
        assertTrue(result.rmsEnergy > 0.1)

        val header = WavAudioNormalizer.readHeaderInfo(result.normalizedWavBytes!!)
        assertNotNull(header)
        assertEquals(1, header!!.audioFormat)
        assertEquals(1, header.channels)
        assertEquals(16, header.bitsPerSample)
    }

    @Test
    fun trimsExcessiveLeadingAndTrailingSilenceWithPadding() {
        val sr = 16_000
        val lead = ShortArray(sr) // 1.0s silence
        val body = sineSamples(durationMs = 2_500L, sampleRate = sr, amplitude = 0.3)
        val trail = ShortArray(sr * 2) // 2.0s silence
        val combined = lead + body + trail

        val wav = WavAudioNormalizer.encodeMonoPcm16Wav(combined, sr)
        val result = WavAudioNormalizer.validateAndNormalize(wav)
        assertTrue("Expected valid trimmed WAV, got: ${result.errorReason}", result.valid)
        assertTrue("Expected ~920ms leading trim, got ${result.trimmedLeadingMs}", result.trimmedLeadingMs in 850L..960L)
        assertTrue("Expected ~1920ms trailing trim, got ${result.trimmedTrailingMs}", result.trimmedTrailingMs in 1_850L..1_960L)
        assertTrue("Expected ~2660ms trimmed speech, got ${result.durationMs}", result.durationMs in 2_550L..2_750L)
    }

    @Test
    fun rejectsSilentShortCorruptAndSilencePaddedShortWavs() {
        val sr = 16_000

        // Corrupt bytes
        assertFalse(WavAudioNormalizer.validateAndNormalize("not a wav file".toByteArray()).valid)
        assertFalse(WavAudioNormalizer.validateAndNormalize(ByteArray(12)).valid)

        // All-silence 4s WAV
        val silent = WavAudioNormalizer.encodeMonoPcm16Wav(ShortArray(sr * 4), sr)
        val silentRes = WavAudioNormalizer.validateAndNormalize(silent)
        assertFalse(silentRes.valid)
        assertTrue(silentRes.errorReason!!.contains("silent", ignoreCase = true))

        // Too-short active speech (1.2s)
        val shortSpeech = WavAudioNormalizer.encodeMonoPcm16Wav(
            sineSamples(durationMs = 1_200L, sampleRate = sr, amplitude = 0.3),
            sr
        )
        val shortRes = WavAudioNormalizer.validateAndNormalize(shortSpeech)
        assertFalse(shortRes.valid)
        assertTrue(shortRes.errorReason!!.contains("short", ignoreCase = true))

        // 4.0s total raw WAV, but only 1.0s active speech surrounded by silence -> MUST reject!
        val padded = ShortArray(sr * 2) +
            sineSamples(durationMs = 1_000L, sampleRate = sr, amplitude = 0.3) +
            ShortArray(sr)
        val paddedRes = WavAudioNormalizer.validateAndNormalize(
            WavAudioNormalizer.encodeMonoPcm16Wav(padded, sr)
        )
        assertFalse(paddedRes.valid)
        assertTrue(paddedRes.errorReason!!.contains("short", ignoreCase = true))
    }

    @Test
    fun normalizesStereoFloatAnd24BitWavsAndSkipsExtraChunks() {
        val sr = 16_000
        val mono = sineSamples(durationMs = 2_400L, sampleRate = sr, amplitude = 0.35)

        // Stereo 16-bit PCM with odd-sized JUNK chunk before data
        val stereoData = ByteBuffer.allocate(mono.size * 4).order(ByteOrder.LITTLE_ENDIAN)
        for (s in mono) {
            stereoData.putShort(s)
            stereoData.putShort(s)
        }
        val stereoWav = buildCustomWav(
            audioFormat = 1,
            channels = 2,
            sampleRate = sr,
            bitsPerSample = 16,
            data = stereoData.array(),
            extraJunkChunk = byteArrayOf(1, 2, 3, 4, 5) // odd length tests RIFF padding
        )
        val stereoRes = WavAudioNormalizer.validateAndNormalize(stereoWav)
        assertTrue("Stereo failed: ${stereoRes.errorReason}", stereoRes.valid)
        assertEquals(1, stereoRes.channels)
        assertEquals(16, stereoRes.bitsPerSample)

        // 32-bit IEEE float mono WAV
        val floatData = ByteBuffer.allocate(mono.size * 4).order(ByteOrder.LITTLE_ENDIAN)
        for (s in mono) {
            floatData.putFloat(s.toFloat() / 32768f)
        }
        val floatWav = buildCustomWav(
            audioFormat = 3,
            channels = 1,
            sampleRate = sr,
            bitsPerSample = 32,
            data = floatData.array()
        )
        val floatRes = WavAudioNormalizer.validateAndNormalize(floatWav)
        assertTrue("Float32 failed: ${floatRes.errorReason}", floatRes.valid)
        assertEquals(1, floatRes.channels)
        assertEquals(16, floatRes.bitsPerSample)

        // 24-bit signed PCM mono WAV
        val pcm24 = ByteArray(mono.size * 3)
        for (i in mono.indices) {
            val v24 = mono[i].toInt() shl 8
            pcm24[i * 3] = (v24 and 0xFF).toByte()
            pcm24[i * 3 + 1] = ((v24 ushr 8) and 0xFF).toByte()
            pcm24[i * 3 + 2] = ((v24 ushr 16) and 0xFF).toByte()
        }
        val pcm24Wav = buildCustomWav(
            audioFormat = 1,
            channels = 1,
            sampleRate = sr,
            bitsPerSample = 24,
            data = pcm24
        )
        val pcm24Res = WavAudioNormalizer.validateAndNormalize(pcm24Wav)
        assertTrue("PCM24 failed: ${pcm24Res.errorReason}", pcm24Res.valid)
        assertEquals(1, pcm24Res.channels)
        assertEquals(16, pcm24Res.bitsPerSample)
    }

    @Test
    fun validateAndNormalizeFileWritesAtomicallyAndPreservesExistingOnFailure() {
        val sr = 16_000
        val inputGood = File(tempFolder.root, "raw_good.wav")
        val output = File(tempFolder.root, "ref_system_voice.wav")
        inputGood.writeBytes(
            WavAudioNormalizer.encodeMonoPcm16Wav(
                sineSamples(durationMs = 2_600L, sampleRate = sr, amplitude = 0.3),
                sr
            )
        )

        val goodRes = WavAudioNormalizer.validateAndNormalizeFile(inputGood, output)
        assertTrue(goodRes.valid)
        assertTrue(output.exists())
        assertTrue(WavAudioNormalizer.isValidNormalizedWavFile(output))
        val goodSize = output.length()

        // Failing normalization must NOT clobber the valid existing reference WAV
        val inputBad = File(tempFolder.root, "raw_bad.wav")
        inputBad.writeBytes(WavAudioNormalizer.encodeMonoPcm16Wav(ShortArray(sr * 3), sr))
        val badRes = WavAudioNormalizer.validateAndNormalizeFile(inputBad, output)
        assertFalse(badRes.valid)
        assertEquals(goodSize, output.length())
        assertTrue(WavAudioNormalizer.isValidNormalizedWavFile(output))
    }

    // ----- Helpers -----

    private fun sineSamples(durationMs: Long, sampleRate: Int, amplitude: Double): ShortArray {
        val count = ((sampleRate.toLong() * durationMs) / 1000L).toInt()
        val freq = 220.0
        return ShortArray(count) { i ->
            val v = amplitude * sin(2.0 * PI * freq * i / sampleRate.toDouble())
            (v * 32767.0).roundToInt().toShort()
        }
    }

    private fun buildCustomWav(
        audioFormat: Int,
        channels: Int,
        sampleRate: Int,
        bitsPerSample: Int,
        data: ByteArray,
        extraJunkChunk: ByteArray? = null
    ): ByteArray {
        val blockAlign = channels * (bitsPerSample / 8)
        val byteRate = sampleRate * blockAlign
        val junkBytes = if (extraJunkChunk != null) {
            8 + extraJunkChunk.size + (extraJunkChunk.size and 1)
        } else 0
        val riffPayloadSize = 4 + (8 + 16) + junkBytes + (8 + data.size)

        val out = ByteArrayOutputStream(8 + riffPayloadSize)
        val hdr = ByteBuffer.allocate(12).order(ByteOrder.LITTLE_ENDIAN)
        hdr.put("RIFF".toByteArray(Charsets.US_ASCII))
        hdr.putInt(riffPayloadSize)
        hdr.put("WAVE".toByteArray(Charsets.US_ASCII))
        out.write(hdr.array())

        val fmt = ByteBuffer.allocate(24).order(ByteOrder.LITTLE_ENDIAN)
        fmt.put("fmt ".toByteArray(Charsets.US_ASCII))
        fmt.putInt(16)
        fmt.putShort(audioFormat.toShort())
        fmt.putShort(channels.toShort())
        fmt.putInt(sampleRate)
        fmt.putInt(byteRate)
        fmt.putShort(blockAlign.toShort())
        fmt.putShort(bitsPerSample.toShort())
        out.write(fmt.array())

        if (extraJunkChunk != null) {
            val jh = ByteBuffer.allocate(8).order(ByteOrder.LITTLE_ENDIAN)
            jh.put("JUNK".toByteArray(Charsets.US_ASCII))
            jh.putInt(extraJunkChunk.size)
            out.write(jh.array())
            out.write(extraJunkChunk)
            if ((extraJunkChunk.size and 1) == 1) out.write(0)
        }

        val dh = ByteBuffer.allocate(8).order(ByteOrder.LITTLE_ENDIAN)
        dh.put("data".toByteArray(Charsets.US_ASCII))
        dh.putInt(data.size)
        out.write(dh.array())
        out.write(data)
        return out.toByteArray()
    }
}
