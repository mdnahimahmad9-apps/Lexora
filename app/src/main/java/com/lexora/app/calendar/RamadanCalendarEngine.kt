package com.lexora.app.calendar

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.graphics.pdf.PdfRenderer
import android.net.Uri
import android.os.Handler
import android.os.Looper
import com.lexora.app.security.LexoraHardwareCrypto
import com.lexora.app.voice.VoiceSlot
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.File
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.YearMonth
import java.time.temporal.ChronoUnit
import java.util.Locale
import java.util.concurrent.Executors

data class RamadanDay(
    val ramadanDay: Int,
    val isoDate: String,
    val sehri: String,
    val iftar: String,
    val source: String = "verified"
)

data class RamadanTodayInfo(
    val imported: Boolean,
    val totalDays: Int,
    val today: RamadanDay?,
    val firstDay: RamadanDay?,
    val lastDay: RamadanDay?,
    val nextUpcoming: RamadanDay?,
    val daysUntilStart: Int?,
    val daysAfterEnd: Int?
)

data class RamadanNextEvent(
    val labelBn: String,
    val labelEn: String,
    val time: String,
    val minutesLeft: Long,
    val isToday: Boolean
)

data class RamadanOcrReport(
    val daysFound: Int,
    val rawPreview: String,
    val sourceLabel: String = "ocr",
    val draftDays: List<RamadanDay> = emptyList(),
    val errorMsg: String? = null
)

/**
 * Ramadan calendar engine:
 * - Imports sehri/iftar schedule from photo/PDF (Gemini Vision AI + offline OCR), CSV, JSON or plain text.
 * - Supports mandatory Verify & Edit preview before saving.
 * - Stores everything encrypted on device and automatically reschedules Islamic reminders.
 * - Answers natural Bangla/English voice & text questions for any Ramadan day, date, countdown or prayer.
 */
object RamadanCalendarEngine {

    private const val PREFS_NAME = "lexora_ramadan_calendar_prefs"
    private const val KEY_DAYS_ENC = "ramadan_days_enc"
    private const val KEY_SUMMARY = "ramadan_ocr_summary"

    const val RAMADAN_VISION_PROMPT = """You are an expert reader of Bangladeshi Ramadan Sehri and Iftar timetable images/PDFs.
Read every single row accurately (Ramadan day number, English date, Sehri last time, Iftar time).

Critical rules:
1. A Ramadan timetable often spans TWO English months (for example February and March, or March and April). Assign the EXACT Gregorian ISO date (YYYY-MM-DD) for each row—do NOT apply one month to the entire table!
2. Use 24-hour HH:mm format for both times:
   - Sehri (সাহরি / সেহরি) is early morning (usually 03:30 to 05:59).
   - Iftar (ইফতার) is evening (usually 17:00 to 19:59). ALWAYS convert PM evening times like 5:48 or 6:12 to 17:48 or 18:12.
3. Convert Bangla digits (০-৯) and Arabic digits (٠-٩) to standard digits.
4. Do NOT guess or invent missing rows. Only return printed rows.
5. Return ONLY one valid JSON object matching this exact schema (no markdown, no explanation):
{
  "year": 2027,
  "days": [
    {"day": 1, "date": "2027-02-08", "sehri": "05:18", "iftar": "17:50"},
    {"day": 2, "date": "2027-02-09", "sehri": "05:17", "iftar": "17:51"}
  ]
}"""

    private val ocrExecutor = Executors.newSingleThreadExecutor { r ->
        Thread(r, "LexoraRamadanOcr").apply { isDaemon = true }
    }
    private val mainHandler = Handler(Looper.getMainLooper())

    private val engMonthsEn = arrayOf(
        "january", "february", "march", "april", "may", "june",
        "july", "august", "september", "october", "november", "december"
    )
    private val engMonthsBn = arrayOf(
        "জানুয়ারি", "ফেব্রুয়ারি", "মার্চ", "এপ্রিল", "মে", "জুন",
        "জুলাই", "আগস্ট", "সেপ্টেম্বর", "অক্টোবর", "নভেম্বর", "ডিসেম্বর"
    )

    @Volatile
    private var daysCache: List<RamadanDay>? = null

    fun loadDays(context: Context): List<RamadanDay> {
        daysCache?.let { return it }
        val appCtx = context.applicationContext
        val raw = appCtx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .getString(KEY_DAYS_ENC, null)
        if (raw.isNullOrBlank()) {
            daysCache = emptyList()
            return emptyList()
        }
        val plain = LexoraHardwareCrypto.decrypt(appCtx, raw)
        if (plain.isBlank()) {
            daysCache = emptyList()
            return emptyList()
        }
        val list = mutableListOf<RamadanDay>()
        runCatching {
            val arr = JSONArray(plain)
            for (i in 0 until arr.length()) {
                val o = arr.getJSONObject(i)
                val iso = o.optString("date")
                if (isIsoDate(iso)) {
                    val sehri = normalizeTimeOrEmpty(o.optString("sehri"))
                    val iftar = normalizeIftarTime(o.optString("iftar"))
                    val src = o.optString("source", "verified").ifBlank { "verified" }
                    list.add(
                        RamadanDay(
                            ramadanDay = o.optInt("day", 0).coerceIn(0, 30),
                            isoDate = iso,
                            sehri = sehri,
                            iftar = iftar,
                            source = src
                        )
                    )
                }
            }
        }
        val sorted = normalizeNumbers(list.sortedBy { it.isoDate })
        daysCache = sorted
        return sorted
    }

    fun getCount(context: Context): Int = loadDays(context).size

    fun clearAll(context: Context) {
        val appCtx = context.applicationContext
        daysCache = emptyList()
        appCtx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit().remove(KEY_DAYS_ENC).remove(KEY_SUMMARY).apply()
        val f = photoFile(appCtx)
        if (f.exists()) runCatching { f.writeBytes(ByteArray(f.length().coerceAtMost(4 * 1024 * 1024).toInt())); f.delete() }
        runCatching { IslamicReminderScheduler.scheduleNext(appCtx) }
    }

    fun getLastSummary(context: Context): String =
        context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .getString(KEY_SUMMARY, "") ?: ""

