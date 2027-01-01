package com.lexora.app.calendar

import android.content.Context
import android.graphics.Bitmap
import android.util.Base64
import com.lexora.app.security.LexoraHardwareCrypto
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.time.DayOfWeek
import java.time.LocalDate
import java.time.YearMonth
import java.util.Locale

/**
 * Gemini Vision calendar reader + strict structured JSON parser.
 *
 * Uses the user's OWN Gemini API key (encrypted on-device via [LexoraHardwareCrypto])
 * strictly when importing a calendar photo/PDF. Once saved into [ApexCalendarEngine]
 * SQLite, all date/weekday/month/holiday Q&A runs 100% offline with zero API calls.
 *
 * Also supports pasting JSON returned by the regular Gemini app (even without an API key).
 */
object GeminiCalendarVisionReader {

    private const val PREFS_NAME = "lexora_gemini_calendar_prefs"
    private const val KEY_API_KEY_ENC = "gemini_api_key_enc"
    private const val KEY_MODEL_ID = "gemini_model_id"

    const val DEFAULT_MODEL = "gemini-2.5-flash"
    const val FALLBACK_MODEL = "gemini-2.0-flash"

    data class ParsedCalendarDay(
        val engDay: Int,
        val bnDay: Int?,
        val bnMonth: String?,
        val bnYear: Int?,
        val hijriDay: Int?,
        val hijriMonth: String?,
        val hijriYear: Int?,
        val isHoliday: Boolean = false,
        val holidayName: String? = null
    )

    data class ParsedCalendarMonth(
        val engYear: Int,
        val engMonth: Int,
        val engDaysInMonth: Int,
        val bnMonths: List<String>,
        val hijriMonths: List<String>,
        val days: List<ParsedCalendarDay>,
        val sourceLabel: String = "gemini"
    ) {
        fun toDayInfos(): List<ApexCalendarEngine.DayInfo> {
            val out = ArrayList<ApexCalendarEngine.DayInfo>(days.size)
            for (d in days) {
                val localDate = runCatching { LocalDate.of(engYear, engMonth, d.engDay) }.getOrNull() ?: continue
                val javaDate = java.util.GregorianCalendar(engYear, engMonth - 1, d.engDay).time
                val base = ApexCalendarEngine.compute(javaDate)

                val bnIdx = ApexCalendarEngine.banglaMonthIndexOf(d.bnMonth)
                val hijIdx = ApexCalendarEngine.hijriMonthIndexOf(d.hijriMonth)
                out.add(
                    base.copy(
                        banglaDay = d.bnDay?.takeIf { it in 1..31 } ?: base.banglaDay,
                        banglaMonth = if (bnIdx >= 0) ApexCalendarEngine.BN_MONTHS[bnIdx] else (d.bnMonth?.takeIf { it.isNotBlank() } ?: base.banglaMonth),
                        banglaMonthEn = if (bnIdx >= 0) ApexCalendarEngine.BN_MONTHS_EN[bnIdx] else base.banglaMonthEn,
                        banglaYear = d.bnYear?.takeIf { it in 1300..1600 } ?: base.banglaYear,
                        hijriDay = d.hijriDay?.takeIf { it in 1..30 } ?: base.hijriDay,
                        hijriMonth = if (hijIdx >= 0) ApexCalendarEngine.HIJRI_MONTHS_BN[hijIdx] else (d.hijriMonth?.takeIf { it.isNotBlank() } ?: base.hijriMonth),
                        hijriMonthEn = if (hijIdx >= 0) ApexCalendarEngine.HIJRI_MONTHS_EN[hijIdx] else base.hijriMonthEn,
                        hijriYear = d.hijriYear?.takeIf { it in 1300..1600 } ?: base.hijriYear,
                        isHoliday = d.isHoliday,
                        holidayName = d.holidayName?.trim()?.takeIf { it.isNotEmpty() },
                        source = ApexCalendarEngine.SOURCE_VERIFIED
                    )
                )
            }
            return out.sortedBy { it.gregorianDay }
        }

        fun toTripleOverrides(): Map<String, CustomDateOverride> {
            val out = LinkedHashMap<String, CustomDateOverride>(days.size)
            for (d in days) {
                val localDate = runCatching { LocalDate.of(engYear, engMonth, d.engDay) }.getOrNull() ?: continue
                val iso = localDate.toString()
                out[iso] = CustomDateOverride(
                    isoDate = iso,
                    engDaysInMonth = engDaysInMonth,
                    bnDay = d.bnDay?.takeIf { it in 1..31 },
                    bnMonth = d.bnMonth,
                    bnYear = d.bnYear,
                    arDay = d.hijriDay?.takeIf { it in 1..30 },
                    arMonth = d.hijriMonth,
                    arYear = d.hijriYear
                )
            }
            return out
        }
    }

