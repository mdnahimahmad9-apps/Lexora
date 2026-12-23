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
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.AutoStories
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.LibraryBooks
import androidx.compose.material.icons.rounded.MenuBook
import androidx.compose.material.icons.rounded.Send
import androidx.compose.material.icons.rounded.VolumeUp
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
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
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.lexora.knowledge.books.Book
import com.lexora.knowledge.books.BookAnswer
import com.lexora.knowledge.books.BookStore
import com.lexora.knowledge.ui.theme.LexoraColors
import com.lexora.knowledge.ui.theme.LexoraGradient
import com.lexora.knowledge.ui.theme.LexoraGradientCool
import com.lexora.knowledge.ui.theme.LexoraGradientWarm
import com.lexora.knowledge.voice.LexoraVoiceEngine
import java.util.Locale

@Composable
fun BooksScreen(
    isBn: Boolean,
    busy: Boolean,
    busyLabel: String,
    message: String?,
    answer: BookAnswer?,
    refreshKey: Int,
    onPickBooks: () -> Unit,
    onAsk: (String) -> Unit,
    onDeleteBook: (Book) -> Unit,
    onRequestListen: () -> Unit
) {
    val context = LocalContext.current
    val store = remember { runCatching { BookStore.get(context) }.getOrNull() }
    val books = remember(refreshKey) { runCatching { store?.listBooks() }.getOrNull().orEmpty() }
    val stats = remember(refreshKey) { runCatching { store?.stats() }.getOrNull() ?: Triple(0, 0, 0) }
    var query by remember { mutableStateOf("") }
    var deleteTarget by remember { mutableStateOf<Book?>(null) }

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
                    if (isBn) "বইঘর" else "Library",
                    style = MaterialTheme.typography.headlineMedium,
                    color = LexoraColors.TextPrimary
                )
                Text(
                    if (isBn) "বই যোগ করুন, প্রশ্ন করুন — উত্তর পৃষ্ঠাসহ" else "Add books, ask questions — answers with page references",
                    style = MaterialTheme.typography.bodySmall,
                    color = LexoraColors.TextSecondary
                )
            }
            InfoChip(
                text = if (isBn) "${com.lexora.knowledge.calendar.TripleDateEngine.toBanglaDigits(stats.first)} বই" else "${stats.first} books",
                color = LexoraColors.Mint
            )
        }

        Spacer(Modifier.height(16.dp))

        // Add books card
        GlassCard(accent = LexoraGradientWarm) {
            Column {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Box(
                        modifier = Modifier
                            .size(42.dp)
                            .clip(RoundedCornerShape(14.dp))
                            .background(LexoraColors.Pink.copy(alpha = 0.18f)),
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(Icons.Rounded.MenuBook, null, tint = LexoraColors.Pink, modifier = Modifier.size(22.dp))
                    }
                    Spacer(Modifier.width(12.dp))
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            if (isBn) "নতুন বই যোগ করুন" else "Add new books",
                            style = MaterialTheme.typography.titleMedium,
                            color = LexoraColors.TextPrimary
                        )
                        Text(
                            if (isBn) "PDF · EPUB · TXT · JSON — একসাথে অনেকগুলোও বাছা যায়"
                            else "PDF · EPUB · TXT · JSON — pick several at once",
                            color = LexoraColors.TextSecondary,
                            fontSize = 12.sp
                        )
                    }
                }
                Spacer(Modifier.height(12.dp))
                GradientButton(
                    text = if (isBn) "ফাইল বাছুন" else "Choose files",
                    icon = Icons.Rounded.Add,
                    gradient = LexoraGradientWarm,
                    enabled = !busy,
                    modifier = Modifier.fillMaxWidth(),
                    onClick = onPickBooks
                )
                if (busy) {
                    Spacer(Modifier.height(12.dp))
                    GradientProgress()
                    Spacer(Modifier.height(8.dp))
                    Text(
                        busyLabel.ifBlank { if (isBn) "বই প্রসেস হচ্ছে…" else "Processing books…" },
                        color = LexoraColors.TextSecondary,
                        fontSize = 12.sp
                    )
                }
                if (message != null) {
                    Spacer(Modifier.height(10.dp))
                    Text(
                        message,
                        color = if (message.startsWith("✓")) LexoraColors.Mint else LexoraColors.Amber,
                        fontSize = 12.sp,
                        lineHeight = 18.sp
                    )
                }
                Spacer(Modifier.height(10.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                    MiniStat(if (isBn) "বই" else "Books", stats.first.toString())
                    MiniStat(if (isBn) "অংশ" else "Passages", stats.second.toString())
                    MiniStat(if (isBn) "অক্ষর" else "Characters", formatCount(stats.third, isBn))
                }
                Spacer(Modifier.height(4.dp))
                Text(
                    if (isBn) "সার্চ ইঞ্জিন: FTS5 (bm25) + ভেক্টর + নেটিভ C++ mmap — Reciprocal Rank Fusion দিয়ে মিলিয়ে সেরা অংশ বাছাই হয়।"
                    else "Search engine: FTS5 (bm25) + vectors + native C++ mmap — fused with Reciprocal Rank Fusion to pick the best passage.",
                    color = LexoraColors.TextMuted,
                    fontSize = 11.sp,
                    lineHeight = 16.sp
                )
            }
        }

        Spacer(Modifier.height(16.dp))

        // Ask card
        GlassCard(accent = LexoraGradient) {
            Column {
                Text(
                    if (isBn) "বই থেকে জিজ্ঞাসা করুন" else "Ask your books",
                    style = MaterialTheme.typography.titleMedium,
                    color = LexoraColors.TextPrimary
                )
                Spacer(Modifier.height(4.dp))
                Text(
                    if (isBn) "যেমন: “নদীটি কোথা থেকে শুরু হয়েছে?”, “লেখক কী বলেছেন মানসিক শান্তি নিয়ে?”, “what does the book say about focus?”"
                    else "For example: “Where does the river start?”, “What does the author say about mental peace?”, “বইয়ে ফোকাস নিয়ে কী বলা আছে?”",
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
                        Text(if (isBn) "প্রশ্ন লিখুন…" else "Type a question…", color = LexoraColors.TextMuted)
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
                        text = if (isBn) "উত্তর খুঁজুন" else "Find answer",
                        icon = Icons.Rounded.Send,
                        enabled = query.isNotBlank() && !busy,
                        modifier = Modifier.weight(1f),
                        onClick = { onAsk(query.trim()) }
                    )
                    VoiceOrb(listening = false, size = 48.dp) { onRequestListen() }
                }

                if (answer != null) {
                    Spacer(Modifier.height(12.dp))
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(18.dp))
                            .background(Brush.linearGradient(listOf(Color(0x2A7C6CFF), Color(0x1622D3EE))))
                            .border(1.dp, LexoraColors.Indigo.copy(alpha = 0.35f), RoundedCornerShape(18.dp))
                            .padding(13.dp)
                    ) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Icon(Icons.Rounded.AutoStories, null, tint = LexoraColors.Cyan, modifier = Modifier.size(16.dp))
                            Spacer(Modifier.width(6.dp))
                            Text(
                                if (isBn) "বুদ্ধিমান উত্তর" else "Smart answer",
                                color = LexoraColors.Cyan,
                                fontSize = 11.5.sp,
                                fontWeight = FontWeight.Bold
                            )
                        }
                        Spacer(Modifier.height(6.dp))
                        Text(
                            answer.text,
                            style = MaterialTheme.typography.bodyMedium,
                            color = LexoraColors.TextPrimary
                        )
                        if (answer.hits.isNotEmpty()) {
                            Spacer(Modifier.height(10.dp))
                            val shown = answer.hits.take(3)
                            for ((i, hit) in shown.withIndex()) {
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(vertical = 2.dp),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Text(
                                        "${i + 1}",
                                        color = LexoraColors.Indigo,
                                        fontSize = 11.sp,
                                        fontWeight = FontWeight.Bold,
                                        modifier = Modifier.width(16.dp)
                                    )
                                    Text(
                                        "“${hit.bookTitle}” · ${hit.pageLabel}" + (if (!hit.chapter.isBlank() && hit.chapter != hit.pageLabel) " · ${hit.chapter}" else ""),
                                        color = LexoraColors.TextSecondary,
                                        fontSize = 11.5.sp,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                        modifier = Modifier.weight(1f)
                                    )
                                    Spacer(Modifier.width(6.dp))
                                    InfoChip(
                                        text = String.format(Locale.US, "%.2f", hit.score),
                                        color = LexoraColors.Mint
                                    )
                                }
                            }
                        }
                        Spacer(Modifier.height(10.dp))
                        LexoraPill(
                            text = if (isBn) "উত্তরটি শুনুন" else "Hear the answer",
                            selected = false
                        ) { LexoraVoiceEngine.speak(answer.text) }
                    }
                }
            }
        }

        Spacer(Modifier.height(18.dp))

        // Shelf
        SectionHeader(
            title = if (isBn) "আপনার বই" else "Your books",
            subtitle = if (isBn) "সবকিছু ফোনের ভেতরেই সংরক্ষিত" else "Everything is stored inside your phone"
        )
        Spacer(Modifier.height(10.dp))
        if (books.isEmpty()) {
            GlassCard(padding = 12.dp) {
                EmptyState(
                    icon = Icons.Rounded.LibraryBooks,
                    title = if (isBn) "এখনো কোনো বই নেই" else "No books yet",
                    body = if (isBn) "উপরের “ফাইল বাছুন” বোতামে চাপ দিয়ে PDF, EPUB, TXT বা JSON বই যোগ করুন।"
                    else "Tap “Choose files” above to add PDF, EPUB, TXT or JSON books."
                )
            }
        } else {
            for (book in books) {
                BookCard(
                    book = book,
                    isBn = isBn,
                    accent = when (book.format.uppercase()) {
                        "PDF" -> LexoraGradientWarm
                        "EPUB" -> LexoraGradientCool
                        "JSON" -> listOf(LexoraColors.Mint, LexoraColors.Cyan)
                        else -> LexoraGradient
                    },
                    onDelete = { deleteTarget = book }
                )
                Spacer(Modifier.height(10.dp))
            }
        }

        Spacer(Modifier.height(16.dp))
        Text(
            if (isBn) "বইয়ের লেখা শুধু আপনার ফোনেই থাকে। কোনো সার্ভারে কিছু যায় না।"
            else "Your book text stays only on this phone. Nothing is sent to a server.",
            color = LexoraColors.TextMuted,
            fontSize = 11.sp,
            modifier = Modifier.fillMaxWidth()
        )
        Spacer(Modifier.height(28.dp))
    }

    val target = deleteTarget
    if (target != null) {
        AlertDialog(
            onDismissRequest = { deleteTarget = null },
            containerColor = LexoraColors.CardHigh,
            titleContentColor = LexoraColors.TextPrimary,
            textContentColor = LexoraColors.TextSecondary,
            title = { Text(if (isBn) "বই মুছে ফেলবেন?" else "Delete this book?") },
            text = {
                Text(
                    if (isBn) "“${target.title}” বইয়ের সব অংশ ফোন থেকে মুছে যাবে।"
                    else "All passages of “${target.title}” will be removed from the phone."
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    onDeleteBook(target)
                    deleteTarget = null
                }) {
                    Text(if (isBn) "মুছুন" else "Delete", color = LexoraColors.Rose, fontWeight = FontWeight.Bold)
                }
            },
            dismissButton = {
                TextButton(onClick = { deleteTarget = null }) {
                    Text(if (isBn) "থাক" else "Cancel", color = LexoraColors.TextSecondary)
                }
            }
        )
    }
}

