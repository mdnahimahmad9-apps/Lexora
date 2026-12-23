package com.lexora.app.ui

import android.speech.tts.TextToSpeech
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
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
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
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
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.lexora.app.calendar.ApexCalendarEngine
import com.lexora.app.ai.LiteRtLmRouter
import com.lexora.app.calendar.CalendarOcrUtils
import com.lexora.app.data.LexoraPrefs
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.Calendar

/**
 * Apex-Edge Layer 4 UI: deterministic tri-lingual calendar with an on-demand
 * photo scanner and a mandatory "Verify & Edit Grid" step before any scanned
 * date is written to the verified SQLite table.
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

    var today by remember { mutableStateOf(ApexCalendarEngine.today(context)) }
    var monthCursor by remember {
        mutableStateOf(
            java.util.GregorianCalendar(today.gregorianYear, today.gregorianMonth - 1, 1)
        )
    }
    val days = remember(monthCursor.timeInMillis) {
        ApexCalendarEngine.monthDays(
            monthCursor.get(Calendar.YEAR),
            monthCursor.get(Calendar.MONTH)
        )
    }
    val scanRows = remember { mutableStateListOf<ScannedRow>() }
    var showVerify by remember { mutableStateOf(false) }
    var scanStatus by remember { mutableStateOf<String?>(null) }

    val runScan: (android.net.Uri) -> Unit = { uri ->
        scanStatus = tr(isBn, "ছবি বা ফাইল পড়া হচ্ছে...", "Reading photo or file...")
        scope.launch {
            val parsed = withContext(Dispatchers.Default) {
                val input = runCatching { CalendarOcrUtils.readForScan(context, uri) }
                    .getOrDefault(CalendarOcrUtils.ScanInput("", null))
                var text = input.text
                // Tier-2: when the on-device Gemma model is on and present, it
                // also reads the photo and reports the printed day cells. Its
                // digits go through the same healing rule and the same
                // Verify & Edit grid, so nothing is saved unseen.
                val vision = runCatching {
                    val bmp = input.bitmap
                    if (bmp != null && LiteRtLmRouter.isAvailable(context)) {
                        LiteRtLmRouter.readCalendarImage(context, bmp)
                    } else null
                }.getOrNull()
                if (vision != null) {
                    text = buildString {
                        appendLine(text)
                        appendLine(LiteRtLmRouter.toBanglaDigitRun(vision.banglaDays))
                        appendLine(LiteRtLmRouter.toArabicDigitRun(vision.hijriDays))
                    }
                }
                parseScannedMonths(text, monthCursor.get(Calendar.YEAR), monthCursor.get(Calendar.MONTH))
            }
            scanRows.clear()
            scanRows.addAll(parsed)
            showVerify = parsed.isNotEmpty()
            scanStatus = if (parsed.isEmpty()) {
                tr(isBn, "ছবিতে তারিখ পাওয়া যায়নি", "No dates found in the photo")
            } else null
        }
    }

    val picker = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        runScan(uri)
    }

    // Any file works too: image, PDF page or text/JSON calendar.
    val filePicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        runScan(uri)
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
                "অফলাইনে হিসাব করা ইংরেজি, বাংলা ও হিজরি তারিখ",
                "Gregorian, Bangla and Hijri dates computed on device"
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
            if (today.isHoliday && !today.holidayName.isNullOrBlank()) {
                Spacer(Modifier.height(6.dp))
                Text(
                    "${tr(isBn, "ছুটি", "Holiday")}: ${today.holidayName}",
                    color = Color(0xFFFF4D6D),
                    fontSize = 13.sp,
                    fontWeight = FontWeight.Bold
                )
            }
            Spacer(Modifier.height(8.dp))
            Text(
                tr(isBn, "সোর্স: যাচাই করা টেবিল", "Source: ${today.source}"),
                color = palette.textSecondary,
                fontSize = 10.sp
            )
        }

        Spacer(Modifier.height(16.dp))

        // Month header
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
            Spacer(Modifier.weight(1f))
            Text(
                "${ApexCalendarEngine.monthNameEn(monthCursor.get(Calendar.MONTH) + 1)} ${monthCursor.get(Calendar.YEAR)}",
                color = palette.textPrimary,
                fontWeight = FontWeight.Bold,
                fontSize = 16.sp
            )
            Spacer(Modifier.weight(1f))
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

        // Weekday header
        Row(modifier = Modifier.fillMaxWidth()) {
            listOf("Sat", "Sun", "Mon", "Tue", "Wed", "Thu", "Fri").forEach {
                Text(
                    it,
                    color = palette.textSecondary,
                    fontSize = 10.sp,
                    fontWeight = FontWeight.Bold,
                    modifier = Modifier.weight(1f),
                    textAlign = androidx.compose.ui.text.style.TextAlign.Center
                )
            }
        }
        Spacer(Modifier.height(4.dp))

        // Month grid (Saturday-first)
        val firstOffset = ((days.firstOrNull()?.let { firstWeekdayIndex(it.isoDate) } ?: 0)).coerceIn(0, 6)
        val cells: List<ApexCalendarEngine.DayInfo?> =
            List(firstOffset) { null } + days
        cells.chunked(7).forEach { week ->
            Row(modifier = Modifier.fillMaxWidth()) {
                for (i in 0 until 7) {
                    val day = week.getOrNull(i)
                    Box(
                        modifier = Modifier
                            .weight(1f)
                            .padding(2.dp)
                            .clip(RoundedCornerShape(12.dp))
                            .background(
                                when {
                                    day == null -> Color.Transparent
                                    day.isoDate == today.isoDate -> palette.primary.copy(alpha = 0.22f)
                                    else -> palette.glassSurface.copy(alpha = 0.55f)
                                }
                            )
                            .padding(vertical = 6.dp, horizontal = 2.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        if (day != null) {
                            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                                Text(
                                    day.gregorianDay.toString(),
                                    color = if (day.isHoliday) Color(0xFFFF4D6D) else palette.textPrimary,
                                    fontSize = 13.sp,
                                    fontWeight = FontWeight.Bold
                                )
                                Text(
                                    ApexCalendarEngine.bnDigits(day.banglaDay),
                                    color = palette.textSecondary,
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

        Spacer(Modifier.height(16.dp))

        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier.horizontalScroll(rememberScrollState())
        ) {
            Box(
                modifier = Modifier
                    .clip(RoundedCornerShape(50))
                    .background(palette.primary)
                    .clickable {
                        picker.launch(
                            PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)
                        )
                    }
                    .padding(horizontal = 18.dp, vertical = 10.dp)
            ) {
                Text(
                    tr(isBn, "ক্যালেন্ডার ছবি স্ক্যান", "Scan calendar photo"),
                    color = palette.bgDeep,
                    fontWeight = FontWeight.Bold,
                    fontSize = 13.sp
                )
            }
            Spacer(Modifier.width(10.dp))
            Box(
                modifier = Modifier
                    .clip(RoundedCornerShape(50))
                    .background(palette.glassSurface)
                    .border(1.dp, palette.glassBorder, RoundedCornerShape(50))
                    .clickable {
                        filePicker.launch(
                            arrayOf("image/*", "application/pdf", "text/plain", "application/json")
                        )
                    }
                    .padding(horizontal = 14.dp, vertical = 10.dp)
            ) {
                Text(
                    tr(isBn, "ফাইল থেকে", "From file"),
                    color = palette.primary,
                    fontWeight = FontWeight.Bold,
                    fontSize = 13.sp
                )
            }
            Spacer(Modifier.width(10.dp))
            Text(
                tr(isBn, "পূর্ণ ক্যালেন্ডার", "Full calendar"),
                color = palette.primary,
                fontWeight = FontWeight.Bold,
                fontSize = 13.sp,
                modifier = Modifier.clickable { onOpenFullCalendar() }
            )
            Spacer(Modifier.width(10.dp))
            if (scanRows.isNotEmpty()) {
                Text(
                    tr(isBn, "যাচাই গ্রিড", "Verify grid"),
                    color = palette.primary,
                    fontWeight = FontWeight.Bold,
                    fontSize = 13.sp,
                    modifier = Modifier.clickable { showVerify = true }
                )
            }
        }
        scanStatus?.let {
            Spacer(Modifier.height(6.dp))
            Text(it, color = palette.textSecondary, fontSize = 11.sp)
        }

        if (showVerify) {
            Spacer(Modifier.height(16.dp))
            VerifyGrid(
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
                        today = ApexCalendarEngine.today(context)
                        showVerify = false
                        scanRows.clear()
                    }
                }
            )
        }

        Spacer(Modifier.height(24.dp))
    }
}

data class ScannedRow(
    val isoDate: String,
    val gregorianDay: Int,
    val banglaDay: Int,
    val hijriDay: Int,
    val verified: Boolean = true
) {
    fun toDayInfo(context: android.content.Context): ApexCalendarEngine.DayInfo? {
        if (!verified) return null
        val base = runCatching {
            ApexCalendarEngine.compute(
                java.text.SimpleDateFormat("yyyy-MM-dd", java.util.Locale.US).parse(isoDate)!!
            )
        }.getOrNull() ?: return null
        return base.copy(
            banglaDay = banglaDay,
            hijriDay = hijriDay,
            source = ApexCalendarEngine.SOURCE_VERIFIED
        )
    }
}

@Composable
private fun VerifyGrid(
    rows: List<ScannedRow>,
    palette: LexoraPalette,
    isBn: Boolean,
    onCancel: () -> Unit,
    onSave: (List<ScannedRow>) -> Unit
) {
    val editable = remember { mutableStateListOf<ScannedRow>().apply { addAll(rows) } }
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
        Text(
            tr(isBn, "সংরক্ষণের আগে প্রতিটি দিন মিলিয়ে নিন", "Check every day before saving"),
            color = palette.textSecondary,
            fontSize = 11.sp
        )
        Spacer(Modifier.height(8.dp))
        LazyColumn(modifier = Modifier.height(260.dp)) {
            items(editable, key = { it.isoDate }) { row ->
                val index = editable.indexOf(row)
                Row(
                    modifier = Modifier.fillMaxWidth().padding(vertical = 3.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        row.gregorianDay.toString(),
                        color = palette.textPrimary,
                        fontSize = 13.sp,
                        fontWeight = FontWeight.Bold,
                        modifier = Modifier.width(36.dp)
                    )
                    OutlinedTextField(
                        value = ApexCalendarEngine.bnDigits(row.banglaDay),
                        onValueChange = { v ->
                            val n = banglaToInt(v)
                            if (n in 1..32) editable[index] = row.copy(banglaDay = n)
                        },
                        label = { Text(tr(isBn, "বাংলা", "Bangla"), fontSize = 10.sp) },
                        modifier = Modifier.weight(1f)
                    )
                    Spacer(Modifier.width(6.dp))
                    OutlinedTextField(
                        value = ApexCalendarEngine.bnDigits(row.hijriDay),
                        onValueChange = { v ->
                            val n = banglaToInt(v)
                            if (n in 1..30) editable[index] = row.copy(hijriDay = n)
                        },
                        label = { Text(tr(isBn, "হিজরি", "Hijri"), fontSize = 10.sp) },
                        modifier = Modifier.weight(1f)
                    )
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
        java.text.SimpleDateFormat("yyyy-MM-dd", java.util.Locale.US).parse(iso)
    }.getOrNull() ?: return 0
    val cal = java.util.GregorianCalendar().apply { time = date }
    // Saturday = 0 ... Friday = 6
    val dow = cal.get(Calendar.DAY_OF_WEEK) // Sunday = 1
    return (dow + 5) % 7
}

/** Parses OCR text into per-day rows for the given month, using the month sequence to heal misreads. */
fun parseScannedMonths(text: String, year: Int, monthIndex: Int): List<ScannedRow> {
    val banglaNums = Regex("[০-৯]+")
    val arabicNums = Regex("[\\u0660-\\u0669]+")
    val latinNums = Regex("\\b\\d{1,2}\\b")
    val flat = text.replace('\n', ' ')
    val bnSeq = banglaNums.findAll(flat).map { banglaToInt(it.value) }.filter { it in 1..32 }.toList()
    val arSeq = arabicNums.findAll(flat).map { arabicToInt(it.value) }.filter { it in 1..30 }.toList()
    // Printed English calendars use Latin digits, so they are a first-class
    // source too (this was the main reason a normal photo found no dates).
    val latinSeq = latinNums.findAll(flat).map { it.value.toInt() }.filter { it in 1..31 }.toList()
    if (bnSeq.isEmpty() && arSeq.isEmpty() && latinSeq.isEmpty()) return emptyList()

    val days = ApexCalendarEngine.monthDays(year, monthIndex)
    // ICU4J mathematical self-healing: the printed grid is an ordered run where
    // every cell is the previous one + 1, and a new month starts when the run
    // drops back to ১. A misread cell (e.g. ٨ for ٣) therefore repairs itself.
    val bnHealed = if (bnSeq.size >= 3) healMonthRun(bnSeq) else healMonthRun(latinSeq)
    val arHealed = healMonthRun(arSeq, maxDay = 30)
    val out = mutableListOf<ScannedRow>()
    for ((i, d) in days.withIndex()) {
        val bn = bnHealed.getOrNull(i) ?: d.banglaDay
        val ar = arHealed.getOrNull(i) ?: d.hijriDay
        out.add(
            ScannedRow(
                isoDate = d.isoDate,
                gregorianDay = d.gregorianDay,
                banglaDay = if (bn == 0) d.banglaDay else bn,
                hijriDay = if (ar == 0) d.hijriDay else ar
            )
        )
    }
    return out
}

/**
 * Repairs a scanned day run with the `n, n+1` rule and month-transition logic.
 *
 *  - a value that is not previous + 1 is replaced by the expected value;
 *  - a drop back to 1 (or a jump over 30/31) opens a new month, so the counter
 *    restarts instead of trusting the misread.
 */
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