    sealed class VisionResult {
        data class Success(val month: ParsedCalendarMonth, val modelUsed: String) : VisionResult()
        data class Error(val messageBn: String, val messageEn: String) : VisionResult()
    }

    fun hasApiKey(context: Context): Boolean = getApiKey(context).isNotBlank()

    fun getApiKey(context: Context): String {
        val sp = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val enc = sp.getString(KEY_API_KEY_ENC, null) ?: return ""
        if (enc.isBlank()) return ""
        return runCatching { LexoraHardwareCrypto.decrypt(context.applicationContext, enc) }
            .getOrDefault("")
            .trim()
    }

    fun saveApiKey(context: Context, apiKey: String) {
        val appCtx = context.applicationContext
        val sp = appCtx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val clean = apiKey.trim()
        if (clean.isEmpty()) {
            sp.edit().remove(KEY_API_KEY_ENC).apply()
            return
        }
        val enc = runCatching { LexoraHardwareCrypto.encrypt(appCtx, clean) }.getOrDefault(clean)
        sp.edit().putString(KEY_API_KEY_ENC, enc).apply()
    }

    fun getModelId(context: Context): String {
        val sp = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val saved = sp.getString(KEY_MODEL_ID, DEFAULT_MODEL)?.trim()?.takeIf { it.isNotEmpty() } ?: DEFAULT_MODEL
        return if (saved == "gemini-3.8-flash" || saved == "gemini-3.5-flash-lite") DEFAULT_MODEL else saved
    }

    fun saveModelId(context: Context, modelId: String) {
        val sp = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val clean = modelId.trim().ifEmpty { DEFAULT_MODEL }
        sp.edit().putString(KEY_MODEL_ID, clean).apply()
    }

    /** Calls Gemini Vision API with a calendar image and parses the structured JSON response. */
    suspend fun readCalendarBitmap(
        context: Context,
        bitmap: Bitmap
    ): VisionResult = withContext(Dispatchers.IO) {
        val apiKey = getApiKey(context)
        if (apiKey.isBlank()) {
            return@withContext VisionResult.Error(
                "Gemini API Key সেট করা নেই।",
                "Gemini API key is not configured."
            )
        }
        val scaled = CalendarOcrUtils.downscale(bitmap, maxDim = 2048)
        val jpegBytes = ByteArrayOutputStream().use { out ->
            scaled.compress(Bitmap.CompressFormat.JPEG, 92, out)
            out.toByteArray()
        }
        if (scaled !== bitmap) runCatching { scaled.recycle() }
        if (jpegBytes.isEmpty()) {
            return@withContext VisionResult.Error(
                "ছবি এনকোড করা যায়নি।",
                "Failed to encode image."
            )
        }
        val base64Image = Base64.encodeToString(jpegBytes, Base64.NO_WRAP)
        val preferred = getModelId(context)
        val initialModels = linkedSetOf(preferred, DEFAULT_MODEL, FALLBACK_MODEL)
            .filter { it.isNotBlank() }

        var lastError = ""
        var sawNotFound = false
        for (model in initialModels) {
            val (code, body) = postGenerateContent(apiKey, model, base64Image)
            if (code in 200..299) {
                val text = extractResponseText(body)
                val parsed = parseCalendarJson(text, sourceLabel = "gemini:$model")
                if (parsed != null && parsed.days.isNotEmpty()) {
                    if (model != preferred) saveModelId(context, model)
                    return@withContext VisionResult.Success(parsed, model)
                }
                lastError = "Invalid JSON from $model"
                continue
            }
            lastError = "HTTP $code from $model"
            if (code == 404) sawNotFound = true
            if (code == 400 || code == 401 || code == 403) {
                val detail = extractApiErrorMessage(body)
                return@withContext VisionResult.Error(
                    "Gemini API কী বা রিকোয়েস্টে সমস্যা ($code)${if (detail.isNotBlank()) ": $detail" else ""}",
                    "Gemini API error ($code)${if (detail.isNotBlank()) ": $detail" else ""}"
                )
            }
        }

        // Auto-discover available vision models for this API key if initial models failed (e.g. HTTP 404)
        if (sawNotFound || lastError.isNotBlank()) {
            val discovered = discoverAvailableVisionModels(apiKey)
                .filter { it !in initialModels }
            for (model in discovered) {
                val (code, body) = postGenerateContent(apiKey, model, base64Image)
                if (code in 200..299) {
                    val text = extractResponseText(body)
                    val parsed = parseCalendarJson(text, sourceLabel = "gemini:$model")
                    if (parsed != null && parsed.days.isNotEmpty()) {
                        saveModelId(context, model)
                        return@withContext VisionResult.Success(parsed, model)
                    }
                    lastError = "Invalid JSON from $model"
                    continue
                }
                lastError = "HTTP $code from $model"
            }
        }

        VisionResult.Error(
            "Gemini থেকে সঠিক ক্যালেন্ডার তথ্য পাওয়া যায়নি ($lastError)।",
            "Could not extract calendar from Gemini ($lastError)."
        )
    }