    /** Adds or replaces parsed days in the encrypted schedule and reschedules alarms. */
    fun saveDays(context: Context, days: List<RamadanDay>, replaceExisting: Boolean = false): Int {
        val valid = days.filter { isIsoDate(it.isoDate) && (it.sehri.isNotBlank() || it.iftar.isNotBlank()) }
            .map { d ->
                d.copy(
                    sehri = normalizeTimeOrEmpty(d.sehri),
                    iftar = normalizeIftarTime(d.iftar)
                )
            }
        if (valid.isEmpty()) return 0
        val merged = if (replaceExisting) {
            LinkedHashMap()
        } else {
            loadDays(context).associateBy { it.isoDate }.toMutableMap()
        }
        valid.forEach { incoming ->
            val old = merged[incoming.isoDate]
            if (old == null || (incoming.sehri.isNotBlank() && incoming.iftar.isNotBlank()) ||
                (old.sehri.isBlank() && incoming.sehri.isNotBlank()) ||
                (old.iftar.isBlank() && incoming.iftar.isNotBlank())
            ) {
                merged[incoming.isoDate] = incoming.copy(
                    sehri = incoming.sehri.ifBlank { old?.sehri.orEmpty() },
                    iftar = incoming.iftar.ifBlank { old?.iftar.orEmpty() }
                )
            }
        }
        val finalList = normalizeNumbers(merged.values.sortedBy { it.isoDate })
        val arr = JSONArray()
        finalList.forEach { d ->
            arr.put(JSONObject().apply {
                put("date", d.isoDate)
                put("day", d.ramadanDay)
                put("sehri", d.sehri)
                put("iftar", d.iftar)
                put("source", d.source)
            })
        }
        val appCtx = context.applicationContext
        val enc = LexoraHardwareCrypto.encrypt(appCtx, arr.toString())
        appCtx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit().putString(KEY_DAYS_ENC, enc).apply()
        daysCache = finalList
        runCatching { IslamicReminderScheduler.scheduleNext(appCtx) }
        return finalList.size
    }

    private fun normalizeNumbers(list: List<RamadanDay>): List<RamadanDay> {
        if (list.isEmpty()) return list
        val dates = list.mapNotNull { runCatching { LocalDate.parse(it.isoDate) }.getOrNull() }
        val earliest = dates.minOrNull() ?: return list
        return list.map { d ->
            if (d.ramadanDay in 1..30) return@map d
            val dt = runCatching { LocalDate.parse(d.isoDate) }.getOrNull()
            val computed = if (dt != null) (ChronoUnit.DAYS.between(earliest, dt).toInt() + 1).coerceIn(1, 30) else 0
            d.copy(ramadanDay = computed)
        }
    }

    fun todayInfo(context: Context, date: LocalDate = LocalDate.now()): RamadanTodayInfo {
        val days = loadDays(context)
        if (days.isEmpty()) {
            return RamadanTodayInfo(false, 0, null, null, null, null, null, null)
        }
        val iso = date.toString()
        val sorted = days.sortedBy { it.isoDate }
        val first = sorted.firstOrNull()
        val last = sorted.lastOrNull()
        val firstDate = first?.let { runCatching { LocalDate.parse(it.isoDate) }.getOrNull() }
        val lastDate = last?.let { runCatching { LocalDate.parse(it.isoDate) }.getOrNull() }
        val todayEntry = sorted.firstOrNull { it.isoDate == iso }
        val untilStart = if (firstDate != null && date.isBefore(firstDate)) {
            ChronoUnit.DAYS.between(date, firstDate).toInt()
        } else null
        val afterEnd = if (lastDate != null && date.isAfter(lastDate)) {
            ChronoUnit.DAYS.between(lastDate, date).toInt()
        } else null
        return RamadanTodayInfo(
            imported = true,
            totalDays = sorted.size,
            today = todayEntry,
            firstDay = first,
            lastDay = last,
            nextUpcoming = sorted.firstOrNull { it.isoDate > iso },
            daysUntilStart = untilStart,
            daysAfterEnd = afterEnd
        )
    }

    fun nextEvent(context: Context, now: LocalDateTime = LocalDateTime.now()): RamadanNextEvent? {
        val days = loadDays(context)
        if (days.isEmpty()) return null
        val todayIso = now.toLocalDate().toString()
        for (d in days.sortedBy { it.isoDate }) {
            if (d.isoDate < todayIso) continue
            val date = runCatching { LocalDate.parse(d.isoDate) }.getOrNull() ?: continue
            val isToday = d.isoDate == todayIso
            val sehriT = parseTimeToLocalTime(d.sehri)
            val iftarT = parseTimeToLocalTime(d.iftar)
            if (isToday) {
                val nowT = now.toLocalTime()
                if (sehriT != null && nowT.isBefore(sehriT)) {
                    val mins = ChronoUnit.MINUTES.between(now, LocalDateTime.of(date, sehriT)).coerceAtLeast(0)
                    return RamadanNextEvent("সেহরি", "Sehri", d.sehri, mins, true)
                }
                if (iftarT != null && nowT.isBefore(iftarT)) {
                    val mins = ChronoUnit.MINUTES.between(now, LocalDateTime.of(date, iftarT)).coerceAtLeast(0)
                    return RamadanNextEvent("ইফতার", "Iftar", d.iftar, mins, true)
                }
            } else {
                if (sehriT != null) {
                    val mins = ChronoUnit.MINUTES.between(now, LocalDateTime.of(date, sehriT)).coerceAtLeast(0)
                    return RamadanNextEvent("সেহরি", "Sehri", d.sehri, mins, false)
                }
                if (iftarT != null) {
                    val mins = ChronoUnit.MINUTES.between(now, LocalDateTime.of(date, iftarT)).coerceAtLeast(0)
                    return RamadanNextEvent("ইফতার", "Iftar", d.iftar, mins, false)
                }
            }
        }
        return null
    }

    // ---------- Natural Q&A (matches main Calendar Q&A quality) ----------

    fun answerQuestion(
        context: Context,
        query: String,
        defaultIsBn: Boolean = true,
        now: LocalDateTime = LocalDateTime.now()
    ): String {
        val days = loadDays(context)
        val q = query.trim()
        val hasBn = q.any { it in '\u0980'..'\u09FF' }
        val hasLat = q.any { it in 'A'..'Z' || it in 'a'..'z' }
        val isBn = if (hasBn) true else if (hasLat) false else defaultIsBn
        return answerQuestionPure(days, q, isBn, now) { prayerQ ->
            IslamicReminderEngine.buildPrayerAnswer(context, prayerQ, isBn, now)
        }
    }

