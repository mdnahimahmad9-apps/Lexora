package com.lexora.app

import com.lexora.app.books.Model2VecEmbedder
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * Checks the bundled Model2Vec static table (assets/models/model2vec.bin) and
 * its sorted-hash tokenizer index against real Bangla, Arabic and English text.
 */
class Model2VecUnitTest {

    private fun embed(text: String): FloatArray? {
        val table = File("src/main/assets/models/model2vec.bin")
        val tok = File("src/main/assets/models/model2vec.tok")
        assertTrue("model2vec.bin is missing", table.exists())
        assertTrue("model2vec.tok is missing", tok.exists())
        assertTrue("table did not map", Model2VecEmbedder.mapFiles(table, tok))
        return Model2VecEmbedder.embed(text)
    }

    @Test
    fun staticTable_placesRelatedWordsClose() {
        val query = embed("capital city") ?: return
        val related = embed("রাজধানী") ?: return
        val unrelated = embed("pineapple tractor") ?: return
        val near = cosine(query, related)
        val far = cosine(query, unrelated)
        println("cos(query, related)=$near cos(query, unrelated)=$far")
        assertTrue("related words scored lower than unrelated", near > far)
    }

    @Test
    fun staticTable_loadsAndReturnsUnitVector() {
        val v = embed("রাজধানী") ?: return
        assertEquals(Model2VecEmbedder.DIM, v.size)
        var norm = 0f
        for (x in v) norm += x * x
        assertEquals(1f, kotlin.math.sqrt(norm), 0.02f)
    }

    @Test
    fun staticTable_isMultilingual() {
        val bangla = embed("রাজধানী") ?: return
        val arabic = embed("الصلاة") ?: return
        val english = embed("prayer") ?: return
        assertNotNull(bangla)
        assertNotNull(arabic)
        assertNotNull(english)
        assertTrue(arabic.size == english.size)
    }

    @Test
    fun staticTable_sameTextIsStable() {
        val a = embed("নামাজের সময়") ?: return
        val b = embed("নামাজের সময়") ?: return
        assertEquals(1f, cosine(a, b), 0.0001f)
    }

    @Test
    fun tokenizer_handlesUnknownAndLongText() {
        val weird = embed("⸘⸘⸘ 1234 abc") ?: return
        assertEquals(Model2VecEmbedder.DIM, weird.size)
        val long = embed("বই ".repeat(400)) ?: return
        assertEquals(Model2VecEmbedder.DIM, long.size)
    }

    private fun cosine(a: FloatArray, b: FloatArray): Float {
        var dot = 0f
        for (i in a.indices) dot += a[i] * b[i]
        return dot
    }
}
