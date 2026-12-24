package com.lexora.app

import com.lexora.app.voice.zonos.ZonosModelSpec
import com.lexora.app.voice.zonos.ZonosNativeBridge
import com.lexora.app.voice.zonos.ZonosSentenceChunker
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files

class ZonosSentenceChunkerTest {

    @Test
    fun emptyAndBlankReturnEmptyList() {
        assertTrue(ZonosSentenceChunker.chunk("").isEmpty())
        assertTrue(ZonosSentenceChunker.chunk("   \n\t  ").isEmpty())
    }

    @Test
    fun shortTextStaysSingleChunk() {
        val text = "Message from Rahim: I will arrive at five thirty."
        assertEquals(listOf(text), ZonosSentenceChunker.chunk(text, 220))
    }

    @Test
    fun splitsLongEnglishTextAtSentenceBoundaries() {
        val s1 = "Good morning, you have a new important reminder about your project review meeting."
        val s2 = "Please bring the updated budget spreadsheet and the signed contract documents."
        val s3 = "After the meeting ends, call Doctor Karim to confirm tomorrow's appointment schedule."
        val full = "$s1 $s2 $s3"
        assertTrue(full.length > 220)

        val chunks = ZonosSentenceChunker.chunk(full, 220)
        assertTrue(chunks.size >= 2)
        assertTrue(chunks.all { it.length <= 220 })
        assertEquals(full, chunks.joinToString(" "))
    }

    @Test
    fun splitsLongBanglaTextAtDanda() {
        val b1 = "আসসালামু আলাইকুম, আপনার নতুন একটি গুরুত্বপূর্ণ বার্তা এসেছে।"
        val b2 = "আজ বিকাল পাঁচটায় আপনার একটি জরুরি মিটিং নির্ধারিত রয়েছে।"
        val b3 = "দয়া করে প্রয়োজনীয় সব কাগজপত্র সঙ্গে নিয়ে সময়মতো উপস্থিত থাকবেন।"
        val b4 = "বিস্তারিত তথ্যের জন্য আপনার ক্যালেন্ডার এবং নোটস পরীক্ষা করে নিন।"
        val full = "$b1 $b2 $b3 $b4"
        assertTrue(full.length > 220)

        val chunks = ZonosSentenceChunker.chunk(full, 220)
        assertTrue(chunks.size >= 2)
        assertTrue(chunks.all { it.length <= 220 })
        assertTrue(chunks.first().endsWith("।"))
        assertEquals(full, chunks.joinToString(" "))
    }

    @Test
    fun splitsArabicQuestionMarkBoundary() {
        val a1 = "السلام عليكم ورحمة الله وبركاته، كيف حالك اليوم؟"
        val a2 = "لديك رسالة جديدة مهمة من الإدارة بخصوص اجتماع الغد في الساعة العاشرة صباحاً."
        val a3 = "هل تريد أن أقرأ لك التفاصيل الكاملة الآن؟"
        val full = "$a1 $a2 $a3"

        val chunks = ZonosSentenceChunker.chunk(full, 100)
        assertTrue(chunks.size >= 2)
        assertTrue(chunks.all { it.length <= 100 })
        assertTrue(chunks.first().endsWith("؟"))
        assertEquals(full, chunks.joinToString(" "))
    }

    @Test
    fun mergesAdjacentShortSentencesUpToLimit() {
        val text = "Hi. Ok! Got it। نعم؟ Done."
        val chunks = ZonosSentenceChunker.chunk(text, 220)
        assertEquals(1, chunks.size)
        assertEquals(text, chunks.first())
    }

    @Test
    fun doesNotSplitInsideDecimalsOrAbbreviations() {
        val text = "Dr. Rahman paid Tk. 1250.50 today. Next, Mr. Karim checked version 1.5.0 and confirmed it works!"
        val chunks = ZonosSentenceChunker.chunk(text, 55)
        assertTrue(chunks.all { it.length <= 55 })
        // Decimal "1250.50" must never be broken across chunks.
        assertTrue(chunks.any { it.contains("1250.50") })
        // Abbreviation "Dr." must stay attached to "Rahman".
        assertTrue(chunks.any { it.contains("Dr. Rahman") })
    }

