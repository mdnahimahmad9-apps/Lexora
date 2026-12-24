package com.lexora.app.calendar

import android.content.Context
import java.time.DayOfWeek
import java.time.LocalDate
import java.time.YearMonth
import java.time.format.DateTimeFormatter
import java.util.Locale

/**
 * Deterministic, 100% offline natural-language Q&A engine for Bangladeshi
 * triple-date calendars (English + Bangla + Hijri + Weekday + Month Lengths + Holidays).
 *
 * Always answers strictly from verified imported rows first (via [ApexCalendarEngine.monthDays]),
 * falling back to on-device calculation when a date has not been imported yet.
 * Never fabricates or alters dates.
 */
object CalendarQuestionAnswerer {

    data class MonthRun(
        val startDay: Int,
        val endDay: Int,
        val monthBn: String,
        val monthEn: String,
        val year: Int
    )

    private val ENG_MONTHS_EN = listOf(
        "January", "February", "March", "April", "May", "June",
        "July", "August", "September", "October", "November", "December"
    )
    private val ENG_MONTHS_BN = listOf(
        "জানুয়ারি", "ফেব্রুয়ারি", "মার্চ", "এপ্রিল", "মে", "জুন",
        "জুলাই", "আগস্ট", "সেপ্টেম্বর", "অক্টোবর", "নভেম্বর", "ডিসেম্বর"
    )
    private val ENG_MONTH_ALIASES: List<Pair<Int, List<String>>> = listOf(
        1 to listOf("january", "jan", "জানুয়ারি", "জানুয়ারি", "জানু"),
        2 to listOf("february", "feb", "ফেব্রুয়ারি", "ফেব্রুয়ারি", "ফেব্রু"),
        3 to listOf("march", "mar", "মার্চ"),
        4 to listOf("april", "apr", "এপ্রিল"),
        5 to listOf("may", "মে"),
        6 to listOf("june", "jun", "জুন"),
        7 to listOf("july", "jul", "জুলাই"),
        8 to listOf("august", "aug", "আগস্ট", "আগষ্ট"),
        9 to listOf("september", "sept", "sep", "সেপ্টেম্বর"),
        10 to listOf("october", "oct", "অক্টোবর"),
        11 to listOf("november", "nov", "নভেম্বর"),
        12 to listOf("december", "dec", "ডিসেম্বর")
    )

    private val WEEKDAY_ALIASES: List<Pair<DayOfWeek, List<String>>> = listOf(
        DayOfWeek.SATURDAY to listOf("শনিবার", "শনি", "saturday", "sat"),
        DayOfWeek.SUNDAY to listOf("রবিবার", "রবি", "sunday", "sun"),
        DayOfWeek.MONDAY to listOf("সোমবার", "সোম", "monday", "mon"),
        DayOfWeek.TUESDAY to listOf("মঙ্গলবার", "মঙ্গল", "tuesday", "tue"),
        DayOfWeek.WEDNESDAY to listOf("বুধবার", "বুধ", "wednesday", "wed"),
        DayOfWeek.THURSDAY to listOf("বৃহস্পতিবার", "বৃহঃ", "বৃহস্পতি", "thursday", "thu"),
        DayOfWeek.FRIDAY to listOf("শুক্রবার", "শুক্র", "friday", "fri")
    )

