package com.lexora.knowledge.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.CalendarMonth
import androidx.compose.material.icons.rounded.ChevronLeft
import androidx.compose.material.icons.rounded.ChevronRight
import androidx.compose.material.icons.rounded.CloudUpload
import androidx.compose.material.icons.rounded.Description
import androidx.compose.material.icons.rounded.Image
import androidx.compose.material.icons.rounded.Mic
import androidx.compose.material.icons.rounded.Send
import androidx.compose.material.icons.rounded.VolumeUp
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.lexora.knowledge.calendar.CalendarAnswer
import com.lexora.knowledge.calendar.CalendarImportReport
import com.lexora.knowledge.calendar.CalendarReasoner
import com.lexora.knowledge.calendar.CalendarStore
import com.lexora.knowledge.calendar.DayView
import com.lexora.knowledge.calendar.TripleDateEngine
import com.lexora.knowledge.data.HijriPrefs
import com.lexora.knowledge.service.AssistantExchange
import com.lexora.knowledge.ui.theme.LexoraColors
import com.lexora.knowledge.ui.theme.LexoraGradient
import com.lexora.knowledge.ui.theme.LexoraGradientCool
import com.lexora.knowledge.ui.theme.LexoraGradientWarm
import com.lexora.knowledge.voice.LexoraVoiceEngine
import java.time.LocalDate
import java.time.YearMonth

