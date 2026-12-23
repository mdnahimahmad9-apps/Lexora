package com.lexora.knowledge.calendar

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import java.time.LocalDate
import java.time.YearMonth

/**
 * Local SQLite store for imported calendar pages (English / Bangla / Hijri).
 * A printed value from a scanned calendar is stored here and always wins over
 * the formula when the user asks a question.
 */
class CalendarStore private constructor(context: Context) :
    SQLiteOpenHelper(context.applicationContext, "lexora_calendar.db", null, 1) {

    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL(
            """
            CREATE TABLE days (
                date TEXT PRIMARY KEY,
                english_day INTEGER NOT NULL,
                bangla_day INTEGER NOT NULL,
                bangla_month INTEGER NOT NULL,
                bangla_year INTEGER NOT NULL,
                hijri_day INTEGER NOT NULL,
                hijri_month INTEGER NOT NULL,
                hijri_year INTEGER NOT NULL,
                is_holiday INTEGER NOT NULL DEFAULT 0,
                holiday_name TEXT,
                source TEXT NOT NULL,
                confidence REAL NOT NULL DEFAULT 1.0,
                imported_at INTEGER NOT NULL
            )
            """.trimIndent()
        )
        db.execSQL("CREATE INDEX idx_days_month ON days(date)")
    }

    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
        db.execSQL("DROP TABLE IF EXISTS days")
        onCreate(db)
    }

    fun upsertDays(days: List<CalendarDayRecord>) {
        if (days.isEmpty()) return
        val db = writableDatabase
        db.beginTransaction()
        try {
            val now = System.currentTimeMillis()
            for (d in days) {
                val cv = ContentValues().apply {
                    put("date", d.date.toString())
                    put("english_day", d.englishDay)
                    put("bangla_day", d.banglaDay)
                    put("bangla_month", d.banglaMonthIndex)
                    put("bangla_year", d.banglaYear)
                    put("hijri_day", d.hijriDay)
                    put("hijri_month", d.hijriMonthIndex)
                    put("hijri_year", d.hijriYear)
                    put("is_holiday", if (d.isHoliday) 1 else 0)
                    put("holiday_name", d.holidayName)
                    put("source", d.source)
                    put("confidence", d.confidence)
                    put("imported_at", now)
                }
                db.insertWithOnConflict("days", null, cv, SQLiteDatabase.CONFLICT_REPLACE)
            }
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
    }

    fun replaceMonth(year: Int, month: Int, days: List<CalendarDayRecord>) {
        val prefix = String.format("%04d-%02d-", year, month)
        writableDatabase.delete("days", "date LIKE ?", arrayOf("$prefix%"))
        upsertDays(days)
    }

    fun find(date: LocalDate): CalendarDayRecord? {
        readableDatabase.query(
            "days", null, "date = ?", arrayOf(date.toString()), null, null, null
        ).use { c ->
            if (c.moveToFirst()) return c.toRecord()
        }
        return null
    }

    fun range(from: LocalDate, to: LocalDate): List<CalendarDayRecord> {
        val out = ArrayList<CalendarDayRecord>()
        readableDatabase.query(
            "days", null, "date BETWEEN ? AND ?",
            arrayOf(from.toString(), to.toString()), null, null, "date ASC"
        ).use { c ->
            while (c.moveToNext()) out.add(c.toRecord())
        }
        return out
    }

    fun holidaysInMonth(year: Int, month: Int): List<CalendarDayRecord> {
        val ym = YearMonth.of(year, month)
        return range(ym.atDay(1), ym.atEndOfMonth()).filter { it.isHoliday }
    }

    fun monthDays(year: Int, month: Int): List<CalendarDayRecord> {
        val ym = YearMonth.of(year, month)
        return range(ym.atDay(1), ym.atEndOfMonth())
    }

    fun countDays(): Int {
        readableDatabase.rawQuery("SELECT COUNT(*) FROM days", null).use { c ->
            if (c.moveToFirst()) return c.getInt(0)
        }
        return 0
    }

    fun countMonths(): Int {
        readableDatabase.rawQuery("SELECT COUNT(DISTINCT substr(date, 1, 7)) FROM days", null).use { c ->
            if (c.moveToFirst()) return c.getInt(0)
        }
        return 0
    }

    fun clearAll() {
        writableDatabase.delete("days", null, null)
    }

    private fun android.database.Cursor.toRecord(): CalendarDayRecord = CalendarDayRecord(
        date = LocalDate.parse(getString(getColumnIndexOrThrow("date"))),
        englishDay = getInt(getColumnIndexOrThrow("english_day")),
        banglaDay = getInt(getColumnIndexOrThrow("bangla_day")),
        banglaMonthIndex = getInt(getColumnIndexOrThrow("bangla_month")),
        banglaYear = getInt(getColumnIndexOrThrow("bangla_year")),
        hijriDay = getInt(getColumnIndexOrThrow("hijri_day")),
        hijriMonthIndex = getInt(getColumnIndexOrThrow("hijri_month")),
        hijriYear = getInt(getColumnIndexOrThrow("hijri_year")),
        isHoliday = getInt(getColumnIndexOrThrow("is_holiday")) == 1,
        holidayName = getStringOrNullSafe("holiday_name"),
        source = getString(getColumnIndexOrThrow("source")) ?: "ocr",
        confidence = getFloat(getColumnIndexOrThrow("confidence"))
    )

    private fun android.database.Cursor.getStringOrNullSafe(name: String): String? {
        val idx = getColumnIndexOrThrow(name)
        return if (isNull(idx)) null else getString(idx)
    }

    companion object {
        @Volatile
        private var instance: CalendarStore? = null

        fun get(context: Context): CalendarStore {
            if (instance == null) {
                synchronized(this) {
                    if (instance == null) instance = CalendarStore(context)
                }
            }
            return requireNotNull(instance)
        }
    }
}
