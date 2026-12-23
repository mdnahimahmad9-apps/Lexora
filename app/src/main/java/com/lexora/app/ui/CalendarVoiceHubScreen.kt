package com.lexora.app.ui

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import android.speech.tts.TextToSpeech
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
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
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.CalendarMonth
import androidx.compose.material.icons.rounded.CameraAlt
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.EditCalendar
import androidx.compose.material.icons.rounded.GraphicEq
import androidx.compose.material.icons.rounded.Mic
import androidx.compose.material.icons.rounded.PhotoLibrary
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Upload
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import com.lexora.app.calendar.CalendarMode
import com.lexora.app.calendar.CalendarOcrReport
import com.lexora.app.calendar.CalendarOcrUtils
import com.lexora.app.calendar.HijriAnchor
import com.lexora.app.calendar.TripleCalendarEngine
import com.lexora.app.data.LexoraPrefs
import com.lexora.app.engine.MasterAudioPipeline
import com.lexora.app.service.LexoraVoiceWakeService
import com.lexora.app.service.WakeState
import com.lexora.app.voice.ClosedDomainVoiceRouter
import com.lexora.app.voice.NativeWakeBridge
import com.lexora.app.voice.VoiceSlot
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.time.LocalDate

@Composable
fun CalendarVoiceHubScreen(
    prefs: LexoraPrefs,
    palette: LexoraPalette,
    isBn: Boolean,
    tts: TextToSpeech?,
    onBack: () -> Unit
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val wakeTel by LexoraVoiceWakeService.wakeTelemetry.collectAsStateWithLifecycle()

    var refreshKey by remember { mutableIntStateOf(0) }
    val todayInfo = remember(refreshKey) { TripleCalendarEngine.getToday(context) }
    var hijriOffset by remember { mutableIntStateOf(TripleCalendarEngine.getHijriOffset(context)) }
    var banglaOffset by remember { mutableIntStateOf(TripleCalendarEngine.getBanglaOffset(context)) }
    var savedAnchor by remember { mutableStateOf(TripleCalendarEngine.loadHijriAnchor(context)) }
    var showAnchorDialog by remember { mutableStateOf(false) }

    var calendarMode by remember { mutableStateOf(TripleCalendarEngine.getCalendarMode(context)) }
    var onlineSyncing by remember { mutableStateOf(false) }
    var onlineAttempted by remember { mutableStateOf(false) }
    var onlineSyncOk by remember { mutableStateOf<Boolean?>(null) }
    var onlineRetry by remember { mutableIntStateOf(0) }

    var ocrSummary by remember { mutableStateOf(TripleCalendarEngine.getLastOcrSummary(context)) }
    var ocrPreviewReport by remember { mutableStateOf<CalendarOcrReport?>(null) }
    var photoThumb by remember { mutableStateOf<ImageBitmap?>(null) }
    var overrideCount by remember { mutableIntStateOf(TripleCalendarEngine.getOverrideCount(context)) }

    var wakeEnabled by remember { mutableStateOf(LexoraVoiceWakeService.isWakeEnabled(context)) }
    var onlineVoice by remember { mutableStateOf(prefs.onlineVoiceRecognitionEnabled) }
    var matchDist by remember { mutableFloatStateOf(LexoraVoiceWakeService.getMatchThreshold(context)) }
    var pocketShake by remember { mutableStateOf(LexoraVoiceWakeService.isPocketShakeEnabled(context)) }
    var recordingSlot by remember { mutableStateOf<VoiceSlot?>(null) }
    var slotCounts by remember {
        mutableStateOf(VoiceSlot.entries.associateWith { NativeWakeBridge.getSlotSampleCount(context, it) })
    }

    LaunchedEffect(refreshKey) {
        photoThumb = withContext(Dispatchers.IO) {
            TripleCalendarEngine.loadCalendarPhoto(context, sampleSize = 2)?.asImageBitmap()
        }
    }

    // Heal older installs: if a calendar photo is saved but the month map is
    // missing or only partial, scan the saved photo again and fill the month.
    LaunchedEffect(Unit) {
        if (overrideCount < 20 && TripleCalendarEngine.hasSavedCalendarPhoto(context)) {
            val bmp = withContext(Dispatchers.IO) { TripleCalendarEngine.loadCalendarPhoto(context, sampleSize = 1) }
            if (bmp != null) {
                TripleCalendarEngine.saveAndScanCalendarPhoto(context, bmp) { report ->
                    ocrPreviewReport = report
                    ocrSummary = TripleCalendarEngine.getLastOcrSummary(context)
                    overrideCount = TripleCalendarEngine.getOverrideCount(context)
                    refreshKey++
                }
            }
        }
    }

    // Online/Auto mode: fetch today's Bangladesh calendar once when the screen opens or the mode changes.
    // If the network fails, todayInfo silently falls back to the offline calculation.
    LaunchedEffect(calendarMode, onlineRetry) {
        if (calendarMode != CalendarMode.OFFLINE && TripleCalendarEngine.needsOnlineSync(context)) {
            onlineSyncing = true
            TripleCalendarEngine.syncOnlineCalendar(context) { res ->
                onlineSyncing = false
                onlineAttempted = true
                onlineSyncOk = res.fetched
                refreshKey++
            }
        }
    }

    DisposableEffect(Unit) {
        onDispose { LexoraVoiceWakeService.setTrainingPause(false) }
    }

    val micPermLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (granted) {
            wakeEnabled = true
            LexoraVoiceWakeService.setWakeEnabled(context, true)
            Toast.makeText(context, tr(isBn, "২৪/৭ ভয়েস ওয়েক চালু হয়েছে!", "24/7 Voice Wake Active!"), Toast.LENGTH_SHORT).show()
        } else {
            wakeEnabled = false
            Toast.makeText(context, tr(isBn, "মাইক্রোফোন পারমিশন প্রয়োজন", "Microphone permission required"), Toast.LENGTH_SHORT).show()
        }
    }

    val cameraPreviewLauncher = rememberLauncherForActivityResult(ActivityResultContracts.TakePicturePreview()) { bmp ->
        if (bmp != null) {
            TripleCalendarEngine.saveAndScanCalendarPhoto(context, bmp) { report ->
                ocrPreviewReport = report
                ocrSummary = TripleCalendarEngine.getLastOcrSummary(context)
                overrideCount = TripleCalendarEngine.getOverrideCount(context)
                refreshKey++
            }
        }
    }

    val galleryImageLauncher = rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) { uri ->
        if (uri != null) {
            scope.launch {
                val bmp = withContext(Dispatchers.IO) { CalendarOcrUtils.decodeSampled(context, uri) }
                if (bmp != null) {
                    TripleCalendarEngine.saveAndScanCalendarPhoto(context, bmp) { report ->
                        ocrPreviewReport = report
                        ocrSummary = TripleCalendarEngine.getLastOcrSummary(context)
                        overrideCount = TripleCalendarEngine.getOverrideCount(context)
                        refreshKey++
                    }
                }
            }
        }
    }

    val importCalLauncher = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        uri?.let { picked ->
            val mime = runCatching { context.contentResolver.getType(picked).orEmpty() }.getOrDefault("")
            val name = picked.lastPathSegment.orEmpty().lowercase()
            when {
                mime.startsWith("image/") || name.endsWith(".jpg") || name.endsWith(".jpeg") || name.endsWith(".png") || name.endsWith(".webp") -> {
                    scope.launch {
                        val bmp = withContext(Dispatchers.IO) { CalendarOcrUtils.decodeSampled(context, picked) }
                        if (bmp != null) {
                            TripleCalendarEngine.saveAndScanCalendarPhoto(context, bmp) { report ->
                                ocrPreviewReport = report
                                ocrSummary = TripleCalendarEngine.getLastOcrSummary(context)
                                overrideCount = TripleCalendarEngine.getOverrideCount(context)
                                refreshKey++
                                Toast.makeText(
                                    context,
                                    if (overrideCount > 0) tr(isBn, "ক্যালেন্ডার ছবি থেকে তারিখ মিলানো হয়েছে ($overrideCount দিন)", "Calendar dates matched ($overrideCount days)")
                                    else tr(isBn, "ছবি সেভ হয়েছে, তবে তারিখ পড়া যায়নি", "Photo saved, but dates not readable"),
                                    Toast.LENGTH_LONG
                                ).show()
                            }
                        } else {
                            Toast.makeText(context, tr(isBn, "ছবি খোলা যায়নি", "Could not open image"), Toast.LENGTH_SHORT).show()
                        }
                    }
                }
                mime == "application/pdf" || name.endsWith(".pdf") -> {
                    Toast.makeText(context, tr(isBn, "PDF পড়া হচ্ছে...", "Reading PDF..."), Toast.LENGTH_SHORT).show()
                    TripleCalendarEngine.importPdfCalendar(context, picked) { report ->
                        ocrPreviewReport = report
                        ocrSummary = TripleCalendarEngine.getLastOcrSummary(context)
                        overrideCount = TripleCalendarEngine.getOverrideCount(context)
                        refreshKey++
                        Toast.makeText(
                            context,
                            if (overrideCount > 0) tr(isBn, "PDF থেকে তারিখ মিলানো হয়েছে ($overrideCount দিন)", "PDF dates matched ($overrideCount days)")
                            else tr(isBn, "PDF-এ তারিখ পড়া যায়নি", "No dates readable in PDF"),
                            Toast.LENGTH_LONG
                        ).show()
                    }
                }
                else -> {
                    val raw = runCatching {
                        context.contentResolver.openInputStream(picked)?.bufferedReader()?.readText().orEmpty()
                    }.getOrDefault("")
                    val count = TripleCalendarEngine.importCalendarTextFile(context, raw)
                    overrideCount = TripleCalendarEngine.getOverrideCount(context)
                    refreshKey++
                    Toast.makeText(
                        context,
                        if (count > 0) tr(isBn, "$count দিনের ক্যালেন্ডার ফাইল ইম্পোর্ট হয়েছে!", "Imported $count calendar dates!")
                        else tr(isBn, "ফাইল ফরম্যাট সঠিক নয় (ছবি/PDF/CSV/JSON দিন)", "Invalid file (use image/PDF/CSV/JSON)"),
                        Toast.LENGTH_LONG
                    ).show()
                }
            }
        }
    }

    val exportCsvTemplateLauncher = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("text/csv")) { uri ->
        uri?.let {
            runCatching {
                context.contentResolver.openOutputStream(it)?.use { os ->
                    os.write(TripleCalendarEngine.exportMonthSampleCsv(context).toByteArray())
                }
                Toast.makeText(context, tr(isBn, "মাসিক CSV টেমপ্লেট সেভ হয়েছে", "Monthly CSV template saved"), Toast.LENGTH_SHORT).show()
            }
        }
    }

    Column(modifier = Modifier.fillMaxSize()) {
        OsSubPageHeader(
            title = tr(isBn, "ট্রিপল ক্যালেন্ডার ও ২৪/৭ ভয়েস", "Triple Calendar & 24/7 Voice"),
            subtitle = tr(isBn, "ইংরেজি, বাংলা, আরবি তারিখ • ফটো/ফাইল ভল্ট • অফলাইন ওয়েক", "Eng/Bn/Hijri • Photo/File Vault • Always-On Voice"),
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
                    tr(isBn, "আজকের তারিখ", "Today's Date"),
                    palette,
                    badgeText = if (todayInfo.hasImportedBnAr) {
                        when {
                            todayInfo.sourceLabel.startsWith("Imported") -> tr(isBn, "ইমপোর্ট করা ছবি/ফাইল", "Imported File/Photo")
                            todayInfo.sourceLabel.startsWith("Online") -> tr(isBn, "অনলাইন ক্যালেন্ডার", "Online Calendar")
                            todayInfo.sourceLabel.startsWith("Calendar Anchor") -> tr(isBn, "হিজরি অ্যাঙ্কর", "Hijri Anchor")
                            else -> todayInfo.sourceLabel
                        }
                    } else tr(isBn, "ফোনের তারিখ", "Phone Date")
                )
                OsBentoCard(palette = palette) {
                    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                        Column {
                            Text(
                                if (isBn) todayInfo.weekdayBn else todayInfo.weekdayEn,
                                color = palette.primary, fontSize = 20.sp, fontWeight = FontWeight.ExtraBold
                            )
                            Text(todayInfo.isoDate, color = palette.textSecondary, fontSize = 11.sp, style = TabularTextStyle)
                        }
                        Button(
                            onClick = {
                                val ans = ClosedDomainVoiceRouter.resolveSpokenResponse(context, VoiceSlot.CAL_ALL)
                                MasterAudioPipeline.speak(context, tts, ans.text, prefs, priority = 100)
                            },
                            colors = ButtonDefaults.buttonColors(containerColor = palette.primary, contentColor = palette.bgDeep),
                            shape = RoundedCornerShape(50)
                        ) {
                            Icon(Icons.Rounded.PlayArrow, null, modifier = Modifier.size(16.dp))
                            Spacer(Modifier.width(4.dp))
                            Text(tr(isBn, "সব বলুন", "Speak All"), fontWeight = FontWeight.Bold, fontSize = 12.sp)
                        }
                    }

                    Spacer(Modifier.height(10.dp))
                    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        CalendarTile(
                            label = tr(isBn, "ইংরেজি", "English"),
                            dateStr = "${todayInfo.engDay} ${if (isBn) todayInfo.engMonthBn else todayInfo.engMonthEn}",
                            yearStr = "${todayInfo.engYear}",
                            daysBadge = tr(isBn, "${todayInfo.engDaysInMonth} দিন", "${todayInfo.engDaysInMonth}d"),
                            accent = palette.primary,
                            palette = palette,
                            modifier = Modifier.weight(1f)
                        )
                        if (todayInfo.hasImportedBnAr) {
                            CalendarTile(
                                label = tr(isBn, "বাংলা", "Bangla"),
                                dateStr = "${todayInfo.bnDay} ${if (isBn) todayInfo.bnMonthBn else todayInfo.bnMonthEn}",
                                yearStr = if (todayInfo.bnMonthBn.isNotBlank()) "${todayInfo.bnYear}" else "",
                                daysBadge = tr(isBn, "${todayInfo.bnDaysInMonth} দিন", "${todayInfo.bnDaysInMonth}d"),
                                accent = palette.emerald,
                                palette = palette,
                                modifier = Modifier.weight(1f)
                            )
                            CalendarTile(
                                label = tr(isBn, "আরবি", "Hijri"),
                                dateStr = "${todayInfo.arDay} ${if (isBn) todayInfo.arMonthBn else todayInfo.arMonthEn}",
                                yearStr = if (todayInfo.arMonthBn.isNotBlank()) "${todayInfo.arYear}" else "",
                                daysBadge = tr(isBn, "${todayInfo.arDaysInMonth} দিন", "${todayInfo.arDaysInMonth}d"),
                                accent = palette.tertiary,
                                palette = palette,
                                modifier = Modifier.weight(1f)
                            )
                        }
                    }

                    if (!todayInfo.hasImportedBnAr) {
                        Spacer(Modifier.height(8.dp))
                        Text(
                            tr(
                                isBn,
                                "বাংলা ও আরবি তারিখ ডিফল্টভাবে দেখানো হয় না। আপনার বাংলা/আরবি ক্যালেন্ডারের ছবি, PDF বা ফাইল দিলে ইংরেজি তারিখের সাথে মিলিয়ে সেই তারিখ বলা হবে।",
                                "Bangla and Arabic dates are hidden by default. Add your Bangla/Arabic calendar photo, PDF or file to match those dates with the English date."
                            ),
                            color = palette.textSecondary, fontSize = 11.sp
                        )
                    }

                    if (todayInfo.hasImportedBnAr) {
                        Spacer(Modifier.height(10.dp))
                        Text(tr(isBn, "ইমপোর্ট করা ক্যালেন্ডার সঠিক না হলে সমন্বয় করুন", "Adjust if imported calendar is off by a day"), color = palette.textPrimary, fontSize = 11.sp, fontWeight = FontWeight.Bold)
                        Row(modifier = Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            listOf(-2, -1, 0, 1, 2).forEach { off ->
                                FilterChip(
                                    selected = hijriOffset == off,
                                    onClick = {
                                        hijriOffset = off
                                        TripleCalendarEngine.setHijriOffset(context, off)
                                        refreshKey++
                                    },
                                    label = { Text(if (off > 0) "+$off" else "$off", fontSize = 11.sp) }
                                )
                            }
                            FilledTonalButton(onClick = { showAnchorDialog = true }, shape = RoundedCornerShape(50)) {
                                Icon(Icons.Rounded.EditCalendar, null, modifier = Modifier.size(14.dp))
                                Spacer(Modifier.width(4.dp))
                                Text(tr(isBn, "হিজরি অ্যাঙ্কর", "Hijri Anchor"), fontSize = 11.sp)
                            }
                        }
                        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            listOf(-1, 0, 1).forEach { off ->
                                FilterChip(
                                    selected = banglaOffset == off,
                                    onClick = {
                                        banglaOffset = off
                                        TripleCalendarEngine.setBanglaOffset(context, off)
                                        refreshKey++
                                    },
                                    label = { Text(if (off > 0) "+$off" else "$off", fontSize = 11.sp) }
                                )
                            }
                            if (savedAnchor != null) {
                                TextButton(onClick = {
                                    TripleCalendarEngine.saveHijriAnchor(context, null)
                                    savedAnchor = null
                                    refreshKey++
                                }) { Text(tr(isBn, "অ্যাঙ্কর রিসেট", "Clear Anchor"), color = Color(0xFFEF4444), fontSize = 11.sp) }
                            }
                        }
                    }
                }
            }

            item {
                OsSectionHeader(tr(isBn, "ক্যালেন্ডার সোর্স: অফলাইন / অনলাইন / অটো", "Calendar Source: Offline / Online / Auto"), palette)
                OsBentoCard(palette = palette) {
                    Row(modifier = Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        CalendarMode.entries.forEach { mode ->
                            val lbl = when (mode) {
                                CalendarMode.OFFLINE -> tr(isBn, "অফলাইন", "Offline")
                                CalendarMode.ONLINE -> tr(isBn, "অনলাইন", "Online")
                                CalendarMode.AUTO -> tr(isBn, "অটো", "Auto")
                            }
                            FilterChip(
                                selected = calendarMode == mode,
                                onClick = {
                                    calendarMode = mode
                                    TripleCalendarEngine.setCalendarMode(context, mode)
                                    onlineAttempted = false
                                    onlineSyncOk = null
                                    refreshKey++
                                },
                                label = { Text(lbl, fontSize = 12.sp, fontWeight = FontWeight.Bold) }
                            )
                        }
                    }
                    Spacer(Modifier.height(6.dp))
                    Text(
                        when (calendarMode) {
                            CalendarMode.OFFLINE -> tr(
                                isBn,
                                "ফোনের ভিতরের হিসাবে বাংলা ও হিজরি তারিখ দেখা যায়। ইন্টারনেট লাগে না। ছবি বা ফাইল দিলে সেটির তারিখ সবচেয়ে আগে ধরা হয়।",
                                "Bangla and Hijri dates come from the phone calculation. No internet is needed. A photo or file still has first priority."
                            )
                            CalendarMode.ONLINE -> tr(
                                isBn,
                                "বাংলাদেশের ক্যালেন্ডার ওয়েবসাইট থেকে বাংলা ও হিজরি তারিখ নেওয়া হয়। নেট না থাকলে অফলাইন হিসাব ব্যবহার হয়। ছবি বা ফাইল দিলে সেটির তারিখ সবচেয়ে আগে ধরা হয়।",
                                "Bangla and Hijri dates come from the Bangladesh calendar website. If the net is off, the offline calculation is used. A photo or file still has first priority."
                            )
                            CalendarMode.AUTO -> tr(
                                isBn,
                                "আগে অনলাইনে সঠিক তারিখ নিতে চেষ্টা করে। না পেলে নিজে থেকেই অফলাইন হিসাবে চলে। ছবি বা ফাইল দিলে সেটির তারিখ সবচেয়ে আগে ধরা হয়।",
                                "Tries the online date first. If that fails, it uses the offline calculation. A photo or file still has first priority."
                            )
                        },
                        color = palette.textSecondary, fontSize = 12.sp
                    )
                    Spacer(Modifier.height(8.dp))
                    when {
                        calendarMode == CalendarMode.OFFLINE -> Text(
                            tr(isBn, "অফলাইন সক্রিয়: এখন ইন্টারনেটে কিছু যায় না।", "Offline active: nothing goes to the internet now."),
                            color = palette.emerald, fontSize = 12.sp, fontWeight = FontWeight.Bold
                        )
                        onlineSyncing -> {
                            Text(tr(isBn, "অনলাইন থেকে তারিখ আনা হচ্ছে...", "Fetching the online date..."), color = palette.primary, fontSize = 12.sp, fontWeight = FontWeight.Bold)
                            LinearProgressIndicator(
                                modifier = Modifier.fillMaxWidth().padding(top = 4.dp).height(6.dp).clip(RoundedCornerShape(50)),
                                color = palette.primary,
                                trackColor = palette.glassBorder
                            )
                        }
                        todayInfo.sourceLabel.startsWith("Online") -> Text(
                            tr(isBn, "অনলাইন তারিখ সক্রিয়: বাংলা ${todayInfo.bnDay} ${todayInfo.bnMonthBn}, আরবি ${todayInfo.arDay} ${todayInfo.arMonthBn}", "Online date active: Bangla ${todayInfo.bnDay} ${todayInfo.bnMonthEn}, Hijri ${todayInfo.arDay} ${todayInfo.arMonthEn}"),
                            color = palette.emerald, fontSize = 12.sp, fontWeight = FontWeight.Bold
                        )
                        onlineAttempted && onlineSyncOk != true -> Text(
                            tr(isBn, "অনলাইনে সংযোগ হয়নি। অফলাইন হিসাব ব্যবহার হচ্ছে।", "Could not reach the online calendar. Using the offline calculation."),
                            color = Color(0xFFF59E0B), fontSize = 12.sp, fontWeight = FontWeight.Bold
                        )
                        else -> Text(
                            tr(isBn, "অনলাইন তারিখ এখনো লাগানো হয়নি। অফলাইন হিসাব ব্যবহার হচ্ছে।", "Online date is not loaded yet. Using the offline calculation."),
                            color = palette.textSecondary, fontSize = 12.sp
                        )
                    }
                    Spacer(Modifier.height(8.dp))
                    OutlinedButton(
                        enabled = calendarMode != CalendarMode.OFFLINE && !onlineSyncing,
                        onClick = { onlineRetry++ },
                        shape = RoundedCornerShape(50)
                    ) {
                        Icon(Icons.Rounded.Refresh, null, modifier = Modifier.size(15.dp))
                        Spacer(Modifier.width(4.dp))
                        Text(tr(isBn, "অনলাইন থেকে আপডেট করুন", "Update from Online"), fontSize = 12.sp)
                    }
                }
            }

            item {
                OsSectionHeader(tr(isBn, "ক্যালেন্ডারের ছবি ও ফাইল ভল্ট (AES-256)", "Calendar Photo & File Vault"), palette)
                OsBentoCard(palette = palette) {
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                        OutlinedButton(onClick = { cameraPreviewLauncher.launch(null) }, modifier = Modifier.weight(1f), shape = RoundedCornerShape(12.dp)) {
                            Icon(Icons.Rounded.CameraAlt, null, modifier = Modifier.size(15.dp))
                            Spacer(Modifier.width(4.dp))
                            Text(tr(isBn, "ছবি তুলুন", "Camera"), fontSize = 11.sp)
                        }
                        OutlinedButton(onClick = { galleryImageLauncher.launch("image/*") }, modifier = Modifier.weight(1f), shape = RoundedCornerShape(12.dp)) {
                            Icon(Icons.Rounded.PhotoLibrary, null, modifier = Modifier.size(15.dp))
                            Spacer(Modifier.width(4.dp))
                            Text(tr(isBn, "গ্যালারি", "Gallery"), fontSize = 11.sp)
                        }
                    }

                    if (photoThumb != null) {
                        Spacer(Modifier.height(10.dp))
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
                                contentDescription = "Calendar Ref",
                                modifier = Modifier.size(64.dp).clip(RoundedCornerShape(10.dp)),
                                contentScale = ContentScale.Crop
                            )
                            Spacer(Modifier.width(10.dp))
                            Column(modifier = Modifier.weight(1f)) {
                                Text(tr(isBn, "এনক্রিপ্টেড ক্যালেন্ডার ছবি (.enc)", "Encrypted Calendar Photo"), color = palette.emerald, fontWeight = FontWeight.Bold, fontSize = 12.sp)
                                Text(ocrSummary.ifBlank { tr(isBn, "ছবি সেভ করা আছে", "Photo Stored") }, color = palette.textSecondary, fontSize = 11.sp, maxLines = 2)
                            }
                            IconButton(onClick = {
                                TripleCalendarEngine.deleteCalendarPhoto(context)
                                photoThumb = null
                                ocrSummary = ""
                            }) { Icon(Icons.Rounded.Delete, null, tint = Color(0xFFEF4444), modifier = Modifier.size(18.dp)) }
                        }
                    }

                    ocrPreviewReport?.let { rep ->
                        Spacer(Modifier.height(6.dp))
                        Text(
                            tr(
                                isBn,
                                "OCR সনাক্ত: ${rep.detectedMonthName} ${rep.detectedYear ?: ""} (${rep.detectedMonthLength ?: "?"} দিন) • ${rep.matchedDates} তারিখ মিলেছে",
                                "OCR Detected: ${rep.detectedMonthName} ${rep.detectedYear ?: ""} (${rep.detectedMonthLength ?: "?"} days) • ${rep.matchedDates} dates matched"
                            ),
                            color = palette.primary, fontSize = 11.sp, fontWeight = FontWeight.SemiBold
                        )
                    }

                    HorizontalDivider(color = palette.glassBorder, modifier = Modifier.padding(vertical = 8.dp))

                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                        OutlinedButton(onClick = { importCalLauncher.launch(arrayOf("image/*", "application/pdf", "text/*", "application/json", "*/*")) }, modifier = Modifier.weight(1f), shape = RoundedCornerShape(12.dp)) {
                            Icon(Icons.Rounded.Upload, null, modifier = Modifier.size(15.dp))
                            Spacer(Modifier.width(4.dp))
                            Text(tr(isBn, "ছবি/PDF/ফাইল", "Image/PDF/File"), fontSize = 11.sp)
                        }
                        OutlinedButton(onClick = { exportCsvTemplateLauncher.launch("Lexora_Calendar_Month.csv") }, modifier = Modifier.weight(1f), shape = RoundedCornerShape(12.dp)) {
                            Icon(Icons.Rounded.Download, null, modifier = Modifier.size(15.dp))
                            Spacer(Modifier.width(4.dp))
                            Text(tr(isBn, "CSV নমুনা", "Sample CSV"), fontSize = 11.sp)
                        }
                    }
                    if (overrideCount > 0) {
                        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                            Text(tr(isBn, "ইম্পোর্ট করা তারিখ: $overrideCount দিন", "Custom File Dates Active: $overrideCount"), color = palette.emerald, fontSize = 11.sp, fontWeight = FontWeight.Bold)
                            TextButton(onClick = {
                                TripleCalendarEngine.clearOverrides(context)
                                overrideCount = 0
                                refreshKey++
                            }) { Text(tr(isBn, "মুছুন", "Clear"), color = Color(0xFFEF4444), fontSize = 11.sp) }
                        }
                    }
                }
            }

            item {
                OsSectionHeader(tr(isBn, "২৪/৭ স্ক্রিন-অফ ভয়েস ওয়েক ও ট্রেনিং", "24/7 Screen-Off Voice Wake & Training"), palette)
                OsBentoCard(palette = palette) {
                    OsToggleRow(
                        tr(isBn, "২৪/৭ ডুয়েল-ইঞ্জিন ভয়েস ওয়েক চালু করুন", "Enable 24/7 Always-On Voice Wake"),
                        tr(isBn, "স্ক্রিন অফ/টেবিল/পকেট সব জায়গায় শুধু অ্যাপ ও ক্যালেন্ডার প্রশ্নের উত্তর দেবে", "Answers calendar & internal queries screen-off"),
                        wakeEnabled, palette
                    ) { wantOn ->
                        if (wantOn) {
                            if (ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) {
                                wakeEnabled = true
                                LexoraVoiceWakeService.setWakeEnabled(context, true)
                            } else {
                                micPermLauncher.launch(Manifest.permission.RECORD_AUDIO)
                            }
                        } else {
                            wakeEnabled = false
                            LexoraVoiceWakeService.setWakeEnabled(context, false)
                        }
                    }

                    OsToggleRow(
                        tr(isBn, "অনলাইন ভয়েস রিকগনিশন (ঐচ্ছিক)", "Online Voice Recognition (Optional)"),
                        tr(isBn, "চালু করলে শুধু কথা বোঝার জন্য ফোনের অনলাইন সার্ভিস ব্যবহার হয়। বন্ধ থাকলে সব অফলাইনে চলে, ইন্টারনেটে কিছু যায় না।", "When ON, only speech understanding uses the phone's online service. When OFF, everything stays offline and nothing leaves the phone."),
                        onlineVoice, palette
                    ) { onlineVoice = it; prefs.onlineVoiceRecognitionEnabled = it }

                    Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                        Icon(Icons.Rounded.GraphicEq, null, tint = if (wakeTel.state == WakeState.LISTENING) palette.emerald else palette.primary, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(8.dp))
                        Column(modifier = Modifier.weight(1f)) {
                            Text("Status: ${wakeTel.state.name}", color = palette.textPrimary, fontSize = 12.sp, fontWeight = FontWeight.Bold)
                            LinearProgressIndicator(
                                progress = { wakeTel.liveRms },
                                modifier = Modifier.fillMaxWidth().height(6.dp).clip(RoundedCornerShape(50)),
                                color = palette.emerald,
                                trackColor = palette.glassBorder
                            )
                        }
                    }
                    if (wakeTel.lastHeard.isNotEmpty() || wakeTel.lastReply.isNotEmpty()) {
                        Spacer(Modifier.height(6.dp))
                        Text("Heard: ${wakeTel.lastHeard}", color = palette.primary, fontSize = 11.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        Text("Reply: ${wakeTel.lastReply}", color = palette.textSecondary, fontSize = 11.sp, maxLines = 2, overflow = TextOverflow.Ellipsis)
                    }

                    Spacer(Modifier.height(8.dp))
                    Text(tr(isBn, "মাইক সেন্সিটিভিটি (দূরত্ব/পকেটের জন্য)", "Wake Sensitivity (Table vs Pocket)"), color = palette.primary, fontSize = 12.sp, fontWeight = FontWeight.Bold)
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        listOf(0.68f to tr(isBn, "স্ট্রিক্ট", "Strict"), 0.78f to tr(isBn, "নরমাল", "Balanced"), 0.87f to tr(isBn, "দূর/পকেট", "Distant/Pocket")).forEach { (thr, lbl) ->
                            FilterChip(
                                selected = kotlin.math.abs(matchDist - thr) < 0.03f,
                                onClick = { matchDist = thr; LexoraVoiceWakeService.setMatchThreshold(context, thr) },
                                label = { Text(lbl, fontSize = 11.sp) }
                            )
                        }
                    }

                    OsToggleRow(
                        tr(isBn, "পকেট ডাবল-শেক তারিখ ব্যাকআপ", "Pocket Double-Shake Date Backup"),
                        tr(isBn, "ভারী পকেটে আওয়াজ আটকালে দুবার ঝাঁকালেই আজকের সব তারিখ বলবে", "Double-shake speaks today's dates inside pocket"),
                        pocketShake, palette
                    ) {
                        pocketShake = it
                        LexoraVoiceWakeService.setPocketShakeEnabled(context, it)
                        if (wakeEnabled) LexoraVoiceWakeService.start(context)
                    }

                    HorizontalDivider(color = palette.glassBorder, modifier = Modifier.padding(vertical = 8.dp))
                    Text(
                        tr(isBn, "১-ট্যাপ ভয়েস ট্রেনিং ডেক — ঐচ্ছিক (২.২ সেকেন্ড বলুন)", "1-Tap Voice Training — Optional (Speak for 2.2s)"),
                        color = palette.primary, fontSize = 12.sp, fontWeight = FontWeight.Bold
                    )
                    Text(
                        tr(isBn, "এটা ঐচ্ছিক। কিছু রেকর্ড না করলেও ২৪/৭ ভয়েস ও ক্যালেন্ডার প্রশ্ন কাজ করে। চাইলে Wake Word (যেমন 'Lexora') ও কমান্ড রেকর্ড করলে অ্যাপ আপনার গলায় দ্রুত ও অফলাইনে চিনবে।", "This list is optional. Voice wake and calendar questions work without any recording. If you train the wake word (e.g. 'Lexora') and commands, Lexora recognises your voice faster and offline."),
                        color = palette.textSecondary, fontSize = 11.sp
                    )
                    if (slotCounts.values.any { it > 0 }) {
                        TextButton(onClick = {
                            VoiceSlot.entries.forEach { NativeWakeBridge.clearSlotSamples(context, it) }
                            slotCounts = slotCounts.toMutableMap().apply { VoiceSlot.entries.forEach { put(it, 0) } }
                            Toast.makeText(context, tr(isBn, "সব ট্রেনিং মুছে ফেলা হয়েছে", "All training cleared"), Toast.LENGTH_SHORT).show()
                        }) {
                            Icon(Icons.Rounded.Delete, null, tint = Color(0xFFEF4444), modifier = Modifier.size(15.dp))
                            Spacer(Modifier.width(4.dp))
                            Text(tr(isBn, "সব ট্রেনিং মুছুন", "Clear All Training"), color = Color(0xFFEF4444), fontSize = 11.sp)
                        }
                    }
                    Spacer(Modifier.height(6.dp))

                    VoiceSlot.entries.forEach { slot ->
                        val count = slotCounts[slot] ?: 0
                        val isRec = recordingSlot == slot
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(vertical = 4.dp)
                                .clip(RoundedCornerShape(14.dp))
                                .background(palette.bgDeep.copy(alpha = 0.55f))
                                .border(1.dp, if (count > 0) palette.emerald.copy(alpha = 0.45f) else palette.glassBorder, RoundedCornerShape(14.dp))
                                .padding(horizontal = 10.dp, vertical = 8.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Icon(
                                if (count > 0) Icons.Rounded.CheckCircle else Icons.Rounded.Mic,
                                null,
                                tint = if (count > 0) palette.emerald else palette.textSecondary,
                                modifier = Modifier.size(18.dp)
                            )
                            Spacer(Modifier.width(8.dp))
                            Column(modifier = Modifier.weight(1f)) {
                                Text(if (isBn) slot.bnTitle else slot.enTitle, color = palette.textPrimary, fontSize = 12.sp, fontWeight = FontWeight.Bold)
                                Text(tr(isBn, "স্যাম্পল: $count / 2", "Samples: $count / 2"), color = palette.textSecondary, fontSize = 10.sp, style = TabularTextStyle)
                            }
                            if (count > 0) {
                                IconButton(onClick = {
                                    NativeWakeBridge.clearSlotSamples(context, slot)
                                    slotCounts = slotCounts.toMutableMap().apply { put(slot, 0) }
                                }) { Icon(Icons.Rounded.Delete, null, tint = Color(0xFFEF4444), modifier = Modifier.size(17.dp)) }
                            }
                            FilledTonalButton(
                                enabled = recordingSlot == null,
                                onClick = {
                                    if (ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
                                        micPermLauncher.launch(Manifest.permission.RECORD_AUDIO)
                                        return@FilledTonalButton
                                    }
                                    recordingSlot = slot
                                    val nextIdx = if (count == 0) 0 else 1
                                    scope.launch {
                                        val ok = recordAndSaveSample(context, slot, nextIdx)
                                        recordingSlot = null
                                        slotCounts = slotCounts.toMutableMap().apply {
                                            put(slot, NativeWakeBridge.getSlotSampleCount(context, slot))
                                        }
                                        Toast.makeText(
                                            context,
                                            if (ok) tr(isBn, "ভয়েস স্যাম্পল সেভ হয়েছে!", "Voice sample saved!")
                                            else tr(isBn, "স্পষ্ট শোনা যায়নি, আবার চেষ্টা করুন", "Too quiet, please speak clearly"),
                                            Toast.LENGTH_SHORT
                                        ).show()
                                    }
                                },
                                shape = RoundedCornerShape(50)
                            ) {
                                Text(if (isRec) "..." else tr(isBn, "রেকর্ড", "Train"), fontSize = 11.sp)
                            }
                        }
                    }
                }
            }
        }
    }

    if (showAnchorDialog) {
        var selDay by remember { mutableIntStateOf(todayInfo.arDay) }
        var selMonthIdx by remember { mutableIntStateOf(todayInfo.arMonthIndex) }
        var selLen by remember { mutableIntStateOf(todayInfo.arDaysInMonth.coerceIn(29, 30)) }

        AlertDialog(
            onDismissRequest = { showAnchorDialog = false },
            containerColor = palette.bgDeep,
            title = { Text(tr(isBn, "হিজরি ক্যালেন্ডার অ্যাঙ্কর (ছবি দেখে)", "Set Hijri Calendar Anchor"), color = palette.textPrimary, fontWeight = FontWeight.Bold) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text(
                        tr(isBn, "আপনার ক্যালেন্ডার ছবি অনুযায়ী আজ (${todayInfo.isoDate}) কোন হিজরি তারিখ ও মাসটি ২৯ না ৩০ দিনের তা দিন:", "Set today's exact Hijri date & month length from your paper calendar:"),
                        color = palette.textSecondary, fontSize = 12.sp
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                        OutlinedButton(onClick = { selDay = if (selDay <= 1) 30 else selDay - 1 }, shape = RoundedCornerShape(10.dp)) { Text("-1d") }
                        Text("${selDay}", color = palette.primary, fontWeight = FontWeight.ExtraBold, fontSize = 18.sp, style = TabularTextStyle)
                        OutlinedButton(onClick = { selDay = if (selDay >= 30) 1 else selDay + 1 }, shape = RoundedCornerShape(10.dp)) { Text("+1d") }
                        Spacer(Modifier.width(8.dp))
                        FilterChip(selected = selLen == 29, onClick = { selLen = 29 }, label = { Text("29d") })
                        FilterChip(selected = selLen == 30, onClick = { selLen = 30 }, label = { Text("30d") })
                    }
                    Row(modifier = Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        (1..12).forEach { m ->
                            val lbl = if (isBn) TripleCalendarEngine.hijriMonthsBn[m - 1] else TripleCalendarEngine.hijriMonthsEn[m - 1]
                            FilterChip(selected = selMonthIdx == m, onClick = { selMonthIdx = m }, label = { Text(lbl, fontSize = 11.sp) })
                        }
                    }
                }
            },
            confirmButton = {
                Button(onClick = {
                    val anchor = HijriAnchor(
                        anchorIsoDate = LocalDate.now().toString(),
                        arDay = selDay,
                        arMonthIndex = selMonthIdx,
                        arYear = todayInfo.arYear,
                        monthLengthDays = selLen
                    )
                    TripleCalendarEngine.saveHijriAnchor(context, anchor)
                    savedAnchor = anchor
                    showAnchorDialog = false
                    refreshKey++
                }) { Text(tr(isBn, "লক করুন", "Save Anchor")) }
            },
            dismissButton = { TextButton(onClick = { showAnchorDialog = false }) { Text(tr(isBn, "বাতিল", "Cancel")) } }
        )
    }
}

