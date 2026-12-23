package com.lexora.app.engine

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioManager
import android.os.PowerManager
import com.lexora.app.data.LexoraPrefs
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer
import java.util.Calendar
import java.util.concurrent.atomic.AtomicBoolean

object NativeAudioBridge {

    val isNativeAvailable: Boolean = runCatching {
        System.loadLibrary("lexora_oboe")
        true
    }.getOrDefault(false)

    private val isPumpingRms = AtomicBoolean(false)

    // Strong reference kept on singleton to guarantee native pointer validity
    private val telemetryByteBuffer: ByteBuffer = ByteBuffer
        .allocateDirect(9 * 4)
        .order(ByteOrder.nativeOrder())

    private val telemetryFloatBuffer: FloatBuffer = telemetryByteBuffer.asFloatBuffer()

    init {
        if (isNativeAvailable) {
            runCatching { nativeBindTelemetryBuffer(telemetryByteBuffer) }
        }
    }

    fun getHardwareOutputRate(context: Context): Int {
        val am = context.applicationContext.getSystemService(Context.AUDIO_SERVICE) as AudioManager
        val parsed = runCatching {
            am.getProperty(AudioManager.PROPERTY_OUTPUT_SAMPLE_RATE)?.toIntOrNull()
        }.getOrNull()
        return if (parsed != null && parsed in 8000..96000) parsed else 48000
    }

    fun playWithOboeDsp(
        context: Context,
        monoShorts: ShortArray,
        sampleRate: Int,
        usage: Int,
        prefs: LexoraPrefs,
        volumeMultiplier: Float,
        forceWhisper: Boolean,
        isHeadsetActive: Boolean,
        chimeShorts: ShortArray? = null,
        chimeSampleRate: Int = 48000,
        chimeGain: Float = 1.0f
    ): Boolean = streamSentenceWithOboeDsp(
        context = context,
        monoShorts = monoShorts,
        sampleRate = sampleRate,
        usage = usage,
        prefs = prefs,
        volumeMultiplier = volumeMultiplier,
        forceWhisper = forceWhisper,
        isHeadsetActive = isHeadsetActive,
        chimeShorts = chimeShorts,
        chimeSampleRate = chimeSampleRate,
        chimeGain = chimeGain,
        resetDspHistory = true,
        waitForDrain = true
    )

