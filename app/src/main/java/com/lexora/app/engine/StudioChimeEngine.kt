package com.lexora.app.engine

import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import android.os.Handler
import android.os.Looper
import com.lexora.app.data.LexoraPrefs
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.sin

enum class ChimeStyle {
    OFF,
    CRYSTAL_AURORA,
    SOFT_MARIMBA,
    LUXURY_BELL,
    ZEN_DROP,
    QUANTUM_PULSE,
    SONIC_HALO,
    HYPER_CHIME,
    AERO_PING,
    CYBER_SPARK,
    VELVET_GONG
}

data class ChimePayload(
    val pcm: ShortArray,
    val sampleRate: Int,
    val gain: Float
)

object StudioChimeEngine {

    private const val SAMPLE_RATE = 48000
    private val pcmCache = ConcurrentHashMap<ChimeStyle, ShortArray>()
    private val mainHandler = Handler(Looper.getMainLooper())

    fun warmupCache() {
        Thread({
            ChimeStyle.entries.forEach { style ->
                if (style != ChimeStyle.OFF && !pcmCache.containsKey(style)) {
                    pcmCache[style] = generateUnitPcm(style)
                }
            }
        }, "LexoraChimeWarmup").start()
    }

    fun resolveChimeForCategory(prefs: LexoraPrefs, categoryTag: String): ChimeStyle {
        if (prefs.chimeStyle == ChimeStyle.OFF) return ChimeStyle.OFF
        if (!prefs.categoryChimesEnabled) return prefs.chimeStyle
        return when (categoryTag) {
            "FINANCE" -> ChimeStyle.LUXURY_BELL
            "VIP", "SPOTLIGHT" -> ChimeStyle.HYPER_CHIME
            "DELIVERY_RIDE", "MEETING" -> ChimeStyle.AERO_PING
            "URGENT", "SECURITY", "SCAM_RISK" -> ChimeStyle.CYBER_SPARK
            else -> prefs.chimeStyle
        }
    }

    fun getChimePayload(style: ChimeStyle, prefs: LexoraPrefs): ChimePayload? {
        if (style == ChimeStyle.OFF) return null
        val unitPcm = pcmCache.getOrPut(style) { generateUnitPcm(style) }
        if (unitPcm.isEmpty()) return null
        val gainScale = if (prefs.whisperNightMode) {
            0.35f
        } else {
            (prefs.independentVolumePct.coerceIn(10, 120) / 100.0f)
        }
        return ChimePayload(unitPcm, SAMPLE_RATE, gainScale)
    }

    fun playChime(style: ChimeStyle, prefs: LexoraPrefs): Long {
        if (style == ChimeStyle.OFF) return 0L
        val usage = when {
            prefs.linkVolumeToAlarm || prefs.useAlarmChannelInSilent || prefs.audioOutputChannel == AudioOutputChannel.ALARM ->
                AudioAttributes.USAGE_ALARM
            prefs.audioOutputChannel == AudioOutputChannel.LEXORA_DEDICATED ->
                AudioAttributes.USAGE_ASSISTANCE_ACCESSIBILITY
            prefs.audioOutputChannel == AudioOutputChannel.NOTIFICATION ->
                AudioAttributes.USAGE_NOTIFICATION
            else -> AudioAttributes.USAGE_MEDIA
        }
        val gainScale = if (prefs.whisperNightMode) {
            0.35
        } else {
            (prefs.independentVolumePct.coerceIn(10, 120) / 100.0)
        }
        return playInternal(style, usage, gainScale)
    }

    fun playChime(style: ChimeStyle, useAlarmStream: Boolean = false): Long {
        if (style == ChimeStyle.OFF) return 0L
        val usage = if (useAlarmStream) AudioAttributes.USAGE_ALARM else AudioAttributes.USAGE_MEDIA
        return playInternal(style, usage, 1.0)
    }

    private fun playInternal(style: ChimeStyle, usage: Int, gainScale: Double): Long {
        val unitPcm = pcmCache.getOrPut(style) { generateUnitPcm(style) }
        if (unitPcm.isEmpty()) return 0L
        val durationMs = (unitPcm.size * 1000L) / SAMPLE_RATE

        Thread({
            var track: AudioTrack? = null
            try {
                val scaled = if (kotlin.math.abs(gainScale - 1.0) < 0.02) {
                    unitPcm
                } else {
                    ShortArray(unitPcm.size) { i ->
                        (unitPcm[i] * gainScale).toInt()
                            .coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt())
                            .toShort()
                    }
                }

                track = AudioTrack.Builder()
                    .setAudioAttributes(
                        AudioAttributes.Builder()
                            .setUsage(usage)
                            .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                            .build()
                    )
                    .setAudioFormat(
                        AudioFormat.Builder()
                            .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                            .setSampleRate(SAMPLE_RATE)
                            .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                            .build()
                    )
                    .setBufferSizeInBytes(scaled.size * 2)
                    .setTransferMode(AudioTrack.MODE_STATIC)
                    .build()

                val doneLatch = CountDownLatch(1)
                track.setNotificationMarkerPosition(scaled.size)
                track.setPlaybackPositionUpdateListener(
                    object : AudioTrack.OnPlaybackPositionUpdateListener {
                        override fun onMarkerReached(t: AudioTrack?) {
                            doneLatch.countDown()
                        }
                        override fun onPeriodicNotification(t: AudioTrack?) {}
                    },
                    mainHandler
                )

                track.write(scaled, 0, scaled.size)
                track.play()
                doneLatch.await(durationMs + 150L, TimeUnit.MILLISECONDS)
            } catch (_: Throwable) {
            } finally {
                runCatching {
                    track?.stop()
                    track?.release()
                }
            }
        }, "LexoraChimePlay").start()

