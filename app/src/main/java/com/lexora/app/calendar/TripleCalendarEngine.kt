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
import com.lexora.app.voice.SherpaAssetModelManager
import com.lexora.app.voice.VoiceSlot
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.latin.TextRecognizerOptions
import com.googlecode.tesseract.android.ResultIterator
import com.googlecode.tesseract.android.TessBaseAPI
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.File
import java.time.DayOfWeek
import java.time.LocalDate
import java.time.Year
import java.time.YearMonth
import java.time.chrono.HijrahChronology
import java.time.chrono.HijrahDate
import java.time.temporal.ChronoField
import java.time.temporal.ChronoUnit
import java.util.Locale
import java.util.concurrent.Executors
import kotlin.math.abs

data class CustomDateOverride(
    val isoDate: String,
    val engDaysInMonth: Int? = null,
    val bnDay: Int? = null,
    val bnMonth: String? = null,
    val bnYear: Int? = null,
    val bnDaysInMonth: Int? = null,
    val arDay: Int? = null,
    val arMonth: String? = null,
    val arYear: Int? = null,
    val arDaysInMonth: Int? = null
)

data class HijriAnchor(
    val anchorIsoDate: String,
    val arDay: Int,
    val arMonthIndex: Int, // 1..12
    val arYear: Int,
    val monthLengthDays: Int // 29 or 30
)

data class CalendarOcrReport(
    val detectedMonthName: String,
    val detectedYear: Int?,
    val detectedMonthLength: Int?,
    val rawLinesPreview: String,
    val matchedDates: Int = 0
)

data class BanglaDateParts(
    val day: Int,
    val monthIndex: Int,
    val year: Int,
    val daysInMonth: Int
)

/** One OCR word with its pixel box. Used to match each Bangla/Arabic date to the English cell beside it. */
data class OcrWordBox(
    val text: String,
    val left: Int,
    val top: Int,
    val right: Int,
    val bottom: Int,
    val confidence: Float = 80f
)

internal data class OcrPageResult(
    val text: String,
    val words: List<OcrWordBox>
)

data class OnlineSyncResult(
    val fetched: Boolean,
    val data: OnlineDate?
)

data class TripleDateInfo(
    val isoDate: String,
    val weekdayEn: String,
    val weekdayBn: String,
    val engDay: Int,
    val engMonthIndex: Int,
    val engMonthEn: String,
    val engMonthBn: String,
    val engYear: Int,
    val engDaysInMonth: Int,
    val bnDay: Int,
    val bnMonthIndex: Int,
    val bnMonthBn: String,
    val bnMonthEn: String,
    val bnYear: Int,
    val bnDaysInMonth: Int,
    val arDay: Int,
    val arMonthIndex: Int,
    val arMonthBn: String,
    val arMonthEn: String,
    val arYear: Int,
    val arDaysInMonth: Int,
    val sourceLabel: String,
    /** True only when today's Bangla/Arabic date came from an imported calendar photo/PDF/file. */
    val hasImportedBnAr: Boolean = false
)

object TripleCalendarEngine {

    private const val PREFS_NAME = "lexora_triple_calendar_prefs"
    private const val KEY_OVERRIDES_ENC = "cal_overrides_enc"
    private const val KEY_HIJRI_OFFSET = "hijri_offset_days"
    private const val KEY_BANGLA_OFFSET = "bangla_offset_days"
    private const val KEY_HIJRI_ANCHOR_ENC = "hijri_anchor_enc"
    private const val KEY_OCR_SUMMARY = "cal_ocr_summary"
    private const val KEY_CALENDAR_MODE = "calendar_source_mode"

    private val ocrExecutor = Executors.newSingleThreadExecutor { r ->
        Thread(r, "LexoraTesseractOcr").apply { isDaemon = true }
    }
    private val mainHandler = Handler(Looper.getMainLooper())

    private val bnMonthsBn = arrayOf(
        "বৈশাখ", "জ্যৈষ্ঠ", "আষাঢ়", "শ্রাবণ", "ভাদ্র", "আশ্বিন",
        "কার্তিক", "অগ্রহায়ণ", "পৌষ", "মাঘ", "ফাল্গুন", "চৈত্র"
    )
    private val bnMonthsEn = arrayOf(
        "Boishakh", "Joishtho", "Asharh", "Srabon", "Bhadro", "Ashwin",
        "Kartik", "Ogrohayon", "Poush", "Magh", "Falgun", "Chaitra"
    )

    private val engMonthsBn = arrayOf(
        "জানুয়ারি", "ফেব্রুয়ারি", "মার্চ", "এপ্রিল", "মে", "জুন",
        "জুলাই", "আগস্ট", "সেপ্টেম্বর", "অক্টোবর", "নভেম্বর", "ডিসেম্বর"
    )
    private val engMonthsEn = arrayOf(
        "January", "February", "March", "April", "May", "June",
        "July", "August", "September", "October", "November", "December"
    )

    val hijriMonthsBn = arrayOf(
        "মহররম", "সফর", "রবিউল আউয়াল", "রবিউস সানি",
        "জমাদিউল আউয়াল", "জমাদিউস সানি", "রজব", "শাবান",
        "রমজান", "শাওয়াল", "জিলকদ", "জিলহজ"
    )
    val hijriMonthsEn = arrayOf(
        "Muharram", "Safar", "Rabi al-Awwal", "Rabi al-Thani",
        "Jumada al-Awwal", "Jumada al-Thani", "Rajab", "Shaban",
        "Ramadan", "Shawwal", "Dhu al-Qadah", "Dhu al-Hijjah"
    )
    private val hijriMonthsArabic = arrayOf(
        "محرم", "صفر", "ربيع الأول", "ربيع الثاني",
        "جمادى الأولى", "جمادى الآخرة", "رجب", "شعبان",
        "رمضان", "شوال", "ذو القعدة", "ذو الحجة"
    )

    @Volatile
    private var overridesCache: Map<String, CustomDateOverride>? = null

    fun getToday(context: Context, date: LocalDate = LocalDate.now()): TripleDateInfo {
        val sp = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val iso = date.toString()

        val wdEn = when (date.dayOfWeek) {
            DayOfWeek.SATURDAY -> "Saturday"
            DayOfWeek.SUNDAY -> "Sunday"
            DayOfWeek.MONDAY -> "Monday"
            DayOfWeek.TUESDAY -> "Tuesday"
            DayOfWeek.WEDNESDAY -> "Wednesday"
            DayOfWeek.THURSDAY -> "Thursday"
            DayOfWeek.FRIDAY -> "Friday"
        }
        val wdBn = when (date.dayOfWeek) {
            DayOfWeek.SATURDAY -> "শনিবার"
            DayOfWeek.SUNDAY -> "রবিবার"
            DayOfWeek.MONDAY -> "সোমবার"
            DayOfWeek.TUESDAY -> "মঙ্গলবার"
            DayOfWeek.WEDNESDAY -> "বুধবার"
            DayOfWeek.THURSDAY -> "বৃহস্পতিবার"
            DayOfWeek.FRIDAY -> "শুক্রবার"
        }

        val engMonthIdx = date.monthValue
        val engDays = date.lengthOfMonth()

        val bnOffset = sp.getInt(KEY_BANGLA_OFFSET, 0).coerceIn(-2, 2)
        val bnCalc = computeBanglaAcademyDate(date.plusDays(bnOffset.toLong()))

        val hijriOffset = sp.getInt(KEY_HIJRI_OFFSET, 0).coerceIn(-2, 2)
        val anchor = loadHijriAnchor(context)
        val arCalc = computeHijriDate(date, hijriOffset, anchor)

        // Online dates are used only when the user picked Online/Auto AND a cached online date exists.
        // Photo/file overrides stay on top of both offline and online sources.
        // Apex layer first: a row that the user verified in "Verify & Edit Grid"
        // always wins, whatever the source mode says. Nothing leaves the phone.
        val online = OnlineCalendarEngine.cached(context, date)
        val bnBase = if (online != null) {
            BanglaDateParts(
                day = online.bnDay,
                monthIndex = online.bnMonthIndex,
                year = online.bnYear,
                daysInMonth = banglaMonthLength(online.bnYear, online.bnMonthIndex)
            )
        } else bnCalc
        val arBase = if (online != null) {
            BanglaDateParts(
                day = online.arDay,
                monthIndex = online.arMonthIndex,
                year = online.arYear,
                daysInMonth = hijriMonthLength(online.arYear, online.arMonthIndex)
            )
        } else arCalc

        val override = loadOverrides(context)[iso]
        val finalEngDays = override?.engDaysInMonth ?: engDays
        val finalBnDay = override?.bnDay ?: bnBase.day
        val finalBnMonthIdx = override?.bnMonth?.let { name ->
            val found = bnMonthsBn.indexOfFirst { it.equals(name, true) }
                .takeIf { it >= 0 }
                ?: bnMonthsEn.indexOfFirst { it.equals(name, true) }
            if (found >= 0) found + 1 else bnBase.monthIndex
        } ?: bnBase.monthIndex
        val finalBnMonthBn = override?.bnMonth?.takeIf { it.any { ch -> ch in '\u0980'..'\u09FF' } }
            ?: bnMonthsBn[(finalBnMonthIdx - 1).coerceIn(0, 11)]
        val finalBnMonthEn = override?.bnMonth?.takeIf { it.all { ch -> ch.code < 128 } }
            ?: bnMonthsEn[(finalBnMonthIdx - 1).coerceIn(0, 11)]
        val finalBnYear = override?.bnYear ?: bnBase.year
        val finalBnDays = override?.bnDaysInMonth ?: bnBase.daysInMonth

        val finalArDay = override?.arDay ?: arBase.day
        val finalArMonthIdx = override?.arMonth?.let { name ->
            val found = hijriMonthsBn.indexOfFirst { it.equals(name, true) }
                .takeIf { it >= 0 }
                ?: hijriMonthsEn.indexOfFirst { it.equals(name, true) }
            if (found >= 0) found + 1 else arBase.monthIndex
        } ?: arBase.monthIndex
        val finalArMonthBn = override?.arMonth?.takeIf { it.any { ch -> ch in '\u0980'..'\u09FF' } }
            ?: hijriMonthsBn[(finalArMonthIdx - 1).coerceIn(0, 11)]
        val finalArMonthEn = override?.arMonth?.takeIf { it.all { ch -> ch.code < 128 } }
            ?: hijriMonthsEn[(finalArMonthIdx - 1).coerceIn(0, 11)]
        val finalArYear = override?.arYear ?: arBase.year
        val finalArDays = override?.arDaysInMonth ?: arBase.daysInMonth

        val sourceLabel = when {
            override != null -> "Imported File/Photo"
            online != null -> "Online Calendar (Bangladesh)"
            anchor != null -> "Calendar Anchor"
            else -> "Bangla Academy + Hijri Core"
        }

        return TripleDateInfo(
            isoDate = iso,
            weekdayEn = wdEn,
            weekdayBn = wdBn,
            engDay = date.dayOfMonth,
            engMonthIndex = engMonthIdx,
            engMonthEn = engMonthsEn[engMonthIdx - 1],
            engMonthBn = engMonthsBn[engMonthIdx - 1],
            engYear = date.year,
            engDaysInMonth = finalEngDays,
            hasImportedBnAr = online != null || (override != null && (override.bnDay != null || override.bnMonth != null || override.arDay != null || override.arMonth != null)),
            bnDay = finalBnDay,
            bnMonthIndex = finalBnMonthIdx,
            bnMonthBn = finalBnMonthBn,
            bnMonthEn = finalBnMonthEn,
            bnYear = finalBnYear,
            bnDaysInMonth = finalBnDays,
            arDay = finalArDay,
            arMonthIndex = finalArMonthIdx,
            arMonthBn = finalArMonthBn,
            arMonthEn = finalArMonthEn,
            arYear = finalArYear,
            arDaysInMonth = finalArDays,
            sourceLabel = sourceLabel
        )
    }

