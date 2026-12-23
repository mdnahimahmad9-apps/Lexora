package com.lexora.knowledge.books

import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File

/**
 * On-device neural sentence embeddings for book search.
 *
 * Model: `paraphrase-multilingual-MiniLM-L12-v2` (int8 ONNX, 118 MB) — one
 * shared vector space for Bangla, Arabic, English and 100+ more languages, so
 * "রাজধানী" and "capital city" land close together even when no word matches.
 * Inference runs on the ONNX Runtime that Sherpa-ONNX already ships.
 *
 * The model is loaded once, in the background. Until it is ready — or if the
 * runtime refuses it — [ready] stays false and search falls back to the lexical
 * (FTS5/bm25), native Zstd phrase and hashed-vector rankers.
 */
object NeuralEmbedder {

    /** Hidden size of the bundled MiniLM model. */
    const val DIM = 384

    private const val ASSET_DIR = "embed"
    private const val MODEL_ASSET = "embed/model_quantized.onnx"
    private const val VOCAB_ASSET = "embed/vocab.txt"
    private const val MODEL_MIN_BYTES = 100_000_000L
    private const val MAX_TOKENS = 384

    private val lock = Any()

    @Volatile
    private var handle = 0L

    @Volatile
    private var tokenizer: WordPieceTokenizer? = null

    @Volatile
    var ready: Boolean = false
        private set

    @Volatile
    var dim: Int = DIM
        private set

    @Volatile
    var lastError: String? = null
        private set

    /** True when the app has started at least one load attempt. */
    @Volatile
    var started: Boolean = false
        private set

    fun isAvailable(): Boolean = ready && handle != 0L

    fun backendName(): String = if (ready) "neural-minilm" else "hashed-fallback"

    /**
     * Copies the assets once and creates the ONNX session. Safe to call from
     * any thread; repeat calls return the cached result.
     */
    suspend fun initialize(context: Context, threads: Int = 2): Boolean =
        withContext(Dispatchers.IO) {
            if (ready) return@withContext true
            synchronized(lock) {
                if (ready) return@withContext true
                started = true
                runCatching { load(context.applicationContext, threads) }
                    .onFailure { lastError = it.message ?: it.javaClass.simpleName }
                    .isSuccess
            }
        }

    private fun load(context: Context, threads: Int): Boolean {
        if (!OrtBridge.isAvailable) {
            lastError = "liblexora_core.so is not loaded"
            return false
        }
        val dir = File(context.filesDir, ASSET_DIR).apply { mkdirs() }
        val model = copyAsset(context, MODEL_ASSET, File(dir, "model_quantized.onnx"), MODEL_MIN_BYTES)
            ?: return false
        val vocabFile = copyAsset(context, VOCAB_ASSET, File(dir, "vocab.txt"), 100_000L)
            ?: return false

        val tokenizer = tokenizer ?: WordPieceTokenizer.fromText(vocabFile.readText()).also {
            tokenizer = it
        }
        val newHandle = OrtBridge.createSession(model.absolutePath, threads.coerceIn(1, 4))
        if (newHandle == 0L) {
            lastError = "ONNX session could not open the model"
            return false
        }
        handle = newHandle
        val hidden = OrtBridge.hiddenSize(newHandle)
        dim = if (hidden in 64..1024) hidden else DIM
        // Warm the runtime once so the first real query is not slow.
        embed("warm up")
        ready = true
        lastError = null
        return true
    }

    private fun copyAsset(context: Context, asset: String, target: File, minBytes: Long): File? {
        val expected = runCatching { context.assets.openFd(asset).use { it.length } }.getOrDefault(-1L)
        if (target.exists() && target.length() >= minBytes &&
            (expected <= 0L || target.length() == expected)
        ) {
            return target
        }
        val tmp = File(target.parentFile, target.name + ".tmp")
        return runCatching {
            context.assets.open(asset).use { input ->
                tmp.outputStream().use { out -> input.copyTo(out, 128 * 1024) }
            }
            if (tmp.length() < minBytes) throw IllegalStateException("$asset is truncated")
            if (target.exists()) target.delete()
            if (!tmp.renameTo(target)) {
                tmp.copyTo(target, overwrite = true)
                tmp.delete()
            }
            target
        }.onFailure { lastError = "asset $asset: ${it.message}" }.getOrNull()
    }

    /**
     * Neural sentence vector (mean-pooled, L2-normalised) or null when the
     * model is not ready. Never throws.
     */
    fun embed(text: String): FloatArray? {
        if (!ready) return null
        val tok = tokenizer ?: return null
        if (text.isBlank()) return null
        val tokens = tok.encode(text, MAX_TOKENS)
        return OrtBridge.embed(handle, tokens.ids, tokens.mask, tokens.types)
    }

    fun release() {
        synchronized(lock) {
            if (handle != 0L) OrtBridge.release(handle)
            handle = 0L
            ready = false
        }
    }
}
