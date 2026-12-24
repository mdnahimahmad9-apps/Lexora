package com.lexora.app.voice.zonos

import android.content.Context
import android.database.ContentObserver
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import android.speech.tts.Voice
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.io.File
import java.util.Locale
import java.util.UUID
import kotlin.coroutines.resume

/**
 * Current Android System TTS engine/rate/pitch defaults from [Settings.Secure].
 */
data class SystemTtsDefaults(
    val enginePackage: String,
    val pitch: Float,
    val speechRate: Float
)

/**
 * Result of [SystemVoiceSampler.ensureSampleForCurrentSystemVoice].
 */
sealed class SampleResult {
    /** Existing `ref_system_voice.wav` already matches the active System TTS voice and settings. */
    data class UpToDate(
        val signature: VoiceSignature,
        val wavFile: File
    ) : SampleResult()

    /** Fresh calibration audio was synthesized, validated, normalized, and saved. */
    data class Sampled(
        val signature: VoiceSignature,
        val wavFile: File,
        val prompt: CalibrationPrompt,
        val validation: WavValidationResult
    ) : SampleResult()

    /** Sampling was intentionally skipped (e.g., busy or disabled context). */
    data class Skipped(val reason: String) : SampleResult()

    /** Sampling or WAV validation failed; any previous valid reference WAV is preserved. */
    data class Failed(
        val reason: String,
        val cause: Throwable? = null
    ) : SampleResult()
}

/**
 * Locale-aware System TTS auto-sampler for ZONOS3-Mini voice cloning.
 *
 * Inspects the user's active Android System TTS voice (`tts.defaultVoice` / `tts.voice` /
 * `Settings.Secure`), synthesizes a phonetically rich 5–8s calibration sentence in that
 * voice's native language to `filesDir/zonos_models/voice_profile/ref_system_voice.wav`,
 * validates/normalizes it to mono 16-bit PCM WAV with silence trimming, and persists
 * `voice_signature.json` (including `needsEmbeddingExtraction`) so re-sampling only runs
 * when the user changes their System TTS engine, voice, locale, pitch, or speech rate.
 */
object SystemVoiceSampler {

    const val VOICE_PROFILE_DIR_NAME = "voice_profile"
    const val REFERENCE_WAV_NAME = "ref_system_voice.wav"
    const val VOICE_SIGNATURE_NAME = "voice_signature.json"

    const val DEFAULT_INIT_TIMEOUT_MS = 10_000L
    const val DEFAULT_SYNTHESIS_TIMEOUT_MS = 30_000L

    private const val SETTINGS_KEY_TTS_DEFAULT_LOCALE = "tts_default_locale"
    private const val RAW_TEMP_PREFIX = "ref_system_voice_raw_"
    private const val UTTERANCE_PREFIX = "zonos_calib_"

    private val samplingMutex = Mutex()

    fun profileDir(context: Context): File =
        File(ZonosModelStorage.modelsDir(context), VOICE_PROFILE_DIR_NAME).apply {
            if (!exists()) mkdirs()
        }

    fun referenceWavFile(context: Context): File =
        File(profileDir(context), REFERENCE_WAV_NAME)

    fun signatureFile(context: Context): File =
        File(profileDir(context), VOICE_SIGNATURE_NAME)

    @Suppress("DEPRECATION")
    fun readSystemTtsDefaults(context: Context): SystemTtsDefaults {
        val resolver = context.applicationContext.contentResolver
        val engine = runCatching {
            Settings.Secure.getString(resolver, Settings.Secure.TTS_DEFAULT_SYNTH)
        }.getOrNull().orEmpty().trim()
        val rateRaw = runCatching {
            Settings.Secure.getInt(resolver, Settings.Secure.TTS_DEFAULT_RATE, 100)
        }.getOrDefault(100)
        val pitchRaw = runCatching {
            Settings.Secure.getInt(resolver, Settings.Secure.TTS_DEFAULT_PITCH, 100)
        }.getOrDefault(100)
        return SystemTtsDefaults(
            enginePackage = engine,
            pitch = (pitchRaw / 100f).coerceIn(0.25f, 2.5f),
            speechRate = (rateRaw / 100f).coerceIn(0.25f, 3.0f)
        )
    }