    /** Pure-Kotlin unit-testable Ramadan Q&A resolver. */
    fun answerQuestionPure(
        days: List<RamadanDay>,
        query: String,
        isBn: Boolean,
        now: LocalDateTime = LocalDateTime.now(),
        prayerFallback: ((String) -> String)? = null
    ): String {
        val clean = normalizeIndicDigits(query).trim()
        val lower = clean.lowercase(Locale.ENGLISH)
        val today = now.toLocalDate()

        val asksPrayer = listOf("নামাজ", "নামায", "ফজর", "যোহর", "জোহর", "আসর", "মাগরিব", "এশা", "ইশা", "জুমা", "prayer", "salat", "salah", "fajr", "dhuhr", "zuhr", "asr", "maghrib", "isha", "jumuah")
            .any { lower.contains(it) || clean.contains(it) }
        val asksRamadan = listOf("রমজান", "রামাদান", "রোজা", "রোযা", "সেহরি", "সাহরি", "ইফতার", "কদর", "ঈদ", "ramadan", "ramazan", "sehri", "suhoor", "iftar", "fast", "qadr", "eid")
            .any { lower.contains(it) || clean.contains(it) }

        if (asksPrayer && !asksRamadan && prayerFallback != null) {
            return prayerFallback(query)
        }

        if (days.isEmpty()) {
            return if (isBn) {
                "রমজান ক্যালেন্ডার এখনো ইমপোর্ট করা হয়নি। রমজান ট্যাবে ছবি, PDF, CSV বা Gemini JSON পেস্ট করে সেভ করুন।"
            } else {
                "Ramadan calendar is not imported yet. Add a photo, PDF, CSV, or paste Gemini JSON in the Ramadan tab."
            }
        }

        val sorted = normalizeNumbers(days.sortedBy { it.isoDate })
        val byDate = sorted.associateBy { it.isoDate }
        val byDayNum = sorted.associateBy { it.ramadanDay }
        val first = sorted.first()
        val last = sorted.last()

        val wantsSehri = lower.contains("sehri") || lower.contains("suhoor") || lower.contains("seheri") ||
            clean.contains("সেহরি") || clean.contains("সাহরি")
        val wantsIftar = lower.contains("iftar") || clean.contains("ইফতার")

        fun describe(d: RamadanDay, prefixBn: String, prefixEn: String): String {
            val sTxt = spokenTime(d.sehri, isBn)
            val iTxt = spokenTime(d.iftar, isBn)
            val dBn = formatDateBn(d.isoDate)
            val dEn = formatDateEn(d.isoDate)
            return if (isBn) {
                val base = "$prefixBn রমজানের ${bnNum(d.ramadanDay)} তম দিন ($dBn)।"
                when {
                    wantsSehri && !wantsIftar -> "$base সেহরির শেষ সময় $sTxt।"
                    wantsIftar && !wantsSehri -> "$base ইফতারের সময় $iTxt।"
                    else -> "$base সেহরির শেষ সময় $sTxt এবং ইফতারের সময় $iTxt।"
                }
            } else {
                val base = "$prefixEn Ramadan day ${d.ramadanDay} ($dEn)."
                when {
                    wantsSehri && !wantsIftar -> "$base Sehri ends at $sTxt."
                    wantsIftar && !wantsSehri -> "$base Iftar is at $iTxt."
                    else -> "$base Sehri ends at $sTxt and Iftar is at $iTxt."
                }
            }
        }

        // Laylatul Qadr odd nights
        if (lower.contains("qadr") || clean.contains("কদর")) {
            val oddNights = listOf(21, 23, 25, 27, 29).mapNotNull { byDayNum[it] }
            if (oddNights.isNotEmpty()) {
                val lines = oddNights.joinToString(if (isBn) " • " else ", ") { d ->
                    if (isBn) "${bnNum(d.ramadanDay)} রমজান (${formatDateBn(d.isoDate)})"
                    else "Ramadan ${d.ramadanDay} (${formatDateEn(d.isoDate)})"
                }
                return if (isBn) "সম্ভাব্য লাইলাতুল কদরের বেজোড় রাতসমূহ: $lines।"
                else "Possible Laylatul Qadr odd nights: $lines."
            }
        }

        // First / start / last / end / Eid
        if (listOf("প্রথম", "শুরু", "কবে শুরু", "first", "start", "begin").any { lower.contains(it) || clean.contains(it) }) {
            return describe(first, "প্রথম রোজা:", "First fast:")
        }
        if (listOf("শেষ", "last", "end").any { lower.contains(it) || clean.contains(it) }) {
            return describe(last, "শেষ রোজা:", "Last fast:")
        }

        // Total count
        if (listOf("মোট কত", "কয় দিন", "কয়দিন", "how many days", "total days").any { lower.contains(it) || clean.contains(it) }) {
            return if (isBn) {
                "মোট ${bnNum(sorted.size)} দিনের রমজান সময়সূচি সেভ আছে (${formatDateBn(first.isoDate)} থেকে ${formatDateBn(last.isoDate)})।"
            } else {
                "${sorted.size} Ramadan days are saved (${formatDateEn(first.isoDate)} to ${formatDateEn(last.isoDate)})."
            }
        }

        // Countdown / remaining
        if (listOf("বাকি", "কতক্ষণ", "পরবর্তী", "next", "countdown", "left", "remaining").any { lower.contains(it) || clean.contains(it) }) {
            val todayIso = today.toString()
            for (d in sorted) {
                if (d.isoDate < todayIso) continue
                val dt = runCatching { LocalDate.parse(d.isoDate) }.getOrNull() ?: continue
                val sT = parseTimeToLocalTime(d.sehri)
                val iT = parseTimeToLocalTime(d.iftar)
                val nowT = now.toLocalTime()
                val ev: Triple<String, String, LocalTime>? = when {
                    d.isoDate == todayIso && sT != null && nowT.isBefore(sT) -> Triple("সেহরি", "Sehri", sT)
                    d.isoDate == todayIso && iT != null && nowT.isBefore(iT) -> Triple("ইফতার", "Iftar", iT)
                    d.isoDate > todayIso && sT != null -> Triple("সেহরি", "Sehri", sT)
                    d.isoDate > todayIso && iT != null -> Triple("ইফতার", "Iftar", iT)
                    else -> null
                }
                if (ev != null) {
                    val mins = ChronoUnit.MINUTES.between(now, LocalDateTime.of(dt, ev.third)).coerceAtLeast(0)
                    val hrs = (mins / 60).toInt()
                    val m = (mins % 60).toInt()
                    val timeTxt = spokenTime(String.format(Locale.US, "%02d:%02d", ev.third.hour, ev.third.minute), isBn)
                    return if (isBn) {
                        "পরবর্তী ${ev.first} ($timeTxt, ${formatDateBn(d.isoDate)}) — আর ${bnNum(hrs)} ঘণ্টা ${bnNum(m)} মিনিট বাকি।"
                    } else {
                        "Next ${ev.second} ($timeTxt, ${formatDateEn(d.isoDate)}) — in ${hrs}h ${m}m."
                    }
                }
            }
        }

        // Relative dates: yesterday / tomorrow / day after tomorrow
        val relTarget: Pair<LocalDate, Pair<String, String>>? = when {
            clean.contains("পরশু") || lower.contains("day after tomorrow") ->
                today.plusDays(2) to ("পরশু" to "Day after tomorrow:")
            clean.contains("আগামীকাল") || clean.contains("কালকে") || Regex("(?<!গত)কাল").containsMatchIn(clean) || lower.contains("tomorrow") ->
                today.plusDays(1) to ("আগামীকাল" to "Tomorrow:")
            clean.contains("গতকাল") || lower.contains("yesterday") ->
                today.minusDays(1) to ("গতকাল" to "Yesterday:")
            else -> null
        }
        if (relTarget != null) {
            val found = byDate[relTarget.first.toString()]
            if (found != null) return describe(found, relTarget.second.first, relTarget.second.second)
            return if (isBn) {
                "${relTarget.second.first} (${formatDateBn(relTarget.first.toString())}) সেভ করা রমজান সময়সূচির মধ্যে নেই।"
            } else {
                "${relTarget.second.second.trimEnd(':')} (${formatDateEn(relTarget.first.toString())}) is not in the saved Ramadan schedule."
            }
        }

        // Specific Ramadan day number: "15 ramadan", "ramadan 15", "১৫ রোজা", "১৫ তম রমজান"
        val dayPatterns = listOf(
            Regex("\\b(\\d{1,2})\\s*(?:st|nd|rd|th)?\\s*(?:তম\\s*)?(?:ramadan|ramazan|roza|রোজা|রোযা|রমজান|রামাদান)", RegexOption.IGNORE_CASE),
            Regex("(?:ramadan|ramazan|day|রমজান|রামাদান|রোজা|রোযা)\\s*(?:day\\s*)?(\\d{1,2})\\b", RegexOption.IGNORE_CASE)
        )
        for (pat in dayPatterns) {
            val m = pat.find(clean)
            val dNum = m?.groupValues?.getOrNull(1)?.toIntOrNull()
            if (dNum != null && dNum in 1..30) {
                val found = byDayNum[dNum]
                if (found != null) return describe(found, "", "")
                return if (isBn) "রমজানের ${bnNum(dNum)} তম দিন সেভ করা সময়সূচিতে পাওয়া যায়নি।"
                else "Ramadan day $dNum was not found in the saved schedule."
            }
        }

        // Specific Gregorian date (ISO or "25 February" / "২৫ ফেব্রুয়ারি")
        val parsedIso = extractDateIso(clean, lower, null, null, today)
        if (parsedIso != null) {
            val found = byDate[parsedIso]
            if (found != null) return describe(found, "", "")
            return if (isBn) "${formatDateBn(parsedIso)} তারিখটি সেভ করা রমজান সময়সূচিতে নেই।"
            else "${formatDateEn(parsedIso)} is not in the saved Ramadan schedule."
        }

        // Default: today (or upcoming first fast)
        val todayEntry = byDate[today.toString()]
        if (todayEntry != null) return describe(todayEntry, "আজ", "Today is")

        val firstDate = runCatching { LocalDate.parse(first.isoDate) }.getOrNull()
        if (firstDate != null && today.isBefore(firstDate)) {
            val until = ChronoUnit.DAYS.between(today, firstDate).toInt()
            val sTxt = spokenTime(first.sehri, isBn)
            val iTxt = spokenTime(first.iftar, isBn)
            return if (isBn) {
                "রমজান শুরু হতে ${bnNum(until)} দিন বাকি। প্রথম রোজা ${formatDateBn(first.isoDate)}। প্রথম সেহরির শেষ সময় $sTxt, প্রথম ইফতার $iTxt।"
            } else {
                "Ramadan starts in $until days. First fast is ${formatDateEn(first.isoDate)}. First sehri ends at $sTxt and first iftar is at $iTxt."
            }
        }
        return if (isBn) {
            "এই রমজান ক্যালেন্ডারের তারিখগুলো (${formatDateBn(first.isoDate)} – ${formatDateBn(last.isoDate)}) শেষ। নতুন সময়সূচি ইমপোর্ট করুন।"
        } else {
            "This Ramadan schedule (${formatDateEn(first.isoDate)} – ${formatDateEn(last.isoDate)}) has ended. Please import the new schedule."
        }
    }

