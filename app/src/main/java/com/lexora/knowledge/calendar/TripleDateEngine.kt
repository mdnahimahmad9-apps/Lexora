package com.lexora.knowledge.calendar

import java.time.DayOfWeek
import java.time.LocalDate
import java.time.Month
import java.time.YearMonth
import java.time.chrono.HijrahDate
import java.time.temporal.ChronoField

data class BanglaDate(
    val year: Int,
    val monthIndex: Int, // 0 = Boishakh ... 11 = Choitro
    val day: Int
) {
    val monthNameBn: String get() = TripleDateEngine.banglaMonthsBn[monthIndex]
    val monthNameEn: String get() = TripleDateEngine.banglaMonthsEn[monthIndex]
}

data class HijriDate(
    val year: Int,
    val monthIndex: Int, // 0 = Muharram ... 11 = Dhul Hijjah
    val day: Int
) {
    val monthNameBn: String get() = TripleDateEngine.hijriMonthsBn[monthIndex]
    val monthNameAr: String get() = TripleDateEngine.hijriMonthsAr[monthIndex]
    val monthNameEn: String get() = TripleDateEngine.hijriMonthsEn[monthIndex]
}

data class TripleDate(
    val date: LocalDate,
    val bangla: BanglaDate,
    val hijri: HijriDate,
    val weekdayBn: String,
    val weekdayEn: String,
    val weekdayAr: String
) {
    val gregorianDay: Int get() = date.dayOfMonth
    val gregorianMonthIndex: Int get() = date.monthValue - 1
    val gregorianYear: Int get() = date.year
}

/**
 * Bangla (Bangla Academy revised 2019) and Hijri date maths, used when a printed
 * calendar page is missing a cell or when the user asks without an imported page.
 */
object TripleDateEngine {

    val banglaMonthsBn = listOf(
        "বৈশাখ", "জ্যৈষ্ঠ", "আষাঢ়", "শ্রাবণ", "ভাদ্র", "আশ্বিন",
        "কার্তিক", "অগ্রহায়ণ", "পৌষ", "মাঘ", "ফাল্গুন", "চৈত্র"
    )

    val banglaMonthsEn = listOf(
        "Boishakh", "Jyoishtho", "Ashar", "Srabon", "Bhadro", "Ashwin",
        "Kartik", "Ogrohayon", "Poush", "Magh", "Falgun", "Choitro"
    )

    val hijriMonthsBn = listOf(
        "মুহাররম", "সফর", "রবিউল আউয়াল", "রবিউস সানি", "জমাদিউল আউয়াল",
        "জমাদিউস সানি", "রজব", "শাবান", "রমজান", "শাওয়াল", "জিলকদ", "জিলহজ্জ"
    )

    val hijriMonthsAr = listOf(
        "محرم", "صفر", "ربيع الأول", "ربيع الآخر", "جمادى الأولى",
        "جمادى الآخرة", "رجب", "شعبان", "رمضان", "شوال", "ذو القعدة", "ذو الحجة"
    )

    val hijriMonthsEn = listOf(
        "Muharram", "Safar", "Rabi al-Awwal", "Rabi al-Thani", "Jumada al-Awwal",
        "Jumada al-Thani", "Rajab", "Shaban", "Ramadan", "Shawwal", "Dhul Qadah", "Dhul Hijjah"
    )

    val gregorianMonthsEn = listOf(
        "January", "February", "March", "April", "May", "June",
        "July", "August", "September", "October", "November", "December"
    )

    val gregorianMonthsBn = listOf(
        "জানুয়ারি", "ফেব্রুয়ারি", "মার্চ", "এপ্রিল", "মে", "জুন",
        "জুলাই", "আগস্ট", "সেপ্টেম্বর", "অক্টোবর", "নভেম্বর", "ডিসেম্বর"
    )