    fun readSavedSignature(context: Context): VoiceSignature? {
        val file = signatureFile(context)
        if (!file.exists() || !file.isFile) return null
        return runCatching {
            VoiceSignature.fromJson(file.readText(Charsets.UTF_8))
        }.getOrNull()
    }

    fun saveSignature(context: Context, signature: VoiceSignature) {
        val target = signatureFile(context)
        target.parentFile?.mkdirs()
        val temp = File(target.parentFile, "${target.name}.tmp")
        temp.writeText(signature.toJson(), Charsets.UTF_8)
        if (target.exists()) target.delete()
        if (!temp.renameTo(target)) {
            temp.copyTo(target, overwrite = true)
            temp.delete()
        }
    }

    /**
     * Marks the saved profile as embedded once Phase 4's speaker encoder (`spk-encoder.gguf`)
     * finishes producing `target_speaker_emb.bin`.
     */
    fun clearNeedsEmbeddingExtraction(context: Context): Boolean {
        val current = readSavedSignature(context) ?: return false
        if (!current.needsEmbeddingExtraction) return true
        return runCatching {
            saveSignature(context, current.copy(needsEmbeddingExtraction = false))
            true
        }.getOrDefault(false)
    }

    fun hasVoiceChanged(current: VoiceSignature, saved: VoiceSignature?): Boolean =
        current.needsResample(saved)

    /**
     * Fast check comparing saved signature metadata against current `Settings.Secure` defaults
     * and reference WAV integrity without binding to the TTS service.
     */
    fun isQuickResampleLikelyNeeded(context: Context): Boolean {
        val wavFile = referenceWavFile(context)
        if (!WavAudioNormalizer.isValidNormalizedWavFile(wavFile)) return true
        val saved = readSavedSignature(context) ?: return true
        val defaults = readSystemTtsDefaults(context)
        if (defaults.enginePackage.isNotBlank() &&
            saved.enginePackage.isNotBlank() &&
            defaults.enginePackage != saved.enginePackage
        ) {
            return true
        }
        if (kotlin.math.abs(defaults.pitch - saved.pitch) > VoiceSignature.FLOAT_EPSILON) return true
        if (kotlin.math.abs(defaults.speechRate - saved.speechRate) > VoiceSignature.FLOAT_EPSILON) return true
        return false
    }

    /**
     * Registers a [ContentObserver] that fires when Android System TTS engine, locale, pitch,
     * or speech rate settings change. Call [unregisterSettingsObserver] when done.
     */
    @Suppress("DEPRECATION")
    fun registerSettingsObserver(
        context: Context,
        onChanged: () -> Unit
    ): ContentObserver {
        val appContext = context.applicationContext
        val observer = object : ContentObserver(Handler(Looper.getMainLooper())) {
            override fun onChange(selfChange: Boolean) {
                onChanged()
            }

            override fun onChange(selfChange: Boolean, uri: Uri?) {
                onChanged()
            }
        }
        val resolver = appContext.contentResolver
        val keys = listOf(
            Settings.Secure.TTS_DEFAULT_SYNTH,
            Settings.Secure.TTS_DEFAULT_RATE,
            Settings.Secure.TTS_DEFAULT_PITCH,
            SETTINGS_KEY_TTS_DEFAULT_LOCALE
        )
        for (key in keys) {
            runCatching {
                resolver.registerContentObserver(Settings.Secure.getUriFor(key), false, observer)
            }
        }
        return observer
    }

    fun unregisterSettingsObserver(context: Context, observer: ContentObserver?) {
        if (observer == null) return
        runCatching {
            context.applicationContext.contentResolver.unregisterContentObserver(observer)
        }
    }

