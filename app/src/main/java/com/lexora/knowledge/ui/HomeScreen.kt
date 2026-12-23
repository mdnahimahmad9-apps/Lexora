package com.lexora.knowledge.ui

import androidx.compose.foundation.background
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
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.CalendarMonth
import androidx.compose.material.icons.rounded.GraphicEq
import androidx.compose.material.icons.rounded.LibraryBooks
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material.icons.rounded.MenuBook
import androidx.compose.material.icons.rounded.Mic
import androidx.compose.material.icons.rounded.RecordVoiceOver
import androidx.compose.material.icons.rounded.Translate
import androidx.compose.material.icons.rounded.VolumeUp
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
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
import com.lexora.knowledge.books.BookStore
import com.lexora.knowledge.calendar.CalendarReasoner
import com.lexora.knowledge.calendar.CalendarStore
import com.lexora.knowledge.data.HijriPrefs
import com.lexora.knowledge.data.LexoraPrefs
import com.lexora.knowledge.service.AssistantExchange
import com.lexora.knowledge.ui.theme.LexoraColors
import com.lexora.knowledge.ui.theme.LexoraGradient
import com.lexora.knowledge.ui.theme.LexoraGradientCool
import com.lexora.knowledge.ui.theme.LexoraGradientWarm
import com.lexora.knowledge.voice.LexoraVoiceEngine
import com.lexora.knowledge.voice.SpeechLang
import java.time.LocalDate

object LexoraTabs {
    const val HOME = 0
    const val VOICE = 1
    const val CALENDAR = 2
    const val BOOKS = 3
    const val SETTINGS = 4
}