    /**
     * Queries Google Gemini `models.list` for [apiKey] and returns vision-capable
     * `generateContent` model IDs ordered from best to fallback.
     */
    fun discoverAvailableVisionModels(apiKey: String): List<String> {
        if (apiKey.isBlank()) return emptyList()
        return runCatching {
            val url = URL("https://generativelanguage.googleapis.com/v1beta/models?key=$apiKey")
            val conn = (url.openConnection() as HttpURLConnection).apply {
                requestMethod = "GET"
                connectTimeout = 10_000
                readTimeout = 10_000
            }
            val code = conn.responseCode
            if (code !in 200..299) return emptyList()
            val body = conn.inputStream.bufferedReader().use { it.readText() }
            rankDiscoveredModels(body)
        }.getOrDefault(emptyList())
    }

    internal fun rankDiscoveredModels(modelsListJson: String): List<String> {
        val root = runCatching { JSONObject(modelsListJson) }.getOrNull() ?: return emptyList()
        val arr = root.optJSONArray("models") ?: return emptyList()
        val candidates = ArrayList<String>()
        for (i in 0 until arr.length()) {
            val obj = arr.optJSONObject(i) ?: continue
            val rawName = obj.optString("name", "").trim()
            val id = rawName.removePrefix("models/").trim()
            if (id.isEmpty()) continue
            val lower = id.lowercase(Locale.ROOT)
            if (!lower.startsWith("gemini-")) continue
            if (lower.contains("embedding") || lower.contains("imagen") ||
                lower.contains("veo") || lower.contains("tts") ||
                lower.contains("aqa") || lower.contains("robotics")
            ) {
                continue
            }
            val methods = obj.optJSONArray("supportedGenerationMethods") ?: continue
            var supportsGenerate = false
            for (m in 0 until methods.length()) {
                if (methods.optString(m) == "generateContent") {
                    supportsGenerate = true
                    break
                }
            }
            if (supportsGenerate) candidates.add(id)
        }
        return candidates.sortedByDescending { scoreVisionModel(it) }
    }

    private fun scoreVisionModel(modelId: String): Int {
        val lower = modelId.lowercase(Locale.ROOT)
        var score = 0
        if (lower.contains("flash")) score += 1000
        else if (lower.contains("pro")) score += 500
        if (!lower.contains("lite")) score += 100
        if (!lower.contains("exp") && !lower.contains("preview") && !lower.contains("thinking")) {
            score += 50
        }
        val verMatch = Regex("gemini-(\\d+)(?:\\.(\\d+))?").find(lower)
        if (verMatch != null) {
            val major = verMatch.groupValues[1].toIntOrNull() ?: 0
            val minor = verMatch.groupValues[2].toIntOrNull() ?: 0
            score += major * 20 + minor * 2
        }
        return score
    }