    // ---------- Voice answers ----------

    fun buildVoiceAnswer(
        context: Context,
        slot: VoiceSlot,
        isBn: Boolean,
        date: LocalDate = LocalDate.now()
    ): String {
        val info = todayInfo(context, date)
        if (!info.imported) {
            return if (isBn) {
                "রমজান ক্যালেন্ডার এখনো ইমপোর্ট করা হয়নি। রমজান ট্যাবে ছবি, পিডিএফ বা ফাইল দিলে সেহরি ও ইফতারের সময় বলবে।"
            } else {
                "Ramadan calendar is not imported yet. Add the Ramadan calendar photo, PDF or file in the Ramadan tab."
            }
        }
        val today = info.today
        if (today != null) {
            val sehriSpoken = spokenTime(today.sehri, isBn)
            val iftarSpoken = spokenTime(today.iftar, isBn)
            return if (isBn) {
                when (slot) {
                    VoiceSlot.RAMADAN_SEHRI ->
                        "আজ রমজানের ${bnNum(today.ramadanDay)} তম দিন। সেহরির শেষ সময় $sehriSpoken।"
                    VoiceSlot.RAMADAN_IFTAR ->
                        "আজ রমজানের ${bnNum(today.ramadanDay)} তম দিন। ইফতারের সময় $iftarSpoken।"
                    else ->
                        "আজ রমজানের ${bnNum(today.ramadanDay)} তম দিন। সেহরির শেষ সময় $sehriSpoken, এবং ইফতারের সময় $iftarSpoken।"
                }
            } else {
                when (slot) {
                    VoiceSlot.RAMADAN_SEHRI ->
                        "Today is Ramadan day ${today.ramadanDay}. Sehri ends at $sehriSpoken."
                    VoiceSlot.RAMADAN_IFTAR ->
                        "Today is Ramadan day ${today.ramadanDay}. Iftar is at $iftarSpoken."
                    else ->
                        "Today is Ramadan day ${today.ramadanDay}. Sehri ends at $sehriSpoken and iftar is at $iftarSpoken."
                }
            }
        }
        val first = info.firstDay
        val start = info.daysUntilStart
        if (first != null && start != null) {
            val firstDate = formatDateBn(first.isoDate)
            val sehriSpoken = spokenTime(first.sehri, isBn)
            val iftarSpoken = spokenTime(first.iftar, isBn)
            return if (isBn) {
                "রমজান শুরু হতে ${bnNum(start)} দিন বাকি। প্রথম রোজা $firstDate। প্রথম সেহরির শেষ সময় $sehriSpoken, প্রথম ইফতার $iftarSpoken।"
            } else {
                "Ramadan starts in $start days. First fast is on ${formatDateEn(first.isoDate)}. First sehri ends at $sehriSpoken and first iftar is at $iftarSpoken."
            }
        }
        return if (isBn) {
            "এই রমজান ক্যালেন্ডারের তারিখগুলো এখন শেষ। আজকের জন্য কোনো সেহরি বা ইফতার সময় নেই।"
        } else {
            "This Ramadan calendar schedule is already finished. No sehri or iftar time for today."
        }
    }

