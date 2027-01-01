package com.lexora.app

import com.lexora.app.calendar.ApexCalendarEngine
import com.lexora.app.calendar.CalendarQuestionAnswerer
import com.lexora.app.calendar.GeminiCalendarVisionReader
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate

class CalendarVisionAndQaTest {

    private fun sampleDecember2026Json(): String = """
        ```json
        {
          "eng_year": 2026,
          "eng_month": 12,
          "bn_months": ["অগ্রহায়ণ", "পৌষ"],
          "hijri_months": ["জমাদিউস সানি", "রজব"],
          "holidays": [
            {"eng_day": 16, "name": "বিজয় দিবস"},
            {"eng_day": 25, "name": "বড়দিন"}
          ],
          "days": [
            {"eng_day": 1, "bn_day": 16, "bn_month": "অগ্রহায়ণ", "bn_year": 1433, "hijri_day": 20, "hijri_month": "জমাদিউস সানি", "hijri_year": 1448, "is_holiday": false},
            {"eng_day": 15, "bn_day": 30, "bn_month": "অগ্রহায়ণ", "bn_year": 1433, "hijri_day": 4, "hijri_month": "রজব", "hijri_year": 1448, "is_holiday": false},
            {"eng_day": 16, "bn_day": "১", "bn_month": "Poush", "bn_year": "১৪৩৩", "hijri_day": "٥", "hijri_month": "Rajab", "hijri_year": 1448},
            {"eng_day": 17, "bn_day": 2, "bn_month": "পৌষ", "bn_year": 1433, "hijri_day": 6, "hijri_month": "রজব", "hijri_year": 1448, "is_holiday": false},
            {"eng_day": 25, "bn_day": 10, "bn_month": "পৌষ", "bn_year": 1433, "hijri_day": 14, "hijri_month": "রজব", "hijri_year": 1448, "is_holiday": true, "holiday_name": "বড়দিন"},
            {"eng_day": 32, "bn_day": 17, "bn_month": "পৌষ", "bn_year": 1433, "hijri_day": 21, "hijri_month": "রজব", "hijri_year": 1448}
          ]
        }
        ```
    """.trimIndent()

    @Test
    fun banglaLeapYearUsesFalgunGregorianYear() {
        // 2024 is a leap year; Falgun 1430 falls in Feb-Mar 2024 and must have 30 days.
        val mar13_2024 = ApexCalendarEngine.banglaDate(2024, 3, 13)
        val mar14_2024 = ApexCalendarEngine.banglaDate(2024, 3, 14)
        assertEquals("30 Falgun 1430 on 2024-03-13", Triple(30, 10, 1430), mar13_2024)
        assertEquals("1 Choitro 1430 on 2024-03-14", Triple(1, 11, 1430), mar14_2024)

        // 2026 is not a leap year; Falgun 1432 has 29 days.
        val mar13_2026 = ApexCalendarEngine.banglaDate(2026, 3, 13)
        val mar14_2026 = ApexCalendarEngine.banglaDate(2026, 3, 14)
        assertEquals("29 Falgun 1432 on 2026-03-13", Triple(29, 10, 1432), mar13_2026)
        assertEquals("1 Choitro 1432 on 2026-03-14", Triple(1, 11, 1432), mar14_2026)
    }

    @Test
    fun geminiJsonParserPreservesDualMonthsHolidaysAndRejectsInvalidDay() {
        val parsed = GeminiCalendarVisionReader.parseCalendarJson(sampleDecember2026Json())
        assertNotNull(parsed)
        parsed!!
        assertEquals(2026, parsed.engYear)
        assertEquals(12, parsed.engMonth)
        assertEquals(31, parsed.engDaysInMonth)
        // Day 32 must be ignored.
        assertEquals(5, parsed.days.size)
        assertEquals(listOf("অগ্রহায়ণ", "পৌষ"), parsed.bnMonths)
        assertEquals(listOf("জমাদিউস সানি", "রজব"), parsed.hijriMonths)

        val infos = parsed.toDayInfos()
        val dec1 = infos.first { it.gregorianDay == 1 }
        val dec16 = infos.first { it.gregorianDay == 16 }
        val dec25 = infos.first { it.gregorianDay == 25 }

        assertEquals(16, dec1.banglaDay)
        assertEquals("অগ্রহায়ণ", dec1.banglaMonth)
        assertEquals("জমাদিউস সানি", dec1.hijriMonth)
        assertFalse(dec1.isHoliday)

        // Bangla & Arabic-Indic digits + transliterated month names normalized properly.
        assertEquals(1, dec16.banglaDay)
        assertEquals("পৌষ", dec16.banglaMonth)
        assertEquals(1433, dec16.banglaYear)
        assertEquals(5, dec16.hijriDay)
        assertEquals("রজব", dec16.hijriMonth)
        assertTrue(dec16.isHoliday)
        assertEquals("বিজয় দিবস", dec16.holidayName)
        assertEquals(ApexCalendarEngine.SOURCE_VERIFIED, dec16.source)

        assertTrue(dec25.isHoliday)
        assertEquals("বড়দিন", dec25.holidayName)
    }

