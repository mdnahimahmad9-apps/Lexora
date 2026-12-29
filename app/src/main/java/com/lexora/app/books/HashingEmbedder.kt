package com.lexora.app.books

import kotlin.math.sqrt

/**
 * Lightweight local text embedding (feature hashing) used for semantic-ish
 * vector search with zero model files and zero extra RAM.
 *
 * Words plus character trigrams are hashed into [DIM] signed buckets and
 * L2-normalised. It captures paraphrase overlap (e.g. "রাজধানী" ↔ "ঢাকা" if
 * they co-occur around the same context words) and works for Bangla, Arabic
 * and English because it hashes Unicode code points, not Latin tokens.
 */
object HashingEmbedder {

    const val DIM = 192

    fun embed(text: String): FloatArray {
        val v = FloatArray(DIM)
        val tokens = tokenize(text)
        for (tok in tokens) {
            addFeature(v, tok, 1.0f)
            // Character trigrams for morphology (Bangla suffixes, Arabic roots).
            if (tok.length >= 3) {
                val n = 3
                for (i in 0..tok.length - n) {
                    addFeature(v, "#" + tok.substring(i, i + n), 0.35f)
                }
            }
        }
        var norm = 0f
        for (x in v) norm += x * x
        norm = sqrt(norm)
        if (norm > 1e-6f) {
            for (i in v.indices) v[i] /= norm
        }
        return v
    }

    fun tokenize(text: String): List<String> {
        val out = ArrayList<String>()
        val sb = StringBuilder()
        for (c in text.lowercase()) {
            val type = Character.getType(c.code)
            val isWordChar = c.isLetterOrDigit() ||
                type == Character.NON_SPACING_MARK.toInt() ||
                type == Character.COMBINING_SPACING_MARK.toInt()
            if (isWordChar) {
                sb.append(c)
            } else if (sb.isNotEmpty()) {
                if (sb.length >= 2 || (sb.length == 1 && sb[0] in '\u0980'..'\u09FF')) out.add(sb.toString())
                sb.setLength(0)
            }
        }
        if (sb.isNotEmpty()) out.add(sb.toString())
        return out
    }

    private fun addFeature(v: FloatArray, feature: String, weight: Float) {
        var h = feature.hashCode()
        // Mix bits so small vocabularies spread evenly.
        h = h xor (h ushr 16)
        val idx = Math.floorMod(h, DIM)
        val sign = if ((h and 0x10000) == 0) 1f else -1f
        v[idx] += sign * weight
    }

    fun cosine(a: FloatArray, b: FloatArray): Float {
        if (a.size != b.size) return 0f
        var dot = 0f
        var na = 0f
        var nb = 0f
        for (i in a.indices) {
            dot += a[i] * b[i]
            na += a[i] * a[i]
            nb += b[i] * b[i]
        }
        val den = sqrt(na) * sqrt(nb)
        return if (den > 1e-6f) dot / den else 0f
    }

    fun toBytes(v: FloatArray): ByteArray {
        val buf = java.nio.ByteBuffer.allocate(v.size).order(java.nio.ByteOrder.LITTLE_ENDIAN)
        // int8 quantisation keeps the index 4x smaller and is accurate enough for RRF.
        for (x in v) {
            val q = (x.coerceIn(-1f, 1f) * 127f).toInt().toByte()
            buf.put(q)
        }
        return buf.array()
    }

    fun fromBytes(bytes: ByteArray): FloatArray {
        val out = FloatArray(bytes.size)
        for (i in bytes.indices) out[i] = bytes[i] / 127f
        return out
    }
}