    private fun postGenerateContent(apiKey: String, model: String, base64Jpeg: String): Pair<Int, String> {
        val endpoint = "https://generativelanguage.googleapis.com/v1beta/models/$model:generateContent"
        val payload = JSONObject().apply {
            put("contents", JSONArray().apply {
                put(JSONObject().apply {
                    put("parts", JSONArray().apply {
                        put(JSONObject().put("text", CALENDAR_VISION_PROMPT))
                        put(JSONObject().put("inline_data", JSONObject().apply {
                            put("mime_type", "image/jpeg")
                            put("data", base64Jpeg)
                        }))
                    })
                })
            })
            put("generationConfig", JSONObject().apply {
                put("temperature", 0.0)
                put("responseMimeType", "application/json")
            })
        }.toString()

        var conn: HttpURLConnection? = null
        return try {
            conn = (URL(endpoint).openConnection() as HttpURLConnection).apply {
                requestMethod = "POST"
                doOutput = true
                connectTimeout = 20_000
                readTimeout = 60_000
                setRequestProperty("Content-Type", "application/json; charset=UTF-8")
                setRequestProperty("x-goog-api-key", apiKey)
            }
            conn.outputStream.use { out ->
                out.write(payload.toByteArray(Charsets.UTF_8))
            }
            val code = conn.responseCode
            val stream = if (code in 200..299) conn.inputStream else conn.errorStream
            val body = stream?.bufferedReader(Charsets.UTF_8)?.use { it.readText() }.orEmpty()
            code to body
        } catch (t: Throwable) {
            0 to (t.message ?: t.javaClass.simpleName)
        } finally {
            conn?.disconnect()
        }
    }

    private fun extractResponseText(responseJson: String): String {
        return runCatching {
            val root = JSONObject(responseJson)
            val candidates = root.optJSONArray("candidates") ?: return ""
            if (candidates.length() == 0) return ""
            val content = candidates.getJSONObject(0).optJSONObject("content") ?: return ""
            val parts = content.optJSONArray("parts") ?: return ""
            buildString {
                for (i in 0 until parts.length()) {
                    val t = parts.getJSONObject(i).optString("text", "")
                    if (t.isNotEmpty()) append(t)
                }
            }
        }.getOrDefault("")
    }

    private fun extractApiErrorMessage(errorJson: String): String =
        runCatching {
            JSONObject(errorJson).optJSONObject("error")?.optString("message", "").orEmpty().take(160)
        }.getOrDefault("")

    /**
     * Strict pure-Kotlin JSON parser for Gemini calendar output (or pasted JSON from the Gemini app).
     * Never invents missing dates or alters printed Bangla/Hijri numbers.
     */
    fun parseCalendarMonthsJson(rawText: String, sourceLabel: String = "gemini"): List<ParsedCalendarMonth> {
        val cleaned = stripCodeFences(rawText).trim()
        if (cleaned.isBlank()) return emptyList()
        val out = ArrayList<ParsedCalendarMonth>()
        if (cleaned.startsWith("[")) {
            val arr = runCatching { JSONArray(cleaned) }.getOrNull()
            if (arr != null) {
                for (i in 0 until arr.length()) {
                    val obj = arr.optJSONObject(i) ?: continue
                    parseCalendarJson(obj.toString(), sourceLabel)?.let { out.add(it) }
                }
                if (out.isNotEmpty()) return out
            }
        }
        val rootObj = runCatching { JSONObject(cleaned) }.getOrNull()
        val monthsArr = rootObj?.optJSONArray("months")
        if (monthsArr != null) {
            for (i in 0 until monthsArr.length()) {
                val obj = monthsArr.optJSONObject(i) ?: continue
                parseCalendarJson(obj.toString(), sourceLabel)?.let { out.add(it) }
            }
            if (out.isNotEmpty()) return out
        }
        parseCalendarJson(cleaned, sourceLabel)?.let { out.add(it) }
        return out
    }

