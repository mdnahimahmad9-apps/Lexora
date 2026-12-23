package com.lexora.app

import com.lexora.app.calendar.ApexCalendarEngine
import com.lexora.app.textintegrity.TextIntegrity
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.text.SimpleDateFormat
import java.util.Locale

class ApexEdgeUnitTest {

    private fun date(iso: String) = SimpleDateFormat("yyyy-MM-dd", Locale.US).parse(iso)!!

    @Test
    fun banglaDateMatchesReformedCalendar() {
        val info = ApexCalendarEngine.compute(date("2026-12-23"))
        // 23 December 2026 = 9 Poush 1433 in the Bangladesh calendar.
        assertEquals(1433, info.banglaYear)
        assertEquals("পৌষ", info.banglaMonth)
        assertEquals(9, info.banglaDay)
        assertEquals(23, info.gregorianDay)
    }

    @Test
    fun banglaNewYearStartsOn14April() {
        val info = ApexCalendarEngine.compute(date("2026-04-14"))
        assertEquals("বৈশাখ", info.banglaMonth)
        assertEquals(1, info.banglaDay)
        assertEquals(1433, info.banglaYear)
    }

    @Test
    fun hijriDateIsComputedOffline() {
        val hij = ApexCalendarEngine.hijriDate(date("2026-12-23"))
        assertTrue("hijri day in range", hij.day in 1..30)
        assertTrue("hijri month in range", hij.monthEn.isNotBlank())
        assertTrue("hijri year in range", hij.year in 1440..1455)
    }

    @Test
    fun banglaDigitsRenderInBanglaScript() {
        assertEquals("২৩", ApexCalendarEngine.bnDigits(23))
        assertEquals("১৪৩৩", ApexCalendarEngine.bnDigits(1433))
    }

    @Test
    fun monthDaysCountsTheGregorianMonth() {
        assertEquals(31, ApexCalendarEngine.monthDays(2026, 11).size)
        assertEquals(28, ApexCalendarEngine.monthDays(2026, 1).size)
        // 2028 is a leap year: February has 29 days.
        assertEquals(29, ApexCalendarEngine.monthDays(2028, 1).size)
    }

    @Test
    fun displayTextKeepsHarakat() {
        val arabic = "بِسْمِ اللَّهِ الرَّحْمَٰنِ الرَّحِيمِ"
        val display = TextIntegrity.contentDisplay(arabic)
        assertTrue("marks stay in display", display.contains('\u0650'))
        assertTrue("shadda stays in display", display.contains('\u0651'))
    }

    @Test
    fun searchTextStripsHarakatButDisplayDoesNot() {
        val arabic = "الرَّحْمَٰنِ"
        val search = TextIntegrity.contentSearch(arabic)
        assertFalse("marks removed for search", search.contains('\u0651'))
        assertTrue("letters kept", search.contains('ر'))
    }

    @Test
    fun banglaConjunctsStayIntact() {
        val bangla = "ক্ষুদ্র স্বাস্থ্য শ্রদ্ধা"
        val display = TextIntegrity.contentDisplay(bangla)
        assertEquals(bangla, display)
        assertTrue(display.contains("ক্ষ"))
        assertTrue(display.contains("স্বাস্থ্য"))
    }

    @Test
    fun arabicInsideBanglaIsIsolatedForBidi() {
        val mixed = "আজ দুআ পড়ুন: بِسْمِ اللَّهِ এবং শেষ।"
        val isolated = TextIntegrity.isolateArabic(mixed)
        assertTrue("RLI present", isolated.contains('\u2067'))
        assertTrue("PDI present", isolated.contains('\u2069'))
    }

    @Test
    fun sentenceSplitNeverBreaksGraphemes() {
        val text = "প্রথম বাক্য। দ্বিতীয় বাক্য! তৃতীয় বাক্য?"
        val parts = TextIntegrity.splitSentences(text)
        assertEquals(3, parts.size)
        assertTrue(parts.all { it.isNotBlank() })
    }
}