@Composable
fun CalendarScreen(
    isBn: Boolean,
    busy: Boolean,
    busyLabel: String,
    report: CalendarImportReport?,
    askAnswer: CalendarAnswer?,
    exchange: AssistantExchange,
    refreshKey: Int,
    onPickImage: () -> Unit,
    onPickPdf: () -> Unit,
    onAsk: (String) -> Unit,
    onRequestListen: () -> Unit
) {
    val context = LocalContext.current
    val store = remember { runCatching { CalendarStore.get(context) }.getOrNull() }
    var hijriOffset by remember { mutableIntStateOf(HijriPrefs.offset(context)) }
    var month by remember { mutableStateOf(YearMonth.now()) }
    var selected by remember { mutableStateOf(LocalDate.now()) }
    var query by remember { mutableStateOf("") }
    var localRefresh by remember { mutableIntStateOf(0) }
    val rev = refreshKey + localRefresh

    val today = remember(rev) { LocalDate.now() }
    val todayView = remember(rev, hijriOffset) { CalendarReasoner.dayView(today, store, hijriOffset) }
    val monthViews = remember(rev, month, hijriOffset) { CalendarReasoner.monthDays(month.year, month.monthValue, store, hijriOffset) }
    val selectedView = remember(rev, selected, hijriOffset) { CalendarReasoner.dayView(selected, store, hijriOffset) }
    val importedDays = remember(rev) { runCatching { store?.countDays() ?: 0 }.getOrDefault(0) }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 18.dp)
    ) {
        Spacer(Modifier.height(14.dp))
        Row(verticalAlignment = Alignment.CenterVertically) {
            LexoraLogo(size = 40.dp)
            Spacer(Modifier.width(10.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    if (isBn) "ক্যালেন্ডার" else "Calendar",
                    style = MaterialTheme.typography.headlineMedium,
                    color = LexoraColors.TextPrimary
                )
                Text(
                    if (isBn) "ইংরেজি · বাংলা · হিজরি — একসাথে" else "English · Bangla · Hijri — together",
                    style = MaterialTheme.typography.bodySmall,
                    color = LexoraColors.TextSecondary
                )
            }
            InfoChip(
                text = if (isBn) "$importedDays দিন ইমপোর্টেড" else "$importedDays days imported",
                color = LexoraColors.Mint
            )
        }

        Spacer(Modifier.height(16.dp))

        // Today card
        GlassCard(accent = LexoraGradient) {
            Column {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        if (isBn) "আজ" else "Today",
                        color = LexoraColors.TextSecondary,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.SemiBold,
                        letterSpacing = 0.6.sp
                    )
                    Spacer(Modifier.weight(1f))
                    if (todayView.isHoliday) InfoChip(if (isBn) "ছুটি" else "Holiday", LexoraColors.Amber)
                }
                Spacer(Modifier.height(6.dp))
                Text(
                    if (isBn) todayView.weekdayBn else todayView.weekdayEn,
                    style = MaterialTheme.typography.headlineMedium,
                    color = LexoraColors.TextPrimary
                )
                Spacer(Modifier.height(10.dp))
                Text(
                    if (isBn)
                        "ইংরেজি ${TripleDateEngine.banglaOrdinal(todayView.gregorianDay)} ${todayView.englishMonthBn} ${TripleDateEngine.toBanglaDigits(todayView.gregorianYear)}  ·  বাংলা ${TripleDateEngine.banglaOrdinal(todayView.banglaDay)} ${todayView.banglaMonthBn} ${TripleDateEngine.toBanglaDigits(todayView.banglaYear)}  ·  হিজরি ${TripleDateEngine.toBanglaDigits(todayView.hijriDay)} ${todayView.hijriMonthBn} ${TripleDateEngine.toBanglaDigits(todayView.hijriYear)}"
                    else
                        "${TripleDateEngine.englishOrdinal(todayView.gregorianDay)} ${todayView.englishMonthEn} ${todayView.gregorianYear}  ·  Bangla ${todayView.banglaDay} ${todayView.banglaMonthEn} ${todayView.banglaYear}  ·  Hijri ${todayView.hijriDay} ${todayView.hijriMonthEn} ${todayView.hijriYear}",
                    style = MaterialTheme.typography.bodyMedium,
                    color = LexoraColors.TextPrimary
                )
                if (todayView.holidayName != null) {
                    Spacer(Modifier.height(8.dp))
                    Text("🎉 ${todayView.holidayName}", color = LexoraColors.Amber, fontSize = 12.5.sp, fontWeight = FontWeight.SemiBold)
                }
                Spacer(Modifier.height(14.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
                    GradientButton(
                        text = if (isBn) "আজকের তারিখ শুনুন" else "Hear today's date",
                        icon = Icons.Rounded.VolumeUp,
                        modifier = Modifier.weight(1f),
                        onClick = {
                            LexoraVoiceEngine.speak(
                                CalendarReasoner.answer(
                                    if (isBn) "আজ কত তারিখ" else "what is today's date",
                                    today, store, hijriOffset
                                ).text
                            )
                        }
                    )
                    VoiceOrb(listening = exchange.isListening, size = 54.dp) { onRequestListen() }
                }
            }
        }

        Spacer(Modifier.height(16.dp))

        // Import card
        GlassCard(accent = LexoraGradientWarm) {
            Column {
                Text(
                    if (isBn) "ক্যালেন্ডারের ছবি বা PDF যোগ করুন" else "Add a calendar image or PDF",
                    style = MaterialTheme.typography.titleMedium,
                    color = LexoraColors.TextPrimary
                )
                Spacer(Modifier.height(4.dp))
                Text(
                    if (isBn) "সিস্টেম ছবি সোজা করে, লাল রঙের ছুটি চিনে, বড় ইংরেজি সংখ্যা দিয়ে ঘর খুঁজে বাংলা ও হিজরি তারিখ বসায়। ঝাপসা ঘর নিজে থেকে পূরণ হয়, কিন্তু ছাপা সংখ্যারই প্রাধান্য থাকে।"
                    else "The system straightens the page, detects red-ink holidays, finds each cell by its big English number and maps Bangla and Hijri dates. Blurry cells are healed automatically, but printed numbers always win.",
                    color = LexoraColors.TextSecondary,
                    fontSize = 12.sp,
                    lineHeight = 18.sp
                )
                Spacer(Modifier.height(12.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    GradientButton(
                        text = if (isBn) "ছবি" else "Image",
                        icon = Icons.Rounded.Image,
                        gradient = LexoraGradientWarm,
                        enabled = !busy,
                        modifier = Modifier.weight(1f),
                        onClick = onPickImage
                    )
                    GradientButton(
                        text = "PDF",
                        icon = Icons.Rounded.Description,
                        gradient = LexoraGradientCool,
                        enabled = !busy,
                        modifier = Modifier.weight(1f),
                        onClick = onPickPdf
                    )
                }
                if (busy) {
                    Spacer(Modifier.height(12.dp))
                    GradientProgress()
                    Spacer(Modifier.height(8.dp))
                    Text(
                        busyLabel.ifBlank { if (isBn) "অফলাইন OCR চলছে…" else "Running offline OCR…" },
                        color = LexoraColors.TextSecondary,
                        fontSize = 12.sp
                    )
                }
                if (report != null) {
                    Spacer(Modifier.height(12.dp))
                    ReportCard(report, isBn)
                }
            }
        }

        Spacer(Modifier.height(16.dp))

        // Month calendar
        GlassCard(accent = LexoraGradientCool, padding = 14.dp) {
            Column {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Box(
                        modifier = Modifier
                            .size(34.dp)
                            .clip(RoundedCornerShape(12.dp))
                            .background(LexoraColors.CardHigh)
                            .clickable { month = month.minusMonths(1) },
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(Icons.Rounded.ChevronLeft, null, tint = LexoraColors.TextPrimary)
                    }
                    Column(modifier = Modifier.weight(1f), horizontalAlignment = Alignment.CenterHorizontally) {
                        Text(
                            if (isBn) "${TripleDateEngine.gregorianMonthsBn[month.monthValue - 1]} ${TripleDateEngine.toBanglaDigits(month.year)}"
                            else "${TripleDateEngine.gregorianMonthsEn[month.monthValue - 1]} ${month.year}",
                            style = MaterialTheme.typography.titleMedium,
                            color = LexoraColors.TextPrimary
                        )
                        val firstDay = monthViews.firstOrNull()
                        if (firstDay != null) {
                            Text(
                                "${if (isBn) firstDay.banglaMonthBn else firstDay.banglaMonthEn} · ${if (isBn) firstDay.hijriMonthBn else firstDay.hijriMonthEn}",
                                color = LexoraColors.TextSecondary,
                                fontSize = 11.sp
                            )
                        }
                    }
                    Box(
                        modifier = Modifier
                            .size(34.dp)
                            .clip(RoundedCornerShape(12.dp))
                            .background(LexoraColors.CardHigh)
                            .clickable { month = month.plusMonths(1) },
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(Icons.Rounded.ChevronRight, null, tint = LexoraColors.TextPrimary)
                    }
                }
                Spacer(Modifier.height(10.dp))
                // Weekday header: Saturday ... Friday
                Row(modifier = Modifier.fillMaxWidth()) {
                    val labels = if (isBn) {
                        listOf("শনি", "রবি", "সোম", "মঙ্গল", "বুধ", "বৃহঃ", "শুক্র")
                    } else {
                        listOf("Sat", "Sun", "Mon", "Tue", "Wed", "Thu", "Fri")
                    }
                    for (l in labels) {
                        Text(
                            l,
                            modifier = Modifier.weight(1f),
                            color = LexoraColors.TextMuted,
                            fontSize = 10.5.sp,
                            fontWeight = FontWeight.SemiBold,
                            textAlign = TextAlign.Center
                        )
                    }
                }
                Spacer(Modifier.height(6.dp))

                // Grid cells (Saturday-first)
                if (monthViews.isNotEmpty()) {
                    val first = monthViews.first()
                    val lead = (first.date.dayOfWeek.value + 1) % 7
                    val cells: List<DayView?> = List(lead) { null } + monthViews
                    var index = 0
                    while (index < cells.size) {
                        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                            for (c in 0..6) {
                                val view = cells.getOrNull(index + c)
                                Box(modifier = Modifier.weight(1f)) {
                                    if (view != null) {
                                        DayCell(
                                            view = view,
                                            isBn = isBn,
                                            isToday = view.date == today,
                                            isSelected = view.date == selected,
                                            onClick = { selected = view.date }
                                        )
                                    } else {
                                        Spacer(Modifier.height(58.dp))
                                    }
                                }
                            }
                        }
                        Spacer(Modifier.height(4.dp))
                        index += 7
                    }
                }

                Spacer(Modifier.height(10.dp))
                // Selected day details
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(16.dp))
                        .background(Color(0x14FFFFFF))
                        .padding(12.dp)
                ) {
                    Text(
                        if (isBn) selectedView.weekdayBn else selectedView.weekdayEn,
                        color = LexoraColors.Cyan,
                        fontSize = 12.5.sp,
                        fontWeight = FontWeight.Bold
                    )
                    Spacer(Modifier.height(3.dp))
                    Text(
                        if (isBn)
                            "ইংরেজি ${TripleDateEngine.banglaOrdinal(selectedView.gregorianDay)} ${selectedView.englishMonthBn} ${TripleDateEngine.toBanglaDigits(selectedView.gregorianYear)} · বাংলা ${TripleDateEngine.banglaOrdinal(selectedView.banglaDay)} ${selectedView.banglaMonthBn} ${TripleDateEngine.toBanglaDigits(selectedView.banglaYear)} · হিজরি ${TripleDateEngine.toBanglaDigits(selectedView.hijriDay)} ${selectedView.hijriMonthBn} ${TripleDateEngine.toBanglaDigits(selectedView.hijriYear)}"
                        else
                            "${TripleDateEngine.englishOrdinal(selectedView.gregorianDay)} ${selectedView.englishMonthEn} ${selectedView.gregorianYear} · Bangla ${selectedView.banglaDay} ${selectedView.banglaMonthEn} ${selectedView.banglaYear} · Hijri ${selectedView.hijriDay} ${selectedView.hijriMonthEn} ${selectedView.hijriYear}",
                        style = MaterialTheme.typography.bodySmall,
                        color = LexoraColors.TextPrimary
                    )
                    if (selectedView.holidayName != null || selectedView.isHoliday) {
                        Spacer(Modifier.height(4.dp))
                        Text(
                            selectedView.holidayName?.let { "🎉 $it" } ?: if (isBn) "🎉 ছুটি" else "🎉 Holiday",
                            color = LexoraColors.Amber,
                            fontSize = 12.sp,
                            fontWeight = FontWeight.SemiBold
                        )
                    }
                    Spacer(Modifier.height(8.dp))
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        LexoraPill(
                            text = if (isBn) "শুনুন" else "Listen",
                            selected = false,
                            accent = LexoraGradientCool
                        ) {
                            val q = if (isBn)
                                "ইংরেজি ${selectedView.gregorianDay} ${selectedView.englishMonthBn} তারিখের তথ্য বলো"
                            else
                                "${selectedView.gregorianDay} ${selectedView.englishMonthEn} date information"
                            LexoraVoiceEngine.speak(CalendarReasoner.answer(q, today, store, hijriOffset).text)
                        }
                        LexoraPill(
                            text = if (isBn) "আজ" else "Today",
                            selected = false
                        ) {
                            selected = today
                            month = YearMonth.from(today)
                        }
                    }
                }

                // Hijri offset stepper
                Spacer(Modifier.height(10.dp))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        if (isBn) "হিজরি সমন্বয়" else "Hijri adjustment",
                        color = LexoraColors.TextSecondary,
                        fontSize = 12.sp,
                        modifier = Modifier.weight(1f)
                    )
                    LexoraPill(text = "−", selected = false) {
                        hijriOffset = (hijriOffset - 1).coerceIn(-2, 2)
                        HijriPrefs.setOffset(context, hijriOffset)
                        localRefresh++
                    }
                    Spacer(Modifier.width(8.dp))
                    Text(
                        if (hijriOffset > 0) "+$hijriOffset" else "$hijriOffset",
                        color = LexoraColors.TextPrimary,
                        fontWeight = FontWeight.Bold,
                        fontSize = 13.sp
                    )
                    Spacer(Modifier.width(8.dp))
                    LexoraPill(text = "+", selected = false) {
                        hijriOffset = (hijriOffset + 1).coerceIn(-2, 2)
                        HijriPrefs.setOffset(context, hijriOffset)
                        localRefresh++
                    }
                }
            }
        }

        Spacer(Modifier.height(16.dp))

        // Ask section
        GlassCard(accent = LexoraGradient) {
            Column {
                Text(
                    if (isBn) "তারিখ নিয়ে প্রশ্ন করুন" else "Ask about dates",
                    style = MaterialTheme.typography.titleMedium,
                    color = LexoraColors.TextPrimary
                )
                Spacer(Modifier.height(4.dp))
                Text(
                    if (isBn) "যেমন: “আজ বাংলা ও আরবি কত তারিখ?”, “আগামী শুক্রবার কী বার ও কিসের ছুটি?”, “এই মাসে কবে বন্ধ আছে?”"
                    else "For example: “What is today's Bangla and Hijri date?”, “Next Friday — which day and holiday?”, “Which days are holidays this month?”",
                    color = LexoraColors.TextSecondary,
                    fontSize = 12.sp,
                    lineHeight = 18.sp
                )
                Spacer(Modifier.height(10.dp))
                OutlinedTextField(
                    value = query,
                    onValueChange = { query = it },
                    modifier = Modifier.fillMaxWidth(),
                    placeholder = {
                        Text(
                            if (isBn) "আপনার প্রশ্ন লিখুন…" else "Type your question…",
                            color = LexoraColors.TextMuted
                        )
                    },
                    shape = RoundedCornerShape(16.dp),
                    colors = OutlinedTextFieldDefaults.colors(
                        focusedBorderColor = LexoraColors.Cyan,
                        unfocusedBorderColor = LexoraColors.Border,
                        focusedTextColor = LexoraColors.TextPrimary,
                        unfocusedTextColor = LexoraColors.TextPrimary,
                        cursorColor = LexoraColors.Cyan,
                        focusedContainerColor = Color(0x12000000),
                        unfocusedContainerColor = Color(0x0A000000)
                    ),
                    maxLines = 3
                )
                Spacer(Modifier.height(10.dp))
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    GradientButton(
                        text = if (isBn) "উত্তর নিন" else "Get answer",
                        icon = Icons.Rounded.Send,
                        enabled = query.isNotBlank(),
                        modifier = Modifier.weight(1f),
                        onClick = {
                            onAsk(query.trim())
                        }
                    )
                    VoiceOrb(listening = exchange.isListening, size = 48.dp) { onRequestListen() }
                }
                if (askAnswer != null) {
                    Spacer(Modifier.height(12.dp))
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(16.dp))
                            .background(Brush.linearGradient(listOf(Color(0x267C6CFF), Color(0x1422D3EE))))
                            .padding(12.dp)
                    ) {
                        Text(
                            askAnswer.text,
                            style = MaterialTheme.typography.bodyMedium,
                            color = LexoraColors.TextPrimary
                        )
                        Spacer(Modifier.height(8.dp))
                        LexoraPill(
                            text = if (isBn) "উত্তরটি শুনুন" else "Hear the answer",
                            selected = false
                        ) { LexoraVoiceEngine.speak(askAnswer.text) }
                    }
                }
                if (exchange.answer.isNotBlank()) {
                    Spacer(Modifier.height(12.dp))
                    Text(
                        if (isBn) "ভয়েস প্রশ্ন: “${exchange.question}”" else "Voice question: “${exchange.question}”",
                        color = LexoraColors.Cyan,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.SemiBold
                    )
                    Spacer(Modifier.height(4.dp))
                    Text(exchange.answer, style = MaterialTheme.typography.bodyMedium, color = LexoraColors.TextPrimary)
                    Spacer(Modifier.height(8.dp))
                    LexoraPill(
                        text = if (isBn) "আবার শুনুন" else "Play again",
                        selected = false
                    ) { LexoraVoiceEngine.speak(exchange.answer) }
                }
            }
        }

        Spacer(Modifier.height(28.dp))
    }
}