    @Test
    fun handlesOversizedSentenceViaClauseAndWordFallback() {
        val longClause = List(30) { "word$it" }.joinToString(" ") +
            ", " + List(30) { "next$it" }.joinToString(" ")
        val chunks = ZonosSentenceChunker.chunk(longClause, 100)
        assertTrue(chunks.size >= 4)
        assertTrue(chunks.all { it.length <= 100 })
        assertEquals(longClause.replace(", ", ", ").split(Regex("\\s+")), chunks.joinToString(" ").split(Regex("\\s+")))
    }

    @Test
    fun handlesUnbrokenTokenWithoutDataLoss() {
        val token = "A".repeat(130)
        val chunks = ZonosSentenceChunker.chunk(token, 50)
        assertEquals(3, chunks.size)
        assertEquals(token, chunks.joinToString(""))
        assertTrue(chunks.all { it.length <= 50 })
    }

    @Test
    fun respectsExplicitNewlines() {
        val text = "Line one notification\nLine two details"
        val chunks = ZonosSentenceChunker.chunk(text, 220)
        assertEquals(1, chunks.size)
        assertEquals("Line one notification Line two details", chunks.first())
    }

    @Test
    fun bridgeSafeWithoutNativeLibraryOnJvm() {
        assertFalse(ZonosNativeBridge.isEngineReady())
        ZonosNativeBridge.requestCancel()
        ZonosNativeBridge.releaseEngine()

        // Blank path validation rejects before attempting native call.
        assertFalse(ZonosNativeBridge.extractSpeakerEmbedding("", "/tmp/spk.gguf", "/tmp/out.bin"))
        assertTrue(ZonosNativeBridge.getLastError().isNotBlank())

        assertFalse(ZonosNativeBridge.initEngine("", ""))
        assertFalse(ZonosNativeBridge.synthesizeStreaming("   ", "", 1.0f) { _, _ -> true })
    }

    @Test
    fun bridgeDefaultThreadCountIsBounded() {
        assertEquals(1, ZonosNativeBridge.defaultThreadCount(1))
        assertEquals(2, ZonosNativeBridge.defaultThreadCount(2))
        assertEquals(3, ZonosNativeBridge.defaultThreadCount(4))
        assertEquals(4, ZonosNativeBridge.defaultThreadCount(6))
        assertEquals(4, ZonosNativeBridge.defaultThreadCount(8))
        assertEquals(4, ZonosNativeBridge.defaultThreadCount(16))
    }

    @Test
    fun bridgeValidatesSpeakerEmbeddingByteLength() {
        val tmpDir = Files.createTempDirectory("zonos_emb_test_").toFile()
        try {
            val missing = File(tmpDir, "missing.bin")
            assertFalse(ZonosNativeBridge.isValidSpeakerEmbeddingFile(missing))

            val wrongSize = File(tmpDir, "wrong.bin").apply { writeBytes(ByteArray(100)) }
            assertFalse(ZonosNativeBridge.isValidSpeakerEmbeddingFile(wrongSize))

            val expectedBytes = ZonosModelSpec.SPEAKER_EMBEDDING_DIM * 4
            assertEquals(768, expectedBytes)
            assertEquals(expectedBytes.toLong(), ZonosNativeBridge.EXPECTED_SPEAKER_EMBEDDING_BYTES)

            val valid = File(tmpDir, "valid.bin").apply { writeBytes(ByteArray(expectedBytes)) }
            assertTrue(ZonosNativeBridge.isValidSpeakerEmbeddingFile(valid))
        } finally {
            tmpDir.deleteRecursively()
        }
    }
}
