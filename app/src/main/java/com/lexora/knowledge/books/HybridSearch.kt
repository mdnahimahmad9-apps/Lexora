package com.lexora.knowledge.books

import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.BufferedOutputStream
import java.io.File
import java.io.FileOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.min

/**
 * Hybrid retrieval with Reciprocal Rank Fusion:
 *   Ranker 1: SQLite FTS5 (bm25) lexical match
 *   Ranker 2: ObjectBox HNSW vector index (cosine nearest neighbours)
 *   Ranker 3: C++20 mmap + Zstandard phrase scan ([NativeCore])
 *
 * RRF score = sum(weight / (K + rank)), K = 60. The fused ranking is much more
 * stable than any single ranker: exact words win on FTS, paraphrases win on
 * vectors, and exact phrase/long queries get a boost from the native scan.
 */
object HybridSearch {

    private const val K = 60.0
    private const val MAX_CANDIDATES = 40

    suspend fun search(context: Context, query: String, limit: Int = 6): List<BookHit> =
        withContext(Dispatchers.IO) {
            val q = query.trim()
            if (q.length < 2) return@withContext emptyList()
            val store = BookStore.get(context)

            // 1) Lexical (FTS5/4)
            val lexical = runCatching { store.searchLexical(q, MAX_CANDIDATES) }.getOrDefault(emptyList())
            val lexicalRank = HashMap<Long, Int>()
            lexical.forEachIndexed { i, (id, _) -> lexicalRank.putIfAbsent(id, i + 1) }

            // 2) Semantic vectors. The bundled MiniLM model embeds the query
            //    into the same 384-d space as the ObjectBox HNSW index, so
            //    paraphrases and other-language questions still match.
            //    If the model is not ready (or the HNSW rows are missing, e.g.
            //    a book imported before the model loaded) fall back to the
            //    hashed vectors in SQLite, and finally to nothing.
            val neuralQuery = NeuralEmbedder.embed(q)
            val hnsw = if (neuralQuery != null) {
                val rows = runCatching { VectorIndex.search(context, neuralQuery, MAX_CANDIDATES) }
                    .getOrDefault(emptyList())
                if (rows.isEmpty()) VectorIndex.rebuildIfNeeded(context)
                rows
            } else emptyList()
            val vector = if (neuralQuery != null && hnsw.isNotEmpty()) {
                hnsw.filter { it.second > 0.18f }
            } else {
                runCatching {
                    val qVec = HashingEmbedder.embed(q)
                    store.allVectors()
                        .map { (id, v) -> id to HashingEmbedder.cosine(qVec, v) }
                        .filter { it.second > 0.04f }
                        .sortedByDescending { it.second }
                        .take(MAX_CANDIDATES)
                }.getOrDefault(emptyList())
            }
            val vectorRank = HashMap<Long, Int>()
            vector.forEachIndexed { i, (id, _) -> vectorRank.putIfAbsent(id, i + 1) }

            // 3) Native mmap scan
            val native = runCatching { nativeRank(context, store, q) }.getOrDefault(emptyList())
            val nativeRank = HashMap<Long, Int>()
            native.forEachIndexed { i, (id, _) -> nativeRank.putIfAbsent(id, i + 1) }

            // RRF fusion
            val scores = HashMap<Long, Double>()
            fun add(id: Long, contribution: Double) {
                scores[id] = (scores[id] ?: 0.0) + contribution
            }
            lexical.forEachIndexed { i, (id, _) -> add(id, 1.0 / (K + i + 1)) }
            vector.forEachIndexed { i, (id, _) -> add(id, 1.15 / (K + i + 1)) }
            native.forEachIndexed { i, (id, _) -> add(id, 0.8 / (K + i + 1)) }

            // A small bonus when FTS and vector agree on the top result.
            for ((id, r) in lexicalRank) {
                if (vectorRank[id] != null && r <= 5) add(id, 0.01)
            }

            val top = scores.entries.sortedByDescending { it.value }.take(limit)
            val bookCache = HashMap<Long, Book?>()
            val hits = ArrayList<BookHit>()
            for ((chunkId, score) in top) {
                val chunk = store.getChunk(chunkId) ?: continue
                val book = bookCache.getOrPut(chunk.bookId) { store.getBook(chunk.bookId) }
                hits.add(
                    BookHit(
                        bookId = chunk.bookId,
                        bookTitle = book?.title ?: "বই",
                        chunkId = chunk.id,
                        chunkOrd = chunk.ord,
                        chapter = chunk.chapter,
                        pageLabel = chunk.pageLabel,
                        text = chunk.text,
                        score = score,
                        lexicalRank = lexicalRank[chunkId],
                        vectorRank = vectorRank[chunkId],
                        nativeRank = nativeRank[chunkId]
                    )
                )
            }
            hits
        }

    private fun nativeRank(context: Context, store: BookStore, query: String): List<Pair<Long, Double>> {
        if (!NativeCore.isAvailable) return emptyList()
        val file = indexFile(context)
        if (!file.exists() || file.length() < 12) return emptyList()
        val order = store.chunkIdsInOrder()
        if (order.isEmpty()) return emptyList()
        return NativeCore.search(file.absolutePath, query, 30, order)
    }

    fun indexFile(context: Context): File {
        val dir = File(context.applicationContext.filesDir, "books_index").apply { mkdirs() }
        return File(dir, "chunks.zst")
    }

    /**
     * Writes the native mmap + Zstd index:
     *   "LXZ1" | uint32 chunkCount | uint32 rawSize[] | uint32 frameOff[] | Zstd frames
     * The heavy lifting (ZSTD_compress + little-endian header) happens in C++.
     */
    fun rebuildNativeIndex(context: Context) {
        runCatching {
            if (!NativeCore.isAvailable) return
            val store = BookStore.get(context)
            val chunks = store.chunksForNativeIndex()
            val texts = chunks.map { it.second }.toTypedArray()
            val target = indexFile(context)
            val tmp = File(target.parentFile, target.name + ".tmp")
            if (tmp.exists()) tmp.delete()
            if (NativeCore.buildIndex(tmp.absolutePath, texts)) {
                if (target.exists()) target.delete()
                if (!tmp.renameTo(target)) {
                    tmp.copyTo(target, overwrite = true)
                    tmp.delete()
                }
            } else {
                tmp.delete()
            }
        }
    }

    /** Returns a compact excerpt around the first query hit (for answer cards). */
    fun snippet(text: String, query: String, maxChars: Int = 280): String {
        val clean = text.replace(Regex("\\s+"), " ").trim()
        if (clean.length <= maxChars) return clean
        val tokens = HashingEmbedder.tokenize(query).sortedByDescending { it.length }
        var pos = -1
        for (t in tokens) {
            val i = clean.indexOf(t, ignoreCase = true)
            if (i >= 0) {
                pos = i
                break
            }
        }
        if (pos < 0) return clean.take(maxChars).trimEnd() + "…"
        val start = (pos - maxChars / 3).coerceAtLeast(0)
        val end = min(clean.length, start + maxChars)
        val prefix = if (start > 0) "…" else ""
        val suffix = if (end < clean.length) "…" else ""
        return prefix + clean.substring(start, end).trim() + suffix
    }
}