    // index 0 = Monday ... 6 = Sunday (matches DayOfWeek.value - 1)
    val weekdaysBn = listOf("সোমবার", "মঙ্গলবার", "বুধবার", "বৃহস্পতিবার", "শুক্রবার", "শনিবার", "রবিবার")
    val weekdaysBnShort = listOf("সোম", "মঙ্গল", "বুধ", "বৃহঃ", "শুক্র", "শনি", "রবি")
    val weekdaysEn = listOf("Monday", "Tuesday", "Wednesday", "Thursday", "Friday", "Saturday", "Sunday")
    val weekdaysAr = listOf("الاثنين", "الثلاثاء", "الأربعاء", "الخميس", "الجمعة", "السبت", "الأحد")

    private val banglaMonthLengths = intArrayOf(31, 31, 31, 31, 31, 31, 30, 30, 30, 30, 29, 30)

    /**
     * Start (month, day) of each Bangla month in the Gregorian year of Boishakh.
     * Boishakh..Poush fall in the same Gregorian year; Magh..Choitro in the next one.
     */
    private val banglaStarts = arrayOf(
        Month.APRIL to 14, Month.MAY to 15, Month.JUNE to 15, Month.JULY to 16,
        Month.AUGUST to 16, Month.SEPTEMBER to 16, Month.OCTOBER to 17, Month.NOVEMBER to 16,
        Month.DECEMBER to 16, Month.JANUARY to 15, Month.FEBRUARY to 14, Month.MARCH to 15
    )

    fun weekdayIndex(date: LocalDate): Int = date.dayOfWeek.value - 1

    fun banglaDate(date: LocalDate): BanglaDate {
        val startYear = if (date >= LocalDate.of(date.year, 4, 14)) date.year else date.year - 1
        val banglaYear = startYear - 593
        for (i in 11 downTo 0) {
            val (m, d) = banglaStarts[i]
            val gregYear = if (i <= 8) startYear else startYear + 1
            val start = LocalDate.of(gregYear, m, d)
            if (!date.isBefore(start)) {
                val day = (date.toEpochDay() - start.toEpochDay()).toInt() + 1
                return BanglaDate(banglaYear, i, day.coerceAtLeast(1))
            }
        }
        // Should never happen; safe fallback.
        return BanglaDate(banglaYear, 0, 1)
    }

    fun banglaMonthLength(banglaYear: Int, monthIndex: Int): Int {
        if (monthIndex != 10) return banglaMonthLengths[monthIndex]
        // Falgun has 30 days when it contains 29 February (Gregorian leap year).
        val startYear = banglaYear + 593
        val gregYear = startYear + 1
        return if (YearMonth.of(gregYear, 2).lengthOfMonth() == 29) 30 else 29
    }

    fun banglaMonthStart(banglaYear: Int, monthIndex: Int): LocalDate {
        val startYear = banglaYear + 593
        val (m, d) = banglaStarts[monthIndex]
        val gregYear = if (monthIndex <= 8) startYear else startYear + 1
        return LocalDate.of(gregYear, m, d)
    }

    /** Converts a Bangla date to Gregorian. Returns null when the day is out of range. */
    fun fromBangla(banglaYear: Int, monthIndex: Int, day: Int): LocalDate? {
        if (monthIndex !in 0..11) return null
        if (day !in 1..banglaMonthLength(banglaYear, monthIndex)) return null
        return banglaMonthStart(banglaYear, monthIndex).plusDays((day - 1).toLong())
    }

    /**
     * Hijri date from the Umm al-Qura table, shifted by [offsetDays] to match a
     * local moon-sighting calendar (Bangladesh is often one day behind).
     */
    fun hijriDate(date: LocalDate, offsetDays: Int = 0): HijriDate {
        return runCatching {
            val h = HijrahDate.from(date.plusDays(offsetDays.toLong()))
            HijriDate(
                year = h.get(ChronoField.YEAR),
                monthIndex = (h.get(ChronoField.MONTH_OF_YEAR) - 1).coerceIn(0, 11),
                day = h.get(ChronoField.DAY_OF_MONTH)
            )
        }.getOrElse {
            HijriDate(date.year - 622, date.monthValue - 1, date.dayOfMonth)
        }
    }

    fun hijriToGregorian(hijriYear: Int, monthIndex: Int, day: Int, offsetDays: Int = 0): LocalDate? {
        return runCatching {
            val h = HijrahDate.of(hijriYear, monthIndex + 1, day)
            LocalDate.from(h).minusDays(offsetDays.toLong())
        }.getOrNull()
    }

