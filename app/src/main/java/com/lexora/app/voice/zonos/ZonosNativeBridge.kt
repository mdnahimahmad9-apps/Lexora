package com.lexora.app.voice.zonos

import java.io.File
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference

/**
 * Kotlin JNI bridge to the native C++/ggml Zyphra ZONOS3-Mini runtime (`libzonos_jni.so`).
 *
 * Safe to reference in JVM unit tests and on non-arm64 hosts: library loading is lazy and
 * never throws `UnsatisfiedLinkError` at class initialization time.
 */
object ZonosNativeBridge {

    enum class EngineState {
        UNLOADED,
        LOADING,
        READY,
        SYNTHESIZING,
        ERROR
    }

    /**
     * Streaming PCM callback invoked from native code on the synthesizing thread.
     *
     * Audio format: 44,100 Hz, mono, signed 16-bit little-endian PCM.
     * Return `true` to continue synthesis, or `false` to cancel immediately.
     */
    fun interface SynthesisCallback {
        fun onPcmChunk(samples: ShortArray, sampleCount: Int): Boolean
    }

    const val NATIVE_LIB_NAME = "zonos_jni"
    const val EXPECTED_SPEAKER_EMBEDDING_BYTES: Long =
        ZonosModelSpec.SPEAKER_EMBEDDING_DIM.toLong() * 4L

    private val loadAttempted = AtomicBoolean(false)
    private val loadSucceeded = AtomicBoolean(false)
    private val loadFailureReason = AtomicReference("")
    private val engineState = AtomicReference(EngineState.UNLOADED)
    private val lastKotlinError = AtomicReference("")

    /** True once `libzonos_jni.so` has been loaded into the current process. */
    val isNativeLibraryLoaded: Boolean
        get() = loadSucceeded.get()

    /** Diagnostic reason if `libzonos_jni.so` failed to load (empty when loaded or not yet tried). */
    val loadError: String
        get() = loadFailureReason.get()

    /** Current lifecycle state of the native ZONOS3-Mini bridge. */
    val state: EngineState
        get() = engineState.get()

    /**
     * Computes a conservative mobile CPU thread count balancing latency and thermal throttling.
     */
    fun defaultThreadCount(availableProcessors: Int = Runtime.getRuntime().availableProcessors()): Int {
        if (availableProcessors <= 2) return availableProcessors.coerceAtLeast(1)
        return when {
            availableProcessors >= 8 -> 4
            availableProcessors >= 6 -> 4
            else -> (availableProcessors - 1).coerceAtLeast(2)
        }
    }

    /**
     * Validates that a speaker embedding file exists and has the exact 192 × float32 byte length.
     */
    fun isValidSpeakerEmbeddingFile(file: File?): Boolean =
        file != null && file.exists() && file.isFile && file.length() == EXPECTED_SPEAKER_EMBEDDING_BYTES

    /**
     * Lazily attempts to load `libzonos_jni.so`. Safe to invoke repeatedly or on JVM tests.
     */
    @Synchronized
    fun ensureLibraryLoaded(): Boolean {
        if (loadAttempted.get()) return loadSucceeded.get()
        loadAttempted.set(true)
        return try {
            System.loadLibrary(NATIVE_LIB_NAME)
            loadSucceeded.set(true)
            loadFailureReason.set("")
            true
        } catch (t: Throwable) {
            loadSucceeded.set(false)
            val msg = t.message ?: t.javaClass.simpleName
            loadFailureReason.set("Failed to load lib$NATIVE_LIB_NAME.so: $msg")
            lastKotlinError.set(loadFailureReason.get())
            engineState.set(EngineState.ERROR)
            false
        }
    }

    /**
     * Loads `spk-encoder.gguf` (~45 MB MECT-B2), extracts the 192-float speaker embedding from
     * [wavPath], writes it atomically to [outEmbPath], and immediately frees the encoder from RAM.
     */
    fun extractSpeakerEmbedding(
        wavPath: String,
        spkEncoderPath: String,
        outEmbPath: String
    ): Boolean {
        if (wavPath.isBlank() || spkEncoderPath.isBlank() || outEmbPath.isBlank()) {
            lastKotlinError.set("extractSpeakerEmbedding: empty path argument")
            return false
        }
        if (!ensureLibraryLoaded()) return false
        return try {
            val ok = nativeExtractSpeakerEmbedding(wavPath, spkEncoderPath, outEmbPath)
            if (!ok) {
                lastKotlinError.set(safeNativeLastError())
            } else {
                lastKotlinError.set("")
            }
            ok
        } catch (t: Throwable) {
            lastKotlinError.set("extractSpeakerEmbedding failed: ${t.message ?: t.javaClass.simpleName}")
            false
        }
    }

