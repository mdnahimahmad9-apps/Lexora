package com.lexora.app

import com.lexora.app.books.BookReasoner
import com.lexora.app.books.BookSanitizer
import com.lexora.app.books.HashingEmbedder
import com.lexora.app.calendar.CalendarGridParser
import com.lexora.app.calendar.OcrToken
import com.lexora.app.calendar.TripleDateEngine
import com.lexora.app.voice.SpeechLang
import com.lexora.app.voice.TextNormalizer
import com.lexora.app.voice.TtsScriptRouter
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate

class LexoraCoreUnitTest {

    // ---------- Script router ----------

    @Test
    fun mixedSentenceSplitsByScript() {
        val chunks = TtsScriptRouter.split("Hello, আমি বাংলায় বলছি, وأنا أتكلم العربية. 25 December 2026")
        assertEquals(SpeechLang.ENGLISH, chunks.first().lang)
        assertTrue(chunks.any { it.lang == SpeechLang.BANGLA && it.text.contains("বাংলায়") })
        val arabic = chunks.first { it.lang == SpeechLang.ARABIC }
        assertTrue(arabic.text.contains("العربية"))
        assertFalse("digits after Arabic must not stay in the Arabic chunk", arabic.text.contains("25"))
        val last = chunks.last()
        assertEquals(SpeechLang.ENGLISH, last.lang)
        assertTrue(last.text.contains("25 December 2026"))
    }

    @Test
    fun banglaOnlyAndArabicOnly() {
        val bn = TtsScriptRouter.split("আজ শুক্রবার।")
        assertEquals(1, bn.size)
        assertEquals(SpeechLang.BANGLA, bn[0].lang)
        val ar = TtsScriptRouter.split("اليوم يوم الجمعة")
        assertEquals(1, ar.size)
        assertEquals(SpeechLang.ARABIC, ar[0].lang)
        assertEquals(SpeechLang.BANGLA, TtsScriptRouter.detectPrimary("বাংলা এবং English"))
    }

    @Test
    fun digitsWithoutLettersDefaultToEnglish() {
        val chunks = TtsScriptRouter.split("12345")
        assertEquals(1, chunks.size)
        assertEquals(SpeechLang.ENGLISH, chunks[0].lang)
    }

    // ---------- Text normalizer ----------

    @Test
    fun nfcJoinsBrokenBanglaVowelSign() {
        val broken = "\u09C7\u09BE" // ে + া
        assertEquals("\u09CB", TextNormalizer.nfcNormalize(broken))
    }

    @Test
    fun arabicRunIsIsolated() {
        val shielded = TextNormalizer.shieldArabic("আজ ১৫ رجب، Hello world")
        assertTrue(shielded.contains("\u2067"))
        assertTrue(shielded.contains("\u2069"))
        assertTrue(shielded.indexOf('\u2067') < shielded.indexOf("رجب"))
        assertTrue(shielded.indexOf('\u2069') > shielded.indexOf("رجب"))
    }

    @Test
    fun abbreviationAndCurrencyExpansion() {
        val expanded = TextNormalizer.normalizeForSpeech("Dr. Karim paid ৳500 at 10:30")
        assertTrue(expanded.contains("Doctor Karim"))
        assertTrue(expanded.contains("টাকা"))
        assertFalse(expanded.contains("৳"))
    }

    // ---------- Bangla / Hijri date maths ----------

    @Test
    fun banglaAcademyAnchors() {
        val b1 = TripleDateEngine.banglaDate(LocalDate.of(2026, 4, 14))
        assertEquals(1433, b1.year)
        assertEquals(0, b1.monthIndex)
        assertEquals(1, b1.day)

        val b2 = TripleDateEngine.banglaDate(LocalDate.of(2026, 12, 16))
        assertEquals(1433, b2.year)
        assertEquals(8, b2.monthIndex) // Poush
        assertEquals(1, b2.day)

        val b3 = TripleDateEngine.banglaDate(LocalDate.of(2026, 12, 22))
        assertEquals(1433, b3.year)
        assertEquals(8, b3.monthIndex)
        assertEquals(7, b3.day)

        val b4 = TripleDateEngine.banglaDate(LocalDate.of(2026, 2, 21))
        assertEquals(1432, b4.year)
        assertEquals(10, b4.monthIndex) // Falgun
        assertEquals(8, b4.day)

        val b5 = TripleDateEngine.banglaDate(LocalDate.of(2026, 3, 26))
        assertEquals(1432, b5.year)
        assertEquals(11, b5.monthIndex) // Choitro
        assertEquals(12, b5.day)
    }

