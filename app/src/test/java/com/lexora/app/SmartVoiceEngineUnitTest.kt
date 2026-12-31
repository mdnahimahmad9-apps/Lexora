package com.lexora.app

import com.lexora.app.voice.SmartMultilingualVoiceEngine
import com.lexora.app.voice.SpeakPriority
import com.lexora.app.voice.SystemTtsVoiceHelper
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

    @Test
    fun detectsMaleAndFemaleVoicesAcrossBanglaArabicEnglish() {
        // Bangla
        assertTrue(SystemTtsVoiceHelper.isMaleVoiceMeta("bn-bd-x-ban-local"))
        assertTrue(SystemTtsVoiceHelper.isMaleVoiceMeta("bn-in-x-bnm-local"))
        assertTrue(SystemTtsVoiceHelper.isMaleVoiceMeta("bn-in-x-bny-network"))
        assertTrue(SystemTtsVoiceHelper.isFemaleVoiceMeta("bn-bd-x-bng-local"))
        assertFalse(SystemTtsVoiceHelper.isMaleVoiceMeta("bn-bd-x-bng-local"))
        assertTrue(SystemTtsVoiceHelper.isFemaleVoiceMeta("bn-in-x-bnf-local"))

        // Arabic
        assertTrue(SystemTtsVoiceHelper.isMaleVoiceMeta("ar-xa-x-ard-local"))
        assertTrue(SystemTtsVoiceHelper.isMaleVoiceMeta("ar-xa-x-are-network"))
        assertTrue(SystemTtsVoiceHelper.isFemaleVoiceMeta("ar-xa-x-arz-local"))
        assertFalse(SystemTtsVoiceHelper.isMaleVoiceMeta("ar-xa-x-arz-local"))

        // English
        assertTrue(SystemTtsVoiceHelper.isMaleVoiceMeta("en-us-x-iom-local"))
        assertTrue(SystemTtsVoiceHelper.isMaleVoiceMeta("en-us-x-tpd-local"))
        assertTrue(SystemTtsVoiceHelper.isMaleVoiceMeta("en-gb-x-gbd-local"))
        assertTrue(SystemTtsVoiceHelper.isFemaleVoiceMeta("en-us-x-sfg-local"))
        assertFalse(SystemTtsVoiceHelper.isMaleVoiceMeta("en-us-x-sfg-local"))
        assertTrue(SystemTtsVoiceHelper.isFemaleVoiceMeta("en-us-x-iob-local"))

        // Samsung TTS
        assertTrue(SystemTtsVoiceHelper.isMaleVoiceMeta("en-US-SMTm00"))
        assertTrue(SystemTtsVoiceHelper.isFemaleVoiceMeta("en-US-SMTf00"))
        assertFalse(SystemTtsVoiceHelper.isMaleVoiceMeta("en-US-SMTf00"))
    }

    @Test
    fun banglaOnlySwitchLeavesEnglishAndArabicOnSystemDefault() {
        assertEquals(
            SystemTtsVoiceHelper.VoiceSelectionMode.SYSTEM_DEFAULT,
            SystemTtsVoiceHelper.selectionModeFor("নতুন মেসেজ এসেছে", useSystemBanglaVoice = false)
        )
        assertEquals(
            SystemTtsVoiceHelper.VoiceSelectionMode.SYSTEM_DEFAULT,
            SystemTtsVoiceHelper.selectionModeFor("নতুন মেসেজ এসেছে", useSystemBanglaVoice = true)
        )
        // English and Arabic always follow System TTS regardless of Bangla switch.
        assertEquals(
            SystemTtsVoiceHelper.VoiceSelectionMode.SYSTEM_DEFAULT,
            SystemTtsVoiceHelper.selectionModeFor("New message arrived", useSystemBanglaVoice = false)
        )
        assertEquals(
            SystemTtsVoiceHelper.VoiceSelectionMode.SYSTEM_DEFAULT,
            SystemTtsVoiceHelper.selectionModeFor("صباح الخير", useSystemBanglaVoice = false)
        )
    }

    @Test
    fun banglaAndArabicPronunciationNormalizationIsSahih() {
        assertEquals(
            "আসসালামু আলাইকুম",
            TextNormalizer.normalizeForSpeech("আস্সালামুআলাইকুম")
        )
        assertEquals(
            "বিসমিল্লাহির রাহ\u200Cমানির রাহিম",
            TextNormalizer.normalizeForSpeech("বিসমিল্লাহীর রাহমানির রাহীম")
        )
        // Bangla virama + ZWJ conjunct (র‍্য) must stay intact.
        val rya = "র\u200D্য"
        assertTrue(TextNormalizer.normalizeForSpeech("${rya}াব").contains('\u200D'))
        // Arabic harakat preserved, tatweel stripped.
        val ar = TextNormalizer.normalizeForSpeech("بِسْمِ اللَّـــهِ")
        assertFalse(ar.contains('\u0640'))
        assertTrue(ar.contains('\u0650'))
    }
}
