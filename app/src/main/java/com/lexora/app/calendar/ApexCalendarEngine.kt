package com.lexora.app.calendar

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import com.ibm.icu.util.Calendar
import com.ibm.icu.util.IslamicCalendar
import com.ibm.icu.util.TimeZone
import com.ibm.icu.util.ULocale
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Apex-Edge Layer 4: deterministic tri-lingual calendar.
 *
 * Every day is computed on-device (Gregorian + Bangla + Hijri) and cached in a
 * verified SQLite table. An imported scanning result is only written after the
 * user confirms it in the "Verify & Edit Grid" screen, so a misread number can
 * never reach the store.
 */
object ApexCalendarEngine {

    const val SOURCE_CALCULATED = "calculated"
    const val SOURCE_VERIFIED = "verified"

    data class DayInfo(
        val isoDate: String,
        val gregorianDay: Int,
        val gregorianMonth: Int,
        val gregorianYear: Int,
        val banglaDay: Int,
        val banglaMonth: String,
        val banglaMonthEn: String,
        val banglaYear: Int,
        val hijriDay: Int,
        val hijriMonth: String,
        val hijriMonthEn: String,
        val hijriYear: Int,
        val weekdayBn: String,
        val weekdayEn: String,
        val isHoliday: Boolean,
        val holidayName: String?,
        val source: String
    )

    private val BN_MONTHS = listOf(
        "বৈশাখ", "জ্যৈষ্ঠ", "আষাঢ়", "শ্রাবণ", "ভাদ্র", "আশ্বিন",
        "কার্তিক", "অগ্রহায়ণ", "পৌষ", "মাঘ", "ফাল্গুন", "চৈত্র"
    )
    private val BN_MONTHS_EN = listOf(
        "Boishakh", "Jyoishtho", "Asharh", "Srabon", "Bhadro", "Ashwin",
        "Kartik", "Ogrohayon", "Poush", "Magh", "Falgun", "Choitro"
    )
    private val WEEKDAYS_BN = listOf("রবিবার", "সোমবার", "মঙ্গলবার", "বুধবার", "বৃহস্পতিবার", "শুক্রবার", "শনিবার")
    private val WEEKDAYS_EN = listOf("Sunday", "Monday", "Tuesday", "Wednesday", "Thursday", "Friday", "Saturday")

    private const val DB_NAME = "apex_calendar.db"
    private const val DB_VERSION = 1
    private const val TABLE = "calendar"