    // ---------- Import & Parsers ----------

    fun importRamadanFile(context: Context, rawText: String): Int {
        val days = parseRamadanText(rawText)
        if (days.isEmpty()) return 0
        val count = saveDays(context, days)
        persistSummary(context, days.size, "file")
        return count
    }

    /** Strict parser for Gemini Vision output or pasted JSON from the Gemini app. */
    fun parseRamadanJson(rawText: String, sourceLabel: String = "gemini"): List<RamadanDay> {
        val cleaned = rawText.trim()
            .removePrefix("```json").removePrefix("```JSON").removePrefix("```")
            .removeSuffix("```").trim()
        val startObj = cleaned.indexOf('{')
        val startArr = cleaned.indexOf('[')
        val jsonStr = when {
            startArr >= 0 && (startObj < 0 || startArr < startObj) -> {
                val end = cleaned.lastIndexOf(']')
                if (end > startArr) cleaned.substring(startArr, end + 1) else return emptyList()
            }
            startObj >= 0 -> {
                val end = cleaned.lastIndexOf('}')
                if (end > startObj) cleaned.substring(startObj, end + 1) else return emptyList()
            }
            else -> return emptyList()
        }
        return runCatching {
            val arr = if (jsonStr.startsWith("[")) JSONArray(jsonStr)
            else {
                val root = JSONObject(jsonStr)
                root.optJSONArray("days")
                    ?: root.optJSONArray("schedule")
                    ?: root.optJSONArray("rows")
                    ?: JSONArray()
            }
            val out = LinkedHashMap<String, RamadanDay>()
            for (i in 0 until arr.length()) {
                val o = arr.optJSONObject(i) ?: continue
                val isoRaw = normalizeIndicDigits(
                    o.optString("date").ifBlank { o.optString("iso") }.ifBlank { o.optString("iso_date") }
                ).trim()
                val iso = if (isIsoDate(isoRaw)) isoRaw
                else extractDateIso(isoRaw, isoRaw.lowercase(Locale.ENGLISH), null, null, LocalDate.now())
                    ?: continue
                val sehriRaw = o.optString("sehri").ifBlank { o.optString("seheri") }.ifBlank { o.optString("suhoor") }.trim()
                val iftarRaw = o.optString("iftar").ifBlank { o.optString("iftari") }.trim()
                val s = normalizeTimeOrEmpty(sehriRaw)
                val f = normalizeIftarTime(iftarRaw)
                if (s.isNotBlank() || f.isNotBlank()) {
                    val dayNum = normalizeIndicDigits(
                        o.optString("day").ifBlank { o.optString("ramadanDay") }.ifBlank { o.optString("ramadan_day") }
                    ).toIntOrNull()?.coerceIn(0, 30) ?: 0
                    out[iso] = RamadanDay(dayNum, iso, s, f, source = sourceLabel)
                }
            }
            normalizeNumbers(out.values.sortedBy { it.isoDate })
        }.getOrDefault(emptyList())
    }

    fun parseRamadanText(rawText: String, fallbackDate: LocalDate = LocalDate.now()): List<RamadanDay> {
        val normalized = normalizeIndicDigits(rawText).trim()
        if (normalized.isEmpty()) return emptyList()

        if (normalized.startsWith("[") || normalized.startsWith("{") || normalized.contains("\"sehri\"") || normalized.contains("\"iftar\"")) {
            val jsonDays = parseRamadanJson(normalized, sourceLabel = "json")
            if (jsonDays.isNotEmpty()) return jsonDays
        }

        val headerYear = Regex("\\b(20[2-3][0-9])\\b").find(normalized)?.groupValues?.get(1)?.toIntOrNull()
        var currentMonth: Int? = detectMonthInText(normalized)
        var lastDayOfMonthSeen = 0

        val out = LinkedHashMap<String, RamadanDay>()
        normalized.lines().forEach { rawLine ->
            val line = rawLine.replace(',', ' ').replace('|', ' ').replace('\t', ' ').replace('،', ' ').replace(Regex("\\s+"), " ").trim()
            if (line.isBlank()) return@forEach
            val lineLower = line.lowercase(Locale.ENGLISH)

            // Update active month when a month header or explicit month name appears on its own line
            val lineMonth = detectMonthInText(line)
            val times = extractTimes(line)
            if (times.size < 2) {
                if (lineMonth != null) {
                    currentMonth = lineMonth
                    lastDayOfMonthSeen = 0
                }
                return@forEach
            }

            val (sehri, iftar) = assignSehriIftar(times[0], times[1])
            val explicitDate = extractDateIso(line, lineLower, null, headerYear, fallbackDate)
            val dateIso = if (explicitDate != null) {
                runCatching { LocalDate.parse(explicitDate) }.getOrNull()?.let { parsed ->
                    currentMonth = parsed.monthValue
                    lastDayOfMonthSeen = parsed.dayOfMonth
                }
                explicitDate
            } else {
                // Handle dual-month rollover: e.g., day 28 -> day 1 advances month by +1
                val firstTimePos = findFirstTimeIndex(line)
                val head = if (firstTimePos > 0) line.substring(0, firstTimePos) else line
                val nums = Regex("\\b\\d{1,2}\\b").findAll(head).mapNotNull { it.value.toIntOrNull() }.toList()
                val activeM = currentMonth
                if (activeM != null && nums.isNotEmpty()) {
                    val tentativeYear = headerYear ?: fallbackDate.year
                    val monthLen = runCatching { YearMonth.of(tentativeYear, activeM).lengthOfMonth() }.getOrDefault(31)
                    val candidate = if (nums.size >= 2) nums.lastOrNull { it in 1..monthLen } else nums.firstOrNull { it in 1..monthLen }
                    if (candidate != null && lastDayOfMonthSeen >= 25 && candidate <= 5) {
                        val nextMonth = if (activeM == 12) 1 else activeM + 1
                        currentMonth = nextMonth
                    }
                }
                val resolved = extractDateIso(line, lineLower, currentMonth, headerYear, fallbackDate)
                if (resolved != null) {
                    runCatching { LocalDate.parse(resolved) }.getOrNull()?.let { parsed ->
                        lastDayOfMonthSeen = parsed.dayOfMonth
                    }
                }
                resolved
            } ?: return@forEach

            val existing = out[dateIso]
            val candidate = RamadanDay(0, dateIso, sehri, iftar, source = "ocr")
            if (existing == null || (existing.sehri.isBlank() || existing.iftar.isBlank())) {
                out[dateIso] = candidate
            }
        }
        return normalizeNumbers(out.values.sortedBy { it.isoDate })
    }