    @Test
    fun falgunLengthFollowsLeapYear() {
        // Bangla year 1430 contains 29 Feb 2024 -> Falgun has 30 days.
        assertEquals(30, TripleDateEngine.banglaMonthLength(1430, 10))
        assertEquals(29, TripleDateEngine.banglaMonthLength(1431, 10))
        assertEquals(31, TripleDateEngine.banglaMonthLength(1433, 0))
    }

    @Test
    fun banglaConversionRoundTrip() {
        val samples = listOf(
            LocalDate.of(2026, 1, 1), LocalDate.of(2026, 3, 14), LocalDate.of(2026, 4, 13),
            LocalDate.of(2026, 4, 14), LocalDate.of(2026, 7, 31), LocalDate.of(2026, 12, 31),
            LocalDate.of(2024, 2, 29), LocalDate.of(2028, 2, 29)
        )
        for (d in samples) {
            val b = TripleDateEngine.banglaDate(d)
            val back = TripleDateEngine.fromBangla(b.year, b.monthIndex, b.day)
            assertEquals("round trip failed for $d -> $b", d, back)
        }
    }

    @Test
    fun hijriRoundTripAndOffset() {
        val d = LocalDate.of(2026, 12, 22)
        val h = TripleDateEngine.hijriDate(d)
        assertTrue(h.monthIndex in 0..11)
        assertTrue(h.day in 1..30)
        val back = TripleDateEngine.hijriToGregorian(h.year, h.monthIndex, h.day)
        assertEquals(d, back)
        val shifted = TripleDateEngine.hijriDate(d, 1)
        val base = TripleDateEngine.hijriDate(d.plusDays(1), 0)
        assertEquals(base.year, shifted.year)
        assertEquals(base.monthIndex, shifted.monthIndex)
        assertEquals(base.day, shifted.day)
    }

    @Test
    fun ordinals() {
        assertEquals("২৫শে", TripleDateEngine.banglaOrdinal(25))
        assertEquals("১লা", TripleDateEngine.banglaOrdinal(1))
        assertEquals("৪ঠা", TripleDateEngine.banglaOrdinal(4))
        assertEquals("১০ই", TripleDateEngine.banglaOrdinal(10))
        assertEquals("21st", TripleDateEngine.englishOrdinal(21))
        assertEquals("11th", TripleDateEngine.englishOrdinal(11))
    }

    @Test
    fun weekdayParsing() {
        assertEquals(java.time.DayOfWeek.FRIDAY, TripleDateEngine.parseWeekday("শুক্রবার"))
        assertEquals(java.time.DayOfWeek.SUNDAY, TripleDateEngine.parseWeekday("Sunday"))
        assertEquals(java.time.DayOfWeek.SATURDAY, TripleDateEngine.parseWeekday("السبت"))
    }

    // ---------- Calendar grid parser ----------