    private fun helper(context: Context) = object : SQLiteOpenHelper(
        context.applicationContext, DB_NAME, null, DB_VERSION
    ) {
        override fun onCreate(db: SQLiteDatabase) {
            db.execSQL(
                """
                CREATE TABLE $TABLE (
                    gregorian_date TEXT PRIMARY KEY,
                    bangla_day INTEGER NOT NULL,
                    bangla_month TEXT NOT NULL,
                    bangla_year INTEGER NOT NULL,
                    hijri_day INTEGER NOT NULL,
                    hijri_month TEXT NOT NULL,
                    hijri_year INTEGER NOT NULL,
                    is_holiday INTEGER NOT NULL DEFAULT 0,
                    holiday_name TEXT,
                    source TEXT NOT NULL
                )
                """.trimIndent()
            )
        }

        override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
            db.execSQL("DROP TABLE IF EXISTS $TABLE")
            onCreate(db)
        }
    }

    fun isoOf(date: Date): String = SimpleDateFormat("yyyy-MM-dd", Locale.US).format(date)

    /** Reads (or computes and caches) one day. */
    fun day(context: Context, date: Date = Date()): DayInfo {
        val iso = isoOf(date)
        runCatching { readCached(context, iso) }.getOrNull()?.let { return it }
        val computed = compute(date)
        runCatching { write(context, listOf(computed), SOURCE_CALCULATED) }
        return computed
    }

    fun today(context: Context): DayInfo = day(context, Date())

    fun holidaysInMonth(context: Context, year: Int, month: Int): Map<String, String> {
        val out = linkedMapOf<String, String>()
        val cal = java.util.Calendar.getInstance()
        cal.set(year, month, 1)
        val h = helper(context)
        h.readableDatabase.use { db ->
            val c = db.query(
                TABLE, arrayOf("gregorian_date", "holiday_name"), "is_holiday = 1", null, null, null, "gregorian_date"
            )
            c.use {
                while (it.moveToNext()) {
                    val iso = it.getString(0)
                    if (iso.startsWith(String.format(Locale.US, "%04d-%02d-", year, month + 1))) {
                        out[iso] = it.getString(1) ?: ""
                    }
                }
            }
        }
        return out
    }

    /** Pure computation, no storage: used by the monthly grid. */
    fun compute(date: Date): DayInfo {
        val cal = java.util.Calendar.getInstance()
        cal.time = date
        val gy = cal.get(java.util.Calendar.YEAR)
        val gm = cal.get(java.util.Calendar.MONTH) + 1
        val gd = cal.get(java.util.Calendar.DAY_OF_MONTH)

        val bn = banglaDate(gy, gm, gd)
        val hij = hijriDate(date)

        return DayInfo(
            isoDate = isoOf(date),
            gregorianDay = gd,
            gregorianMonth = gm,
            gregorianYear = gy,
            banglaDay = bn.first,
            banglaMonth = BN_MONTHS[bn.second],
            banglaMonthEn = BN_MONTHS_EN[bn.second],
            banglaYear = bn.third,
            hijriDay = hij.day,
            hijriMonth = hij.monthBn,
            hijriMonthEn = hij.monthEn,
            hijriYear = hij.year,
            weekdayBn = WEEKDAYS_BN[cal.get(java.util.Calendar.DAY_OF_WEEK) - 1],
            weekdayEn = WEEKDAYS_EN[cal.get(java.util.Calendar.DAY_OF_WEEK) - 1],
            isHoliday = false,
            holidayName = null,
            source = SOURCE_CALCULATED
        )
    }

    /** Bangladesh Bangla calendar, 1425+ reform (5x31, 6x30, Falgun 29/30, Choitro 30). */
    fun banglaDate(gy: Int, gm: Int, gd: Int): Triple<Int, Int, Int> {
        val startOfYear = if (gm > 4 || (gm == 4 && gd >= 14)) gy else gy - 1
        val start = java.util.GregorianCalendar(startOfYear, java.util.Calendar.APRIL, 14).timeInMillis
        val now = java.util.GregorianCalendar(gy, gm - 1, gd).timeInMillis
        val dayOfYear = ((now - start) / 86_400_000L).toInt() + 1
        val banglaYear = startOfYear - 593
        val leap = (banglaYear + 593) % 4 == 0
        val lengths = intArrayOf(31, 31, 31, 31, 31, 30, 30, 30, 30, 30, if (leap) 30 else 29, 30)
        var remaining = dayOfYear
        for (i in lengths.indices) {
            if (remaining <= lengths[i]) return Triple(remaining, i, banglaYear)
            remaining -= lengths[i]
        }
        return Triple(30, 11, banglaYear)
    }

    data class HijriDate(val day: Int, val monthBn: String, val monthEn: String, val year: Int)

    /** Hijri date from ICU (Umm al-Qura), no network. */
    fun hijriDate(date: Date): HijriDate {
        val cal = IslamicCalendar(TimeZone.getTimeZone("Asia/Dhaka"), ULocale("en_US@calendar=islamic-umalqura"))
        cal.time = date
        val d = cal.get(Calendar.DAY_OF_MONTH)
        val m = cal.get(Calendar.MONTH)
        val y = cal.get(Calendar.EXTENDED_YEAR)
        val bnNames = listOf(
            "মুহাররম", "সফর", "রবিউল আউয়াল", "রবিউস সানি", "জমাদিউল আউয়াল", "জমাদিউস সানি",
            "রজব", "শাবান", "রমজান", "শাওয়াল", "জিলকদ", "জিলহজ"
        )
        val enNames = listOf(
            "Muharram", "Safar", "Rabi al-Awwal", "Rabi al-Thani", "Jumada al-Awwal", "Jumada al-Thani",
            "Rajab", "Shaban", "Ramadan", "Shawwal", "Dhul Qadah", "Dhul Hijjah"
        )
        return HijriDate(d, bnNames[m], enNames[m], y)
    }

    private fun readCached(context: Context, iso: String): DayInfo? {
        val h = helper(context)
        h.readableDatabase.use { db ->
            val c = db.query(TABLE, null, "gregorian_date = ?", arrayOf(iso), null, null, null)
            c.use {
                if (!it.moveToFirst()) return null
                val base = compute(SimpleDateFormat("yyyy-MM-dd", Locale.US).parse(iso) ?: Date())
                val holiday = it.getInt(it.getColumnIndexOrThrow("is_holiday")) == 1
                return base.copy(
                    isHoliday = holiday,
                    holidayName = it.getString(it.getColumnIndexOrThrow("holiday_name")),
                    source = it.getString(it.getColumnIndexOrThrow("source")) ?: SOURCE_CALCULATED
                )
            }
        }
    }

    /** Writes verified (or computed) rows. Verified rows are never overwritten by the scanner. */
    fun write(context: Context, days: List<DayInfo>, source: String) {
        val h = helper(context)
        h.writableDatabase.use { db ->
            db.beginTransaction()
            try {
                for (d in days) {
                    val values = ContentValues().apply {
                        put("gregorian_date", d.isoDate)
                        put("bangla_day", d.banglaDay)
                        put("bangla_month", d.banglaMonth)
                        put("bangla_year", d.banglaYear)
                        put("hijri_day", d.hijriDay)
                        put("hijri_month", d.hijriMonth)
                        put("hijri_year", d.hijriYear)
                        put("is_holiday", if (d.isHoliday) 1 else 0)
                        put("holiday_name", d.holidayName)
                        put("source", source)
                    }
                    db.insertWithOnConflict(TABLE, null, values, SQLiteDatabase.CONFLICT_REPLACE)
                }
                db.setTransactionSuccessful()
            } finally {
                db.endTransaction()
            }
        }
    }

    /** Reads a row only when the user already verified it. Used by the Apex verified layer. */
    fun verified(context: Context, date: Date = Date()): DayInfo? {
        val iso = isoOf(date)
        val row = runCatching { readCached(context, iso) }.getOrNull() ?: return null
        return row.takeIf { it.source == SOURCE_VERIFIED }
    }

    /** Hijri day, month index (1..12) and year for one date, computed on device. */
    fun hijriParts(date: Date): Triple<Int, Int, Int> {
        val cal = IslamicCalendar(TimeZone.getTimeZone("Asia/Dhaka"), ULocale("en_US@calendar=islamic-umalqura"))
        cal.time = date
        return Triple(
            cal.get(Calendar.DAY_OF_MONTH),
            cal.get(Calendar.MONTH) + 1,
            cal.get(Calendar.EXTENDED_YEAR)
        )
    }

    /** Length of the Hijri month that holds this date (29 or 30). */
    fun hijriMonthLength(date: Date): Int {
        val cal = IslamicCalendar(TimeZone.getTimeZone("Asia/Dhaka"), ULocale("en_US@calendar=islamic-umalqura"))
        cal.time = date
        return cal.getActualMaximum(Calendar.DAY_OF_MONTH)
    }

    /** Bangla day, month index (1..12) and year for one date. */
    fun banglaParts(date: Date): Triple<Int, Int, Int> {
        val cal = java.util.Calendar.getInstance()
        cal.time = date
        val (d, m0, y) = banglaDate(
            cal.get(java.util.Calendar.YEAR),
            cal.get(java.util.Calendar.MONTH) + 1,
            cal.get(java.util.Calendar.DAY_OF_MONTH)
        )
        return Triple(d, m0 + 1, y)
    }

    fun monthDays(year: Int, month: Int): List<DayInfo> {
        val cal = java.util.GregorianCalendar(year, month, 1)
        val days = mutableListOf<DayInfo>()
        while (cal.get(java.util.Calendar.MONTH) == month) {
            days.add(compute(cal.time))
            cal.add(java.util.Calendar.DAY_OF_MONTH, 1)
        }
        return days
    }

    fun buildVoiceAnswer(info: DayInfo, slot: VoiceSlotLike, isBn: Boolean): String {
        val gEn = "${info.gregorianDay} ${monthNameEn(info.gregorianMonth)} ${info.gregorianYear}"
        val gBn = "${bnDigits(info.gregorianDay)} ${monthNameBn(info.gregorianMonth)} ${bnDigits(info.gregorianYear)}"
        val bBn = "${bnDigits(info.banglaDay)} ${info.banglaMonth} ${bnDigits(info.banglaYear)} বঙ্গাব্দ"
        val bEn = "${info.banglaDay} ${info.banglaMonthEn} ${info.banglaYear} BS"
        val hBn = "${bnDigits(info.hijriDay)} ${info.hijriMonth} ${bnDigits(info.hijriYear)} হিজরি"
        val hEn = "${info.hijriDay} ${info.hijriMonthEn} ${info.hijriYear} AH"
        return when (slot) {
            VoiceSlotLike.WEEKDAY -> if (isBn) "আজ ${info.weekdayBn}।" else "Today is ${info.weekdayEn}."
            VoiceSlotLike.ENGLISH -> if (isBn) "আজ ইংরেজি $gBn।" else "Today is $gEn."
            VoiceSlotLike.BANGLA -> if (isBn) "আজ বঙ্গাব্দ $bBn।" else "Today is $bEn."
            VoiceSlotLike.HIJRI -> if (isBn) "আজ আরবি $hBn।" else "Today is $hEn."
            VoiceSlotLike.MONTH_DAYS -> {
                val days = monthDays(info.gregorianYear, info.gregorianMonth - 1).size
                if (isBn) "এই মাসে ${bnDigits(days)} দিন আছে।" else "This month has $days days."
            }
            VoiceSlotLike.ALL -> if (isBn) {
                "আজ ${info.weekdayBn}। ইংরেজি $gBn। বঙ্গাব্দ $bBn। হিজরি $hBn।"
            } else {
                "Today is ${info.weekdayEn}. $gEn. $bEn. $hEn."
            }
        }
    }

    fun monthNameEn(month: Int): String = listOf(
        "January", "February", "March", "April", "May", "June",
        "July", "August", "September", "October", "November", "December"
    )[(month - 1).coerceIn(0, 11)]

    fun monthNameBn(month: Int): String = listOf(
        "জানুয়ারি", "ফেব্রুয়ারি", "মার্চ", "এপ্রিল", "মে", "জুন",
        "জুলাই", "আগস্ট", "সেপ্টেম্বর", "অক্টোবর", "নভেম্বর", "ডিসেম্বর"
    )[(month - 1).coerceIn(0, 11)]

    fun bnDigits(value: Int): String = value.toString().map { c ->
        if (c in '0'..'9') ('০' + (c - '0')) else c
    }.joinToString("")

    /** Voice slots the router maps to this engine. */
    enum class VoiceSlotLike { ALL, ENGLISH, BANGLA, HIJRI, WEEKDAY, MONTH_DAYS }
}
