package com.lexora.app

import com.lexora.app.data.LexoraDatabase
import com.lexora.app.data.LexoraPrefs
import com.lexora.app.engine.AdvancedTextProcessor
import com.lexora.app.engine.AutomationEngine
import com.lexora.app.engine.BanglaPronunciationNormalizer
import com.lexora.app.engine.BrandFamily
import com.lexora.app.engine.DeviceBrandEngine
import com.lexora.app.engine.DeviceTier
import com.lexora.app.security.LexoraHardwareCrypto
import com.lexora.app.ui.LexoraSystemTab
import com.lexora.app.voice.ClosedDomainVoiceRouter
import com.lexora.app.voice.NativeWakeBridge
import com.lexora.app.voice.VoiceSlot
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate
import java.time.LocalTime
import kotlin.math.abs
import kotlin.math.sqrt

class LexoraCoreUnitTest {

    private fun cosineSim(a: FloatArray, b: FloatArray): Float {
        var dot = 0f
        for (i in a.indices) dot += a[i] * b[i]
        return dot
    }

    @Test
    fun scamShield_flagsPhishingAndDomainSpoofing() {
        assertTrue(
            AdvancedTextProcessor.evaluateScamRisk(
                combinedLower = "your bkash account blocked verify http://bkash-bonus.xyz",
                extractedUrl = "http://bkash-bonus.xyz"
            )
        )
        assertTrue(
            AdvancedTextProcessor.evaluateScamRisk(
                combinedLower = "claim prize now http://192.168.0.10/win",
                extractedUrl = "http://192.168.0.10/win"
            )
        )
        assertTrue(
            AdvancedTextProcessor.evaluateScamRisk(
                combinedLower = "nagad reward offer http://bit.ly/fake123",
                extractedUrl = "http://bit.ly/fake123"
            )
        )
        assertTrue(
            AdvancedTextProcessor.evaluateScamRisk(
                combinedLower = "আপনার একাউন্ট বন্ধ হয়ে যাবে, পিন দিন",
                extractedUrl = ""
            )
        )
    }

    @Test
    fun scamShield_allowsLegitimateOtpAndOfficialDomains() {
        assertFalse(
            AdvancedTextProcessor.evaluateScamRisk(
                combinedLower = "your bkash otp is 482910. do not share otp or pin with anyone.",
                extractedUrl = ""
            )
        )
        assertFalse(
            AdvancedTextProcessor.evaluateScamRisk(
                combinedLower = "আপনার নগদ ওটিপি 554433, কাউকে শেয়ার করবেন না",
                extractedUrl = ""
            )
        )
        assertFalse(
            AdvancedTextProcessor.evaluateScamRisk(
                combinedLower = "bkash help https://www.bkash.com/help",
                extractedUrl = "https://www.bkash.com/help"
            )
        )
        assertFalse(
            AdvancedTextProcessor.evaluateScamRisk(
                combinedLower = "zoom meeting https://zoom.us/j/123456",
                extractedUrl = "https://zoom.us/j/123456",
                isMeetingUrl = true
            )
        )
    }

    @Test
    fun banglishConverter_translatesBanglishAndPreservesEnglishLoanwords() {
        val out = AdvancedTextProcessor.convertBanglishSentenceForTest(
            "bhai ami office theke bashay aschi"
        )
        assertTrue(out.contains("ভাই"))
        assertTrue(out.contains("আমি"))
        assertTrue(out.contains("office"))
        assertTrue(out.contains("থেকে"))
        assertTrue(out.contains("বাসায়"))
        assertTrue(out.contains("আসছি"))
    }

    @Test
    fun abbreviations_expandCleanly() {
        val out = AdvancedTextProcessor.convertBanglishSentenceForTest("OTW ASAP PLS")
        assertTrue(out.contains("On the way"))
        assertTrue(out.contains("As soon as possible"))
        assertTrue(out.contains("Please"))
    }