    fun parseCalendarJson(rawText: String, sourceLabel: String = "gemini"): ParsedCalendarMonth? {
        val cleaned = stripCodeFences(rawText).trim()
        val jsonStr = extractOuterJsonObject(cleaned) ?: return null
        val root = runCatching { JSONObject(jsonStr) }.getOrNull() ?: return null

        val engYear = optIntFlex(root, "eng_year", "english_year", "year") ?: return null
        if (engYear !in 1990..2100) return null
        val engMonthRaw = optStringFlex(root, "eng_month", "english_month", "month")
        val engMonth = optIntFlex(root, "eng_month", "english_month", "month")
            ?.takeIf { it in 1..12 }
            ?: resolveEnglishMonth(engMonthRaw)
            ?: return null

        val actualLen = YearMonth.of(engYear, engMonth).lengthOfMonth()

        val headerBnMonths = parseMonthArray(root.optJSONArray("bn_months") ?: root.optJSONArray("bangla_months"))
            .map { normalizeBanglaMonthName(it) ?: it }
        val headerArMonths = parseMonthArray(root.optJSONArray("hijri_months") ?: root.optJSONArray("arabic_months"))
            .map { normalizeHijriMonthName(it) ?: it }

        // Optional top-level holiday list fallback: [{"day": 16, "name": "বিজয় দিবস"}]
        val holidayMap = HashMap<Int, String>()
        (root.optJSONArray("holidays"))?.let { arr ->
            for (i in 0 until arr.length()) {
                val obj = arr.optJSONObject(i) ?: continue
                val d = optIntFlex(obj, "eng_day", "day", "date") ?: continue
                val name = optStringFlex(obj, "name", "title", "holiday_name").orEmpty().trim()
                if (d in 1..actualLen && name.isNotEmpty()) holidayMap[d] = name
            }
        }

        val daysArr = root.optJSONArray("days") ?: return null
        val parsedDays = LinkedHashMap<Int, ParsedCalendarDay>()
        for (i in 0 until daysArr.length()) {
            val obj = daysArr.optJSONObject(i) ?: continue
            val engDay = optIntFlex(obj, "eng_day", "day", "date") ?: continue
            if (engDay !in 1..actualLen) continue

            val bnDay = optIntFlex(obj, "bn_day", "bangla_day")?.takeIf { it in 1..31 }
            val bnMonthRaw = optStringFlex(obj, "bn_month", "bangla_month")
            val bnMonth = normalizeBanglaMonthName(bnMonthRaw)
            val bnYear = optIntFlex(obj, "bn_year", "bangla_year")?.takeIf { it in 1300..1600 }

            val arDay = optIntFlex(obj, "hijri_day", "ar_day", "arabic_day")?.takeIf { it in 1..30 }
            val arMonthRaw = optStringFlex(obj, "hijri_month", "ar_month", "arabic_month")
            val arMonth = normalizeHijriMonthName(arMonthRaw)
            val arYear = optIntFlex(obj, "hijri_year", "ar_year", "arabic_year")?.takeIf { it in 1300..1600 }

            val holName = optStringFlex(obj, "holiday_name", "holiday")?.trim()?.takeIf {
                it.isNotEmpty() && !it.equals("null", ignoreCase = true)
            } ?: holidayMap[engDay]
            val isHol = obj.optBoolean("is_holiday", false) || !holName.isNullOrBlank() || holidayMap.containsKey(engDay)

            parsedDays[engDay] = ParsedCalendarDay(
                engDay = engDay,
                bnDay = bnDay,
                bnMonth = bnMonth,
                bnYear = bnYear,
                hijriDay = arDay,
                hijriMonth = arMonth,
                hijriYear = arYear,
                isHoliday = isHol,
                holidayName = holName
            )
        }

        if (parsedDays.isEmpty()) return null
        val sorted = parsedDays.values.sortedBy { it.engDay }
        val allBnMonths = (sorted.mapNotNull { it.bnMonth } + headerBnMonths).distinct()
        val allArMonths = (sorted.mapNotNull { it.hijriMonth } + headerArMonths).distinct()
        return ParsedCalendarMonth(
            engYear = engYear,
            engMonth = engMonth,
            engDaysInMonth = actualLen,
            bnMonths = allBnMonths,
            hijriMonths = allArMonths,
            days = sorted,
            sourceLabel = sourceLabel
        )
    }

    private fun stripCodeFences(raw: String): String {
        var s = raw.trim()
        if (s.startsWith("```")) {
            s = s.removePrefix("```json").removePrefix("```JSON").removePrefix("```").trim()
            if (s.endsWith("```")) s = s.removeSuffix("```").trim()
        }
        return s
    }

    private fun extractOuterJsonObject(text: String): String? {
        val start = text.indexOf('{')
        val end = text.lastIndexOf('}')
        if (start < 0 || end <= start) return null
        return text.substring(start, end + 1)
    }

