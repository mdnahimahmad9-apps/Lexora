package com.lexora.app

import com.lexora.app.calendar.IslamicEventType
import com.lexora.app.calendar.IslamicReminderSettings
import com.lexora.app.calendar.IslamicSchedulePlanner
import com.lexora.app.calendar.OcrWordBox
import com.lexora.app.calendar.OnlineCalendarEngine
import com.lexora.app.calendar.RamadanCalendarEngine
import com.lexora.app.calendar.RamadanDay
import com.lexora.app.calendar.TripleCalendarEngine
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
    fun banglaAcademyCalendar_computesExactDatesAndLeapFalgun() {
        val pohela = TripleCalendarEngine.computeBanglaAcademyDate(LocalDate.of(2026, 4, 14))
        assertEquals(1, pohela.day)
        assertEquals(1, pohela.monthIndex)
        assertEquals(1433, pohela.year)
        assertEquals(31, pohela.daysInMonth)

        val todayDec = TripleCalendarEngine.computeBanglaAcademyDate(LocalDate.of(2026, 12, 13))
        assertEquals(28, todayDec.day)
        assertEquals(8, todayDec.monthIndex)
        assertEquals(1433, todayDec.year)
        assertEquals(30, todayDec.daysInMonth)

        val leapFalgun = TripleCalendarEngine.computeBanglaAcademyDate(LocalDate.of(2024, 3, 14))
        assertEquals(30, leapFalgun.day)
        assertEquals(11, leapFalgun.monthIndex)
        assertEquals(30, leapFalgun.daysInMonth)

        val normalFalgun = TripleCalendarEngine.computeBanglaAcademyDate(LocalDate.of(2025, 3, 14))
        assertEquals(29, normalFalgun.day)
        assertEquals(11, normalFalgun.monthIndex)
        assertEquals(29, normalFalgun.daysInMonth)
    }

    @Test
    fun ocrCalendarParser_extractsMonthYearAndLength() {
        val report = TripleCalendarEngine.parseOcrCalendarText(
            "December 2026\nSun Mon Tue Wed\n1 2 3 28 29 30 31"
        )
        assertEquals("December", report.detectedMonthName)
        assertEquals(2026, report.detectedYear)
        assertEquals(31, report.detectedMonthLength)
    }

    @Test
    fun ocrCalendarParser_recognizesBanglaAndArabicUnicodeMonthsAndDigits() {
        val mixedReport = TripleCalendarEngine.parseOcrCalendarText(
            "ডিসেম্বর ২০২৬ • অগ্রহায়ণ ১৪৩৩ • رجب ١٤٤٨\n১ ২ ৩ ২৮ ২৯ ৩০"
        )
        assertTrue(mixedReport.detectedMonthName.contains("অগ্রহায়ণ"))
        assertTrue(mixedReport.detectedMonthName.contains("رجب"))
        assertEquals(2026, mixedReport.detectedYear)
        assertEquals(30, mixedReport.detectedMonthLength)

        val arabicOnlyReport = TripleCalendarEngine.parseOcrCalendarText(
            "رجب ١٤٤٨\n١ ٢ ٣ ٢٨ ٢٩"
        )
        assertEquals("رجب", arabicOnlyReport.detectedMonthName)
        assertEquals(1448, arabicOnlyReport.detectedYear)
        assertEquals(29, arabicOnlyReport.detectedMonthLength)
    }

    @Test
    fun ocrGridParser_mapsTripleColumnsAndFillsWholeMonth() {
        val text = "December 2026\n17 3 8 18 4 9\n19 5 10 20 6 11\n21 7 12 22 8 13"
        val grid = TripleCalendarEngine.parseCalendarGridOverrides(text, LocalDate.of(2026, 12, 18))
        val d17 = grid["2026-12-17"]
        assertNotNull(d17)
        assertEquals(3, d17!!.bnDay!!)
        assertEquals(8, d17.arDay!!)
        assertTrue(grid.size >= 28)
        val today = grid["2026-12-18"]
        assertNotNull(today)
        assertEquals(4, today!!.bnDay!!)
        assertEquals(9, today.arDay!!)
    }

    @Test
    fun ocrGridParser_readsBanglaMonthPage() {
        val text = "পৌষ ১৪৩৩\n" + (1..30).joinToString("\n") { it.toString() }
        val grid = TripleCalendarEngine.parseCalendarGridOverrides(text, LocalDate.of(2026, 12, 18))
        val d18 = grid["2026-12-18"]
        assertNotNull(d18)
        assertEquals(4, d18!!.bnDay!!)
        assertEquals("পৌষ", d18.bnMonth)
    }

    @Test
    fun closedDomainVoiceRouter_handlesCalendarAndBlocksExternalChatter() {
        assertEquals(
            VoiceSlot.CAL_ARABIC,
            ClosedDomainVoiceRouter.classifySpokenText("অরিওন আজ আরবি কত তারিখ", requireWakeWord = true)
        )
        assertEquals(VoiceSlot.CAL_BANGLA, ClosedDomainVoiceRouter.classifySpokenText("আজ বাংলা কত তারিখ"))
        assertEquals(VoiceSlot.CAL_ENGLISH, ClosedDomainVoiceRouter.classifySpokenText("ইংরেজি কত তারিখ"))
        assertEquals(VoiceSlot.CAL_MONTH_DAYS, ClosedDomainVoiceRouter.classifySpokenText("এই মাস কত দিনের ২৮ না ৩০"))
        assertEquals(VoiceSlot.CAL_WEEKDAY, ClosedDomainVoiceRouter.classifySpokenText("আজ কী বার"))
        assertEquals(VoiceSlot.APP_FINANCE, ClosedDomainVoiceRouter.classifySpokenText("আজকে বিকাশে কত টাকা"))

        assertNull(ClosedDomainVoiceRouter.classifySpokenText("বাইরে বৃষ্টি হচ্ছে কিনা ইউটিউব এ দেখো"))
        assertNull(ClosedDomainVoiceRouter.classifySpokenText("আজকের খবর কী"))
        assertNull(ClosedDomainVoiceRouter.classifySpokenText("hello friend how are you"))
        assertNull(ClosedDomainVoiceRouter.classifySpokenText("বাংলা কত তারিখ", requireWakeWord = true))

        assertEquals(VoiceSlot.RAMADAN_ALL, ClosedDomainVoiceRouter.classifySpokenText("রমজান ক্যালেন্ডার বল"))
        assertEquals(VoiceSlot.RAMADAN_ALL, ClosedDomainVoiceRouter.classifySpokenText("Ramadan calendar"))
        assertEquals(VoiceSlot.RAMADAN_SEHRI, ClosedDomainVoiceRouter.classifySpokenText("আজ সেহরি কখন"))
        assertEquals(VoiceSlot.RAMADAN_IFTAR, ClosedDomainVoiceRouter.classifySpokenText("আজ ইফতার কখন"))
        assertEquals(VoiceSlot.RAMADAN_IFTAR, ClosedDomainVoiceRouter.classifySpokenText("today iftar time"))
    }

    @Test
    fun ramadanCalendarParser_readsCsvJsonAndOcrRows() {
        val csv = "date,sehri,iftar\n2027-02-18,05:12,17:45\n2027-02-19,05:11,17:46"
        val fromCsv = RamadanCalendarEngine.parseRamadanText(csv, LocalDate.of(2027, 2, 1))
        assertEquals(2, fromCsv.size)
        assertEquals(1, fromCsv[0].ramadanDay)
        assertEquals("2027-02-18", fromCsv[0].isoDate)
        assertEquals("05:12", fromCsv[0].sehri)
        assertEquals("17:45", fromCsv[0].iftar)
        assertEquals(2, fromCsv[1].ramadanDay)

        val json = """[{"day":1,"date":"2027-02-18","sehri":"5:12 AM","iftar":"5:45 PM"}]"""
        val fromJson = RamadanCalendarEngine.parseRamadanText(json)
        assertEquals(1, fromJson.size)
        assertEquals("05:12", fromJson[0].sehri)
        assertEquals("17:45", fromJson[0].iftar)

        val ocr = "Ramadan Calendar February 2027\n1 18 05:12 17:45\n2 19 05:11 17:46"
        val fromOcr = RamadanCalendarEngine.parseRamadanText(ocr, LocalDate.of(2027, 2, 1))
        assertEquals(2, fromOcr.size)
        assertEquals("2027-02-18", fromOcr[0].isoDate)
        assertEquals("2027-02-19", fromOcr[1].isoDate)
        assertEquals("05:12", fromOcr[0].sehri)
        assertEquals("17:46", fromOcr[1].iftar)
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
    fun closedDomainVoiceRouter_handlesPrayerAndIslamicReminderCommands() {
        assertEquals(VoiceSlot.PRAYER_TIMES, ClosedDomainVoiceRouter.classifySpokenText("আজ নামাজের সময় বল"))
        assertEquals(VoiceSlot.PRAYER_TIMES, ClosedDomainVoiceRouter.classifySpokenText("ফজর কখন"))
        assertEquals(VoiceSlot.PRAYER_TIMES, ClosedDomainVoiceRouter.classifySpokenText("today prayer time"))
        assertEquals(VoiceSlot.ISLAMIC_REMINDERS_OFF, ClosedDomainVoiceRouter.classifySpokenText("ইসলামিক রিমাইন্ডার বন্ধ কর"))
        assertEquals(VoiceSlot.ISLAMIC_REMINDERS_ON, ClosedDomainVoiceRouter.classifySpokenText("নামাজ রিমাইন্ডার চালু কর"))
    }

    @Test
    fun islamicPlanner_buildsSehriIftarAndPrayerEvents() {
        val day = LocalDate.of(2027, 2, 18)
        val ramadan = RamadanDay(1, day.toString(), "05:12", "17:45")
        val settings = IslamicReminderSettings(isBangla = true)
        val events = IslamicSchedulePlanner.dayEvents(day, ramadan, IslamicSchedulePlanner.defaultPrayers, settings)

        val sehriStart = events.first { it.type == IslamicEventType.SEHRI_START }
        assertEquals(day.atTime(3, 42), sehriStart.triggerAt)
        assertEquals(IslamicSchedulePlanner.AR_SUHOOR, sehriStart.segments.first().text)
        assertEquals("ar", sehriStart.segments.first().lang)
        assertTrue(sehriStart.segments.last().text.contains("সেহরির সময় এখন শুরু"))

        val ticks = events.filter { it.type == IslamicEventType.SEHRI_TICK }
        assertEquals(5, ticks.size)
        assertTrue(ticks.all { it.segments.first().lang == "bn" })
        assertTrue(ticks.last().segments.first().text.contains("পনেরো মিনিট"))

        val sehriEnd = events.first { it.type == IslamicEventType.SEHRI_END }
        assertEquals(day.atTime(5, 12), sehriEnd.triggerAt)
        assertTrue(sehriEnd.segments.first().text.contains("মসজিদে"))

        assertEquals(day.atTime(16, 45), events.first { it.type == IslamicEventType.IFTAR_ONE_HOUR }.triggerAt)
        assertEquals(day.atTime(17, 15), events.first { it.type == IslamicEventType.IFTAR_HALF_HOUR }.triggerAt)
        val iftar = events.first { it.type == IslamicEventType.IFTAR_TIME }
        assertEquals(day.atTime(17, 45), iftar.triggerAt)
        assertEquals("ar", iftar.segments.first().lang)
        assertTrue(iftar.segments.first().text.contains("ذَهَبَ"))
        assertTrue(iftar.segments.last().text.contains("মসজিদে"))

        assertEquals(5, events.count { it.type == IslamicEventType.PRAYER_BEFORE })
        assertEquals(5, events.count { it.type == IslamicEventType.PRAYER_TIME })
        assertEquals(5, events.count { it.type == IslamicEventType.PRAYER_AFTER })
        val fajrBefore = events.first { it.type == IslamicEventType.PRAYER_BEFORE && it.triggerAt.toLocalTime() == LocalTime.of(4, 45) }
        assertEquals("ar", fajrBefore.segments.first().lang)

        val friday = LocalDate.of(2027, 2, 19)
        val fridayEvents = IslamicSchedulePlanner.dayEvents(friday, null, IslamicSchedulePlanner.defaultPrayers, settings)
        val jumua = fridayEvents.first { it.type == IslamicEventType.PRAYER_TIME && it.triggerAt.hour == 13 }
        assertTrue(jumua.segments.last().text.contains("জুমা"))
    }

    @Test
    fun islamicPlanner_respectsOffToggles() {
        val day = LocalDate.of(2027, 2, 18)
        val ramadan = RamadanDay(1, day.toString(), "05:12", "17:45")
        val off = IslamicReminderSettings(
            sehriDuaEnabled = false,
            sehriCountdownEnabled = false,
            sehriEndEnabled = false,
            iftarBeforeEnabled = false,
            iftarTimeEnabled = false,
            namazEnabled = false
        )
        assertTrue(IslamicSchedulePlanner.dayEvents(day, ramadan, IslamicSchedulePlanner.defaultPrayers, off).isEmpty())
    }

    @Test
    fun prismSystemTabs_containAllTenDisciplinedSystems() {
        val tabs = LexoraSystemTab.entries
        assertEquals(10, tabs.size)
        assertEquals(10, tabs.map { it.titleEn }.distinct().size)
        assertEquals(10, tabs.map { it.titleBn }.distinct().size)
        assertTrue(tabs.contains(LexoraSystemTab.RAMADAN))
    }

    private fun decCalendarText(swapSmallColumns: Boolean = false): String {
        // Real printed calendar mapping: 1 Dec 2026 starts on Tuesday.
        // Bangla: 1-15 Dec = 16..30 Agrahayan, 16-31 Dec = 1..16 Poush.
        // Hijri: 1-10 Dec = 20..29 Jumada al-Akhirah, 11-31 Dec = 1..21 Rajab.
        fun bnDay(day: Int): Int = if (day <= 15) day + 15 else day - 15
        fun arDay(day: Int): Int = if (day <= 10) day + 19 else day - 10
        val sb = StringBuilder()
        sb.appendLine("DECEMBER 2026")
        sb.appendLine("SUN MON TUE WED THU FRI SAT")
        var firstWeekday = 2 // Tuesday (SUN=0)
        var day = 1
        while (day <= 31) {
            val row = ArrayList<String>()
            for (col in 0..6) {
                if (day == 1 && col < firstWeekday) continue
                if (day > 31) break
                val small1 = bnDay(day)
                val small2 = arDay(day)
                if (swapSmallColumns) row.add("$day $small2 $small1") else row.add("$day $small1 $small2")
                day++
            }
            sb.appendLine(row.joinToString("  "))
            firstWeekday = 0
        }
        return sb.toString()
    }

    @Test
    fun printedCalendar_ocrGridMapsBanglaAndHijriColumnsSeparately() {
        val grid = TripleCalendarEngine.parseCalendarGridOverrides(decCalendarText(), LocalDate.of(2026, 12, 19))
        val dec19 = grid["2026-12-19"]
        assertNotNull(dec19)
        assertEquals(4, dec19!!.bnDay)
        assertEquals("পৌষ", dec19.bnMonth)
        assertEquals(9, dec19.arDay)
        assertEquals("রজব", dec19.arMonth)

        val dec1 = grid["2026-12-01"]!!
        assertEquals(16, dec1.bnDay)
        assertEquals(20, dec1.arDay)
        val dec16 = grid["2026-12-16"]!!
        assertEquals(1, dec16.bnDay)
        assertEquals("পৌষ", dec16.bnMonth)
        assertEquals(6, dec16.arDay)

        // Whole month must be filled, not only the OCR-read rows.
        assertEquals(31, grid.keys.count { it.startsWith("2026-12-") })
        // No day may exceed its month length.
        assertTrue(grid.values.all { (it.bnDay ?: 1) in 1..31 && (it.arDay ?: 1) in 1..30 })
    }

    @Test
    fun printedCalendar_swappedSmallColumnsAreCorrected() {
        val grid = TripleCalendarEngine.parseCalendarGridOverrides(decCalendarText(swapSmallColumns = true), LocalDate.of(2026, 12, 19))
        val dec19 = grid["2026-12-19"]!!
        assertEquals(4, dec19.bnDay)
        assertEquals(9, dec19.arDay)
        val dec11 = grid["2026-12-11"]!!
        assertEquals(1, dec11.arDay)
        assertEquals("রজব", dec11.arMonth)
    }

    private fun enDigit(n: Int): String = n.toString()
    private fun bnDigit(n: Int): String = n.toString().map { "০১২৩৪৫৬৭৮৯"[it - '0'] }.joinToString("")
    private fun arDigit(n: Int): String = n.toString().map { "٠١٢٣٤٥٦٧٨٩"[it - '0'] }.joinToString("")

    /** Builds words with pixel boxes like a real printed December 2026 calendar (English left, small days right). */
    private fun decCalendarWords(arabicDayOverride: Pair<Int, Int>? = null): List<OcrWordBox> {
        val words = ArrayList<OcrWordBox>()
        words.add(OcrWordBox("DECEMBER", 20, 4, 200, 34, 92f))
        words.add(OcrWordBox("2026", 220, 4, 300, 34, 95f))
        words.add(OcrWordBox("পৌষ", 360, 4, 420, 34, 85f))
        words.add(OcrWordBox("رجب", 460, 4, 520, 34, 85f))
        fun bnDay(day: Int): Int = if (day <= 15) day + 15 else day - 15
        fun arDay(day: Int): Int = if (day <= 10) day + 19 else day - 10
        var firstWeekday = 2 // 1 Dec 2026 = Tuesday (SUN=0)
        var day = 1
        var row = 0
        while (day <= 31) {
            var col = if (row == 0) firstWeekday else 0
            while (col <= 6 && day <= 31) {
                val x0 = col * 200
                val y0 = 80 + row * 140
                val arPrinted = if (arabicDayOverride?.first == day) arabicDayOverride.second else arDay(day)
                words.add(OcrWordBox(enDigit(day), x0 + 30, y0 + 20, x0 + 95, y0 + 75, 94f))
                words.add(OcrWordBox(bnDigit(bnDay(day)), x0 + 115, y0 + 52, x0 + 155, y0 + 92, 86f))
                words.add(OcrWordBox(arDigit(arPrinted), x0 + 175, y0 + 52, x0 + 215, y0 + 92, 84f))
                day++
                col++
            }
            firstWeekday = 0
            row++
        }
        return words.shuffled(java.util.Random(7))
    }

    @Test
    fun printedCalendar_spatialReaderPairsEachCellAndFindsArabic9() {
        val raw = "DECEMBER 2026\nপৌষ ১৪৩৩\nرجب ১৪৪৮"
        val grid = TripleCalendarEngine.parseCalendarSpatialOverrides(decCalendarWords(), raw, LocalDate.of(2026, 12, 19))
        val dec19 = grid["2026-12-19"]
        assertNotNull(dec19)
        assertEquals(4, dec19!!.bnDay)
        assertEquals("পৌষ", dec19.bnMonth)
        assertEquals(9, dec19.arDay)
        assertEquals("রজব", dec19.arMonth)
        assertEquals(31, grid.keys.count { it.startsWith("2026-12-") })

        val dec11 = grid["2026-12-11"]!!
        assertEquals(1, dec11.arDay)
        assertEquals("রজব", dec11.arMonth)
    }

    @Test
    fun printedCalendar_spatialReaderFixesMisreadArabic10ForDay19() {
        val raw = "DECEMBER 2026\nপৌষ ১৪৩৩\nرجب ১৪৪৮"
        // Simulate OCR reading the Arabic 9 of 19 Dec as 10; the sequence check must reject it
        // and the month-wide -1 anchor offset must fill 9 again.
        val grid = TripleCalendarEngine.parseCalendarSpatialOverrides(
            decCalendarWords(arabicDayOverride = 19 to 10), raw, LocalDate.of(2026, 12, 19)
        )
        val dec19 = grid["2026-12-19"]!!
        assertEquals(4, dec19.bnDay)
        assertEquals(9, dec19.arDay)
    }

    @Test
    fun onlineCalendar_parsesBangladeshDateFor19December2026() {
        val json = """{"date":"2026-12-19","bengali":{"year":1433,"month":9,"day":4},"hijri":{"year":1448,"month":7,"day":9}}"""
        val parsed = OnlineCalendarEngine.parseResponse(json, "2026-12-19")
        assertNotNull(parsed)
        assertEquals(4, parsed!!.bnDay)
        assertEquals(9, parsed.bnMonthIndex)
        assertEquals(1433, parsed.bnYear)
        assertEquals(9, parsed.arDay)
        assertEquals(7, parsed.arMonthIndex)
        assertEquals(1448, parsed.arYear)
        assertNull(OnlineCalendarEngine.parseResponse(json, "2026-12-20"))
        assertNull(OnlineCalendarEngine.parseResponse("not json", "2026-12-19"))
    }

    @Test
    fun importedGrid_singleWrongDayIsDroppedBeforeSaving() {
        val base = LinkedHashMap<String, com.lexora.app.calendar.CustomDateOverride>()
        for (day in 1..31) {
            val date = LocalDate.of(2026, 12, day)
            val bn = if (day <= 15) day + 15 else day - 15
            val ar = if (day <= 10) day + 19 else day - 10
            base[date.toString()] = com.lexora.app.calendar.CustomDateOverride(
                isoDate = date.toString(),
                bnDay = if (day == 10) 27 else bn, // one misread Bangla day
                arDay = ar
            )
        }
        val clean = TripleCalendarEngine.sanitizeImportedGrid(base)
        assertNull(clean["2026-12-10"]!!.bnDay)
        assertEquals(24, clean["2026-12-09"]!!.bnDay)
        assertEquals(26, clean["2026-12-11"]!!.bnDay)
    }

    @Test
    fun importedGrid_swappedColumnsAreSwappedBack() {
        val base = LinkedHashMap<String, com.lexora.app.calendar.CustomDateOverride>()
        for (day in 1..31) {
            val date = LocalDate.of(2026, 12, day)
            val bn = if (day <= 15) day + 15 else day - 15
            val ar = if (day <= 10) day + 19 else day - 10
            base[date.toString()] = com.lexora.app.calendar.CustomDateOverride(
                isoDate = date.toString(),
                bnDay = ar,
                arDay = bn
            )
        }
        val clean = TripleCalendarEngine.sanitizeImportedGrid(base)
        assertEquals(4, clean["2026-12-19"]!!.bnDay)
        assertEquals(9, clean["2026-12-19"]!!.arDay)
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