@Composable
private fun CalendarTile(
    label: String,
    dateStr: String,
    yearStr: String,
    daysBadge: String,
    accent: Color,
    palette: LexoraPalette,
    modifier: Modifier = Modifier
) {
    Column(
        modifier = modifier
            .clip(RoundedCornerShape(16.dp))
            .background(accent.copy(alpha = 0.13f))
            .border(1.dp, accent.copy(alpha = 0.35f), RoundedCornerShape(16.dp))
            .padding(10.dp)
    ) {
        Text(label, color = accent, fontSize = 10.sp, fontWeight = FontWeight.Bold)
        Spacer(Modifier.height(2.dp))
        Text(dateStr, color = palette.textPrimary, fontSize = 13.sp, fontWeight = FontWeight.ExtraBold, maxLines = 2)
        Text(yearStr, color = palette.textSecondary, fontSize = 11.sp, style = TabularTextStyle)
        Spacer(Modifier.height(4.dp))
        Text(
            daysBadge,
            color = accent,
            fontSize = 10.sp,
            fontWeight = FontWeight.Bold,
            style = TabularTextStyle,
            modifier = Modifier
                .clip(RoundedCornerShape(50))
                .background(palette.bgDeep.copy(alpha = 0.65f))
                .padding(horizontal = 7.dp, vertical = 2.dp)
        )
    }
}

