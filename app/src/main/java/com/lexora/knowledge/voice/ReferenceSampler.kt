package com.lexora.knowledge.voice

import java.io.File
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.abs
import kotlin.math.sqrt

data class VoiceFingerprint(
    val durationMs: Long,
    val pitchHz: Float,
    val brightness: Float,
    val rms: Float
)

/**
 * Zero-touch voice capture analysis.
 *
 * [LexoraVoiceEngine] writes a 5-7 second calibration sentence to
 * ref_system_voice.wav with TextToSpeech.synthesizeToFile(). This object reads
 * the 16-bit PCM WAV and measures the acoustic fingerprint of the selected
 * system voice: fundamental pitch (autocorrelation), spectral brightness
 * (zero-crossing based estimate) and loudness.
 */
object ReferenceSampler {

    const val CALIBRATION_SENTENCE =
        "The quick brown fox jumps over the lazy dog while the gentle breeze blows across the quiet valley. " +
            "আমি বাংলায় কথা বলি, وأنا أتكلم العربية أيضاً."

    fun analyzeWav(file: File): VoiceFingerprint? {
        if (!file.exists() || file.length() < 64) return null
        return runCatching {
            RandomAccessFile(file, "r").use { raf ->
                val bytes = ByteArray(raf.length().toInt())
                raf.readFully(bytes)
                if (bytes.size < 44) return null
                val buf = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
                if (bytes[0] != 'R'.code.toByte() || bytes[1] != 'I'.code.toByte() ||
                    bytes[8] != 'W'.code.toByte() || bytes[9] != 'A'.code.toByte()
                ) return null

                var pos = 12
                var sampleRate = 16000
                var channels = 1
                var bits = 16
                var dataOffset = -1
                var dataSize = 0
                while (pos + 8 <= bytes.size) {
                    val id = String(bytes, pos, 4, Charsets.US_ASCII)
                    var size = buf.getInt(pos + 4)
                    if (size < 0) size = bytes.size - pos - 8
                    val body = pos + 8
                    when (id) {
                        "fmt " -> {
                            channels = buf.getShort(body + 2).toInt().coerceAtLeast(1)
                            sampleRate = buf.getInt(body + 4)
                            bits = buf.getShort(body + 14).toInt()
                        }
                        "data" -> {
                            dataOffset = body
                            dataSize = size.coerceAtMost(bytes.size - body)
                            break
                        }
                    }
                    pos = body + size + (size and 1)
                }
                if (dataOffset < 0 || bits != 16) return null

                val frameCount = dataSize / (2 * channels)
                if (frameCount < sampleRate / 2) return null
                val mono = FloatArray(frameCount)
                var p = dataOffset
                for (i in 0 until frameCount) {
                    var sum = 0
                    for (ch in 0 until channels) {
                        sum += buf.getShort(p).toInt()
                        p += 2
                    }
                    mono[i] = (sum.toFloat() / channels) / 32768f
                }
                val durationMs = (frameCount.toLong() * 1000L) / sampleRate

                // Loudness
                var sq = 0.0
                for (v in mono) sq += v * v
                val rms = sqrt(sq / mono.size).toFloat()

                // Find voiced frame (highest short-time energy)
                val win = 1024
                var bestStart = 0
                var bestEnergy = -1.0
                var i = 0
                while (i + win <= mono.size) {
                    var e = 0.0
                    for (j in 0 until win) e += mono[i + j] * mono[i + j]
                    if (e > bestEnergy) {
                        bestEnergy = e
                        bestStart = i
                    }
                    i += win / 2
                }

                // Pitch estimate in 70-400 Hz through autocorrelation
                var minLag = sampleRate / 400
                var maxLag = sampleRate / 70
                if (maxLag > win - 2) maxLag = win - 2
                var bestLag = -1
                var bestCorr = 0.0
                val frame = FloatArray(win) { mono.getOrElse(bestStart + it) { 0f } }
                var mean = 0.0
                for (v in frame) mean += v
                mean /= win
                for (j in 0 until win) frame[j] = (frame[j] - mean).toFloat()
                var lag = minLag
                while (lag <= maxLag) {
                    var corr = 0.0
                    var normA = 0.0
                    var normB = 0.0
                    var j = 0
                    while (j + lag < win) {
                        corr += frame[j] * frame[j + lag]
                        normA += frame[j] * frame[j]
                        normB += frame[j + lag] * frame[j + lag]
                        j++
                    }
                    val denom = sqrt(normA * normB)
                    val c = if (denom > 1e-9) corr / denom else 0.0
                    if (c > bestCorr) {
                        bestCorr = c
                        bestLag = lag
                    }
                    lag++
                }
                val pitch = if (bestLag > 0 && bestCorr > 0.2) sampleRate.toFloat() / bestLag else 0f

                // Brightness: average zero crossings per second (voiced frame)
                var crossings = 0
                for (j in 1 until win) {
                    if ((frame[j - 1] >= 0) != (frame[j] >= 0)) crossings++
                }
                val brightness = crossings * sampleRate.toFloat() / win

                VoiceFingerprint(
                    durationMs = durationMs,
                    pitchHz = (pitch * 10).toInt() / 10f,
                    brightness = (brightness * 10).toInt() / 10f,
                    rms = (rms * 1000).toInt() / 1000f
                )
            }
        }.getOrNull()
    }
}
