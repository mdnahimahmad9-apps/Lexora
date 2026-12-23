package com.lexora.app.books

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper

/**
 * Local book database: books, chunks, an FTS5 full-text index (falls back to
 * FTS4 when the device SQLite lacks FTS5) and int8-quantised hashed vectors
 * for the RRF hybrid search.
 */
class BookStore private constructor(context: Context) :
    SQLiteOpenHelper(context.applicationContext, "lexora_books.db", null, 2) {

    private val appContext: Context = context.applicationContext

    private var ftsVersion: Int = 5

    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL(
            """
            CREATE TABLE books (
                id INTEGER PRIMARY KEY AUTOINCREMENT,
                title TEXT NOT NULL,
                author TEXT,
                format TEXT NOT NULL,
                page_count INTEGER NOT NULL DEFAULT 0,
                char_count INTEGER NOT NULL DEFAULT 0,
                chunk_count INTEGER NOT NULL DEFAULT 0,
                added_at INTEGER NOT NULL
            )
            """.trimIndent()
        )
        db.execSQL(
            """
            CREATE TABLE chunks (
                id INTEGER PRIMARY KEY AUTOINCREMENT,
                book_id INTEGER NOT NULL,
                ord INTEGER NOT NULL,
                chapter TEXT NOT NULL,
                page_label TEXT NOT NULL,
                text TEXT NOT NULL,
                content_display TEXT,
                content_search TEXT
            )
            """.trimIndent()
        )
        db.execSQL("CREATE INDEX idx_chunks_book ON chunks(book_id)")
        db.execSQL("CREATE TABLE chunks_vec (chunk_id INTEGER PRIMARY KEY, vec BLOB NOT NULL)")
        createFts(db)
    }

    private fun createFts(db: SQLiteDatabase) {
        try {
            db.execSQL(
                "CREATE VIRTUAL TABLE chunks_fts USING fts5(text, chunk_id UNINDEXED, tokenize = 'unicode61 remove_diacritics 2')"
            )
            ftsVersion = 5
        } catch (_: Throwable) {
            runCatching { db.execSQL("DROP TABLE IF EXISTS chunks_fts") }
            db.execSQL("CREATE VIRTUAL TABLE chunks_fts USING fts4(text, chunk_id)")
            ftsVersion = 4
        }
    }

    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
        if (oldVersion < 2) {
            runCatching { db.execSQL("ALTER TABLE chunks ADD COLUMN content_display TEXT") }
            runCatching { db.execSQL("ALTER TABLE chunks ADD COLUMN content_search TEXT") }
            // Backfill from existing text.
            runCatching { db.execSQL("UPDATE chunks SET content_display = text WHERE content_display IS NULL") }
            runCatching { db.execSQL("UPDATE chunks SET content_search = text WHERE content_search IS NULL") }
        }
    }

    fun addBook(book: Book, chunks: List<BookChunk>): Book {
        val db = writableDatabase
        var bookId = 0L
        val vectorEntries = ArrayList<Triple<Long, Long, String>>(chunks.size)
        db.beginTransaction()
        try {
            val cv = ContentValues().apply {
                put("title", book.title)
                put("author", book.author)
                put("format", book.format)
                put("page_count", book.pageCount)
                put("char_count", book.charCount)
                put("chunk_count", chunks.size)
                put("added_at", book.addedAt)
            }
            bookId = db.insert("books", null, cv)
            for (chunk in chunks) {
                val display = com.lexora.app.textintegrity.TextIntegrity.contentDisplay(chunk.text)
                val search = com.lexora.app.textintegrity.TextIntegrity.contentSearch(chunk.text)
                val ccv = ContentValues().apply {
                    put("book_id", bookId)
                    put("ord", chunk.ord)
                    put("chapter", chunk.chapter)
                    put("page_label", chunk.pageLabel)
                    put("text", display)
                    put("content_display", display)
                    put("content_search", search)
                }
                val chunkId = db.insert("chunks", null, ccv)
                db.execSQL("INSERT INTO chunks_fts(text, chunk_id) VALUES (?, ?)", arrayOf<Any>(search, chunkId))
                val vec = Embedder.embed(appContext, chunk.text.take(4000))
                db.execSQL(
                    "INSERT OR REPLACE INTO chunks_vec(chunk_id, vec) VALUES (?, ?)",
                    arrayOf<Any>(chunkId, HashingEmbedder.toBytes(vec))
                )
                vectorEntries.add(Triple(chunkId, bookId, chunk.text))
            }
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
        // ObjectBox HNSW index (separate store, written after the SQLite commit).
        VectorIndex.indexChunks(appContext, vectorEntries)
        return book.copy(id = bookId, chunkCount = chunks.size)
    }

    fun listBooks(): List<Book> {
        val out = ArrayList<Book>()
        readableDatabase.rawQuery(
            "SELECT id, title, author, format, page_count, char_count, chunk_count, added_at FROM books ORDER BY added_at DESC",
            null
        ).use { c ->
            while (c.moveToNext()) {
                out.add(
                    Book(
                        id = c.getLong(0),
                        title = c.getString(1) ?: "Untitled",
                        author = if (c.isNull(2)) null else c.getString(2),
                        format = c.getString(3) ?: "txt",
                        pageCount = c.getInt(4),
                        charCount = c.getInt(5),
                        chunkCount = c.getInt(6),
                        addedAt = c.getLong(7)
                    )
                )
            }
        }
        return out
    }

    fun deleteBook(bookId: Long) {
        val db = writableDatabase
        db.beginTransaction()
        try {
            val args = arrayOf(bookId.toString())
            db.execSQL("DELETE FROM chunks_vec WHERE chunk_id IN (SELECT id FROM chunks WHERE book_id = ?)", args)
            db.execSQL("DELETE FROM chunks_fts WHERE chunk_id IN (SELECT id FROM chunks WHERE book_id = ?)", args)
            db.delete("chunks", "book_id = ?", args)
            db.delete("books", "id = ?", args)
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
        VectorIndex.removeBook(appContext, bookId)
    }

    fun clearAll() {
        val db = writableDatabase
        db.beginTransaction()
        try {
            db.delete("chunks_vec", null, null)
            db.delete("chunks_fts", null, null)
            db.delete("chunks", null, null)
            db.delete("books", null, null)
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
        VectorIndex.clear(appContext)
    }

    fun getAllChunksTextForBook(bookId: Long): String? {
        val sb = StringBuilder()
        readableDatabase.rawQuery("SELECT text FROM chunks WHERE book_id = ? ORDER BY ord", arrayOf(bookId.toString())).use { c ->
            while (c.moveToNext()) sb.append(c.getString(0)).append('\n')
        }
        return if (sb.isEmpty()) null else sb.toString()
    }

    /** Returns (chunkId, bestScore) ranked best-first. [bestScore] is bm25 for FTS5, 0 for FTS4. */
    fun searchLexical(query: String, limit: Int = 30): List<Pair<Long, Double>> {
        val tokens = HashingEmbedder.tokenize(query).distinct().take(16)
        if (tokens.isEmpty()) return emptyList()
        val match = tokens.joinToString(" OR ") { "\"" + it.replace("\"", "\"\"") + "\"" }
        val result = ArrayList<Pair<Long, Double>>()
        runCatching {
            val sql = if (ftsVersion == 5) {
                "SELECT chunk_id, bm25(chunks_fts) AS rank FROM chunks_fts WHERE chunks_fts MATCH ? ORDER BY rank LIMIT ?"
            } else {
                "SELECT chunk_id, 0 AS rank FROM chunks_fts WHERE chunks_fts MATCH ? LIMIT ?"
            }
            readableDatabase.rawQuery(sql, arrayOf(match, limit.toString())).use { c ->
                while (c.moveToNext()) {
                    val id = c.getLong(0)
                    val score = c.getDouble(1)
                    if (id > 0) result.add(id to score)
                }
            }
        }.onFailure {
            // Fallback for engines without FTS: LIKE scan on the first few terms.
            runCatching {
                val first = tokens.first()
                readableDatabase.rawQuery(
                    "SELECT id FROM chunks WHERE text LIKE ? LIMIT ?",
                    arrayOf("%$first%", limit.toString())
                ).use { c ->
                    while (c.moveToNext()) result.add(c.getLong(0) to 0.0)
                }
            }
        }
        return result
    }

    /** All (chunkId, unit vector) pairs for cosine ranking. */
    fun allVectors(): List<Pair<Long, FloatArray>> {
        val out = ArrayList<Pair<Long, FloatArray>>()
        runCatching {
            readableDatabase.rawQuery("SELECT chunk_id, vec FROM chunks_vec", null).use { c ->
                while (c.moveToNext()) {
                    val id = c.getLong(0)
                    val blob = c.getBlob(1) ?: continue
                    if (blob.isNotEmpty()) out.add(id to Embedder.fromBytes(blob))
                }
            }
        }
        return out
    }

    /** Chunk ids ordered as in the rows — also the order of the native mmap index. */
    fun chunkIdsInOrder(): LongArray {
        val ids = ArrayList<Long>()
        readableDatabase.rawQuery("SELECT id FROM chunks ORDER BY id", null).use { c ->
            while (c.moveToNext()) ids.add(c.getLong(0))
        }
        return ids.toLongArray()
    }

    /** Total number of chunks; the HNSW index must hold exactly this many rows. */
    fun chunkCount(): Long {
        readableDatabase.rawQuery("SELECT COUNT(*) FROM chunks", null).use { c ->
            return if (c.moveToFirst()) c.getLong(0) else 0L
        }
    }

    /** All chunks as (chunkId, bookId, text) for (re)building the vector index. */
    fun allChunksForVectors(): List<Triple<Long, Long, String>> {
        val out = ArrayList<Triple<Long, Long, String>>()
        readableDatabase.rawQuery("SELECT id, book_id, text FROM chunks ORDER BY id", null).use { c ->
            while (c.moveToNext()) out.add(Triple(c.getLong(0), c.getLong(1), c.getString(2) ?: ""))
        }
        return out
    }

    fun chunksForNativeIndex(): List<Pair<Long, String>> {
        val out = ArrayList<Pair<Long, String>>()
        readableDatabase.rawQuery("SELECT id, text FROM chunks ORDER BY id", null).use { c ->
            while (c.moveToNext()) out.add(c.getLong(0) to (c.getString(1) ?: ""))
        }
        return out
    }

    fun getChunk(chunkId: Long): BookChunk? {
        readableDatabase.rawQuery(
            "SELECT id, book_id, ord, chapter, page_label, text FROM chunks WHERE id = ?",
            arrayOf(chunkId.toString())
        ).use { c ->
            if (c.moveToFirst()) {
                return BookChunk(
                    id = c.getLong(0),
                    bookId = c.getLong(1),
                    ord = c.getInt(2),
                    chapter = c.getString(3) ?: "",
                    pageLabel = c.getString(4) ?: "",
                    text = c.getString(5) ?: ""
                )
            }
        }
        return null
    }

    fun getBook(bookId: Long): Book? = listBooks().firstOrNull { it.id == bookId }

    fun stats(): Triple<Int, Int, Int> {
        var books = 0
        var chunks = 0
        var chars = 0
        readableDatabase.rawQuery("SELECT COUNT(*), COALESCE(SUM(chunk_count), 0), COALESCE(SUM(char_count), 0) FROM books", null).use { c ->
            if (c.moveToFirst()) {
                books = c.getInt(0)
                chunks = c.getInt(1)
                chars = c.getInt(2)
            }
        }
        return Triple(books, chunks, chars)
    }

    /**
     * Re-embeds every chunk when the active semantic space changed (for
     * example a library indexed with hashed vectors before the Model2Vec table
     * was available). Runs once per space; the HNSW index is cleared so the
     * Tier-2 neural rows cannot mix two spaces.
     */
    fun reindexIfSpaceChanged() {
        // A released (unmapped) table is not a missing one: never rewrite the
        // whole library into the weaker hashed space after a low-RAM trim.
        if (!Model2VecEmbedder.ready && Embedder.tableInstalled(appContext)) return
        val wanted = Embedder.version()
        if (Embedder.storedVersion(appContext) == wanted) return
        val db = writableDatabase
        val rows = ArrayList<Pair<Long, String>>()
        readableDatabase.rawQuery("SELECT id, text FROM chunks", null).use { c ->
            while (c.moveToNext()) rows.add(c.getLong(0) to (c.getString(1) ?: ""))
        }
        db.beginTransaction()
        try {
            for ((id, text) in rows) {
                val vec = Embedder.embed(appContext, text.take(4000))
                db.execSQL(
                    "INSERT OR REPLACE INTO chunks_vec(chunk_id, vec) VALUES (?, ?)",
                    arrayOf<Any>(id, Embedder.toBytes(vec))
                )
            }
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
        VectorIndex.clear(appContext)
        Embedder.rememberVersion(appContext, wanted)
    }

    companion object {
        @Volatile
        private var instance: BookStore? = null

        fun get(context: Context): BookStore {
            if (instance == null) {
                synchronized(this) {
                    if (instance == null) instance = BookStore(context)
                }
            }
            val store = requireNotNull(instance)
            runCatching { store.reindexIfSpaceChanged() }
            return store
        }
    }
}