@SuppressLint("MissingPermission")
private suspend fun recordAndSaveSample(context: Context, slot: VoiceSlot, sampleIndex: Int): Boolean =
    withContext(Dispatchers.IO) {
        LexoraVoiceWakeService.setTrainingPause(true)
        var recorder: AudioRecord? = null
        try {
            Thread.sleep(120L)
            val sr = 16000
            val totalSamples = (sr * 22) / 10 // 2.2 seconds
            val minBuf = AudioRecord.getMinBufferSize(sr, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
                .coerceAtLeast(sr)

            recorder = runCatching {
                AudioRecord(MediaRecorder.AudioSource.VOICE_RECOGNITION, sr, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT, minBuf)
            }.getOrNull()
            if (recorder == null || recorder.state != AudioRecord.STATE_INITIALIZED) {
                recorder?.release()
                recorder = AudioRecord(MediaRecorder.AudioSource.MIC, sr, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT, minBuf)
            }
            if (recorder.state != AudioRecord.STATE_INITIALIZED) return@withContext false

            val buf = ShortArray(totalSamples)
            recorder.startRecording()
            var offset = 0
            while (offset < totalSamples) {
                val read = recorder.read(buf, offset, minOf(1024, totalSamples - offset))
                if (read <= 0) break
                offset += read
            }
            val actual = if (offset == totalSamples) buf else buf.copyOf(offset)
            val mfcc = NativeWakeBridge.extractMfcc(actual)
            if (mfcc.isEmpty()) return@withContext false
            NativeWakeBridge.saveVoiceSample(context, slot, sampleIndex, mfcc)
        } catch (_: Throwable) {
            false
        } finally {
            runCatching { recorder?.stop() }
            runCatching { recorder?.release() }
            LexoraVoiceWakeService.setTrainingPause(false)
        }
    }