@Composable
fun HomeScreen(
    isBn: Boolean,
    voiceReady: Boolean,
    exchange: AssistantExchange,
    refreshKey: Int,
    onToggleLang: () -> Unit,
    onListen: () -> Unit,
    onNavigate: (Int) -> Unit,
    onOpenCalendarImage: () -> Unit,
    onOpenBookPicker: () -> Unit
) {
    val context = LocalContext.current
    val prefs = remember { LexoraPrefs.get() }

    val day = remember(refreshKey) {
        CalendarReasoner.dayView(
            LocalDate.now(),
            runCatching { CalendarStore.get(context) }.getOrNull(),
            HijriPrefs.offset(context)
        )
    }
    val stats = remember(refreshKey) {
        val books = runCatching { BookStore.get(context).stats() }.getOrDefault(Triple(0, 0, 0))
        val calDays = runCatching { CalendarStore.get(context).countDays() }.getOrDefault(0)
        Triple(books.first, calDays, books.second)
    }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 18.dp)
    ) {
        Spacer(Modifier.height(14.dp))

        // Top brand bar
        Row(verticalAlignment = Alignment.CenterVertically) {
            LexoraLogo(size = 44.dp)
            Spacer(Modifier.width(11.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    "Lexora",
                    color = LexoraColors.TextPrimary,
                    fontSize = 24.sp,
                    fontWeight = FontWeight.ExtraBold,
                    letterSpacing = (-0.5).sp
                )
                Text(
                    if (isBn) "অফলাইন ভয়েস · ক্যালেন্ডার · বই" else "Offline voice · Calendar · Books",
                    color = LexoraColors.TextSecondary,
                    fontSize = 11.5.sp
                )
            }
            LexoraPill(
                text = if (isBn) "বাংলা" else "English",
                selected = true,
                onClick = onToggleLang
            )
        }

        Spacer(Modifier.height(22.dp))

        val hour = remember { java.util.Calendar.getInstance().get(java.util.Calendar.HOUR_OF_DAY) }
        val greeting = when {
            isBn && hour in 5..11 -> "শুভ সকাল"
            isBn && hour in 12..16 -> "শুভ দুপুর"
            isBn && hour in 17..19 -> "শুভ সন্ধ্যা"
            isBn -> "শুভ রাত্রি"
            hour in 5..11 -> "Good morning"
            hour in 12..16 -> "Good afternoon"
            hour in 17..19 -> "Good evening"
            else -> "Good night"
        }
        Text(greeting, style = MaterialTheme.typography.headlineLarge, color = LexoraColors.TextPrimary)
        Text(
            if (isBn) "আপনার কণ্ঠ, ক্যালেন্ডার আর বই — সব এক জায়গায়, সম্পূর্ণ অফলাইনে।"
            else "Your voice, calendar and books — together and fully offline.",
            style = MaterialTheme.typography.bodyMedium,
            color = LexoraColors.TextSecondary
        )

        Spacer(Modifier.height(18.dp))

        // Hero date card
        GlassCard(accent = LexoraGradient, padding = 20.dp) {
            Column {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Box(
                        modifier = Modifier
                            .size(8.dp)
                            .clip(CircleShape)
                            .background(LexoraColors.Cyan)
                    )
                    Spacer(Modifier.width(8.dp))
                    Text(
                        if (isBn) "আজকের তারিখ" else "Today",
                        color = LexoraColors.TextSecondary,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.SemiBold,
                        letterSpacing = 0.6.sp
                    )
                    Spacer(Modifier.weight(1f))
                    if (day.isHoliday) {
                        InfoChip(
                            text = if (isBn) "ছুটি" else "Holiday",
                            color = LexoraColors.Amber
                        )
                    }
                }
                Spacer(Modifier.height(8.dp))
                Text(
                    if (isBn) day.weekdayBn else day.weekdayEn,
                    style = MaterialTheme.typography.headlineMedium,
                    color = LexoraColors.TextPrimary
                )
                Spacer(Modifier.height(14.dp))

                DateRow(
                    color = LexoraColors.Cyan,
                    label = if (isBn) "ইংরেজি" else "English",
                    value = if (isBn)
                        "${com.lexora.knowledge.calendar.TripleDateEngine.banglaOrdinal(day.gregorianDay)} ${day.englishMonthBn} ${com.lexora.knowledge.calendar.TripleDateEngine.toBanglaDigits(day.gregorianYear)}"
                    else "${com.lexora.knowledge.calendar.TripleDateEngine.englishOrdinal(day.gregorianDay)} ${day.englishMonthEn} ${day.gregorianYear}"
                )
                Spacer(Modifier.height(7.dp))
                DateRow(
                    color = LexoraColors.Mint,
                    label = if (isBn) "বাংলা" else "Bangla",
                    value = if (isBn)
                        "${com.lexora.knowledge.calendar.TripleDateEngine.banglaOrdinal(day.banglaDay)} ${day.banglaMonthBn} ${com.lexora.knowledge.calendar.TripleDateEngine.toBanglaDigits(day.banglaYear)}"
                    else "${day.banglaDay} ${day.banglaMonthEn} ${day.banglaYear}"
                )
                Spacer(Modifier.height(7.dp))
                DateRow(
                    color = LexoraColors.Pink,
                    label = if (isBn) "হিজরি" else "Hijri",
                    value = if (isBn)
                        "${com.lexora.knowledge.calendar.TripleDateEngine.toBanglaDigits(day.hijriDay)} ${day.hijriMonthBn} ${com.lexora.knowledge.calendar.TripleDateEngine.toBanglaDigits(day.hijriYear)}"
                    else "${day.hijriDay} ${day.hijriMonthEn} ${day.hijriYear}"
                )

                if (day.holidayName != null) {
                    Spacer(Modifier.height(12.dp))
                    Text(
                        if (isBn) "🎉 ${day.holidayName}" else "🎉 ${day.holidayName}",
                        color = LexoraColors.Amber,
                        fontSize = 12.5.sp,
                        fontWeight = FontWeight.SemiBold
                    )
                }

                Spacer(Modifier.height(16.dp))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    GradientButton(
                        text = if (isBn) "তারিখ শুনুন" else "Hear the date",
                        icon = Icons.Rounded.VolumeUp,
                        modifier = Modifier.weight(1f),
                        onClick = {
                            val text = if (isBn)
                                "আজ ${day.weekdayBn}, ইংরেজি ${com.lexora.knowledge.calendar.TripleDateEngine.banglaOrdinal(day.gregorianDay)} ${day.englishMonthBn} ${com.lexora.knowledge.calendar.TripleDateEngine.toBanglaDigits(day.gregorianYear)}, বাংলা ${com.lexora.knowledge.calendar.TripleDateEngine.banglaOrdinal(day.banglaDay)} ${day.banglaMonthBn} ${com.lexora.knowledge.calendar.TripleDateEngine.toBanglaDigits(day.banglaYear)}, আর হিজরি ${com.lexora.knowledge.calendar.TripleDateEngine.toBanglaDigits(day.hijriDay)} ${day.hijriMonthBn} ${com.lexora.knowledge.calendar.TripleDateEngine.toBanglaDigits(day.hijriYear)}।"
                            else
                                "Today is ${day.weekdayEn}, ${day.gregorianDay} ${day.englishMonthEn} ${day.gregorianYear}. Bangla date ${day.banglaDay} ${day.banglaMonthEn} ${day.banglaYear}. Hijri date ${day.hijriDay} ${day.hijriMonthEn} ${day.hijriYear}."
                            LexoraVoiceEngine.speak(text)
                        }
                    )
                    Spacer(Modifier.width(14.dp))
                    VoiceOrb(listening = false, size = 58.dp) { onListen() }
                }
            }
        }

        Spacer(Modifier.height(20.dp))

        // Quick stats
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            StatTile(
                icon = Icons.Rounded.MenuBook,
                value = stats.first.toString(),
                label = if (isBn) "বই" else "Books",
                accent = LexoraGradientWarm,
                modifier = Modifier.weight(1f)
            )
            StatTile(
                icon = Icons.Rounded.CalendarMonth,
                value = stats.second.toString(),
                label = if (isBn) "ক্যালেন্ডার দিন" else "Calendar days",
                accent = LexoraGradientCool,
                modifier = Modifier.weight(1f)
            )
            StatTile(
                icon = Icons.Rounded.GraphicEq,
                value = if (voiceReady) (if (isBn) "সক্রিয়" else "Ready") else (if (isBn) "প্রস্তুত হচ্ছে" else "Starting"),
                label = if (isBn) "সিস্টেম ভয়েস" else "System voice",
                accent = LexoraGradient,
                modifier = Modifier.weight(1f)
            )
        }

        Spacer(Modifier.height(22.dp))

        SectionHeader(
            title = if (isBn) "দ্রুত কাজ" else "Quick actions",
            subtitle = if (isBn) "এক ট্যাপে শুরু করুন" else "Start with one tap"
        )
        Spacer(Modifier.height(12.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            ActionTile(
                icon = Icons.Rounded.CalendarMonth,
                title = if (isBn) "ক্যালেন্ডার" else "Calendar",
                subtitle = if (isBn) "ছবি বা PDF যোগ করুন" else "Add an image or PDF",
                accent = LexoraGradientCool,
                modifier = Modifier.weight(1f)
            ) { onOpenCalendarImage() }
            ActionTile(
                icon = Icons.Rounded.LibraryBooks,
                title = if (isBn) "বই যোগ করুন" else "Add books",
                subtitle = if (isBn) "PDF · EPUB · TXT · JSON" else "PDF · EPUB · TXT · JSON",
                accent = LexoraGradientWarm,
                modifier = Modifier.weight(1f)
            ) { onOpenBookPicker() }
        }
        Spacer(Modifier.height(10.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            ActionTile(
                icon = Icons.Rounded.RecordVoiceOver,
                title = if (isBn) "ভয়েস সেটআপ" else "Voice setup",
                subtitle = if (isBn) "সিস্টেম ভয়েস লক করুন" else "Lock your system voice",
                accent = LexoraGradient,
                modifier = Modifier.weight(1f)
            ) { onNavigate(LexoraTabs.VOICE) }
            ActionTile(
                icon = Icons.Rounded.AutoAwesome,
                title = if (isBn) "প্রশ্ন করুন" else "Ask",
                subtitle = if (isBn) "তারিখ বা বই থেকে" else "Date or book",
                accent = listOf(LexoraColors.Mint, LexoraColors.Cyan),
                modifier = Modifier.weight(1f)
            ) { onNavigate(LexoraTabs.CALENDAR) }
        }

        if (exchange.answer.isNotBlank()) {
            Spacer(Modifier.height(22.dp))
            SectionHeader(
                title = if (isBn) "সর্বশেষ উত্তর" else "Latest answer",
                subtitle = exchange.sourceLabel.takeIf { it.isNotBlank() }
            )
            Spacer(Modifier.height(10.dp))
            GlassCard(accent = LexoraGradientWarm) {
                Column {
                    if (exchange.question.isNotBlank()) {
                        Text(
                            "“${exchange.question}”",
                            color = LexoraColors.Cyan,
                            fontSize = 12.5.sp,
                            fontWeight = FontWeight.SemiBold
                        )
                        Spacer(Modifier.height(7.dp))
                    }
                    Text(exchange.answer, style = MaterialTheme.typography.bodyMedium, color = LexoraColors.TextPrimary)
                    Spacer(Modifier.height(12.dp))
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        LexoraPill(
                            text = if (isBn) "আবার শুনুন" else "Play again",
                            selected = false,
                            accent = LexoraGradient
                        ) { LexoraVoiceEngine.speak(exchange.answer) }
                        Spacer(Modifier.width(8.dp))
                        Text(
                            if (isBn) "সিস্টেম ভয়েসে পড়া হবে" else "Spoken by system voice",
                            color = LexoraColors.TextMuted,
                            fontSize = 11.sp
                        )
                    }
                }
            }
        }

        Spacer(Modifier.height(22.dp))
        SectionHeader(
            title = if (isBn) "Lexora-তে কী আছে" else "What is inside Lexora",
            subtitle = if (isBn) "সবকিছু ফোনেই চলে, ইন্টারনেট ছাড়া" else "Everything runs on the phone, without internet"
        )
        Spacer(Modifier.height(10.dp))
        GlassCard(padding = 16.dp) {
            Column {
                FeatureRow(
                    icon = Icons.Rounded.Translate,
                    title = if (isBn) "এক কণ্ঠে তিন ভাষা" else "Three languages, one voice",
                    body = if (isBn) "ফোনের সিস্টেম TTS ভয়েস বাংলা, আরবি ও ইংরেজি একই সুরে পড়ে।"
                    else "The phone's system TTS voice reads Bangla, Arabic and English with the same tone."
                )
                Spacer(Modifier.height(14.dp))
                FeatureRow(
                    icon = Icons.Rounded.CalendarMonth,
                    title = if (isBn) "স্মার্ট ক্যালেন্ডার রিডার" else "Smart calendar reader",
                    body = if (isBn) "ছবি বা PDF থেকে ইংরেজি, বাংলা ও হিজরি তারিখ, ছুটি ও মাস নিজে বের করে।"
                    else "Reads English, Bangla and Hijri dates, holidays and month names from images or PDFs."
                )
                Spacer(Modifier.height(14.dp))
                FeatureRow(
                    icon = Icons.Rounded.LibraryBooks,
                    title = if (isBn) "হাইব্রিড বই সার্চ" else "Hybrid book search",
                    body = if (isBn) "FTS5 + ভেক্টর + নেটিভ mmap ইঞ্জিন মিলিয়ে বই থেকে সঠিক পৃষ্ঠা খুঁজে বলে।"
                    else "FTS5 + vectors + a native mmap engine find the right page in your books."
                )
                Spacer(Modifier.height(14.dp))
                FeatureRow(
                    icon = Icons.Rounded.Lock,
                    title = if (isBn) "সম্পূর্ণ অফলাইন" else "Fully offline",
                    body = if (isBn) "অ্যাপে ইন্টারনেট অনুমতি নেই। বই, ক্যালেন্ডার ও ভয়েস ডেটা ফোনেই থাকে।"
                    else "The app has no internet permission. Books, calendar and voice data stay on the phone."
                )
            }
        }

        Spacer(Modifier.height(30.dp))
        Text(
            if (isBn) "Lexora · তৈরি হয়েছে যত্নে" else "Lexora · crafted with care",
            color = LexoraColors.TextMuted,
            fontSize = 11.sp,
            textAlign = TextAlign.Center,
            modifier = Modifier.fillMaxWidth()
        )
        Spacer(Modifier.height(26.dp))
    }
}