    @Test
    fun scriptSplitter_separatesEnglishAndBangla() {
        val segments = AdvancedTextProcessor.splitByScript(
            "Notification from bKash. আপনি টাকা পেয়েছেন"
        )
        assertEquals(2, segments.size)
        assertFalse(segments[0].isBangla)
        assertTrue(segments[1].isBangla)
    }

    @Test
    fun ftsQuerySanitizer_stripsSpecialOperatorsSafely() {
        assertEquals("bkash* 500*", LexoraDatabase.sanitizeFtsQuery("bkash' OR 500;"))
        assertEquals("", LexoraDatabase.sanitizeFtsQuery("--- !!!"))
    }

    @Test
    fun timeAndCryptoHelpers_workAccurately() {
        assertEquals("12:05 AM", LexoraPrefs.formatTime12h(0, 5))
        assertEquals("12:00 PM", LexoraPrefs.formatTime12h(12, 0))
        assertEquals("11:45 PM", LexoraPrefs.formatTime12h(23, 45))
        assertEquals("25:00", AutomationEngine.formatRemainingMs(25 * 60_000L))

        assertTrue(LexoraHardwareCrypto.isEncryptedBackupPayload("LEXORA_ENC_V2:salt:iv:data"))
        assertTrue(LexoraHardwareCrypto.isEncryptedBackupPayload("LEXORA_ENC_V1:salt:iv:data"))
        assertFalse(LexoraHardwareCrypto.isEncryptedBackupPayload("""{"plain":true}"""))

        val sensitive = byteArrayOf(11, 22, 33, 44)
        LexoraHardwareCrypto.zeroize(sensitive)
        assertTrue(sensitive.all { it == 0.toByte() })
    }

    @Test
    fun banglaPronunciationNormalizer_repairsBrokenUnicodeAndNumbers() {
        val broken = "ক\u09C7\u09BEথায় য\u09BC, ব\u09A1\u09BC বই-\nপড়া ৳2540 এবং 75% বা 01711000000"
        val norm = BanglaPronunciationNormalizer.normalizeUnicode(broken)
        assertTrue(norm.contains("কোথায়"))
        assertTrue(norm.contains("য়"))
        assertTrue(norm.contains("ড়"))
        assertTrue(norm.contains("বইপড়া"))

        val spoken = BanglaPronunciationNormalizer.prepareForTts(norm, isBanglaContext = true)
        assertTrue(spoken.contains("দুই হাজার পাঁচশো চল্লিশ"))
        assertTrue(spoken.contains("পঁচাত্তর শতাংশ"))
        assertTrue(spoken.contains("শূন্য এক সাত এক এক"))

        val safeCut = BanglaPronunciationNormalizer.truncateSafeAtWordBoundary("বাংলাদেশ আমাদের প্রিয় মাতৃভূমি", 18)
        assertEquals("বাংলাদেশ আমাদের", safeCut)
    }

    @Test
    fun prismSystemTabs_containAllTwelveDisciplinedSystems() {
        val tabs = LexoraSystemTab.entries
        assertEquals(12, tabs.size)
        assertEquals(12, tabs.map { it.titleEn }.distinct().size)
        assertEquals(12, tabs.map { it.titleBn }.distinct().size)
        assertTrue(tabs.contains(LexoraSystemTab.KNOWLEDGE))
        assertTrue(tabs.contains(LexoraSystemTab.CALENDAR))
        assertTrue(tabs.contains(LexoraSystemTab.RAMADAN))
        assertTrue(tabs.contains(LexoraSystemTab.APPEARANCE))
    }