    fun streamSentenceWithOboeDsp(
        context: Context,
        monoShorts: ShortArray,
        sampleRate: Int,
        usage: Int,
        prefs: LexoraPrefs,
        volumeMultiplier: Float,
        forceWhisper: Boolean,
        isHeadsetActive: Boolean,
        chimeShorts: ShortArray? = null,
        chimeSampleRate: Int = 48000,
        chimeGain: Float = 1.0f,
        resetDspHistory: Boolean = true,
        waitForDrain: Boolean = true
    ): Boolean {
        if (!isNativeAvailable || monoShorts.isEmpty()) return false

        val usageCode = when (usage) {
            AudioAttributes.USAGE_ALARM -> 4
            AudioAttributes.USAGE_NOTIFICATION -> 5
            AudioAttributes.USAGE_ASSISTANCE_ACCESSIBILITY -> 11
            else -> 1
        }
        val volScale = (prefs.independentVolumePct.coerceIn(10, 300) / 100.0f) * volumeMultiplier
        val hr = Calendar.getInstance().get(Calendar.HOUR_OF_DAY)
        val nightSoft = prefs.nightSoftVolumeEnabled && (hr >= 23 || hr < 6)
        val whisper = forceWhisper || prefs.whisperNightMode
        val safeSpatialStereo = prefs.spatialStereoEnabled && isHeadsetActive
        val effectiveFadeIn = prefs.fadeInRampEnabled || isHeadsetActive
        val targetOutRate = getHardwareOutputRate(context)
        val pm = context.applicationContext.getSystemService(Context.POWER_SERVICE) as? PowerManager

        val pumpStartedHere = isPumpingRms.compareAndSet(false, true)
        val rmsThread = if (pumpStartedHere) {
            Thread({
                val bands = FloatArray(8)
                var lastTelemetryState: Boolean? = null
                while (isPumpingRms.get()) {
                    val shouldStream = pm?.isInteractive != false

                    if (shouldStream != lastTelemetryState) {
                        lastTelemetryState = shouldStream
                        runCatching { nativeSetTelemetryEnabled(shouldStream) }
                    }

                    if (shouldStream) {
                        val rms = telemetryFloatBuffer.get(0)
                        for (i in 0 until 8) {
                            bands[i] = telemetryFloatBuffer.get(1 + i)
                        }
                        LexoraStateHub.updateAudioAmplitude(rms)
                        LexoraStateHub.updateSpectrumBands(bands)
                        runCatching { Thread.sleep(16L) }
                    } else {
                        runCatching { Thread.sleep(60L) }
                    }
                }
                runCatching { nativeSetTelemetryEnabled(false) }
            }, "LexoraZeroCopySpectrum").apply {
                isDaemon = true
                start()
            }
        } else null

        var success = false
        return try {
            success = nativeStreamPcmChunk(
                pcmMonoShorts = monoShorts,
                sampleRate = sampleRate,
                targetOutputRate = targetOutRate,
                usageType = usageCode,
                volScale = volScale,
                preAmpDb = prefs.preAmpBoostDb,
                clarityPct = prefs.vocalClarityPct,
                eqMode = prefs.eqPreset.ordinal,
                ambientBoost = prefs.ambientClarityBoost,
                spatialStereo = safeSpatialStereo,
                whisperMode = whisper,
                deEsser = prefs.deEsserEnabled,
                fadeInRamp = effectiveFadeIn,
                nightSoft = nightSoft,
                chimeMonoShorts = chimeShorts,
                chimeSampleRate = chimeSampleRate,
                chimeGain = chimeGain,
                resetDspHistory = resetDspHistory,
                waitForDrain = waitForDrain
            )
            success
        } catch (_: Throwable) {
            false
        } finally {
            if (pumpStartedHere && waitForDrain) {
                isPumpingRms.set(false)
                runCatching { rmsThread?.join(60L) }
                if (!success) LexoraStateHub.clearSpectrum()
            }
        }
    }

    fun drainOboe(maxWaitMs: Long = 12_000L): Boolean {
        val ok = if (isNativeAvailable) {
            runCatching { nativeDrain(maxWaitMs) }.getOrDefault(false)
        } else true
        isPumpingRms.set(false)
        LexoraStateHub.clearSpectrum()
        return ok
    }

    fun stopNative() {
        isPumpingRms.set(false)
        if (isNativeAvailable) {
            runCatching { nativeStop() }
        }
        LexoraStateHub.clearSpectrum()
    }

    private external fun nativePlayPcm(
        pcmMonoShorts: ShortArray,
        sampleRate: Int,
        targetOutputRate: Int,
        usageType: Int,
        volScale: Float,
        preAmpDb: Int,
        clarityPct: Int,
        eqMode: Int,
        ambientBoost: Boolean,
        spatialStereo: Boolean,
        whisperMode: Boolean,
        deEsser: Boolean,
        fadeInRamp: Boolean,
        nightSoft: Boolean,
        chimeMonoShorts: ShortArray?,
        chimeSampleRate: Int,
        chimeGain: Float
    ): Boolean

    private external fun nativeStreamPcmChunk(
        pcmMonoShorts: ShortArray,
        sampleRate: Int,
        targetOutputRate: Int,
        usageType: Int,
        volScale: Float,
        preAmpDb: Int,
        clarityPct: Int,
        eqMode: Int,
        ambientBoost: Boolean,
        spatialStereo: Boolean,
        whisperMode: Boolean,
        deEsser: Boolean,
        fadeInRamp: Boolean,
        nightSoft: Boolean,
        chimeMonoShorts: ShortArray?,
        chimeSampleRate: Int,
        chimeGain: Float,
        resetDspHistory: Boolean,
        waitForDrain: Boolean
    ): Boolean

    private external fun nativeDrain(maxWaitMs: Long): Boolean
    private external fun nativeStop()
    private external fun nativeBindTelemetryBuffer(directBuf: ByteBuffer?)
    private external fun nativeSetTelemetryEnabled(enabled: Boolean)
    private external fun nativeGetLiveRms(): Float
    private external fun nativeGetLiveSpectrum(out8: FloatArray)
}