    /** Groups consecutive days of the same Bangla or Hijri month within one Gregorian month. */
    fun extractMonthRuns(
        days: List<ApexCalendarEngine.DayInfo>,
        pickMonthBn: (ApexCalendarEngine.DayInfo) -> String,
        pickMonthEn: (ApexCalendarEngine.DayInfo) -> String,
        pickYear: (ApexCalendarEngine.DayInfo) -> Int
    ): List<MonthRun> {
        if (days.isEmpty()) return emptyList()
        val runs = mutableListOf<MonthRun>()
        var curBn = pickMonthBn(days.first())
        var curEn = pickMonthEn(days.first())
        var curYear = pickYear(days.first())
        var start = days.first().gregorianDay
        var end = start

        for (i in 1 until days.size) {
            val d = days[i]
            val mBn = pickMonthBn(d)
            val mEn = pickMonthEn(d)
            val y = pickYear(d)
            if (mBn == curBn && y == curYear) {
                end = d.gregorianDay
            } else {
                runs.add(MonthRun(start, end, curBn, curEn, curYear))
                curBn = mBn
                curEn = mEn
                curYear = y
                start = d.gregorianDay
                end = start
            }
        }
        runs.add(MonthRun(start, end, curBn, curEn, curYear))
        return runs
    }

    /** Formats a short header label like "অগ্রহায়ণ – পৌষ ১৪৩৩" for a Gregorian month view. */
    fun formatDualMonthHeader(
        days: List<ApexCalendarEngine.DayInfo>,
        pickMonthBn: (ApexCalendarEngine.DayInfo) -> String,
        pickMonthEn: (ApexCalendarEngine.DayInfo) -> String,
        pickYear: (ApexCalendarEngine.DayInfo) -> Int,
        isBn: Boolean
    ): String {
        val runs = extractMonthRuns(days, pickMonthBn, pickMonthEn, pickYear)
        if (runs.isEmpty()) return ""
        return runs.map { if (isBn) "${it.monthBn} ${ApexCalendarEngine.bnDigits(it.year)}" else "${it.monthEn} ${it.year}" }
            .distinct()
            .joinToString(" • ")
    }

    /** Answers a natural Bangla or English question using Android SQLite verified rows. */
    fun answer(
        context: Context,
        question: String,
        today: LocalDate = LocalDate.now(),
        defaultIsBn: Boolean = true
    ): String {
        val q = question.trim()
        if (q.isEmpty()) {
            return if (defaultIsBn) "তারিখ, বার, মাস বা ছুটি নিয়ে যেকোনো প্রশ্ন করুন।"
            else "Ask any question about dates, weekdays, month lengths, or holidays."
        }
        return answerWithProvider(
            question = q,
            today = today,
            defaultIsBn = defaultIsBn,
            monthProvider = { year, month1 -> ApexCalendarEngine.monthDays(context, year, month1 - 1) }
        )
    }