    fun triple(date: LocalDate, hijriOffsetDays: Int = 0): TripleDate {
        val wd = weekdayIndex(date)
        return TripleDate(
            date = date,
            bangla = banglaDate(date),
            hijri = hijriDate(date, hijriOffsetDays),
            weekdayBn = weekdaysBn[wd],
            weekdayEn = weekdaysEn[wd],
            weekdayAr = weekdaysAr[wd]
        )
    }

    // ---------- Digits ----------

    fun toBanglaDigits(value: Any): String = value.toString().map { c ->
        if (c in '0'..'9') ('\u09E6' + (c - '0')) else c
    }.joinToString("")

    fun toArabicIndicDigits(value: Any): String = value.toString().map { c ->
        if (c in '0'..'9') ('\u0660' + (c - '0')) else c
    }.joinToString("")

    fun fromBanglaDigits(text: String): String = text.map { c ->
        if (c in '\u09E6'..'\u09EF') ('0' + (c - '\u09E6')) else c
    }.joinToString("")

    fun fromArabicIndicDigits(text: String): String = text.map { c ->
        if (c in '\u0660'..'\u0669') ('0' + (c - '\u0660')) else c
    }.joinToString("")

    // ---------- Ordinals ----------

    /** "২৫শে", "১লা", "২রা", "৪ঠা", "১০ই" etc. for Bangla dates. */
    fun banglaOrdinal(day: Int): String {
        val n = toBanglaDigits(day)
        val suffix = when (day) {
            1 -> "লা"
            2, 3 -> "রা"
            4 -> "ঠা"
            in 5..18 -> "ই"
            else -> "শে"
        }
        return n + suffix
    }

    fun englishOrdinal(day: Int): String {
        val suffix = when {
            day % 100 in 11..13 -> "th"
            day % 10 == 1 -> "st"
            day % 10 == 2 -> "nd"
            day % 10 == 3 -> "rd"
            else -> "th"
        }
        return "$day$suffix"
    }

    fun banglaYearOf(date: LocalDate): Int = banglaDate(date).year

    /** Parses weekday names in Bangla / English / Arabic and returns the DayOfWeek. */
    fun parseWeekday(text: String): DayOfWeek? {
        val t = text.trim().lowercase()
        val bn = mapOf(
            "সোমবার" to DayOfWeek.MONDAY, "সোম" to DayOfWeek.MONDAY,
            "মঙ্গলবার" to DayOfWeek.TUESDAY, "মঙ্গল" to DayOfWeek.TUESDAY,
            "বুধবার" to DayOfWeek.WEDNESDAY, "বুধ" to DayOfWeek.WEDNESDAY,
            "বৃহস্পতিবার" to DayOfWeek.THURSDAY, "বৃহস্পতি" to DayOfWeek.THURSDAY, "বৃহঃ" to DayOfWeek.THURSDAY,
            "শুক্রবার" to DayOfWeek.FRIDAY, "শুক্র" to DayOfWeek.FRIDAY, "জুম্মা" to DayOfWeek.FRIDAY,
            "শনিবার" to DayOfWeek.SATURDAY, "শনি" to DayOfWeek.SATURDAY,
            "রবিবার" to DayOfWeek.SUNDAY, "রবি" to DayOfWeek.SUNDAY
        )
        bn[t]?.let { return it }
        for (d in DayOfWeek.entries) {
            if (d.name.lowercase().startsWith(t.take(3)) && t.length >= 3) return d
        }
        val ar = mapOf(
            "الاثنين" to DayOfWeek.MONDAY, "الثلاثاء" to DayOfWeek.TUESDAY,
            "الأربعاء" to DayOfWeek.WEDNESDAY, "الخميس" to DayOfWeek.THURSDAY,
            "الجمعة" to DayOfWeek.FRIDAY, "السبت" to DayOfWeek.SATURDAY,
            "الأحد" to DayOfWeek.SUNDAY
        )
        return ar[text.trim()]
    }
}