    private fun buildDecember2026Tokens(missingDay: Int? = null, redDay: Int = 25): List<OcrToken> {
        val tokens = ArrayList<OcrToken>()
        val w = 700f
        val h = 700f
        // Header
        tokens.add(OcrToken("December", 240f, 42f, 360f, 66f))
        tokens.add(OcrToken("2026", 370f, 42f, 430f, 66f))
        tokens.add(OcrToken("অগ্রহায়ণ", 80f, 80f, 170f, 102f))
        tokens.add(OcrToken("পৌষ", 230f, 80f, 280f, 102f))
        tokens.add(OcrToken("জমাদিউস", 390f, 80f, 470f, 102f))
        tokens.add(OcrToken("সানি", 475f, 80f, 510f, 102f))
        tokens.add(OcrToken("رجب", 560f, 80f, 610f, 102f))

        val cellH = 68f
        val startY = 180f
        // Saturday-first grid; 1 Dec 2026 is Tuesday -> column index 3.
        for (day in 1..31) {
            if (day == missingDay) continue
            val date = LocalDate.of(2026, 12, day)
            val triple = TripleDateEngine.triple(date)
            val cell = 3 + (day - 1)
            val col = cell % 7
            val row = cell / 7
            val cx = col * 100f + 50f
            val cy = startY + row * cellH + 26f
            val engHighlight = day == redDay
            tokens.add(OcrToken(day.toString(), cx - 9f, cy - 20f, cx + 14f, cy + 6f, isRed = engHighlight))
            tokens.add(
                OcrToken(
                    TripleDateEngine.toBanglaDigits(triple.bangla.day),
                    cx - 26f, cy + 9f, cx - 8f, cy + 22f
                )
            )
            tokens.add(
                OcrToken(
                    TripleDateEngine.toArabicIndicDigits(triple.hijri.day),
                    cx + 4f, cy + 9f, cx + 22f, cy + 22f
                )
            )
        }
        // Legend for the red holiday
        tokens.add(OcrToken("২৫", 60f, 646f, 82f, 664f))
        tokens.add(OcrToken("ডিসেম্বর", 88f, 646f, 160f, 664f))
        tokens.add(OcrToken("বড়দিন", 168f, 646f, 226f, 664f))
        return tokens
    }

    @Test
    fun gridParserReadsTripleDatesMonthsAndHoliday() {
        val result = CalendarGridParser.parse(buildDecember2026Tokens(), 700f, 700f, 0, 2026)
        assertEquals(2026, result.year)
        assertEquals(12, result.month)
        assertEquals("December", result.englishMonthLabel)
        assertEquals(listOf(7, 8), result.banglaMonthsFound)
        assertEquals(listOf(5, 6), result.hijriMonthsFound)
        assertEquals(31, result.days.size)

        val dec16 = result.days.first { it.date == LocalDate.of(2026, 12, 16) }
        assertEquals(1, dec16.banglaDay)
        assertEquals(8, dec16.banglaMonthIndex) // Poush starts here
        assertEquals(1433, dec16.banglaYear)
        assertEquals("ocr", dec16.source)

        val dec15 = result.days.first { it.date == LocalDate.of(2026, 12, 15) }
        assertEquals(7, dec15.banglaMonthIndex) // Ogrohayon before the switch
        assertEquals(30, dec15.banglaDay)

        val dec22 = result.days.first { it.date == LocalDate.of(2026, 12, 22) }
        assertEquals(7, dec22.banglaDay)
        assertEquals(8, dec22.banglaMonthIndex)

        val dec25 = result.days.first { it.date == LocalDate.of(2026, 12, 25) }
        assertTrue(dec25.isHoliday)
        assertEquals("বড়দিন", dec25.holidayName)
        assertEquals(TripleDateEngine.hijriDate(LocalDate.of(2026, 12, 25)).day, dec25.hijriDay)
        assertEquals(TripleDateEngine.hijriDate(LocalDate.of(2026, 12, 25)).monthIndex, dec25.hijriMonthIndex)

        val dec31 = result.days.first { it.date == LocalDate.of(2026, 12, 31) }
        assertEquals(TripleDateEngine.toBanglaDigits(0).length, 1) // sanity
        assertEquals(TripleDateEngine.banglaDate(LocalDate.of(2026, 12, 31)).day, dec31.banglaDay)
    }

