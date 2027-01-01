package com.lexora.app.ui

import android.Manifest
import android.content.pm.PackageManager
import android.net.Uri
import android.speech.tts.TextToSpeech
import androidx.core.content.ContextCompat
import androidx.activity.compose.rememberLauncherForActivityResult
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
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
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
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.lexora.app.books.Book
import com.lexora.app.books.BookAnswer
import com.lexora.app.books.BookHit
import com.lexora.app.books.BookImporter
import com.lexora.app.books.BookReasoner
import com.lexora.app.books.BookStore
import com.lexora.app.books.HybridSearch
import com.lexora.app.books.VectorIndex
import com.lexora.app.data.LexoraPrefs
import com.lexora.app.device.DeviceCapabilityManager
import com.lexora.app.voice.SherpaVoice
import com.lexora.app.voice.SmartMultilingualVoiceEngine
import com.lexora.app.voice.SpeakPriority
import com.lexora.app.voice.SpeechLang
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Apex-Edge knowledge screen: 100% offline book library with tri-hybrid search
 * (FTS5 + vector + native rank fusion). Every answer is returned verbatim with
 * its book title, chapter and page, so the app never invents facts.
 */
@Composable
fun KnowledgeScreen(
    prefs: LexoraPrefs,
    palette: LexoraPalette,
    isBn: Boolean,
    tts: TextToSpeech?,
    onBack: () -> Unit
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()

    var query by remember { mutableStateOf("") }
    var status by remember { mutableStateOf<String?>(null) }
    var answer by remember { mutableStateOf<BookAnswer?>(null) }
    var busy by remember { mutableStateOf(false) }
    val books = remember { mutableStateListOf<Book>() }
    var selectedBookId by remember { mutableStateOf<Long?>(null) }
    var selectedHitForReader by remember { mutableStateOf<BookHit?>(null) }

    fun reloadBooks() {
        scope.launch {
            val list = withContext(Dispatchers.IO) {
                runCatching { BookStore.get(context).listBooks() }.getOrDefault(emptyList())
            }
            books.clear()
            books.addAll(list)
        }
    }

    fun deleteBook(book: Book) {
        scope.launch {
            withContext(Dispatchers.IO) {
                runCatching { BookStore.get(context).deleteBook(book.id) }
                runCatching { VectorIndex.removeBook(context, book.id) }
                runCatching { HybridSearch.rebuildNativeIndex(context) }
            }
            status = tr(isBn, "বই মুছে ফেলা হয়েছে: ${book.title}", "Deleted book: ${book.title}")
            reloadBooks()
        }
    }

    androidx.compose.runtime.LaunchedEffect(Unit) { reloadBooks() }

    val tier2 = DeviceCapabilityManager.isTier2(context)
    var listening by remember { mutableStateOf(false) }

    /** Answers a question from the local books and speaks it sentence by sentence. */
    fun ask(question: String) {
        if (question.isBlank() || busy) return
        busy = true
        answer = null
        status = tr(isBn, "খোঁজা হচ্ছে...", "Searching...")
        scope.launch {
            val lang = if (isBn) SpeechLang.BANGLA else SpeechLang.ENGLISH
            val res = withContext(Dispatchers.Default) {
                runCatching { BookReasoner.answer(context, question, lang, bookIdFilter = selectedBookId) }.getOrNull()
            }
            busy = false
            answer = res
            status = when {
                res == null -> tr(isBn, "উত্তর পাওয়া যায়নি", "No answer found")
                res.hits.isEmpty() -> tr(
                    isBn,
                    "বইয়ে এই প্রশ্নের কিছু পাওয়া যায়নি",
                    "Nothing about that in your books"
                )
                else -> null
            }
            if (res != null && res.hits.isNotEmpty()) {
                prefs.lastSpokenText = res.text
                prefs.lastSpokenBangla = (res.lang == "bn")
                val spokenText = if (prefs.bookAnswerToNotificationEnabled) {
                    val posted = com.lexora.app.books.BookNotificationHelper.postBookAnswer(context, question, res)
                    if (posted) {
                        "${res.text}. ${com.lexora.app.books.BookNotificationHelper.spokenConfirmation(res.lang == "bn")}"
                    } else {
                        res.text
                    }
                } else {
                    res.text
                }
                SmartMultilingualVoiceEngine.speak(context, tts, spokenText, prefs, SpeakPriority.URGENT)
            }
        }
    }

    /** Offline voice question: Silero VAD + Sherpa STT -> book answer -> streaming TTS. */
    fun startVoice() {
        if (listening || busy) return
        listening = true
        status = tr(isBn, "শুনছি... প্রশ্ন করুন", "Listening... ask your question")
        SherpaVoice.start(
            context = context,
            lang = SherpaVoice.modelLang(if (isBn) "bn" else "en"),
            onSpeechStart = {},
            onResult = { text ->
                listening = false
                query = text
                ask(text)
            },
            onError = { kind ->
                listening = false
                status = when (kind) {
                    "permission" -> tr(isBn, "মাইকের অনুমতি দিন", "Allow microphone access")
                    "missing" -> tr(isBn, "ভয়েস মডেল পাওয়া যায়নি", "Voice model is missing")
                    "empty" -> tr(isBn, "কিছু শোনা যায়নি", "I did not hear anything")
                    else -> tr(isBn, "ভয়েস চালু করা যায়নি", "Voice input failed")
                }
            }
        )
    }

    val micPermission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (granted) startVoice() else status = tr(isBn, "মাইকের অনুমতি দিন", "Allow microphone access")
    }

    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris: List<Uri> ->
        if (uris.isEmpty()) return@rememberLauncherForActivityResult
        busy = true
        scope.launch {
            var addedCount = 0
            var lastTitle: String? = null
            var lastError: String? = null
            uris.forEachIndexed { idx, uri ->
                status = if (uris.size > 1) {
                    tr(isBn, "বই পড়া হচ্ছে (${idx + 1}/${uris.size})...", "Reading book (${idx + 1}/${uris.size})...")
                } else {
                    tr(isBn, "বই পড়া হচ্ছে...", "Reading the book...")
                }
                val result = withContext(Dispatchers.IO) { BookImporter.import(context, uri) }
                if (result.ok) {
                    addedCount++
                    lastTitle = result.book?.title
                } else {
                    lastError = result.error
                }
            }
            busy = false
            status = when {
                addedCount > 1 -> tr(isBn, "${addedCount}টি বই যোগ হয়েছে", "$addedCount books added")
                addedCount == 1 -> tr(isBn, "বই যোগ হয়েছে: $lastTitle", "Book added: $lastTitle")
                else -> lastError ?: tr(isBn, "বই যোগ করা যায়নি", "The book could not be added")
            }
            reloadBooks()
        }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 16.dp, vertical = 12.dp)
    ) {
        Text(
            tr(isBn, "নলেজ ইঞ্জিন", "Knowledge Engine"),
            color = palette.textPrimary,
            fontSize = 22.sp,
            fontWeight = FontWeight.ExtraBold
        )
        Text(
            tr(
                isBn,
                "অফলাইন বই থেকে হুবহু উত্তর, বই-অধ্যায়-পৃষ্ঠা সহ",
                "Verbatim answers from offline books, with title, chapter and page"
            ),
            color = palette.textSecondary,
            fontSize = 12.sp
        )
        Text(
            tr(
                isBn,
                "ডিভাইস: ${if (tier2) "Tier 2" else "Tier 1"} • ${com.lexora.app.books.Embedder.backendName()}",
                "Device: ${if (tier2) "Tier 2" else "Tier 1"} • ${com.lexora.app.books.Embedder.backendName()}"
            ),
            color = palette.textSecondary,
            fontSize = 11.sp
        )
        var bookToNotif by remember { mutableStateOf(prefs.bookAnswerToNotificationEnabled) }
        Spacer(Modifier.height(8.dp))
        OsToggleRow(
            tr(isBn, "নোটিফিকেশন বারে উত্তর পাঠান (৫ মিনিট)", "Send Answer to Notification Bar (5 min)"),
            tr(isBn, "অন থাকলে প্রশ্ন, বইয়ের নাম, পৃষ্ঠা ও সম্পূর্ণ উত্তর নোটিফিকেশনে যাবে", "When ON, sends question, book name, page & full answer to notification bar"),
            bookToNotif,
            palette
        ) {
            bookToNotif = it
            prefs.bookAnswerToNotificationEnabled = it
        }
        if (tier2) {
            Row(
                modifier = Modifier
                    .padding(top = 6.dp)
                    .clip(RoundedCornerShape(50))
                    .background(palette.glassSurface)
                    .border(1.dp, palette.glassBorder, RoundedCornerShape(50))
                    .clickable {
                        val next = !prefs.tier2LlmEnabled
                        prefs.tier2LlmEnabled = next
                        com.lexora.app.ai.LiteRtLmRouter.enabled = next
                    }
                    .padding(horizontal = 12.dp, vertical = 6.dp),
                verticalAlignment = androidx.compose.ui.Alignment.CenterVertically
            ) {
                Text(
                    tr(
                        isBn,
                        if (prefs.tier2LlmEnabled) "Tier 2 মডেল: চালু" else "Tier 2 মডেল: বন্ধ",
                        if (prefs.tier2LlmEnabled) "Tier 2 model: on" else "Tier 2 model: off"
                    ),
                    color = palette.textPrimary,
                    fontSize = 11.sp,
                    fontWeight = FontWeight.Bold
                )
            }
        }
        Spacer(Modifier.height(12.dp))

        OutlinedTextField(
            value = query,
            onValueChange = { query = it },
            modifier = Modifier.fillMaxWidth(),
            label = { Text(tr(isBn, "প্রশ্ন লিখুন", "Ask a question")) },
            shape = RoundedCornerShape(18.dp)
        )
        Spacer(Modifier.height(10.dp))

        Row(
            modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Box(
                modifier = Modifier
                    .clip(RoundedCornerShape(50))
                    .background(palette.primary)
                    .clickable { ask(query) }
                    .padding(horizontal = 18.dp, vertical = 10.dp)
            ) {
                Text(
                    tr(isBn, "খুঁজুন", "Search"),
                    color = palette.bgDeep,
                    fontWeight = FontWeight.Bold,
                    fontSize = 13.sp
                )
            }
            Box(
                modifier = Modifier
                    .clip(RoundedCornerShape(50))
                    .background(if (listening) palette.primary else palette.glassSurface)
                    .border(1.dp, palette.glassBorder, RoundedCornerShape(50))
                    .clickable {
                        if (listening) {
                            SherpaVoice.cancel()
                            listening = false
                            status = null
                            return@clickable
                        }
                        val granted = ContextCompat.checkSelfPermission(
                            context, Manifest.permission.RECORD_AUDIO
                        ) == PackageManager.PERMISSION_GRANTED
                        if (granted) startVoice() else micPermission.launch(Manifest.permission.RECORD_AUDIO)
                    }
                    .padding(horizontal = 18.dp, vertical = 10.dp)
            ) {
                Text(
                    if (listening) {
                        tr(isBn, "থামান", "Stop")
                    } else {
                        tr(isBn, "\uD83C\uDFA4 প্রশ্ন বলুন", "\uD83C\uDFA4 Ask by voice")
                    },
                    color = if (listening) palette.bgDeep else palette.textPrimary,
                    fontWeight = FontWeight.Bold,
                    fontSize = 13.sp
                )
            }
            Box(
                modifier = Modifier
                    .clip(RoundedCornerShape(50))
                    .background(palette.glassSurface)
                    .border(1.dp, palette.glassBorder, RoundedCornerShape(50))
                    .clickable {
                        picker.launch(arrayOf("*/*"))
                    }
                    .padding(horizontal = 18.dp, vertical = 10.dp)
            ) {
                Text(
                    tr(isBn, "বই যোগ করুন", "Add book"),
                    color = palette.textPrimary,
                    fontWeight = FontWeight.Bold,
                    fontSize = 13.sp
                )
            }
        }

        status?.let {
            Spacer(Modifier.height(8.dp))
            Text(it, color = palette.textSecondary, fontSize = 12.sp)
        }

        answer?.let { a ->
            Spacer(Modifier.height(14.dp))
            val answerText = a.text.ifBlank { tr(isBn, "উত্তর নেই", "No answer") }
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(22.dp))
                    .background(palette.glassSurface)
                    .border(1.dp, palette.glassBorder, RoundedCornerShape(22.dp))
                    .padding(14.dp)
            ) {
                Text(
                    tr(isBn, "উত্তর (হুবহু)", "Answer (verbatim)"),
                    color = palette.primary,
                    fontWeight = FontWeight.Bold,
                    fontSize = 12.sp
                )
                Spacer(Modifier.height(6.dp))
                Text(
                    com.lexora.app.textintegrity.TextIntegrity.contentDisplay(answerText),
                    color = palette.textPrimary,
                    fontSize = 14.sp
                )
                Spacer(Modifier.height(8.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    Box(
                        modifier = Modifier
                            .clip(RoundedCornerShape(50))
                            .background(palette.primary.copy(alpha = 0.2f))
                            .clickable {
                                SmartMultilingualVoiceEngine.speak(context, tts, answerText, prefs, SpeakPriority.URGENT)
                            }
                            .padding(horizontal = 14.dp, vertical = 8.dp)
                    ) {
                        Text(
                            tr(isBn, "পড়ে শোনাও", "Speak"),
                            color = palette.textPrimary,
                            fontSize = 12.sp,
                            fontWeight = FontWeight.Bold
                        )
                    }
                }
                if (a.hits.isNotEmpty()) {
                    Spacer(Modifier.height(10.dp))
                    Text(
                        tr(isBn, "সোর্স", "Sources"),
                        color = palette.textSecondary,
                        fontWeight = FontWeight.Bold,
                        fontSize = 11.sp
                    )
                    a.hits.take(5).forEach { hit ->
                        HitCard(hit, palette, isBn) { selectedHitForReader = hit }
                    }
                }
            }
        }

        Spacer(Modifier.height(16.dp))

        Text(
            tr(isBn, "আপনার লাইব্রেরি", "Your library"),
            color = palette.textPrimary,
            fontWeight = FontWeight.Bold,
            fontSize = 14.sp
        )
        if (books.isEmpty()) {
            Spacer(Modifier.height(4.dp))
            Text(
                tr(isBn, "এখনো কোনো বই যোগ করা হয়নি", "No books added yet"),
                color = palette.textSecondary,
                fontSize = 12.sp
            )
        } else {
            Spacer(Modifier.height(6.dp))
            books.forEach { book ->
                val isSelected = selectedBookId == book.id
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(vertical = 4.dp)
                        .clip(RoundedCornerShape(14.dp))
                        .background(if (isSelected) palette.primary.copy(alpha = 0.16f) else palette.glassSurface)
                        .border(1.dp, if (isSelected) palette.primary else palette.glassBorder, RoundedCornerShape(14.dp))
                        .clickable { selectedBookId = if (isSelected) null else book.id }
                        .padding(start = 12.dp, end = 4.dp, top = 8.dp, bottom = 8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            book.title,
                            color = palette.textPrimary,
                            fontSize = 13.sp,
                            fontWeight = FontWeight.Bold,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        Text(
                            "${book.format} • ${book.chunkCount} ${tr(isBn, "অংশ", "parts")}",
                            color = palette.textSecondary,
                            fontSize = 11.sp,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                    IconButton(onClick = { deleteBook(book) }) {
                        Icon(
                            imageVector = Icons.Rounded.Delete,
                            contentDescription = tr(isBn, "বই মুছুন", "Delete book"),
                            tint = Color(0xFFEF4444),
                            modifier = Modifier.size(18.dp)
                        )
                    }
                }
            }
        }

        Spacer(Modifier.height(24.dp))
    }

    selectedHitForReader?.let { hit ->
        androidx.compose.material3.AlertDialog(
            onDismissRequest = { selectedHitForReader = null },
            containerColor = palette.bgDeep,
            titleContentColor = palette.textPrimary,
            textContentColor = palette.textSecondary,
            title = {
                Column {
                    Text(hit.bookTitle, fontWeight = FontWeight.Bold, fontSize = 15.sp, color = palette.textPrimary)
                    Text(
                        "${tr(isBn, "অধ্যায়", "Chapter")}: ${hit.chapter} • ${tr(isBn, "পৃষ্ঠা", "Page")}: ${hit.pageLabel}",
                        fontSize = 11.sp,
                        color = palette.primary
                    )
                }
            },
            text = {
                Column(modifier = Modifier.verticalScroll(rememberScrollState())) {
                    Text(
                        com.lexora.app.textintegrity.TextIntegrity.contentDisplay(hit.text),
                        color = palette.textPrimary,
                        fontSize = 13.sp,
                        lineHeight = 20.sp
                    )
                }
            },
            confirmButton = {
                androidx.compose.material3.TextButton(onClick = {
                    SmartMultilingualVoiceEngine.speak(context, tts, hit.text, prefs, SpeakPriority.URGENT)
                }) {
                    Text(tr(isBn, "পড়ে শোনাও", "Speak"), color = palette.primary, fontWeight = FontWeight.Bold)
                }
            },
            dismissButton = {
                androidx.compose.material3.TextButton(onClick = { selectedHitForReader = null }) {
                    Text(tr(isBn, "বন্ধ করুন", "Close"), color = palette.textSecondary)
                }
            }
        )
    }
}

@Composable
private fun HitCard(hit: BookHit, palette: LexoraPalette, isBn: Boolean, onClick: () -> Unit) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 4.dp)
            .clip(RoundedCornerShape(16.dp))
            .background(palette.glassSurface.copy(alpha = 0.6f))
            .clickable { onClick() }
            .padding(10.dp)
    ) {
        Text(
            hit.bookTitle,
            color = palette.textPrimary,
            fontWeight = FontWeight.Bold,
            fontSize = 12.sp
        )
        Text(
            "${tr(isBn, "অধ্যায়", "Chapter")}: ${hit.chapter}  •  ${tr(isBn, "পৃষ্ঠা", "Page")}: ${hit.pageLabel}  •  ${tr(isBn, "পুরো পৃষ্ঠা পড়ুন", "Tap to read full page")}",
            color = palette.primary,
            fontSize = 11.sp
        )
        Spacer(Modifier.height(4.dp))
        Text(
            com.lexora.app.textintegrity.TextIntegrity.contentDisplay(hit.text.take(320)),
            color = palette.textSecondary,
            fontSize = 12.sp
        )
    }
}