    private fun parseMonthArray(arr: JSONArray?): List<String> {
        if (arr == null) return emptyList()
        val out = mutableListOf<String>()
        for (i in 0 until arr.length()) {
            val s = arr.optString(i, "").trim()
            if (s.isNotEmpty() && !s.equals("null", true)) out.add(s)
        }
        return out
    }

    private fun optIntFlex(obj: JSONObject, vararg keys: String): Int? {
        for (k in keys) {
            if (!obj.has(k) || obj.isNull(k)) continue
            val raw = obj.opt(k) ?: continue
            when (raw) {
                is Number -> return raw.toInt()
                is String -> {
                    val norm = normalizeDigits(raw).trim()
                    Regex("\\d+").find(norm)?.value?.toIntOrNull()?.let { return it }
                }
            }
        }
        return null
    }

    private fun optStringFlex(obj: JSONObject, vararg keys: String): String? {
        for (k in keys) {
            if (!obj.has(k) || obj.isNull(k)) continue
            val s = obj.optString(k, "").trim()
            if (s.isNotEmpty() && !s.equals("null", ignoreCase = true)) return s
        }
        return null
    }

    private fun resolveEnglishMonth(raw: String?): Int? {
        if (raw.isNullOrBlank()) return null
        val lower = raw.trim().lowercase(Locale.ENGLISH)
        val en = listOf(
            "january", "february", "march", "april", "may", "june",
            "july", "august", "september", "october", "november", "december"
        )
        en.indexOfFirst { lower.contains(it) || (it.startsWith(lower) && lower.length >= 3) }
            .takeIf { it >= 0 }?.let { return it + 1 }
        val bn = listOf(
            "জানুয়ারি", "ফেব্রুয়ারি", "মার্চ", "এপ্রিল", "মে", "জুন",
            "জুলাই", "আগস্ট", "সেপ্টেম্বর", "অক্টোবর", "নভেম্বর", "ডিসেম্বর"
        )
        bn.indexOfFirst { raw.contains(it) }.takeIf { it >= 0 }?.let { return it + 1 }
        return null
    }

    fun normalizeBanglaMonthName(raw: String?): String? {
        if (raw.isNullOrBlank()) return null
        val t = raw.trim()
        ApexCalendarEngine.BN_MONTHS.firstOrNull { t == it || t.contains(it) }?.let { return it }
        val lower = t.lowercase(Locale.ENGLISH)
        val variants = listOf(
            0 to listOf("boishakh", "baishakh", "baisakh", "বৈশাখ"),
            1 to listOf("jyoishtho", "jaishtha", "jyeshtha", "জ্যৈষ্ঠ", "জৈষ্ঠ"),
            2 to listOf("asharh", "ashar", "ashadh", "আষাঢ়", "আষাঢ়"),
            3 to listOf("srabon", "shrabon", "sraban", "shraban", "শ্রাবণ", "শ্রাবন"),
            4 to listOf("bhadro", "bhadra", "ভাদ্র"),
            5 to listOf("ashwin", "ashin", "asshin", "আশ্বিন"),
            6 to listOf("kartik", "kartick", "কার্তিক"),
            7 to listOf("ogrohayon", "agrahayan", "agrahayon", "অগ্রহায়ণ", "অগ্রহায়ণ", "অগ্রহায়ন"),
            8 to listOf("poush", "paush", "পৌষ"),
            9 to listOf("magh", "মাঘ"),
            10 to listOf("falgun", "phalgun", "ফাল্গুন"),
            11 to listOf("choitro", "chaitra", "chaitro", "চৈত্র")
        )
        for ((idx, keys) in variants) {
            if (keys.any { lower.contains(it) || t.contains(it) }) {
                return ApexCalendarEngine.BN_MONTHS[idx]
            }
        }
        return t
    }

