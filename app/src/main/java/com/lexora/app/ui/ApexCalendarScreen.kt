package com.lexora.app.ui

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.speech.tts.TextToSpeech
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Checkbox
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.lexora.app.ai.LiteRtLmRouter
import com.lexora.app.calendar.ApexCalendarEngine
import com.lexora.app.calendar.CalendarOcrUtils
import com.lexora.app.calendar.CalendarQuestionAnswerer
import com.lexora.app.calendar.GeminiCalendarVisionReader
import com.lexora.app.data.LexoraPrefs
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.Calendar
import java.util.Locale

/**
 * Apex-Edge Layer 4 UI: deterministic tri-lingual calendar with:
 *  - Gemini Vision AI reader (optional, user's own encrypted API key)
 *  - Paste JSON support from the regular Gemini app
 *  - Offline grid OCR + on-device Gemma Vision fallback
 *  - Mandatory "Verify & Edit Grid" before saving dual Bangla/Hijri months & holidays
 *  - 100% offline natural-language Calendar Q&A powered by verified SQLite rows
 */
@Composable
fun ApexCalendarScreen(
    prefs: LexoraPrefs,
    palette: LexoraPalette,
    isBn: Boolean,
    tts: TextToSpeech?,
    onBack: () -> Unit,
    onOpenFullCalendar: () -> Unit = {}
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()

    var refreshTick by remember { mutableIntStateOf(0) }
    var today by remember(refreshTick) { mutableStateOf(ApexCalendarEngine.today(context)) }
    var monthCursor by remember {
        mutableStateOf(
            java.util.GregorianCalendar(today.gregorianYear, today.gregorianMonth - 1, 1)
        )
    }
    val days = remember(monthCursor.timeInMillis, refreshTick) {
        ApexCalendarEngine.monthDays(
            context,
            monthCursor.get(Calendar.YEAR),
            monthCursor.get(Calendar.MONTH)
        )
    }
    val bnMonthLabel = remember(days, isBn) {
        CalendarQuestionAnswerer.formatDualMonthHeader(
            days, { it.banglaMonth }, { it.banglaMonthEn }, { it.banglaYear }, isBn
        )
    }
    val arMonthLabel = remember(days, isBn) {
        CalendarQuestionAnswerer.formatDualMonthHeader(
            days, { it.hijriMonth }, { it.hijriMonthEn }, { it.hijriYear }, isBn
        )
    }
    val monthHolidays = remember(days) { days.filter { it.isHoliday } }
    val anyVerifiedInMonth = remember(days) { days.any { it.source == ApexCalendarEngine.SOURCE_VERIFIED } }

    val scanRows = remember { mutableStateListOf<ScannedRow>() }
    var scanMonthTitle by remember { mutableStateOf("") }
    var showVerify by remember { mutableStateOf(false) }
    var scanStatus by remember { mutableStateOf<String?>(null) }
    var isScanning by remember { mutableStateOf(false) }

    // Gemini API key & paste JSON UI state
    var hasGeminiKey by remember { mutableStateOf(GeminiCalendarVisionReader.hasApiKey(context)) }
    var showGeminiSettings by remember { mutableStateOf(false) }
    var apiKeyDraft by remember { mutableStateOf("") }
    var modelIdDraft by remember { mutableStateOf(GeminiCalendarVisionReader.getModelId(context)) }
    var showJsonPaste by remember { mutableStateOf(false) }
    var jsonDraft by remember { mutableStateOf("") }

    // Offline natural-language Q&A state
    var questionText by remember { mutableStateOf("") }
    var answerText by remember { mutableStateOf<String?>(null) }

    val loadParsedMonth: (GeminiCalendarVisionReader.ParsedCalendarMonth, String) -> Unit = { parsed, tag ->
        val rows = parsed.toDayInfos().map { d ->
            ScannedRow(
                isoDate = d.isoDate,
                gregorianDay = d.gregorianDay,
                banglaDay = d.banglaDay,
                hijriDay = d.hijriDay,
                banglaMonth = d.banglaMonth,
                banglaYear = d.banglaYear,
                hijriMonth = d.hijriMonth,
                hijriYear = d.hijriYear,
                isHoliday = d.isHoliday,
                holidayName = d.holidayName.orEmpty()
            )
        }
        scanRows.clear()
        scanRows.addAll(rows)
        monthCursor = java.util.GregorianCalendar(parsed.engYear, parsed.engMonth - 1, 1)
        val mName = if (isBn) {
            "${ApexCalendarEngine.monthNameEn(parsed.engMonth)} ${ApexCalendarEngine.bnDigits(parsed.engYear)}"
        } else {
            "${ApexCalendarEngine.monthNameEn(parsed.engMonth)} ${parsed.engYear}"
        }
        scanMonthTitle = "$mName (${rows.count { it.isHoliday }} ${tr(isBn, "টি ছুটি", "holidays")})"
        showVerify = rows.isNotEmpty()
        scanStatus = if (rows.isNotEmpty()) {
            tr(
                isBn,
                "$tag থেকে ${ApexCalendarEngine.bnDigits(rows.size)} দিন পাওয়া গেছে। মিলিয়ে নিয়ে সেভ করুন।",
                "Extracted ${rows.size} days via $tag. Review and save."
            )
        } else {
            tr(isBn, "সঠিক তারিখ পাওয়া যায়নি।", "No valid dates extracted.")
        }
    }

    val runScan: (android.net.Uri) -> Unit = { uri ->
        isScanning = true
        scanStatus = if (hasGeminiKey) {
            tr(isBn, "Gemini Vision দিয়ে ক্যালেন্ডার পড়া হচ্ছে...", "Reading calendar with Gemini Vision...")
        } else {
            tr(isBn, "ছবি বা ফাইল পড়া হচ্ছে...", "Reading photo or file...")
        }
        scope.launch {
            val outcome = withContext(Dispatchers.IO) {
                val mime = runCatching { context.contentResolver.getType(uri).orEmpty() }.getOrDefault("")
                if (mime.startsWith("text/") || mime.contains("json")) {
                    val raw = runCatching {
                        context.contentResolver.openInputStream(uri)?.bufferedReader()?.use { it.readText() }
                    }.getOrNull().orEmpty()
                    val parsedMonths = GeminiCalendarVisionReader.parseCalendarMonthsJson(raw, sourceLabel = "json_file")
                    if (parsedMonths.size > 1) return@withContext ScanOutcome.ParsedBatch(parsedMonths, "JSON")
                    if (parsedMonths.size == 1) return@withContext ScanOutcome.Parsed(parsedMonths[0], "JSON")
                }

                // 0) Multi-page PDF (e.g. 12-month calendar): render all pages and read each month
                if (mime.contains("pdf")) {
                    val pages = CalendarOcrUtils.renderPdfAllPages(context, uri, maxDim = 2048)
                    if (pages.size > 1 && GeminiCalendarVisionReader.hasApiKey(context)) {
                        val batch = ArrayList<GeminiCalendarVisionReader.ParsedCalendarMonth>(pages.size)
                        for (bmp in pages) {
                            val res = GeminiCalendarVisionReader.readCalendarBitmap(context, bmp)
                            if (res is GeminiCalendarVisionReader.VisionResult.Success) {
                                batch.add(res.month)
                            }
                            runCatching { bmp.recycle() }
                        }
                        if (batch.isNotEmpty()) {
                            return@withContext ScanOutcome.ParsedBatch(batch, "Gemini PDF (${batch.size}/${pages.size}p)")
                        }
                    }
                    pages.drop(1).forEach { runCatching { it.recycle() } }
                }

                // 1) Try raw upright bitmap with Gemini Vision first (keeps colors & tiny corner digits crisp!)
                val rawBmp = when {
                    mime.contains("pdf") -> CalendarOcrUtils.renderPdfFirstPage(context, uri, maxDim = 2048)
                    else -> CalendarOcrUtils.decodeSampled(context, uri, maxDim = 2048)
                }
                if (rawBmp != null && GeminiCalendarVisionReader.hasApiKey(context)) {
                    when (val res = GeminiCalendarVisionReader.readCalendarBitmap(context, rawBmp)) {
                        is GeminiCalendarVisionReader.VisionResult.Success -> {
                            return@withContext ScanOutcome.Parsed(res.month, "Gemini (${res.modelUsed})")
                        }
                        is GeminiCalendarVisionReader.VisionResult.Error -> {
                            // Keep going to offline fallback, remembering error for status message.
                            val gemLocal = runCatching {
                                if (LiteRtLmRouter.isAvailable(context)) {
                                    LiteRtLmRouter.readCalendarMonth(context, rawBmp)
                                } else null
                            }.getOrNull()
                            if (gemLocal != null) return@withContext ScanOutcome.Parsed(gemLocal, "Gemma Local")

                            val fallbackInput = runCatching { CalendarOcrUtils.readForScan(context, uri) }
                                .getOrDefault(CalendarOcrUtils.ScanInput("", null))
                            val rows = parseScannedMonths(
                                fallbackInput.text,
                                monthCursor.get(Calendar.YEAR),
                                monthCursor.get(Calendar.MONTH)
                            )
                            return@withContext ScanOutcome.Fallback(rows, if (isBn) res.messageBn else res.messageEn)
                        }
                    }
                }

                // 2) Try local on-device Gemma Vision if installed
                if (rawBmp != null && LiteRtLmRouter.isAvailable(context)) {
                    val localMonth = runCatching { LiteRtLmRouter.readCalendarMonth(context, rawBmp) }.getOrNull()
                    if (localMonth != null) return@withContext ScanOutcome.Parsed(localMonth, "Gemma Local")
                }

                // 3) Offline OCR fallback
                val input = runCatching { CalendarOcrUtils.readForScan(context, uri) }
                    .getOrDefault(CalendarOcrUtils.ScanInput("", null))
                val rows = parseScannedMonths(
                    input.text,
                    monthCursor.get(Calendar.YEAR),
                    monthCursor.get(Calendar.MONTH)
                )
                ScanOutcome.Fallback(rows, null)
            }
            isScanning = false
            when (outcome) {
                is ScanOutcome.Parsed -> loadParsedMonth(outcome.month, outcome.tag)
                is ScanOutcome.ParsedBatch -> {
                    outcome.months.forEach { m ->
                        ApexCalendarEngine.saveMonthDays(
                            context,
                            m.engYear,
                            m.engMonth - 1,
                            m.toDayInfos(),
                            m.sourceLabel
                        )
                    }
                    loadParsedMonth(outcome.months.first(), outcome.tag)
                    val totalHolidays = outcome.months.sumOf { m -> m.days.count { it.isHoliday } }
                    scanStatus = tr(
                        isBn,
                        "${outcome.months.size} মাসের ক্যালেন্ডার ও $totalHolidays টি ছুটি সেভ হয়েছে (${outcome.tag})।",
                        "Saved ${outcome.months.size} months & $totalHolidays holidays (${outcome.tag})."
                    )
                }
                is ScanOutcome.Fallback -> {
                    scanRows.clear()
                    scanRows.addAll(outcome.rows)
                    scanMonthTitle = "${ApexCalendarEngine.monthNameEn(monthCursor.get(Calendar.MONTH) + 1)} ${monthCursor.get(Calendar.YEAR)}"
                    showVerify = outcome.rows.isNotEmpty()
                    scanStatus = when {
                        outcome.warning != null && outcome.rows.isNotEmpty() ->
                            "${outcome.warning} • ${tr(isBn, "অফলাইন OCR ব্যবহার করা হয়েছে।", "Used offline OCR.")}"
                        outcome.warning != null -> outcome.warning
                        outcome.rows.isEmpty() -> tr(
                            isBn,
                            "তারিখ স্পষ্ট পড়া যায়নি। সঠিক ফলাফলের জন্য Gemini API Key সেট করুন অথবা JSON পেস্ট করুন।",
                            "Could not read clearly. Set a Gemini API key or paste JSON for exact accuracy."
                        )
                        else -> tr(
                            isBn,
                            "অফলাইন OCR সম্পন্ন। সংরক্ষণের আগে প্রতিটি দিন ও মাস মিলিয়ে নিন।",
                            "Offline OCR complete. Verify every day and month before saving."
                        )
                    }
                }
            }
        }
    }

    val picker = rememberLauncherForActivityResult(ActivityResultContracts.PickMultipleVisualMedia()) { uris ->
        if (uris.isEmpty()) return@rememberLauncherForActivityResult
        uris.forEach { runScan(it) }
    }
    val filePicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris ->
        if (uris.isEmpty()) return@rememberLauncherForActivityResult
        uris.forEach { runScan(it) }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 16.dp, vertical = 12.dp)
    ) {
        Text(
            tr(isBn, "অ্যাপেক্স ক্যালেন্ডার", "Apex Calendar"),
            color = palette.textPrimary,
            fontSize = 22.sp,
            fontWeight = FontWeight.ExtraBold
        )
        Text(
            tr(
                isBn,
                "Gemini Vision দিয়ে একবার স্ক্যান • তারপর ১০০% অফলাইনে সঠিক উত্তর",
                "Scan once with Gemini Vision • 100% offline exact Q&A"
            ),
            color = palette.textSecondary,
            fontSize = 12.sp
        )
        Spacer(Modifier.height(14.dp))

        // Today card
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(24.dp))
                .background(palette.glassSurface)
                .border(1.dp, palette.glassBorder, RoundedCornerShape(24.dp))
                .padding(16.dp)
        ) {
            Text(
                if (isBn) "আজ ${today.weekdayBn}" else "Today is ${today.weekdayEn}",
                color = palette.primary,
                fontWeight = FontWeight.Bold,
                fontSize = 13.sp
            )
            Spacer(Modifier.height(6.dp))
            Text(
                "${today.gregorianDay} ${ApexCalendarEngine.monthNameEn(today.gregorianMonth)} ${today.gregorianYear}",
                color = palette.textPrimary,
                fontSize = 20.sp,
                fontWeight = FontWeight.ExtraBold
            )
            Text(
                "${ApexCalendarEngine.bnDigits(today.banglaDay)} ${today.banglaMonth} ${ApexCalendarEngine.bnDigits(today.banglaYear)} বঙ্গাব্দ",
                color = palette.textPrimary,
                fontSize = 15.sp
            )
            Text(
                "${ApexCalendarEngine.bnDigits(today.hijriDay)} ${today.hijriMonth} ${ApexCalendarEngine.bnDigits(today.hijriYear)} হিজরি",
                color = palette.textPrimary,
                fontSize = 15.sp
            )
            if (today.isHoliday) {
                Spacer(Modifier.height(6.dp))
                Text(
                    "${tr(isBn, "ছুটি", "Holiday")}: ${today.holidayName?.takeIf { it.isNotBlank() } ?: tr(isBn, "নির্ধারিত ছুটি", "Marked holiday")}",
                    color = Color(0xFFFF4D6D),
                    fontSize = 13.sp,
                    fontWeight = FontWeight.Bold
                )
            }
            Spacer(Modifier.height(8.dp))
            Text(
                if (today.source == ApexCalendarEngine.SOURCE_VERIFIED) {
                    tr(isBn, "সোর্স: যাচাই করা ক্যালেন্ডার ✓", "Source: Verified calendar ✓")
                } else {
                    tr(isBn, "সোর্স: অফলাইন হিসাব", "Source: Offline calculation")
                },
                color = if (today.source == ApexCalendarEngine.SOURCE_VERIFIED) palette.primary else palette.textSecondary,
                fontSize = 10.sp
            )
        }

        Spacer(Modifier.height(14.dp))

        // Ask Calendar Q&A (100% offline from SQLite)
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(22.dp))
                .background(palette.glassSurface)
                .border(1.dp, palette.glassBorder, RoundedCornerShape(22.dp))
                .padding(14.dp)
        ) {
            Text(
                tr(isBn, "ক্যালেন্ডারকে যা খুশি জিজ্ঞেস করুন", "Ask Calendar Anything"),
                color = palette.textPrimary,
                fontWeight = FontWeight.Bold,
                fontSize = 14.sp
            )
            Text(
                tr(
                    isBn,
                    "যেমন: \"এই মাসে কিসের ছুটি?\", \"১৫ তারিখ কী বার?\", \"কোন বাংলা ও আরবি মাস চলছে?\"",
                    "e.g. \"Holidays this month?\", \"What day is 15 Dec?\", \"Which Bangla/Hijri months?\""
                ),
                color = palette.textSecondary,
                fontSize = 10.sp
            )
            Spacer(Modifier.height(8.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                OutlinedTextField(
                    value = questionText,
                    onValueChange = { questionText = it },
                    placeholder = { Text(tr(isBn, "প্রশ্ন লিখুন...", "Type a question..."), fontSize = 12.sp) },
                    singleLine = true,
                    modifier = Modifier.weight(1f)
                )
                Spacer(Modifier.width(8.dp))
                Box(
                    modifier = Modifier
                        .clip(RoundedCornerShape(50))
                        .background(palette.primary)
                        .clickable {
                            val ans = CalendarQuestionAnswerer.answer(context, questionText, defaultIsBn = isBn)
                            answerText = ans
                            com.lexora.app.voice.SmartMultilingualVoiceEngine.speak(
                                context,
                                tts,
                                ans,
                                prefs,
                                com.lexora.app.voice.SpeakPriority.URGENT
                            )
                        }
                        .padding(horizontal = 14.dp, vertical = 12.dp)
                ) {
                    Text(tr(isBn, "জানুন", "Ask"), color = palette.bgDeep, fontWeight = FontWeight.Bold, fontSize = 12.sp)
                }
            }
            if (!answerText.isNullOrBlank()) {
                Spacer(Modifier.height(8.dp))
                Text(
                    answerText.orEmpty(),
                    color = palette.textPrimary,
                    fontSize = 13.sp,
                    lineHeight = 19.sp
                )
            }
        }

        Spacer(Modifier.height(16.dp))

        // Month header + Dual Bangla/Hijri month names + length
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                "‹",
                color = palette.textPrimary,
                fontSize = 26.sp,
                modifier = Modifier
                    .clip(CircleShape)
                    .clickable {
                        val c = monthCursor.clone() as java.util.GregorianCalendar
                        c.add(Calendar.MONTH, -1)
                        monthCursor = c
                    }
                    .padding(horizontal = 14.dp)
            )
            Column(
                modifier = Modifier.weight(1f),
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                Text(
                    "${ApexCalendarEngine.monthNameEn(monthCursor.get(Calendar.MONTH) + 1)} ${monthCursor.get(Calendar.YEAR)} (${ApexCalendarEngine.bnDigits(days.size)} ${tr(isBn, "দিন", "days")})",
                    color = palette.textPrimary,
                    fontWeight = FontWeight.Bold,
                    fontSize = 15.sp
                )
                if (bnMonthLabel.isNotBlank()) {
                    Text(
                        "${tr(isBn, "বাংলা", "BN")}: $bnMonthLabel",
                        color = palette.primary,
                        fontSize = 10.sp
                    )
                }
                if (arMonthLabel.isNotBlank()) {
                    Text(
                        "${tr(isBn, "আরবি", "AH")}: $arMonthLabel",
                        color = palette.textSecondary,
                        fontSize = 10.sp
                    )
                }
                if (anyVerifiedInMonth) {
                    Text(
                        tr(isBn, "✓ যাচাই করা ক্যালেন্ডার", "✓ Verified imported calendar"),
                        color = palette.primary,
                        fontSize = 9.sp,
                        fontWeight = FontWeight.Bold
                    )
                }
            }
            Text(
                "›",
                color = palette.textPrimary,
                fontSize = 26.sp,
                modifier = Modifier
                    .clip(CircleShape)
                    .clickable {
                        val c = monthCursor.clone() as java.util.GregorianCalendar
                        c.add(Calendar.MONTH, 1)
                        monthCursor = c
                    }
                    .padding(horizontal = 14.dp)
            )
        }

        Spacer(Modifier.height(8.dp))

        // Weekday header (Sunday-first, Fri & Sat on the far right)
        Row(modifier = Modifier.fillMaxWidth()) {
            listOf("Sun", "Mon", "Tue", "Wed", "Thu", "Fri", "Sat").forEach {
                Text(
                    it,
                    color = if (it == "Fri" || it == "Sat") Color(0xFFFF4D6D) else palette.textSecondary,
                    fontSize = 10.sp,
                    fontWeight = FontWeight.Bold,
                    modifier = Modifier.weight(1f),
                    textAlign = TextAlign.Center
                )
            }
        }
        Spacer(Modifier.height(4.dp))

        // Month grid (Sunday-first)
        val firstOffset = (days.firstOrNull()?.let { firstWeekdayIndex(it.isoDate) } ?: 0).coerceIn(0, 6)
        val cells: List<ApexCalendarEngine.DayInfo?> = List(firstOffset) { null } + days
        cells.chunked(7).forEach { week ->
            Row(modifier = Modifier.fillMaxWidth()) {
                for (i in 0 until 7) {
                    val day = week.getOrNull(i)
                    val isToday = day?.isoDate == today.isoDate
                    val isHol = day?.isHoliday == true
                    Box(
                        modifier = Modifier
                            .weight(1f)
                            .padding(2.dp)
                            .clip(RoundedCornerShape(12.dp))
                            .background(
                                when {
                                    day == null -> Color.Transparent
                                    isToday -> palette.primary.copy(alpha = 0.24f)
                                    isHol -> Color(0xFFFF4D6D).copy(alpha = 0.14f)
                                    else -> palette.glassSurface.copy(alpha = 0.55f)
                                }
                            )
                            .border(
                                width = if (isHol || isToday) 1.dp else 0.dp,
                                color = when {
                                    isToday -> palette.primary
                                    isHol -> Color(0xFFFF4D6D).copy(alpha = 0.55f)
                                    else -> Color.Transparent
                                },
                                shape = RoundedCornerShape(12.dp)
                            )
                            .clickable(enabled = day != null) {
                                if (day != null) {
                                    answerText = CalendarQuestionAnswerer.answer(
                                        context,
                                        day.isoDate,
                                        defaultIsBn = isBn
                                    )
                                }
                            }
                            .padding(vertical = 6.dp, horizontal = 2.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        if (day != null) {
                            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                                Text(
                                    day.gregorianDay.toString(),
                                    color = if (isHol || day.weekdayEn == "Friday" || day.weekdayEn == "Saturday") Color(0xFFFF4D6D) else palette.textPrimary,
                                    fontSize = 13.sp,
                                    fontWeight = FontWeight.Bold
                                )
                                Text(
                                    ApexCalendarEngine.bnDigits(day.banglaDay),
                                    color = palette.primary.copy(alpha = 0.9f),
                                    fontSize = 9.sp
                                )
                                Text(
                                    ApexCalendarEngine.bnDigits(day.hijriDay),
                                    color = palette.textSecondary,
                                    fontSize = 9.sp
                                )
                            }
                        }
                    }
                }
            }
        }

        // Holidays list for viewed month
        if (monthHolidays.isNotEmpty()) {
            Spacer(Modifier.height(10.dp))
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(18.dp))
                    .background(Color(0xFFFF4D6D).copy(alpha = 0.09f))
                    .border(1.dp, Color(0xFFFF4D6D).copy(alpha = 0.35f), RoundedCornerShape(18.dp))
                    .padding(12.dp)
            ) {
                Text(
                    tr(isBn, "এই মাসের ছুটিসমূহ", "Holidays this month"),
                    color = Color(0xFFFF4D6D),
                    fontWeight = FontWeight.Bold,
                    fontSize = 12.sp
                )
                Spacer(Modifier.height(4.dp))
                monthHolidays.forEach { d ->
                    val name = d.holidayName?.takeIf { it.isNotBlank() } ?: tr(isBn, "ছুটি", "Holiday")
                    Text(
                        "• ${ApexCalendarEngine.bnDigits(d.gregorianDay)} ${ApexCalendarEngine.monthNameEn(d.gregorianMonth)} (${if (isBn) d.weekdayBn else d.weekdayEn}) — $name",
                        color = palette.textPrimary,
                        fontSize = 11.sp
                    )
                }
            }
        }

        Spacer(Modifier.height(16.dp))

        // Action chips
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier.horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Box(
                modifier = Modifier
                    .clip(RoundedCornerShape(50))
                    .background(palette.primary)
                    .clickable(enabled = !isScanning) {
                        picker.launch(
                            PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)
                        )
                    }
                    .padding(horizontal = 16.dp, vertical = 10.dp)
            ) {
                Text(
                    if (isScanning) tr(isBn, "পড়া হচ্ছে...", "Scanning...")
                    else tr(isBn, "ক্যালেন্ডার ছবি স্ক্যান", "Scan calendar photo"),
                    color = palette.bgDeep,
                    fontWeight = FontWeight.Bold,
                    fontSize = 12.sp
                )
            }
            Box(
                modifier = Modifier
                    .clip(RoundedCornerShape(50))
                    .background(palette.glassSurface)
                    .border(1.dp, palette.glassBorder, RoundedCornerShape(50))
                    .clickable(enabled = !isScanning) {
                        filePicker.launch(
                            arrayOf("image/*", "application/pdf", "text/plain", "application/json")
                        )
                    }
                    .padding(horizontal = 14.dp, vertical = 10.dp)
            ) {
                Text(
                    tr(isBn, "PDF/ফাইল", "PDF/File"),
                    color = palette.primary,
                    fontWeight = FontWeight.Bold,
                    fontSize = 12.sp
                )
            }
            Box(
                modifier = Modifier
                    .clip(RoundedCornerShape(50))
                    .background(palette.glassSurface)
                    .border(1.dp, palette.glassBorder, RoundedCornerShape(50))
                    .clickable { showJsonPaste = !showJsonPaste; showGeminiSettings = false }
                    .padding(horizontal = 14.dp, vertical = 10.dp)
            ) {
                Text(
                    tr(isBn, "JSON পেস্ট", "Paste JSON"),
                    color = palette.primary,
                    fontWeight = FontWeight.Bold,
                    fontSize = 12.sp
                )
            }
            Box(
                modifier = Modifier
                    .clip(RoundedCornerShape(50))
                    .background(palette.glassSurface)
                    .border(1.dp, if (hasGeminiKey) palette.primary else palette.glassBorder, RoundedCornerShape(50))
                    .clickable { showGeminiSettings = !showGeminiSettings; showJsonPaste = false }
                    .padding(horizontal = 14.dp, vertical = 10.dp)
            ) {
                Text(
                    if (hasGeminiKey) tr(isBn, "Gemini API ✓", "Gemini API ✓")
                    else tr(isBn, "Gemini API", "Gemini API"),
                    color = palette.primary,
                    fontWeight = FontWeight.Bold,
                    fontSize = 12.sp
                )
            }
            Text(
                tr(isBn, "পূর্ণ ক্যালেন্ডার", "Full calendar"),
                color = palette.primary,
                fontWeight = FontWeight.Bold,
                fontSize = 12.sp,
                modifier = Modifier.clickable { onOpenFullCalendar() }.padding(horizontal = 6.dp)
            )
            if (scanRows.isNotEmpty()) {
                Text(
                    tr(isBn, "যাচাই গ্রিড", "Verify grid"),
                    color = palette.primary,
                    fontWeight = FontWeight.Bold,
                    fontSize = 12.sp,
                    modifier = Modifier.clickable { showVerify = true }.padding(horizontal = 6.dp)
                )
            }
        }

        scanStatus?.let {
            Spacer(Modifier.height(6.dp))
            Text(it, color = palette.textSecondary, fontSize = 11.sp)
        }

        // Collapsible Gemini API Key Settings Card
        if (showGeminiSettings) {
            Spacer(Modifier.height(12.dp))
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(20.dp))
                    .background(palette.glassSurface)
                    .border(1.dp, palette.glassBorder, RoundedCornerShape(20.dp))
                    .padding(14.dp)
            ) {
                Text(
                    tr(isBn, "Gemini Vision API সেটিংস", "Gemini Vision API Settings"),
                    color = palette.textPrimary,
                    fontWeight = FontWeight.Bold,
                    fontSize = 14.sp
                )
                Text(
                    tr(
                        isBn,
                        "আপনার ফ্রি API Key এনক্রিপ্টেড অবস্থায় ফোনেই সেভ থাকবে। শুধু ছবি স্ক্যানের সময় ১ বার ব্যবহার হবে।",
                        "Your free API key is encrypted on device and only used once when scanning a calendar image."
                    ),
                    color = palette.textSecondary,
                    fontSize = 10.sp
                )
                Spacer(Modifier.height(8.dp))
                OutlinedTextField(
                    value = apiKeyDraft,
                    onValueChange = { apiKeyDraft = it },
                    label = { Text(if (hasGeminiKey) tr(isBn, "নতুন কী (খালি রাখলে আগেরটা থাকবে)", "New key (leave blank to keep)") else "Gemini API Key", fontSize = 11.sp) },
                    visualTransformation = PasswordVisualTransformation(),
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                Spacer(Modifier.height(6.dp))
                OutlinedTextField(
                    value = modelIdDraft,
                    onValueChange = { modelIdDraft = it },
                    label = { Text(tr(isBn, "মডেল আইডি", "Model ID"), fontSize = 11.sp) },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                Spacer(Modifier.height(8.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Box(
                        modifier = Modifier
                            .clip(RoundedCornerShape(50))
                            .background(palette.primary)
                            .clickable {
                                if (apiKeyDraft.isNotBlank()) {
                                    GeminiCalendarVisionReader.saveApiKey(context, apiKeyDraft)
                                    apiKeyDraft = ""
                                }
                                GeminiCalendarVisionReader.saveModelId(context, modelIdDraft)
                                hasGeminiKey = GeminiCalendarVisionReader.hasApiKey(context)
                                showGeminiSettings = false
                                scanStatus = tr(isBn, "Gemini সেটিংস সেভ হয়েছে।", "Gemini settings saved.")
                            }
                            .padding(horizontal = 16.dp, vertical = 9.dp)
                    ) {
                        Text(tr(isBn, "সেভ করুন", "Save"), color = palette.bgDeep, fontWeight = FontWeight.Bold, fontSize = 12.sp)
                    }
                    if (hasGeminiKey) {
                        Box(
                            modifier = Modifier
                                .clip(RoundedCornerShape(50))
                                .background(Color(0xFFFF4D6D).copy(alpha = 0.16f))
                                .clickable {
                                    GeminiCalendarVisionReader.saveApiKey(context, "")
                                    hasGeminiKey = false
                                    scanStatus = tr(isBn, "API Key মুছে ফেলা হয়েছে।", "API key removed.")
                                }
                                .padding(horizontal = 14.dp, vertical = 9.dp)
                        ) {
                            Text(tr(isBn, "মুছুন", "Clear"), color = Color(0xFFFF4D6D), fontWeight = FontWeight.Bold, fontSize = 12.sp)
                        }
                    }
                }
            }
        }

        // Collapsible JSON Paste Card (for regular Gemini app workflow)
        if (showJsonPaste) {
            Spacer(Modifier.height(12.dp))
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(20.dp))
                    .background(palette.glassSurface)
                    .border(1.dp, palette.glassBorder, RoundedCornerShape(20.dp))
                    .padding(14.dp)
            ) {
                Text(
                    tr(isBn, "Gemini অ্যাপের JSON পেস্ট করুন", "Paste Gemini Calendar JSON"),
                    color = palette.textPrimary,
                    fontWeight = FontWeight.Bold,
                    fontSize = 14.sp
                )
                Text(
                    tr(
                        isBn,
                        "১) প্রম্পট কপি করুন → ২) Gemini অ্যাপে ছবি ও প্রম্পট দিন → ৩) উত্তর পেস্ট করুন।",
                        "1) Copy prompt → 2) Send photo + prompt to Gemini app → 3) Paste JSON here."
                    ),
                    color = palette.textSecondary,
                    fontSize = 10.sp
                )
                Spacer(Modifier.height(8.dp))
                OutlinedTextField(
                    value = jsonDraft,
                    onValueChange = { jsonDraft = it },
                    label = { Text("JSON", fontSize = 11.sp) },
                    modifier = Modifier.fillMaxWidth().height(120.dp)
                )
                Spacer(Modifier.height(8.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Box(
                        modifier = Modifier
                            .clip(RoundedCornerShape(50))
                            .background(palette.glassBorder)
                            .clickable {
                                val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
                                cm?.setPrimaryClip(ClipData.newPlainText("Gemini Calendar Prompt", GeminiCalendarVisionReader.CALENDAR_VISION_PROMPT))
                                scanStatus = tr(isBn, "প্রম্পট কপি হয়েছে।", "Prompt copied to clipboard.")
                            }
                            .padding(horizontal = 14.dp, vertical = 9.dp)
                    ) {
                        Text(tr(isBn, "প্রম্পট কপি", "Copy prompt"), color = palette.textPrimary, fontSize = 12.sp)
                    }
                    Box(
                        modifier = Modifier
                            .clip(RoundedCornerShape(50))
                            .background(palette.primary)
                            .clickable {
                                val parsed = GeminiCalendarVisionReader.parseCalendarJson(jsonDraft, sourceLabel = "gemini_paste")
                                if (parsed != null) {
                                    showJsonPaste = false
                                    jsonDraft = ""
                                    loadParsedMonth(parsed, "Gemini JSON")
                                } else {
                                    scanStatus = tr(isBn, "সঠিক JSON ফরম্যাট পাওয়া যায়নি।", "Could not parse JSON.")
                                }
                            }
                            .padding(horizontal = 16.dp, vertical = 9.dp)
                    ) {
                        Text(tr(isBn, "ইমপোর্ট", "Import"), color = palette.bgDeep, fontWeight = FontWeight.Bold, fontSize = 12.sp)
                    }
                }
            }
        }

        if (showVerify) {
            Spacer(Modifier.height(16.dp))
            VerifyGrid(
                title = scanMonthTitle,
                rows = scanRows,
                palette = palette,
                isBn = isBn,
                onCancel = { showVerify = false },
                onSave = { rows ->
                    scope.launch {
                        withContext(Dispatchers.IO) {
                            ApexCalendarEngine.write(
                                context,
                                rows.mapNotNull { it.toDayInfo(context) },
                                ApexCalendarEngine.SOURCE_VERIFIED
                            )
                        }
                        refreshTick++
                        showVerify = false
                        scanRows.clear()
                        scanStatus = tr(
                            isBn,
                            "✓ ক্যালেন্ডার যাচাই করে অফলাইনে সংরক্ষিত হয়েছে।",
                            "✓ Calendar verified and saved offline."
                        )
                    }
                }
            )
        }

        Spacer(Modifier.height(24.dp))
    }
}

