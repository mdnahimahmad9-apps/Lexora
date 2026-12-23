package com.lexora.app

import com.lexora.app.voice.SmartMultilingualVoiceEngine
import com.lexora.app.voice.SpeakPriority
import com.lexora.app.voice.TextNormalizer
import com.lexora.app.voice.TtsScriptRouter
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SmartVoiceEngineUnitTest {

    @Test
    fun mixedBanglaAndEnglishSplitsIntoTwoRuns() {
        val chunks = TtsScriptRouter.split("আপনার OTP হলো ৫৬৭৮")
        assertTrue("expected at least two language runs, got $chunks", chunks.size >= 2)
        assertEquals("bn", chunks.first().lang.code)
        assertTrue(chunks.any { it.lang.code == "en" })
    }

    @Test
    fun banglaArabicEnglishKeepReadingOrder() {
        val segs = SmartMultilingualVoiceEngine.segments("শুভ সকাল، صباح الخير, good morning")
        assertEquals(listOf("bn", "ar", "en"), segs.map { it.lang })
        assertTrue(segs.all { it.bcp47.isNotBlank() })
    }

    @Test
    fun arabicRunIsBidiIsolated() {
        val out = TextNormalizer.shieldArabic("সালাম صباح الخير সবাই")
        assertTrue("Arabic must be wrapped in U+2067/U+2069", out.contains('\u2067'))
        assertTrue(out.contains('\u2069'))
    }

    @Test
    fun nfcKeepsBanglaVowelSignsJoined() {
        // ে (U+09C7) + া (U+09BE) must compose to ো (U+09CB)
        val out = TextNormalizer.nfcNormalize("\u09C7\u09BE")
        assertEquals("\u09CB", out)
    }

    @Test
    fun prepareStripsMarkdownAndEmoji() {
        val out = SmartMultilingualVoiceEngine.prepare("**Joss** news \uD83D\uDE00 today")
        assertFalse(out.contains("*"))
        assertFalse(out.contains("\uD83D\uDE00"))
        assertTrue(out.contains("Joss"))
    }

    @Test
    fun urgentSpeaksBeforeNormal() {
        assertTrue(SpeakPriority.URGENT.weight < SpeakPriority.NORMAL.weight)
        assertTrue(SpeakPriority.NORMAL.weight < SpeakPriority.LOW.weight)
    }

    @Test
    fun blankTextGivesNoSegments() {
        assertTrue(SmartMultilingualVoiceEngine.segments("   ").isEmpty())
    }
}
