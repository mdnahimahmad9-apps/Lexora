package com.lexora.knowledge.ui

import androidx.compose.foundation.background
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
import androidx.compose.material.icons.rounded.ChevronRight
import androidx.compose.material.icons.rounded.DeleteSweep
import androidx.compose.material.icons.rounded.Info
import androidx.compose.material.icons.rounded.Language
import androidx.compose.material.icons.rounded.LibraryBooks
import androidx.compose.material.icons.rounded.NotificationsActive
import androidx.compose.material.icons.rounded.RecordVoiceOver
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.lexora.knowledge.books.BookStore
import com.lexora.knowledge.calendar.CalendarStore
import com.lexora.knowledge.calendar.TripleDateEngine
import com.lexora.knowledge.ui.theme.LexoraColors
import com.lexora.knowledge.ui.theme.LexoraGradient
import com.lexora.knowledge.ui.theme.LexoraGradientCool
import com.lexora.knowledge.ui.theme.LexoraGradientWarm

@Composable
fun SettingsScreen(
    isBn: Boolean,
    voiceReady: Boolean,
    refreshKey: Int,
    onToggleLang: () -> Unit,
    onOpenNotificationSettings: () -> Unit,
    onOpenTtsSettings: () -> Unit,
    onClearCalendar: () -> Unit,
    onClearBooks: () -> Unit
) {
    val context = androidx.compose.ui.platform.LocalContext.current
    var confirmCalendar by remember { mutableStateOf(false) }
    var confirmBooks by remember { mutableStateOf(false) }
    val bookCount = remember(refreshKey) { runCatching { BookStore.get(context).stats().first }.getOrDefault(0) }
    val calendarDays = remember(refreshKey) { runCatching { CalendarStore.get(context).countDays() }.getOrDefault(0) }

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
            Column {
                Text(
                    if (isBn) "সেটিংস" else "Settings",
                    style = MaterialTheme.typography.headlineMedium,
                    color = LexoraColors.TextPrimary
                )
                Text(
                    if (isBn) "ভাষা, ভয়েস, অনুমতি ও ডেটা" else "Language, voice, permissions and data",
                    style = MaterialTheme.typography.bodySmall,
                    color = LexoraColors.TextSecondary
                )
            }
        }

        Spacer(Modifier.height(18.dp))

        GlassCard(accent = LexoraGradientCool) {
            Column {
                SettingRow(
                    icon = Icons.Rounded.Language,
                    title = if (isBn) "অ্যাপের ভাষা" else "App language",
                    subtitle = if (isBn) "বর্তমানে বাংলা" else "Currently English",
                    onClick = onToggleLang
                )
                Spacer(Modifier.height(10.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    LexoraPill(text = "বাংলা", selected = isBn) { if (!isBn) onToggleLang() }
                    LexoraPill(text = "English", selected = !isBn) { if (isBn) onToggleLang() }
                }
            }
        }

        Spacer(Modifier.height(14.dp))

        GlassCard(accent = LexoraGradient) {
            Column {
                Text(
                    if (isBn) "ভয়েস ও পড়া" else "Voice and reading",
                    style = MaterialTheme.typography.titleMedium,
                    color = LexoraColors.TextPrimary
                )
                Spacer(Modifier.height(10.dp))
                SettingRow(
                    icon = Icons.Rounded.RecordVoiceOver,
                    title = if (isBn) "সিস্টেম TTS সেটিংস" else "System TTS settings",
                    subtitle = if (isBn) "ফোনের ভয়েস, ভাষা ও ডেটা ডাউনলোড এখানে বদলান" else "Change phone voice, language and downloads here",
                    onClick = onOpenTtsSettings
                )
                Spacer(Modifier.height(10.dp))
                SettingRow(
                    icon = Icons.Rounded.NotificationsActive,
                    title = if (isBn) "নোটিফিকেশন অ্যাক্সেস" else "Notification access",
                    subtitle = if (isBn) "নোটিফিকেশন পড়ে শোনাতে অনুমতি দিন" else "Grant access to read notifications aloud",
                    onClick = onOpenNotificationSettings
                )
                Spacer(Modifier.height(10.dp))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        if (isBn) "ভয়েস ইঞ্জিনের অবস্থা" else "Voice engine status",
                        color = LexoraColors.TextSecondary,
                        fontSize = 12.5.sp,
                        modifier = Modifier.weight(1f)
                    )
                    InfoChip(
                        text = if (voiceReady) (if (isBn) "প্রস্তুত" else "Ready") else (if (isBn) "প্রস্তুত হচ্ছে" else "Starting"),
                        color = if (voiceReady) LexoraColors.Mint else LexoraColors.Amber
                    )
                }
            }
        }

        Spacer(Modifier.height(14.dp))

        GlassCard(accent = LexoraGradientWarm) {
            Column {
                Text(
                    if (isBn) "ফোনের ডেটা" else "Data on this phone",
                    style = MaterialTheme.typography.titleMedium,
                    color = LexoraColors.TextPrimary
                )
                Spacer(Modifier.height(10.dp))
                KeyRow(
                    if (isBn) "ইমপোর্ট করা ক্যালেন্ডার" else "Imported calendar days",
                    if (isBn) "${TripleDateEngine.toBanglaDigits(calendarDays)} দিন" else "$calendarDays days"
                )
                Spacer(Modifier.height(6.dp))
                KeyRow(
                    if (isBn) "লাইব্রেরির বই" else "Library books",
                    if (isBn) "${TripleDateEngine.toBanglaDigits(bookCount)} টি" else "$bookCount"
                )
                Spacer(Modifier.height(12.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    LexoraPill(
                        text = if (isBn) "ক্যালেন্ডার মুছুন" else "Clear calendar",
                        selected = false,
                        accent = LexoraGradientWarm,
                        modifier = Modifier.weight(1f)
                    ) { if (calendarDays > 0) confirmCalendar = true }
                    LexoraPill(
                        text = if (isBn) "বই মুছুন" else "Clear books",
                        selected = false,
                        accent = LexoraGradientWarm,
                        modifier = Modifier.weight(1f)
                    ) { if (bookCount > 0) confirmBooks = true }
                }
            }
        }

        Spacer(Modifier.height(14.dp))

        GlassCard(accent = listOf(LexoraColors.Violet, LexoraColors.Pink)) {
            Column {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Box(
                        modifier = Modifier
                            .size(40.dp)
                            .clip(RoundedCornerShape(14.dp))
                            .background(Brush.linearGradient(listOf(Color(0x337C6CFF), Color(0x22F472B6)))),
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(Icons.Rounded.Info, null, tint = LexoraColors.Violet, modifier = Modifier.size(21.dp))
                    }
                    Spacer(Modifier.width(11.dp))
                    Column {
                        Text("Lexora", style = MaterialTheme.typography.titleMedium, color = LexoraColors.TextPrimary)
                        Text(
                            "v${com.lexora.app.BuildConfig.VERSION_NAME} · ${if (isBn) "সম্পূর্ণ অফলাইন" else "Fully offline"}",
                            color = LexoraColors.TextSecondary,
                            fontSize = 12.sp
                        )
                    }
                }
                Spacer(Modifier.height(12.dp))
                AboutLine(if (isBn) "ভয়েস: ফোনের সিস্টেম TTS, বাংলা-আরবি-ইংরেজি স্ক্রিপ্ট রাউটিং, জিরো-টাচ ভয়েস ক্যাপচার" else "Voice: phone system TTS, Bangla-Arabic-English script routing, zero-touch voice capture")
                AboutLine(if (isBn) "ক্যালেন্ডার: OCR গ্রিড পার্সার, লাল কালির ছুটি, মাস ম্যাপিং, সেলফ-হিলিং, টেম্পোরাল প্রশ্নোত্তর" else "Calendar: OCR grid parser, red-ink holidays, month mapping, self-healing, temporal Q&A")
                AboutLine(if (isBn) "বই: PDF/EPUB/TXT/JSON, FTS5 + ভেক্টর + C++ mmap, RRF হাইব্রিড সার্চ, পৃষ্ঠা-রেফারেন্স উত্তর" else "Books: PDF/EPUB/TXT/JSON, FTS5 + vectors + C++ mmap, RRF hybrid search, page-referenced answers")
                AboutLine(if (isBn) "অনুমতি: ইন্টারনেট নেই। মাইক্রোফোন শুধু ভয়েস প্রশ্নের সময়, অফলাইন রিকগনিশনে।" else "Permissions: no internet. Microphone only while asking by voice, with offline recognition.")
            }
        }

        Spacer(Modifier.height(28.dp))
    }

    if (confirmCalendar) {
        AlertDialog(
            onDismissRequest = { confirmCalendar = false },
            containerColor = LexoraColors.CardHigh,
            titleContentColor = LexoraColors.TextPrimary,
            textContentColor = LexoraColors.TextSecondary,
            title = { Text(if (isBn) "ক্যালেন্ডার ডেটা মুছবেন?" else "Clear calendar data?") },
            text = { Text(if (isBn) "ইমপোর্ট করা সব তারিখ ও ছুটি মুছে যাবে। ফর্মুলা দিয়ে হিসাব করা তারিখ তখনো কাজ করবে।" else "All imported dates and holidays will be removed. Formula-based dates will still work.") },
            confirmButton = {
                TextButton(onClick = {
                    confirmCalendar = false
                    onClearCalendar()
                }) { Text(if (isBn) "মুছুন" else "Clear", color = LexoraColors.Rose, fontWeight = FontWeight.Bold) }
            },
            dismissButton = {
                TextButton(onClick = { confirmCalendar = false }) { Text(if (isBn) "থাক" else "Cancel", color = LexoraColors.TextSecondary) }
            }
        )
    }
    if (confirmBooks) {
        AlertDialog(
            onDismissRequest = { confirmBooks = false },
            containerColor = LexoraColors.CardHigh,
            titleContentColor = LexoraColors.TextPrimary,
            textContentColor = LexoraColors.TextSecondary,
            title = { Text(if (isBn) "সব বই মুছবেন?" else "Clear all books?") },
            text = { Text(if (isBn) "লাইব্রেরির সব বই ও সার্চ ইনডেক্স মুছে যাবে।" else "All books and the search index will be removed.") },
            confirmButton = {
                TextButton(onClick = {
                    confirmBooks = false
                    onClearBooks()
                }) { Text(if (isBn) "মুছুন" else "Clear", color = LexoraColors.Rose, fontWeight = FontWeight.Bold) }
            },
            dismissButton = {
                TextButton(onClick = { confirmBooks = false }) { Text(if (isBn) "থাক" else "Cancel", color = LexoraColors.TextSecondary) }
            }
        )
    }
}

