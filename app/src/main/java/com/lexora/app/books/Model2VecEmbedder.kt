package com.lexora.app.books

import android.content.Context
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.channels.FileChannel
import java.text.Normalizer
import kotlin.math.sqrt

/**
 * Model2Vec static embedding engine (Apex-Edge Layer 2).
 *
 * tokenize -> look up one int8 vector per token from a memory-mapped table ->
 * mean pool -> L2 normalise. There is no transformer, no GPU and no per-query
 * allocation beyond the output vector, so a query costs under a millisecond and
 * the resident RAM stays near zero (the OS pages the table from disk).
 *
 * Table (`assets/models/model2vec.bin`, built by `tools/build_model2vec.py`
 * from `minishlab/potion-multilingual-128M`, 500353 tokens x 256 dims):
 *   char[4] "M2V1" | u32 rows | u32 dim | u32 quant | f32 scale[rows] | i8 weights
 *
 * Tokenizer (`assets/models/model2vec.tok`), a sorted hash index so the 500k
 * pieces never sit in the Java heap:
 *   char[4] "M2T1" | u32 count | u32 maxTokenBytes | u64 blobBytes |
 *   bytes blob | (u64 hash, u32 offset, u16 length, u32 row, f32 score)[count]
 *
 * Both files are copied from the APK once and then mapped read-only.
 */
object Model2VecEmbedder {

    /** Hidden size of the bundled static table. */
    const val DIM = 256

    private const val TABLE_ASSET = "models/model2vec.bin"
    private const val TOK_ASSET = "models/model2vec.tok"
    private const val TABLE_MIN_BYTES = 100_000_000L
    private const val TOK_MIN_BYTES = 10_000_000L
    private const val MAX_PIECE_CHARS = 24
    private const val UNK_PENALTY = -100f

    private val lock = Any()

    @Volatile private var table: ByteBuffer? = null
    @Volatile private var scaleOffset = 0
    @Volatile private var dataOffset = 0
    @Volatile private var rows = 0
    @Volatile private var dim = DIM

    @Volatile private var tokBuf: ByteBuffer? = null
    @Volatile private var tokCount = 0
    @Volatile private var tokBlobOffset = 0
    @Volatile private var tokIndexOffset = 0
    private const val TOK_ENTRY = 22

    @Volatile
    var ready: Boolean = false
        private set

    @Volatile
    var lastError: String? = null
        private set

    fun tableFile(context: Context): File =
        File(File(context.filesDir, "models"), "model2vec.bin")

    private fun tokFile(context: Context): File =
        File(File(context.filesDir, "models"), "model2vec.tok")

    /** Copies the assets once and maps both files. Safe to call repeatedly. */
    fun initialize(context: Context): Boolean {
        if (ready) return true
        synchronized(lock) {
            if (ready) return true
            val app = context.applicationContext
            val tableF = copyAsset(app, TABLE_ASSET, tableFile(app), TABLE_MIN_BYTES) ?: return false
            val tokF = copyAsset(app, TOK_ASSET, tokFile(app), TOK_MIN_BYTES) ?: return false
            return mapFiles(tableF, tokF)
        }
    }

    /** Maps an already-copied table + tokenizer pair. Used by [initialize] and by tests. */
    internal fun mapFiles(tableF: File, tokF: File): Boolean {
        synchronized(lock) {
            return try {
                val tb = map(tableF).order(ByteOrder.LITTLE_ENDIAN)
                require(tb.get(0) == 'M'.code.toByte() && tb.get(3) == '1'.code.toByte())
                val r = tb.getInt(4)
                val d = tb.getInt(8)
                val quant = tb.getInt(12)
                require(quant == 1 && r > 0 && d in 16..1024)
                require(tableF.length() >= 16L + r.toLong() * 4L + r.toLong() * d)

                val kb = map(tokF).order(ByteOrder.LITTLE_ENDIAN)
                require(kb.get(0) == 'M'.code.toByte() && kb.get(3) == '1'.code.toByte())
                val count = kb.getInt(4)
                val blobLen = kb.getLong(12)
                require(count > 0 && blobLen > 0 && tokF.length() >= 20L + blobLen)

                rows = r
                dim = d
                scaleOffset = 16
                dataOffset = 16 + r * 4
                table = tb
                tokCount = count
                tokBlobOffset = 20
                tokIndexOffset = 20 + blobLen.toInt()
                tokBuf = kb
                ready = true
                lastError = null
                true
            } catch (t: Throwable) {
                lastError = t.message ?: t.javaClass.simpleName
                ready = false
                false
            }
        }
    }

    private fun map(file: File): ByteBuffer {
        val raf = java.io.RandomAccessFile(file, "r")
        return raf.channel.map(FileChannel.MapMode.READ_ONLY, 0, file.length()).also {
            // The channel may be closed; a mapped buffer stays valid.
            runCatching { raf.close() }
        }
    }

