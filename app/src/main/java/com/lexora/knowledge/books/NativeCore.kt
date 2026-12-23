package com.lexora.knowledge.books

/**
 * JNI bridge to the C++20 core (cpp/lexora_core.cpp).
 *
 * The native layer writes the chunk index with Zstandard (one frame per
 * 128 KiB chunk) and memory-maps the .zst file for search, so searching does
 * not copy the library into the JVM heap. If the library is missing the app
 * simply skips this ranker (hybrid search continues with FTS + HNSW).
 */
object NativeCore {

    private val loaded: Boolean by lazy {
        runCatching { System.loadLibrary("lexora_core") }.isSuccess
    }

    val isAvailable: Boolean get() = loaded

    /** Zstandard version compiled into the native core, or null when unavailable. */
    val zstdVersion: String?
        get() = if (!loaded) null else runCatching { nativeZstdVersion() }.getOrNull()

    private external fun nativeZstdVersion(): String

    /**
     * Compresses [texts] (in chunk order) into a chunked Zstd index at [outPath].
     */
    private external fun nativeBuildIndex(outPath: String, texts: Array<String>): Boolean

    /**
     * @return pairs [chunkId, score, chunkId, score, ...] ordered best first.
     * The native index stores chunk texts in the same order as [chunkOrder].
     */
    external fun nativeSearch(
        indexPath: String,
        query: String,
        limit: Int,
        chunkOrder: LongArray
    ): LongArray

    fun buildIndex(outPath: String, texts: Array<String>): Boolean {
        if (!loaded) return false
        return runCatching { nativeBuildIndex(outPath, texts) }.getOrDefault(false)
    }

    fun search(indexPath: String, query: String, limit: Int, chunkOrder: LongArray): List<Pair<Long, Double>> {
        if (!loaded || query.isBlank() || chunkOrder.isEmpty()) return emptyList()
        return runCatching {
            val raw = nativeSearch(indexPath, query, limit, chunkOrder)
            val out = ArrayList<Pair<Long, Double>>()
            var i = 0
            while (i + 1 < raw.size) {
                out.add(raw[i] to raw[i + 1].toDouble())
                i += 2
            }
            out
        }.getOrDefault(emptyList())
    }
}