@Composable
private fun DayCell(
    view: DayView,
    isBn: Boolean,
    isToday: Boolean,
    isSelected: Boolean,
    onClick: () -> Unit
) {
    val shape = RoundedCornerShape(12.dp)
    val bg = when {
        isToday -> Brush.linearGradient(listOf(Color(0x668B5CF6), Color(0x5522D3EE)))
        isSelected -> Brush.linearGradient(listOf(Color(0x337C6CFF), Color(0x2222D3EE)))
        view.isHoliday -> Brush.linearGradient(listOf(Color(0x33FBBF24), Color(0x18FBBF24)))
        else -> Brush.linearGradient(listOf(Color(0x10FFFFFF), Color(0x08FFFFFF)))
    }
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .height(58.dp)
            .clip(shape)
            .background(bg)
            .border(
                width = if (isToday) 1.6.dp else 0.6.dp,
                color = when {
                    isToday -> LexoraColors.Cyan
                    isSelected -> LexoraColors.Indigo
                    else -> LexoraColors.Border
                },
                shape = shape
            )
            .clickable { onClick() }
            .padding(vertical = 4.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center
    ) {
        Text(
            if (isBn) TripleDateEngine.toBanglaDigits(view.gregorianDay) else view.gregorianDay.toString(),
            color = if (view.isHoliday) LexoraColors.Amber else LexoraColors.TextPrimary,
            fontSize = 14.sp,
            fontWeight = FontWeight.Bold
        )
        Text(
            TripleDateEngine.toBanglaDigits(view.banglaDay),
            color = LexoraColors.Mint.copy(alpha = 0.9f),
            fontSize = 8.5.sp,
            lineHeight = 10.sp
        )
        Text(
            TripleDateEngine.toArabicIndicDigits(view.hijriDay),
            color = LexoraColors.Pink.copy(alpha = 0.9f),
            fontSize = 8.5.sp,
            lineHeight = 10.sp
        )
    }
}