    @Test
    fun brandEngine_resolvesAllMajorBrands() {
        assertEquals(BrandFamily.XIAOMI, DeviceBrandEngine.resolveBrand("Xiaomi", "Redmi"))
        assertEquals(BrandFamily.XIAOMI, DeviceBrandEngine.resolveBrand("Xiaomi", "POCO"))
        assertEquals(BrandFamily.SAMSUNG, DeviceBrandEngine.resolveBrand("samsung", "samsung"))
        assertEquals(BrandFamily.GOOGLE, DeviceBrandEngine.resolveBrand("Google", "google"))
        assertEquals(BrandFamily.ONEPLUS, DeviceBrandEngine.resolveBrand("OnePlus", "OnePlus"))
        assertEquals(BrandFamily.OPPO, DeviceBrandEngine.resolveBrand("OPPO", "OPPO"))
        assertEquals(BrandFamily.REALME, DeviceBrandEngine.resolveBrand("realme", "realme"))
        assertEquals(BrandFamily.VIVO, DeviceBrandEngine.resolveBrand("vivo", "iQOO"))
        assertEquals(BrandFamily.HUAWEI, DeviceBrandEngine.resolveBrand("HUAWEI", "HUAWEI"))
        assertEquals(BrandFamily.HONOR, DeviceBrandEngine.resolveBrand("HONOR", "HONOR"))
        assertEquals(BrandFamily.NOTHING, DeviceBrandEngine.resolveBrand("Nothing", "Nothing"))
        assertEquals(BrandFamily.MOTOROLA, DeviceBrandEngine.resolveBrand("motorola", "moto"))
        assertEquals(BrandFamily.OTHER, DeviceBrandEngine.resolveBrand("alps", "alps"))
    }

    @Test
    fun brandEngine_assignsPerformanceTier() {
        // Redmi Note 10: 6 GB RAM, 8 cores, Android 12 (API 31)
        assertEquals(DeviceTier.BALANCED, DeviceBrandEngine.resolveTier(5800, 8, 31))
        assertEquals(DeviceTier.LITE, DeviceBrandEngine.resolveTier(4096, 8, 31))
        assertEquals(DeviceTier.LITE, DeviceBrandEngine.resolveTier(6144, 4, 31))
        assertEquals(DeviceTier.FLAGSHIP, DeviceBrandEngine.resolveTier(12288, 8, 36))
    }

    @Test
    fun brandEngine_namesOsSkinPerBrand() {
        assertEquals(
            "MIUI V14.0.5.0",
            DeviceBrandEngine.resolveOsSkin(BrandFamily.XIAOMI, mapOf("ro.miui.ui.version.name" to "V14.0.5.0"), "12")
        )
        assertEquals(
            "HyperOS OS2.0",
            DeviceBrandEngine.resolveOsSkin(
                BrandFamily.XIAOMI,
                mapOf("ro.miui.ui.version.name" to "V14", "ro.mi.os.version.name" to "OS2.0"),
                "14"
            )
        )
        assertEquals(
            "One UI 6.1",
            DeviceBrandEngine.resolveOsSkin(BrandFamily.SAMSUNG, mapOf("ro.build.version.oneui" to "60100"), "14")
        )
        assertEquals(
            "OxygenOS 14.0",
            DeviceBrandEngine.resolveOsSkin(BrandFamily.ONEPLUS, mapOf("ro.build.version.oplusrom" to "14.0"), "14")
        )
        assertEquals(
            "ColorOS 14.0",
            DeviceBrandEngine.resolveOsSkin(BrandFamily.OPPO, mapOf("ro.build.version.oplusrom" to "14.0"), "14")
        )
        assertEquals(
            "HyperOS 2.0",
            DeviceBrandEngine.resolveOsSkin(BrandFamily.XIAOMI, mapOf("ro.mi.os.version.name" to "2.0"), "15")
        )
        assertEquals(
            "MagicOS 8.0",
            DeviceBrandEngine.resolveOsSkin(BrandFamily.HONOR, mapOf("ro.build.version.magic" to "8.0"), "14")
        )
        assertEquals(
            "Pixel Android 15",
            DeviceBrandEngine.resolveOsSkin(BrandFamily.GOOGLE, emptyMap(), "15")
        )
    }
}
