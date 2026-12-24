package com.lexora.app.voice.zonos

import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import android.os.Process
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong

/**
 * Low-latency 44,100 Hz mono 16-bit PCM streaming player backed by Android [AudioTrack]
 * in `MODE_STREAM`.
 *
 * Uses a lock-free producer queue + dedicated audio-priority playback thread with a
 * ~1.2 s jitter pre-buffer so mobile CPU inference never blocks on `AudioTrack.write`
 * and `AudioTrack` does not underrun (stutter) between inference steps or sentence chunks.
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
    private val streamFinished = AtomicBoolean(false)
    private val bufferedSamples = AtomicLong(0L)
    private val queue = LinkedBlockingQueue<ShortArray>()
    private val prebufferLock = Object()

    @Volatile
    private var audioTrack: AudioTrack? = null

    @Volatile
    private var playbackThread: Thread? = null

    // Buffer up to 15 s (complete utterance for notifications/answers) before starting AudioTrack
    // so mobile CPU synthesis speed can NEVER cause mid-word underruns or stuttering.
    private val prebufferTargetSamples: Long = sampleRateHz * 15L

    val isPlaying: Boolean
        get() = playing.get() && !cancelled.get()

    val isCancelled: Boolean
        get() = cancelled.get()

    /**
     * Allocates the streaming [AudioTrack] and starts the decoupled playback thread.
     * Actual `track.play()` is deferred until [prebufferTargetSamples] are queued or
     * synthesis finishes (for short utterances), preventing initial buffer underruns.
     */
    fun start(): Boolean = synchronized(trackLock) {
        cancelled.set(false)
        streamFinished.set(false)
        bufferedSamples.set(0L)
        queue.clear()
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

        // Use a generous 2.0 s hardware ring buffer (at least 4x platform minBuffer)
        // so the audio thread can write ahead smoothly without underruns.
        val targetBytes = sampleRateHz * 2 * 2
        val bufferSizeBytes = maxOf(minBufBytes * 4, targetBytes)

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
        playing.set(true)

        val thread = Thread({
            runCatching { Process.setThreadPriority(Process.THREAD_PRIORITY_AUDIO) }
            playbackLoop(track)
        }, "ZonosAudioPlayback").apply {
            isDaemon = true
            start()
        }
        playbackThread = thread
        true
    }

    private fun playbackLoop(track: AudioTrack) {
        try {
            // Wait for pre-buffer threshold OR end-of-stream (for short phrases < 1.2 s).
            synchronized(prebufferLock) {
                while (!cancelled.get() &&
                    !streamFinished.get() &&
                    bufferedSamples.get() < prebufferTargetSamples
                ) {
                    try {
                        prebufferLock.wait(50L)
                    } catch (_: InterruptedException) {
                        if (cancelled.get()) return
                    }
                }
            }

            if (cancelled.get()) return

            // Start hardware playback only once we have buffered audio ready.
            if (bufferedSamples.get() > 0L || !streamFinished.get()) {
                val started = runCatching {
                    track.play()
                    true
                }.getOrDefault(false)
                if (!started) return
            }

            while (!cancelled.get()) {
                val chunk = try {
                    queue.take()
                } catch (_: InterruptedException) {
                    if (cancelled.get()) break
                    continue
                }
                if (chunk.isEmpty()) {
                    // End-of-stream sentinel.
                    break
                }
                var offset = 0
                val count = chunk.size
                while (offset < count && !cancelled.get()) {
                    val written = try {
                        track.write(chunk, offset, count - offset, AudioTrack.WRITE_BLOCKING)
                    } catch (_: IllegalStateException) {
                        return
                    }
                    if (written < 0) return
                    if (written == 0) {
                        if (cancelled.get()) return
                        Thread.yield()
                    } else {
                        offset += written
                    }
                }
            }

            if (!cancelled.get()) {
                runCatching { track.stop() }
            }
        } finally {
            playing.set(false)
        }
    }

    /**
     * Enqueues `[0, sampleCount)` signed 16-bit mono PCM samples for playback without
     * blocking the native inference thread.
     *
     * Returns `false` immediately if cancelled or if the track is stopped/released so the
     * native synthesis callback can abort without wasting CPU cycles.
     */
    fun writeChunk(samples: ShortArray, sampleCount: Int = samples.size): Boolean {
        if (sampleCount <= 0) return !cancelled.get()
        if (cancelled.get()) return false
        if (audioTrack == null) return false

        val count = sampleCount.coerceAtMost(samples.size)
        val copy = samples.copyOf(count)
        queue.offer(copy)
        val total = bufferedSamples.addAndGet(count.toLong())
        if (total >= prebufferTargetSamples) {
            synchronized(prebufferLock) { prebufferLock.notifyAll() }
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
     * Signals end-of-stream and waits for all buffered audio to finish playing cleanly.
     */
    fun finishAndStop() {
        streamFinished.set(true)
        synchronized(prebufferLock) { prebufferLock.notifyAll() }
        queue.offer(ShortArray(0))
        val thread = playbackThread
        if (thread != null && thread !== Thread.currentThread()) {
            runCatching { thread.join() }
        }
        playing.set(false)
    }

    /**
     * Immediately halts playback and discards buffered audio.
     * Calling `pause()` + `flush()` unblocks any pending `AudioTrack.write` right away.
     */
    fun cancelImmediate() {
        cancelled.set(true)
        streamFinished.set(true)
        playing.set(false)
        queue.clear()
        queue.offer(ShortArray(0))
        synchronized(prebufferLock) { prebufferLock.notifyAll() }
        val track = audioTrack
        if (track != null) {
            runCatching { track.pause() }
            runCatching { track.flush() }
            runCatching { track.stop() }
        }
        playbackThread?.interrupt()
    }

    /**
     * Cancels playback if active and releases native Android audio resources.
     */
    fun release() = synchronized(trackLock) {
        cancelled.set(true)
        streamFinished.set(true)
        queue.clear()
        queue.offer(ShortArray(0))
        synchronized(prebufferLock) { prebufferLock.notifyAll() }
        releaseTrackLocked()
    }

    override fun close() = release()

    private fun releaseTrackLocked() {
        playing.set(false)
        val thread = playbackThread
        playbackThread = null
        val track = audioTrack
        audioTrack = null
        if (track != null) {
            runCatching { track.pause() }
            runCatching { track.flush() }
            runCatching { track.stop() }
        }
        thread?.interrupt()
        if (thread != null && thread !== Thread.currentThread()) {
            runCatching { thread.join(500L) }
        }
        if (track != null) {
            runCatching { track.release() }
        }
    }
}
