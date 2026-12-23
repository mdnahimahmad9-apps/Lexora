package com.lexora.knowledge.calendar

import com.lexora.knowledge.voice.SpeechLang
import com.lexora.knowledge.voice.TtsScriptRouter
import java.time.DayOfWeek
import java.time.LocalDate
import java.time.YearMonth
import java.util.Locale

data class DayView(
    val date: LocalDate,
    val weekdayBn: String,
    val weekdayEn: String,
    val gregorianDay: Int,
    val gregorianMonthIndex: Int,
    val gregorianYear: Int,
    val banglaDay: Int,
    val banglaMonthIndex: Int,
    val banglaYear: Int,
    val hijriDay: Int,
    val hijriMonthIndex: Int,
    val hijriYear: Int,
    val isHoliday: Boolean,
    val holidayName: String?,
    val fromImportedCalendar: Boolean,
    val source: String
) {
    val englishMonthBn: String get() = TripleDateEngine.gregorianMonthsBn[gregorianMonthIndex]
    val englishMonthEn: String get() = TripleDateEngine.gregorianMonthsEn[gregorianMonthIndex]
    val banglaMonthBn: String get() = TripleDateEngine.banglaMonthsBn[banglaMonthIndex]
    val banglaMonthEn: String get() = TripleDateEngine.banglaMonthsEn[banglaMonthIndex]
    val hijriMonthBn: String get() = TripleDateEngine.hijriMonthsBn[hijriMonthIndex]
    val hijriMonthEn: String get() = TripleDateEngine.hijriMonthsEn[hijriMonthIndex]

    val shortBn: String
        get() = "${TripleDateEngine.toBanglaDigits(gregorianDay)} ${englishMonthBn}"
    val shortEn: String
        get() = "$gregorianDay ${englishMonthEn.take(3)}"
}

data class CalendarAnswer(
    val text: String,
    val lang: SpeechLang,
    val date: LocalDate? = null,
    val days: List<DayView> = emptyList()
)

/**
 * Temporal question answering over the local calendar store.
 * Resolves "আজ", "কাল", "আগামী শুক্রবার", "এই মাসে কবে ছুটি", specific dates,
 * then answers like a person would, in one clean sentence.
 */
object CalendarReasoner {

    /** Fixed national days used when no imported page covers the month. */
    val knownHolidays: Map<Pair<Int, Int>, Pair<String, String>> = mapOf(
        Pair(2, 21) to ("শহীদ দিবস ও আন্তর্জাতিক মাতৃভাষা দিবস" to "International Mother Language Day"),
        Pair(3, 26) to ("মহান স্বাধীনতা দিবস" to "Independence Day"),
        Pair(4, 14) to ("পহেলা বৈশাখ ও বাংলা নববর্ষ" to "Pohela Boishakh, Bangla New Year"),
        Pair(5, 1) to ("মহান মে দিবস" to "May Day"),
        Pair(8, 15) to ("জাতীয় শোক দিবস" to "National Mourning Day"),
        Pair(12, 16) to ("মহান বিজয় দিবস" to "Victory Day"),
        Pair(12, 25) to ("বড়দিন" to "Christmas Day")
    )

    private fun knownHoliday(date: LocalDate): Pair<String, String>? =
        knownHolidays[Pair(date.monthValue, date.dayOfMonth)]

    fun dayView(date: LocalDate, store: CalendarStore?, hijriOffset: Int = 0): DayView {
        val rec = runCatching { store?.find(date) }.getOrNull()
        val computed = TripleDateEngine.triple(date, hijriOffset)
        val known = knownHoliday(date)
        val isHoliday = rec?.isHoliday == true || known != null
        val holidayName = rec?.holidayName ?: known?.first
        return DayView(
            date = date,
            weekdayBn = computed.weekdayBn,
            weekdayEn = computed.weekdayEn,
            gregorianDay = date.dayOfMonth,
            gregorianMonthIndex = date.monthValue - 1,
            gregorianYear = date.year,
            banglaDay = rec?.banglaDay ?: computed.bangla.day,
            banglaMonthIndex = rec?.banglaMonthIndex ?: computed.bangla.monthIndex,
            banglaYear = rec?.banglaYear ?: computed.bangla.year,
            hijriDay = rec?.hijriDay ?: computed.hijri.day,
            hijriMonthIndex = rec?.hijriMonthIndex ?: computed.hijri.monthIndex,
            hijriYear = rec?.hijriYear ?: computed.hijri.year,
            isHoliday = isHoliday,
            holidayName = holidayName,
            fromImportedCalendar = rec != null && rec.source == "ocr",
            source = rec?.source ?: "computed"
        )
    }

