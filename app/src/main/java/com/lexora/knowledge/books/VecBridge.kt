package com.lexora.knowledge.books

/**
 * JNI bridge to the native SQLite + sqlite-vec engine compiled into
 * `liblexora_core.so`. Provides a self-contained vector store that does not
 * depend on Android's system SQLite, satisfying the single-file tri-hybrid
 * knowledge engine requirement.
 */
object VecBridge {

    private val loaded: Boolean by lazy {
        runCatching { System.loadLibrary("lexora_core") }.isSuccess
    }

    val isAvailable: Boolean get() = loaded

    private external fun nativeOpen(path: String): Long
    private external fun nativeClose(dbPtr: Long)
    private external fun nativeCreateTable(dbPtr: Long, dim: Int): Boolean
    private external fun nativeInsert(dbPtr: Long, id: Long, vec: FloatArray): Boolean
    private external fun nativeSearch(dbPtr: Long, q: FloatArray, limit: Int): LongArray

    fun open(path: String): Long = if (!loaded) 0L else runCatching { nativeOpen(path) }.getOrDefault(0L)
    fun close(dbPtr: Long) { if (loaded && dbPtr != 0L) runCatching { nativeClose(dbPtr) } }
    fun createTable(dbPtr: Long, dim: Int): Boolean = if (!loaded || dbPtr == 0L) false else runCatching { nativeCreateTable(dbPtr, dim) }.getOrDefault(false)
    fun insert(dbPtr: Long, id: Long, vec: FloatArray): Boolean = if (!loaded || dbPtr == 0L) false else runCatching { nativeInsert(dbPtr, id, vec) }.getOrDefault(false)
    fun search(dbPtr: Long, q: FloatArray, limit: Int): List<Pair<Long, Double>> {
        if (!loaded || dbPtr == 0L) return emptyList()
        return runCatching {
            val raw = nativeSearch(dbPtr, q, limit)
            val out = ArrayList<Pair<Long, Double>>()
            var i = 0
            while (i + 1 < raw.size) {
                out.add(raw[i] to (raw[i + 1] / 1e6))
                i += 2
            }
            out
        }.getOrDefault(emptyList())
    }
}