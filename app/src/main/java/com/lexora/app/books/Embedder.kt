package com.lexora.app.books

import android.content.Context

/**
 * One semantic space for the whole library.
 *
 * The Tier-1 engine is the Model2Vec static table ([Model2VecEmbedder], 256-d,
 * zero transformer). If that table is missing the app falls back to the hashed
 * 192-d vectors so search keeps working on any device.
 *
 * Vectors are stored int8 in `chunks_vec`, so a change of space is detected by
 * [version] and the affected rows are rebuilt once.
 */
object Embedder {

    private const val PREFS = "lexora_books_vec"
    private const val KEY_VERSION = "space"

    @Volatile
    private var initialized = false

    /** Tries to map the static table; safe to call from any thread. */
    fun ensure(context: Context): Boolean {
        val app = context.applicationContext
        if (Model2VecEmbedder.ready) return true
        synchronized(this) {
            if (!Model2VecEmbedder.ready) Model2VecEmbedder.initialize(app)
        }
        return Model2VecEmbedder.ready
    }

    /** Called by the memory guard after the table was unmapped. */
    fun reset() {
        initialized = false
    }

    /** True when the static table is installed on this device. */
    fun tableInstalled(context: Context): Boolean = Model2VecEmbedder.tableFile(context).exists()

    fun dim(): Int = if (Model2VecEmbedder.ready) Model2VecEmbedder.DIM else HashingEmbedder.DIM

    /** Stable id of the active vector space, e.g. "m2v1:256" or "hash:192". */
    fun version(): String =
        if (Model2VecEmbedder.ready) "m2v1:${Model2VecEmbedder.DIM}" else "hash:${HashingEmbedder.DIM}"


    fun backendName(): String =
        if (Model2VecEmbedder.ready) "model2vec-static" else "hashed-fallback"

    fun embed(context: Context, text: String): FloatArray {
        ensure(context)
        if (Model2VecEmbedder.ready) {
            Model2VecEmbedder.embed(text)?.let { return it }
        }
        return HashingEmbedder.embed(text)
    }

    fun toBytes(vector: FloatArray): ByteArray = HashingEmbedder.toBytes(vector)

    fun fromBytes(bytes: ByteArray): FloatArray = HashingEmbedder.fromBytes(bytes)

    fun storedVersion(context: Context): String? =
        context.applicationContext
            .getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getString(KEY_VERSION, null)

    fun rememberVersion(context: Context, version: String) {
        context.applicationContext
            .getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .edit()
            .putString(KEY_VERSION, version)
            .apply()
    }
}
