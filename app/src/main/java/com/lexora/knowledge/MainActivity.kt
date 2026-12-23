package com.lexora.knowledge

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color as AndroidColor
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.CalendarMonth
import androidx.compose.material.icons.rounded.Home
import androidx.compose.material.icons.rounded.LibraryBooks
import androidx.compose.material.icons.rounded.RecordVoiceOver
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material3.Icon
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.lexora.knowledge.books.BookAnswer
import com.lexora.knowledge.books.BookImporter
import com.lexora.knowledge.books.BookReasoner
import com.lexora.knowledge.books.BookStore
import com.lexora.knowledge.books.HybridSearch
import com.lexora.knowledge.calendar.CalendarAnswer
import com.lexora.knowledge.calendar.CalendarImportReport
import com.lexora.knowledge.calendar.CalendarImporter
import com.lexora.knowledge.calendar.CalendarReasoner
import com.lexora.knowledge.calendar.CalendarStore
import com.lexora.knowledge.data.HijriPrefs
import com.lexora.knowledge.data.LexoraPrefs
import com.lexora.knowledge.service.AssistantBus
import com.lexora.knowledge.service.LexoraAssistantService
import com.lexora.knowledge.ui.AuroraBackground
import com.lexora.knowledge.ui.BooksScreen
import com.lexora.knowledge.ui.CalendarScreen
import com.lexora.knowledge.ui.HomeScreen
import com.lexora.knowledge.ui.LexoraTabs
import com.lexora.knowledge.ui.SettingsScreen
import com.lexora.knowledge.ui.VoiceScreen
import com.lexora.knowledge.ui.theme.LexoraColors
import com.lexora.knowledge.ui.theme.LexoraGradient
import com.lexora.knowledge.ui.theme.LexoraTheme
import com.lexora.knowledge.voice.LexoraVoiceEngine
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.time.LocalDate

class MainActivity : ComponentActivity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.dark(AndroidColor.TRANSPARENT),
            navigationBarStyle = SystemBarStyle.dark(AndroidColor.TRANSPARENT)
        )
        super.onCreate(savedInstanceState)

        setContent {
            LexoraTheme {
                LexoraRoot()
            }
        }
    }

    override fun onResume() {
        super.onResume()
        runCatching { LexoraVoiceEngine.refreshFromSystem() }
    }
}