        return durationMs
    }

    private fun generateUnitPcm(style: ChimeStyle): ShortArray = when (style) {
        ChimeStyle.CRYSTAL_AURORA -> synthesizeChord(doubleArrayOf(880.0, 1108.73, 1318.51), 280, 0.30)
        ChimeStyle.SOFT_MARIMBA -> synthesizeSequence(doubleArrayOf(587.33, 880.0), 115, 0.34)
        ChimeStyle.LUXURY_BELL -> synthesizeChord(doubleArrayOf(1046.50, 1567.98, 2093.0), 320, 0.28)
        ChimeStyle.ZEN_DROP -> synthesizeDrop(620.0, 1180.0, 220, 0.32)
        ChimeStyle.QUANTUM_PULSE -> synthesizeChord(doubleArrayOf(528.0, 792.0, 1056.0), 270, 0.31)
        ChimeStyle.SONIC_HALO -> synthesizeSequence(doubleArrayOf(659.25, 987.77, 1318.51), 90, 0.30)
        ChimeStyle.HYPER_CHIME -> synthesizeSequence(doubleArrayOf(880.0, 1318.51, 1760.0), 80, 0.33)
        ChimeStyle.AERO_PING -> synthesizeDrop(740.0, 1480.0, 180, 0.32)
        ChimeStyle.CYBER_SPARK -> synthesizeSequence(doubleArrayOf(1046.5, 1396.9, 1046.5), 75, 0.34)
        ChimeStyle.VELVET_GONG -> synthesizeChord(doubleArrayOf(392.0, 587.33, 783.99), 380, 0.29)
        ChimeStyle.OFF -> ShortArray(0)
    }

    private fun smoothEnvelope(i: Int, total: Int, attackSamples: Int, releaseSamples: Int): Double {
        val atk = if (i < attackSamples) 0.5 * (1.0 - cos(PI * i / attackSamples)) else 1.0
        val relStart = (total - releaseSamples).coerceAtLeast(attackSamples)
        val rel = if (i >= relStart && releaseSamples > 0) {
            0.5 * (1.0 + cos(PI * (i - relStart) / releaseSamples))
        } else {
            1.0
        }
        return atk * rel
    }

    private fun synthesizeChord(freqs: DoubleArray, durationMs: Int, gain: Double): ShortArray {
        val total = (SAMPLE_RATE * durationMs) / 1000
        val buf = ShortArray(total)
        val attack = (SAMPLE_RATE * 0.012).toInt().coerceAtLeast(1)
        val release = (SAMPLE_RATE * 0.040).toInt().coerceAtLeast(1)
        for (i in 0 until total) {
            val t = i.toDouble() / SAMPLE_RATE
            val decay = exp(-5.0 * t / (durationMs / 1000.0))
            val env = smoothEnvelope(i, total, attack, release) * decay
            var sum = 0.0
            for (idx in freqs.indices) {
                val stagger = idx * 0.026
                if (t >= stagger) {
                    sum += sin(2.0 * PI * freqs[idx] * (t - stagger)) / freqs.size
                }
            }
            buf[i] = (sum * env * gain * Short.MAX_VALUE)
                .toInt()
                .coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt())
                .toShort()
        }
        return buf
    }

    private fun synthesizeSequence(notes: DoubleArray, noteMs: Int, gain: Double): ShortArray {
        val perNote = (SAMPLE_RATE * noteMs) / 1000
        val buf = ShortArray(perNote * notes.size)
        val attack = (SAMPLE_RATE * 0.008).toInt().coerceAtLeast(1)
        val release = (SAMPLE_RATE * 0.022).toInt().coerceAtLeast(1)
        for (nIdx in notes.indices) {
            val freq = notes[nIdx]
            for (i in 0 until perNote) {
                val t = i.toDouble() / SAMPLE_RATE
                val decay = exp(-6.5 * t / (noteMs / 1000.0))
                val env = smoothEnvelope(i, perNote, attack, release) * decay
                val wave = 0.78 * sin(2.0 * PI * freq * t) + 0.22 * sin(4.0 * PI * freq * t)
                buf[nIdx * perNote + i] = (wave * env * gain * Short.MAX_VALUE)
                    .toInt()
                    .coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt())
                    .toShort()
            }
        }
        return buf
    }

    private fun synthesizeDrop(startFreq: Double, endFreq: Double, durationMs: Int, gain: Double): ShortArray {
        val total = (SAMPLE_RATE * durationMs) / 1000
        val buf = ShortArray(total)
        val attack = (SAMPLE_RATE * 0.009).toInt().coerceAtLeast(1)
        val release = (SAMPLE_RATE * 0.030).toInt().coerceAtLeast(1)
        var phase = 0.0
        for (i in 0 until total) {
            val progress = i.toDouble() / total
            val freq = startFreq + (endFreq - startFreq) * progress * progress
            phase += 2.0 * PI * freq / SAMPLE_RATE
            val decay = exp(-4.8 * progress)
            val env = smoothEnvelope(i, total, attack, release) * decay
            buf[i] = (sin(phase) * env * gain * Short.MAX_VALUE)
                .toInt()
                .coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt())
                .toShort()
        }
        return buf
    }
}
