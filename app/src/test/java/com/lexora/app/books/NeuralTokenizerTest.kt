package com.lexora.app.books

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/** JVM tests for the WordPiece tokenizer that feeds the neural embedder. */
class NeuralTokenizerTest {

    private val vocabFile = File("src/main/assets/embed/vocab.txt")

    private val tokenizer: WordPieceTokenizer by lazy {
        assertTrue("vocab.txt must be bundled", vocabFile.exists())
        WordPieceTokenizer.fromText(vocabFile.readText())
    }

    @Test
    fun vocabIsTheMultilingualBertVocabulary() {
        assertTrue("vocab too small: ${tokenizer.size}", tokenizer.size > 119_000)
        assertEquals(0, tokenizer.id("[PAD]"))
        assertEquals(100, tokenizer.id("[UNK]"))
        assertEquals(101, tokenizer.id("[CLS]"))
        assertEquals(102, tokenizer.id("[SEP]"))
        assertNotEquals(tokenizer.id("[UNK]"), tokenizer.id("world"))
    }

    @Test
    fun encodesEnglishWithSpecialTokens() {
        val t = tokenizer.encode("world")
        assertEquals(tok("[CLS]"), t.ids.first())
        assertEquals(tok("[SEP]"), t.ids.last())
        assertEquals(tok("world"), t.ids[1])
        assertEquals(3, t.ids.size)
        assertEquals(t.ids.size, t.mask.size)
        assertEquals(t.ids.size, t.types.size)
        assertTrue(t.mask.all { it == 1L })
        assertTrue(t.types.all { it == 0L })
    }

    @Test
    fun encodesBanglaArabicAndEnglishInOneSequence() {
        val t = tokenizer.encode("বাংলাদেশ مرحبا hello")
        assertEquals(tok("[CLS]"), t.ids.first())
        assertEquals(tok("[SEP]"), t.ids.last())
        assertTrue("expected several pieces, got ${t.ids.size}", t.ids.size >= 4)
        // Every generated id must be a real vocabulary row.
        assertTrue(t.ids.all { it in 0 until tokenizer.size.toLong() })
    }

    @Test
    fun isolatesPunctuationFromWords() {
        val words = tokenizer.basicTokenize("hello, world।")
        assertEquals(listOf("hello", ",", "world", "।"), words)
    }

    @Test
    fun unknownCharactersBecomeUnkInsteadOfCrashing() {
        val t = tokenizer.encode("\uE000\uE001")
        assertEquals(tok("[CLS]"), t.ids.first())
        assertEquals(tok("[SEP]"), t.ids.last())
        assertEquals(3, t.ids.size)
        assertEquals(tok("[UNK]"), t.ids[1])
    }

    @Test
    fun truncatesToTheTokenBudget() {
        val long = (1..600).joinToString(" ") { "hello" }
        val t = tokenizer.encode(long, maxTokens = 32)
        assertEquals(32, t.ids.size)
        assertEquals(tok("[SEP]"), t.ids.last())
    }

    @Test
    fun emptyTextIsJustClassAndSeparator() {
        val t = tokenizer.encode("   ")
        assertEquals(2, t.ids.size)
        assertEquals(tok("[CLS]"), t.ids[0])
        assertEquals(tok("[SEP]"), t.ids[1])
    }

    private fun tok(token: String): Long = tokenizer.id(token).toLong()
}