@Composable
private fun DateRow(color: Color, label: String, value: String) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Box(
            modifier = Modifier
                .size(30.dp)
                .clip(CircleShape)
                .background(color.copy(alpha = 0.16f)),
            contentAlignment = Alignment.Center
        ) {
            Box(modifier = Modifier.size(8.dp).clip(CircleShape).background(color))
        }
        Spacer(Modifier.width(10.dp))
        Column {
            Text(label, color = LexoraColors.TextMuted, fontSize = 10.5.sp, fontWeight = FontWeight.SemiBold)
            Text(value, color = LexoraColors.TextPrimary, fontSize = 15.5.sp, fontWeight = FontWeight.SemiBold)
        }
    }
}

@Composable
private fun FeatureRow(icon: androidx.compose.ui.graphics.vector.ImageVector, title: String, body: String) {
    Row(verticalAlignment = Alignment.Top) {
        Box(
            modifier = Modifier
                .size(36.dp)
                .clip(androidx.compose.foundation.shape.RoundedCornerShape(12.dp))
                .background(Brush.linearGradient(listOf(Color(0x337C6CFF), Color(0x2222D3EE)))),
            contentAlignment = Alignment.Center
        ) {
            Icon(icon, null, tint = LexoraColors.Cyan, modifier = Modifier.size(19.dp))
        }
        Spacer(Modifier.width(12.dp))
        Column(modifier = Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.titleSmall, color = LexoraColors.TextPrimary)
            Spacer(Modifier.height(2.dp))
            Text(body, style = MaterialTheme.typography.bodySmall, color = LexoraColors.TextSecondary)
        }
    }
}