@Composable
private fun LexoraRoot() {
    val context = LocalContext.current
    val prefs = remember { LexoraPrefs.get() }
    val scope = rememberCoroutineScope()

    var tab by remember { mutableIntStateOf(LexoraTabs.HOME) }
    var isBn by remember { mutableStateOf(prefs.appLanguage == "bn") }
    var refreshKey by remember { mutableIntStateOf(0) }

    // Calendar state
    var calendarBusy by remember { mutableStateOf(false) }
    var calendarReport by remember { mutableStateOf<CalendarImportReport?>(null) }
    var calendarAnswer by remember { mutableStateOf<CalendarAnswer?>(null) }

    // Books state
    var booksBusy by remember { mutableStateOf(false) }
    var booksBusyLabel by remember { mutableStateOf("") }
    var booksMessage by remember { mutableStateOf<String?>(null) }
    var bookAnswer by remember { mutableStateOf<BookAnswer?>(null) }

    val voiceState by LexoraVoiceEngine.state.collectAsStateWithLifecycle()
    val exchange by AssistantBus.last.collectAsStateWithLifecycle()

    fun pickCalendarImage(uri: Uri) {
        scope.launch {
            calendarBusy = true
            calendarReport = null
            tab = LexoraTabs.CALENDAR
            val report = CalendarImporter.importImage(context, uri, HijriPrefs.offset(context))
            calendarReport = report
            calendarBusy = false
            refreshKey++
        }
    }

    fun pickCalendarPdf(uri: Uri) {
        scope.launch {
            calendarBusy = true
            calendarReport = null
            tab = LexoraTabs.CALENDAR
            val report = CalendarImporter.importPdf(context, uri, HijriPrefs.offset(context))
            calendarReport = report
            calendarBusy = false
            refreshKey++
        }
    }

    fun importBooks(uris: List<Uri>) {
        if (uris.isEmpty()) return
        scope.launch {
            booksBusy = true
            booksMessage = null
            tab = LexoraTabs.BOOKS
            var ok = 0
            val errors = ArrayList<String>()
            for ((i, uri) in uris.withIndex()) {
                booksBusyLabel = if (isBn) "বই প্রসেস হচ্ছে (${i + 1}/${uris.size})…" else "Processing book (${i + 1}/${uris.size})…"
                val res = BookImporter.import(context, uri)
                if (res.ok) ok++ else errors.add(res.error ?: "Unknown error")
            }
            booksBusy = false
            booksBusyLabel = ""
            booksMessage = if (errors.isEmpty()) {
                if (isBn) "✓ $ok টি বই যোগ হয়েছে" else "✓ $ok book(s) added"
            } else {
                "✓ $ok · ✕ ${errors.first()}"
            }
            refreshKey++
        }
    }

    val imagePicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) pickCalendarImage(uri)
    }
    val pdfPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) pickCalendarPdf(uri)
    }
    val bookPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris ->
        importBooks(uris)
    }

    // Voice listen with microphone permission
    var pendingListen by remember { mutableStateOf(false) }
    var pendingAskText by remember { mutableStateOf<String?>(null) }
    val permissionLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (granted) {
            if (pendingListen) {
                LexoraAssistantService.listen(context)
            } else {
                pendingAskText?.let { LexoraAssistantService.ask(context, it) }
            }
        }
        pendingListen = false
        pendingAskText = null
    }

    fun startVoiceListen() {
        val ok = ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED
        if (ok) {
            LexoraAssistantService.listen(context)
        } else {
            pendingListen = true
            pendingAskText = null
            permissionLauncher.launch(Manifest.permission.RECORD_AUDIO)
        }
    }

    fun askByVoice(text: String) {
        val ok = ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED
        if (ok) {
            LexoraAssistantService.ask(context, text)
        } else {
            pendingAskText = text
            pendingListen = false
            permissionLauncher.launch(Manifest.permission.RECORD_AUDIO)
        }
    }

    AuroraBackground {
        Scaffold(
            containerColor = Color.Transparent,
            contentWindowInsets = WindowInsets(0, 0, 0, 0),
            bottomBar = {
                LexoraBottomBar(
                    selected = tab,
                    isBn = isBn,
                    onSelect = { tab = it }
                )
            }
        ) { innerPadding ->
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(innerPadding)
                    .statusBarsPadding()
            ) {
                when (tab) {
                    LexoraTabs.HOME -> HomeScreen(
                        isBn = isBn,
                        voiceReady = voiceState.ready,
                        exchange = exchange,
                        refreshKey = refreshKey,
                        onToggleLang = {
                            prefs.appLanguage = if (isBn) "en" else "bn"
                            isBn = !isBn
                            refreshKey++
                        },
                        onListen = { startVoiceListen() },
                        onNavigate = { tab = it },
                        onOpenCalendarImage = {
                            tab = LexoraTabs.CALENDAR
                            imagePicker.launch(arrayOf("image/*"))
                        },
                        onOpenBookPicker = {
                            tab = LexoraTabs.BOOKS
                            bookPicker.launch(arrayOf("*/*"))
                        }
                    )

                    LexoraTabs.VOICE -> VoiceScreen(
                        isBn = isBn,
                        exchange = exchange,
                        onRequestListen = { startVoiceListen() },
                        onOpenNotificationSettings = {
                            runCatching {
                                context.startActivity(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS))
                            }
                        }
                    )

                    LexoraTabs.CALENDAR -> CalendarScreen(
                        isBn = isBn,
                        busy = calendarBusy,
                        busyLabel = if (calendarBusy) {
                            if (isBn) "ছবি সোজা করে অফলাইন OCR চলছে…" else "Straightening and running offline OCR…"
                        } else "",
                        report = calendarReport,
                        askAnswer = calendarAnswer,
                        exchange = exchange,
                        refreshKey = refreshKey,
                        onPickImage = {
                            if (isBn) {
                                imagePicker.launch(arrayOf("image/*"))
                            } else {
                                imagePicker.launch(arrayOf("image/*"))
                            }
                        },
                        onPickPdf = { pdfPicker.launch(arrayOf("application/pdf")) },
                        onAsk = { question ->
                            scope.launch {
                                val today = LocalDate.now()
                                calendarAnswer = withContext(Dispatchers.Default) {
                                    CalendarReasoner.answer(
                                        question,
                                        today,
                                        runCatching { CalendarStore.get(context) }.getOrNull(),
                                        HijriPrefs.offset(context)
                                    )
                                }
                            }
                        },
                        onRequestListen = { startVoiceListen() }
                    )

                    LexoraTabs.BOOKS -> BooksScreen(
                        isBn = isBn,
                        busy = booksBusy,
                        busyLabel = booksBusyLabel,
                        message = booksMessage,
                        answer = bookAnswer,
                        refreshKey = refreshKey,
                        onPickBooks = { bookPicker.launch(arrayOf("*/*")) },
                        onAsk = { question ->
                            scope.launch {
                                bookAnswer = BookReasoner.answer(context, question)
                            }
                        },
                        onDeleteBook = { book ->
                            scope.launch {
                                withContext(Dispatchers.IO) {
                                    runCatching {
                                        BookStore.get(context).deleteBook(book.id)
                                        HybridSearch.rebuildNativeIndex(context)
                                    }
                                }
                                bookAnswer = null
                                refreshKey++
                            }
                        },
                        onRequestListen = { startVoiceListen() }
                    )

                    LexoraTabs.SETTINGS -> SettingsScreen(
                        isBn = isBn,
                        voiceReady = voiceState.ready,
                        refreshKey = refreshKey,
                        onToggleLang = {
                            prefs.appLanguage = if (isBn) "en" else "bn"
                            isBn = !isBn
                            refreshKey++
                        },
                        onOpenNotificationSettings = {
                            runCatching {
                                context.startActivity(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS))
                            }
                        },
                        onOpenTtsSettings = {
                            runCatching {
                                context.startActivity(Intent("com.android.settings.TTS_SETTINGS"))
                            }.onFailure {
                                runCatching { context.startActivity(Intent(Settings.ACTION_SETTINGS)) }
                            }
                        },
                        onClearCalendar = {
                            scope.launch {
                                withContext(Dispatchers.IO) { runCatching { CalendarStore.get(context).clearAll() } }
                                calendarReport = null
                                calendarAnswer = null
                                refreshKey++
                            }
                        },
                        onClearBooks = {
                            scope.launch {
                                withContext(Dispatchers.IO) {
                                    runCatching {
                                        BookStore.get(context).clearAll()
                                        HybridSearch.rebuildNativeIndex(context)
                                    }
                                }
                                bookAnswer = null
                                booksMessage = null
                                refreshKey++
                            }
                        }
                    )
                }
            }
        }
    }

    // Build the native mmap index once when the app opens.
    LaunchedEffect(Unit) {
        withContext(Dispatchers.IO) { runCatching { HybridSearch.rebuildNativeIndex(context) } }
    }
}