private sealed class ScanOutcome {
    data class Parsed(val month: GeminiCalendarVisionReader.ParsedCalendarMonth, val tag: String) : ScanOutcome()
    data class ParsedBatch(val months: List<GeminiCalendarVisionReader.ParsedCalendarMonth>, val tag: String) : ScanOutcome()
    data class Fallback(val rows: List<ScannedRow>, val warning: String?) : ScanOutcome()
}

data class ScannedRow(
    val isoDate: String,
    val gregorianDay: Int,
    val banglaDay: Int,
    val hijriDay: Int,
    val verified: Boolean = true,
    val banglaMonth: String = "",
    val banglaYear: Int = 0,
    val hijriMonth: String = "",
    val hijriYear: Int = 0,
    val isHoliday: Boolean = false,
    val holidayName: String = ""
) {
    fun toDayInfo(context: Context): ApexCalendarEngine.DayInfo? {
        if (!verified) return null
        val base = runCatching {
            ApexCalendarEngine.compute(
                java.text.SimpleDateFormat("yyyy-MM-dd", Locale.US).parse(isoDate)!!
            )
        }.getOrNull() ?: return null
        val bnIdx = ApexCalendarEngine.banglaMonthIndexOf(banglaMonth)
        val hijIdx = ApexCalendarEngine.hijriMonthIndexOf(hijriMonth)
        return base.copy(
            banglaDay = banglaDay.coerceIn(1, 31),
            banglaMonth = if (bnIdx >= 0) ApexCalendarEngine.BN_MONTHS[bnIdx] else (banglaMonth.takeIf { it.isNotBlank() } ?: base.banglaMonth),
            banglaMonthEn = if (bnIdx >= 0) ApexCalendarEngine.BN_MONTHS_EN[bnIdx] else base.banglaMonthEn,
            banglaYear = if (banglaYear in 1300..1600) banglaYear else base.banglaYear,
            hijriDay = hijriDay.coerceIn(1, 30),
            hijriMonth = if (hijIdx >= 0) ApexCalendarEngine.HIJRI_MONTHS_BN[hijIdx] else (hijriMonth.takeIf { it.isNotBlank() } ?: base.hijriMonth),
            hijriMonthEn = if (hijIdx >= 0) ApexCalendarEngine.HIJRI_MONTHS_EN[hijIdx] else base.hijriMonthEn,
            hijriYear = if (hijriYear in 1300..1600) hijriYear else base.hijriYear,
            isHoliday = isHoliday,
            holidayName = holidayName.trim().takeIf { it.isNotEmpty() },
            source = ApexCalendarEngine.SOURCE_VERIFIED
        )
    }
}