    /** Ensures evening Iftar times like "5:45" (without AM/PM) normalize to "17:45". */
    fun normalizeIftarTime(raw: String): String {
        val norm = normalizeTimeOrEmpty(raw)
        if (norm.isBlank()) return ""
        val parts = norm.split(":")
        val h = parts.getOrNull(0)?.toIntOrNull() ?: return norm
        val m = parts.getOrNull(1)?.toIntOrNull() ?: return norm
        val hasExplicitAm = raw.contains("am", ignoreCase = true)
        val fixedH = if (!hasExplicitAm && h in 4..8) h + 12 else h
        return String.format(Locale.US, "%02d:%02d", fixedH, m)
    }

    private fun assignSehriIftar(firstTime: String, secondTime: String): Pair<String, String> {
        val t1 = firstTime
        val t2 = normalizeIftarTime(secondTime)
        val h1 = t1.substringBefore(":").toIntOrNull() ?: 0
        val h2 = t2.substringBefore(":").toIntOrNull() ?: 0
        // If columns appear reversed (evening first, morning second), swap cleanly.
        return if (h1 >= 15 && h2 <= 7) {
            t2 to normalizeIftarTime(t1)
        } else {
            t1 to t2
        }
    }

    private fun detectMonthInText(text: String): Int? {
        val lower = text.lowercase(Locale.ENGLISH)
        engMonthsEn.forEachIndexed { idx, m ->
            if (Regex("\\b$m\\b").containsMatchIn(lower)) return idx + 1
            if (Regex("\\b${m.take(3)}\\.?\\b").containsMatchIn(lower)) return idx + 1
        }
        engMonthsBn.forEachIndexed { idx, m ->
            if (text.contains(m)) return idx + 1
        }
        return null
    }

    private fun extractDateIso(
        line: String,
        lineLower: String,
        headerMonth: Int?,
        headerYear: Int?,
        fallbackDate: LocalDate
    ): String? {
        // 1) ISO date: 2026-12-18
        Regex("\\b(20\\d{2})-(\\d{1,2})-(\\d{1,2})\\b").find(line)?.let { m ->
            val y = m.groupValues[1].toIntOrNull()
            val mo = m.groupValues[2].toIntOrNull()
            val d = m.groupValues[3].toIntOrNull()
            if (y != null && mo != null && d != null) {
                return runCatching { LocalDate.of(y, mo, d).toString() }.getOrNull()
            }
        }
        // 2) English: 18 December 2026 / December 18, 2026
        Regex("\\b(\\d{1,2})\\s+([A-Za-z]{3,9})\\.?(?:\\s*,?\\s*(20\\d{2}))?").findAll(line).forEach { m ->
            val day = m.groupValues[1].toIntOrNull() ?: return@forEach
            val month = monthFromEnglish(m.groupValues[2]) ?: return@forEach
            if (day !in 1..31) return@forEach
            val y = m.groupValues[3].toIntOrNull() ?: headerYear ?: fallbackDate.year
            runCatching { LocalDate.of(y, month, day).toString() }.getOrNull()?.let { return it }
        }
        Regex("\\b([A-Za-z]{3,9})\\.?\\s+(\\d{1,2})(?:\\s*,?\\s*(20\\d{2}))?").findAll(line).forEach { m ->
            val month = monthFromEnglish(m.groupValues[1]) ?: return@forEach
            val day = m.groupValues[2].toIntOrNull() ?: return@forEach
            if (day !in 1..31) return@forEach
            val y = m.groupValues[3].toIntOrNull() ?: headerYear ?: fallbackDate.year
            runCatching { LocalDate.of(y, month, day).toString() }.getOrNull()?.let { return it }
        }
        // 3) Bangla: ১৮ ডিসেম্বর / ডিসেম্বর ১৮
        engMonthsBn.forEachIndexed { idx, bnMonth ->
            if (line.contains(bnMonth)) {
                val month = idx + 1
                val after = line.substringAfter(bnMonth).trim()
                val before = line.substringBefore(bnMonth).trim()
                val dayAfter = Regex("^(\\d{1,2})").find(after)?.groupValues?.get(1)?.toIntOrNull()
                val beforeNums = Regex("(\\d{1,2})").findAll(before).mapNotNull { it.value.toIntOrNull() }.toList()
                val dayBefore = beforeNums.lastOrNull { it in 1..31 }
                val day = dayAfter ?: dayBefore
                if (day != null) {
                    val yMatch = Regex("\\b(20\\d{2})\\b").find(line)?.groupValues?.get(1)?.toIntOrNull()
                    val y = yMatch ?: headerYear ?: fallbackDate.year
                    runCatching { LocalDate.of(y, month, day).toString() }.getOrNull()?.let { return it }
                }
            }
        }
        // 4) Header month + leading day number in the row (grid/table style)
        val month = headerMonth ?: return null
        val firstTimePos = findFirstTimeIndex(line)
        val head = if (firstTimePos > 0) line.substring(0, firstTimePos) else line
        val nums = Regex("\\b\\d{1,2}\\b").findAll(head).mapNotNull { it.value.toIntOrNull() }.toList()
        if (nums.isEmpty()) return null
        var y = headerYear ?: fallbackDate.year
        if (headerYear == null && month < fallbackDate.monthValue - 1) y += 1
        val monthLen = runCatching { YearMonth.of(y, month).lengthOfMonth() }.getOrDefault(31)
        val candidates = nums.filter { it in 1..monthLen }
        if (candidates.isEmpty()) return null
        val day = if (nums.size >= 2) candidates.last() else candidates.first()
        return runCatching { LocalDate.of(y, month, day).toString() }.getOrNull()
    }

    private fun monthFromEnglish(name: String): Int? {
        val n = name.lowercase(Locale.ENGLISH).trim('.')
        engMonthsEn.forEachIndexed { idx, full ->
            if (n == full || (n.length >= 3 && full.startsWith(n))) return idx + 1
        }
        return null
    }

    private fun extractTimes(line: String): List<String> {
        val out = mutableListOf<String>()
        Regex("(\\d{1,2})([:.])(\\d{2})\\s*([AaPp])?[Mm]?").findAll(line).forEach { m ->
            val sep = m.groupValues[2]
            val suffix = m.groupValues[4]
            if (sep == "." && suffix.isBlank()) return@forEach
            val h = m.groupValues[1].toIntOrNull() ?: return@forEach
            val min = m.groupValues[3].toIntOrNull() ?: return@forEach
            if (min !in 0..59) return@forEach
            var hour = h
            if (suffix.isNotBlank()) {
                if (h !in 1..12) return@forEach
                val isPm = suffix.equals("p", ignoreCase = true)
                hour = when {
                    isPm && h < 12 -> h + 12
                    !isPm && h == 12 -> 0
                    else -> h
                }
            } else if (h !in 0..23) {
                return@forEach
            }
            out.add(String.format(Locale.US, "%02d:%02d", hour, min))
        }
        return out
    }