    /**
     * Pure JVM entry point (no Android Context required) used by both [answer] and unit tests.
     * [monthProvider] receives `(year, month1Based)` and returns the sorted list of [ApexCalendarEngine.DayInfo].
     */
    internal fun answerWithProvider(
        question: String,
        today: LocalDate = LocalDate.now(),
        defaultIsBn: Boolean = true,
        monthProvider: (year: Int, month1: Int) -> List<ApexCalendarEngine.DayInfo>
    ): String {
        val raw = question.trim()
        val norm = normalizeDigits(raw)
        val lower = norm.lowercase(Locale.ENGLISH)

        val hasBanglaScript = raw.any { it in '\u0980'..'\u09FF' }
        val hasLatinScript = raw.any { it in 'a'..'z' || it in 'A'..'Z' }
        val isBn = when {
            hasBanglaScript -> true
            hasLatinScript -> false
            else -> defaultIsBn
        }

        val wantsHoliday = containsAny(
            lower,
            "ছুটি", "বন্ধ", "holiday", "vacation", "leave", "off day", "festival", "উৎসব", "দিবস"
        )
        val wantsMonthDays = containsAny(
            lower,
            "কত দিন", "কয় দিন", "কয় দিন", "মাস কত", "কত দিনের", "কয় দিনের", "কয় দিনের",
            "how many days", "days in", "month length", "28", "29", "30", "31"
        )
        val wantsWeekday = containsAny(
            lower,
            "কী বার", "কি বার", "কোন বার", "বার কী", "বার কি", "weekday", "what day", "which day"
        )
        val wantsBangla = containsAny(lower, "বাংলা", "বঙ্গাব্দ", "bangla", "bengali", "bs")
        val wantsHijri = containsAny(lower, "আরবি", "আরবী", "হিজরি", "হিজরী", "arabic", "arbi", "hijri", "ah")
        val wantsEnglish = containsAny(lower, "ইংরেজি", "ইংলিশ", "english", "ingreji", "gregorian")
        val wantsWhichMonth = containsAny(
            lower,
            "কোন মাস", "কোন কোন মাস", "চলছে", "কি মাস", "কী মাস", "which month", "what month", "current month"
        )

        val explicitYear = Regex("\\b(20[2-4][0-9])\\b").find(norm)?.groupValues?.get(1)?.toIntOrNull()
        val explicitMonth = detectEnglishMonth(lower)

        // Check ISO date or d/m/y
        val isoDate = parseExplicitDate(norm, explicitYear, explicitMonth, today)
        val targetYm = when {
            isoDate != null -> YearMonth.of(isoDate.year, isoDate.monthValue)
            explicitMonth != null -> YearMonth.of(explicitYear ?: today.year, explicitMonth)
            else -> YearMonth.of(today.year, today.monthValue)
        }

        // Next weekday query ("আগামী শুক্রবার কত তারিখ" / "next Monday")
        val mentionedWeekday = detectWeekday(lower)
        val isNextWeekday = mentionedWeekday != null && isoDate == null &&
            containsAny(lower, "আগামী", "সামনে", "পরবর্তী", "next", "upcoming", "this") &&
            !wantsHoliday

        val resolvedDate: LocalDate? = when {
            isoDate != null -> isoDate
            isNextWeekday && mentionedWeekday != null -> {
                var d = today.plusDays(1)
                while (d.dayOfWeek != mentionedWeekday) d = d.plusDays(1)
                d
            }
            containsAny(lower, "পরশু", "day after tomorrow") -> today.plusDays(2)
            containsAny(lower, "গতকাল", "yesterday") -> today.minusDays(1)
            containsAny(lower, "আগামীকাল", "কালকে", "tomorrow", "কাল") -> today.plusDays(1)
            containsAny(lower, "আজ", "today") -> today
            else -> null
        }

        val monthDays = monthProvider(
            resolvedDate?.year ?: targetYm.year,
            resolvedDate?.monthValue ?: targetYm.monthValue
        )
        val activeYm = if (resolvedDate != null) YearMonth.of(resolvedDate.year, resolvedDate.monthValue) else targetYm

        // 1) Specific day + holiday check ("১৬ তারিখ কি ছুটি?")
        if (resolvedDate != null && wantsHoliday) {
            val day = findDay(monthDays, resolvedDate) ?: return formatMissing(isBn)
            return formatDayHoliday(day, isBn)
        }

        // 2) Month-wide holiday list ("এই মাসে কোনো ছুটি আছে?" / "ডিসেম্বর মাসে কিসের ছুটি?")
        if (wantsHoliday) {
            val holidays = monthDays.filter { it.isHoliday }
            return formatMonthHolidays(activeYm, holidays, monthDays, isBn)
        }

        // 3) Which Bangla/Arabic month(s) are running in this English month
        if (wantsWhichMonth && resolvedDate == null) {
            return formatRunningMonths(activeYm, monthDays, wantsBangla, wantsHijri, wantsEnglish, isBn)
        }

        // 4) Month length question ("ফেব্রুয়ারি ২০২৮ কত দিনে?" / "এই মাস কত দিনে?")
        if (wantsMonthDays && (resolvedDate == null || explicitMonth != null || explicitYear != null || !wantsWeekday)) {
            return formatMonthLength(activeYm, monthDays, isBn)
        }

        // 5) Specific day query (today/tomorrow/yesterday/15 Dec/2026-12-25/next Friday)
        if (resolvedDate != null) {
            val day = findDay(monthDays, resolvedDate) ?: return formatMissing(isBn)
            val label = relativeLabel(resolvedDate, today, isBn)
            return formatDayAnswer(day, label, wantsEnglish, wantsBangla, wantsHijri, wantsWeekday, isBn)
        }

        // 6) Explicit month without day ("ডিসেম্বর ২০২৬" / "December 2026")
        if (explicitMonth != null || explicitYear != null) {
            val mLen = formatMonthLength(activeYm, monthDays, isBn)
            val mRuns = formatRunningMonths(activeYm, monthDays, wantsBangla = true, wantsHijri = true, wantsEnglish = false, isBn = isBn)
            val holCount = monthDays.count { it.isHoliday }
            val holLine = if (isBn) {
                if (holCount > 0) "ছুটি আছে ${bn(holCount)} দিন।" else "কোনো ছুটি নথিভুক্ত নেই।"
            } else {
                if (holCount > 0) "Recorded holidays: $holCount." else "No holidays recorded."
            }
            return "$mLen $mRuns $holLine"
        }

        // 7) Fallback: full summary for today
        val todayMonth = monthProvider(today.year, today.monthValue)
        val day = findDay(todayMonth, today) ?: return formatMissing(isBn)
        val label = if (isBn) "আজ" else "Today"
        return formatDayAnswer(day, label, wantsEnglish, wantsBangla, wantsHijri, wantsWeekday, isBn)
    }

