package com.lexora.knowledge.books

data class Book(
    val id: Long = 0,
    val title: String,
    val author: String? = null,
    val format: String,
    val pageCount: Int = 0,
    val charCount: Int = 0,
    val chunkCount: Int = 0,
    val addedAt: Long = System.currentTimeMillis()
)

data class BookChunk(
    val id: Long = 0,
    val bookId: Long = 0,
    val ord: Int,
    val chapter: String,
    val pageLabel: String,
    val text: String
)

data class BookHit(
    val bookId: Long,
    val bookTitle: String,
    val chunkId: Long,
    val chunkOrd: Int,
    val chapter: String,
    val pageLabel: String,
    val text: String,
    val score: Double,
    val lexicalRank: Int? = null,
    val vectorRank: Int? = null,
    val nativeRank: Int? = null
)

data class BookAnswer(
    val text: String,
    val hits: List<BookHit>,
    val lang: String
)

data class BookImportResult(
    val book: Book?,
    val error: String? = null
) {
    val ok: Boolean get() = book != null && error == null
}