    private fun findFirstTimeIndex(line: String): Int {
        val m = Regex("(\\d{1,2})([:.])(\\d{2})\\s*([AaPp])?[Mm]?").find(line) ?: return -1
        return m.range.first
    }

    // ---------- Photo / PDF import (Gemini Vision AI + Offline OCR fallback) ----------

    private fun photoFile(context: Context): File {
        val dir = File(context.applicationContext.filesDir, "ramadan_vault").apply { mkdirs() }
        return File(dir, "ramadan_ref.enc")
    }

    fun hasSavedPhoto(context: Context): Boolean = photoFile(context).exists()

    fun loadPhoto(context: Context, sampleSize: Int = 2): Bitmap? {
        val f = photoFile(context)
        if (!f.exists()) return null
        val blob = runCatching { f.readBytes() }.getOrNull() ?: return null
        val plain = LexoraHardwareCrypto.decryptBytes(context.applicationContext, blob) ?: return null
        return try {
            val opts = BitmapFactory.Options().apply { inSampleSize = sampleSize.coerceAtLeast(1) }
            BitmapFactory.decodeByteArray(plain, 0, plain.size, opts)
        } finally {
            LexoraHardwareCrypto.zeroize(plain)
        }
    }

    fun saveAndScanRamadanPhoto(
        context: Context,
        bitmap: Bitmap,
        autoSave: Boolean = false,
        onComplete: (RamadanOcrReport) -> Unit
    ) {
        val appCtx = context.applicationContext
        ocrExecutor.execute {
            val safe = runCatching { CalendarOcrUtils.downscale(bitmap, CalendarOcrUtils.MAX_OCR_DIM) }.getOrDefault(bitmap)
            savePhoto(appCtx, safe)

            // 1. Try Gemini Vision AI first when the user configured an API key (same key as Calendar)
            if (GeminiCalendarVisionReader.hasApiKey(appCtx)) {
                val jpegBytes = ByteArrayOutputStream().use { out ->
                    safe.compress(Bitmap.CompressFormat.JPEG, 92, out)
                    out.toByteArray()
                }
                if (jpegBytes.isNotEmpty()) {
                    val b64 = android.util.Base64.encodeToString(jpegBytes, android.util.Base64.NO_WRAP)
                    val (jsonText, _) = GeminiCalendarVisionReader.generateJsonWithFallback(
                        context = appCtx,
                        prompt = RAMADAN_VISION_PROMPT,
                        base64Data = b64,
                        mimeType = "image/jpeg"
                    )
                    if (!jsonText.isNullOrBlank()) {
                        val aiDays = parseRamadanJson(jsonText, sourceLabel = "gemini")
                        if (aiDays.isNotEmpty()) {
                            if (autoSave) saveDays(appCtx, aiDays)
                            persistSummary(appCtx, aiDays.size, "gemini")
                            val report = RamadanOcrReport(
                                daysFound = aiDays.size,
                                rawPreview = "Gemini Vision read ${aiDays.size} days",
                                sourceLabel = "gemini",
                                draftDays = aiDays
                            )
                            mainHandler.post { onComplete(report) }
                            return@execute
                        }
                    }
                }
            }

            // 2. Offline fallback: ML Kit Latin + Tesseract Bangla/Arabic
            CalendarOcrUtils.recognizeLatin(appCtx, safe) { mlText ->
                ocrExecutor.execute {
                    finishOcr(appCtx, safe, mlText, autoSave, onComplete)
                }
            }
        }
    }

    private fun finishOcr(
        appCtx: Context,
        safe: Bitmap,
        mlText: String,
        autoSave: Boolean,
        onComplete: (RamadanOcrReport) -> Unit
    ) {
        var text = mlText
        var days = runCatching { parseRamadanText(text) }.getOrDefault(emptyList())
        if (days.size < 10) {
            val tess = runCatching { TripleCalendarEngine.runTesseractBanglaArabicOcr(appCtx, safe) }.getOrDefault("")
            if (tess.isNotBlank()) {
                val merged = (text + "\n" + tess).trim()
                val days2 = runCatching { parseRamadanText(merged) }.getOrDefault(emptyList())
                if (days2.size >= days.size) {
                    text = merged
                    days = days2
                }
            }
        }
        if (autoSave && days.isNotEmpty()) saveDays(appCtx, days)
        persistSummary(appCtx, days.size, "ocr")
        val report = RamadanOcrReport(
            daysFound = days.size,
            rawPreview = text.lines().take(4).joinToString(" | ").take(140),
            sourceLabel = "ocr",
            draftDays = days
        )
        mainHandler.post { onComplete(report) }
    }

    private fun savePhoto(appCtx: Context, bitmap: Bitmap) {
        runCatching {
            val baos = ByteArrayOutputStream(256 * 1024)
            bitmap.compress(Bitmap.CompressFormat.JPEG, 86, baos)
            val raw = baos.toByteArray()
            baos.reset()
            try {
                val enc = LexoraHardwareCrypto.encryptBytes(appCtx, raw)
                if (enc != null) photoFile(appCtx).writeBytes(enc)
            } finally {
                LexoraHardwareCrypto.zeroize(raw)
            }
        }
    }

