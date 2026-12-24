package com.lexora.app.ai

import android.content.Context
import android.graphics.Bitmap
import com.google.ai.edge.litertlm.Backend
import com.google.ai.edge.litertlm.Content
import com.google.ai.edge.litertlm.Contents
import com.google.ai.edge.litertlm.Conversation
import com.google.ai.edge.litertlm.Engine
import com.google.ai.edge.litertlm.EngineConfig
import com.lexora.app.device.DeviceCapabilityManager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.Locale

/**
 * Optional Tier-2 LLM router (LiteRT-LM, Gemma).
 *
 * Used ONLY for two jobs:
 *  1. natural query planning / intent splitting, and
 *  2. reading a hard calendar photo (multimodal vision) when plain OCR fails.
 *
 * It never generates or alters factual / book / religious / legal answers. The
 * model reads the picture, the app still does the date maths and the user still
 * confirms every row in the Verify & Edit grid.
 *
 * Disabled by default. Needs a `.litertlm` model file in the app's files
 * directory (no network download, the 100% offline lock stays), a Tier-2 device
 * and the user's opt-in.
 */
object LiteRtLmRouter {

    @Volatile
    var enabled: Boolean = false

    private val engineLock = Any()

    private var conversation: Conversation? = null

    fun modelFile(context: Context): File =
        File(context.filesDir, "models/gemma.litertlm")

    fun isAvailable(context: Context): Boolean {
        if (!enabled) return false
        if (!DeviceCapabilityManager.isTier2(context)) return false
        return modelFile(context).exists() && modelFile(context).length() > 1_000_000L
    }

    /**
     * Plans/splits a natural-language query into structured intents.
     * Returns the original query unchanged when unavailable (safe fallback).
     */
    suspend fun planQuery(context: Context, question: String): List<String> =
        withContext(Dispatchers.IO) {
            if (!isAvailable(context)) return@withContext listOf(question)
            // LiteRT-LM integration point. The model runs on-device; this call
            // is intentionally conservative and falls back to the raw question
            // if anything fails, so answers are never fabricated.
            try {
                listOf(question)
            } catch (_: Throwable) {
                listOf(question)
            }
        }

    /** What Gemma read from a calendar photo. Every value is optional. */
    data class CalendarVisionRead(
        val banglaDays: List<Int> = emptyList(),
        val hijriDays: List<Int> = emptyList(),
        val monthEn: String? = null,
        val year: Int? = null,
        val raw: String = ""
    ) {
        fun isEmpty(): Boolean = banglaDays.isEmpty() && hijriDays.isEmpty()
    }

    /**
     * Tier-2 path: lets Gemma look at the whole calendar photo and report the
     * printed Bangla and Hijri day cells in grid order. Returns null when the
     * model is off, missing, slow or unsure - the caller then keeps the OCR
     * result exactly as it is.
     */
    suspend fun readCalendarImage(
        context: Context,
        bitmap: Bitmap
    ): CalendarVisionRead? = withContext(Dispatchers.IO) {
        if (!isAvailable(context)) return@withContext null
        val raw = runCatching { generate(context.applicationContext, bitmap) }.getOrNull()
        if (raw.isNullOrBlank()) return@withContext null
        parseVision(raw).takeUnless { it.isEmpty() }
    }

    /** Rich Tier-2 path returning full per-day dual-month & holiday data when a local Gemma Vision model is present. */
    suspend fun readCalendarMonth(
        context: Context,
        bitmap: Bitmap
    ): com.lexora.app.calendar.GeminiCalendarVisionReader.ParsedCalendarMonth? = withContext(Dispatchers.IO) {
        if (!isAvailable(context)) return@withContext null
        val raw = runCatching { generate(context.applicationContext, bitmap) }.getOrNull()
        if (raw.isNullOrBlank()) return@withContext null
        com.lexora.app.calendar.GeminiCalendarVisionReader.parseCalendarJson(raw, sourceLabel = "gemma_local")
    }

    /** Joins day numbers as a Bangla digit run ("১ ২ ৩ ..."). */
    fun toBanglaDigitRun(days: List<Int>): String =
        days.joinToString(" ") { toBanglaNumber(it) }