    private fun formatDayAnswer(
        day: ApexCalendarEngine.DayInfo,
        label: String,
        wantsEnglish: Boolean,
        wantsBangla: Boolean,
        wantsHijri: Boolean,
        wantsWeekday: Boolean,
        isBn: Boolean
    ): String {
        val gBn = "${bn(day.gregorianDay)} ${ENG_MONTHS_BN[(day.gregorianMonth - 1).coerceIn(0, 11)]} ${bn(day.gregorianYear)}"
        val gEn = "${day.gregorianDay} ${ENG_MONTHS_EN[(day.gregorianMonth - 1).coerceIn(0, 11)]} ${day.gregorianYear}"
        val bBn = "${bn(day.banglaDay)} ${day.banglaMonth} ${bn(day.banglaYear)} বঙ্গাব্দ"
        val bEn = "${day.banglaDay} ${day.banglaMonthEn} ${day.banglaYear} BS"
        val hBn = "${bn(day.hijriDay)} ${day.hijriMonth} ${bn(day.hijriYear)} হিজরি"
        val hEn = "${day.hijriDay} ${day.hijriMonthEn} ${day.hijriYear} AH"
        val verifiedTag = if (day.source == ApexCalendarEngine.SOURCE_VERIFIED) {
            if (isBn) " (যাচাই করা ক্যালেন্ডার)" else " (verified calendar)"
        } else ""
        val holidayTail = if (day.isHoliday) {
            val hName = day.holidayName?.takeIf { it.isNotBlank() }
            if (isBn) {
                if (hName != null) " ছুটি: $hName।" else " আজ সরকারি/নির্ধারিত ছুটি।"
            } else {
                if (hName != null) " Holiday: $hName." else " Marked holiday."
            }
        } else ""

        val count = listOf(wantsEnglish, wantsBangla, wantsHijri, wantsWeekday).count { it }
        if (count == 1) {
            return when {
                wantsWeekday -> if (isBn) "$label ${day.weekdayBn} ($gBn)।" else "$label is ${day.weekdayEn} ($gEn)."
                wantsEnglish -> if (isBn) "$label ${day.weekdayBn}, ইংরেজি $gBn।$holidayTail" else "$label is ${day.weekdayEn}, $gEn.$holidayTail"
                wantsBangla -> if (isBn) "$label ${day.weekdayBn}, বাংলা $bBn$verifiedTag।$holidayTail" else "$label is ${day.weekdayEn}, Bangla $bEn$verifiedTag.$holidayTail"
                wantsHijri -> if (isBn) "$label ${day.weekdayBn}, আরবি $hBn$verifiedTag।$holidayTail" else "$label is ${day.weekdayEn}, Hijri $hEn$verifiedTag.$holidayTail"
                else -> ""
            }
        }
        return if (isBn) {
            "$label ${day.weekdayBn}। ইংরেজি $gBn। বাংলা $bBn। আরবি $hBn$verifiedTag।$holidayTail"
        } else {
            "$label is ${day.weekdayEn}. English: $gEn. Bangla: $bEn. Hijri: $hEn$verifiedTag.$holidayTail"
        }
    }