    /**
     * Ensures `filesDir/zonos_models/voice_profile/ref_system_voice.wav` and
     * `voice_signature.json` exist and match the user's current System TTS voice.
     *
     * Safe to call repeatedly: if the active voice signature matches and the normalized WAV
     * is valid, returns [SampleResult.UpToDate] without synthesizing again.
     */
    suspend fun ensureSampleForCurrentSystemVoice(
        context: Context,
        forceResample: Boolean = false,
        customPitch: Float? = null,
        customSpeechRate: Float? = null,
        initTimeoutMs: Long = DEFAULT_INIT_TIMEOUT_MS,
        synthesisTimeoutMs: Long = DEFAULT_SYNTHESIS_TIMEOUT_MS
    ): SampleResult = samplingMutex.withLock {
        val appContext = context.applicationContext
        val defaults = readSystemTtsDefaults(appContext)
        val targetPitch = (customPitch ?: defaults.pitch).coerceIn(0.25f, 2.5f)
        val targetRate = (customSpeechRate ?: defaults.speechRate).coerceIn(0.25f, 3.0f)

        var tts: TextToSpeech? = null
        var rawTempFile: File? = null
        try {
            val initPair = initTextToSpeech(appContext, initTimeoutMs)
            tts = initPair.first
            val initStatus = initPair.second
            if (tts == null || initStatus != TextToSpeech.SUCCESS) {
                return SampleResult.Failed(
                    reason = if (initStatus == null) {
                        "Timed out initializing Android TextToSpeech (${initTimeoutMs}ms)"
                    } else {
                        "Android TextToSpeech initialization failed (status=$initStatus)"
                    }
                )
            }

            val enginePkg = runCatching { tts.defaultEngine }.getOrNull()
                ?.takeIf { it.isNotBlank() }
                ?: defaults.enginePackage

            val activeVoice: Voice? = runCatching { tts.defaultVoice }.getOrNull()
                ?: runCatching { tts.voice }.getOrNull()

            val activeLocale: Locale = activeVoice?.locale
                ?: runCatching { tts.language }.getOrNull()
                ?: Locale.getDefault()

            val voiceName = activeVoice?.name?.trim().orEmpty()
            val localeTag = activeLocale.toLanguageTag().ifBlank { Locale.getDefault().toLanguageTag() }
            val prompt = CalibrationPrompts.selectForLocale(activeLocale)

            val candidate = VoiceSignature(
                enginePackage = enginePkg,
                voiceName = voiceName,
                localeTag = localeTag,
                pitch = targetPitch,
                speechRate = targetRate,
                calibrationLanguage = prompt.languageCode,
                needsEmbeddingExtraction = true
            )

            val wavFile = referenceWavFile(appContext)
            val saved = readSavedSignature(appContext)
            val wavValid = withContext(Dispatchers.IO) {
                WavAudioNormalizer.isValidNormalizedWavFile(wavFile)
            }

            if (!forceResample && wavValid && saved != null && !hasVoiceChanged(candidate, saved)) {
                return SampleResult.UpToDate(
                    signature = saved,
                    wavFile = wavFile
                )
            }

            // Configure TTS to match the user's active voice, pitch, and speech rate
            val configureError = withContext(Dispatchers.Main) {
                runCatching {
                    if (activeVoice != null) {
                        tts.voice = activeVoice
                    } else {
                        tts.language = activeLocale
                    }
                    tts.setPitch(targetPitch)
                    tts.setSpeechRate(targetRate)
                }.exceptionOrNull()
            }
            if (configureError != null) {
                return SampleResult.Failed(
                    reason = "Failed to configure active System TTS voice: ${configureError.message}",
                    cause = configureError
                )
            }

            val utteranceId = "$UTTERANCE_PREFIX${UUID.randomUUID()}"
            rawTempFile = withContext(Dispatchers.IO) {
                File(profileDir(appContext), "$RAW_TEMP_PREFIX${System.currentTimeMillis()}.wav")
            }

            val synthResult = synthesizeToFileSuspend(
                tts = tts,
                text = prompt.text,
                outputFile = rawTempFile,
                utteranceId = utteranceId,
                timeoutMs = synthesisTimeoutMs
            )
            if (!synthResult.success) {
                return SampleResult.Failed(
                    reason = synthResult.errorMessage ?: "System TTS synthesis failed"
                )
            }

            val validation = withContext(Dispatchers.IO) {
                WavAudioNormalizer.validateAndNormalizeFile(
                    inputFile = rawTempFile,
                    outputFile = wavFile
                )
            }
            if (!validation.valid) {
                return SampleResult.Failed(
                    reason = validation.errorReason ?: "Synthesized reference WAV failed validation"
                )
            }

            val finalSignature = candidate.copy(
                needsEmbeddingExtraction = true,
                sampledAtEpochMs = System.currentTimeMillis(),
                sampleRateHz = validation.sampleRateHz,
                durationMs = validation.durationMs,
                rmsEnergy = validation.rmsEnergy
            )
            withContext(Dispatchers.IO) {
                saveSignature(appContext, finalSignature)
            }

            return SampleResult.Sampled(
                signature = finalSignature,
                wavFile = wavFile,
                prompt = prompt,
                validation = validation
            )
        } catch (ce: CancellationException) {
            throw ce
        } catch (t: Throwable) {
            return SampleResult.Failed(
                reason = "Unexpected error during System TTS auto-sampling: ${t.message}",
                cause = t
            )
        } finally {
            withContext(NonCancellable + Dispatchers.IO) {
                runCatching { rawTempFile?.delete() }
            }
            val instance = tts
            if (instance != null) {
                withContext(NonCancellable + Dispatchers.Main.immediate) {
                    runCatching { instance.stop() }
                    runCatching { instance.shutdown() }
                }
            }
        }
    }