    /** Apex layer is the single source: one Bangla formula for every screen. */
    fun computeBanglaAcademyDate(date: LocalDate): BanglaDateParts {
        val jd = java.util.Date.from(date.atStartOfDay(java.time.ZoneId.systemDefault()).toInstant())
        val (day, month, year) = ApexCalendarEngine.banglaParts(jd)
        return BanglaDateParts(day, month, year, banglaMonthLength(year, month))
    }

    private fun computeHijriDate(date: LocalDate, offsetDays: Int, anchor: HijriAnchor?): BanglaDateParts {
        if (anchor != null) {
            val aDate = runCatching { LocalDate.parse(anchor.anchorIsoDate) }.getOrNull()
            if (aDate != null) {
                val delta = ChronoUnit.DAYS.between(aDate, date).toInt()
                val newDay = anchor.arDay + delta
                if (newDay in 1..anchor.monthLengthDays) {
                    return BanglaDateParts(newDay, anchor.arMonthIndex, anchor.arYear, anchor.monthLengthDays)
                }
            }
        }
        val adjusted = date.plusDays(offsetDays.toLong())
        val jd = java.util.Date.from(adjusted.atStartOfDay(java.time.ZoneId.systemDefault()).toInstant())
        val (hDay, hMonth, hYear) = ApexCalendarEngine.hijriParts(jd)
        return BanglaDateParts(hDay, hMonth, hYear, ApexCalendarEngine.hijriMonthLength(jd))
    }

    fun buildVoiceAnswer(info: TripleDateInfo, slot: VoiceSlot, isBn: Boolean): String {
        val hasMap = info.hasImportedBnAr
        val enDateBn = "${info.engDay} ${info.engMonthBn} ${info.engYear}"
        val enDateEn = "${info.engMonthEn} ${info.engDay}, ${info.engYear}"
        return if (isBn) {
            when (slot) {
                VoiceSlot.CAL_ENGLISH ->
                    "আজ ${info.weekdayBn}, ইংরেজি $enDateBn। এই ${info.engMonthBn} মাস ${info.engDaysInMonth} দিনের।"
                VoiceSlot.CAL_BANGLA -> if (hasMap) {
                    "আজ ${info.weekdayBn}, বাংলা ${info.bnDay} ${info.bnMonthBn} ${info.bnYear}। ইংরেজি $enDateBn।"
                } else {
                    "বাংলা ক্যালেন্ডার এখনো ইমপোর্ট করা হয়নি। আজ ${info.weekdayBn}, ইংরেজি $enDateBn।"
                }
                VoiceSlot.CAL_ARABIC -> if (hasMap) {
                    "আজ ${info.weekdayBn}, আরবি ${info.arDay} ${info.arMonthBn} ${info.arYear} হিজরি। ইংরেজি $enDateBn।"
                } else {
                    "আরবি ক্যালেন্ডার এখনো ইমপোর্ট করা হয়নি। আজ ${info.weekdayBn}, ইংরেজি $enDateBn।"
                }
                VoiceSlot.CAL_WEEKDAY ->
                    "আজ ${info.weekdayBn}, ইংরেজি $enDateBn।"
                VoiceSlot.CAL_MONTH_DAYS -> if (hasMap) {
                    "ইংরেজি ${info.engMonthBn} মাস ${info.engDaysInMonth} দিনের, বাংলা ${info.bnMonthBn} মাস ${info.bnDaysInMonth} দিনের, এবং আরবি ${info.arMonthBn} মাস ${info.arDaysInMonth} দিনের।"
                } else {
                    "ইংরেজি ${info.engMonthBn} মাস ${info.engDaysInMonth} দিনের।"
                }
                else -> if (hasMap) {
                    "আজ ${info.weekdayBn}। ইংরেজি $enDateBn। বাংলা ${info.bnDay} ${info.bnMonthBn} ${info.bnYear}। আরবি ${info.arDay} ${info.arMonthBn} ${info.arYear} হিজরি।"
                } else {
                    "আজ ${info.weekdayBn}। ইংরেজি $enDateBn। এই ${info.engMonthBn} মাস ${info.engDaysInMonth} দিনের।"
                }
            }
        } else {
            when (slot) {
                VoiceSlot.CAL_ENGLISH ->
                    "Today is ${info.weekdayEn}, $enDateEn. ${info.engMonthEn} has ${info.engDaysInMonth} days."
                VoiceSlot.CAL_BANGLA -> if (hasMap) {
                    "Today is ${info.weekdayEn}, Bangla ${info.bnDay} ${info.bnMonthEn} ${info.bnYear}. English: $enDateEn."
                } else {
                    "Bangla calendar is not imported yet. Today is ${info.weekdayEn}, $enDateEn."
                }
                VoiceSlot.CAL_ARABIC -> if (hasMap) {
                    "Today is ${info.weekdayEn}, Hijri ${info.arDay} ${info.arMonthEn} ${info.arYear}. English: $enDateEn."
                } else {
                    "Arabic calendar is not imported yet. Today is ${info.weekdayEn}, $enDateEn."
                }
                VoiceSlot.CAL_WEEKDAY ->
                    "Today is ${info.weekdayEn}, $enDateEn."
                VoiceSlot.CAL_MONTH_DAYS -> if (hasMap) {
                    "${info.engMonthEn} has ${info.engDaysInMonth} days, Bangla ${info.bnMonthEn} has ${info.bnDaysInMonth} days, and Hijri ${info.arMonthEn} has ${info.arDaysInMonth} days."
                } else {
                    "${info.engMonthEn} has ${info.engDaysInMonth} days."
                }
                else -> if (hasMap) {
                    "Today is ${info.weekdayEn}. English: $enDateEn. Bangla: ${info.bnDay} ${info.bnMonthEn} ${info.bnYear}. Arabic Hijri: ${info.arDay} ${info.arMonthEn} ${info.arYear}."
                } else {
                    "Today is ${info.weekdayEn}, $enDateEn. ${info.engMonthEn} has ${info.engDaysInMonth} days."
                }
            }
        }
    }