    private fun formatDayHoliday(day: ApexCalendarEngine.DayInfo, isBn: Boolean): String {
        val gBn = "${bn(day.gregorianDay)} ${ENG_MONTHS_BN[(day.gregorianMonth - 1).coerceIn(0, 11)]}"
        val gEn = "${day.gregorianDay} ${ENG_MONTHS_EN[(day.gregorianMonth - 1).coerceIn(0, 11)]}"
        return if (day.isHoliday) {
            val name = day.holidayName?.takeIf { it.isNotBlank() }
            if (isBn) {
                if (name != null) "হ্যাঁ, $gBn (${day.weekdayBn}) ছুটি: $name।"
                else "হ্যাঁ, $gBn (${day.weekdayBn}) ছুটি হিসেবে চিহ্নিত।"
            } else {
                if (name != null) "Yes, $gEn (${day.weekdayEn}) is a holiday: $name."
                else "Yes, $gEn (${day.weekdayEn}) is marked as a holiday."
            }
        } else {
            if (isBn) "না, $gBn (${day.weekdayBn}) কোনো ছুটি নথিভুক্ত নেই।"
            else "No holiday recorded on $gEn (${day.weekdayEn})."
        }
    }

    private fun formatMonthHolidays(
        ym: YearMonth,
        holidays: List<ApexCalendarEngine.DayInfo>,
        allDays: List<ApexCalendarEngine.DayInfo>,
        isBn: Boolean
    ): String {
        val mBn = "${ENG_MONTHS_BN[ym.monthValue - 1]} ${bn(ym.year)}"
        val mEn = "${ENG_MONTHS_EN[ym.monthValue - 1]} ${ym.year}"
        val anyVerified = allDays.any { it.source == ApexCalendarEngine.SOURCE_VERIFIED }
        if (holidays.isEmpty()) {
            return if (isBn) {
                if (anyVerified) "$mBn মাসে কোনো ছুটি চিহ্নিত নেই।"
                else "$mBn মাসের ক্যালেন্ডার এখনো ইমপোর্ট করা হয়নি, তাই ছুটির তালিকা পাওয়া যায়নি।"
            } else {
                if (anyVerified) "No holidays are marked in $mEn."
                else "$mEn has not been imported yet, so no holiday list is stored."
            }
        }
        return if (isBn) {
            val items = holidays.joinToString("; ") { d ->
                val name = d.holidayName?.takeIf { it.isNotBlank() } ?: "ছুটি"
                "${bn(d.gregorianDay)} ${ENG_MONTHS_BN[ym.monthValue - 1]} (${d.weekdayBn}) — $name"
            }
            "$mBn মাসে ${bn(holidays.size)} দিন ছুটি আছে: $items।"
        } else {
            val items = holidays.joinToString("; ") { d ->
                val name = d.holidayName?.takeIf { it.isNotBlank() } ?: "Holiday"
                "${d.gregorianDay} ${ENG_MONTHS_EN[ym.monthValue - 1]} (${d.weekdayEn}) — $name"
            }
            "$mEn has ${holidays.size} holiday(s): $items."
        }
    }