@Composable
private fun VerifyGrid(
    title: String,
    rows: List<ScannedRow>,
    palette: LexoraPalette,
    isBn: Boolean,
    onCancel: () -> Unit,
    onSave: (List<ScannedRow>) -> Unit
) {
    val editable = remember(rows) { mutableStateListOf<ScannedRow>().apply { addAll(rows) } }
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(22.dp))
            .background(palette.glassSurface)
            .border(1.dp, palette.glassBorder, RoundedCornerShape(22.dp))
            .padding(12.dp)
    ) {
        Text(
            tr(isBn, "যাচাই ও সম্পাদনা গ্রিড", "Verify & Edit Grid"),
            color = palette.textPrimary,
            fontWeight = FontWeight.ExtraBold,
            fontSize = 15.sp
        )
        if (title.isNotBlank()) {
            Text(title, color = palette.primary, fontSize = 11.sp, fontWeight = FontWeight.Bold)
        }
        Text(
            tr(isBn, "সংরক্ষণের আগে বাংলা/হিজরি তারিখ, মাস ও ছুটি মিলিয়ে নিন", "Check Bangla/Hijri day, month, and holidays before saving"),
            color = palette.textSecondary,
            fontSize = 11.sp
        )
        Spacer(Modifier.height(8.dp))
        LazyColumn(modifier = Modifier.height(320.dp)) {
            items(editable, key = { it.isoDate }) { row ->
                val index = editable.indexOfFirst { it.isoDate == row.isoDate }
                if (index < 0) return@items
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(vertical = 4.dp)
                        .clip(RoundedCornerShape(12.dp))
                        .background(if (row.isHoliday) Color(0xFFFF4D6D).copy(alpha = 0.08f) else Color.Transparent)
                        .padding(horizontal = 6.dp, vertical = 4.dp)
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            row.gregorianDay.toString(),
                            color = if (row.isHoliday) Color(0xFFFF4D6D) else palette.textPrimary,
                            fontSize = 14.sp,
                            fontWeight = FontWeight.ExtraBold,
                            modifier = Modifier.width(30.dp)
                        )
                        OutlinedTextField(
                            value = ApexCalendarEngine.bnDigits(row.banglaDay),
                            onValueChange = { v ->
                                val n = banglaToInt(v)
                                if (n in 1..31) editable[index] = row.copy(banglaDay = n)
                            },
                            label = { Text(row.banglaMonth.ifBlank { tr(isBn, "বাংলা", "Bangla") }, fontSize = 9.sp) },
                            singleLine = true,
                            modifier = Modifier.weight(1f)
                        )
                        Spacer(Modifier.width(6.dp))
                        OutlinedTextField(
                            value = ApexCalendarEngine.bnDigits(row.hijriDay),
                            onValueChange = { v ->
                                val n = banglaToInt(v)
                                if (n in 1..30) editable[index] = row.copy(hijriDay = n)
                            },
                            label = { Text(row.hijriMonth.ifBlank { tr(isBn, "হিজরি", "Hijri") }, fontSize = 9.sp) },
                            singleLine = true,
                            modifier = Modifier.weight(1f)
                        )
                        Checkbox(
                            checked = row.isHoliday,
                            onCheckedChange = { checked -> editable[index] = row.copy(isHoliday = checked) }
                        )
                    }
                    if (row.isHoliday) {
                        OutlinedTextField(
                            value = row.holidayName,
                            onValueChange = { name -> editable[index] = row.copy(holidayName = name) },
                            label = { Text(tr(isBn, "ছুটির নাম", "Holiday name"), fontSize = 9.sp) },
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth().padding(start = 30.dp, top = 2.dp)
                        )
                    }
                }
            }
        }
        Spacer(Modifier.height(8.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            Box(
                modifier = Modifier
                    .clip(RoundedCornerShape(50))
                    .background(palette.glassBorder)
                    .clickable { onCancel() }
                    .padding(horizontal = 16.dp, vertical = 9.dp)
            ) {
                Text(tr(isBn, "বাতিল", "Cancel"), color = palette.textPrimary, fontSize = 12.sp)
            }
            Box(
                modifier = Modifier
                    .clip(RoundedCornerShape(50))
                    .background(palette.primary)
                    .clickable { onSave(editable.toList()) }
                    .padding(horizontal = 16.dp, vertical = 9.dp)
            ) {
                Text(
                    tr(isBn, "যাচাই করে সংরক্ষণ", "Save verified"),
                    color = palette.bgDeep,
                    fontWeight = FontWeight.Bold,
                    fontSize = 12.sp
                )
            }
        }
    }
}