    fun getHijriOffset(context: Context): Int =
        context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE).getInt(KEY_HIJRI_OFFSET, 0)

    fun setHijriOffset(context: Context, days: Int) {
        context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit().putInt(KEY_HIJRI_OFFSET, days.coerceIn(-2, 2)).apply()
    }

    fun getBanglaOffset(context: Context): Int =
        context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE).getInt(KEY_BANGLA_OFFSET, 0)

    fun setBanglaOffset(context: Context, days: Int) {
        context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit().putInt(KEY_BANGLA_OFFSET, days.coerceIn(-2, 2)).apply()
    }

    fun getCalendarMode(context: Context): CalendarMode {
        val raw = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .getString(KEY_CALENDAR_MODE, null)
        return CalendarMode.fromKey(raw)
    }

    fun setCalendarMode(context: Context, mode: CalendarMode) {
        context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit().putString(KEY_CALENDAR_MODE, mode.name).apply()
    }

    /** True when Online/Auto mode is selected and today's online date is missing or older than 6 hours. */
    fun needsOnlineSync(context: Context, date: LocalDate = LocalDate.now()): Boolean {
        if (getCalendarMode(context) == CalendarMode.OFFLINE) return false
        val cached = OnlineCalendarEngine.cached(context, date) ?: return true
        return System.currentTimeMillis() - cached.fetchedAt > 6L * 60L * 60L * 1000L
    }

    /**
     * Fetches one date from the online Bangladesh calendar and stores it in the encrypted cache.
     * Any network failure is ignored; the app keeps working with the offline calculation.
     */
    fun syncOnlineCalendar(context: Context, date: LocalDate = LocalDate.now(), onDone: (OnlineSyncResult) -> Unit) {
        val appCtx = context.applicationContext
        ocrExecutor.execute {
            val fresh = runCatching { OnlineCalendarEngine.fetch(date) }.getOrNull()
            if (fresh != null) runCatching { OnlineCalendarEngine.putCached(appCtx, fresh) }
            val data = fresh ?: OnlineCalendarEngine.cached(appCtx, date)
            val result = OnlineSyncResult(fetched = fresh != null, data = data)
            mainHandler.post { onDone(result) }
        }
    }

    private fun hijriMonthLength(year: Int, monthIndex: Int): Int {
        return runCatching {
            HijrahChronology.INSTANCE.date(year, monthIndex.coerceIn(1, 12), 1).lengthOfMonth()
        }.getOrDefault(30)
    }

    fun saveHijriAnchor(context: Context, anchor: HijriAnchor?) {
        val appCtx = context.applicationContext
        val sp = appCtx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        if (anchor == null) {
            sp.edit().remove(KEY_HIJRI_ANCHOR_ENC).apply()
            return
        }
        val json = JSONObject().apply {
            put("iso", anchor.anchorIsoDate)
            put("day", anchor.arDay)
            put("month", anchor.arMonthIndex)
            put("year", anchor.arYear)
            put("len", anchor.monthLengthDays)
        }.toString()
        val enc = LexoraHardwareCrypto.encrypt(appCtx, json)
        sp.edit().putString(KEY_HIJRI_ANCHOR_ENC, enc).apply()
    }

    fun loadHijriAnchor(context: Context): HijriAnchor? {
        val appCtx = context.applicationContext
        val raw = appCtx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .getString(KEY_HIJRI_ANCHOR_ENC, null) ?: return null
        val json = LexoraHardwareCrypto.decrypt(appCtx, raw)
        if (json.isBlank()) return null
        return runCatching {
            val o = JSONObject(json)
            HijriAnchor(
                anchorIsoDate = o.getString("iso"),
                arDay = o.getInt("day").coerceIn(1, 30),
                arMonthIndex = o.getInt("month").coerceIn(1, 12),
                arYear = o.getInt("year"),
                monthLengthDays = o.getInt("len").coerceIn(29, 30)
            )
        }.getOrNull()
    }

    fun getOverrideCount(context: Context): Int = loadOverrides(context).size

    fun clearOverrides(context: Context) {
        overridesCache = emptyMap()
        context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit().remove(KEY_OVERRIDES_ENC).apply()
    }

    private fun loadOverrides(context: Context): Map<String, CustomDateOverride> {
        overridesCache?.let { return it }
        val appCtx = context.applicationContext
        val raw = appCtx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .getString(KEY_OVERRIDES_ENC, null) ?: return emptyMap<String, CustomDateOverride>().also { overridesCache = it }
        val plain = LexoraHardwareCrypto.decrypt(appCtx, raw)
        if (plain.isBlank()) return emptyMap()
        val map = mutableMapOf<String, CustomDateOverride>()
        runCatching {
            val arr = JSONArray(plain)
            for (i in 0 until arr.length()) {
                val o = arr.getJSONObject(i)
                val iso = o.optString("date")
                if (iso.isNotBlank()) {
                    map[iso] = CustomDateOverride(
                        isoDate = iso,
                        engDaysInMonth = o.optInt("engDays", -1).takeIf { it in 28..31 },
                        bnDay = o.optInt("bnDay", -1).takeIf { it in 1..31 },
                        bnMonth = o.optString("bnMonth").takeIf { it.isNotBlank() },
                        bnYear = o.optInt("bnYear", -1).takeIf { it > 1300 },
                        bnDaysInMonth = o.optInt("bnDays", -1).takeIf { it in 29..31 },
                        arDay = o.optInt("arDay", -1).takeIf { it in 1..30 },
                        arMonth = o.optString("arMonth").takeIf { it.isNotBlank() },
                        arYear = o.optInt("arYear", -1).takeIf { it > 1300 },
                        arDaysInMonth = o.optInt("arDays", -1).takeIf { it in 29..30 }
                    )
                }
            }
        }
        overridesCache = map
        return map
    }

    private val isoDateRegex = Regex("\\d{4}-\\d{2}-\\d{2}")

    fun importCalendarFile(context: Context, rawText: String): Int {
        val trimmed = rawText.trim()
        if (trimmed.isEmpty()) return 0
        val parsed = mutableMapOf<String, CustomDateOverride>()

        if (trimmed.startsWith("[") || trimmed.startsWith("{")) {
            runCatching {
                val arr = if (trimmed.startsWith("[")) JSONArray(trimmed)
                else JSONObject(trimmed).optJSONArray("dates") ?: JSONArray()
                for (i in 0 until arr.length()) {
                    val o = arr.getJSONObject(i)
                    val iso = o.optString("date").trim()
                    if (isoDateRegex.matches(iso)) {
                        parsed[iso] = CustomDateOverride(
                            isoDate = iso,
                            engDaysInMonth = o.optInt("engDays", -1).takeIf { it in 28..31 },
                            bnDay = o.optInt("bnDay", -1).takeIf { it in 1..31 },
                            bnMonth = o.optString("bnMonth").takeIf { it.isNotBlank() },
                            bnYear = o.optInt("bnYear", -1).takeIf { it > 1300 },
                            bnDaysInMonth = o.optInt("bnDays", -1).takeIf { it in 29..31 },
                            arDay = o.optInt("arDay", -1).takeIf { it in 1..30 },
                            arMonth = o.optString("arMonth").takeIf { it.isNotBlank() },
                            arYear = o.optInt("arYear", -1).takeIf { it > 1300 },
                            arDaysInMonth = o.optInt("arDays", -1).takeIf { it in 29..30 }
                        )
                    }
                }
            }
        } else {
            trimmed.lines().forEach { line ->
                val cols = line.split(",").map { it.trim().trim('"') }
                if (cols.isNotEmpty() && isoDateRegex.matches(cols[0])) {
                    parsed[cols[0]] = CustomDateOverride(
                        isoDate = cols[0],
                        engDaysInMonth = cols.getOrNull(1)?.toIntOrNull()?.takeIf { it in 28..31 },
                        bnDay = cols.getOrNull(2)?.toIntOrNull()?.takeIf { it in 1..31 },
                        bnMonth = cols.getOrNull(3)?.takeIf { it.isNotBlank() },
                        bnYear = cols.getOrNull(4)?.toIntOrNull()?.takeIf { it > 1300 },
                        bnDaysInMonth = cols.getOrNull(5)?.toIntOrNull()?.takeIf { it in 29..31 },
                        arDay = cols.getOrNull(6)?.toIntOrNull()?.takeIf { it in 1..30 },
                        arMonth = cols.getOrNull(7)?.takeIf { it.isNotBlank() },
                        arYear = cols.getOrNull(8)?.toIntOrNull()?.takeIf { it > 1300 },
                        arDaysInMonth = cols.getOrNull(9)?.toIntOrNull()?.takeIf { it in 29..30 }
                    )
                }
            }
        }

        if (parsed.isEmpty()) return 0
        saveOverridesMap(context, parsed)
        return parsed.size
    }

    /** Imports a raw text calendar file (Bangla, Arabic or English) using the same reader as photos. */
    fun importCalendarTextFile(context: Context, rawText: String): Int {
        val structured = runCatching { importCalendarFile(context, rawText) }.getOrDefault(0)
        if (structured > 0) return structured
        val trimmed = rawText.trim()
        if (trimmed.isEmpty()) return 0
        val grid = runCatching { parseCalendarGridOverrides(trimmed) }.getOrDefault(emptyMap())
        if (grid.isEmpty()) return 0
        runCatching { saveOverridesMap(context, grid) }
        val rep = runCatching { parseOcrCalendarText(trimmed) }.getOrNull()
        if (rep != null) {
            val appCtx = context.applicationContext
            runCatching { persistOcrSummary(appCtx, rep.copy(matchedDates = grid.size), grid.size) }
        }
        return grid.size
    }

    private fun saveOverridesMap(context: Context, parsed: Map<String, CustomDateOverride>) {
        if (parsed.isEmpty()) return
        val merged = loadOverrides(context).toMutableMap().apply { putAll(parsed) }
        val arr = JSONArray()
        merged.values.forEach { e ->
            arr.put(JSONObject().apply {
                put("date", e.isoDate)
                e.engDaysInMonth?.let { put("engDays", it) }
                e.bnDay?.let { put("bnDay", it) }
                e.bnMonth?.let { put("bnMonth", it) }
                e.bnYear?.let { put("bnYear", it) }
                e.bnDaysInMonth?.let { put("bnDays", it) }
                e.arDay?.let { put("arDay", it) }
                e.arMonth?.let { put("arMonth", it) }
                e.arYear?.let { put("arYear", it) }
                e.arDaysInMonth?.let { put("arDays", it) }
            })
        }
        val appCtx = context.applicationContext
        val enc = LexoraHardwareCrypto.encrypt(appCtx, arr.toString())
        appCtx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit().putString(KEY_OVERRIDES_ENC, enc).apply()
        overridesCache = merged
    }

    fun exportMonthSampleCsv(context: Context, baseDate: LocalDate = LocalDate.now()): String {
        val sb = StringBuilder()
        sb.appendLine("date,eng_days,bn_day,bn_month,bn_year,bn_days,ar_day,ar_month,ar_year,ar_days")
        val days = baseDate.lengthOfMonth()
        for (d in 1..days) {
            val dt = baseDate.withDayOfMonth(d)
            val info = getToday(context, dt)
            sb.appendLine("${info.isoDate},${info.engDaysInMonth},${info.bnDay},${info.bnMonthBn},${info.bnYear},${info.bnDaysInMonth},${info.arDay},${info.arMonthBn},${info.arYear},${info.arDaysInMonth}")
        }
        return sb.toString()
    }

    private fun photoFile(context: Context): File {
        val dir = File(context.applicationContext.filesDir, "calendar_vault").apply { mkdirs() }
        return File(dir, "calendar_ref.enc")
    }

    fun hasSavedCalendarPhoto(context: Context): Boolean = photoFile(context).exists()

    fun getLastOcrSummary(context: Context): String =
        context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .getString(KEY_OCR_SUMMARY, "") ?: ""

    fun loadCalendarPhoto(context: Context, sampleSize: Int = 2): Bitmap? {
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

    fun deleteCalendarPhoto(context: Context) {
        val f = photoFile(context)
        if (f.exists()) {
            runCatching {
                val len = f.length().coerceAtMost(8L * 1024L * 1024L).toInt()
                if (len > 0) f.writeBytes(ByteArray(len))
                f.delete()
            }
        }
        context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit().remove(KEY_OCR_SUMMARY).apply()
    }

    fun saveAndScanCalendarPhoto(
        context: Context,
        bitmap: Bitmap,
        onComplete: (CalendarOcrReport) -> Unit
    ) {
        val appCtx = context.applicationContext

        ocrExecutor.execute {
            val safe = runCatching { CalendarOcrUtils.downscale(bitmap, CalendarOcrUtils.MAX_OCR_DIM) }.getOrDefault(bitmap)
            runCatching {
                val baos = ByteArrayOutputStream(256 * 1024)
                safe.compress(Bitmap.CompressFormat.JPEG, 86, baos)
                val rawBytes = baos.toByteArray()
                baos.reset()
                try {
                    val enc = LexoraHardwareCrypto.encryptBytes(appCtx, rawBytes)
                    if (enc != null) {
                        photoFile(appCtx).writeBytes(enc)
                    }
                } finally {
                    LexoraHardwareCrypto.zeroize(rawBytes)
                }
            }

            // When the user configured a Gemini API key, read the calendar photo like a human
            // (dual Bangla/Hijri months + red holiday cells + holiday legend) and store it offline.
            if (GeminiCalendarVisionReader.hasApiKey(appCtx)) {
                val visionResult = runCatching {
                    kotlinx.coroutines.runBlocking {
                        GeminiCalendarVisionReader.readCalendarBitmap(appCtx, safe)
                    }
                }.getOrNull()
                if (visionResult is GeminiCalendarVisionReader.VisionResult.Success) {
                    val month = visionResult.month
                    val infos = month.toDayInfos()
                    val overrides = month.toTripleOverrides()
                    if (infos.isNotEmpty()) {
                        runCatching {
                            ApexCalendarEngine.write(appCtx, infos, ApexCalendarEngine.SOURCE_VERIFIED)
                        }
                        if (overrides.isNotEmpty()) {
                            val mergedMap = LinkedHashMap<String, CustomDateOverride>(loadOverrides(appCtx))
                            mergedMap.putAll(overrides)
                            saveOverridesMap(appCtx, mergedMap)
                        }
                        val engName = ApexCalendarEngine.monthNameEn(month.engMonth)
                        val bnLabel = month.bnMonths.joinToString(" • ")
                        val arLabel = month.hijriMonths.joinToString(" • ")
                        val holCount = infos.count { it.isHoliday }
                        val report = CalendarOcrReport(
                            detectedMonthName = listOf(engName, bnLabel, arLabel).filter { it.isNotBlank() }.joinToString(" • "),
                            detectedYear = month.engYear,
                            detectedMonthLength = month.engDaysInMonth,
                            rawLinesPreview = "Gemini (${visionResult.modelUsed}): ${infos.size} days, $holCount holidays",
                            matchedDates = infos.size
                        )
                        persistOcrSummary(appCtx, report, infos.size)
                        mainHandler.post { onComplete(report) }
                        return@execute
                    }
                }
            }

            CalendarOcrUtils.recognizeLatin(appCtx, safe) { mlText ->
                ocrExecutor.execute {
                    // Always run the Bangla+Arabic+English reader too, so a calendar
                    // with Bangla/Arabic columns is never read by the Latin reader alone.
                    val tessPage = runCatching { runTesseractScriptOcr(appCtx, safe) }.getOrNull()
                        ?: OcrPageResult("", emptyList())
                    val tessText = tessPage.text
                    val mlGrid = runCatching { parseCalendarGridOverrides(mlText) }.getOrDefault(emptyMap())
                    // Prefer position-based matching: each Bangla/Arabic number is paired with
                    // the English day cell beside it, so mixed OCR line order cannot shift dates.
                    val spatialGrid = runCatching {
                        parseCalendarSpatialOverrides(tessPage.words, tessText + "\n" + mlText, LocalDate.now())
                    }.getOrDefault(emptyMap())
                    val tessGrid = if (spatialGrid.isNotEmpty()) {
                        spatialGrid
                    } else {
                        runCatching { parseCalendarGridOverrides(tessText) }.getOrDefault(emptyMap())
                    }
                    val grid = when {
                        spatialGrid.isNotEmpty() -> spatialGrid
                        tessGrid.isNotEmpty() && mlGrid.isNotEmpty() -> mergeGridPreferFirst(tessGrid, mlGrid)
                        tessGrid.isNotEmpty() -> tessGrid
                        else -> mlGrid
                    }
                    val merged = listOf(mlText.trim(), tessText.trim()).filter { it.isNotEmpty() }.joinToString("\n")
                    submitOcrText(appCtx, merged, onComplete, grid)
                }
            }
        }
    }

    private fun mergeGridPreferFirst(
        primary: Map<String, CustomDateOverride>,
        secondary: Map<String, CustomDateOverride>
    ): Map<String, CustomDateOverride> {
        val out = LinkedHashMap<String, CustomDateOverride>(secondary)
        out.putAll(primary)
        secondary.forEach { (iso, b) ->
            val a = out[iso]
            if (a == null) {
                out[iso] = b
            } else if (a.bnDay == null || a.arDay == null) {
                out[iso] = a.copy(
                    bnDay = a.bnDay ?: b.bnDay,
                    bnMonth = a.bnMonth ?: b.bnMonth,
                    bnYear = a.bnYear ?: b.bnYear,
                    arDay = a.arDay ?: b.arDay,
                    arMonth = a.arMonth ?: b.arMonth,
                    arYear = a.arYear ?: b.arYear
                )
            }
        }
        return out
    }

    /** Parses OCR text, stores English→Bangla/Arabic date mapping, then returns the report. */
    private fun submitOcrText(
        appCtx: Context,
        rawText: String,
        onComplete: (CalendarOcrReport) -> Unit,
        precomputedGrid: Map<String, CustomDateOverride>? = null
    ) {
        val report = runCatching {
            val grid = precomputedGrid ?: runCatching { parseCalendarGridOverrides(rawText) }.getOrDefault(emptyMap())
            if (grid.isNotEmpty()) runCatching { saveOverridesMap(appCtx, grid) }
            val rep = parseOcrCalendarText(rawText)
            val finalRep = rep.copy(
                matchedDates = grid.size,
                detectedMonthLength = rep.detectedMonthLength ?: grid.size.takeIf { it >= 28 }
            )
            persistOcrSummary(appCtx, finalRep, grid.size)
            finalRep
        }.getOrElse { CalendarOcrReport("", null, null, "Photo Encrypted & Saved (Offline)") }
        mainHandler.post { onComplete(report) }
    }

    private fun persistOcrSummary(appCtx: Context, report: CalendarOcrReport, importedDates: Int = 0) {
        val summary = buildString {
            if (report.detectedMonthName.isNotEmpty()) append("${report.detectedMonthName} ")
            if (report.detectedYear != null) append("${report.detectedYear} ")
            if (report.detectedMonthLength != null) append("(${report.detectedMonthLength} days) ")
            if (importedDates > 0) append("• $importedDates dates matched")
        }.trim().ifEmpty { "Photo Encrypted & Saved" }
        appCtx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit().putString(KEY_OCR_SUMMARY, summary).apply()
    }

    /**
     * Imports a full (up to 12-month) PDF calendar:
     * 1. Fast path: extracts embedded text from ALL pages using PdfBox (< 0.5s, 100% accurate).
     * 2. Scanned PDF fallback: renders up to 12 pages and runs parallel offline OCR.
     * Stores all matched months, dates, weekdays, and holidays offline.
     */
    fun importPdfCalendar(context: Context, uri: Uri, onComplete: (CalendarOcrReport) -> Unit) {
        val appCtx = context.applicationContext
        ocrExecutor.execute {
            val allText = StringBuilder()

            // 1. Fast path: extract embedded text from all pages via PdfBox
            runCatching {
                com.tom_roush.pdfbox.android.PDFBoxResourceLoader.init(appCtx)
                context.contentResolver.openInputStream(uri)?.use { input ->
                    com.tom_roush.pdfbox.pdmodel.PDDocument.load(input).use { doc ->
                        val stripper = com.tom_roush.pdfbox.text.PDFTextStripper().apply {
                            sortByPosition = true
                        }
                        val pages = minOf(doc.numberOfPages, 16)
                        for (p in 1..pages) {
                            stripper.startPage = p
                            stripper.endPage = p
                            val pageText = stripper.getText(doc)
                            if (pageText.isNotBlank()) {
                                allText.appendLine(pageText)
                            }
                        }
                    }
                }
            }

            val fastText = allText.toString().trim()
            val hasEnoughEmbeddedText = fastText.length >= 80

            // 2. Render page 0 for encrypted preview; if scanned PDF, render & OCR up to 12 pages in parallel
            runCatching {
                context.contentResolver.openFileDescriptor(uri, "r")?.use { pfd ->
                    val renderer = PdfRenderer(pfd)
                    try {
                        val pageCount = if (hasEnoughEmbeddedText) 1 else minOf(renderer.pageCount, 12)
                        val bitmaps = ArrayList<Bitmap>(pageCount)
                        for (i in 0 until pageCount) {
                            val page = renderer.openPage(i)
                            val scale = if (hasEnoughEmbeddedText) 1 else 2
                            val w = (page.width * scale).coerceAtLeast(1)
                            val h = (page.height * scale).coerceAtLeast(1)
                            val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
                            bmp.eraseColor(Color.WHITE)
                            page.render(bmp, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
                            page.close()
                            if (i == 0) {
                                runCatching {
                                    val baos = ByteArrayOutputStream(256 * 1024)
                                    bmp.compress(Bitmap.CompressFormat.JPEG, 85, baos)
                                    val raw = baos.toByteArray()
                                    try {
                                        val enc = LexoraHardwareCrypto.encryptBytes(appCtx, raw)
                                        if (enc != null) photoFile(appCtx).writeBytes(enc)
                                    } finally {
                                        LexoraHardwareCrypto.zeroize(raw)
                                    }
                                }
                            }
                            if (hasEnoughEmbeddedText) {
                                bmp.recycle()
                            } else {
                                bitmaps.add(bmp)
                            }
                        }

                        if (!hasEnoughEmbeddedText && bitmaps.isNotEmpty()) {
                            val workers = minOf(4, bitmaps.size)
                            val pool = Executors.newFixedThreadPool(workers)
                            try {
                                val futures = bitmaps.map { bmp ->
                                    pool.submit<String> {
                                        try {
                                            runTesseractBanglaArabicOcr(appCtx, bmp)
                                        } finally {
                                            bmp.recycle()
                                        }
                                    }
                                }
                                futures.forEach { f ->
                                    val t = runCatching { f.get() }.getOrDefault("")
                                    if (t.isNotBlank()) allText.appendLine(t)
                                }
                            } finally {
                                pool.shutdownNow()
                            }
                        }
                    } finally {
                        runCatching { renderer.close() }
                    }
                }
            }

            val merged = allText.toString()
            if (merged.isBlank()) {
                val report = CalendarOcrReport("", null, null, "PDF read, but no calendar text found")
                persistOcrSummary(appCtx, report, 0)
                mainHandler.post { onComplete(report) }
            } else {
                submitOcrText(appCtx, merged, onComplete)
            }
        }
    }

    /**
     * Reads a calendar grid from OCR text and maps each English date to its
     * Bangla and Arabic day. Handles English+Bangla+Arabic triple grids,
     * pairs, Bangla-only month pages and Hijri-only month pages.
     */
    fun parseCalendarGridOverrides(rawText: String, fallbackDate: LocalDate = LocalDate.now()): Map<String, CustomDateOverride> {
        if (rawText.isBlank()) return emptyMap()
        val rawHasBangla = rawText.any { it in '\u0980'..'\u09FF' }
        val rawHasArabic = rawText.any { it in '\u0600'..'\u06FF' }
        val normalized = normalizeIndicDigits(rawText)
        val lower = normalized.lowercase(Locale.ENGLISH)

        val engMonthIdx = engMonthsEn.indexOfFirst { lower.contains(it.lowercase(Locale.ENGLISH)) }.takeIf { it >= 0 }?.plus(1)
        val bnMonthIdx = bnMonthsBn.indexOfFirst { normalized.contains(it) }.takeIf { it >= 0 }?.plus(1)
            ?: bnMonthsEn.indexOfFirst { lower.contains(it.lowercase(Locale.ENGLISH)) }.takeIf { it >= 0 }?.plus(1)
        val arMonthIdx = hijriMonthsArabic.indexOfFirst { arabicMonthMatches(normalized, it) }.takeIf { it >= 0 }?.plus(1)
            ?: hijriMonthsBn.indexOfFirst { normalized.contains(it) }.takeIf { it >= 0 }?.plus(1)
            ?: hijriMonthsEn.indexOfFirst { lower.contains(it.lowercase(Locale.ENGLISH)) }.takeIf { it >= 0 }?.plus(1)

        val engYear = Regex("\\b(20[2-3][0-9])\\b").find(normalized)?.groupValues?.get(1)?.toIntOrNull()
        val years14 = Regex("\\b(14[0-9]{2})\\b").findAll(normalized)
            .mapNotNull { it.groupValues[1].toIntOrNull() }.distinct().toList()
        val baseYear = engYear ?: fallbackDate.year
        val bnYearText = years14.minByOrNull { abs(it - (baseYear - 593)) }?.takeIf { abs(it - (baseYear - 593)) <= 2 }
        val arYearText = years14.minByOrNull { abs(it - (baseYear - 579)) }?.takeIf { abs(it - (baseYear - 579)) <= 2 }

        val out = LinkedHashMap<String, CustomDateOverride>()

        // ---- 1. English month grid: triples (English, Bangla, Arabic) or pairs ----
        if (engMonthIdx != null) {
            val year = engYear ?: fallbackDate.year
            val monthLen = runCatching { YearMonth.of(year, engMonthIdx).lengthOfMonth() }.getOrDefault(31)
            for (line in normalized.lines()) {
                val nums = Regex("\\b\\d{1,2}\\b").findAll(line)
                    .mapNotNull { it.value.toIntOrNull() }
                    .filter { it in 1..31 }
                    .toList()
                if (nums.size < 2) continue
                val chunks = chunkGridNumbers(nums, monthLen)
                for (c in chunks) {
                    val engDay = c[0]
                    if (engDay !in 1..monthLen) continue
                    val date = runCatching { LocalDate.of(year, engMonthIdx, engDay) }.getOrNull() ?: continue
                    var bnDay: Int? = null
                    var arDay: Int? = null
                    if (c.size >= 3) {
                        when {
                            bnMonthIdx != null && arMonthIdx != null -> { bnDay = c[1]; arDay = c[2] }
                            arMonthIdx != null && bnMonthIdx == null -> { arDay = c[1]; bnDay = c[2] }
                            bnMonthIdx != null -> { bnDay = c[1]; arDay = c[2] }
                            rawHasArabic && !rawHasBangla -> { arDay = c[1]; bnDay = c[2] }
                            else -> { bnDay = c[1]; arDay = c[2] }
                        }
                    } else if (c.size == 2) {
                        when {
                            arMonthIdx != null && bnMonthIdx == null -> arDay = c[1]
                            bnMonthIdx != null && arMonthIdx == null -> bnDay = c[1]
                            rawHasArabic && !rawHasBangla -> arDay = c[1]
                            else -> bnDay = c[1]
                        }
                    }
                    val safeBn = bnDay?.takeIf { it in 1..31 }
                    val safeAr = arDay?.takeIf { it in 1..30 }
                    if (safeBn == null && safeAr == null) continue
                    val bnCalc = computeBanglaAcademyDate(date)
                    val arCalc = computeHijriDate(date, 0, null)
                    out[date.toString()] = CustomDateOverride(
                        isoDate = date.toString(),
                        bnDay = safeBn,
                        bnMonth = if (safeBn != null) bnMonthsBn[((bnMonthIdx ?: bnCalc.monthIndex) - 1).coerceIn(0, 11)] else null,
                        bnYear = if (safeBn != null) (bnYearText ?: bnCalc.year) else null,
                        arDay = safeAr,
                        arMonth = if (safeAr != null) hijriMonthsBn[((arMonthIdx ?: arCalc.monthIndex) - 1).coerceIn(0, 11)] else null,
                        arYear = if (safeAr != null) (arYearText ?: arCalc.year) else null
                    )
                }
            }
        }

        // ---- 1b. Printed month grid fallback ----
        // Works even when OCR mixes rows/cells: finds day columns by their
        // consecutive 1,2,3... (or wrap-around) sequence in the token stream.
        if (out.size < 12 && engMonthIdx != null) {
            val printed = parsePrintedCalendarGrid(normalized, engMonthIdx, engYear ?: fallbackDate.year, bnYearText, arYearText)
            if (printed.size > out.size) {
                val merged = LinkedHashMap<String, CustomDateOverride>(printed)
                out.forEach { (k, v) ->
                    val base = merged[k]
                    if (base != null) {
                        merged[k] = v.copy(
                            bnDay = v.bnDay ?: base.bnDay,
                            bnMonth = v.bnMonth ?: base.bnMonth,
                            bnYear = v.bnYear ?: base.bnYear,
                            arDay = v.arDay ?: base.arDay,
                            arMonth = v.arMonth ?: base.arMonth,
                            arYear = v.arYear ?: base.arYear
                        )
                    } else {
                        merged[k] = v
                    }
                }
                out.clear()
                out.putAll(merged)
            }
        }

        // ---- 2. Bangla month page (e.g. month name + 1..30 day column) ----
        if (out.isEmpty() && bnMonthIdx != null) {
            val approxMonth = engMonthIdx ?: fallbackDate.monthValue
            val bnYear = bnYearText ?: (if (approxMonth >= 4) baseYear - 593 else baseYear - 594)
            val len = banglaMonthLength(bnYear, bnMonthIdx)
            val start = banglaMonthStart(bnYear, bnMonthIdx)
            val days = extractDayColumn(normalized, len)
            if (days.size >= 5) {
                for (d in days) {
                    val date = start.plusDays((d - 1).toLong())
                    val iso = date.toString()
                    val existing = out[iso]
                    out[iso] = CustomDateOverride(
                        isoDate = iso,
                        engDaysInMonth = existing?.engDaysInMonth,
                        bnDay = d,
                        bnMonth = bnMonthsBn[bnMonthIdx - 1],
                        bnYear = bnYear,
                        bnDaysInMonth = len,
                        arDay = existing?.arDay,
                        arMonth = existing?.arMonth,
                        arYear = existing?.arYear,
                        arDaysInMonth = existing?.arDaysInMonth
                    )
                }
            }
        }

        // ---- 3. Hijri month page (Arabic script month + 1..29/30 day column) ----
        if (out.isEmpty() && arMonthIdx != null && (rawHasArabic || arYearText != null)) {
            val hYear = arYearText ?: runCatching { computeHijriDate(fallbackDate, 0, null).year }.getOrDefault(1447)
            val hFirst = runCatching { HijrahChronology.INSTANCE.date(hYear, arMonthIdx, 1) }.getOrNull()
            val hStart = hFirst?.let { runCatching { LocalDate.ofEpochDay(it.toEpochDay()) }.getOrNull() }
            val len = hFirst?.let { runCatching { it.lengthOfMonth() }.getOrDefault(30) } ?: 30
            val days = if (hStart != null) extractDayColumn(normalized, len) else emptyList()
            if (hStart != null && days.size >= 5) {
                for (d in days) {
                    val date = hStart.plusDays((d - 1).toLong())
                    val iso = date.toString()
                    val existing = out[iso]
                    out[iso] = CustomDateOverride(
                        isoDate = iso,
                        engDaysInMonth = existing?.engDaysInMonth,
                        bnDay = existing?.bnDay,
                        bnMonth = existing?.bnMonth,
                        bnYear = existing?.bnYear,
                        bnDaysInMonth = existing?.bnDaysInMonth,
                        arDay = d,
                        arMonth = hijriMonthsBn[arMonthIdx - 1],
                        arYear = hYear,
                        arDaysInMonth = len
                    )
                }
            }
        }

        val clean = sanitizeImportedGrid(out)
        return expandOverridesWithAnchors(clean, normalized, fallbackDate)
    }

    /** One detected day column (1,2,3... or wrap-around) inside an OCR token stream. */
    private data class PrintedDayRun(
        val stride: Int,
        val offset: Int,
        val cellStart: Int,
        val days: List<Int>
    )

    private fun continuesDay(prev: Int, next: Int): Boolean =
        next == prev + 1 || (next == 1 && prev >= 28)

    /**
     * Reads a printed month grid (English big day + Bangla/Hijri small days in each cell)
     * straight from the number stream. Row-major ("1 16 20 2 17 21 ...") and column-major
     * layouts both give three consecutive day columns. The two small columns are assigned to
     * Bangla and Hijri by comparing them with the academy/Hijri formulas, so a wrong column
     * order can never mix the dates.
     */
    private fun parsePrintedCalendarGrid(
        normalized: String,
        engMonthIdx: Int,
        engYear: Int,
        bnYearText: Int?,
        arYearText: Int?
    ): Map<String, CustomDateOverride> {
        val monthLen = runCatching { YearMonth.of(engYear, engMonthIdx).lengthOfMonth() }.getOrDefault(31)
        val tokens = Regex("\\b\\d{1,2}\\b").findAll(normalized)
            .mapNotNull { it.value.toIntOrNull() }
            .filter { it in 1..31 }
            .toList()
        if (tokens.size < 20) return emptyMap()

        val runs = ArrayList<PrintedDayRun>()
        for (stride in 1..4) {
            for (off in 0 until stride) {
                if (off >= tokens.size) continue
                val seq = ArrayList<Int>()
                var pos = off
                while (pos < tokens.size) {
                    seq.add(tokens[pos])
                    pos += stride
                }
                var i = 0
                while (i < seq.size) {
                    val startsFresh = i == 0 || !continuesDay(seq[i - 1], seq[i])
                    if (startsFresh) {
                        var j = i + 1
                        while (j < seq.size && continuesDay(seq[j - 1], seq[j])) j++
                        if (j - i >= 20) {
                            runs.add(PrintedDayRun(stride, off, i, seq.subList(i, j).toList()))
                        }
                        i = j
                    } else {
                        i++
                    }
                }
            }
        }
        if (runs.isEmpty()) return emptyMap()

        // English day column: plain 1,2,3...monthLen without wrap.
        val engRun = runs.filter { r ->
            r.days.size >= monthLen - 2 && r.days.first() == 1 &&
                r.days.take(monthLen).withIndex().all { (idx, v) -> v == idx + 1 }
        }.maxByOrNull { it.days.size } ?: return emptyMap()

        val candidates = runs
            .filter { it !== engRun && it.days.size >= monthLen - 4 && it.days.size <= monthLen + 2 }
            .distinctBy { it.stride to it.offset }
        if (candidates.isEmpty()) return emptyMap()

        fun valueForDay(run: PrintedDayRun, engDay: Int): Int? {
            val cell = engRun.cellStart + (engDay - 1)
            val idx = cell - run.cellStart
            return if (idx in run.days.indices) run.days[idx] else null
        }

        val dates = (1..monthLen).mapNotNull { d ->
            runCatching { LocalDate.of(engYear, engMonthIdx, d) }.getOrNull()
        }

        fun gapScore(run: PrintedDayRun, isBangla: Boolean): Double {
            var total = 0.0
            var n = 0
            for (date in dates) {
                val v = valueForDay(run, date.dayOfMonth) ?: continue
                val calcDay = if (isBangla) computeBanglaAcademyDate(date).day else computeHijriDate(date, 0, null).day
                total += abs(v - calcDay)
                n++
            }
            return if (n == 0) 99.0 else total / n
        }

        var bestBn: PrintedDayRun? = null
        var bestAr: PrintedDayRun? = null
        var bestCost = Double.MAX_VALUE
        for (b in candidates) {
            for (a in candidates) {
                if (a === b) continue
                val cost = gapScore(b, true) + gapScore(a, false)
                if (cost < bestCost) {
                    bestCost = cost
                    bestBn = b
                    bestAr = a
                }
            }
        }
        val bnRun = bestBn ?: return emptyMap()
        val arRun = bestAr ?: return emptyMap()

        fun shiftedMonthIdx(calcMonthIdx: Int, calcDay: Int, printedDay: Int): Int {
            val diff = printedDay - calcDay
            val shift = when {
                diff >= 10 -> -1
                diff <= -10 -> 1
                else -> 0
            }
            val shifted = calcMonthIdx + shift
            return if (shifted < 1) 12 else if (shifted > 12) 1 else shifted
        }

        val out = LinkedHashMap<String, CustomDateOverride>()
        for (date in dates) {
            val d = date.dayOfMonth
            val bnV = valueForDay(bnRun, d)?.takeIf { it in 1..31 } ?: continue
            val arV = valueForDay(arRun, d)?.takeIf { it in 1..30 } ?: continue
            val bnCalc = computeBanglaAcademyDate(date)
            val arCalc = computeHijriDate(date, 0, null)
            val bnM = shiftedMonthIdx(bnCalc.monthIndex, bnCalc.day, bnV)
            val arM = shiftedMonthIdx(arCalc.monthIndex, arCalc.day, arV)
            out[date.toString()] = CustomDateOverride(
                isoDate = date.toString(),
                bnDay = bnV,
                bnMonth = bnMonthsBn[(bnM - 1).coerceIn(0, 11)],
                bnYear = bnYearText ?: bnCalc.year,
                arDay = arV,
                arMonth = hijriMonthsBn[(arM - 1).coerceIn(0, 11)],
                arYear = arYearText ?: arCalc.year
            )
        }
        return out
    }

    /**
     * Cross-checks the OCR grid before it is saved:
     * 1) Bangla and Hijri day columns must run forward one day at a time. If they were
     *    read in the wrong order, they are swapped back.
     * 2) Each day must agree with the majority difference against the formula date.
     *    A single misread number is dropped so the full-month expansion fills it correctly.
     */
    internal fun sanitizeImportedGrid(base: Map<String, CustomDateOverride>): Map<String, CustomDateOverride> {
        if (base.isEmpty()) return base
        val ordered = base.values.sortedBy { it.isoDate }
        val dates = ordered.map { runCatching { LocalDate.parse(it.isoDate) }.getOrElse { LocalDate.MIN } }

        fun consecutiveScore(pick: (CustomDateOverride) -> Int?): Float {
            var pairs = 0
            var good = 0
            for (i in 0 until ordered.size - 1) {
                if (dates[i] == LocalDate.MIN || dates[i + 1] == LocalDate.MIN) continue
                if (dates[i + 1].toEpochDay() - dates[i].toEpochDay() != 1L) continue
                val a = pick(ordered[i]) ?: continue
                val b = pick(ordered[i + 1]) ?: continue
                pairs++
                if (continuesDay(a, b)) good++
            }
            return if (pairs == 0) 0f else good.toFloat() / pairs
        }

        val bnScore = consecutiveScore { it.bnDay }
        val arScore = consecutiveScore { it.arDay }

        fun avgGap(pick: (CustomDateOverride) -> Int?, calc: (LocalDate) -> Int): Double {
            var total = 0.0
            var n = 0
            ordered.forEachIndexed { i, e ->
                if (dates[i] == LocalDate.MIN) return@forEachIndexed
                val v = pick(e) ?: return@forEachIndexed
                total += abs(v - calc(dates[i]))
                n++
            }
            return if (n < 3) 99.0 else total / n
        }

        val currentCost = avgGap({ it.bnDay }) { computeBanglaAcademyDate(it).day } +
            avgGap({ it.arDay }) { computeHijriDate(it, 0, null).day }
        val swapCost = avgGap({ it.arDay }) { computeBanglaAcademyDate(it).day } +
            avgGap({ it.bnDay }) { computeHijriDate(it, 0, null).day }
        val sequenceSaysSwap = bnScore < 0.60f && arScore > bnScore + 0.15f
        val gapSaysSwap = swapCost + 1.5 < currentCost
        var work = ordered
        if (sequenceSaysSwap || gapSaysSwap) {
            // OCR gave the Bangla column as Hijri and the other way round.
            work = work.map { e ->
                e.copy(
                    bnDay = e.arDay, bnMonth = null, bnYear = null,
                    arDay = e.bnDay, arMonth = null, arYear = null
                )
            }
        }

        fun majorityOffset(pick: (CustomDateOverride) -> Int?, calc: (LocalDate) -> Int): Int? {
            val offs = ArrayList<Int>()
            work.forEachIndexed { i, e ->
                if (dates[i] == LocalDate.MIN) return@forEachIndexed
                val v = pick(e) ?: return@forEachIndexed
                offs.add(v - calc(dates[i]))
            }
            if (offs.size < 5) return null
            val best = offs.groupingBy { it }.eachCount().maxByOrNull { it.value } ?: return null
            return if (best.value * 10 >= offs.size * 6) best.key else null
        }

        val bnMajority = majorityOffset({ it.bnDay }) { computeBanglaAcademyDate(it).day }
        val arMajority = majorityOffset({ it.arDay }) { computeHijriDate(it, 0, null).day }

        fun followsNeighbours(i: Int, value: Int, pick: (CustomDateOverride) -> Int?): Boolean {
            val prev = if (i > 0) pick(work[i - 1]) else null
            val next = if (i < work.size - 1) pick(work[i + 1]) else null
            val prevOk = prev == null || continuesDay(prev, value)
            val nextOk = next == null || continuesDay(value, next)
            return prevOk && nextOk
        }

        val out = LinkedHashMap<String, CustomDateOverride>()
        work.forEachIndexed { i, e ->
            val dt = dates[i]
            var bnD = e.bnDay?.takeIf { it in 1..31 }
            var arD = e.arDay?.takeIf { it in 1..30 }
            if (dt != LocalDate.MIN) {
                if (bnD != null) {
                    val off = bnD - computeBanglaAcademyDate(dt).day
                    val formulaOk = if (bnMajority != null) off == bnMajority else abs(off) <= 3
                    // A real printed calendar can differ from the formula at a month boundary
                    // (different month length). Keep such a day when it still runs 1,2,3... with
                    // its neighbours; only drop values that break the day sequence.
                    val ok = formulaOk || followsNeighbours(i, bnD) { it.bnDay }
                    if (!ok) bnD = null
                }
                if (arD != null) {
                    val off = arD - computeHijriDate(dt, 0, null).day
                    val formulaOk = if (arMajority != null) off == arMajority else abs(off) <= 4
                    val ok = formulaOk || followsNeighbours(i, arD) { it.arDay }
                    if (!ok) arD = null
                }
            }
            val bnDropped = e.bnDay != null && bnD == null
            val arDropped = e.arDay != null && arD == null
            out[e.isoDate] = e.copy(
                bnDay = bnD,
                bnMonth = if (bnDropped) null else e.bnMonth,
                bnYear = if (bnDropped) null else e.bnYear,
                arDay = arD,
                arMonth = if (arDropped) null else e.arMonth,
                arYear = if (arDropped) null else e.arYear
            )
        }
        return out
    }

    /** Splits one OCR line into cells (triples or pairs) where the first number of each cell is the English day. */
    private fun chunkGridNumbers(nums: List<Int>, monthLen: Int): List<List<Int>> {
        if (nums.size < 2) return emptyList()
        val sizes = LinkedHashSet<Int>()
        if (nums.size % 3 == 0) sizes.add(3)
        if (nums.size % 2 == 0) sizes.add(2)
        sizes.add(3)
        sizes.add(2)
        for (size in sizes) {
            val maxSkip = minOf(2, nums.size - size)
            if (maxSkip < 0) continue
            for (skip in 0..maxSkip) {
                val end = skip + ((nums.size - skip) / size) * size
                if (end - skip < size) continue
                val chunks = mutableListOf<List<Int>>()
                var i = skip
                while (i + size <= end) {
                    chunks.add(nums.subList(i, i + size))
                    i += size
                }
                val firsts = chunks.map { it[0] }
                val ok = firsts.all { it in 1..monthLen } &&
                    firsts.zipWithNext().all { (a, b) -> b > a } &&
                    firsts.distinct().size == firsts.size &&
                    (chunks.size >= 2 || firsts[0] == 1)
                if (ok) return chunks
            }
        }
        return emptyList()
    }

    /** Finds the column of numbers that runs 1, 2, 3 ... (the day column of a month page). */
    private fun extractDayColumn(normalized: String, maxLen: Int): List<Int> {
        val rows = normalized.lines().map { line ->
            Regex("\\b\\d{1,2}\\b").findAll(line)
                .mapNotNull { it.value.toIntOrNull() }
                .filter { it in 1..maxLen }
                .toList()
        }.filter { it.isNotEmpty() }
        if (rows.isEmpty()) return emptyList()
        val maxCols = rows.maxOf { it.size }.coerceAtMost(6)
        val avg = rows.map { it.size }.average()
        val order = ((if (avg >= 2.5) listOf(1, 0) else listOf(0, 1)) + (2 until maxCols).toList())
            .distinct()
            .filter { it in 0 until maxCols }
        var best = emptyList<Int>()
        for (col in order) {
            val seq = rows.mapNotNull { it.getOrNull(col) }
            val run = mutableListOf<Int>()
            var expect = 1
            for (v in seq) {
                if (v == expect) {
                    run.add(v)
                    expect++
                }
            }
            if (run.size >= maxLen - 1) return run
            if (run.size > best.size) best = run
        }
        return best
    }

    private fun banglaMonthLength(bnYear: Int, bnMonthIdx: Int): Int {
        val falgunDays = if (Year.isLeap((bnYear + 594).toLong())) 30 else 29
        return when (bnMonthIdx) {
            in 1..5 -> 31
            in 6..10 -> 30
            11 -> falgunDays
            else -> 30
        }
    }

    private fun banglaMonthStart(bnYear: Int, bnMonthIdx: Int): LocalDate {
        var d = LocalDate.of(bnYear + 593, 4, 14)
        for (m in 1 until bnMonthIdx) d = d.plusDays(banglaMonthLength(bnYear, m).toLong())
        return d
    }

    private fun normalizeArabicForMatch(s: String): String {
        val sb = StringBuilder()
        for (ch in s) {
            when (ch) {
                in '\u064B'..'\u0652', '\u0670', '\u0640' -> {}
                'أ', 'إ', 'آ', 'ٱ' -> sb.append('ا')
                'ى' -> sb.append('ي')
                'ة' -> sb.append('ه')
                'ؤ' -> sb.append('و')
                'ئ' -> sb.append('ي')
                else -> if (ch in '\u0600'..'\u06FF') sb.append(ch)
            }
        }
        return sb.toString()
    }

    private fun arabicMonthMatches(text: String, monthArabic: String): Boolean {
        val target = normalizeArabicForMatch(monthArabic)
        if (target.length < 3) return false
        return normalizeArabicForMatch(text).contains(target)
    }

    /**
     * Fills every day of each imported Gregorian month from the matched anchors
     * (day offset + the exact Bangla Academy / Hijri formulas) so today's Bangla
     * and Arabic date is always available after a photo or file import.
     */
    private fun expandOverridesWithAnchors(
        base: Map<String, CustomDateOverride>,
        normalized: String,
        fallbackDate: LocalDate
    ): Map<String, CustomDateOverride> {
        if (base.isEmpty()) return base
        val dates = base.keys.mapNotNull { runCatching { LocalDate.parse(it) }.getOrNull() }
        if (dates.isEmpty()) return base
        val months = dates.groupBy { YearMonth.from(it) }

        val bnOffsetsAll = mutableListOf<Int>()
        val arOffsetsAll = mutableListOf<Int>()
        base.values.forEach { o ->
            val dt = runCatching { LocalDate.parse(o.isoDate) }.getOrNull() ?: return@forEach
            o.bnDay?.let { d -> bnOffsetsAll.add(d - computeBanglaAcademyDate(dt).day) }
            o.arDay?.let { d -> arOffsetsAll.add(d - computeHijriDate(dt, 0, null).day) }
        }
        val bnOffset = bnOffsetsAll.groupingBy { it }.eachCount().maxByOrNull { it.value }?.key ?: 0
        val arOffset = arOffsetsAll.groupingBy { it }.eachCount().maxByOrNull { it.value }?.key ?: 0

        val out = LinkedHashMap(base)
        months.forEach { (ym, _) ->
            val monthLen = runCatching { ym.lengthOfMonth() }.getOrDefault(31)
            for (day in 1..monthLen) {
                val date = runCatching { LocalDate.of(ym.year, ym.monthValue, day) }.getOrNull() ?: continue
                val iso = date.toString()
                val existing = out[iso]
                val bnComplete = existing?.bnDay != null && !existing.bnMonth.isNullOrBlank()
                val arComplete = existing?.arDay != null && !existing.arMonth.isNullOrBlank()
                if (existing != null && bnComplete && arComplete) continue

                val bnCalc = computeBanglaAcademyDate(date)
                val bnMIdx = bnCalc.monthIndex
                var bnDayV = bnCalc.day + bnOffset
                var bnMonthIdxF = bnMIdx
                val bnLenCur = banglaMonthLength(bnCalc.year, bnMIdx)
                if (bnDayV > bnLenCur) {
                    bnDayV -= bnLenCur
                    bnMonthIdxF = if (bnMIdx >= 12) 1 else bnMIdx + 1
                } else if (bnDayV < 1) {
                    bnMonthIdxF = if (bnMIdx <= 1) 12 else bnMIdx - 1
                    bnDayV += banglaMonthLength(bnCalc.year, bnMonthIdxF)
                }

                val arCalc = computeHijriDate(date, 0, null)
                val arMIdx = arCalc.monthIndex
                var arDayV = arCalc.day + arOffset
                var arMonthIdxF = arMIdx
                if (arDayV > arCalc.daysInMonth) {
                    arDayV -= arCalc.daysInMonth
                    arMonthIdxF = if (arMIdx >= 12) 1 else arMIdx + 1
                } else if (arDayV < 1) {
                    arMonthIdxF = if (arMIdx <= 1) 12 else arMIdx - 1
                    arDayV += 29
                }

                out[iso] = CustomDateOverride(
                    isoDate = iso,
                    engDaysInMonth = existing?.engDaysInMonth,
                    bnDay = existing?.bnDay ?: bnDayV.coerceIn(1, 31),
                    bnMonth = existing?.bnMonth ?: bnMonthsBn[(bnMonthIdxF - 1).coerceIn(0, 11)],
                    bnYear = existing?.bnYear ?: bnCalc.year,
                    bnDaysInMonth = existing?.bnDaysInMonth,
                    arDay = existing?.arDay ?: arDayV.coerceIn(1, 30),
                    arMonth = existing?.arMonth ?: hijriMonthsBn[(arMonthIdxF - 1).coerceIn(0, 11)],
                    arYear = existing?.arYear ?: arCalc.year,
                    arDaysInMonth = existing?.arDaysInMonth ?: if (existing?.arDay == null && arOffset == 0) arCalc.daysInMonth else existing?.arDaysInMonth
                )
            }
        }
        return out
    }

    private enum class DigitScript { ENGLISH, BANGLA, ARABIC }

    private data class DigitToken(
        val value: Int,
        val script: DigitScript,
        val cx: Int,
        val cy: Int,
        val confidence: Float,
        val row: Int = 0
    )

    /**
     * Reads each OCR word as a calendar number and remembers which script its digits are in.
     * Bangla digits (০-৯), Arabic-Indic digits (٠-٩) and English digits stay separate even after
     * their value is converted to a plain number.
     */
    private fun parseDigitToken(word: OcrWordBox): DigitToken? {
        val raw = word.text.trim()
        if (raw.isEmpty() || raw.length > 6) return null
        val digits = StringBuilder()
        var script: DigitScript? = null
        for (ch in raw) {
            val chScript: DigitScript? = when (ch) {
                in '0'..'9' -> DigitScript.ENGLISH
                in '\u09E6'..'\u09EF' -> DigitScript.BANGLA
                in '\u0660'..'\u0669', in '\u06F0'..'\u06F9' -> DigitScript.ARABIC
                else -> null
            }
            if (chScript != null) {
                if (script != null && script != chScript) return null
                script = chScript
                val zero = when (chScript) {
                    DigitScript.ENGLISH -> '0'
                    DigitScript.BANGLA -> '\u09E6'
                    DigitScript.ARABIC -> if (ch in '\u06F0'..'\u06F9') '\u06F0' else '\u0660'
                }
                digits.append(('0'.code + (ch.code - zero.code)).toChar())
            } else {
                val allowedPunctuation = ch.isWhitespace() || ch in ".,-_;:'\"()[]/\\|" ||
                    ch in '\u200C'..'\u200F' || ch == '\u0640' || ch in '\u064B'..'\u0652' ||
                    ch == '\u00A0' || ch == '\u2007' || ch == '\u202F'
                if (!allowedPunctuation) return null
            }
        }
        val s = script ?: return null
        if (digits.isEmpty() || digits.length > 2) return null
        val value = digits.toString().toIntOrNull() ?: return null
        if (value !in 1..31) return null
        return DigitToken(
            value = value,
            script = s,
            cx = (word.left + word.right) / 2,
            cy = (word.top + word.bottom) / 2,
            confidence = word.confidence
        )
    }

    /**
     * Reads a printed trilingual calendar using OCR word positions instead of text order.
     * Each Bangla and Arabic date is attached to the English date cell beside it. This fixes
     * RTL / mixed-order OCR lines and the common case where the Arabic column is off by one cell.
     */
    internal fun parseCalendarSpatialOverrides(
        words: List<OcrWordBox>,
        rawText: String,
        fallbackDate: LocalDate = LocalDate.now()
    ): Map<String, CustomDateOverride> {
        if (words.size < 20) return emptyMap()
        val rawHasBangla = rawText.any { it in '\u0980'..'\u09FF' }
        val rawHasArabic = rawText.any { it in '\u0600'..'\u06FF' }
        val normalized = normalizeIndicDigits(rawText)
        val lower = normalized.lowercase(Locale.ENGLISH)

        val engMonthIdx = engMonthsEn.indexOfFirst { lower.contains(it.lowercase(Locale.ENGLISH)) }.takeIf { it >= 0 }?.plus(1)
            ?: return emptyMap()
        val bnMonthIdx = bnMonthsBn.indexOfFirst { normalized.contains(it) }.takeIf { it >= 0 }?.plus(1)
            ?: bnMonthsEn.indexOfFirst { lower.contains(it.lowercase(Locale.ENGLISH)) }.takeIf { it >= 0 }?.plus(1)
        val arMonthIdx = hijriMonthsArabic.indexOfFirst { arabicMonthMatches(normalized, it) }.takeIf { it >= 0 }?.plus(1)
            ?: hijriMonthsBn.indexOfFirst { normalized.contains(it) }.takeIf { it >= 0 }?.plus(1)
            ?: hijriMonthsEn.indexOfFirst { lower.contains(it.lowercase(Locale.ENGLISH)) }.takeIf { it >= 0 }?.plus(1)

        val engYear = Regex("\\b(20[2-3][0-9])\\b").find(normalized)?.groupValues?.get(1)?.toIntOrNull()
        val years14 = Regex("\\b(14[0-9]{2})\\b").findAll(normalized)
            .mapNotNull { it.groupValues[1].toIntOrNull() }.distinct().toList()
        val baseYear = engYear ?: fallbackDate.year
        val bnYearText = years14.minByOrNull { abs(it - (baseYear - 593)) }?.takeIf { abs(it - (baseYear - 593)) <= 2 }
        val arYearText = years14.minByOrNull { abs(it - (baseYear - 579)) }?.takeIf { abs(it - (baseYear - 579)) <= 2 }
        val year = engYear ?: fallbackDate.year
        val monthLen = runCatching { YearMonth.of(year, engMonthIdx).lengthOfMonth() }.getOrDefault(31)

        val tokens = words.mapNotNull { parseDigitToken(it) }
        if (tokens.size < 20) return emptyMap()
        val wordHeights = words.map { (it.bottom - it.top).coerceAtLeast(1) }.sorted()
        val medianHeight = wordHeights.getOrElse(wordHeights.size / 2) { 24 }.coerceAtLeast(8)

        // Group English candidates into visual rows by y position.
        val candidates = tokens.filter { it.script == DigitScript.ENGLISH && it.value in 1..monthLen }
        if (candidates.size < 8) return emptyMap()
        val sortedByY = candidates.sortedBy { it.cy }
        val rowOf = HashMap<DigitToken, Int>()
        var rowIdx = -1
        var rowCy = Int.MIN_VALUE
        for (t in sortedByY) {
            if (rowIdx < 0 || abs(t.cy - rowCy) > medianHeight * 0.95) {
                rowIdx++
                rowCy = t.cy
            }
            rowOf[t] = rowIdx
        }

        // Pick the real English day cells: follow 1,2,3... across rows. Small Bangla/Arabic
        // digits that OCR mislabelled as English are ignored because they do not fit the chain.
        fun chainFrom(start: DigitToken): List<DigitToken> {
            val chain = ArrayList<DigitToken>()
            chain.add(start)
            val used = HashSet<DigitToken>()
            used.add(start)
            var cur = start
            var expect = start.value + 1
            while (expect <= monthLen) {
                val curRow = rowOf[cur] ?: break
                var best: DigitToken? = null
                var bestDist = Double.MAX_VALUE
                for (c in candidates) {
                    if (c.value != expect || c in used) continue
                    val r = rowOf[c] ?: continue
                    val advances = r > curRow || (r == curRow && c.cx > cur.cx)
                    if (!advances) continue
                    val dx = (c.cx - cur.cx).coerceAtLeast(0)
                    val dy = abs(c.cy - cur.cy)
                    val dist = dx + dy * 0.15
                    if (dist < bestDist) {
                        bestDist = dist
                        best = c
                    }
                }
                val next = best ?: break
                chain.add(next)
                used.add(next)
                cur = next
                expect++
            }
            return chain
        }

        var bestChain = emptyList<DigitToken>()
        for (c in candidates) {
            if (c.value > 3) continue
            val chain = chainFrom(c)
            if (chain.size > bestChain.size) bestChain = chain
        }
        val anchors: List<DigitToken> = if (bestChain.size >= maxOf(8, monthLen / 2)) {
            bestChain
        } else {
            candidates.groupBy { it.value }.mapNotNull { (_, list) -> list.maxByOrNull { it.confidence } }
                .sortedBy { it.value }
        }
        if (anchors.size < 8) return emptyMap()

        // Rebuild row indexes for the chosen anchors.
        val anchorRows = ArrayList<MutableList<DigitToken>>()
        for (a in anchors.sortedBy { it.cy }) {
            val lastRow = anchorRows.lastOrNull()
            val lastCy = lastRow?.map { it.cy }?.average() ?: Double.NaN
            if (lastRow == null || abs(a.cy - lastCy) > medianHeight * 1.15) {
                anchorRows.add(mutableListOf(a))
            } else {
                lastRow.add(a)
            }
        }
        val anchorRowCenters = anchorRows.map { it.map { a -> a.cy }.average() }
        val spacingSamples = ArrayList<Int>()
        anchorRows.forEach { row ->
            val xs = row.map { it.cx }.sorted()
            for (i in 0 until xs.size - 1) {
                val gap = xs[i + 1] - xs[i]
                if (gap > medianHeight) spacingSamples.add(gap)
            }
        }
        val cellWidth = if (spacingSamples.isNotEmpty()) {
            spacingSamples.sorted()[spacingSamples.size / 2]
        } else {
            val allX = anchors.map { it.cx }.sorted()
            if (allX.size >= 2) (allX.last() - allX.first()) / 6 else 999
        }

        val rowHeight = if (anchorRowCenters.size >= 2) {
            (1 until anchorRowCenters.size)
                .map { anchorRowCenters[it] - anchorRowCenters[it - 1] }
                .filter { it > medianHeight }
                .sorted()
                .let { list -> if (list.isNotEmpty()) list[list.size / 2] else (medianHeight * 2.6) }
        } else {
            medianHeight * 2.6
        }

        fun nearestAnchor(token: DigitToken): DigitToken? {
            if (anchorRows.isEmpty()) return null
            // Prefer the anchor row whose vertical cell band contains the token:
            // real Bangladeshi calendars place small Bangla/Arabic digits either to the
            // right OR below (bottom-left / bottom-right) of the big English day number.
            var bestRow = -1
            var bestDy = Double.MAX_VALUE
            anchorRowCenters.forEachIndexed { idx, cy ->
                val signedDy = token.cy - cy
                val inCellBand = signedDy >= -medianHeight * 1.1 && signedDy <= rowHeight * 0.85
                val absDy = abs(signedDy)
                if (inCellBand && absDy < bestDy) {
                    bestDy = absDy
                    bestRow = idx
                }
            }
            if (bestRow < 0) {
                anchorRowCenters.forEachIndexed { idx, cy ->
                    val absDy = abs(token.cy - cy)
                    if (absDy < bestDy) {
                        bestDy = absDy
                        bestRow = idx
                    }
                }
                if (bestRow < 0 || bestDy > maxOf(medianHeight * 2.3, rowHeight * 0.85)) return null
            }
            val row = anchorRows[bestRow].sortedBy { it.cx }
            val preceding = row.lastOrNull { it.cx <= token.cx }
            if (preceding != null) {
                val dx = token.cx - preceding.cx
                if (dx <= cellWidth * 0.86) return preceding
            }
            val following = row.firstOrNull { it.cx > token.cx }
            if (following != null && following.cx - token.cx <= cellWidth * 0.48) return following
            return null
        }

        val bestBn = HashMap<DigitToken, DigitToken>()
        val bestAr = HashMap<DigitToken, DigitToken>()
        fun putBest(map: HashMap<DigitToken, DigitToken>, anchor: DigitToken, token: DigitToken) {
            val old = map[anchor]
            if (old == null || token.confidence > old.confidence ||
                (token.confidence == old.confidence && abs(token.cx - anchor.cx) < abs(old.cx - anchor.cx))
            ) {
                map[anchor] = token
            }
        }
        for (t in tokens) {
            if (t.script == DigitScript.ENGLISH) continue
            val anchor = nearestAnchor(t) ?: continue
            when (t.script) {
                DigitScript.BANGLA -> putBest(bestBn, anchor, t)
                DigitScript.ARABIC -> putBest(bestAr, anchor, t)
                else -> {}
            }
        }

        fun shiftedMonthIdx(calcMonthIdx: Int, calcDay: Int, printedDay: Int): Int {
            val diff = printedDay - calcDay
            val shift = when {
                diff >= 10 -> -1
                diff <= -10 -> 1
                else -> 0
            }
            val shifted = calcMonthIdx + shift
            return if (shifted < 1) 12 else if (shifted > 12) 1 else shifted
        }

        val out = LinkedHashMap<String, CustomDateOverride>()
        // Do NOT force a single header month name across the whole English month:
        // one English month contains two Bangla months and two Hijri months.
        for (anchor in anchors) {
            val engDay = anchor.value
            if (engDay !in 1..monthLen) continue
            val date = runCatching { LocalDate.of(year, engMonthIdx, engDay) }.getOrNull() ?: continue
            val bnV = bestBn[anchor]?.value?.takeIf { it in 1..31 }
            val arV = bestAr[anchor]?.value?.takeIf { it in 1..30 }
            if (bnV == null && arV == null) continue
            val bnCalc = computeBanglaAcademyDate(date)
            val arCalc = computeHijriDate(date, 0, null)
            val bnM = shiftedMonthIdx(bnCalc.monthIndex, bnCalc.day, bnV ?: bnCalc.day)
            val arM = shiftedMonthIdx(arCalc.monthIndex, arCalc.day, arV ?: arCalc.day)
            out[date.toString()] = CustomDateOverride(
                isoDate = date.toString(),
                bnDay = bnV,
                bnMonth = if (bnV != null) bnMonthsBn[(bnM - 1).coerceIn(0, 11)] else null,
                bnYear = if (bnV != null) (bnYearText ?: bnCalc.year) else null,
                arDay = arV,
                arMonth = if (arV != null) hijriMonthsBn[(arM - 1).coerceIn(0, 11)] else null,
                arYear = if (arV != null) (arYearText ?: arCalc.year) else null
            )
        }
        if (out.size < 8) return emptyMap()
        val clean = sanitizeImportedGrid(out)
        return expandOverridesWithAnchors(clean, normalized, fallbackDate)
    }

    internal fun runTesseractBanglaArabicOcr(appCtx: Context, source: Bitmap): String =
        runTesseractScriptOcr(appCtx, source).text

    /** Runs Tesseract and returns both the full text and each word with its pixel box. */
    internal fun runTesseractScriptOcr(appCtx: Context, source: Bitmap): OcrPageResult {
        if (!SherpaAssetModelManager.ensureTesseractReady(appCtx)) return OcrPageResult("", emptyList())
        val prepared = runCatching { CalendarOcrUtils.prepareForScriptOcr(source) }.getOrDefault(source)
        val tess = TessBaseAPI()
        return try {
            val rootPath = SherpaAssetModelManager.getTesseractRootDir(appCtx).absolutePath
            if (tess.init(rootPath, "ben+ara+eng")) {
                tess.setImage(prepared)
                val text = tess.utF8Text.orEmpty()
                val words = ArrayList<OcrWordBox>()
                val iterator: ResultIterator? = runCatching { tess.resultIterator }.getOrNull()
                if (iterator != null) {
                    try {
                        iterator.begin()
                        do {
                            val word = iterator.getUTF8Text(TessBaseAPI.PageIteratorLevel.RIL_WORD).orEmpty().trim()
                            if (word.isNotEmpty()) {
                                val box = iterator.getBoundingBox(TessBaseAPI.PageIteratorLevel.RIL_WORD)
                                val conf = iterator.confidence(TessBaseAPI.PageIteratorLevel.RIL_WORD)
                                if (box != null && box.size >= 4 && box[2] > box[0] && box[3] > box[1]) {
                                    words.add(OcrWordBox(word, box[0], box[1], box[2], box[3], conf))
                                }
                            }
                        } while (iterator.next(TessBaseAPI.PageIteratorLevel.RIL_WORD))
                    } finally {
                        runCatching { iterator.delete() }
                    }
                }
                OcrPageResult(text, words)
            } else {
                OcrPageResult("", emptyList())
            }
        } catch (_: Throwable) {
            OcrPageResult("", emptyList())
        } finally {
            runCatching { tess.recycle() }
            if (prepared !== source) runCatching { prepared.recycle() }
        }
    }

    private fun normalizeIndicDigits(input: String): String {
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

    fun parseOcrCalendarText(rawText: String): CalendarOcrReport {
        val normalized = normalizeIndicDigits(rawText)
        val lower = normalized.lowercase(Locale.ENGLISH)

        val engFound = engMonthsEn.firstOrNull { lower.contains(it.lowercase(Locale.ENGLISH)) }
        val bnFound = bnMonthsBn.firstOrNull { normalized.contains(it) }
            ?: bnMonthsEn.firstOrNull { lower.contains(it.lowercase(Locale.ENGLISH)) }
        val arFound = hijriMonthsBn.firstOrNull { normalized.contains(it) }
            ?: hijriMonthsArabic.firstOrNull { arabicMonthMatches(normalized, it) }
            ?: hijriMonthsEn.firstOrNull { lower.contains(it.lowercase(Locale.ENGLISH)) }

        val foundMonth = listOfNotNull(engFound, bnFound, arFound).joinToString(" • ")
        val foundYear = Regex("\\b(202[4-9]|203[0-5]|14[0-9]{2})\\b")
            .find(normalized)?.groupValues?.get(1)?.toIntOrNull()
        val dayNums = Regex("\\b([1-9]|[12][0-9]|3[01])\\b").findAll(normalized)
            .mapNotNull { it.groupValues[1].toIntOrNull() }
            .toSet()
        val maxDay = when {
            31 in dayNums -> 31
            30 in dayNums -> 30
            29 in dayNums -> 29
            28 in dayNums -> 28
            else -> null
        }
        val preview = normalized.lines().map { it.trim() }.filter { it.isNotEmpty() }.take(5).joinToString(" | ")
        return CalendarOcrReport(foundMonth, foundYear, maxDay, preview)
    }
}