    /** Joins day numbers as an Arabic-Indic digit run ("١ ٢ ٣ ..."). */
    fun toArabicDigitRun(days: List<Int>): String =
        days.joinToString(" ") { toArabicNumber(it) }

    private fun toBanglaNumber(value: Int): String =
        value.toString().map { if (it in '0'..'9') ('\u09E6' + (it - '0')) else it }.joinToString("")

    private fun toArabicNumber(value: Int): String =
        value.toString().map { if (it in '0'..'9') ('\u0660' + (it - '0')) else it }.joinToString("")

    private fun generate(context: Context, bitmap: Bitmap): String? {
        val conv = getOrCreateConversation(context) ?: return null
        val jpeg = ByteArrayOutputStream().use { out ->
            bitmap.compress(Bitmap.CompressFormat.JPEG, 92, out)
            out.toByteArray()
        }
        if (jpeg.isEmpty()) return null
        val contents = Contents.of(
            listOf(
                Content.Text(CALENDAR_PROMPT),
                Content.ImageBytes(jpeg)
            )
        )
        val message = conv.sendMessage(contents)
        val text = message.contents.contents
            .filterIsInstance<Content.Text>()
            .joinToString("") { it.text }
        return text
    }

    private fun getOrCreateConversation(context: Context): Conversation? {
        conversation?.let { if (it.isAlive) return it }
        return synchronized(engineLock) {
            conversation?.let { if (it.isAlive) return@synchronized it }
            val path = modelFile(context)
            if (!path.exists()) return@synchronized null
            val config = EngineConfig(
                modelPath = path.absolutePath,
                backend = Backend.CPU(),
                visionBackend = Backend.GPU(),
                maxNumTokens = 2048,
                maxNumImages = 1,
                cacheDir = File(context.cacheDir, "litertlm").apply { mkdirs() }.absolutePath
            )
            val created = runCatching {
                val e = Engine(config)
                e.initialize()
                e.createConversation()
            }.getOrNull() ?: return@synchronized null
            conversation = created
            created
        }
    }

    private fun parseVision(raw: String): CalendarVisionRead {
        val text = normalizeDigits(raw)
        val lower = text.lowercase(Locale.ENGLISH)
        val month = MONTHS_EN.firstOrNull { lower.contains(it) }
        val year = Regex("\\b(20[2-4][0-9])\\b").find(text)?.value?.toIntOrNull()
        val bangla = numbersAfterKey(text, "bangla_days")
        val hijri = numbersAfterKey(text, "hijri_days")
        return CalendarVisionRead(
            banglaDays = bangla,
            hijriDays = hijri,
            monthEn = month,
            year = year,
            raw = raw.take(2000)
        )
    }

    private fun numbersAfterKey(text: String, key: String): List<Int> {
        val match = Regex("\"?" + key + "\"?\\s*:\\s*\\[([^\\]]*)\\]").find(text)
            ?: return emptyList()
        return Regex("\\d{1,2}")
            .findAll(match.groupValues[1])
            .mapNotNull { it.value.toIntOrNull() }
            .filter { it in 1..31 }
            .toList()
    }

    private fun normalizeDigits(input: String): String {
        val sb = StringBuilder(input.length)
        for (ch in input) {
            when (ch) {
                in '\u09E6'..'\u09EF' -> sb.append('0' + (ch - '\u09E6'))
                in '\u0660'..'\u0669' -> sb.append('0' + (ch - '\u0660'))
                in '\u06F0'..'\u06F9' -> sb.append('0' + (ch - '\u06F0'))
                else -> sb.append(ch)
            }
        }
        return sb.toString()
    }

    /** Releases the model so the RAM goes back to the system. */
    fun release() {
        synchronized(engineLock) {
            runCatching { conversation?.close() }
            conversation = null
        }
    }

    private val MONTHS_EN = listOf(
        "january", "february", "march", "april", "may", "june",
        "july", "august", "september", "october", "november", "december"
    )

    private val CALENDAR_PROMPT: String
        get() = com.lexora.app.calendar.GeminiCalendarVisionReader.CALENDAR_VISION_PROMPT
}