private fun firstWeekdayIndex(iso: String): Int {
    val date = runCatching {
        java.text.SimpleDateFormat("yyyy-MM-dd", Locale.US).parse(iso)
    }.getOrNull() ?: return 0
    val cal = java.util.GregorianCalendar().apply { time = date }
    // Sunday = 0 ... Friday = 5, Saturday = 6
    val dow = cal.get(Calendar.DAY_OF_WEEK) // Sunday = 1
    return (dow - 1) % 7
}

/**
 * Offline OCR fallback parser.
 * Never turns English digits into Bangla dates and never invents fake sequential dates
 * when Bangla/Arabic numbers are absent.
 */
fun parseScannedMonths(text: String, year: Int, monthIndex: Int): List<ScannedRow> {
    val banglaNums = Regex("[০-৯]+")
    val arabicNums = Regex("[\\u0660-\\u0669]+")
    val flat = text.replace('\n', ' ')
    val bnSeq = banglaNums.findAll(flat).map { banglaToInt(it.value) }.filter { it in 1..31 }.toList()
    val arSeq = arabicNums.findAll(flat).map { arabicToInt(it.value) }.filter { it in 1..30 }.toList()
    if (bnSeq.isEmpty() && arSeq.isEmpty()) return emptyList()

    val days = ApexCalendarEngine.monthDays(year, monthIndex)
    val out = mutableListOf<ScannedRow>()
    for ((i, d) in days.withIndex()) {
        val bn = bnSeq.getOrNull(i) ?: d.banglaDay
        val ar = arSeq.getOrNull(i) ?: d.hijriDay
        out.add(
            ScannedRow(
                isoDate = d.isoDate,
                gregorianDay = d.gregorianDay,
                banglaDay = bn.coerceIn(1, 31),
                hijriDay = ar.coerceIn(1, 30),
                banglaMonth = d.banglaMonth,
                banglaYear = d.banglaYear,
                hijriMonth = d.hijriMonth,
                hijriYear = d.hijriYear
            )
        )
    }
    return out
}