    private fun formatRunningMonths(
        ym: YearMonth,
        days: List<ApexCalendarEngine.DayInfo>,
        wantsBangla: Boolean,
        wantsHijri: Boolean,
        wantsEnglish: Boolean,
        isBn: Boolean
    ): String {
        val mBn = "${ENG_MONTHS_BN[ym.monthValue - 1]} ${bn(ym.year)}"
        val mEn = "${ENG_MONTHS_EN[ym.monthValue - 1]} ${ym.year}"
        val showBn = wantsBangla || (!wantsHijri && !wantsEnglish)
        val showAr = wantsHijri || (!wantsBangla && !wantsEnglish)
        val parts = mutableListOf<String>()
        if (showBn) {
            val runs = extractMonthRuns(days, { it.banglaMonth }, { it.banglaMonthEn }, { it.banglaYear })
            val txt = runs.joinToString(", ") { r ->
                if (isBn) "${bn(r.startDay)}–${bn(r.endDay)} তারিখ: ${r.monthBn} ${bn(r.year)}"
                else "${r.startDay}–${r.endDay}: ${r.monthEn} ${r.year}"
            }
            parts.add(if (isBn) "বাংলা মাস — $txt।" else "Bangla months — $txt.")
        }
        if (showAr) {
            val runs = extractMonthRuns(days, { it.hijriMonth }, { it.hijriMonthEn }, { it.hijriYear })
            val txt = runs.joinToString(", ") { r ->
                if (isBn) "${bn(r.startDay)}–${bn(r.endDay)} তারিখ: ${r.monthBn} ${bn(r.year)}"
                else "${r.startDay}–${r.endDay}: ${r.monthEn} ${r.year}"
            }
            parts.add(if (isBn) "আরবি (হিজরি) মাস — $txt।" else "Hijri months — $txt.")
        }
        val verifiedTag = if (days.any { it.source == ApexCalendarEngine.SOURCE_VERIFIED }) {
            if (isBn) " (যাচাই করা ক্যালেন্ডার)" else " (verified calendar)"
        } else ""
        return if (isBn) "$mBn মাসে$verifiedTag ${parts.joinToString(" ")}"
        else "In $mEn$verifiedTag: ${parts.joinToString(" ")}"
    }

    private fun formatMonthLength(
        ym: YearMonth,
        days: List<ApexCalendarEngine.DayInfo>,
        isBn: Boolean
    ): String {
        val len = ym.lengthOfMonth()
        val mBn = "${ENG_MONTHS_BN[ym.monthValue - 1]} ${bn(ym.year)}"
        val mEn = "${ENG_MONTHS_EN[ym.monthValue - 1]} ${ym.year}"
        val bnRuns = extractMonthRuns(days, { it.banglaMonth }, { it.banglaMonthEn }, { it.banglaYear })
            .map { if (isBn) it.monthBn else it.monthEn }.distinct()
        val arRuns = extractMonthRuns(days, { it.hijriMonth }, { it.hijriMonthEn }, { it.hijriYear })
            .map { if (isBn) it.monthBn else it.monthEn }.distinct()
        return if (isBn) {
            "$mBn মাস ${bn(len)} দিনের। এই মাসে বাংলা ${bnRuns.joinToString(" ও ")} এবং আরবি ${arRuns.joinToString(" ও ")} মাস চলছে।"
        } else {
            "$mEn has $len days. It spans Bangla ${bnRuns.joinToString(" & ")} and Hijri ${arRuns.joinToString(" & ")}."
        }
    }

    private fun relativeLabel(date: LocalDate, today: LocalDate, isBn: Boolean): String = when (date) {
        today -> if (isBn) "আজ" else "Today"
        today.plusDays(1) -> if (isBn) "আগামীকাল" else "Tomorrow"
        today.minusDays(1) -> if (isBn) "গতকাল" else "Yesterday"
        today.plusDays(2) -> if (isBn) "পরশু" else "Day after tomorrow"
        else -> {
            val d = "${date.dayOfMonth} ${ENG_MONTHS_EN[date.monthValue - 1]}"
            if (isBn) "${bn(date.dayOfMonth)} ${ENG_MONTHS_BN[date.monthValue - 1]}" else d
        }
    }