@Composable
private fun BookCard(book: Book, isBn: Boolean, accent: List<Color>, onDelete: () -> Unit) {
    GlassCard(accent = accent, padding = 14.dp) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Box(
                modifier = Modifier
                    .size(46.dp)
                    .clip(RoundedCornerShape(15.dp))
                    .background(Brush.linearGradient(accent.map { it.copy(alpha = 0.3f) })),
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    if (book.format.equals("PDF", true)) Icons.Rounded.MenuBook else Icons.Rounded.AutoStories,
                    null,
                    tint = accent.last(),
                    modifier = Modifier.size(23.dp)
                )
            }
            Spacer(Modifier.width(12.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    book.title,
                    color = LexoraColors.TextPrimary,
                    fontWeight = FontWeight.Bold,
                    fontSize = 14.5.sp,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis
                )
                if (!book.author.isNullOrBlank()) {
                    Text(
                        book.author,
                        color = LexoraColors.TextSecondary,
                        fontSize = 11.5.sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
                Spacer(Modifier.height(4.dp))
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    InfoChip(book.format.uppercase(), color = accent.last())
                    InfoChip(
                        if (isBn) "${com.lexora.knowledge.calendar.TripleDateEngine.toBanglaDigits(book.chunkCount)} অংশ" else "${book.chunkCount} passages",
                        color = LexoraColors.TextSecondary
                    )
                    InfoChip(
                        if (isBn) "${com.lexora.knowledge.calendar.TripleDateEngine.toBanglaDigits(book.pageCount)} পৃষ্ঠা/অধ্যায়" else "${book.pageCount} pages/chapters",
                        color = LexoraColors.TextMuted
                    )
                }
            }
            Box(
                modifier = Modifier
                    .size(36.dp)
                    .clip(RoundedCornerShape(12.dp))
                    .background(LexoraColors.Rose.copy(alpha = 0.12f))
                    .clickable { onDelete() },
                contentAlignment = Alignment.Center
            ) {
                Icon(Icons.Rounded.DeleteOutline, null, tint = LexoraColors.Rose, modifier = Modifier.size(19.dp))
            }
        }
    }
}

@Composable
private fun MiniStat(label: String, value: String) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text(value, color = LexoraColors.Cyan, fontWeight = FontWeight.Bold, fontSize = 13.sp)
        Spacer(Modifier.width(4.dp))
        Text(label, color = LexoraColors.TextSecondary, fontSize = 11.5.sp)
    }
}

private fun formatCount(n: Int, isBn: Boolean): String {
    val text = when {
        n >= 1_000_000 -> String.format(Locale.US, "%.1fM", n / 1_000_000f)
        n >= 10_000 -> String.format(Locale.US, "%.1fK", n / 1000f)
        n >= 1000 -> String.format(Locale.US, "%.1fK", n / 1000f)
        else -> n.toString()
    }
    return if (isBn) com.lexora.knowledge.calendar.TripleDateEngine.toBanglaDigits(text) else text
}
