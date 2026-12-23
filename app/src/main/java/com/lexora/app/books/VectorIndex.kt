package com.lexora.app.books

import android.content.Context
import com.lexora.app.device.DeviceCapabilityManager

/**
 * ObjectBox vector database (HNSW) for the book library.
 *
 * Chunk vectors are 384-d neural sentence embeddings ([NeuralEmbedder]) and
 * live in [BookVector] under an @HnswIndex, so nearest-neighbour lookup stays
 * sub-linear however big the library grows. The heavy ObjectBox calls live in
 * [VectorStore] (Java) and every call is guarded, so search never breaks if
 * the store cannot start.
 *
 * When the neural model is not ready (first launch, or a device that refuses
 * the ONNX graph) nothing is written here and search falls back to the FTS and
 * hashed-vector rankers in [HybridSearch].
 */
object VectorIndex {

    fun isReady(context: Context): Boolean = VectorStore.count(context) >= 0L

    fun backend(): String = if (NeuralEmbedder.ready) "hnsw-neural" else "hnsw-pending"

    /** Adds HNSW vectors for the given chunks: (chunkId, bookId, text). */
    fun indexChunks(context: Context, entries: List<Triple<Long, Long, String>>) {
        // The MiniLM transformer is a Tier-2 engine; Tier-1 devices use the
        // static Model2Vec space in SQLite and must never pay for it.
        if (entries.isEmpty() || !NeuralEmbedder.ready) return
        if (!DeviceCapabilityManager.isTier2(context)) return
        val ids = LongArray(entries.size) { entries[it].first }
        val books = LongArray(entries.size) { entries[it].second }
        val vectors = arrayOfNulls<FloatArray>(entries.size)
        for (i in entries.indices) {
            val vector = NeuralEmbedder.embed(entries[i].third.take(4000)) ?: return
            if (vector.size != NeuralEmbedder.DIM) return
            vectors[i] = vector
        }
        @Suppress("UNCHECKED_CAST")
        VectorStore.index(context.applicationContext, ids, books, vectors as Array<FloatArray>)
    }

    /**
     * Builds the missing HNSW rows, e.g. books imported before the model was
     * loaded, or after an app upgrade that changed the embedding model.
     */
    fun rebuildIfNeeded(context: Context) {
        if (!NeuralEmbedder.ready) return
        runCatching {
            val store = BookStore.get(context)
            val total = store.chunkCount()
            if (total <= 0L) return
            if (VectorStore.count(context) == total) return
            val all = store.allChunksForVectors()
            if (all.isEmpty()) return
            VectorStore.clear(context.applicationContext)
            indexChunks(context, all)
        }
    }

    fun removeBook(context: Context, bookId: Long) {
        VectorStore.removeBook(context.applicationContext, bookId)
    }

    fun clear(context: Context) {
        VectorStore.clear(context.applicationContext)
    }

    /**
     * HNSW nearest-neighbour search.
     * @return (chunkId, cosine similarity) ranked best first.
     */
    fun search(context: Context, queryVector: FloatArray, limit: Int): List<Pair<Long, Float>> {
        if (!NeuralEmbedder.ready || queryVector.size != NeuralEmbedder.DIM) return emptyList()
        val flat = VectorStore.search(context.applicationContext, queryVector, limit.coerceIn(1, 100))
        val out = ArrayList<Pair<Long, Float>>(flat.size / 2)
        var i = 0
        while (i + 1 < flat.size) {
            out.add(flat[i].toLong() to flat[i + 1].toFloat())
            i += 2
        }
        return out
    }

    fun count(context: Context): Long = VectorStore.count(context).coerceAtLeast(0L)
}
