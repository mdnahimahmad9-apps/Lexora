package com.lexora.app.voice.zonos

import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Low-latency 44,100 Hz mono 16-bit PCM streaming player backed by Android [AudioTrack]
 * in `MODE_STREAM`.
 *
 * Designed to pair directly with [ZonosNativeBridge.SynthesisCallback] with lock-free
 * immediate cancellation via [cancelImmediate] (`pause()` + `flush()` + `stop()`).
 */
class ZonosAudioStreamPlayer(
    private val sampleRateHz: Int = ZonosModelSpec.SAMPLE_RATE_HZ,
    private val usage: Int = AudioAttributes.USAGE_ASSISTANT,
    private val contentType: Int = AudioAttributes.CONTENT_TYPE_SPEECH
) : AutoCloseable {

    private val trackLock = Any()
    private val cancelled = AtomicBoolean(false)
    private val playing = AtomicBoolean(false)

    @Volatile
    private var audioTrack: AudioTrack? = null

    val isPlaying: Boolean
        get() = playing.get() && !cancelled.get()

    val isCancelled: Boolean
        get() = cancelled.get()

    /**
     * Allocates and starts the streaming [AudioTrack]. Safe to call before each utterance.
     */
    fun start(): Boolean = synchronized(trackLock) {
        cancelled.set(false)
        releaseTrackLocked()

        val minBufBytes = AudioTrack.getMinBufferSize(
            sampleRateHz,
            AudioFormat.CHANNEL_OUT_MONO,
            AudioFormat.ENCODING_PCM_16BIT
        )
        if (minBufBytes <= 0) {
            playing.set(false)
            return@synchronized false
        }

        // Target ~250 ms ring buffer (at least 2x platform minBuffer) to absorb mobile CPU jitter
        // while keeping first-audio latency snappy.
        val targetBytes = sampleRateHz * 2 / 4
        val bufferSizeBytes = maxOf(minBufBytes * 2, targetBytes)

        val attrs = AudioAttributes.Builder()
            .setUsage(usage)
            .setContentType(contentType)
            .build()

        val format = AudioFormat.Builder()
            .setSampleRate(sampleRateHz)
            .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
            .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
            .build()

        val track = runCatching {
            AudioTrack.Builder()
                .setAudioAttributes(attrs)
                .setAudioFormat(format)
                .setTransferMode(AudioTrack.MODE_STREAM)
                .setBufferSizeInBytes(bufferSizeBytes)
                .build()
        }.getOrNull() ?: run {
            playing.set(false)
            return@synchronized false
        }

        if (track.state != AudioTrack.STATE_INITIALIZED) {
            runCatching { track.release() }
            playing.set(false)
            return@synchronized false
        }

        audioTrack = track
        return@synchronized runCatching {
            track.play()
            playing.set(true)
            true
        }.getOrElse {
            releaseTrackLocked()
            false
        }
    }

    /**
     * Writes `[0, sampleCount)` signed 16-bit mono PCM samples into the active stream.
     *
     * Returns `false` immediately if cancelled or if the track is stopped/released so the
     * native synthesis callback can abort without wasting CPU cycles.
     */
    fun writeChunk(samples: ShortArray, sampleCount: Int = samples.size): Boolean {
        if (sampleCount <= 0) return !cancelled.get()
        if (cancelled.get()) return false

        val count = sampleCount.coerceAtMost(samples.size)
        val track = audioTrack ?: return false

        var offset = 0
        while (offset < count && !cancelled.get()) {
            val written = try {
                track.write(samples, offset, count - offset, AudioTrack.WRITE_BLOCKING)
            } catch (_: IllegalStateException) {
                return false
            }
            if (written < 0) {
                return false
            }
            if (written == 0) {
                // Track paused/flushed concurrently.
                if (cancelled.get()) return false
                Thread.yield()
            } else {
                offset += written
            }
        }
        return !cancelled.get()
    }

    /**
     * Creates a [ZonosNativeBridge.SynthesisCallback] bound to this player.
     */
    fun asSynthesisCallback(): ZonosNativeBridge.SynthesisCallback =
        ZonosNativeBridge.SynthesisCallback { samples, sampleCount ->
            writeChunk(samples, sampleCount)
        }

    /**
     * Flushes end-of-stream playback cleanly so the tail of the utterance plays out completely.
     */
    fun finishAndStop() {
        val track = synchronized(trackLock) { audioTrack } ?: return
        if (!cancelled.get()) {
            runCatching { track.stop() }
        }
        playing.set(false)
    }

    /**
     * Immediately halts playback and discards buffered audio.
     * Calling `pause()` + `flush()` unblocks any pending `AudioTrack.write` right away.
     */
    fun cancelImmediate() {
        cancelled.set(true)
        playing.set(false)
        val track = audioTrack ?: return
        runCatching { track.pause() }
        runCatching { track.flush() }
        runCatching { track.stop() }
    }

    /**
     * Cancels playback if active and releases native Android audio resources.
     */
    fun release() = synchronized(trackLock) {
        cancelled.set(true)
        releaseTrackLocked()
    }

    override fun close() = release()

    private fun releaseTrackLocked() {
        playing.set(false)
        val track = audioTrack ?: return
        audioTrack = null
        runCatching { track.pause() }
        runCatching { track.flush() }
        runCatching { track.stop() }
        runCatching { track.release() }
    }
}
