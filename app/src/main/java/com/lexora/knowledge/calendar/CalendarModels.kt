package com.lexora.knowledge.calendar

import java.time.LocalDate

/** One OCR word/token with its pixel box and whether its ink is red. */
data class OcrToken(
    val text: String,
    val left: Float,
    val top: Float,
    val right: Float,
    val bottom: Float,
    val isRed: Boolean = false,
    val confidence: Float = 80f
) {
    val cx: Float get() = (left + right) / 2f
    val cy: Float get() = (top + bottom) / 2f
    val height: Float get() = (bottom - top).coerceAtLeast(1f)
}

/** One calendar day row (printed values win, computed values fill the gaps). */
data class CalendarDayRecord(
    val date: LocalDate,
    val englishDay: Int,
    val banglaDay: Int,
    val banglaMonthIndex: Int,
    val banglaYear: Int,
    val hijriDay: Int,
    val hijriMonthIndex: Int,
    val hijriYear: Int,
    val isHoliday: Boolean,
    val holidayName: String?,
    val source: String, // "ocr" or "auto"
    val confidence: Float = 1f
)

data class CalendarParseResult(
    val year: Int?,
    val month: Int?, // 1..12
    val englishMonthLabel: String?,
    val banglaMonthsFound: List<Int>,
    val hijriMonthsFound: List<Int>,
    val days: List<CalendarDayRecord>,
    val warnings: List<String>
)

data class CalendarImportReport(
    val pages: Int,
    val parsedDays: Int,
    val filledDays: Int,
    val holidayCount: Int,
    val englishMonthLabel: String?,
    val banglaMonthLabel: String?,
    val hijriMonthLabel: String?,
    val warnings: List<String>,
    val error: String? = null
) {
    val ok: Boolean get() = error == null
}
