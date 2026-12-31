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
    val iftar: String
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
    val rawPreview: String
)

/**
 * Ramadan calendar engine:
 * - Imports sehri/iftar schedule from photo, PDF, CSV, JSON or plain text.
 * - Stores everything encrypted on device.
 * - Answers voice questions about today's sehri/iftar and Ramadan day.
 */
object RamadanCalendarEngine {

    private const val PREFS_NAME = "lexora_ramadan_calendar_prefs"
    private const val KEY_DAYS_ENC = "ramadan_days_enc"
    private const val KEY_SUMMARY = "ramadan_ocr_summary"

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
                    list.add(
                        RamadanDay(
                            ramadanDay = o.optInt("day", 0).coerceIn(0, 30),
                            isoDate = iso,
                            sehri = normalizeTimeOrEmpty(o.optString("sehri")),
                            iftar = normalizeTimeOrEmpty(o.optString("iftar"))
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
        daysCache = emptyList()
        context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit().remove(KEY_DAYS_ENC).remove(KEY_SUMMARY).apply()
        val f = photoFile(context)
        if (f.exists()) runCatching { f.writeBytes(ByteArray(f.length().coerceAtMost(4 * 1024 * 1024).toInt())); f.delete() }
    }

    fun getLastSummary(context: Context): String =
        context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .getString(KEY_SUMMARY, "") ?: ""

    /** Adds parsed days to the stored schedule (keeps newest values). */
    fun saveDays(context: Context, days: List<RamadanDay>): Int {
        val valid = days.filter { isIsoDate(it.isoDate) && (it.sehri.isNotBlank() || it.iftar.isNotBlank()) }
        if (valid.isEmpty()) return 0
        val merged = loadDays(context).associateBy { it.isoDate }.toMutableMap()
        valid.forEach { merged[it.isoDate] = it }
        val finalList = normalizeNumbers(merged.values.sortedBy { it.isoDate })
        val arr = JSONArray()
        finalList.forEach { d ->
            arr.put(JSONObject().apply {
                put("date", d.isoDate)
                put("day", d.ramadanDay)
                put("sehri", d.sehri)
                put("iftar", d.iftar)
            })
        }
        val appCtx = context.applicationContext
        val enc = LexoraHardwareCrypto.encrypt(appCtx, arr.toString())
        appCtx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit().putString(KEY_DAYS_ENC, enc).apply()
        daysCache = finalList
        return finalList.size
    }

    fun saveOrUpdateDay(context: Context, day: RamadanDay): Int =
        saveDays(context, listOf(day))

    fun deleteDay(context: Context, isoDate: String): Int {
        val remaining = loadDays(context).filterNot { it.isoDate == isoDate }
        val arr = JSONArray()
        remaining.forEach { d ->
            arr.put(JSONObject().apply {
                put("date", d.isoDate)
                put("day", d.ramadanDay)
                put("sehri", d.sehri)
                put("iftar", d.iftar)
            })
        }
        val appCtx = context.applicationContext
        val enc = LexoraHardwareCrypto.encrypt(appCtx, arr.toString())
        appCtx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit().putString(KEY_DAYS_ENC, enc).apply()
        daysCache = remaining
        return remaining.size
    }

    fun importRamadanJson(context: Context, rawJson: String): Int {
        val days = GeminiRamadanVisionReader.parseRamadanJson(rawJson)
        if (days.isEmpty()) return 0
        val count = saveDays(context, days)
        persistSummary(context, days.size, rawJson)
        return count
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
        val last = info.lastDay
        return if (isBn) {
            "এই রমজান ক্যালেন্ডারের তারিখগুলো এখন শেষ। আজকের জন্য কোনো সেহরি বা ইফতার সময় নেই।"
        } else {
            "This Ramadan calendar schedule is already finished. No sehri or iftar time for today."
        }
    }

    // ---------- Import ----------

    fun importRamadanFile(context: Context, rawText: String): Int {
        val days = parseRamadanText(rawText)
        if (days.isEmpty()) return 0
        val count = saveDays(context, days)
        persistSummary(context, days.size, rawText)
        return count
    }

    fun parseRamadanText(rawText: String, fallbackDate: LocalDate = LocalDate.now()): List<RamadanDay> {
        val normalized = normalizeIndicDigits(rawText).trim()
        if (normalized.isEmpty()) return emptyList()

        if (normalized.startsWith("[") || normalized.startsWith("{")) {
            val jsonDays = GeminiRamadanVisionReader.parseRamadanJson(normalized)
            if (jsonDays.isNotEmpty()) return normalizeNumbers(jsonDays.sortedBy { it.isoDate })
        }

        val lower = normalized.lowercase(Locale.ENGLISH)
        val headerMonth = detectMonthInText(normalized, lower)
        val headerYear = Regex("\\b(20[2-3][0-9])\\b").find(normalized)?.groupValues?.get(1)?.toIntOrNull()

        var activeMonth = headerMonth
        var activeYear = headerYear ?: fallbackDate.year
        if (headerYear == null && activeMonth != null && activeMonth < fallbackDate.monthValue - 1) {
            activeYear += 1
        }
        var prevDayNum: Int? = null
        var seqRamadanDay = 0

        val out = LinkedHashMap<String, RamadanDay>()
        normalized.lines().forEach { rawLine ->
            val line = rawLine.replace(',', ' ').replace('|', ' ').replace('\t', ' ').replace('،', ' ').replace(Regex("\\s+"), " ").trim()
            if (line.isBlank()) return@forEach
            val lineLower = line.lowercase(Locale.ENGLISH)
            val times = extractTimes(line, allowDotWithoutSuffix = true)
            if (times.size < 2) {
                // Header-only line may introduce the next month (e.g. "March 2026" or "মার্চ ২০২৬").
                val lineMonth = detectMonthInText(line, lineLower)
                val lineYear = Regex("\\b(20[2-3][0-9])\\b").find(line)?.groupValues?.get(1)?.toIntOrNull()
                if (lineMonth != null) {
                    if (activeMonth != null && lineMonth < activeMonth!! && lineYear == null) {
                        activeYear += 1
                    } else if (lineYear != null) {
                        activeYear = lineYear
                    }
                    activeMonth = lineMonth
                    prevDayNum = null
                }
                return@forEach
            }
            val sehri = normalizeMorningTime(times.first())
            val iftar = normalizeEveningTime(times.last())

            // First try explicit date on the line (ISO / English / Bangla month name).
            val explicitIso = extractExplicitDateIso(line, lineLower, headerYear ?: activeYear, fallbackDate)
            val dateIso = if (explicitIso != null) {
                runCatching { LocalDate.parse(explicitIso) }.getOrNull()?.let { parsed ->
                    activeMonth = parsed.monthValue
                    activeYear = parsed.year
                    prevDayNum = parsed.dayOfMonth
                }
                explicitIso
            } else {
                // Table/grid style row using rolling month/year with dual-month rollover detection.
                val m = activeMonth ?: return@forEach
                val firstTimePos = findFirstTimeIndex(line)
                val head = if (firstTimePos > 0) line.substring(0, firstTimePos) else line
                val nums = Regex("\\b\\d{1,2}\\b").findAll(head).mapNotNull { it.value.toIntOrNull() }.toList()
                if (nums.isEmpty()) return@forEach
                val monthLen = runCatching { YearMonth.of(activeYear, m).lengthOfMonth() }.getOrDefault(31)
                val candidates = nums.filter { it in 1..31 }
                if (candidates.isEmpty()) return@forEach
                val rawDay = if (nums.size >= 2) candidates.last() else candidates.first()
                var resolvedMonth = m
                var resolvedYear = activeYear
                val previous = prevDayNum
                if (previous != null && rawDay < previous && rawDay <= 15 && previous >= 20) {
                    resolvedMonth += 1
                    if (resolvedMonth > 12) {
                        resolvedMonth = 1
                        resolvedYear += 1
                    }
                } else if (rawDay > monthLen) {
                    return@forEach
                }
                val resolvedLen = runCatching { YearMonth.of(resolvedYear, resolvedMonth).lengthOfMonth() }.getOrDefault(31)
                if (rawDay !in 1..resolvedLen) return@forEach
                activeMonth = resolvedMonth
                activeYear = resolvedYear
                prevDayNum = rawDay
                runCatching { LocalDate.of(resolvedYear, resolvedMonth, rawDay).toString() }.getOrNull() ?: return@forEach
            }

            if (!out.containsKey(dateIso)) {
                seqRamadanDay = (seqRamadanDay + 1).coerceIn(1, 30)
                out[dateIso] = RamadanDay(seqRamadanDay, dateIso, sehri, iftar)
            }
        }
        return normalizeNumbers(out.values.sortedBy { it.isoDate })
    }

    private fun normalizeMorningTime(hhmm: String): String {
        val t = parseTimeToLocalTime(hhmm) ?: return hhmm
        if (t.hour in 14..18) return String.format(Locale.US, "%02d:%02d", t.hour - 12, t.minute)
        return hhmm
    }

    private fun normalizeEveningTime(hhmm: String): String {
        val t = parseTimeToLocalTime(hhmm) ?: return hhmm
        if (t.hour in 4..8) return String.format(Locale.US, "%02d:%02d", t.hour + 12, t.minute)
        return hhmm
    }

    private fun detectMonthInText(text: String, lower: String): Int? {
        engMonthsEn.forEachIndexed { idx, m ->
            val shortM = m.take(3)
            if (Regex("\\b(?:$m|$shortM)\\.?\\b").containsMatchIn(lower)) return idx + 1
        }
        engMonthsBn.forEachIndexed { idx, m ->
            if (text.contains(m)) return idx + 1
        }
        return null
    }

    private fun extractExplicitDateIso(
        line: String,
        @Suppress("UNUSED_PARAMETER") lineLower: String,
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
                val dayAfter = Regex("^(\\d{1,2})(?![\\d:.])").find(after)?.groupValues?.get(1)?.toIntOrNull()?.takeIf { it in 1..31 }
                val beforeNums = Regex("\\b(\\d{1,2})\\b").findAll(before).mapNotNull { it.value.toIntOrNull() }.toList()
                val dayBefore = beforeNums.lastOrNull { it in 1..31 }
                val day = dayAfter ?: dayBefore
                if (day != null) {
                    val yMatch = Regex("\\b(20\\d{2})\\b").find(line)?.groupValues?.get(1)?.toIntOrNull()
                    val y = yMatch ?: headerYear ?: fallbackDate.year
                    runCatching { LocalDate.of(y, month, day).toString() }.getOrNull()?.let { return it }
                }
            }
        }
        return null
    }

    private fun monthFromEnglish(name: String): Int? {
        val n = name.lowercase(Locale.ENGLISH).trim('.')
        engMonthsEn.forEachIndexed { idx, full ->
            if (n == full || (n.length >= 3 && full.startsWith(n))) return idx + 1
        }
        return null
    }

    private fun extractTimes(line: String, allowDotWithoutSuffix: Boolean = false): List<String> {
        val out = mutableListOf<String>()
        Regex("(\\d{1,2})([:.])(\\d{2})\\s*([AaPp])?[Mm]?").findAll(line).forEach { m ->
            val sep = m.groupValues[2]
            val suffix = m.groupValues[4]
            if (sep == "." && suffix.isBlank() && !allowDotWithoutSuffix) return@forEach
            val h = m.groupValues[1].toIntOrNull() ?: return@forEach
            val min = m.groupValues[3].toIntOrNull() ?: return@forEach
            if (min !in 0..59) return@forEach
            if (sep == "." && suffix.isBlank() && h !in 3..19) return@forEach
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

    // ---------- Photo / PDF import ----------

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
        onComplete: (RamadanOcrReport) -> Unit
    ) {
        val appCtx = context.applicationContext
        ocrExecutor.execute {
            val safe = runCatching { CalendarOcrUtils.downscale(bitmap, CalendarOcrUtils.MAX_OCR_DIM) }.getOrDefault(bitmap)
            savePhoto(appCtx, safe)
            if (GeminiCalendarVisionReader.hasApiKey(appCtx)) {
                val res = GeminiRamadanVisionReader.readRamadanImage(appCtx, safe)
                if (res is GeminiRamadanVisionReader.VisionResult.Success && res.days.isNotEmpty()) {
                    val saved = saveDays(appCtx, res.days)
                    persistSummary(appCtx, saved, "Gemini (${res.modelUsed})")
                    val report = RamadanOcrReport(res.days.size, "Gemini Vision (${res.modelUsed}) -> ${res.days.size} days")
                    mainHandler.post { onComplete(report) }
                    return@execute
                }
            }
            CalendarOcrUtils.recognizeLatin(appCtx, safe) { mlText ->
                ocrExecutor.execute {
                    finishOcr(appCtx, safe, mlText, onComplete)
                }
            }
        }
    }

    private fun finishOcr(
        appCtx: Context,
        safe: Bitmap,
        mlText: String,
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
        if (days.isNotEmpty()) saveDays(appCtx, days)
        persistSummary(appCtx, days.size, text)
        val report = RamadanOcrReport(days.size, text.lines().take(4).joinToString(" | ").take(140))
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

    fun importRamadanPdf(context: Context, uri: Uri, onComplete: (RamadanOcrReport) -> Unit) {
        val appCtx = context.applicationContext
        ocrExecutor.execute {
            val allText = StringBuilder()
            val geminiDays = LinkedHashMap<String, RamadanDay>()
            var firstPage: Bitmap? = null
            val hasGemini = GeminiCalendarVisionReader.hasApiKey(appCtx)
            runCatching {
                context.contentResolver.openFileDescriptor(uri, "r")?.use { pfd ->
                    val renderer = PdfRenderer(pfd)
                    try {
                        val pageCount = minOf(renderer.pageCount, 3)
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
                            if (hasGemini) {
                                val res = GeminiRamadanVisionReader.readRamadanImage(appCtx, safe)
                                if (res is GeminiRamadanVisionReader.VisionResult.Success) {
                                    res.days.forEach { d -> geminiDays[d.isoDate] = d }
                                }
                            }
                            if (geminiDays.isEmpty()) {
                                val t = runCatching { TripleCalendarEngine.runTesseractBanglaArabicOcr(appCtx, safe) }.getOrDefault("")
                                if (t.isNotBlank()) allText.appendLine(t)
                            }
                            if (firstPage !== safe) runCatching { bmp.recycle() }
                        }
                    } finally {
                        runCatching { renderer.close() }
                    }
                }
            }
            val first = firstPage
            if (geminiDays.isNotEmpty()) {
                first?.let { savePhoto(appCtx, it) }
                val list = geminiDays.values.toList()
                saveDays(appCtx, list)
                persistSummary(appCtx, list.size, "Gemini PDF -> ${list.size} days")
                val report = RamadanOcrReport(list.size, "Gemini Vision PDF -> ${list.size} days")
                mainHandler.post { onComplete(report) }
                return@execute
            }
            if (first != null) {
                savePhoto(appCtx, first)
                CalendarOcrUtils.recognizeLatin(appCtx, first) { mlText ->
                    ocrExecutor.execute {
                        val combined = (allText.toString() + "\n" + mlText).trim()
                        if (combined.isBlank()) {
                            persistSummary(appCtx, 0, "")
                            val report = RamadanOcrReport(0, "PDF read, but no text found")
                            mainHandler.post { onComplete(report) }
                        } else {
                            finishOcr(appCtx, first, combined, onComplete)
                        }
                    }
                }
            } else {
                val combined = allText.toString().trim()
                val days = runCatching { parseRamadanText(combined) }.getOrDefault(emptyList())
                if (days.isNotEmpty()) saveDays(appCtx, days)
                persistSummary(appCtx, days.size, combined)
                val report = RamadanOcrReport(days.size, combined.take(140))
                mainHandler.post { onComplete(report) }
            }
        }
    }

    private fun persistSummary(appCtx: Context, count: Int, rawText: String) {
        val first = if (count > 0) "রমজান ক্যালেন্ডার থেকে $count দিনের সেহরি ও ইফতার সেভ হয়েছে" else "ফাইল পড়া হয়েছে, তবে সেহরি/ইফতার পাওয়া যায়নি"
        appCtx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit().putString(KEY_SUMMARY, first).apply()
    }

    // ---------- Helpers ----------

    private val isoDateRegex = Regex("\\d{4}-\\d{2}-\\d{2}")

    fun isIsoDate(s: String): Boolean = isoDateRegex.matches(s)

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