private data class BottomItem(val icon: ImageVector, val labelBn: String, val labelEn: String)

@Composable
private fun LexoraBottomBar(selected: Int, isBn: Boolean, onSelect: (Int) -> Unit) {
    val items = listOf(
        BottomItem(Icons.Rounded.Home, "হোম", "Home"),
        BottomItem(Icons.Rounded.RecordVoiceOver, "ভয়েস", "Voice"),
        BottomItem(Icons.Rounded.CalendarMonth, "ক্যালেন্ডার", "Calendar"),
        BottomItem(Icons.Rounded.LibraryBooks, "বই", "Books"),
        BottomItem(Icons.Rounded.Tune, "সেটিংস", "Settings")
    )
    val shape = RoundedCornerShape(26.dp)
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .navigationBarsPadding()
            .padding(horizontal = 14.dp, vertical = 10.dp)
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clip(shape)
                .background(Color(0xF00C1226))
                .border(
                    width = 1.dp,
                    brush = Brush.linearGradient(
                        listOf(
                            LexoraColors.Indigo.copy(alpha = 0.5f),
                            Color.White.copy(alpha = 0.08f),
                            LexoraColors.Cyan.copy(alpha = 0.4f)
                        )
                    ),
                    shape = shape
                )
                .padding(7.dp),
            horizontalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            items.forEachIndexed { index, item ->
                val isSelected = index == selected
                Column(
                    modifier = Modifier
                        .weight(1f)
                        .clip(RoundedCornerShape(19.dp))
                        .background(
                            if (isSelected) Brush.linearGradient(LexoraGradient)
                            else SolidColor(Color.Transparent)
                        )
                        .clickable { onSelect(index) }
                        .padding(vertical = 8.dp),
                    horizontalAlignment = Alignment.CenterHorizontally
                ) {
                    Icon(
                        item.icon,
                        contentDescription = if (isBn) item.labelBn else item.labelEn,
                        tint = if (isSelected) Color.White else LexoraColors.TextMuted,
                        modifier = Modifier.size(21.dp)
                    )
                    Spacer(Modifier.height(3.dp))
                    Text(
                        if (isBn) item.labelBn else item.labelEn,
                        color = if (isSelected) Color.White else LexoraColors.TextSecondary,
                        fontSize = 9.5.sp,
                        fontWeight = if (isSelected) FontWeight.Bold else FontWeight.Medium,
                        textAlign = TextAlign.Center,
                        maxLines = 1
                    )
                }
            }
        }
    }
}