    @Test
    fun gridParserSelfHealsMissingDayAndKeepsPrintedValues() {
        val result = CalendarGridParser.parse(buildDecember2026Tokens(missingDay = 10), 700f, 700f, 0, 2026)
        assertEquals(31, result.days.size)
        val healed = result.days.first { it.date == LocalDate.of(2026, 12, 10) }
        assertEquals("auto", healed.source)
        assertTrue(healed.confidence < 0.8f)
        val expected = TripleDateEngine.triple(LocalDate.of(2026, 12, 10))
        assertEquals(expected.bangla.day, healed.banglaDay)
        assertEquals(expected.hijri.day, healed.hijriDay)
        // Printed cells stay OCR values
        assertEquals("ocr", result.days.first { it.date == LocalDate.of(2026, 12, 16) }.source)
        assertTrue(result.warnings.any { it.contains("healed") })
    }

    @Test
    fun gridParserRejectsEmptyInput() {
        val result = CalendarGridParser.parse(emptyList(), 700f, 700f)
        assertTrue(result.days.isEmpty())
        assertTrue(result.warnings.isNotEmpty())
    }

    // ---------- Books ----------

    @Test
    fun hashingEmbeddingPrefersRelatedText() {
        val q = HashingEmbedder.embed("নদী কোথা থেকে শুরু হয়েছে")
        val related = HashingEmbedder.embed("এই নদীটি উত্তর থেকে শুরু হয়েছে এবং দক্ষিণে বয়ে গেছে")
        val unrelated = HashingEmbedder.embed("কম্পিউটার প্রোগ্রামিং ভাষা অনেক ধরনের হয়")
        assertTrue(HashingEmbedder.cosine(q, related) > HashingEmbedder.cosine(q, unrelated))
        assertTrue(HashingEmbedder.cosine(q, related) > 0.1f)
    }

    @Test
    fun quantisedVectorsRoundTrip() {
        val v = HashingEmbedder.embed("আজ শুক্রবার আকাশ পরিষ্কার")
        val bytes = HashingEmbedder.toBytes(v)
        val back = HashingEmbedder.fromBytes(bytes)
        assertEquals(v.size, back.size)
        assertTrue(HashingEmbedder.cosine(v, back) > 0.97f)
    }

    @Test
    fun sanitizerFixesUnicodeAndKeepsArabicHarakat() {
        val raw = "ব\u09C7\u09BEই ওয়েব\u200Bসাইট"
        val clean = BookSanitizer.sanitize(raw)
        assertTrue(clean.contains("ব\u09CBই"))
        assertFalse(clean.contains("\u200B"))
        val arabic = "بِسْمِ اللَّهِ الرَّحْمَٰنِ الرَّحِيمِ"
        assertEquals(arabic, BookSanitizer.sanitize(arabic))
        assertFalse(BookSanitizer.looksLikeLegacyBijoy("This is a normal English book."))
        assertTrue(BookSanitizer.sanitize("Avwg eB cwo").isNotEmpty())
    }

    @Test
    fun sentencePickerChoosesRelevantSentence() {
        val text = "আকাশ আজ নীল। নদীটি উত্তর থেকে শুরু হয়েছে এবং দক্ষিণে বয়ে গেছে। কম্পিউটার দ্রুত হিসাব করে।"
        val picked = BookReasoner.pickSentences(text, "নদী কোথা থেকে শুরু", 60)
        assertTrue(picked.contains("নদীটি"))
        assertFalse(picked.contains("কম্পিউটার"))
    }

    @Test
    fun bookQuestionCleanerRemovesCommands() {
        val cleaned = BookReasoner.cleanQuestion("বই থেকে বলো নদীটি কোথা থেকে শুরু হয়েছে?")
        assertFalse(cleaned.contains("বই থেকে"))
        assertTrue(cleaned.contains("নদীটি"))
    }

    @Test
    fun banglaDigitsHelpers() {
        assertEquals("১২৩", TripleDateEngine.toBanglaDigits(123))
        assertEquals("١٢٣", TripleDateEngine.toArabicIndicDigits(123))
        assertEquals("123", TripleDateEngine.fromBanglaDigits("১২৩"))
        assertEquals("123", TripleDateEngine.fromArabicIndicDigits("١٢٣"))
    }
}