/** Kept for backwards compatibility with existing callers/tests. */
fun healMonthRun(values: List<Int>, maxDay: Int = 31): List<Int> {
    if (values.size < 2) return values
    val out = ArrayList<Int>(values.size)
    var expected = 1
    for ((index, raw) in values.withIndex()) {
        if (index == 0) {
            expected = if (raw in 1..3) raw else 1
            out.add(expected)
            expected += 1
            continue
        }
        val prev = out[index - 1]
        val value = when {
            raw == prev + 1 -> raw
            raw == 1 -> 1
            raw < prev || raw > maxDay -> 1
            else -> if (kotlin.math.abs(raw - expected) > 2) expected else raw
        }
        out.add(value.coerceIn(1, maxDay))
        expected = value + 1
    }
    return out
}

fun banglaToInt(value: String): Int {
    val digits = buildString {
        for (c in value) {
            when (c) {
                in '০'..'৯' -> append(c - '০')
                in '0'..'9' -> append(c)
            }
        }
    }
    return digits.toIntOrNull() ?: 0
}

private fun arabicToInt(value: String): Int {
    val digits = buildString {
        for (c in value) {
            when (c) {
                in '\u0660'..'\u0669' -> append(c - '\u0660')
                in '0'..'9' -> append(c)
            }
        }
    }
    return digits.toIntOrNull() ?: 0
}
