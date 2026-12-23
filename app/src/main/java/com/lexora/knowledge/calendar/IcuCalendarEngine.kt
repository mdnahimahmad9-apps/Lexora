package com.lexora.knowledge.calendar

import com.ibm.icu.util.IslamicCalendar
import java.time.LocalDate
import java.time.ZoneId
import java.util.Date
import java.util.GregorianCalendar

/**
 * Optional calendar engine backed by ICU4J.
 *
 * Hijri conversion uses `com.ibm.icu.util.IslamicCalendar` (civil/tabular
 * variant). Bangla conversion is delegated to [TripleDateEngine] because ICU4J
 * has no dedicated Bengali calendar; the deterministic Bengali rules there are
 * the verified source of truth. This engine is opt-in (see [useIcuHijri]).
 */
object IcuCalendarEngine {

    @Volatile
    var useIcuHijri: Boolean = false

    /** Hijri date for a Gregorian date using ICU4J IslamicCalendar. */
    fun hijriDate(gregorian: LocalDate): com.lexora.knowledge.calendar.HijriDate {
        val cal = IslamicCalendar()
        cal.time = Date.from(gregorian.atStartOfDay(ZoneId.systemDefault()).toInstant())
        val y = cal.get(IslamicCalendar.YEAR)
        val m = cal.get(IslamicCalendar.MONTH) // 0-based
        val d = cal.get(IslamicCalendar.DAY_OF_MONTH)
        return com.lexora.knowledge.calendar.HijriDate(year = y, monthIndex = m, day = d)
    }

    /** Gregorian date for a Hijri date using ICU4J IslamicCalendar. */
    fun hijriToGregorian(year: Int, monthIndex: Int, day: Int): LocalDate {
        val cal = IslamicCalendar()
        cal.set(IslamicCalendar.YEAR, year)
        cal.set(IslamicCalendar.MONTH, monthIndex)
        cal.set(IslamicCalendar.DAY_OF_MONTH, day)
        val instant = cal.time.toInstant()
        return instant.atZone(ZoneId.systemDefault()).toLocalDate()
    }

    /** Bangla date delegates to the deterministic engine. */
    fun banglaDate(gregorian: LocalDate) = TripleDateEngine.banglaDate(gregorian)
}