@Composable
private fun SettingRow(icon: ImageVector, title: String, subtitle: String, onClick: () -> Unit) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(14.dp))
            .clickable { onClick() }
            .padding(vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Box(
            modifier = Modifier
                .size(36.dp)
                .clip(RoundedCornerShape(12.dp))
                .background(Color(0x14FFFFFF)),
            contentAlignment = Alignment.Center
        ) {
            Icon(icon, null, tint = LexoraColors.Cyan, modifier = Modifier.size(19.dp))
        }
        Spacer(Modifier.width(11.dp))
        Column(modifier = Modifier.weight(1f)) {
            Text(title, color = LexoraColors.TextPrimary, fontSize = 13.5.sp, fontWeight = FontWeight.SemiBold)
            Text(subtitle, color = LexoraColors.TextSecondary, fontSize = 11.5.sp, lineHeight = 16.sp)
        }
        Icon(Icons.Rounded.ChevronRight, null, tint = LexoraColors.TextMuted)
    }
}

@Composable
private fun KeyRow(label: String, value: String) {
    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
        Text(label, color = LexoraColors.TextSecondary, fontSize = 12.5.sp, modifier = Modifier.weight(1f))
        Text(value, color = LexoraColors.TextPrimary, fontSize = 12.5.sp, fontWeight = FontWeight.Bold)
    }
}

@Composable
private fun AboutLine(text: String) {
    Row(verticalAlignment = Alignment.Top, modifier = Modifier.padding(vertical = 3.dp)) {
        Box(
            modifier = Modifier
                .padding(top = 6.dp)
                .size(5.dp)
                .clip(RoundedCornerShape(50))
                .background(LexoraColors.Cyan)
        )
        Spacer(Modifier.width(8.dp))
        Text(text, color = LexoraColors.TextSecondary, fontSize = 11.5.sp, lineHeight = 17.sp)
    }
}