    private fun copyAsset(context: Context, asset: String, target: File, minBytes: Long): File? {
        val expected = runCatching { context.assets.openFd(asset).use { it.length } }.getOrDefault(-1L)
        if (target.exists() && target.length() >= minBytes &&
            (expected <= 0L || target.length() == expected)
        ) {
            return target
        }
        target.parentFile?.mkdirs()
        val tmp = File(target.parentFile, target.name + ".tmp")
        return runCatching {
            context.assets.open(asset).use { input ->
                tmp.outputStream().use { out -> input.copyTo(out, 256 * 1024) }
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

    fun release() {
        synchronized(lock) {
            table = null
            tokBuf = null
            ready = false
        }
    }

    fun isAvailable(): Boolean = ready

    /** Mean-pooled, L2-normalised static vector, or null when the table is absent. */
    fun embed(text: String): FloatArray? {
        val tb = table ?: return null
        val kb = tokBuf ?: return null
        if (!ready || text.isBlank()) return null
        val ids = tokenize(kb, text)
        if (ids.isEmpty()) return null
        val d = dim
        val out = FloatArray(d)
        var used = 0
        for (row in ids) {
            if (row < 0 || row >= rows) continue
            val scale = tb.getFloat(scaleOffset + row * 4)
            val base = dataOffset + row * d
            for (j in 0 until d) {
                out[j] += tb.get(base + j).toFloat() * scale
            }
            used++
        }
        if (used == 0) return null
        var norm = 0f
        for (j in 0 until d) {
            out[j] /= used.toFloat()
            norm += out[j] * out[j]
        }
        norm = sqrt(norm)
        if (norm > 1e-6f) for (j in 0 until d) out[j] /= norm
        return out
    }

    // ---------------------------------------------------------------- tokenizer

    private val multiSpaceRegex = Regex("\\s+")

    /** SentencePiece-style unigram segmentation with a Viterbi search. */
    private fun tokenize(kb: ByteBuffer, raw: String): IntArray {
        var text = Normalizer.normalize(raw, Normalizer.Form.NFKC)
            .replace(multiSpaceRegex, " ")
            .trim()
        if (text.isEmpty()) return IntArray(0)
        if (text.length > 400) text = text.substring(0, 400)
        // Metaspace: every word start is marked with U+2581.
        val masked = "\u2581" + text.replace(" ", "\u2581")
        val n = masked.length
        val best = FloatArray(n + 1) { Float.NEGATIVE_INFINITY }
        val back = IntArray(n + 1) { -1 }
        val rowOf = IntArray(n + 1) { -1 }
        best[0] = 0f
        for (i in 1..n) {
            val limit = maxOf(0, i - MAX_PIECE_CHARS)
            var j = limit
            while (j < i) {
                if (best[j] != Float.NEGATIVE_INFINITY) {
                    val piece = masked.substring(j, i)
                    val hit = lookup(kb, piece)
                    val score = if (hit != null) hit.second else UNK_PENALTY - (i - j)
                    val total = best[j] + score
                    if (total > best[i]) {
                        best[i] = total
                        back[i] = j
                        rowOf[i] = hit?.first ?: -1
                    }
                }
                j++
            }
            // No candidate at all: hard unknown step so the search never stalls.
            if (back[i] == -1) {
                best[i] = best[i - 1] + UNK_PENALTY
                back[i] = i - 1
                rowOf[i] = -1
            }
        }
        val ids = ArrayList<Int>(n / 2 + 2)
        var pos = n
        while (pos > 0) {
            val prev = back[pos]
            if (prev < 0) break
            val row = rowOf[pos]
            if (row >= 0) ids.add(row)
            pos = prev
        }
        ids.reverse()
        return ids.toIntArray()
    }

    /** Returns (row, score) for an exact piece, or null. Binary search on FNV-1a hash. */
    private fun lookup(kb: ByteBuffer, piece: String): Pair<Int, Float>? {
        val bytes = piece.toByteArray(Charsets.UTF_8)
        if (bytes.size > 512) return null
        val h = fnv1a(bytes)
        var lo = 0
        var hi = tokCount - 1
        while (lo <= hi) {
            val mid = (lo + hi) ushr 1
            val base = tokIndexOffset + mid * TOK_ENTRY
            val midHash = kb.getLong(base)
            // Hashes are stored as unsigned 64-bit values, so compare unsigned.
            when {
                java.lang.Long.compareUnsigned(midHash, h) < 0 -> lo = mid + 1
                java.lang.Long.compareUnsigned(midHash, h) > 0 -> hi = mid - 1
                else -> {
                    val off = kb.getInt(base + 8)
                    val len = kb.getShort(base + 12).toInt() and 0xFFFF
                    if (len != bytes.size) return null
                    var match = true
                    for (k in 0 until len) {
                        if (kb.get(tokBlobOffset + off + k) != bytes[k]) {
                            match = false
                            break
                        }
                    }
                    if (!match) return null
                    val row = kb.getInt(base + 14)
                    val score = kb.getFloat(base + 18)
                    return row to score
                }
            }
        }
        return null
    }

    private fun fnv1a(data: ByteArray): Long {
        var h = -0x340d631b7bdddcdbL // 0xcbf29ce484222325
        for (b in data) {
            h = h xor (b.toLong() and 0xFF)
            h *= 0x100000001b3L
        }
        return h
    }
}
