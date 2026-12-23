package com.lexora.knowledge.books;

import android.content.Context;

import java.util.ArrayList;
import java.util.List;

import io.objectbox.Box;
import io.objectbox.BoxStore;
import io.objectbox.query.ObjectWithScore;
import io.objectbox.query.Query;

/**
 * Java side of the ObjectBox vector store. It is written in Java so the
 * ObjectBox annotation processor (javac) generates MyObjectBox and BookVector_
 * in the same compilation; Kotlin callers use the VectorIndex wrapper.
 */
final class VectorStore {

    private static volatile BoxStore store;
    private static volatile Box<BookVector> box;

    private VectorStore() {
    }

    private static synchronized Box<BookVector> box(Context context) {
        Box<BookVector> b = box;
        if (b != null) return b;
        BoxStore s = MyObjectBox.builder()
                .androidContext(context.getApplicationContext())
                .build();
        store = s;
        b = s.boxFor(BookVector.class);
        box = b;
        return b;
    }

    static void index(Context context, long[] chunkIds, long[] bookIds, float[][] vectors) {
        try {
            Box<BookVector> b = box(context);
            List<BookVector> list = new ArrayList<>(chunkIds.length);
            for (int i = 0; i < chunkIds.length; i++) {
                if (vectors[i] == null || vectors[i].length != BookVector.DIM) continue;
                list.add(new BookVector(chunkIds[i], bookIds[i], vectors[i]));
            }
            if (list.isEmpty()) return;
            b.put(list);
        } catch (Throwable ignored) {
        }
    }

    static void removeBook(Context context, long bookId) {
        try {
            Box<BookVector> b = box(context);
            Query<BookVector> q = b.query(BookVector_.bookId.equal(bookId)).build();
            try {
                q.remove();
            } finally {
                q.close();
            }
        } catch (Throwable ignored) {
        }
    }

    static void clear(Context context) {
        try {
            box(context).removeAll();
        } catch (Throwable ignored) {
        }
    }

    static long count(Context context) {
        try {
            return box(context).count();
        } catch (Throwable t) {
            return -1L;
        }
    }

    /**
     * HNSW nearest-neighbour search.
     * @return flat pairs [chunkId, cosineSimilarity, ...] ranked best first.
     */
    static double[] search(Context context, float[] queryVector, int limit) {
        try {
            Box<BookVector> b = box(context);
            Query<BookVector> q = b.query(
                    BookVector_.vector.nearestNeighbors(queryVector, limit)
            ).build();
            try {
                List<ObjectWithScore<BookVector>> res = q.findWithScores();
                double[] out = new double[res.size() * 2];
                for (int i = 0; i < res.size(); i++) {
                    out[i * 2] = res.get(i).get().chunkId;
                    out[i * 2 + 1] = 1.0 - res.get(i).getScore();
                }
                return out;
            } finally {
                q.close();
            }
        } catch (Throwable t) {
            return new double[0];
        }
    }
}
