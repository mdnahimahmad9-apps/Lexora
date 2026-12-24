package com.lexora.app.calendar

import android.content.Context
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.temporal.ChronoUnit
import java.util.Locale

/**
 * 100% offline natural-language Bangla/English Q&A for the imported Ramadan schedule.
 */
object RamadanQuestionAnswerer {

    fun answer(
        context: Context,
        rawQuestion: String,
        isBn: Boolean,
        now: LocalDateTime = LocalDateTime.now()
    ): String {
        val info = RamadanCalendarEngine.todayInfo(context, now.toLocalDate())
        if (!info.imported) {
            return if (isBn) {
                "রমজান ক্যালেন্ডার এখনো ইমপোর্ট করা হয়নি। রমজান ট্যাবে ছবি, পিডিএফ বা JSON দিলে সেহরি ও ইফতারের সব প্রশ্নের উত্তর দেবে।"
            } else {
                "Ramadan calendar is not imported yet. Add a photo, PDF, or JSON in the Ramadan tab first."
            }
        }

        val days = RamadanCalendarEngine.loadDays(context)
        val qNorm = RamadanCalendarEngine.normalizeIndicDigits(rawQuestion).trim()
        val lower = qNorm.lowercase(Locale.ENGLISH)

        val asksSehri = lower.contains("সেহরি") || lower.contains("সেহরী") || lower.contains("সাহরি") ||
            lower.contains("sehri") || lower.contains("seheri") || lower.contains("suhoor")
        val asksIftar = lower.contains("ইফতার") || lower.contains("iftar") || lower.contains("iftari")
        val asksRemaining = lower.contains("বাকি") || lower.contains("কতক্ষণ") || lower.contains("কত সময়") ||
            lower.contains("কত সময়") || lower.contains("আর কত") ||
            lower.contains("left") || lower.contains("remaining") || lower.contains("until") || lower.contains("how long")
        val asksStart = lower.contains("কবে শুরু") || lower.contains("প্রথম রোজা") || lower.contains("১লা রমজান") ||
            lower.contains("1st ramadan") || lower.contains("first fast") || lower.contains("when does ramadan start") ||
            lower.contains("ramadan start")
        val asksEnd = lower.contains("শেষ রোজা") || lower.contains("কবে শেষ") || lower.contains("ঈদ") ||
            lower.contains("last fast") || lower.contains("eid") || lower.contains("ramadan end")

        if (asksStart) {
            val first = info.firstDay ?: return fallbackSummary(context, isBn, now.toLocalDate())
            val dBn = RamadanCalendarEngine.formatDateBn(first.isoDate)
            val dEn = RamadanCalendarEngine.formatDateEn(first.isoDate)
            val s = RamadanCalendarEngine.spokenTime(first.sehri, isBn)
            val f = RamadanCalendarEngine.spokenTime(first.iftar, isBn)
            return if (isBn) {
                "প্রথম রোজা $dBn। সেহরির শেষ সময় $s এবং ইফতার $f।"
            } else {
                "First fast is on $dEn. Sehri ends at $s and Iftar is at $f."
            }
        }

        if (asksEnd) {
            val last = info.lastDay ?: return fallbackSummary(context, isBn, now.toLocalDate())
            val dBn = RamadanCalendarEngine.formatDateBn(last.isoDate)
            val dEn = RamadanCalendarEngine.formatDateEn(last.isoDate)
            val s = RamadanCalendarEngine.spokenTime(last.sehri, isBn)
            val f = RamadanCalendarEngine.spokenTime(last.iftar, isBn)
            return if (isBn) {
                "ক্যালেন্ডার অনুযায়ী শেষ (${RamadanCalendarEngine.bnNum(last.ramadanDay)} তম) রোজা $dBn। সেহরি $s এবং ইফতার $f।"
            } else {
                "According to the saved schedule, the last (day ${last.ramadanDay}) fast is on $dEn. Sehri $s, Iftar $f."
            }
        }

        if (asksRemaining) {
            val ev = RamadanCalendarEngine.nextEvent(context, now)
            if (ev != null) {
                val hrs = ev.minutesLeft / 60
                val mins = (ev.minutesLeft % 60).toInt()
                val timeSpoken = RamadanCalendarEngine.spokenTime(ev.time, isBn)
                return if (isBn) {
                    val whenWord = if (ev.isToday) "আজ" else "পরের দিন"
                    val hPart = if (hrs > 0) "${RamadanCalendarEngine.bnNum(hrs.toInt())} ঘণ্টা " else ""
                    "$whenWord ${ev.labelBn} ($timeSpoken) হতে আর ${hPart}${RamadanCalendarEngine.bnNum(mins)} মিনিট বাকি।"
                } else {
                    val whenWord = if (ev.isToday) "Today's" else "Next"
                    val hPart = if (hrs > 0) "${hrs}h " else ""
                    "$whenWord ${ev.labelEn} ($timeSpoken) is in ${hPart}${mins}m."
                }
            }
        }

        // Check specific Ramadan day number: e.g., "রমজানের ১০ তারিখ", "15 ramadan", "day 12"
        val ramadanDayNum = extractRamadanDayNumber(qNorm, lower)
        if (ramadanDayNum != null) {
            val match = days.firstOrNull { it.ramadanDay == ramadanDayNum }
            if (match != null) {
                return formatDayAnswer(match, asksSehri, asksIftar, isBn)
            }
        }

        // Check relative day: tomorrow, day after tomorrow, yesterday
        val targetDate: LocalDate? = when {
            lower.contains("আগামীকাল") || lower.contains("কালকে") || lower.contains("tomorrow") ||
                Regex("\\bকাল\\b").containsMatchIn(lower) -> now.toLocalDate().plusDays(1)
            lower.contains("পরশু") || lower.contains("day after tomorrow") -> now.toLocalDate().plusDays(2)
            lower.contains("গতকাল") || lower.contains("yesterday") -> now.toLocalDate().minusDays(1)
            else -> extractExplicitDate(qNorm, now.toLocalDate())
        }

        if (targetDate != null) {
            val match = days.firstOrNull { it.isoDate == targetDate.toString() }
            if (match != null) {
                return formatDayAnswer(match, asksSehri, asksIftar, isBn)
            }
            return if (isBn) {
                "${RamadanCalendarEngine.formatDateBn(targetDate.toString())} তারিখের জন্য সেভ করা রমজান ক্যালেন্ডারে কোনো তথ্য নেই।"
            } else {
                "No saved Ramadan schedule entry for ${RamadanCalendarEngine.formatDateEn(targetDate.toString())}."
            }
        }

        // Default: today's info
        val slot = when {
            asksSehri && !asksIftar -> com.lexora.app.voice.VoiceSlot.RAMADAN_SEHRI
            asksIftar && !asksSehri -> com.lexora.app.voice.VoiceSlot.RAMADAN_IFTAR
            else -> com.lexora.app.voice.VoiceSlot.RAMADAN_ALL
        }
        return RamadanCalendarEngine.buildVoiceAnswer(context, slot, isBn, now.toLocalDate())
    }