    fun monthDays(year: Int, month: Int, store: CalendarStore?, hijriOffset: Int = 0): List<DayView> {
        val ym = YearMonth.of(year, month)
        val storeRecords = runCatching { store?.monthDays(year, month) }.getOrNull().orEmpty().associateBy { it.date }
        return (1..ym.lengthOfMonth()).map { d ->
            val date = ym.atDay(d)
            val rec = storeRecords[date]
            if (rec != null) {
                dayViewWithRecord(date, rec, hijriOffset)
            } else {
                dayView(date, store, hijriOffset)
            }
        }
    }

    private fun dayViewWithRecord(date: LocalDate, rec: CalendarDayRecord, hijriOffset: Int): DayView {
        val computed = TripleDateEngine.triple(date, hijriOffset)
        val known = knownHoliday(date)
        return DayView(
            date = date,
            weekdayBn = computed.weekdayBn,
            weekdayEn = computed.weekdayEn,
            gregorianDay = date.dayOfMonth,
            gregorianMonthIndex = date.monthValue - 1,
            gregorianYear = date.year,
            banglaDay = rec.banglaDay,
            banglaMonthIndex = rec.banglaMonthIndex,
            banglaYear = rec.banglaYear,
            hijriDay = rec.hijriDay,
            hijriMonthIndex = rec.hijriMonthIndex,
            hijriYear = rec.hijriYear,
            isHoliday = rec.isHoliday || known != null,
            holidayName = rec.holidayName ?: known?.first,
            fromImportedCalendar = rec.source == "ocr",
            source = rec.source
        )
    }

    fun holidaysOfMonth(year: Int, month: Int, store: CalendarStore?, hijriOffset: Int = 0): List<DayView> =
        monthDays(year, month, store, hijriOffset).filter { it.isHoliday }

    // ---------- Question answering ----------

    fun answer(question: String, today: LocalDate, store: CalendarStore?, hijriOffset: Int = 0): CalendarAnswer {
        val lang = if (TtsScriptRouter.detectPrimary(question) == SpeechLang.ENGLISH) SpeechLang.ENGLISH else SpeechLang.BANGLA
        val q = question.trim()
        val lower = q.lowercase(Locale.ENGLISH)
        val normalizedDigits = TripleDateEngine.fromArabicIndicDigits(TripleDateEngine.fromBanglaDigits(q))

        // 1) Holidays of this month
        if (isMonthHolidayQuestion(q, lower)) {
            val list = holidaysOfMonth(today.year, today.monthValue, store, hijriOffset)
            val monthBn = TripleDateEngine.gregorianMonthsBn[today.monthValue - 1]
            val monthEn = TripleDateEngine.gregorianMonthsEn[today.monthValue - 1]
            val bn = if (list.isEmpty()) {
                "$monthBn মাসে ছুটির তালিকায় কোনো দিন নেই।"
            } else {
                "$monthBn মাসে মোট ${TripleDateEngine.toBanglaDigits(list.size)} দিন ছুটি আছে। " +
                    list.joinToString("; ") { d ->
                        "${TripleDateEngine.toBanglaDigits(d.gregorianDay)} ${d.englishMonthBn} ${d.weekdayBn}" +
                            (d.holidayName?.let { " — $it" } ?: "")
                    } + "।"
            }
            val en = if (list.isEmpty()) {
                "There is no holiday in $monthEn this month."
            } else {
                "$monthEn has ${list.size} holiday(s): " +
                    list.joinToString("; ") { d ->
                        "${TripleDateEngine.englishOrdinal(d.gregorianDay)} $monthEn ${d.weekdayEn}" +
                            (d.holidayName?.let { " — $it" } ?: "")
                    } + "."
            }
            return CalendarAnswer(if (lang == SpeechLang.ENGLISH) en else bn, lang, null, list)
        }

        // 2) Next holiday
        if (isNextHolidayQuestion(q, lower)) {
            var found: DayView? = null
            var d = today
            for (i in 0..400) {
                val v = dayView(d, store, hijriOffset)
                if (v.isHoliday) {
                    found = v
                    break
                }
                d = d.plusDays(1)
            }
            if (found == null) {
                return CalendarAnswer(
                    if (lang == SpeechLang.ENGLISH) "No upcoming holiday was found in the next 400 days."
                    else "আগামী ৪০০ দিনে কোনো ছুটি পাওয়া যায়নি।",
                    lang
                )
            }
            return dateAnswer(found, today, lang, store, hijriOffset)
        }

        // 3) A specific date or relative date
        val target = resolveDate(q, today, store, hijriOffset) ?: today
        return dateAnswer(dayView(target, store, hijriOffset), today, lang, store, hijriOffset)
    }

