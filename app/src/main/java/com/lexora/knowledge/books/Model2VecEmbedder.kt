package com.lexora.knowledge.books

import android.content.Context
import java.io.File
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.channels.FileChannel

/**
 * Ultra-fast static embedding engine (Model2Vec style): tokenize -> lookup
 * quantised token vectors from a memory-mapped table -> mean pool -> L2
 * normalise. No transformer inference, near-zero RAM overhead.
 *
 * The table file (`model2vec.bin`) is optional and must be placed in the app's
 * files directory by the user (kept out of the APK to respect size). Format:
 *   uint32 vocabSize, uint32 dim, then vocabSize*dim float32 weights (little-endian).
 * Token ids come from [WordPieceTokenizer] (multilingual BERT vocab).
 * When the file is absent, [ready] is false and callers fall back to the neural
 * embedder.
 */
object Model2VecEmbedder {

    const val DIM = 256

    @Volatile
    private var buffer: ByteBuffer? = null
    @Volatile
    private var vocabSize: Int = 0
    @Volatile
    private var dim: Int = 0
    @Volatile
    var ready: Boolean = false
        private set

    private var tokenizer: WordPieceTokenizer? = null

    fun tableFile(context: Context): File = File(context.filesDir, "models/model2vec.bin")

    fun initialize(context: Context): Boolean {
        val file = tableFile(context)
        if (!file.exists() || file.length() < 8) {
            ready = false
            return false
        }
        return try {
            val raf = RandomAccessFile(file, "r")
            val ch = raf.channel
            val bb = ch.map(FileChannel.MapMode.READ_ONLY, 0, file.length()).order(ByteOrder.LITTLE_ENDIAN)
            val vs = bb.int
            val d = bb.int
            if (vs <= 0 || d <= 0 || file.length() < 8L + vs.toLong() * d * 4L) {
                raf.close()
                ready = false
                return false
            }
            vocabSize = vs
            dim = d
            buffer = bb
            // Reuse the bundled multilingual vocab for token -> id mapping.
            val vf = File(context.filesDir, "models/vocab.txt")
            if (vf.exists()) tokenizer = WordPieceTokenizer.fromText(vf.readText())
            ready = true
            true
        } catch (_: Throwable) {
            ready = false
            false
        }
    }

    fun release() {
        buffer = null
        ready = false
    }

    fun embed(text: String): FloatArray? {
        val buf = buffer ?: return null
        val tok = tokenizer ?: return null
        if (!ready) return null
        val enc = tok.encode(text)
        val ids = enc.ids
        if (ids.isEmpty()) return null
        val out = FloatArray(dim)
        var count = 0
        for (id in ids) {
            val idx = id.toInt()
            if (idx < 0 || idx >= vocabSize) continue
            val base = 8 + idx * dim * 4
            for (j in 0 until dim) {
                out[j] += buf.getFloat(base + j * 4)
            }
            count++
        }
        if (count == 0) return null
        for (j in 0 until dim) out[j] /= count.toFloat()
        // L2 normalise
        var norm = 0f
        for (j in 0 until dim) norm += out[j] * out[j]
        norm = kotlin.math.sqrt(norm)
        if (norm > 0f) for (j in 0 until dim) out[j] /= norm
        return out
    }
}