    private data class SynthesisOutcome(
        val success: Boolean,
        val errorMessage: String? = null
    )

    private suspend fun initTextToSpeech(
        context: Context,
        timeoutMs: Long
    ): Pair<TextToSpeech?, Int?> {
        var holder: TextToSpeech? = null
        val status: Int? = withTimeoutOrNull(timeoutMs) {
            withContext(Dispatchers.Main) {
                suspendCancellableCoroutine { cont ->
                    val created = TextToSpeech(context) { initStatus ->
                        if (cont.isActive) {
                            cont.resume(initStatus)
                        }
                    }
                    holder = created
                    cont.invokeOnCancellation {
                        runCatching { created.stop() }
                        runCatching { created.shutdown() }
                    }
                }
            }
        }
        return holder to status
    }

    private suspend fun synthesizeToFileSuspend(
        tts: TextToSpeech,
        text: String,
        outputFile: File,
        utteranceId: String,
        timeoutMs: Long
    ): SynthesisOutcome {
        val result = withTimeoutOrNull(timeoutMs) {
            suspendCancellableCoroutine<SynthesisOutcome> { cont ->
                tts.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
                    override fun onStart(id: String?) = Unit

                    override fun onDone(id: String?) {
                        if (id == utteranceId && cont.isActive) {
                            cont.resume(SynthesisOutcome(success = true))
                        }
                    }

                    @Deprecated("Deprecated in Java")
                    override fun onError(id: String?) {
                        if (id == utteranceId && cont.isActive) {
                            cont.resume(
                                SynthesisOutcome(
                                    success = false,
                                    errorMessage = "TTS synthesis reported an error"
                                )
                            )
                        }
                    }

                    override fun onError(id: String?, errorCode: Int) {
                        if (id == utteranceId && cont.isActive) {
                            cont.resume(
                                SynthesisOutcome(
                                    success = false,
                                    errorMessage = "TTS synthesis error (code=$errorCode)"
                                )
                            )
                        }
                    }

                    override fun onStop(id: String?, interrupted: Boolean) {
                        if (id == utteranceId && cont.isActive) {
                            cont.resume(
                                SynthesisOutcome(
                                    success = false,
                                    errorMessage = "TTS synthesis stopped (interrupted=$interrupted)"
                                )
                            )
                        }
                    }
                })

                val params = Bundle().apply {
                    putString(TextToSpeech.Engine.KEY_PARAM_UTTERANCE_ID, utteranceId)
                }
                val enqueueResult = runCatching {
                    tts.synthesizeToFile(text, params, outputFile, utteranceId)
                }.getOrElse { e ->
                    if (cont.isActive) {
                        cont.resume(
                            SynthesisOutcome(
                                success = false,
                                errorMessage = "synthesizeToFile threw: ${e.message}"
                            )
                        )
                    }
                    return@suspendCancellableCoroutine
                }

                if (enqueueResult != TextToSpeech.SUCCESS && cont.isActive) {
                    cont.resume(
                        SynthesisOutcome(
                            success = false,
                            errorMessage = "synthesizeToFile returned error code $enqueueResult"
                        )
                    )
                    return@suspendCancellableCoroutine
                }

                cont.invokeOnCancellation {
                    runCatching { tts.stop() }
                }
            }
        }
        return result ?: SynthesisOutcome(
            success = false,
            errorMessage = "Timed out waiting for TTS synthesis (${timeoutMs}ms)"
        )
    }
}
