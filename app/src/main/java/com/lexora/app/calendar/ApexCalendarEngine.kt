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

    val BN_MONTHS = listOf(
        "বৈশাখ", "জ্যৈষ্ঠ", "আষাঢ়", "শ্রাবণ", "ভাদ্র", "আশ্বিন",
        "কার্তিক", "অগ্রহায়ণ", "পৌষ", "মাঘ", "ফাল্গুন", "চৈত্র"
    )
    val BN_MONTHS_EN = listOf(
        "Boishakh", "Jyoishtho", "Asharh", "Srabon", "Bhadro", "Ashwin",
        "Kartik", "Ogrohayon", "Poush", "Magh", "Falgun", "Choitro"
    )
    val HIJRI_MONTHS_BN = listOf(
        "মুহাররম", "সফর", "রবিউল আউয়াল", "রবিউস সানি", "জমাদিউল আউয়াল", "জমাদিউস সানি",
        "রজব", "শাবান", "রমজান", "শাওয়াল", "জিলকদ", "জিলহজ"
    )
    val HIJRI_MONTHS_EN = listOf(
        "Muharram", "Safar", "Rabi al-Awwal", "Rabi al-Thani", "Jumada al-Awwal", "Jumada al-Thani",
        "Rajab", "Shaban", "Ramadan", "Shawwal", "Dhul Qadah", "Dhul Hijjah"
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

    fun banglaMonthIndexOf(name: String?): Int {
        if (name.isNullOrBlank()) return -1
        val n = name.trim()
        BN_MONTHS.indexOfFirst { it == n }.takeIf { it >= 0 }?.let { return it }
        BN_MONTHS_EN.indexOfFirst { it.equals(n, ignoreCase = true) }.takeIf { it >= 0 }?.let { return it }
        return -1
    }

    fun hijriMonthIndexOf(name: String?): Int {
        if (name.isNullOrBlank()) return -1
        val n = name.trim()
        HIJRI_MONTHS_BN.indexOfFirst { it == n }.takeIf { it >= 0 }?.let { return it }
        HIJRI_MONTHS_EN.indexOfFirst { it.equals(n, ignoreCase = true) }.takeIf { it >= 0 }?.let { return it }
        return -1
    }

    fun holidaysInMonth(context: Context, year: Int, month: Int): Map<String, String> {
        val out = linkedMapOf<String, String>()
        val prefix = String.format(Locale.US, "%04d-%02d-", year, month + 1)
        val h = helper(context)
        h.readableDatabase.use { db ->
            val c = db.query(
                TABLE,
                arrayOf("gregorian_date", "holiday_name"),
                "is_holiday = 1 AND gregorian_date LIKE ?",
                arrayOf("$prefix%"),
                null,
                null,
                "gregorian_date"
            )
            c.use {
                while (it.moveToNext()) {
                    out[it.getString(0)] = it.getString(1) ?: ""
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

    /**
     * Bangladesh Bangla calendar, 2019 (1425+) reform:
     * Boishakh–Bhadro = 31 days (5x31), Ashwin–Magh = 30 days (5x30),
     * Falgun = 29 days (30 in a Gregorian leap year — which is startOfYear + 1!),
     * Choitro = 30 days.
     */
    fun banglaDate(gy: Int, gm: Int, gd: Int): Triple<Int, Int, Int> {
        val startOfYear = if (gm > 4 || (gm == 4 && gd >= 14)) gy else gy - 1
        val start = java.util.GregorianCalendar(startOfYear, java.util.Calendar.APRIL, 14).timeInMillis
        val now = java.util.GregorianCalendar(gy, gm - 1, gd).timeInMillis
        val dayOfYear = Math.round((now - start) / 86_400_000.0).toInt() + 1
        val banglaYear = startOfYear - 593
        // Falgun falls in February–March of (startOfYear + 1).
        val leap = java.util.GregorianCalendar().isLeapYear(startOfYear + 1)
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
        return HijriDate(d, HIJRI_MONTHS_BN[m], HIJRI_MONTHS_EN[m], y)
    }

    private fun readDayRow(base: DayInfo, c: android.database.Cursor): DayInfo {
        val bnDay = c.getInt(c.getColumnIndexOrThrow("bangla_day"))
        val bnMonthRaw = c.getString(c.getColumnIndexOrThrow("bangla_month"))
        val bnYear = c.getInt(c.getColumnIndexOrThrow("bangla_year"))
        val hijriDay = c.getInt(c.getColumnIndexOrThrow("hijri_day"))
        val hijriMonthRaw = c.getString(c.getColumnIndexOrThrow("hijri_month"))
        val hijriYear = c.getInt(c.getColumnIndexOrThrow("hijri_year"))
        val holiday = c.getInt(c.getColumnIndexOrThrow("is_holiday")) == 1
        val holidayName = c.getString(c.getColumnIndexOrThrow("holiday_name"))
        val source = c.getString(c.getColumnIndexOrThrow("source")) ?: SOURCE_CALCULATED

        val bnIdx = banglaMonthIndexOf(bnMonthRaw)
        val hijIdx = hijriMonthIndexOf(hijriMonthRaw)

        // Preserve verified user-confirmed Bangla and Hijri dates verbatim instead of overwriting with compute().
        return if (source == SOURCE_VERIFIED) {
            base.copy(
                banglaDay = if (bnDay in 1..31) bnDay else base.banglaDay,
                banglaMonth = if (bnIdx >= 0) BN_MONTHS[bnIdx] else (bnMonthRaw?.takeIf { it.isNotBlank() } ?: base.banglaMonth),
                banglaMonthEn = if (bnIdx >= 0) BN_MONTHS_EN[bnIdx] else base.banglaMonthEn,
                banglaYear = if (bnYear in 1300..1600) bnYear else base.banglaYear,
                hijriDay = if (hijriDay in 1..30) hijriDay else base.hijriDay,
                hijriMonth = if (hijIdx >= 0) HIJRI_MONTHS_BN[hijIdx] else (hijriMonthRaw?.takeIf { it.isNotBlank() } ?: base.hijriMonth),
                hijriMonthEn = if (hijIdx >= 0) HIJRI_MONTHS_EN[hijIdx] else base.hijriMonthEn,
                hijriYear = if (hijriYear in 1300..1600) hijriYear else base.hijriYear,
                isHoliday = holiday,
                holidayName = holidayName,
                source = source
            )
        } else {
            base.copy(
                isHoliday = holiday,
                holidayName = holidayName,
                source = source
            )
        }
    }

    private fun readCached(context: Context, iso: String): DayInfo? {
        val h = helper(context)
        h.readableDatabase.use { db ->
            val c = db.query(TABLE, null, "gregorian_date = ?", arrayOf(iso), null, null, null)
            c.use {
                if (!it.moveToFirst()) return null
                val base = compute(SimpleDateFormat("yyyy-MM-dd", Locale.US).parse(iso) ?: Date())
                return readDayRow(base, it)
            }
        }
    }

    /** Writes verified (or computed) rows. Verified rows are never overwritten by SOURCE_CALCULATED. */
    fun write(context: Context, days: List<DayInfo>, source: String) {
        val h = helper(context)
        h.writableDatabase.use { db ->
            db.beginTransaction()
            try {
                for (d in days) {
                    if (source != SOURCE_VERIFIED) {
                        val existing = db.query(
                            TABLE, arrayOf("source"), "gregorian_date = ?", arrayOf(d.isoDate), null, null, null
                        ).use { cur -> if (cur.moveToFirst()) cur.getString(0) else null }
                        if (existing == SOURCE_VERIFIED) continue
                    }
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

    /** Reads all days in a Gregorian month, preferring verified SQLite rows over computed dates. */
    fun monthDays(context: Context, year: Int, month: Int): List<DayInfo> {
        val baseList = monthDays(year, month)
        val prefix = String.format(Locale.US, "%04d-%02d-", year, month + 1)
        val byIso = HashMap<String, DayInfo>(baseList.size)
        baseList.forEach { byIso[it.isoDate] = it }
        runCatching {
            helper(context).readableDatabase.use { db ->
                db.query(
                    TABLE, null, "gregorian_date LIKE ?", arrayOf("$prefix%"), null, null, "gregorian_date"
                ).use { c ->
                    while (c.moveToNext()) {
                        val iso = c.getString(c.getColumnIndexOrThrow("gregorian_date"))
                        val base = byIso[iso] ?: continue
                        byIso[iso] = readDayRow(base, c)
                    }
                }
            }
        }
        return baseList.map { byIso[it.isoDate] ?: it }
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
