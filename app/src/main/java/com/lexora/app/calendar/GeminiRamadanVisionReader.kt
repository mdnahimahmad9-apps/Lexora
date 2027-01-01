package com.lexora.app.calendar

import android.content.Context
import android.graphics.Bitmap
import android.util.Base64
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.time.LocalDate
import java.util.Locale

/**
 * Gemini Vision reader for Ramadan Sehri & Iftar schedules.
 *
 * Reuses the user's encrypted Gemini API key from [GeminiCalendarVisionReader].
 * Only used during photo/PDF import; once saved into [RamadanCalendarEngine],
 * all Q&A and reminders run 100% offline.
 */
object GeminiRamadanVisionReader {

    sealed class VisionResult {
        data class Success(val days: List<RamadanDay>, val modelUsed: String) : VisionResult()
        data class Error(val messageBn: String, val messageEn: String) : VisionResult()
    }

    fun geminiPromptForRamadan(yearHint: Int = LocalDate.now().year): String = """
Extract every Ramadan day's Sehri and Iftar time from this Ramadan calendar image into STRICT JSON only (no markdown, no explanation).

Required JSON schema:
{
  "days": [
    {
      "day": 1,
      "date": "$yearHint-02-19",
      "sehri": "05:12",
      "iftar": "17:58"
    }
  ]
}

Rules:
1. "day" is the Ramadan day number (1 to 30).
2. "date" MUST be ISO format YYYY-MM-DD. Convert Bengali/Arabic digits to ASCII. If the year is not printed, use $yearHint.
3. "sehri" is the Sehri end time (সাহরির শেষ সময় / সাদিক) in 24-hour HH:mm format (e.g. "05:12").
4. "iftar" is the Iftar time (ইফতারের সময়) in 24-hour HH:mm format (evening times MUST be 16:xx–19:xx, e.g. 6:05 PM -> "18:05").
5. Do NOT include Fajr time as Iftar; pick the actual Iftar column.
6. Include ALL rows visible in the image (up to 30 days). Return ONLY valid JSON.
""".trimIndent()

    fun readRamadanImage(
        context: Context,
        bitmap: Bitmap,
        yearHint: Int = LocalDate.now().year
    ): VisionResult {
        val apiKey = GeminiCalendarVisionReader.getApiKey(context)
        if (apiKey.isBlank()) {
            return VisionResult.Error(
                "Gemini API Key সেট করা নেই",
                "Gemini API Key is not configured"
            )
        }
        val preferred = GeminiCalendarVisionReader.getModelId(context)
        val models = linkedSetOf(
            preferred,
            GeminiCalendarVisionReader.DEFAULT_MODEL,
            GeminiCalendarVisionReader.FALLBACK_MODEL
        ).filter { it.isNotBlank() }

        val jpegBytes = encodeJpeg(bitmap) ?: return VisionResult.Error(
            "ছবি এনকোড করা যায়নি",
            "Could not encode image"
        )
        val base64 = Base64.encodeToString(jpegBytes, Base64.NO_WRAP)
        val prompt = geminiPromptForRamadan(yearHint)

        var lastErr = ""
        for (model in models) {
            val (ok, bodyOrErr) = callGeminiGenerateContent(apiKey, model, prompt, base64)
            if (!ok) {
                lastErr = bodyOrErr
                continue
            }
            val parsed = parseRamadanJson(bodyOrErr)
            if (parsed.isNotEmpty()) {
                if (model != preferred) GeminiCalendarVisionReader.saveModelId(context, model)
                return VisionResult.Success(parsed, model)
            }
            lastErr = "Empty JSON days from $model"
        }

        val discovered = GeminiCalendarVisionReader.discoverAvailableVisionModels(apiKey)
            .filter { it !in models }
        for (model in discovered) {
            val (ok, bodyOrErr) = callGeminiGenerateContent(apiKey, model, prompt, base64)
            if (!ok) {
                lastErr = bodyOrErr
                continue
            }
            val parsed = parseRamadanJson(bodyOrErr)
            if (parsed.isNotEmpty()) {
                GeminiCalendarVisionReader.saveModelId(context, model)
                return VisionResult.Success(parsed, model)
            }
            lastErr = "Empty JSON days from $model"
        }

        return VisionResult.Error(
            "Gemini থেকে রমজান সময়সূচি পড়া যায়নি ($lastErr)",
            "Could not parse Ramadan schedule from Gemini ($lastErr)"
        )
    }