    @Test
    fun monthNameNormalizerHandlesBanglaEnglishAndArabicVariants() {
        assertEquals("অগ্রহায়ণ", GeminiCalendarVisionReader.normalizeBanglaMonthName("Agrahayan"))
        assertEquals("বৈশাখ", GeminiCalendarVisionReader.normalizeBanglaMonthName("Baishakh"))
        assertEquals("রবিউল আউয়াল", GeminiCalendarVisionReader.normalizeHijriMonthName("ربيع الأول"))
        assertEquals("জমাদিউস সানি", GeminiCalendarVisionReader.normalizeHijriMonthName("Jumada al-Thani"))
        assertEquals("রমজান", GeminiCalendarVisionReader.normalizeHijriMonthName("Ramadan"))
    }

    @Test
    fun questionAnswererHandlesDualMonthsHolidaysWeekdaysAndLengths() {
        val parsed = GeminiCalendarVisionReader.parseCalendarJson(sampleDecember2026Json())!!
        val verifiedMap = parsed.toDayInfos().associateBy { it.isoDate }
        val provider: (Int, Int) -> List<ApexCalendarEngine.DayInfo> = { y, m1 ->
            ApexCalendarEngine.monthDays(y, m1 - 1).map { verifiedMap[it.isoDate] ?: it }
        }
        val today = LocalDate.of(2026, 12, 16)

        val holidaysAns = CalendarQuestionAnswerer.answerWithProvider(
            "এই মাসে কোনো ছুটি আছে? কিসের ছুটি?", today = today, defaultIsBn = true, monthProvider = provider
        )
        assertTrue("Expected বিজয় দিবস in: $holidaysAns", holidaysAns.contains("বিজয় দিবস"))
        assertTrue("Expected বড়দিন in: $holidaysAns", holidaysAns.contains("বড়দিন"))

        val dec16Holiday = CalendarQuestionAnswerer.answerWithProvider(
            "১৬ তারিখ কি ছুটি?", today = today, defaultIsBn = true, monthProvider = provider
        )
        assertTrue(dec16Holiday.contains("হ্যাঁ") && dec16Holiday.contains("বিজয় দিবস"))

        val dec17Holiday = CalendarQuestionAnswerer.answerWithProvider(
            "১৭ তারিখ কি ছুটি?", today = today, defaultIsBn = true, monthProvider = provider
        )
        assertTrue(dec17Holiday.contains("না"))

        val dualMonthsAns = CalendarQuestionAnswerer.answerWithProvider(
            "এই মাসে কোন কোন বাংলা ও আরবি মাস চলছে?", today = today, defaultIsBn = true, monthProvider = provider
        )
        assertTrue("Expected অগ্রহায়ণ in: $dualMonthsAns", dualMonthsAns.contains("অগ্রহায়ণ"))
        assertTrue("Expected পৌষ in: $dualMonthsAns", dualMonthsAns.contains("পৌষ"))
        assertTrue("Expected জমাদিউস সানি in: $dualMonthsAns", dualMonthsAns.contains("জমাদিউস সানি"))
        assertTrue("Expected রজব in: $dualMonthsAns", dualMonthsAns.contains("রজব"))

        val weekdayAns = CalendarQuestionAnswerer.answerWithProvider(
            "16 December 2026 what day?", today = today, defaultIsBn = false, monthProvider = provider
        )
        assertTrue("Expected Wednesday in: $weekdayAns", weekdayAns.contains("Wednesday"))

        val feb2028 = CalendarQuestionAnswerer.answerWithProvider(
            "ফেব্রুয়ারি ২০২৮ কত দিনে?", today = today, defaultIsBn = true, monthProvider = provider
        )
        assertTrue("Expected ২৯ in: $feb2028", feb2028.contains("২৯"))

        val feb2026 = CalendarQuestionAnswerer.answerWithProvider(
            "February 2026 how many days?", today = today, defaultIsBn = false, monthProvider = provider
        )
        assertTrue("Expected 28 in: $feb2026", feb2026.contains("28"))
    }

    @Test
    fun rankDiscoveredModels_prefersLatestStableFlashVisionModels() {
        val sampleJson = """
            {
              "models": [
                {"name": "models/text-embedding-004", "supportedGenerationMethods": ["embedContent"]},
                {"name": "models/gemini-2.0-flash-lite", "supportedGenerationMethods": ["generateContent"]},
                {"name": "models/gemini-2.5-pro", "supportedGenerationMethods": ["generateContent"]},
                {"name": "models/gemini-2.0-flash", "supportedGenerationMethods": ["generateContent"]},
                {"name": "models/gemini-2.5-flash", "supportedGenerationMethods": ["generateContent"]},
                {"name": "models/gemini-2.5-flash-preview-tts", "supportedGenerationMethods": ["generateContent"]}
              ]
            }
        """.trimIndent()

        val ranked = GeminiCalendarVisionReader.rankDiscoveredModels(sampleJson)
        assertEquals(
            listOf("gemini-2.5-flash", "gemini-2.0-flash", "gemini-2.0-flash-lite", "gemini-2.5-pro"),
            ranked
        )
    }
}
