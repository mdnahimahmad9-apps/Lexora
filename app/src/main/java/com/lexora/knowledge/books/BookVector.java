package com.lexora.knowledge.books;

import io.objectbox.annotation.Entity;
import io.objectbox.annotation.HnswIndex;
import io.objectbox.annotation.Id;
import io.objectbox.annotation.VectorDistanceType;

/**
 * ObjectBox entity for the on-device vector database.
 *
 * Every book chunk gets one 384-d neural sentence embedding (the hidden size of
 * the bundled multilingual MiniLM model) stored in an HNSW index, so
 * nearest-neighbour lookup stays approximate but sub-millisecond even for a
 * large library. It is written in Java so the ObjectBox annotation processor
 * runs with javac under AGP 9 built-in Kotlin.
 */
@Entity
public class BookVector {

    /** Must equal NeuralEmbedder.DIM (384). */
    public static final int DIM = 384;

    @Id
    public long id;

    /** Row id of the chunk in the SQLite store (chunks.id). */
    public long chunkId;

    /** Owning book id (books.id). */
    public long bookId;

    /** L2-normalised embedding; ObjectBox builds the HNSW graph over this field. */
    @HnswIndex(dimensions = 384, distanceType = VectorDistanceType.COSINE)
    public float[] vector;

    public BookVector() {
    }

    public BookVector(long chunkId, long bookId, float[] vector) {
        this.chunkId = chunkId;
        this.bookId = bookId;
        this.vector = vector;
    }
}
