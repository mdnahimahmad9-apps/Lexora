package com.lexora.app.textintegrity

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Locale

class TextIntegrityUnitTest {

    @Test
    fun nfcJoinsBrokenBanglaVowelSign() {
        val broken = "\u09C7\u09BE" // ে + া
        assertEquals("\u09CB", TextIntegrity.nfcNormalize(broken))
    }

    @Test
    fun contentDisplayPreservesHarakat() {
        val arabic = "بِسْمِ اللَّهِ الرَّحْمَٰنِ الرَّحِيمِ"
        val display = TextIntegrity.contentDisplay(arabic)
        // Harakat (Mn marks) are preserved in display text.
        assertTrue(display.any { Character.getType(it.code) == Character.NON_SPACING_MARK.toInt() })
        // Arabic run is wrapped with BiDi isolation.
        assertTrue(display.contains('\u2067'))
        assertTrue(display.contains('\u2069'))
    }

    @Test
    fun contentSearchStripsHarakat() {
        val arabic = "بِسْمِ اللَّهِ"
        val search = TextIntegrity.contentSearch(arabic)
        assertFalse(search.contains('\u0650')) // kasra stripped
        assertTrue(search.contains("بسم"))
    }

    @Test
    fun isolateArabicWrapsRuns() {
        val shielded = TextIntegrity.isolateArabic("আজ ১৫ رجب، Hello world")
        assertTrue(shielded.contains("\u2067"))
        assertTrue(shielded.contains("\u2069"))
        assertTrue(shielded.indexOf('\u2067') < shielded.indexOf("رجب"))
    }

    @Test
    fun legacyBanglaDetection() {
        assertFalse(TextIntegrity.isLegacyBangla("This is normal English."))
        assertTrue(TextIntegrity.isLegacyBangla("Avwg eB cwo"))
    }

    @Test
    fun legacyBanglaConversionNonEmpty() {
        val out = TextIntegrity.legacyBanglaToUtf8("Avwg eB cwo")
        assertTrue(out.isNotEmpty())
    }

    @Test
    fun graphemeSplitDoesNotBreakClusters() {
        val text = "ক্ষ"
        val graphemes = TextIntegrity.splitGraphemes(text)
        assertTrue(graphemes.isNotEmpty())
        assertEquals(text, graphemes.joinToString(""))
    }

    @Test
    fun sentenceSplitReturnsSentences() {
        val text = "আজ শুক্রবার। আগামীকাল শনিবার।"
        val s = TextIntegrity.splitSentences(text, Locale.forLanguageTag("bn"))
        assertTrue(s.size >= 1)
    }

    @Test
    fun mixedScriptDetection() {
        assertTrue(TextIntegrity.isMixed("Hello বাংলা"))
        assertFalse(TextIntegrity.isMixed("Hello world"))
    }

    @Test
    fun scriptOfBasic() {
        assertEquals(Script.BENGALI, TextIntegrity.scriptOf('ব'))
        assertEquals(Script.ARABIC, TextIntegrity.scriptOf('ب'))
        assertEquals(Script.LATIN, TextIntegrity.scriptOf('a'))
    }
}