    private fun dateAnswer(view: DayView, today: LocalDate, lang: SpeechLang, store: CalendarStore?, hijriOffset: Int): CalendarAnswer {
        val prefixBn = when {
            view.date == today -> "আজ "
            view.date == today.plusDays(1) -> "আগামীকাল "
            else -> ""
        }
        val prefixEn = when {
            view.date == today -> "today is "
            view.date == today.plusDays(1) -> "tomorrow is "
            else -> ""
        }
        val bn = buildString {
            append("ক্যালেন্ডার অনুযায়ী ")
            if (prefixBn.isEmpty()) append(view.weekdayBn).append(", ") else append(prefixBn)
            if (prefixBn.isNotEmpty()) append(view.weekdayBn).append(", ")
            append("ইংরেজি ${TripleDateEngine.banglaOrdinal(view.gregorianDay)} ${view.englishMonthBn} ${TripleDateEngine.toBanglaDigits(view.gregorianYear)}, ")
            append("বাংলা ${TripleDateEngine.banglaOrdinal(view.banglaDay)} ${view.banglaMonthBn} ${TripleDateEngine.toBanglaDigits(view.banglaYear)} এবং ")
            append("হিজরি ${TripleDateEngine.toBanglaDigits(view.hijriDay)} ${view.hijriMonthBn} ${TripleDateEngine.toBanglaDigits(view.hijriYear)}। ")
            if (view.isHoliday) {
                val name = view.holidayName
                if (name != null) append("দিনটি $name উপলক্ষে ছুটি থাকবে। ")
                else append("দিনটি ছুটির তালিকায় আছে। ")
            } else {
                append("দিনটি ছুটির তালিকায় নেই। ")
            }
            if (view.fromImportedCalendar) append("এই তথ্য আপনার ইমপোর্ট করা ক্যালেন্ডার থেকে নেওয়া হয়েছে।")
        }.trim()

        val en = buildString {
            append("According to the calendar, ")
            append(prefixEn)
            append(view.weekdayEn).append(", ")
            append("${TripleDateEngine.englishOrdinal(view.gregorianDay)} ${view.englishMonthEn} ${view.gregorianYear}. ")
            append("Bangla date: ${view.banglaDay} ${view.banglaMonthEn} ${view.banglaYear}. ")
            append("Hijri date: ${view.hijriDay} ${view.hijriMonthEn} ${view.hijriYear}. ")
            if (view.isHoliday) {
                val name = view.holidayName
                if (name != null) append("It is a holiday for $name. ") else append("It is listed as a holiday. ")
            } else {
                append("It is not listed as a holiday. ")
            }
            if (view.fromImportedCalendar) append("This comes from your imported calendar.")
        }.trim()

        return CalendarAnswer(if (lang == SpeechLang.ENGLISH) en else bn, lang, view.date, listOf(view))
    }

    private fun isMonthHolidayQuestion(q: String, lower: String): Boolean {
        val monthRef = listOf("এই মাসে", "এ মাসে", "চলতি মাসে", "এই মাসের", "this month", "current month", "هذا الشهر")
        val holidayRef = listOf("ছুটি", "বন্ধ", "holiday", "holidays", "vacation", "عطلة")
        return monthRef.any { q.contains(it) || lower.contains(it) } && holidayRef.any { q.contains(it) || lower.contains(it) }
    }

    private fun isNextHolidayQuestion(q: String, lower: String): Boolean {
        val nextRef = listOf("পরের ছুটি", "আগামী ছুটি", "সামনের ছুটি", "next holiday", "next vacation", "العطلة القادمة")
        return nextRef.any { q.contains(it) || lower.contains(it) }
    }

    // ---------- Date resolution ----------