    /**
     * Thread-safely loads `backbone-ptq.gguf` (~663 MB) and `zac-keep2.gguf` (~450 MB).
     */
    fun initEngine(
        backbonePath: String,
        zacDecoderPath: String,
        numThreads: Int = defaultThreadCount()
    ): Boolean {
        if (backbonePath.isBlank() || zacDecoderPath.isBlank()) {
            lastKotlinError.set("initEngine: empty model path argument")
            engineState.set(EngineState.ERROR)
            return false
        }
        if (!ensureLibraryLoaded()) return false

        engineState.set(EngineState.LOADING)
        return try {
            val ok = nativeInitEngine(backbonePath, zacDecoderPath, numThreads.coerceIn(1, 8))
            if (ok) {
                lastKotlinError.set("")
                engineState.set(EngineState.READY)
            } else {
                lastKotlinError.set(safeNativeLastError())
                engineState.set(EngineState.ERROR)
            }
            ok
        } catch (t: Throwable) {
            lastKotlinError.set("initEngine failed: ${t.message ?: t.javaClass.simpleName}")
            engineState.set(EngineState.ERROR)
            false
        }
    }

    /**
     * Cancels any active synthesis and releases both backbone and ZAC decoder weights from RAM.
     */
    fun releaseEngine() {
        if (!loadSucceeded.get()) {
            engineState.set(EngineState.UNLOADED)
            return
        }
        try {
            nativeReleaseEngine()
        } catch (_: Throwable) {
            // Best-effort native cleanup.
        } finally {
            engineState.set(EngineState.UNLOADED)
        }
    }

    /**
     * Returns true when both native models are loaded and ready for inference.
     */
    fun isEngineReady(): Boolean {
        if (!loadSucceeded.get()) return false
        return try {
            nativeIsEngineReady()
        } catch (_: Throwable) {
            false
        }
    }

    /**
     * Streams a single already-normalized text segment through SuperBPE-8192 tokenization,
     * 15 Hz codebook generation, and causal ZAC-1 iSTFT decoding directly to 44.1 kHz mono PCM16.
     */
    fun synthesizeStreaming(
        normalizedText: String,
        speakerEmbPath: String,
        speedScale: Float = 1.0f,
        listener: SynthesisCallback
    ): Boolean {
        val text = normalizedText.trim()
        if (text.isEmpty()) {
            lastKotlinError.set("synthesizeStreaming: text is empty")
            return false
        }
        if (!ensureLibraryLoaded()) return false
        if (!isEngineReady()) {
            lastKotlinError.set("synthesizeStreaming: engine is not initialized")
            return false
        }

        val safeSpeed = if (speedScale.isFinite()) speedScale.coerceIn(0.6f, 1.8f) else 1.0f
        engineState.set(EngineState.SYNTHESIZING)
        return try {
            val ok = nativeSynthesizeStreaming(text, speakerEmbPath, safeSpeed, listener)
            if (!ok) {
                lastKotlinError.set(safeNativeLastError())
            } else {
                lastKotlinError.set("")
            }
            ok
        } catch (t: Throwable) {
            lastKotlinError.set("synthesizeStreaming failed: ${t.message ?: t.javaClass.simpleName}")
            false
        } finally {
            engineState.set(if (isEngineReady()) EngineState.READY else EngineState.UNLOADED)
        }
    }

    /**
     * Splits long normalized text with [ZonosSentenceChunker] and streams chunks back-to-back
     * through [synthesizeStreaming]. Stops immediately if any chunk fails or is cancelled.
     */
    fun synthesizeChunkedStreaming(
        normalizedText: String,
        speakerEmbPath: String,
        speedScale: Float = 1.0f,
        maxChunkChars: Int = ZonosSentenceChunker.DEFAULT_MAX_CHUNK_CHARS,
        listener: SynthesisCallback
    ): Boolean {
        val chunks = ZonosSentenceChunker.chunk(normalizedText, maxChunkChars)
        if (chunks.isEmpty()) {
            lastKotlinError.set("synthesizeChunkedStreaming: no speakable chunks")
            return false
        }
        for (chunk in chunks) {
            if (!synthesizeStreaming(chunk, speakerEmbPath, speedScale, listener)) {
                return false
            }
        }
        return true
    }

    /**
     * Lock-free immediate cancellation signal checked inside every generation step and decode frame.
     */
    fun requestCancel() {
        if (!loadSucceeded.get()) return
        try {
            nativeRequestCancel()
        } catch (_: Throwable) {
            // Safe no-op if native library is unavailable.
        }
    }

    /**
     * Returns the most recent native or bridge error message for diagnostics.
     */
    fun getLastError(): String {
        val ktErr = lastKotlinError.get()
        if (ktErr.isNotBlank()) return ktErr
        return safeNativeLastError()
    }

    private fun safeNativeLastError(): String {
        if (!loadSucceeded.get()) return loadFailureReason.get()
        return try {
            nativeGetLastError().orEmpty()
        } catch (_: Throwable) {
            ""
        }
    }

    // Native JNI entry points implemented in app/src/main/cpp/zonos_jni.cpp
    private external fun nativeExtractSpeakerEmbedding(
        wavPath: String,
        spkEncoderPath: String,
        outEmbPath: String
    ): Boolean

    private external fun nativeInitEngine(
        backbonePath: String,
        zacDecoderPath: String,
        numThreads: Int
    ): Boolean

    private external fun nativeReleaseEngine()
    private external fun nativeIsEngineReady(): Boolean
    private external fun nativeRequestCancel()
    private external fun nativeGetLastError(): String

    private external fun nativeSynthesizeStreaming(
        normalizedText: String,
        speakerEmbPath: String,
        speedScale: Float,
        callback: SynthesisCallback
    ): Boolean
}