    fun importRamadanPdf(
        context: Context,
        uri: Uri,
        autoSave: Boolean = false,
        onComplete: (RamadanOcrReport) -> Unit
    ) {
        val appCtx = context.applicationContext
        ocrExecutor.execute {
            val allText = StringBuilder()
            val mergedAiDays = LinkedHashMap<String, RamadanDay>()
            var firstPage: Bitmap? = null
            var usedGemini = false
            runCatching {
                context.contentResolver.openFileDescriptor(uri, "r")?.use { pfd ->
                    val renderer = PdfRenderer(pfd)
                    try {
                        val pageCount = minOf(renderer.pageCount, 4)
                        val hasKey = GeminiCalendarVisionReader.hasApiKey(appCtx)
                        for (i in 0 until pageCount) {
                            val page = renderer.openPage(i)
                            val scale = 2
                            val w = (page.width * scale).coerceAtLeast(1)
                            val h = (page.height * scale).coerceAtLeast(1)
                            val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
                            bmp.eraseColor(Color.WHITE)
                            page.render(bmp, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
                            page.close()
                            val safe = CalendarOcrUtils.downscale(bmp, CalendarOcrUtils.MAX_OCR_DIM)
                            if (i == 0) firstPage = safe

                            if (hasKey) {
                                val jpegBytes = ByteArrayOutputStream().use { out ->
                                    safe.compress(Bitmap.CompressFormat.JPEG, 90, out)
                                    out.toByteArray()
                                }
                                if (jpegBytes.isNotEmpty()) {
                                    val b64 = android.util.Base64.encodeToString(jpegBytes, android.util.Base64.NO_WRAP)
                                    val (jsonText, _) = GeminiCalendarVisionReader.generateJsonWithFallback(
                                        context = appCtx,
                                        prompt = RAMADAN_VISION_PROMPT,
                                        base64Data = b64,
                                        mimeType = "image/jpeg"
                                    )
                                    if (!jsonText.isNullOrBlank()) {
                                        val pageDays = parseRamadanJson(jsonText, sourceLabel = "gemini")
                                        if (pageDays.isNotEmpty()) {
                                            usedGemini = true
                                            pageDays.forEach { mergedAiDays[it.isoDate] = it }
                                        }
                                    }
                                }
                            }
                            if (!usedGemini) {
                                val t = runCatching { TripleCalendarEngine.runTesseractBanglaArabicOcr(appCtx, safe) }.getOrDefault("")
                                if (t.isNotBlank()) allText.appendLine(t)
                            }
                            if (firstPage !== safe) {
                                runCatching { safe.recycle() }
                            }
                            if (safe !== bmp) runCatching { bmp.recycle() }
                        }
                    } finally {
                        runCatching { renderer.close() }
                    }
                }
            }
            firstPage?.let { savePhoto(appCtx, it) }

            if (usedGemini && mergedAiDays.isNotEmpty()) {
                val aiList = normalizeNumbers(mergedAiDays.values.sortedBy { it.isoDate })
                if (autoSave) saveDays(appCtx, aiList)
                persistSummary(appCtx, aiList.size, "gemini")
                val report = RamadanOcrReport(
                    daysFound = aiList.size,
                    rawPreview = "Gemini Vision read ${aiList.size} days from PDF",
                    sourceLabel = "gemini",
                    draftDays = aiList
                )
                mainHandler.post { onComplete(report) }
                return@execute
            }

            val first = firstPage
            if (first != null) {
                CalendarOcrUtils.recognizeLatin(appCtx, first) { mlText ->
                    ocrExecutor.execute {
                        val combined = (allText.toString() + "\n" + mlText).trim()
                        if (combined.isBlank()) {
                            persistSummary(appCtx, 0, "ocr")
                            val report = RamadanOcrReport(0, "PDF read, but no text found")
                            mainHandler.post { onComplete(report) }
                        } else {
                            finishOcr(appCtx, first, combined, autoSave, onComplete)
                        }
                    }
                }
            } else {
                val combined = allText.toString().trim()
                val days = runCatching { parseRamadanText(combined) }.getOrDefault(emptyList())
                if (autoSave && days.isNotEmpty()) saveDays(appCtx, days)
                persistSummary(appCtx, days.size, "ocr")
                val report = RamadanOcrReport(days.size, combined.take(140), sourceLabel = "ocr", draftDays = days)
                mainHandler.post { onComplete(report) }
            }
        }
    }

    private fun persistSummary(appCtx: Context, count: Int, source: String) {
        val label = if (source == "gemini") "Gemini Vision" else "OCR/ফাইল"
        val first = if (count > 0) "$label থেকে $count দিনের সেহরি ও ইফতার পড়া হয়েছে" else "ফাইল পড়া হয়েছে, তবে সেহরি/ইফতার পাওয়া যায়নি"
        appCtx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit().putString(KEY_SUMMARY, first).apply()
    }

    // ---------- Helpers ----------

    fun isIsoDate(s: String): Boolean = s.matches(Regex("\\d{4}-\\d{2}-\\d{2}"))

    fun normalizeIndicDigits(input: String): String {
        val sb = StringBuilder(input.length)
        for (ch in input) {
            when (ch) {
                in '\u09E6'..'\u09EF' -> sb.append(('0'.code + (ch.code - '\u09E6'.code)).toChar())
                in '\u0660'..'\u0669' -> sb.append(('0'.code + (ch.code - '\u0660'.code)).toChar())
                in '\u06F0'..'\u06F9' -> sb.append(('0'.code + (ch.code - '\u06F0'.code)).toChar())
                else -> sb.append(ch)
            }
        }
        return sb.toString()
    }

    fun normalizeTimeOrEmpty(raw: String): String {
        val s = normalizeIndicDigits(raw).trim()
        if (s.isEmpty()) return ""
        val times = extractTimes(s)
        return times.firstOrNull() ?: ""
    }

    fun parseTimeToLocalTime(hhmm: String): LocalTime? {
        if (hhmm.isBlank()) return null
        val norm = normalizeTimeOrEmpty(hhmm)
        if (norm.isBlank()) return null
        val parts = norm.split(":")
        val h = parts.getOrNull(0)?.toIntOrNull() ?: return null
        val m = parts.getOrNull(1)?.toIntOrNull() ?: return null
        return runCatching { LocalTime.of(h, m) }.getOrNull()
    }

    fun formatTime12h(hhmm: String): String {
        val t = parseTimeToLocalTime(hhmm) ?: return hhmm
        val h24 = t.hour
        val h12 = when {
            h24 == 0 -> 12
            h24 > 12 -> h24 - 12
            else -> h24
        }
        val suffix = if (h24 < 12) "AM" else "PM"
        return String.format(Locale.US, "%d:%02d %s", h12, t.minute, suffix)
    }

    fun spokenTime(hhmm: String, isBn: Boolean): String {
        val t = parseTimeToLocalTime(hhmm) ?: return hhmm
        if (!isBn) return formatTime12h(hhmm)
        val h24 = t.hour
        val period = when {
            h24 < 4 -> "রাত"
            h24 < 6 -> "ভোর"
            h24 < 12 -> "সকাল"
            h24 < 16 -> "দুপুর"
            h24 < 18 -> "বিকাল"
            h24 < 20 -> "সন্ধ্যা"
            else -> "রাত"
        }
        val h12 = when {
            h24 == 0 -> 12
            h24 > 12 -> h24 - 12
            else -> h24
        }
        val minPart = if (t.minute == 0) "" else " ${bnNum(t.minute)} মিনিট"
        return "$period ${bnNum(h12)}টা$minPart"
    }

    fun formatDateBn(iso: String): String {
        val d = runCatching { LocalDate.parse(iso) }.getOrNull() ?: return iso
        return "${bnNum(d.dayOfMonth)} ${engMonthsBn[d.monthValue - 1]} ${bnNum(d.year)}"
    }

    fun formatDateEn(iso: String): String {
        val d = runCatching { LocalDate.parse(iso) }.getOrNull() ?: return iso
        val months = arrayOf(
            "January", "February", "March", "April", "May", "June",
            "July", "August", "September", "October", "November", "December"
        )
        return "${d.dayOfMonth} ${months[d.monthValue - 1]} ${d.year}"
    }

    fun bnNum(n: Int): String {
        val s = n.toString()
        val sb = StringBuilder(s.length)
        for (ch in s) {
            sb.append(if (ch in '0'..'9') ('\u09E6' + (ch.code - '0'.code)) else ch)
        }
        return sb.toString()
    }
}