    private fun parseExplicitDate(
        norm: String,
        explicitYear: Int?,
        explicitMonth: Int?,
        today: LocalDate
    ): LocalDate? {
        Regex("\\b(20[2-4][0-9])-(\\d{1,2})-(\\d{1,2})\\b").find(norm)?.let { m ->
            return runCatching {
                LocalDate.of(m.groupValues[1].toInt(), m.groupValues[2].toInt(), m.groupValues[3].toInt())
            }.getOrNull()
        }
        Regex("\\b(\\d{1,2})[/-](\\d{1,2})[/-](20[2-4][0-9])\\b").find(norm)?.let { m ->
            return runCatching {
                LocalDate.of(m.groupValues[3].toInt(), m.groupValues[2].toInt(), m.groupValues[1].toInt())
            }.getOrNull()
        }
        val dayFromTarikh = Regex("(\\d{1,2})\\s*(?:তারিখ|তারিখে|তারিখের|st|nd|rd|th)").find(norm.lowercase(Locale.ENGLISH))
            ?.groupValues?.get(1)?.toIntOrNull()
        val standaloneDay = dayFromTarikh ?: if (explicitMonth != null) {
            Regex("\\b(\\d{1,2})\\b").findAll(norm)
                .mapNotNull { it.groupValues[1].toIntOrNull() }
                .firstOrNull { it in 1..31 }
        } else null
        if (standaloneDay != null && standaloneDay in 1..31) {
            val y = explicitYear ?: today.year
            val m = explicitMonth ?: today.monthValue
            return runCatching { LocalDate.of(y, m, standaloneDay) }.getOrNull()
        }
        return null
    }

    private fun detectEnglishMonth(lower: String): Int? {
        for ((idx, aliases) in ENG_MONTH_ALIASES) {
            for (alias in aliases) {
                val isLatin = alias.all { it.code < 128 }
                val matched = if (isLatin) Regex("\\b${Regex.escape(alias)}\\b").containsMatchIn(lower)
                else lower.contains(alias)
                if (matched) return idx
            }
        }
        return null
    }

    private fun detectWeekday(lower: String): DayOfWeek? {
        for ((dow, aliases) in WEEKDAY_ALIASES) {
            for (alias in aliases) {
                val isLatin = alias.all { it.code < 128 }
                val matched = if (isLatin) Regex("\\b${Regex.escape(alias)}\\b").containsMatchIn(lower)
                else lower.contains(alias)
                if (matched) return dow
            }
        }
        return null
    }

    private fun findDay(days: List<ApexCalendarEngine.DayInfo>, date: LocalDate): ApexCalendarEngine.DayInfo? {
        val iso = date.format(DateTimeFormatter.ISO_LOCAL_DATE)
        return days.firstOrNull { it.isoDate == iso }
    }

    private fun formatMissing(isBn: Boolean): String =
        if (isBn) "এই তারিখের তথ্য পাওয়া যায়নি।" else "No calendar data found for that date."

    private fun containsAny(text: String, vararg keys: String): Boolean =
        keys.any { text.contains(it) }

    private fun bn(value: Int): String = ApexCalendarEngine.bnDigits(value)

    private fun normalizeDigits(input: String): String = buildString(input.length) {
        for (ch in input) {
            when (ch) {
                in '\u09E6'..'\u09EF' -> append('0' + (ch - '\u09E6'))
                in '\u0660'..'\u0669' -> append('0' + (ch - '\u0660'))
                in '\u06F0'..'\u06F9' -> append('0' + (ch - '\u06F0'))
                else -> append(ch)
            }
        }
    }
}
