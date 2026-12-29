package com.lexora.app.ui

import android.annotation.SuppressLint
import android.graphics.Bitmap
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.NightsStay
import androidx.compose.material.icons.rounded.PhotoLibrary
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Upload
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.lexora.app.calendar.CalendarOcrUtils
import com.lexora.app.calendar.GeminiCalendarVisionReader
import com.lexora.app.calendar.IslamicReminderEngine
import com.lexora.app.calendar.IslamicReminderScheduler
import com.lexora.app.calendar.RamadanCalendarEngine
import com.lexora.app.calendar.RamadanDay
import com.lexora.app.calendar.RamadanNextEvent
import com.lexora.app.calendar.RamadanOcrReport
import com.lexora.app.calendar.RamadanTodayInfo
import com.lexora.app.data.LexoraPrefs
import com.lexora.app.service.IslamicVoiceService
import com.lexora.app.voice.ClosedDomainVoiceRouter
import com.lexora.app.voice.SmartMultilingualVoiceEngine
import com.lexora.app.voice.SpeakPriority
import com.lexora.app.voice.TtsLanguageRouter
import com.lexora.app.voice.VoiceSlot
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@SuppressLint("UnusedMaterial3ScaffoldPaddingParameter")
@Composable
fun RamadanCalendarScreen(
    prefs: LexoraPrefs,
    palette: LexoraPalette,
    isBn: Boolean,
    tts: android.speech.tts.TextToSpeech?,
    onBack: () -> Unit
) {
    val context = LocalContext.current
    val clipboard = LocalClipboardManager.current
    val scope = rememberCoroutineScope()

    var refreshKey by remember { mutableIntStateOf(0) }
    var tick by remember { mutableIntStateOf(0) }
    val info: RamadanTodayInfo = remember(refreshKey) { RamadanCalendarEngine.todayInfo(context) }
    val days = remember(refreshKey) { RamadanCalendarEngine.loadDays(context) }
    val nextEvent: RamadanNextEvent? = remember(refreshKey, tick) { RamadanCalendarEngine.nextEvent(context) }

    var summary by remember { mutableStateOf(RamadanCalendarEngine.getLastSummary(context)) }
    var photoThumb by remember { mutableStateOf<ImageBitmap?>(null) }
    var ocrReport by remember { mutableStateOf<RamadanOcrReport?>(null) }
    var dayCount by remember { mutableIntStateOf(RamadanCalendarEngine.getCount(context)) }
    var scanning by remember { mutableStateOf(false) }

    // Draft Verify & Edit state (matches main Calendar workflow)
    var pendingDraft by remember { mutableStateOf<List<RamadanDay>?>(null) }
    var pendingSource by remember { mutableStateOf("ocr") }
    var showPasteJsonDialog by remember { mutableStateOf(false) }
    var pasteJsonText by remember { mutableStateOf("") }
    var showGeminiKeyDialog by remember { mutableStateOf(false) }
    var geminiKeyInput by remember { mutableStateOf(GeminiCalendarVisionReader.getApiKey(context)) }
    var hasGeminiKey by remember(refreshKey) { mutableStateOf(GeminiCalendarVisionReader.hasApiKey(context)) }

    // Natural Q&A state
    var questionText by remember { mutableStateOf("") }
    var answerText by remember { mutableStateOf<String?>(null) }

    var islamicMaster by remember { mutableStateOf(prefs.islamicRemindersEnabled) }
    var sehriDua by remember { mutableStateOf(prefs.ramadanSehriDuaEnabled) }
    var sehriCountdown by remember { mutableStateOf(prefs.ramadanSehriCountdownEnabled) }
    var sehriEnd by remember { mutableStateOf(prefs.ramadanSehriEndEnabled) }
    var iftarBefore by remember { mutableStateOf(prefs.ramadanIftarBeforeEnabled) }
    var iftarTime by remember { mutableStateOf(prefs.ramadanIftarTimeEnabled) }
    var namazEnabled by remember { mutableStateOf(prefs.namazRemindersEnabled) }
    var namazBefore by remember { mutableStateOf(prefs.namazBeforeEnabled) }
    var namazAt by remember { mutableStateOf(prefs.namazAtTimeEnabled) }
    var namazAfter by remember { mutableStateOf(prefs.namazAfterEnabled) }
    val nextIslamic = remember(refreshKey, tick) { IslamicReminderEngine.nextEvent(context) }
    val usingZonos = remember(refreshKey) { TtsLanguageRouter.useZonosVoice(context, prefs) }

    LaunchedEffect(Unit) {
        while (true) {
            delay(30_000L)
            tick++
        }
    }

    LaunchedEffect(refreshKey) {
        IslamicReminderScheduler.scheduleNext(context)
        photoThumb = withContext(Dispatchers.IO) {
            RamadanCalendarEngine.loadPhoto(context, sampleSize = 2)?.asImageBitmap()
        }
    }

    val onImportDone: (RamadanOcrReport) -> Unit = { report ->
        scanning = false
        ocrReport = report
        summary = RamadanCalendarEngine.getLastSummary(context)
        if (report.draftDays.isNotEmpty()) {
            pendingDraft = report.draftDays
            pendingSource = report.sourceLabel
        } else {
            Toast.makeText(
                context,
                tr(isBn, "সেহরি/ইফতার সময় পড়া যায়নি। পরিষ্কার ছবি বা Gemini JSON দিন।", "Could not read Sehri/Iftar times. Try a clearer image or Gemini JSON."),
                Toast.LENGTH_LONG
            ).show()
        }
        refreshKey++
    }

    val photoPickerLauncher = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri ->
        if (uri != null) {
            scanning = true
            Toast.makeText(
                context,
                if (hasGeminiKey) tr(isBn, "Gemini Vision দিয়ে পড়া হচ্ছে...", "Reading with Gemini Vision...")
                else tr(isBn, "রমজান ক্যালেন্ডার পড়া হচ্ছে...", "Reading Ramadan calendar..."),
                Toast.LENGTH_SHORT
            ).show()
            scope.launch {
                val bmp = withContext(Dispatchers.IO) { CalendarOcrUtils.decodeSampled(context, uri) }
                if (bmp != null) {
                    RamadanCalendarEngine.saveAndScanRamadanPhoto(context, bmp, autoSave = false, onComplete = onImportDone)
                } else {
                    scanning = false
                    Toast.makeText(context, tr(isBn, "ছবি খোলা যায়নি", "Could not open image"), Toast.LENGTH_SHORT).show()
                }
            }
        }
    }

    val importLauncher = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        uri?.let { picked ->
            val mime = runCatching { context.contentResolver.getType(picked).orEmpty() }.getOrDefault("")
            val name = picked.lastPathSegment.orEmpty().lowercase()
            when {
                mime.startsWith("image/") || name.endsWith(".jpg") || name.endsWith(".jpeg") ||
                    name.endsWith(".png") || name.endsWith(".webp") -> {
                    scanning = true
                    scope.launch {
                        val bmp = withContext(Dispatchers.IO) { CalendarOcrUtils.decodeSampled(context, picked) }
                        if (bmp != null) {
                            RamadanCalendarEngine.saveAndScanRamadanPhoto(context, bmp, autoSave = false, onComplete = onImportDone)
                        } else {
                            scanning = false
                            Toast.makeText(context, tr(isBn, "ছবি খোলা যায়নি", "Could not open image"), Toast.LENGTH_SHORT).show()
                        }
                    }
                }
                mime == "application/pdf" || name.endsWith(".pdf") -> {
                    scanning = true
                    Toast.makeText(context, tr(isBn, "PDF পড়া হচ্ছে...", "Reading PDF..."), Toast.LENGTH_SHORT).show()
                    RamadanCalendarEngine.importRamadanPdf(context, picked, autoSave = false, onComplete = onImportDone)
                }
                else -> {
                    val raw = runCatching {
                        context.contentResolver.openInputStream(picked)?.bufferedReader()?.readText().orEmpty()
                    }.getOrDefault("")
                    val parsed = RamadanCalendarEngine.parseRamadanText(raw)
                    if (parsed.isNotEmpty()) {
                        pendingDraft = parsed
                        pendingSource = "file"
                    } else {
                        Toast.makeText(
                            context,
                            tr(isBn, "ফাইলে সেহরি/ইফতার পাওয়া যায়নি (ছবি/PDF/CSV/JSON দিন)", "No sehri/iftar found in file (use image/PDF/CSV/JSON)"),
                            Toast.LENGTH_LONG
                        ).show()
                    }
                }
            }
        }
    }

    val exportSampleLauncher = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("text/csv")) { uri ->
        uri?.let { outUri ->
            runCatching {
                val lines = StringBuilder()
                lines.appendLine("date,sehri,iftar")
                val existing = RamadanCalendarEngine.loadDays(context)
                if (existing.isNotEmpty()) {
                    existing.forEach { lines.appendLine("${it.isoDate},${it.sehri},${it.iftar}") }
                } else {
                    lines.appendLine("2027-02-08,05:18,17:50")
                    lines.appendLine("2027-02-09,05:17,17:51")
                }
                context.contentResolver.openOutputStream(outUri)?.use { os -> os.write(lines.toString().toByteArray()) }
                Toast.makeText(context, tr(isBn, "রমজান CSV নমুনা সেভ হয়েছে", "Ramadan CSV sample saved"), Toast.LENGTH_SHORT).show()
            }
        }
    }

    // Verify & Edit dialog before saving imported Ramadan rows
    val draft = pendingDraft
    if (draft != null) {
        var editableDraft by remember(draft) { mutableStateOf(draft) }
        AlertDialog(
            onDismissRequest = { pendingDraft = null },
            title = {
                Text(
                    tr(
                        isBn,
                        "যাচাই ও সেভ (${RamadanCalendarEngine.bnNum(editableDraft.size)} দিন)",
                        "Verify & Save (${editableDraft.size} days)"
                    ),
                    fontWeight = FontWeight.Bold
                )
            },
            text = {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(max = 380.dp)
                        .verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Text(
                        tr(
                            isBn,
                            "উৎস: ${if (pendingSource == "gemini") "Gemini Vision" else "OCR / ফাইল"} • সেভ করার আগে তারিখ, সেহরি ও ইফতার মিলিয়ে নিন (২৪-ঘণ্টা HH:mm)।",
                            "Source: ${if (pendingSource == "gemini") "Gemini Vision" else "OCR / File"} • Verify date, Sehri & Iftar (24h HH:mm) before saving."
                        ),
                        fontSize = 11.sp
                    )
                    editableDraft.forEachIndexed { idx, row ->
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(10.dp))
                                .border(1.dp, palette.glassBorder, RoundedCornerShape(10.dp))
                                .padding(8.dp),
                            verticalArrangement = Arrangement.spacedBy(4.dp)
                        ) {
                            Text(
                                tr(
                                    isBn,
                                    "রমজান ${RamadanCalendarEngine.bnNum(if (row.ramadanDay > 0) row.ramadanDay else idx + 1)} • ${row.isoDate}",
                                    "Ramadan ${if (row.ramadanDay > 0) row.ramadanDay else idx + 1} • ${row.isoDate}"
                                ),
                                fontWeight = FontWeight.Bold,
                                fontSize = 12.sp
                            )
                            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                OutlinedTextField(
                                    value = row.sehri,
                                    onValueChange = { v ->
                                        editableDraft = editableDraft.toMutableList().also { it[idx] = row.copy(sehri = v) }
                                    },
                                    label = { Text(tr(isBn, "সেহরি", "Sehri"), fontSize = 10.sp) },
                                    singleLine = true,
                                    modifier = Modifier.weight(1f)
                                )
                                OutlinedTextField(
                                    value = row.iftar,
                                    onValueChange = { v ->
                                        editableDraft = editableDraft.toMutableList().also { it[idx] = row.copy(iftar = v) }
                                    },
                                    label = { Text(tr(isBn, "ইফতার", "Iftar"), fontSize = 10.sp) },
                                    singleLine = true,
                                    modifier = Modifier.weight(1f)
                                )
                            }
                        }
                    }
                }
            },
            confirmButton = {
                Button(onClick = {
                    val saved = RamadanCalendarEngine.saveDays(context, editableDraft, replaceExisting = true)
                    dayCount = saved
                    summary = RamadanCalendarEngine.getLastSummary(context)
                    pendingDraft = null
                    refreshKey++
                    Toast.makeText(
                        context,
                        tr(isBn, "$saved দিনের রমজান সময়সূচি সেভ ও রিমাইন্ডার সেট হয়েছে!", "Saved $saved Ramadan days & scheduled reminders!"),
                        Toast.LENGTH_LONG
                    ).show()
                }) {
                    Icon(Icons.Rounded.CheckCircle, null, modifier = Modifier.size(16.dp))
                    Spacer(Modifier.width(4.dp))
                    Text(tr(isBn, "সেভ করুন", "Save"))
                }
            },
            dismissButton = {
                TextButton(onClick = { pendingDraft = null }) { Text(tr(isBn, "বাতিল", "Cancel")) }
            }
        )
    }

    if (showPasteJsonDialog) {
        AlertDialog(
            onDismissRequest = { showPasteJsonDialog = false },
            title = { Text(tr(isBn, "Gemini JSON পেস্ট করুন", "Paste Gemini JSON")) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        tr(
                            isBn,
                            "Gemini অ্যাপে রমজান সময়সূচির ছবি + কপি করা প্রম্পট দিয়ে পাওয়া JSON এখানে পেস্ট করুন।",
                            "Paste the JSON returned by the Gemini app for your Ramadan timetable photo."
                        ),
                        fontSize = 11.sp
                    )
                    OutlinedTextField(
                        value = pasteJsonText,
                        onValueChange = { pasteJsonText = it },
                        placeholder = { Text("{\"days\":[{\"day\":1,\"date\":\"2027-02-08\",\"sehri\":\"05:18\",\"iftar\":\"17:50\"}]}", fontSize = 11.sp) },
                        modifier = Modifier.fillMaxWidth().height(180.dp)
                    )
                }
            },
            confirmButton = {
                Button(onClick = {
                    val parsed = RamadanCalendarEngine.parseRamadanJson(pasteJsonText, sourceLabel = "gemini")
                        .ifEmpty { RamadanCalendarEngine.parseRamadanText(pasteJsonText) }
                    if (parsed.isNotEmpty()) {
                        pendingDraft = parsed
                        pendingSource = "gemini"
                        showPasteJsonDialog = false
                        pasteJsonText = ""
                    } else {
                        Toast.makeText(context, tr(isBn, "সঠিক JSON বা সময়সূচি পাওয়া যায়নি", "No valid JSON or schedule found"), Toast.LENGTH_LONG).show()
                    }
                }) { Text(tr(isBn, "যাচাই করুন", "Review")) }
            },
            dismissButton = {
                TextButton(onClick = { showPasteJsonDialog = false }) { Text(tr(isBn, "বাতিল", "Cancel")) }
            }
        )
    }

    if (showGeminiKeyDialog) {
        AlertDialog(
            onDismissRequest = { showGeminiKeyDialog = false },
            title = { Text(tr(isBn, "Gemini API Key (শেয়ার্ড)", "Gemini API Key (Shared)")) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text(
                        tr(
                            isBn,
                            "ক্যালেন্ডার, রামাদান ও বই—সব জায়গায় এই একই এনক্রিপ্টেড API Key ব্যবহার হয়।",
                            "This same encrypted API key is shared across Calendar, Ramadan, and Books."
                        ),
                        fontSize = 11.sp
                    )
                    OutlinedTextField(
                        value = geminiKeyInput,
                        onValueChange = { geminiKeyInput = it },
                        singleLine = true,
                        placeholder = { Text("AIza...") },
                        modifier = Modifier.fillMaxWidth()
                    )
                }
            },
            confirmButton = {
                Button(onClick = {
                    GeminiCalendarVisionReader.saveApiKey(context, geminiKeyInput)
                    hasGeminiKey = GeminiCalendarVisionReader.hasApiKey(context)
                    showGeminiKeyDialog = false
                    refreshKey++
                }) { Text(tr(isBn, "সেভ", "Save")) }
            },
            dismissButton = {
                TextButton(onClick = { showGeminiKeyDialog = false }) { Text(tr(isBn, "বন্ধ", "Close")) }
            }
        )
    }

    Column(modifier = Modifier.fillMaxSize()) {
        OsSubPageHeader(
            title = tr(isBn, "রামাদান ক্যালেন্ডার", "Ramadan Calendar"),
            subtitle = tr(isBn, "সেহরি ও ইফতার • Gemini Vision/OCR • ভয়েস Q&A", "Sehri & Iftar • Gemini Vision/OCR • Voice Q&A"),
            palette = palette,
            onBack = onBack
        )

        LazyColumn(
            modifier = Modifier.fillMaxSize().padding(horizontal = 16.dp),
            contentPadding = PaddingValues(top = 6.dp, bottom = 18.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            item {
                OsSectionHeader(
                    tr(isBn, "আজকের রমজান", "Today's Ramadan"),
                    palette,
                    badgeText = if (info.imported) tr(isBn, "${info.totalDays} দিন", "${info.totalDays} days") else tr(isBn, "ইমপোর্ট হয়নি", "Not Imported")
                )
                OsBentoCard(palette = palette) {
                    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                if (info.today != null) {
                                    tr(isBn, "রমজানের ${RamadanCalendarEngine.bnNum(info.today.ramadanDay)} তম দিন", "Ramadan Day ${info.today.ramadanDay}")
                                } else if (info.daysUntilStart != null) {
                                    tr(isBn, "রমজান শুরু হতে ${RamadanCalendarEngine.bnNum(info.daysUntilStart)} দিন বাকি", "${info.daysUntilStart} days until Ramadan")
                                } else if (info.imported) {
                                    tr(isBn, "রমজান ক্যালেন্ডার সেভ আছে", "Ramadan schedule saved")
                                } else {
                                    tr(isBn, "রমজান ক্যালেন্ডার দিন", "Add Ramadan calendar")
                                },
                                color = palette.primary, fontSize = 18.sp, fontWeight = FontWeight.ExtraBold
                            )
                            Spacer(Modifier.height(2.dp))
                            Text(
                                tr(isBn, "ফোনের তারিখ: ${info.today?.isoDate ?: java.time.LocalDate.now().toString()}", "Phone date: ${info.today?.isoDate ?: java.time.LocalDate.now().toString()}"),
                                color = palette.textSecondary, fontSize = 11.sp, style = TabularTextStyle
                            )
                        }
                        Button(
                            onClick = {
                                val ans = ClosedDomainVoiceRouter.resolveSpokenResponse(context, VoiceSlot.RAMADAN_ALL)
                                SmartMultilingualVoiceEngine.speak(context, tts, ans.text, prefs, SpeakPriority.URGENT)
                            },
                            colors = ButtonDefaults.buttonColors(containerColor = palette.primary, contentColor = palette.bgDeep),
                            shape = RoundedCornerShape(50)
                        ) {
                            Icon(Icons.Rounded.PlayArrow, null, modifier = Modifier.size(16.dp))
                            Spacer(Modifier.width(4.dp))
                            Text(tr(isBn, "সব বলুন", "Speak"), fontWeight = FontWeight.Bold, fontSize = 12.sp)
                        }
                    }

                    val today = info.today
                    if (today != null) {
                        Spacer(Modifier.height(10.dp))
                        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            RamadanTimeTile(
                                label = tr(isBn, "সেহরির শেষ সময়", "Sehri Ends"),
                                time = RamadanCalendarEngine.formatTime12h(today.sehri),
                                accent = palette.emerald,
                                palette = palette,
                                modifier = Modifier.weight(1f)
                            )
                            RamadanTimeTile(
                                label = tr(isBn, "ইফতারের সময়", "Iftar Time"),
                                time = RamadanCalendarEngine.formatTime12h(today.iftar),
                                accent = palette.tertiary,
                                palette = palette,
                                modifier = Modifier.weight(1f)
                            )
                        }
                    }

                    nextEvent?.let { ev ->
                        Spacer(Modifier.height(10.dp))
                        val hrs = ev.minutesLeft / 60
                        val mins = (ev.minutesLeft % 60).toInt()
                        val whenTxt = if (ev.isToday) tr(isBn, "আজ", "Today") else tr(isBn, "পরের দিন", "Next day")
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(14.dp))
                                .background(palette.primary.copy(alpha = 0.12f))
                                .border(1.dp, palette.primary.copy(alpha = 0.35f), RoundedCornerShape(14.dp))
                                .padding(10.dp)
                        ) {
                            Text(
                                tr(
                                    isBn,
                                    "পরবর্তী: ${ev.labelBn} (${RamadanCalendarEngine.formatTime12h(ev.time)}) • $whenTxt • আরও ${RamadanCalendarEngine.bnNum(hrs.toInt())} ঘণ্টা ${RamadanCalendarEngine.bnNum(mins)} মিনিট বাকি",
                                    "Next: ${ev.labelEn} (${RamadanCalendarEngine.formatTime12h(ev.time)}) • $whenTxt • in ${hrs}h ${mins}m"
                                ),
                                color = palette.textPrimary, fontSize = 11.sp, fontWeight = FontWeight.Bold
                            )
                        }
                    }

                    if (!info.imported) {
                        Spacer(Modifier.height(8.dp))
                        Text(
                            tr(
                                isBn,
                                "রমজান ক্যালেন্ডারের ছবি, PDF বা ফাইল দিন—অথবা Gemini JSON পেস্ট করুন। সেভ করার আগে যাচাই করতে পারবেন।",
                                "Import your Ramadan calendar photo, PDF, file, or paste Gemini JSON. You can verify every row before saving."
                            ),
                            color = palette.textSecondary, fontSize = 11.sp
                        )
                    } else if (info.daysAfterEnd != null) {
                        Spacer(Modifier.height(8.dp))
                        Text(
                            tr(isBn, "এই ক্যালেন্ডারের তারিখগুলো শেষ। নতুন রমজান ক্যালেন্ডার ইমপোর্ট করুন।", "This schedule is finished. Import the new Ramadan calendar."),
                            color = palette.textSecondary, fontSize = 11.sp
                        )
                    }
                }
            }

            // Ask Ramadan & Prayer Q&A (matches main Calendar Q&A)
            item {
                OsBentoCard(palette = palette) {
                    Text(
                        tr(isBn, "রামাদান ও নামাজকে যা খুশি জিজ্ঞেস করুন", "Ask Ramadan & Prayer Anything"),
                        color = palette.textPrimary,
                        fontWeight = FontWeight.Bold,
                        fontSize = 14.sp
                    )
                    Text(
                        tr(
                            isBn,
                            "যেমন: \"আগামীকাল ইফতার কখন?\", \"১৫ রমজান সেহরি কখন?\", \"শবে কদরের রাত কবে?\", \"ফজরের সময়?\"",
                            "e.g. \"Tomorrow iftar?\", \"15 Ramadan sehri?\", \"Laylatul Qadr nights?\", \"Fajr time?\""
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
                                    val ans = RamadanCalendarEngine.answerQuestion(context, questionText, defaultIsBn = isBn)
                                    answerText = ans
                                    SmartMultilingualVoiceEngine.speak(context, tts, ans, prefs, SpeakPriority.URGENT)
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
            }

            item {
                OsSectionHeader(
                    tr(isBn, "অটোমেটিক ইসলামিক ভয়েস রিমাইন্ডার", "Automatic Islamic Voice Reminders"),
                    palette,
                    badgeText = if (islamicMaster) tr(isBn, "চালু", "ON") else tr(isBn, "বন্ধ", "OFF")
                )
                OsBentoCard(palette = palette) {
                    Text(
                        tr(
                            isBn,
                            "অ্যাপ বা স্ক্রিন বন্ধ থাকলেও সময় হলে নিজে থেকেই বলবে। ভয়েস ইঞ্জিন: ${if (usingZonos) "ZONOS3-Mini (অফলাইন)" else "অ্যাপের মূল System TTS ভয়েস"}।",
                            "Speaks automatically even with the screen off. Voice engine: ${if (usingZonos) "ZONOS3-Mini (Offline)" else "Unified System TTS"}."
                        ),
                        color = palette.textSecondary, fontSize = 11.sp
                    )
                    OsToggleRow(
                        tr(isBn, "সব ইসলামিক রিমাইন্ডার (মাস্টার সুইচ)", "All Islamic Reminders (Master)"),
                        tr(isBn, "বন্ধ করলে সেহরি, ইফতার ও নামাজের অটো ভয়েস বন্ধ থাকবে", "Turn off to stop all automatic Sehri, Iftar and prayer voice"),
                        islamicMaster, palette
                    ) { v -> islamicMaster = v; prefs.islamicRemindersEnabled = v; refreshKey++ }

                    HorizontalDivider(color = palette.glassBorder, modifier = Modifier.padding(vertical = 4.dp))
                    Text(tr(isBn, "রমজান রিমাইন্ডার", "Ramadan Reminders"), color = palette.emerald, fontSize = 12.sp, fontWeight = FontWeight.Bold)
                    OsToggleRow(
                        tr(isBn, "সেহরি শুরুর আরবি দোয়া ও ঘোষণা", "Sehri start Arabic dua & announcement"),
                        tr(isBn, "সেহরি শুরুর সময় আরবিতে দোয়া পড়ে বাংলায় শুরু হওয়ার কথা বলবে", "Recites the Arabic dua and announces the start of Sehri"),
                        sehriDua, palette
                    ) { v -> sehriDua = v; prefs.ramadanSehriDuaEnabled = v; refreshKey++ }
                    OsToggleRow(
                        tr(isBn, "সেহরির প্রতি ১৫ মিনিটের কাউন্টডাউন", "Sehri 15-minute countdown"),
                        tr(isBn, "সেহরি শেষের আগে প্রতি ১৫ মিনিট পরপর কত সময় বাকি জানাবে", "Announces remaining time every 15 minutes until Sehri ends"),
                        sehriCountdown, palette
                    ) { v -> sehriCountdown = v; prefs.ramadanSehriCountdownEnabled = v; refreshKey++ }
                    OsToggleRow(
                        tr(isBn, "সেহরি শেষ হওয়ার ঘোষণা ও মসজিদে যেতে বলা", "Sehri end announcement & go to mosque"),
                        tr(isBn, "সময় শেষ হলে বাংলায় সুন্দর করে জানিয়ে নামাজের জন্য মসজিদে যেতে বলবে", "Beautifully announces the end of Sehri and tells you to go to the mosque"),
                        sehriEnd, palette
                    ) { v -> sehriEnd = v; prefs.ramadanSehriEndEnabled = v; refreshKey++ }
                    OsToggleRow(
                        tr(isBn, "ইফতারের ১ ঘণ্টা ও ৩০ মিনিট আগের রিমাইন্ডার", "Iftar 1 hour & 30 minute reminders"),
                        tr(isBn, "ইফতারের এক ঘণ্টা আগে ও ত্রিশ মিনিট আগে সময় ও বাকি সময় জানাবে", "Announces Iftar time and remaining time one hour and thirty minutes before"),
                        iftarBefore, palette
                    ) { v -> iftarBefore = v; prefs.ramadanIftarBeforeEnabled = v; refreshKey++ }
                    OsToggleRow(
                        tr(isBn, "ইফতারের সময় আরবি দোয়া ও ঘোষণা", "Iftar time Arabic dua & announcement"),
                        tr(isBn, "ইফতারের সময় আরবিতে দোয়া ও বাংলায় সুন্দর ঘোষণা দেবে", "Recites the Arabic Iftar dua and a beautiful Bangla announcement"),
                        iftarTime, palette
                    ) { v -> iftarTime = v; prefs.ramadanIftarTimeEnabled = v; refreshKey++ }

                    HorizontalDivider(color = palette.glassBorder, modifier = Modifier.padding(vertical = 4.dp))
                    Text(tr(isBn, "নামাজ রিমাইন্ডার (পাঁচ ওয়াক্ত + জুমা)", "Prayer Reminders (5 Daily + Jumu'ah)"), color = palette.emerald, fontSize = 12.sp, fontWeight = FontWeight.Bold)
                    OsToggleRow(
                        tr(isBn, "নামাজের অটো ভয়েস রিমাইন্ডার", "Automatic prayer voice reminders"),
                        tr(isBn, "প্রতিটি নামাজের আগে, সময় হলে ও পরে ভয়েসে মনে করিয়ে দেবে", "Reminds you before, at and after every prayer by voice"),
                        namazEnabled, palette
                    ) { v -> namazEnabled = v; prefs.namazRemindersEnabled = v; refreshKey++ }
                    OsToggleRow(
                        tr(isBn, "নামাজের ১৫ মিনিট আগে", "15 minutes before prayer"),
                        tr(isBn, "খুব শীঘ্রই নামাজের সময়, প্রস্তুত হওয়ার তাগাদা দেবে", "Announces that prayer time is near and tells you to get ready"),
                        namazBefore, palette
                    ) { v -> namazBefore = v; prefs.namazBeforeEnabled = v; refreshKey++ }
                    OsToggleRow(
                        tr(isBn, "নামাজের সময় হলে", "At prayer time"),
                        tr(isBn, "আরবিতে আহ্বান ও বাংলায় জামাতে মসজিদে যেতে বলবে", "Calls in Arabic and tells you to go to the mosque for congregation"),
                        namazAt, palette
                    ) { v -> namazAt = v; prefs.namazAtTimeEnabled = v; refreshKey++ }
                    OsToggleRow(
                        tr(isBn, "নামাজের পরে মনে করিয়ে দেওয়া", "Follow-up after prayer time"),
                        tr(isBn, "নামাজ পড়া না হলে ভদ্রভাবে দ্রুত পড়ে নিতে বলবে", "Gently reminds you to pray if you have not prayed yet"),
                        namazAfter, palette
                    ) { v -> namazAfter = v; prefs.namazAfterEnabled = v; refreshKey++ }

                    Spacer(Modifier.height(6.dp))
                    Text(
                        nextIslamic?.let { ev ->
                            tr(
                                isBn,
                                "পরবর্তী রিমাইন্ডার: ${tr(isBn, ev.titleBn, ev.titleEn)} • ${ev.triggerAt.dayOfMonth}/${ev.triggerAt.monthValue} • ${String.format("%02d:%02d", ev.triggerAt.hour, ev.triggerAt.minute)}",
                                "Next reminder: ${ev.titleEn} • ${ev.triggerAt.dayOfMonth}/${ev.triggerAt.monthValue} • ${String.format("%02d:%02d", ev.triggerAt.hour, ev.triggerAt.minute)}"
                            )
                        } ?: tr(isBn, "এখন কোনো রিমাইন্ডার নেই। রমজান ক্যালেন্ডার ইমপোর্ট করুন।", "No upcoming reminder. Import the Ramadan calendar."),
                        color = if (nextIslamic != null) palette.primary else palette.textSecondary,
                        fontSize = 11.sp, fontWeight = FontWeight.Bold
                    )
                    Spacer(Modifier.height(6.dp))
                    Button(
                        onClick = {
                            IslamicVoiceService.speakNow(context, IslamicReminderEngine.previewSegments(context))
                        },
                        colors = ButtonDefaults.buttonColors(containerColor = palette.emerald, contentColor = palette.bgDeep),
                        shape = RoundedCornerShape(50)
                    ) {
                        Icon(Icons.Rounded.PlayArrow, null, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(4.dp))
                        Text(tr(isBn, "এখনই শুনুন (নমুনা)", "Listen Now (Sample)"), fontWeight = FontWeight.Bold, fontSize = 12.sp)
                    }
                }
            }

            item {
                OsSectionHeader(
                    tr(isBn, "রমজান ক্যালেন্ডার ছবি ও ফাইল (AES-256)", "Ramadan Photo & File Vault"),
                    palette,
                    badgeText = if (hasGeminiKey) "Gemini ON" else "OCR"
                )
                OsBentoCard(palette = palette) {
                    if (scanning) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            modifier = Modifier.padding(bottom = 8.dp)
                        ) {
                            CircularProgressIndicator(modifier = Modifier.size(18.dp), strokeWidth = 2.dp, color = palette.primary)
                            Text(
                                tr(isBn, "রমজান সময়সূচি পড়া হচ্ছে...", "Scanning Ramadan timetable..."),
                                color = palette.primary, fontSize = 12.sp, fontWeight = FontWeight.SemiBold
                            )
                        }
                    }

                    Row(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState())
                    ) {
                        OutlinedButton(
                            onClick = {
                                photoPickerLauncher.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly))
                            },
                            shape = RoundedCornerShape(12.dp)
                        ) {
                            Icon(Icons.Rounded.PhotoLibrary, null, modifier = Modifier.size(15.dp))
                            Spacer(Modifier.width(4.dp))
                            Text(tr(isBn, "ছবি স্ক্যান", "Scan Photo"), fontSize = 11.sp)
                        }
                        OutlinedButton(
                            onClick = { importLauncher.launch(arrayOf("*/*")) },
                            shape = RoundedCornerShape(12.dp)
                        ) {
                            Icon(Icons.Rounded.Upload, null, modifier = Modifier.size(15.dp))
                            Spacer(Modifier.width(4.dp))
                            Text(tr(isBn, "PDF/ফাইল", "PDF/File"), fontSize = 11.sp)
                        }
                        OutlinedButton(
                            onClick = { showPasteJsonDialog = true },
                            shape = RoundedCornerShape(12.dp)
                        ) {
                            Icon(Icons.Rounded.AutoAwesome, null, modifier = Modifier.size(15.dp))
                            Spacer(Modifier.width(4.dp))
                            Text(tr(isBn, "JSON পেস্ট", "Paste JSON"), fontSize = 11.sp)
                        }
                    }

                    Spacer(Modifier.height(6.dp))
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState())
                    ) {
                        TextButton(onClick = {
                            clipboard.setText(AnnotatedString(RamadanCalendarEngine.RAMADAN_VISION_PROMPT))
                            Toast.makeText(context, tr(isBn, "Gemini প্রম্পট কপি হয়েছে", "Gemini prompt copied"), Toast.LENGTH_SHORT).show()
                        }) {
                            Icon(Icons.Rounded.ContentCopy, null, modifier = Modifier.size(14.dp))
                            Spacer(Modifier.width(4.dp))
                            Text(tr(isBn, "প্রম্পট কপি", "Copy Prompt"), fontSize = 11.sp)
                        }
                        TextButton(onClick = {
                            geminiKeyInput = GeminiCalendarVisionReader.getApiKey(context)
                            showGeminiKeyDialog = true
                        }) {
                            Icon(Icons.Rounded.AutoAwesome, null, modifier = Modifier.size(14.dp))
                            Spacer(Modifier.width(4.dp))
                            Text(
                                if (hasGeminiKey) tr(isBn, "Gemini কী ✓", "Gemini Key ✓")
                                else tr(isBn, "Gemini কী দিন", "Set Gemini Key"),
                                fontSize = 11.sp
                            )
                        }
                        TextButton(onClick = { exportSampleLauncher.launch("Ramadan_Calendar.csv") }) {
                            Icon(Icons.Rounded.Download, null, modifier = Modifier.size(14.dp))
                            Spacer(Modifier.width(4.dp))
                            Text(tr(isBn, "CSV নমুনা", "Sample CSV"), fontSize = 11.sp)
                        }
                    }

                    if (photoThumb != null) {
                        Spacer(Modifier.height(8.dp))
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(14.dp))
                                .background(palette.bgDeep.copy(alpha = 0.65f))
                                .border(1.dp, palette.glassBorder, RoundedCornerShape(14.dp))
                                .padding(8.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Image(
                                bitmap = photoThumb!!,
                                contentDescription = "Ramadan Ref",
                                modifier = Modifier.size(64.dp).clip(RoundedCornerShape(10.dp)),
                                contentScale = ContentScale.Crop
                            )
                            Spacer(Modifier.width(10.dp))
                            Column(modifier = Modifier.weight(1f)) {
                                Text(tr(isBn, "এনক্রিপ্টেড রমজান ক্যালেন্ডার ছবি", "Encrypted Ramadan Calendar Photo"), color = palette.emerald, fontWeight = FontWeight.Bold, fontSize = 12.sp)
                                Text(summary.ifBlank { tr(isBn, "ছবি সেভ করা আছে", "Photo stored") }, color = palette.textSecondary, fontSize = 11.sp, maxLines = 2, overflow = TextOverflow.Ellipsis)
                            }
                            IconButton(onClick = {
                                RamadanCalendarEngine.clearAll(context)
                                photoThumb = null
                                summary = ""
                                dayCount = 0
                                ocrReport = null
                                refreshKey++
                            }) { Icon(Icons.Rounded.Delete, null, tint = Color(0xFFEF4444), modifier = Modifier.size(18.dp)) }
                        }
                    }

                    ocrReport?.let { rep ->
                        Spacer(Modifier.height(6.dp))
                        Text(
                            tr(isBn, "পড়া হয়েছে: ${RamadanCalendarEngine.bnNum(rep.daysFound)} দিনের সেহরি ও ইফতার (${rep.sourceLabel})", "Read: ${rep.daysFound} days (${rep.sourceLabel})"),
                            color = if (rep.daysFound > 0) palette.emerald else palette.secondary,
                            fontSize = 11.sp, fontWeight = FontWeight.SemiBold
                        )
                    }

                    if (dayCount > 0) {
                        Spacer(Modifier.height(4.dp))
                        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                            Text(tr(isBn, "সেভ করা রমজান দিন: ${RamadanCalendarEngine.bnNum(dayCount)} দিন", "Saved Ramadan days: $dayCount"), color = palette.emerald, fontSize = 11.sp, fontWeight = FontWeight.Bold)
                            TextButton(onClick = {
                                pendingDraft = days
                                pendingSource = "edit"
                            }) { Text(tr(isBn, "এডিট", "Edit"), color = palette.primary, fontSize = 11.sp) }
                            TextButton(onClick = {
                                RamadanCalendarEngine.clearAll(context)
                                dayCount = 0
                                summary = ""
                                photoThumb = null
                                ocrReport = null
                                refreshKey++
                            }) { Text(tr(isBn, "মুছুন", "Clear"), color = Color(0xFFEF4444), fontSize = 11.sp) }
                        }
                    }
                }
            }

            if (days.isNotEmpty()) {
                item {
                    OsSectionHeader(tr(isBn, "পূর্ণ রমজান সময়সূচি", "Full Ramadan Schedule"), palette, badgeText = "${days.size}")
                }
                items(days, key = { it.isoDate }) { d ->
                    val isToday = d.isoDate == java.time.LocalDate.now().toString()
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(14.dp))
                            .background(if (isToday) palette.emerald.copy(alpha = 0.14f) else palette.glassSurface)
                            .border(1.dp, if (isToday) palette.emerald.copy(alpha = 0.55f) else palette.glassBorder, RoundedCornerShape(14.dp))
                            .padding(horizontal = 12.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Icon(Icons.Rounded.NightsStay, null, tint = if (isToday) palette.emerald else palette.primary, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(10.dp))
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                tr(isBn, "রমজান ${RamadanCalendarEngine.bnNum(d.ramadanDay)} • ${RamadanCalendarEngine.formatDateBn(d.isoDate)}", "Ramadan ${d.ramadanDay} • ${RamadanCalendarEngine.formatDateEn(d.isoDate)}"),
                                color = palette.textPrimary, fontSize = 12.sp, fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis
                            )
                            Text(
                                tr(isBn, "সেহরি ${RamadanCalendarEngine.formatTime12h(d.sehri)} • ইফতার ${RamadanCalendarEngine.formatTime12h(d.iftar)}", "Sehri ${RamadanCalendarEngine.formatTime12h(d.sehri)} • Iftar ${RamadanCalendarEngine.formatTime12h(d.iftar)}"),
                                color = palette.textSecondary, fontSize = 11.sp, style = TabularTextStyle
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun RamadanTimeTile(
    label: String,
    time: String,
    accent: Color,
    palette: LexoraPalette,
    modifier: Modifier = Modifier
) {
    Column(
        modifier = modifier
            .clip(RoundedCornerShape(16.dp))
            .background(accent.copy(alpha = 0.13f))
            .border(1.dp, accent.copy(alpha = 0.35f), RoundedCornerShape(16.dp))
            .padding(12.dp)
    ) {
        Text(label, color = accent, fontSize = 10.sp, fontWeight = FontWeight.Bold)
        Spacer(Modifier.height(4.dp))
        Text(time, color = palette.textPrimary, fontSize = 16.sp, fontWeight = FontWeight.ExtraBold, style = TabularTextStyle)
    }
}