    fun parseRamadanJson(raw: String): List<RamadanDay> {
        val cleaned = extractJsonPayload(raw)
        if (cleaned.isBlank()) return emptyList()
        return runCatching {
            val arr: JSONArray = if (cleaned.startsWith("[")) {
                JSONArray(cleaned)
            } else {
                val obj = JSONObject(cleaned)
                obj.optJSONArray("days")
                    ?: obj.optJSONArray("schedule")
                    ?: obj.optJSONArray("ramadan")
                    ?: JSONArray()
            }
            val out = ArrayList<RamadanDay>(arr.length())
            for (i in 0 until arr.length()) {
                val o = arr.optJSONObject(i) ?: continue
                val iso = RamadanCalendarEngine.normalizeIndicDigits(
                    o.optString("date").ifBlank { o.optString("iso") }
                ).trim()
                if (!RamadanCalendarEngine.isIsoDate(iso)) continue
                val dayNum = o.optInt("day", o.optInt("ramadanDay", 0)).coerceIn(0, 30)
                val sehriRaw = o.optString("sehri").ifBlank { o.optString("seheri") }.ifBlank { o.optString("suhoor") }
                val iftarRaw = o.optString("iftar").ifBlank { o.optString("iftari") }
                var sehri = RamadanCalendarEngine.normalizeTimeOrEmpty(sehriRaw)
                var iftar = RamadanCalendarEngine.normalizeTimeOrEmpty(iftarRaw)
                // Ensure evening Iftar is PM (16..20) if model returned 12h morning digit like 06:05
                iftar = ensureEveningIftar(iftar)
                sehri = ensureMorningSehri(sehri)
                if (sehri.isNotBlank() || iftar.isNotBlank()) {
                    out.add(RamadanDay(dayNum, iso, sehri, iftar))
                }
            }
            out.sortedBy { it.isoDate }
        }.getOrDefault(emptyList())
    }

    private fun ensureMorningSehri(hhmm: String): String {
        val t = RamadanCalendarEngine.parseTimeToLocalTime(hhmm) ?: return hhmm
        if (t.hour in 14..18) {
            return String.format(Locale.US, "%02d:%02d", t.hour - 12, t.minute)
        }
        return String.format(Locale.US, "%02d:%02d", t.hour, t.minute)
    }

    private fun ensureEveningIftar(hhmm: String): String {
        val t = RamadanCalendarEngine.parseTimeToLocalTime(hhmm) ?: return hhmm
        if (t.hour in 4..8) {
            return String.format(Locale.US, "%02d:%02d", t.hour + 12, t.minute)
        }
        return String.format(Locale.US, "%02d:%02d", t.hour, t.minute)
    }

    private fun extractJsonPayload(raw: String): String {
        var s = raw.trim()
        if (s.startsWith("```")) {
            s = s.removePrefix("```json").removePrefix("```JSON").removePrefix("```")
            val end = s.lastIndexOf("```")
            if (end >= 0) s = s.substring(0, end)
            s = s.trim()
        }
        val firstBrace = s.indexOf('{')
        val firstBracket = s.indexOf('[')
        val start = listOf(firstBrace, firstBracket).filter { it >= 0 }.minOrNull() ?: return s
        val isArr = start == firstBracket
        val end = if (isArr) s.lastIndexOf(']') else s.lastIndexOf('}')
        return if (end > start) s.substring(start, end + 1).trim() else s
    }

    private fun encodeJpeg(bitmap: Bitmap): ByteArray? = runCatching {
        val safe = CalendarOcrUtils.downscale(bitmap, 1600)
        val baos = ByteArrayOutputStream(256 * 1024)
        safe.compress(Bitmap.CompressFormat.JPEG, 88, baos)
        baos.toByteArray()
    }.getOrNull()

    private fun callGeminiGenerateContent(
        apiKey: String,
        model: String,
        prompt: String,
        base64Jpeg: String
    ): Pair<Boolean, String> {
        var conn: HttpURLConnection? = null
        return try {
            val endpoint = "https://generativelanguage.googleapis.com/v1beta/models/$model:generateContent?key=$apiKey"
            conn = (URL(endpoint).openConnection() as HttpURLConnection).apply {
                requestMethod = "POST"
                connectTimeout = 20_000
                readTimeout = 45_000
                doOutput = true
                setRequestProperty("Content-Type", "application/json; charset=UTF-8")
            }
            val payload = JSONObject().apply {
                put("contents", JSONArray().put(JSONObject().apply {
                    put("parts", JSONArray()
                        .put(JSONObject().put("text", prompt))
                        .put(JSONObject().put("inlineData", JSONObject().apply {
                            put("mimeType", "image/jpeg")
                            put("data", base64Jpeg)
                        }))
                    )
                }))
                put("generationConfig", JSONObject().apply {
                    put("temperature", 0.1)
                    put("responseMimeType", "application/json")
                })
            }
            conn.outputStream.use { os ->
                os.write(payload.toString().toByteArray(Charsets.UTF_8))
            }
            val code = conn.responseCode
            val stream = if (code in 200..299) conn.inputStream else conn.errorStream
            val text = stream?.bufferedReader()?.readText().orEmpty()
            if (code !in 200..299) {
                return false to "HTTP $code"
            }
            val root = JSONObject(text)
            val cand = root.optJSONArray("candidates")?.optJSONObject(0)
            val parts = cand?.optJSONObject("content")?.optJSONArray("parts")
            val out = buildString {
                if (parts != null) {
                    for (i in 0 until parts.length()) {
                        append(parts.optJSONObject(i)?.optString("text").orEmpty())
                    }
                }
            }.trim()
            if (out.isBlank()) false to "Empty response" else true to out
        } catch (e: Exception) {
            false to (e.message ?: "Network error")
        } finally {
            runCatching { conn?.disconnect() }
        }
    }
}