    fun resolveDate(question: String, today: LocalDate, store: CalendarStore? = null, hijriOffset: Int = 0): LocalDate? {
        val lower = question.lowercase(Locale.ENGLISH)
        val digits = TripleDateEngine.fromArabicIndicDigits(TripleDateEngine.fromBanglaDigits(question))

        // 1) Explicit Gregorian date: "25 December", "২৫ ডিসেম্বর ২০২৬", "25th Dec"
        parseGregorianDate(digits, today)?.let { return it }

        // 2) Explicit Bangla date: "১০ই পৌষ"
        parseBanglaDate(digits, today)?.let { return it }

        // 3) Relative words
        if (containsAny(lower, question, "আগামী পরশু", "পরশু", "day after tomorrow", "بعد غد")) return today.plusDays(2)
        if (containsAny(lower, question, "গত পরশু", "day before yesterday")) return today.minusDays(2)
        if (containsAny(lower, question, "আগামীকাল", "কাল", "tomorrow", "غدا")) return today.plusDays(1)
        if (containsAny(lower, question, "গতকাল", "yesterday", "أمس")) return today.minusDays(1)
        if (containsAny(lower, question, "আজ", "today", "اليوم")) return today
        if (containsAny(lower, question, "আগামী সপ্তাহ", "সামনের সপ্তাহ", "পরের সপ্তাহ", "next week", "الأسبوع القادم")) return today.plusDays(7)
        if (containsAny(lower, question, "গত সপ্তাহ", "last week", "الأسبوع الماضي")) return today.minusDays(7)

        // 4) Weekday with optional next/this qualifier
        val weekday = findWeekday(question)
        if (weekday != null) {
            val targetDow = weekday.value
            val todayDow = today.dayOfWeek.value
            var delta = (targetDow - todayDow + 7) % 7
            val nextRef = containsAny(lower, question, "আগামী", "পরের", "সামনের", "next", "coming", "القادم")
            val thisRef = containsAny(lower, question, "এই ", "this ", "current", "هذا")
            if (nextRef && !thisRef && delta == 0) delta = 7
            return today.plusDays(delta.toLong())
        }

        // 5) Bangla month without day -> day 1 of that month closest to today
        return null
    }

    private fun containsAny(lower: String, original: String, vararg words: String): Boolean =
        words.any { original.contains(it) || lower.contains(it.lowercase(Locale.ENGLISH)) }

    private val gregorianNames: List<Pair<String, Int>> = buildList {
        val en = TripleDateEngine.gregorianMonthsEn
        val bn = TripleDateEngine.gregorianMonthsBn
        for (i in 0 until 12) {
            add(en[i].lowercase() to i)
            add(en[i].take(3).lowercase() to i)
            add(bn[i] to i)
        }
    }.sortedByDescending { it.first.length }

    private fun parseGregorianDate(text: String, today: LocalDate): LocalDate? {
        val lower = text.lowercase(Locale.ENGLISH)
        for ((name, idx) in gregorianNames) {
            val regex = Regex("(?<![\\p{L}\\p{N}])" + Regex.escape(name) + "(?![\\p{L}])")
            val m = regex.find(lower) ?: continue
            // Day number right before the month ("25 December", "25th December") or right after ("December 25")
            val before = Regex("(\\d{1,2})\\s*(?:শে|ই|লা|রা|ঠা|st|nd|rd|th)?\\s*$").find(text.substring(0, m.range.first))
            val after = Regex("^\\s*(?:,)?\\s*(\\d{1,2})").find(text.substring(m.range.last + 1))
            val day = before?.groupValues?.get(1)?.toIntOrNull() ?: after?.groupValues?.get(1)?.toIntOrNull() ?: continue
            if (day !in 1..31) continue
            val yearMatch = Regex("\\b(20\\d{2})\\b").find(text)?.groupValues?.get(1)?.toIntOrNull()
            var year = yearMatch ?: today.year
            var date = runCatching { LocalDate.of(year, idx + 1, day) }.getOrNull() ?: continue
            if (yearMatch == null && date.isBefore(today.minusDays(180))) {
                date = runCatching { LocalDate.of(year + 1, idx + 1, day) }.getOrNull() ?: date
            }
            return date
        }
        return null
    }

    private fun parseBanglaDate(text: String, today: LocalDate): LocalDate? {
        for ((idx, name) in TripleDateEngine.banglaMonthsBn.withIndex()) {
            val m = Regex(Regex.escape(name)).find(text) ?: continue
            val before = Regex("(\\d{1,2})\\s*(?:শে|ই|লা|রা|ঠা)?").findAll(text.substring(0, m.range.first)).lastOrNull()
            val day = before?.groupValues?.get(1)?.toIntOrNull() ?: continue
            val approx = TripleDateEngine.banglaDate(today).year
            val candidates = listOf(approx - 1, approx, approx + 1)
                .mapNotNull { y -> TripleDateEngine.fromBangla(y, idx, day) }
            return candidates.minByOrNull { kotlin.math.abs(it.toEpochDay() - today.toEpochDay()) }
        }
        return null
    }

    private fun findWeekday(question: String): DayOfWeek? {
        val words = question.split(Regex("[\\s,।.!?;:]+")).filter { it.isNotBlank() }
        // Check longer words first so "শুক্রবার" wins over "শুক্র".
        for (w in words.sortedByDescending { it.length }) {
            TripleDateEngine.parseWeekday(w)?.let { return it }
        }
        return null
    }
}