@Composable
private fun ReportCard(report: CalendarImportReport, isBn: Boolean) {
    val color = if (report.ok) LexoraColors.Mint else LexoraColors.Rose
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(16.dp))
            .background(color.copy(alpha = 0.1f))
            .border(1.dp, color.copy(alpha = 0.3f), RoundedCornerShape(16.dp))
            .padding(12.dp)
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Icon(Icons.Rounded.CloudUpload, null, tint = color, modifier = Modifier.size(18.dp))
            Spacer(Modifier.width(8.dp))
            Text(
                if (report.ok) (if (isBn) "ইমপোর্ট সম্পন্ন" else "Import complete") else (if (isBn) "ইমপোর্টে সমস্যা" else "Import issue"),
                color = color,
                fontWeight = FontWeight.Bold,
                fontSize = 13.sp
            )
        }
        Spacer(Modifier.height(6.dp))
        if (report.ok) {
            Text(
                if (isBn)
                    "${report.englishMonthLabel ?: ""} ${report.banglaMonthLabel ?: ""} ${report.hijriMonthLabel ?: ""} — ${TripleDateEngine.toBanglaDigits(report.parsedDays)} দিন পড়া হয়েছে, ${TripleDateEngine.toBanglaDigits(report.filledDays)} দিন অটো পূরণ, ${TripleDateEngine.toBanglaDigits(report.holidayCount)} টি ছুটি।"
                else
                    "${report.englishMonthLabel ?: ""} ${report.banglaMonthLabel ?: ""} ${report.hijriMonthLabel ?: ""} — ${report.parsedDays} days read, ${report.filledDays} auto-filled, ${report.holidayCount} holidays.",
                color = LexoraColors.TextPrimary,
                fontSize = 12.sp,
                lineHeight = 18.sp
            )
            if (report.pages > 1) {
                Text(
                    if (isBn) "${TripleDateEngine.toBanglaDigits(report.pages)} পৃষ্ঠা প্রসেস হয়েছে।" else "${report.pages} pages processed.",
                    color = LexoraColors.TextSecondary,
                    fontSize = 11.5.sp
                )
            }
        } else if (report.error != null) {
            Text(report.error, color = LexoraColors.TextPrimary, fontSize = 12.sp, lineHeight = 18.sp)
        }
        val warnings = report.warnings.filter { it.isNotBlank() }.take(3)
        if (warnings.isNotEmpty()) {
            Spacer(Modifier.height(4.dp))
            for (w in warnings) {
                Text("• $w", color = LexoraColors.TextSecondary, fontSize = 11.sp, lineHeight = 16.sp)
            }
        }
    }
}