    fun normalizeHijriMonthName(raw: String?): String? {
        if (raw.isNullOrBlank()) return null
        val t = raw.trim()
        ApexCalendarEngine.HIJRI_MONTHS_BN.firstOrNull { t == it || t.contains(it) }?.let { return it }
        val lower = t.lowercase(Locale.ENGLISH).replace("'", "").replace("-", " ")
        val variants = listOf(
            0 to listOf("muharram", "moharram", "মুহাররম", "মহররম", "محرم"),
            1 to listOf("safar", "সফর", "صفر"),
            2 to listOf("rabi al awwal", "rabiul awal", "rabiul awwal", "rabi i", "রবিউল আউয়াল", "রবিউল আউয়াল", "ربيع الأول", "ربيع الاول"),
            3 to listOf("rabi al thani", "rabiul sani", "rabius sani", "rabi ii", "রবিউস সানি", "রবিউস সানী", "ربيع الآخر", "ربيع الثاني"),
            4 to listOf("jumada al awwal", "jamadiul awal", "jumadiul awwal", "jumada i", "জমাদিউল আউয়াল", "জমাদিউল আউয়াল", "جمادى الأولى", "جمادى الاولى"),
            5 to listOf("jumada al thani", "jamadiush sani", "jumadius sani", "jamadiul sani", "jumada ii", "জমাদিউস সানি", "জমাদিউস সানী", "جمادى الآخرة", "جمادى الثانية"),
            6 to listOf("rajab", "রজব", "رجب"),
            7 to listOf("shaban", "shaaban", "শাবান", "شعبان"),
            8 to listOf("ramadan", "ramazan", "রমজান", "رمضان"),
            9 to listOf("shawwal", "শাওয়াল", "শাওয়াল", "شوال"),
            10 to listOf("dhul qadah", "zilqad", "dhu al qadah", "জিলকদ", "যিলকদ", "ذو القعدة"),
            11 to listOf("dhul hijjah", "zilhajj", "dhu al hijjah", "জিলহজ", "জিলহজ্জ", "যিলহজ্জ", "ذو الحجة")
        )
        for ((idx, keys) in variants) {
            if (keys.any { lower.contains(it) || t.contains(it) }) {
                return ApexCalendarEngine.HIJRI_MONTHS_BN[idx]
            }
        }
        return t
    }

    private fun normalizeDigits(input: String): String = buildString(input.length) {
        for (ch in input) {
            when (ch) {
                in '\u09E6'..'\u09EF' -> append('0' + (ch - '\u09E6'))
                in '\u0660'..'\u0669' -> append('0' + (ch - '\u0660'))
                in '\u06F0'..'\u06F9' -> append('0' + (ch - '\u06F0'))
                else -> append(ch)
            }
        }
    }

    /** Copyable prompt users can paste directly into the Gemini app with a calendar photo. */
    const val CALENDAR_VISION_PROMPT = """You are an expert reader of Bangladeshi triple-date calendars (English, Bangla, and Arabic/Hijri in every cell).
Inspect this calendar image carefully like a human reading every single grid box and the holiday list at the bottom/side.

Critical rules:
1. Each English month usually contains TWO Bangla months (e.g. অগ্রহায়ণ and পৌষ) and TWO Arabic/Hijri months (e.g. জমাদিউস সানি and রজব). Watch EXACTLY where the small Bangla date resets to 1 and where the small Arabic/Hijri date resets to 1, and assign the RIGHT month name and year to every individual day!
2. Do NOT guess, skip, shift, add, or subtract dates. Read strictly what is printed in each box (big number = English date, smaller numbers beside/below/corner = Bangla and Arabic/Hijri dates).
3. Include ALL red holiday cells and match their holiday names from the legend/footnote on the page (in Bangla if printed in Bangla). If a Friday/Saturday is just a regular weekend without a named holiday, mark is_holiday false unless the calendar explicitly names a special holiday.
4. Return ONLY one valid JSON object matching this exact schema (no markdown, no explanation):
{
  "eng_year": 2026,
  "eng_month": 12,
  "bn_months": ["অগ্রহায়ণ", "পৌষ"],
  "hijri_months": ["জমাদিউস সানি", "রজব"],
  "holidays": [{"eng_day": 16, "name": "বিজয় দিবস"}],
  "days": [
    {
      "eng_day": 1,
      "bn_day": 16,
      "bn_month": "অগ্রহায়ণ",
      "bn_year": 1433,
      "hijri_day": 21,
      "hijri_month": "জমাদিউস সানি",
      "hijri_year": 1448,
      "is_holiday": false,
      "holiday_name": null
    }
  ]
}
List every printed day (1 through the last day of the English month) in order."""
}
