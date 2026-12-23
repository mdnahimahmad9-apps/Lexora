package com.lexora.knowledge.books

/**
 * JNI bridge to the ONNX Runtime embedder (cpp/onnx_embed.cpp).
 *
 * The native code does not link a copy of ONNX Runtime. It loads the exact
 * `libonnxruntime.so` that the Sherpa-ONNX AAR already ships, so the app holds
 * one runtime only. Every call returns null/0 when the runtime or model is
 * missing, and the search then continues with the lexical and hashed rankers.
 */
object OrtBridge {

    private val loaded: Boolean by lazy {
        runCatching { System.loadLibrary("lexora_core") }.isSuccess
    }

    val isAvailable: Boolean get() = loaded

    /** Loads the model. Returns 0 when unavailable. */
    fun createSession(modelPath: String, threads: Int): Long {
        if (!loaded) return 0L
        return runCatching { nativeCreateSession(modelPath, threads) }.getOrDefault(0L)
    }

    fun hiddenSize(handle: Long): Int {
        if (!loaded || handle == 0L) return 0
        return runCatching { nativeHiddenSize(handle) }.getOrDefault(0)
    }

    /** Mean-pooled, L2-normalised sentence vector, or null on failure. */
    fun embed(handle: Long, ids: LongArray, mask: LongArray, types: LongArray): FloatArray? {
        if (!loaded || handle == 0L) return null
        return runCatching { nativeEmbed(handle, ids, mask, types) }.getOrNull()
    }

    fun release(handle: Long) {
        if (!loaded || handle == 0L) return
        runCatching { nativeRelease(handle) }
    }

    private external fun nativeCreateSession(modelPath: String, threads: Int): Long

    private external fun nativeHiddenSize(handle: Long): Int

    private external fun nativeEmbed(
        handle: Long,
        ids: LongArray,
        mask: LongArray,
        types: LongArray
    ): FloatArray?

    private external fun nativeRelease(handle: Long)
}