    private fun fallbackSummary(context: Context, isBn: Boolean, today: LocalDate): String =
        RamadanCalendarEngine.buildVoiceAnswer(context, com.lexora.app.voice.VoiceSlot.RAMADAN_ALL, isBn, today)

    private fun formatDayAnswer(
        d: RamadanDay,
        asksSehri: Boolean,
        asksIftar: Boolean,
        isBn: Boolean
    ): String {
        val dateStr = if (isBn) RamadanCalendarEngine.formatDateBn(d.isoDate) else RamadanCalendarEngine.formatDateEn(d.isoDate)
        val s = RamadanCalendarEngine.spokenTime(d.sehri, isBn)
        val f = RamadanCalendarEngine.spokenTime(d.iftar, isBn)
        return if (isBn) {
            val dayLabel = "রমজানের ${RamadanCalendarEngine.bnNum(d.ramadanDay)} তম দিন ($dateStr)"
            when {
                asksSehri && !asksIftar -> "$dayLabel — সেহরির শেষ সময় $s।"
                asksIftar && !asksSehri -> "$dayLabel — ইফতারের সময় $f।"
                else -> "$dayLabel — সেহরির শেষ সময় $s এবং ইফতারের সময় $f।"
            }
        } else {
            val dayLabel = "Ramadan day ${d.ramadanDay} ($dateStr)"
            when {
                asksSehri && !asksIftar -> "$dayLabel — Sehri ends at $s."
                asksIftar && !asksSehri -> "$dayLabel — Iftar is at $f."
                else -> "$dayLabel — Sehri ends at $s, Iftar is at $f."
            }
        }
    }

    private fun extractRamadanDayNumber(qNorm: String, lower: String): Int? {
        val patterns = listOf(
            Regex("(?:রমজান|রামাদান|রোজা|রোজার|রমজানের)\\s*(?:এর)?\\s*(\\d{1,2})"),
            Regex("(\\d{1,2})\\s*(?:তম)?\\s*(?:রমজান|রামাদান|রোজা)"),
            Regex("\\b(?:ramadan|ramzan)\\s*(?:day)?\\s*(\\d{1,2})\\b"),
            Regex("\\b(\\d{1,2})(?:st|nd|rd|th)?\\s*(?:ramadan|ramzan)\\b")
        )
        for (p in patterns) {
            val n = p.find(lower)?.groupValues?.getOrNull(1)?.toIntOrNull()
                ?: p.find(qNorm)?.groupValues?.getOrNull(1)?.toIntOrNull()
            if (n != null && n in 1..30) return n
        }
        return null
    }

    private fun extractExplicitDate(qNorm: String, fallback: LocalDate): LocalDate? {
        Regex("\\b(20\\d{2})-(\\d{1,2})-(\\d{1,2})\\b").find(qNorm)?.let { m ->
            val y = m.groupValues[1].toIntOrNull() ?: return@let
            val mo = m.groupValues[2].toIntOrNull() ?: return@let
            val d = m.groupValues[3].toIntOrNull() ?: return@let
            runCatching { LocalDate.of(y, mo, d) }.getOrNull()?.let { return it }
        }
        val enMonths = arrayOf(
            "january", "february", "march", "april", "may", "june",
            "july", "august", "september", "october", "november", "december"
        )
        val bnMonths = arrayOf(
            "জানুয়ারি", "ফেব্রুয়ারি", "মার্চ", "এপ্রিল", "মে", "জুন",
            "জুলাই", "আগস্ট", "সেপ্টেম্বর", "অক্টোবর", "নভেম্বর", "ডিসেম্বর"
        )
        val lower = qNorm.lowercase(Locale.ENGLISH)
        enMonths.forEachIndexed { idx, m ->
            Regex("\\b(\\d{1,2})\\s+${m.take(3)}[a-z]*\\b").find(lower)?.let { match ->
                val day = match.groupValues[1].toIntOrNull()
                if (day != null && day in 1..31) {
                    runCatching { LocalDate.of(fallback.year, idx + 1, day) }.getOrNull()?.let { return it }
                }
            }
        }
        bnMonths.forEachIndexed { idx, m ->
            if (qNorm.contains(m)) {
                Regex("(\\d{1,2})\\s*$m").find(qNorm)?.groupValues?.getOrNull(1)?.toIntOrNull()?.let { day ->
                    if (day in 1..31) {
                        runCatching { LocalDate.of(fallback.year, idx + 1, day) }.getOrNull()?.let { return it }
                    }
                }
            }
        }
        return null
    }
}
