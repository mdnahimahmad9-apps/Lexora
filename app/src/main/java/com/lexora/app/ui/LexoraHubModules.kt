package com.lexora.app.ui

import android.Manifest
import android.content.ClipData
import android.content.ClipDescription
import android.content.ClipboardManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.PersistableBundle
import android.provider.Settings
import android.speech.tts.TextToSpeech
import android.speech.tts.Voice
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Canvas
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
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.AccountBalanceWallet
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Alarm
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.Bolt
import androidx.compose.material.icons.rounded.Bookmark
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.CleaningServices
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.Edit
import androidx.compose.material.icons.rounded.Link
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material.icons.rounded.Mosque
import androidx.compose.material.icons.rounded.Password
import androidx.compose.material.icons.rounded.Phone
import androidx.compose.material.icons.rounded.PhoneAndroid
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.RecordVoiceOver
import androidx.compose.material.icons.rounded.Sensors
import androidx.compose.material.icons.rounded.Schedule
import androidx.compose.material.icons.rounded.Snooze
import androidx.compose.material.icons.rounded.Star
import androidx.compose.material.icons.rounded.Timer
import androidx.compose.material.icons.rounded.Upload
import androidx.compose.material.icons.rounded.Warning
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
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.lexora.app.data.LexoraDatabase
import com.lexora.app.data.LexoraPrefs
import com.lexora.app.data.LuxuryTheme
import com.lexora.app.data.SpokenReminder
import com.lexora.app.data.VoiceSchedule
import com.lexora.app.engine.LexoraStateHub
import com.lexora.app.engine.AutomationEngine
import com.lexora.app.engine.DeviceBrandEngine
import com.lexora.app.engine.MasterAudioPipeline
import com.lexora.app.engine.NanoAvailability
import com.lexora.app.engine.NanoCognitiveEngine
import com.lexora.app.engine.NativeAudioBridge
import com.lexora.app.engine.SamsungHardwareGuard
import com.lexora.app.engine.SetupAction
import com.lexora.app.engine.nanoAiEnabled
import com.lexora.app.security.LexoraHardwareCrypto
import com.lexora.app.security.IntruderCameraCapture
import com.lexora.app.service.LexoraListenerService
import com.lexora.app.service.ImmortalKeepAliveService
import com.lexora.app.widget.LexoraWidgetProvider
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale

enum class SubPage {
    NONE,
    FINANCE_OTP,
    POMODORO_ROUTINES,
    HARDWARE_SENSOR_LAB,
    TTS_VOICES_BROWSER,
    ANALYTICS_HISTORY,
    THEME_BIOMETRIC,
    CALENDAR_VOICE,
    SMART_DEVICE_CENTER
}

private val clipboardHandler = Handler(Looper.getMainLooper())
private var pendingClipboardWipe: Runnable? = null

fun copyTextSafe(context: Context, label: String, text: String) {
    val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
    cm.setPrimaryClip(ClipData.newPlainText(label, text))
}

fun copySensitiveOtpSafe(context: Context, code: String, autoWipeSec: Int = 60) {
    val appCtx = context.applicationContext
    val cm = appCtx.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
    val clip = ClipData.newPlainText("OTP", code)
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
        clip.description.extras = PersistableBundle().apply {
            putBoolean(ClipDescription.EXTRA_IS_SENSITIVE, true)
        }
    }
    cm.setPrimaryClip(clip)

    pendingClipboardWipe?.let { clipboardHandler.removeCallbacks(it) }
    val wipeTask = Runnable {
        runCatching {
            val current = cm.primaryClip?.getItemAt(0)?.text?.toString()
            if (current == code) {
                cm.clearPrimaryClip()
            }
        }
    }
    pendingClipboardWipe = wipeTask
    clipboardHandler.postDelayed(wipeTask, autoWipeSec.coerceIn(15, 180) * 1000L)
}

@Composable
fun FinanceAndOtpSubScreen(
    prefs: LexoraPrefs,
    palette: LexoraPalette,
    isBn: Boolean,
    onBack: () -> Unit
) {
    val context = LocalContext.current
    val finVm: FinanceVaultViewModel = viewModel()
    val dash by finVm.dashboardState.collectAsStateWithLifecycle()
    val telemetry by LexoraStateHub.telemetry.collectAsStateWithLifecycle()

    var otps by remember { mutableStateOf(prefs.getActiveOtps()) }
    var nowMs by remember { mutableLongStateOf(System.currentTimeMillis()) }
    var otpVaultOn by remember { mutableStateOf(prefs.otpVaultEnabled) }

    val exportCsvLauncher = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("text/csv")) { uri ->
        uri?.let {
            runCatching {
                context.contentResolver.openOutputStream(it)?.use { os ->
                    os.write(prefs.exportFinanceCsv().toByteArray())
                }
                Toast.makeText(context, tr(isBn, "CSV এক্সপোর্ট সেভ হয়েছে", "CSV ledger exported!"), Toast.LENGTH_SHORT).show()
            }
        }
    }

    LaunchedEffect(telemetry.activeOtps, telemetry.spokenCount) {
        otps = prefs.getActiveOtps()
    }

    LaunchedEffect(otps.isNotEmpty()) {
        while (otps.isNotEmpty()) {
            delay(1000L)
            nowMs = System.currentTimeMillis()
            val valid = prefs.getActiveOtps()
            if (valid.size != otps.size) {
                otps = valid
                LexoraStateHub.updateTelemetry { it.copy(activeOtps = valid) }
            }
        }
    }

    Column(modifier = Modifier.fillMaxSize()) {
        OsSubPageHeader(
            title = tr(isBn, "ফিন্যান্স লেজার ও OTP ভল্ট", "Finance Ledger & OTP Vault"),
            subtitle = tr(isBn, "bKash, Nagad, ব্যাংক হিসাব, বাজেট গার্ড ও সিকিউর OTP", "Auto cashflow, spend cap & self-destruct OTPs"),
            palette = palette,
            onBack = onBack
        )

        LazyColumn(
            modifier = Modifier.fillMaxSize().padding(horizontal = 16.dp),
            contentPadding = PaddingValues(top = 6.dp, bottom = 18.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            item {
                OsSectionHeader(tr(isBn, "সিকিউর ১-ট্যাপ OTP ভল্ট", "Secure Quick-Copy OTP Vault"), palette)
                OsBentoCard(palette = palette) {
                    OsToggleRow(
                        tr(isBn, "অটো OTP ক্যাপচার ও ৩-মিনিট ক্লিনার", "Auto-Capture OTP (3-Min Self-Destruct)"),
                        tr(isBn, "কপি করার ${prefs.clipboardOtpAutoWipeSec}s পর ক্লিপবোর্ড অটো মুছবে", "Auto-wipes clipboard ${prefs.clipboardOtpAutoWipeSec}s after copy"),
                        otpVaultOn, palette
                    ) { otpVaultOn = it; prefs.otpVaultEnabled = it }
                    HorizontalDivider(color = palette.glassBorder, modifier = Modifier.padding(vertical = 6.dp))
                    if (otps.isEmpty()) {
                        Text(tr(isBn, "এই মুহূর্তে কোনো সক্রিয় OTP নেই।", "No active OTP codes in vault."), color = palette.textSecondary, fontSize = 12.sp)
                    } else {
                        otps.forEach { otp ->
                            val secsLeft = ((180_000L - (nowMs - otp.time)) / 1000L).coerceAtLeast(0L)
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(vertical = 4.dp)
                                    .clip(RoundedCornerShape(14.dp))
                                    .background(palette.primary.copy(alpha = 0.12f))
                                    .padding(horizontal = 12.dp, vertical = 8.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Icon(Icons.Rounded.Password, null, tint = palette.primary, modifier = Modifier.size(18.dp))
                                Spacer(Modifier.width(8.dp))
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(otp.code, color = palette.textPrimary, fontWeight = FontWeight.ExtraBold, fontSize = 16.sp, style = TabularTextStyle)
                                    Text("${otp.sender} • ${secsLeft}s", color = palette.textSecondary, fontSize = 10.sp, style = TabularTextStyle)
                                }
                                FilledTonalButton(
                                    onClick = {
                                        copySensitiveOtpSafe(context, otp.code, prefs.clipboardOtpAutoWipeSec)
                                        Toast.makeText(
                                            context,
                                            tr(isBn, "OTP কপি হয়েছে (${prefs.clipboardOtpAutoWipeSec}s-এ মুছবে)", "Copied (auto-wipes in ${prefs.clipboardOtpAutoWipeSec}s)"),
                                            Toast.LENGTH_SHORT
                                        ).show()
                                    },
                                    shape = RoundedCornerShape(50)
                                ) {
                                    Icon(Icons.Rounded.ContentCopy, null, modifier = Modifier.size(14.dp))
                                    Spacer(Modifier.width(4.dp))
                                    Text(tr(isBn, "কপি", "Copy"), fontSize = 11.sp)
                                }
                            }
                        }
                        TextButton(onClick = {
                            prefs.clearAllOtps()
                            otps = emptyList()
                            LexoraStateHub.updateTelemetry { it.copy(activeOtps = emptyList()) }
                        }) {
                            Text(tr(isBn, "সব OTP এখনই মুছুন", "Purge OTPs Now"), color = Color(0xFFEF4444), fontSize = 11.sp)
                        }
                    }
                }
            }

            item {
                OsSectionHeader(tr(isBn, "আজকের ক্যাশফ্লো ও বাজেট গার্ড", "Today's Cashflow & Budget Guard"), palette)
                OsBentoCard(palette = palette) {
                    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Column(
                            modifier = Modifier.weight(1f).clip(RoundedCornerShape(16.dp)).background(palette.emerald.copy(alpha = 0.14f)).padding(12.dp)
                        ) {
                            Text(tr(isBn, "আয় (IN)", "Received (IN)"), color = palette.emerald, fontSize = 11.sp, fontWeight = FontWeight.Bold)
                            Text("৳${dash.todayIn.toInt()}", color = palette.textPrimary, fontSize = 20.sp, fontWeight = FontWeight.ExtraBold, style = TabularTextStyle)
                        }
                        Column(
                            modifier = Modifier.weight(1f).clip(RoundedCornerShape(16.dp)).background(Color(0x26FB7185)).padding(12.dp)
                        ) {
                            Text(tr(isBn, "খরচ (OUT)", "Spent (OUT)"), color = Color(0xFFFB7185), fontSize = 11.sp, fontWeight = FontWeight.Bold)
                            Text("৳${dash.todayOut.toInt()}", color = palette.textPrimary, fontSize = 20.sp, fontWeight = FontWeight.ExtraBold, style = TabularTextStyle)
                        }
                        Column(
                            modifier = Modifier.weight(1f).clip(RoundedCornerShape(16.dp)).background(palette.primary.copy(alpha = 0.14f)).padding(12.dp)
                        ) {
                            Text(tr(isBn, "নিট ব্যালেন্স", "Net"), color = palette.primary, fontSize = 11.sp, fontWeight = FontWeight.Bold)
                            Text("৳${dash.todayNet.toInt()}", color = palette.textPrimary, fontSize = 20.sp, fontWeight = FontWeight.ExtraBold, style = TabularTextStyle)
                        }
                    }

                    Spacer(Modifier.height(10.dp))
                    Text(
                        tr(isBn, "দৈনিক খরচের বাজেট সীমা (সীমা ছাড়ালে ভয়েসে সতর্ক করবে)", "Daily Spend Cap (Voice Warning on Exceed)"),
                        color = palette.primary, fontSize = 12.sp, fontWeight = FontWeight.Bold
                    )
                    Row(modifier = Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        listOf(0.0 to "OFF", 500.0 to "৳500", 1000.0 to "৳1,000", 2500.0 to "৳2,500", 5000.0 to "৳5,000").forEach { (limit, lbl) ->
                            FilterChip(
                                selected = dash.dailyBudgetCap == limit,
                                onClick = { finVm.setDailyBudgetCap(limit) },
                                label = { Text(lbl, fontSize = 11.sp) }
                            )
                        }
                    }
                    if (dash.dailyBudgetCap > 0.0) {
                        val ratio = (dash.todayOut / dash.dailyBudgetCap).toFloat().coerceIn(0f, 1f)
                        val exceeded = dash.todayOut > dash.dailyBudgetCap
                        LinearProgressIndicator(
                            progress = { ratio },
                            modifier = Modifier.fillMaxWidth().height(8.dp).clip(RoundedCornerShape(50)),
                            color = if (exceeded) Color(0xFFEF4444) else palette.emerald,
                            trackColor = palette.glassBorder
                        )
                        Spacer(Modifier.height(4.dp))
                        Text(
                            if (exceeded) tr(isBn, "সতর্কতা: আজকের বাজেট সীমা অতিক্রম করেছে!", "Budget Exceeded: ৳${dash.todayOut.toInt()} / ৳${dash.dailyBudgetCap.toInt()}")
                            else tr(isBn, "বাজেট ব্যবহৃত: ৳${dash.todayOut.toInt()} / ৳${dash.dailyBudgetCap.toInt()}", "Spent: ৳${dash.todayOut.toInt()} / ৳${dash.dailyBudgetCap.toInt()}"),
                            color = if (exceeded) Color(0xFFFCA5A5) else palette.textSecondary,
                            fontSize = 11.sp,
                            style = TabularTextStyle
                        )
                    }

                    if (dash.providerTotals.isNotEmpty()) {
                        Spacer(Modifier.height(10.dp))
                        Text(tr(isBn, "প্রোভাইডার ব্রেকডাউন", "Provider Volume"), color = palette.primary, fontSize = 12.sp, fontWeight = FontWeight.Bold)
                        val maxAmt = dash.providerTotals.maxOf { it.second }.toInt().coerceAtLeast(1)
                        dash.providerTotals.take(5).forEach { (prov, amt) ->
                            AnalyticsProgressBar(prov, amt.toInt(), maxAmt, palette)
                        }
                    }
                }
            }

            item {
                OsSectionHeader(tr(isBn, "লেনদেন ইতিহাস (${dash.transactions.size})", "Transaction Ledger (${dash.transactions.size})"), palette)
                OsBentoCard(palette = palette) {
                    if (dash.transactions.isEmpty()) {
                        Text(
                            tr(isBn, "bKash, Nagad, Rocket, ব্যাংক বা DESCO/WASA বিলের মেসেজ এলেই অটো এখানে যুক্ত হবে।", "Transactions from bKash, Nagad, Rocket, Banks & Utility bills auto-log here."),
                            color = palette.textSecondary, fontSize = 12.sp
                        )
                    } else {
                        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                            OutlinedButton(
                                onClick = { exportCsvLauncher.launch("Lexora_Finance_Ledger.csv") },
                                shape = RoundedCornerShape(50)
                            ) {
                                Icon(Icons.Rounded.Download, null, modifier = Modifier.size(14.dp))
                                Spacer(Modifier.width(4.dp))
                                Text("CSV", fontSize = 11.sp)
                            }
                            TextButton(onClick = { finVm.clearLedger() }) {
                                Text(tr(isBn, "লেজার মুছুন", "Clear Ledger"), color = Color(0xFFEF4444), fontSize = 11.sp)
                            }
                        }
                        val fmt = SimpleDateFormat("dd MMM, hh:mm a", Locale.getDefault())
                        dash.transactions.take(30).forEach { tx ->
                            val isIn = tx.type == "IN"
                            Row(
                                modifier = Modifier.fillMaxWidth().padding(vertical = 6.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Icon(Icons.Rounded.AccountBalanceWallet, null, tint = if (isIn) palette.emerald else Color(0xFFFB7185), modifier = Modifier.size(18.dp))
                                Spacer(Modifier.width(10.dp))
                                Column(modifier = Modifier.weight(1f)) {
                                    Text("${tx.provider} • ${tx.type}", color = palette.textPrimary, fontWeight = FontWeight.Bold, fontSize = 13.sp)
                                    Text("${tx.rawTitle} • ${fmt.format(Date(tx.time))}", color = palette.textSecondary, fontSize = 10.sp)
                                }
                                Text(
                                    "${if (isIn) "+" else "-"}৳${tx.amount.toInt()}",
                                    color = if (isIn) palette.emerald else Color(0xFFFB7185),
                                    fontWeight = FontWeight.ExtraBold, fontSize = 14.sp, style = TabularTextStyle
                                )
                            }
                            HorizontalDivider(color = palette.glassBorder)
                        }
                    }
                }
            }
        }
    }
}

@Composable
fun PomodoroRoutinesSubScreen(
    prefs: LexoraPrefs,
    palette: LexoraPalette,
    isBn: Boolean,
    onBack: () -> Unit
) {
    val context = LocalContext.current
    var pomoActive by remember { mutableStateOf(prefs.pomodoroActive) }
    var pomoIsBreak by remember { mutableStateOf(prefs.pomodoroIsBreak) }
    var pomoFocusMins by remember { mutableIntStateOf(prefs.pomodoroFocusMins) }
    var pomoBreakMins by remember { mutableIntStateOf(prefs.pomodoroBreakMins) }
    var pomoRemainingMs by remember { mutableLongStateOf((prefs.pomodoroEndMs - System.currentTimeMillis()).coerceAtLeast(0L)) }
    var pomoCompleted by remember { mutableIntStateOf(prefs.pomodoroCompletedCount) }

    var schedulesEnabled by remember { mutableStateOf(prefs.voiceSchedulesEnabled) }
    var missedAfterSchedule by remember { mutableStateOf(prefs.announceMissedAfterSchedule) }
    var schedules by remember { mutableStateOf(prefs.getVoiceSchedules()) }
    var missedItems by remember { mutableStateOf(prefs.getMissedScheduleList()) }
    var editingSchedule by remember { mutableStateOf<VoiceSchedule?>(null) }
    var isNewScheduleDialog by remember { mutableStateOf(false) }

    var reminders by remember { mutableStateOf(prefs.getSpokenReminders()) }
    var showAddReminder by remember { mutableStateOf(false) }

    var hourlyClock by remember { mutableStateOf(prefs.hourlyTimeChime) }
    var halfHourlyClock by remember { mutableStateOf(prefs.halfHourlyChime) }
    var wellnessRem by remember { mutableStateOf(prefs.wellnessReminderEnabled) }
    var clockStartHr by remember { mutableIntStateOf(prefs.hourlyChimeStartHour) }
    var clockEndHr by remember { mutableIntStateOf(prefs.hourlyChimeEndHour) }
    var dailyBrief by remember { mutableStateOf(prefs.dailyBriefingEnabled) }
    var eveningBrief by remember { mutableStateOf(prefs.eveningBriefingEnabled) }
    var headsetDigest by remember { mutableStateOf(prefs.headphonePlugDigestEnabled) }

    LaunchedEffect(pomoActive) {
        while (pomoActive) {
            pomoActive = prefs.pomodoroActive
            pomoIsBreak = prefs.pomodoroIsBreak
            pomoCompleted = prefs.pomodoroCompletedCount
            pomoRemainingMs = (prefs.pomodoroEndMs - System.currentTimeMillis()).coerceAtLeast(0L)
            delay(1000L)
        }
    }

    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) {
        missedItems = prefs.getMissedScheduleList()
    }

    fun persistSchedules(next: List<VoiceSchedule>) {
        schedules = next
        prefs.saveVoiceSchedules(next)
        ImmortalKeepAliveService.refreshNotification(context)
        LexoraWidgetProvider.refreshAll(context)
    }

    Column(modifier = Modifier.fillMaxSize()) {
        OsSubPageHeader(
            title = tr(isBn, "পোমোডোরো, নামাজ ও অটো-রুটিন", "Pomodoro, Prayer & Routines"),
            subtitle = tr(isBn, "ফোকাস টাইমার, ৫ ওয়াক্ত নামাজ, রিমাইন্ডার ও স্পিকিং ক্লক", "Focus Voice Coach, 5-Prayer Mute, Spoken Reminders"),
            palette = palette,
            onBack = onBack
        )

        LazyColumn(
            modifier = Modifier.fillMaxSize().padding(horizontal = 16.dp),
            contentPadding = PaddingValues(top = 6.dp, bottom = 18.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            item {
                OsSectionHeader(tr(isBn, "Pomodoro ফোকাস ভয়েস টাইমার", "Pomodoro Focus Voice Timer"), palette)
                OsBentoCard(palette = palette) {
                    val totalMs = ((if (pomoIsBreak) pomoBreakMins else pomoFocusMins) * 60_000L).coerceAtLeast(1L)
                    val progress = if (pomoActive) (pomoRemainingMs.toFloat() / totalMs).coerceIn(0f, 1f) else 1f
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Box(modifier = Modifier.size(88.dp), contentAlignment = Alignment.Center) {
                            Canvas(modifier = Modifier.fillMaxSize()) {
                                drawArc(
                                    color = palette.glassBorder,
                                    startAngle = -90f,
                                    sweepAngle = 360f,
                                    useCenter = false,
                                    style = Stroke(width = 7.dp.toPx(), cap = StrokeCap.Round)
                                )
                                drawArc(
                                    color = if (pomoIsBreak) palette.emerald else palette.primary,
                                    startAngle = -90f,
                                    sweepAngle = 360f * progress,
                                    useCenter = false,
                                    style = Stroke(width = 7.dp.toPx(), cap = StrokeCap.Round)
                                )
                            }
                            Text(
                                if (pomoActive) AutomationEngine.formatRemainingMs(pomoRemainingMs) else "${pomoFocusMins}:00",
                                color = palette.textPrimary, fontWeight = FontWeight.ExtraBold, fontSize = 15.sp, style = TabularTextStyle
                            )
                        }
                        Spacer(Modifier.width(14.dp))
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                when {
                                    !pomoActive -> tr(isBn, "ফোকাস প্রস্তুত", "Ready to Focus")
                                    pomoIsBreak -> tr(isBn, "বিরতি চলছে (Break)", "Break Active")
                                    else -> tr(isBn, "ডিপ ফোকাস চলছে", "Deep Focus Active")
                                },
                                color = palette.textPrimary, fontWeight = FontWeight.Bold, fontSize = 15.sp
                            )
                            Text(
                                tr(isBn, "সম্পন্ন সেশন (Streak): $pomoCompleted", "Completed Sessions: $pomoCompleted"),
                                color = palette.emerald, fontSize = 12.sp, fontWeight = FontWeight.SemiBold, style = TabularTextStyle
                            )
                            Spacer(Modifier.height(8.dp))
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                Button(
                                    onClick = {
                                        if (pomoActive) {
                                            AutomationEngine.stopPomodoro(prefs, context)
                                            pomoActive = false
                                        } else {
                                            AutomationEngine.startPomodoro(prefs, pomoFocusMins, pomoBreakMins, false, context)
                                            pomoActive = true
                                            pomoRemainingMs = pomoFocusMins * 60_000L
                                        }
                                        ImmortalKeepAliveService.refreshNotification(context)
                                    },
                                    colors = ButtonDefaults.buttonColors(
                                        containerColor = if (pomoActive) Color(0xFFEF4444) else palette.primary,
                                        contentColor = Color.White
                                    ),
                                    shape = RoundedCornerShape(12.dp)
                                ) {
                                    Text(if (pomoActive) tr(isBn, "থামান", "Stop") else tr(isBn, "শুরু করুন", "Start"), fontSize = 12.sp, fontWeight = FontWeight.Bold)
                                }
                            }
                        }
                    }
                    Spacer(Modifier.height(8.dp))
                    Row(modifier = Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        listOf(15 to 3, 25 to 5, 50 to 10).forEach { (f, b) ->
                            FilterChip(
                                selected = pomoFocusMins == f && pomoBreakMins == b,
                                onClick = {
                                    pomoFocusMins = f; pomoBreakMins = b
                                    prefs.pomodoroFocusMins = f; prefs.pomodoroBreakMins = b
                                },
                                label = { Text("${f}m / ${b}m", fontSize = 11.sp) }
                            )
                        }
                    }
                }
            }

            item {
                OsSectionHeader(tr(isBn, "২৪/৭ শিডিউল ও ৫ ওয়াক্ত নামাজ", "24/7 Voice Schedules & 5 Prayers"), palette)
                OsBentoCard(palette = palette) {
                    OsToggleRow(
                        tr(isBn, "ভয়েস শিডিউল ইঞ্জিন চালু", "Enable Voice Schedules"),
                        tr(isBn, "অ্যাপ ২৪/৭ চলবে, শুধু শিডিউলে ভয়েস চুপ থাকবে", "24/7 running with scheduled voice mute"),
                        schedulesEnabled, palette
                    ) {
                        schedulesEnabled = it; prefs.voiceSchedulesEnabled = it
                        ImmortalKeepAliveService.refreshNotification(context); LexoraWidgetProvider.refreshAll(context)
                    }
                    OsToggleRow(
                        tr(isBn, "শিডিউল শেষে মিসড সামারি বলো", "Speak Missed Summary After Schedule"),
                        tr(isBn, "কয়টি নোটিফিকেশন এসেছিল তা জানিয়ে দেবে", "Announces missed alert count"),
                        missedAfterSchedule, palette
                    ) { missedAfterSchedule = it; prefs.announceMissedAfterSchedule = it }

                    Spacer(Modifier.height(6.dp))
                    Row(modifier = Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        FilledTonalButton(
                            onClick = {
                                schedules = AutomationEngine.generateFiveDailyPrayers(prefs, isBn)
                                Toast.makeText(context, tr(isBn, "৫ ওয়াক্ত নামাজের শিডিউল যোগ হয়েছে!", "5 Daily Prayer windows added!"), Toast.LENGTH_SHORT).show()
                            },
                            shape = RoundedCornerShape(50)
                        ) {
                            Icon(Icons.Rounded.Mosque, null, modifier = Modifier.size(16.dp))
                            Spacer(Modifier.width(4.dp))
                            Text(tr(isBn, "১-ট্যাপ ৫ ওয়াক্ত নামাজ", "1-Tap 5 Prayers"), fontSize = 11.sp)
                        }
                        FilledTonalButton(
                            onClick = {
                                isNewScheduleDialog = true
                                editingSchedule = VoiceSchedule(label = tr(isBn, "কাস্টম শিডিউল", "Custom Mute"), startHour = 13, startMinute = 0, endHour = 14, endMinute = 0)
                            },
                            shape = RoundedCornerShape(50)
                        ) {
                            Icon(Icons.Rounded.Add, null, modifier = Modifier.size(16.dp))
                            Spacer(Modifier.width(4.dp))
                            Text(tr(isBn, "নতুন শিডিউল", "New Schedule"), fontSize = 11.sp)
                        }
                    }

                    Spacer(Modifier.height(8.dp))
                    schedules.forEach { sched ->
                        val activeNow = schedulesEnabled && sched.enabled && prefs.isTimeInSchedule(sched)
                        val timeRange = "${LexoraPrefs.formatTime12h(sched.startHour, sched.startMinute)} → ${LexoraPrefs.formatTime12h(sched.endHour, sched.endMinute)}"
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(vertical = 4.dp)
                                .clip(RoundedCornerShape(14.dp))
                                .background(if (activeNow) Color(0x26F59E0B) else palette.bgDeep.copy(alpha = 0.55f))
                                .border(1.dp, if (activeNow) Color(0xFFF59E0B) else palette.glassBorder, RoundedCornerShape(14.dp))
                                .clickable { isNewScheduleDialog = false; editingSchedule = sched }
                                .padding(10.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(sched.label, color = palette.textPrimary, fontWeight = FontWeight.Bold, fontSize = 13.sp)
                                Text(timeRange, color = palette.primary, fontSize = 11.sp, style = TabularTextStyle)
                            }
                            IconButton(onClick = { isNewScheduleDialog = false; editingSchedule = sched }) {
                                Icon(Icons.Rounded.Edit, null, tint = palette.primary, modifier = Modifier.size(17.dp))
                            }
                            IconButton(onClick = { persistSchedules(schedules.filterNot { it.id == sched.id }) }) {
                                Icon(Icons.Rounded.Delete, null, tint = Color(0xFFEF4444), modifier = Modifier.size(17.dp))
                            }
                            Switch(
                                checked = sched.enabled,
                                onCheckedChange = { on -> persistSchedules(schedules.map { if (it.id == sched.id) it.copy(enabled = on) else it }) },
                                colors = SwitchDefaults.colors(checkedThumbColor = Color.White, checkedTrackColor = palette.primary)
                            )
                        }
                    }

                    if (missedItems.isNotEmpty()) {
                        Spacer(Modifier.height(6.dp))
                        Text(tr(isBn, "শিডিউলে মিস হওয়া তালিকা (${missedItems.size}):", "Missed During Schedule (${missedItems.size}):"), color = Color(0xFFFBBF24), fontSize = 11.sp, fontWeight = FontWeight.Bold)
                        missedItems.take(5).forEach { m ->
                            Text("• $m", color = palette.textSecondary, fontSize = 11.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
                    }
                }
            }

            item {
                OsSectionHeader(tr(isBn, "কাস্টম স্পোকেন ভয়েস রিমাইন্ডার", "Custom Spoken Reminders"), palette)
                OsBentoCard(palette = palette) {
                    Button(
                        onClick = { showAddReminder = true },
                        colors = ButtonDefaults.buttonColors(containerColor = palette.primary, contentColor = palette.bgDeep),
                        shape = RoundedCornerShape(12.dp),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Icon(Icons.Rounded.Alarm, null, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(6.dp))
                        Text(tr(isBn, "+ নতুন ভয়েস রিমাইন্ডার যোগ করুন", "+ Add Spoken Reminder"), fontWeight = FontWeight.Bold, fontSize = 12.sp)
                    }
                    Spacer(Modifier.height(8.dp))
                    if (reminders.isEmpty()) {
                        Text(tr(isBn, "যেমন: প্রতিদিন রাত ১০টায় 'ওষুধ খাওয়ার সময়' ভয়েসে মনে করিয়ে দেবে।", "E.g., speaks 'Take medicine' daily at your set time."), color = palette.textSecondary, fontSize = 12.sp)
                    } else {
                        reminders.forEach { rem ->
                            Row(modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(rem.label, color = palette.textPrimary, fontWeight = FontWeight.Bold, fontSize = 13.sp)
                                    Text(LexoraPrefs.formatTime12h(rem.hour, rem.minute), color = palette.primary, fontSize = 11.sp, style = TabularTextStyle)
                                }
                                IconButton(onClick = {
                                    val next = reminders.filterNot { it.id == rem.id }
                                    reminders = next; prefs.saveSpokenReminders(next)
                                    AutomationEngine.scheduleNextSpokenReminder(context, prefs)
                                }) { Icon(Icons.Rounded.Delete, null, tint = Color(0xFFEF4444), modifier = Modifier.size(17.dp)) }
                                Switch(
                                    checked = rem.enabled,
                                    onCheckedChange = { on ->
                                        val next = reminders.map { if (it.id == rem.id) it.copy(enabled = on) else it }
                                        reminders = next; prefs.saveSpokenReminders(next)
                                        AutomationEngine.scheduleNextSpokenReminder(context, prefs)
                                    },
                                    colors = SwitchDefaults.colors(checkedThumbColor = Color.White, checkedTrackColor = palette.primary)
                                )
                            }
                        }
                    }
                }
            }

            item {
                OsSectionHeader(tr(isBn, "স্পিকিং ক্লক ও ডেইলি ব্রিফিং", "Speaking Clock & Briefings"), palette)
                OsBentoCard(palette = palette) {
                    OsToggleRow(tr(isBn, "প্রতি ঘণ্টায় সময় বলা", "Hourly Speaking Clock"), tr(isBn, "$clockStartHr:00 থেকে $clockEndHr:00 পর্যন্ত প্রতি ঘণ্টায় বলবে", "Speaks time hourly inside waking hours"), hourlyClock, palette) {
                        hourlyClock = it; prefs.hourlyTimeChime = it
                        AutomationEngine.scheduleExactHourlyCheck(context, prefs)
                    }
                    OsToggleRow(tr(isBn, "প্রতি ৩০ মিনিটে হাফ-আওয়ারলি ক্লক", "Half-Hourly (:30) Clock"), tr(isBn, "প্রতি আধা ঘণ্টা পরপর সময় জানাবে", "Speaks at :30 marks"), halfHourlyClock, palette) {
                        halfHourlyClock = it; prefs.halfHourlyChime = it
                        AutomationEngine.scheduleExactHourlyCheck(context, prefs)
                    }
                    OsToggleRow(tr(isBn, "আওয়ারলি ওয়াটার/স্ট্রেচ রিমাইন্ডার", "Hourly Water & Stretch Nudge"), tr(isBn, "পানি পান ও স্ট্রেচ করার জেন্টল রিমাইন্ডার", "Wellness reminder on hourly chime"), wellnessRem, palette) {
                        wellnessRem = it; prefs.wellnessReminderEnabled = it
                    }
                    Text(tr(isBn, "ক্লক অ্যাক্টিভ শুরু: ${LexoraPrefs.formatTime12h(clockStartHr, 0)}", "Clock Window Start: ${LexoraPrefs.formatTime12h(clockStartHr, 0)}"), color = palette.textPrimary, fontSize = 12.sp)
                    OmegaSlider(clockStartHr.toFloat(), { clockStartHr = it.toInt(); prefs.hourlyChimeStartHour = clockStartHr }, 0f..12f, palette)
                    Text(tr(isBn, "ক্লক অ্যাক্টিভ শেষ: ${LexoraPrefs.formatTime12h(clockEndHr, 0)}", "Clock Window End: ${LexoraPrefs.formatTime12h(clockEndHr, 0)}"), color = palette.textPrimary, fontSize = 12.sp)
                    OmegaSlider(clockEndHr.toFloat(), { clockEndHr = it.toInt(); prefs.hourlyChimeEndHour = clockEndHr }, 13f..23f, palette)

                    HorizontalDivider(color = palette.glassBorder, modifier = Modifier.padding(vertical = 4.dp))
                    OsToggleRow(tr(isBn, "সকালের ডেইলি ব্রিফিং (Morning)", "Morning Daily Briefing"), tr(isBn, "সময়, ব্যাটারি, মিসড ও ফিন্যান্স রিপোর্ট বলবে", "Speaks time, battery, missed & finance"), dailyBrief, palette) {
                        dailyBrief = it; prefs.dailyBriefingEnabled = it
                    }
                    OsToggleRow(tr(isBn, "ইভনিং নাইট র‍্যাপ-আপ (রাত ৯টা)", "Evening Wrap-Up Briefing (9 PM)"), tr(isBn, "রাত ৯টায় সারাদিনের অ্যানালিটিক্স ও ফিন্যান্স বলবে", "Speaks daily totals & cashflow at 9 PM"), eveningBrief, palette) {
                        eveningBrief = it; prefs.eveningBriefingEnabled = it
                    }
                    OsToggleRow(tr(isBn, "হেডফোন লাগালেই মিসড ডাইজেস্ট", "Headset Plug-In Missed Digest"), tr(isBn, "ইয়ারবাড লাগালে মিস হওয়া মেসেজ অটো বলবে", "Auto-reads missed alerts on headset connect"), headsetDigest, palette) {
                        headsetDigest = it; prefs.headphonePlugDigestEnabled = it
                    }
                }
            }
        }
    }

    editingSchedule?.let { target ->
        VoiceScheduleEditorDialog(
            initial = target,
            palette = palette,
            isBn = isBn,
            onDismiss = { editingSchedule = null },
            onSave = { saved ->
                val next = if (isNewScheduleDialog) schedules + saved else schedules.map { if (it.id == saved.id) saved else it }
                persistSchedules(next)
                editingSchedule = null
            }
        )
    }

    if (showAddReminder) {
        var rLabel by remember { mutableStateOf("") }
        var rHr by remember { mutableIntStateOf(9) }
        var rMin by remember { mutableIntStateOf(0) }
        AlertDialog(
            onDismissRequest = { showAddReminder = false },
            containerColor = palette.bgDeep,
            title = { Text(tr(isBn, "নতুন ভয়েস রিমাইন্ডার", "New Spoken Reminder"), color = palette.textPrimary, fontWeight = FontWeight.Bold) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    OutlinedTextField(
                        value = rLabel, onValueChange = { rLabel = it },
                        label = { Text(tr(isBn, "কী বলবে? (যেমন: Take Medicine)", "Message to Speak")) },
                        singleLine = true, modifier = Modifier.fillMaxWidth()
                    )
                    TimeStepperRow(tr(isBn, "সময়:", "Time:"), rHr, rMin, palette) { h, m -> rHr = h; rMin = m }
                }
            },
            confirmButton = {
                Button(onClick = {
                    val next = reminders + SpokenReminder(label = rLabel.trim().ifBlank { "Daily Reminder" }, hour = rHr, minute = rMin)
                    reminders = next
                    prefs.saveSpokenReminders(next)
                    AutomationEngine.scheduleNextSpokenReminder(context, prefs)
                    showAddReminder = false
                }) { Text(tr(isBn, "সেভ", "Save")) }
            },
            dismissButton = { TextButton(onClick = { showAddReminder = false }) { Text(tr(isBn, "বাতিল", "Cancel")) } }
        )
    }
}

@Composable
private fun ThermalSparklineCanvas(history: List<Triple<Long, Int, Int>>, palette: LexoraPalette) {
    val chronological = remember(history) { history.reversed() }
    if (chronological.size < 2) return
    val minTemp = (chronological.minOf { it.second } - 2).coerceAtMost(24)
    val maxTemp = (chronological.maxOf { it.second } + 2).coerceAtLeast(minTemp + 8)

    Canvas(
        modifier = Modifier
            .fillMaxWidth()
            .height(64.dp)
            .clip(RoundedCornerShape(14.dp))
            .background(palette.bgDeep.copy(alpha = 0.65f))
            .border(1.dp, palette.glassBorder, RoundedCornerShape(14.dp))
            .padding(horizontal = 10.dp, vertical = 10.dp)
    ) {
        val w = size.width
        val h = size.height
        val count = chronological.size
        val stepX = w / (count - 1).coerceAtLeast(1)
        val path = Path()
        chronological.forEachIndexed { idx, (_, temp, _) ->
            val normY = ((temp - minTemp).toFloat() / (maxTemp - minTemp).coerceAtLeast(1)).coerceIn(0f, 1f)
            val x = idx * stepX
            val y = h * (1f - normY)
            if (idx == 0) path.moveTo(x, y) else path.lineTo(x, y)
        }
        drawPath(
            path = path,
            brush = Brush.horizontalGradient(listOf(palette.emerald, palette.primary, Color(0xFFF59E0B))),
            style = Stroke(width = 2.6.dp.toPx(), cap = StrokeCap.Round)
        )
        chronological.forEachIndexed { idx, (_, temp, _) ->
            val normY = ((temp - minTemp).toFloat() / (maxTemp - minTemp).coerceAtLeast(1)).coerceIn(0f, 1f)
            val x = idx * stepX
            val y = h * (1f - normY)
            drawCircle(
                color = if (temp >= 41) Color(0xFFEF4444) else palette.primary,
                radius = 3.dp.toPx(),
                center = Offset(x, y)
            )
        }
    }
}

@Composable
fun HardwareSensorLabSubScreen(
    prefs: LexoraPrefs,
    palette: LexoraPalette,
    isBn: Boolean,
    onBack: () -> Unit
) {
    val context = LocalContext.current
    val telemetry by LexoraStateHub.telemetry.collectAsStateWithLifecycle()
    val powerTel by SamsungHardwareGuard.powerTelemetry.collectAsStateWithLifecycle()
    var report by remember { mutableStateOf("") }
    var reliability by remember { mutableStateOf(AutomationEngine.computeReliabilityScore(context, prefs)) }
    val thermalHist = remember { prefs.getThermalHistory() }
    val posture = remember { LexoraHardwareCrypto.inspectSecurityPosture(context) }

    val permLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        reliability = AutomationEngine.computeReliabilityScore(context, prefs)
        Toast.makeText(context, tr(isBn, "পারমিশন আপডেট হয়েছে", "Permissions updated"), Toast.LENGTH_SHORT).show()
    }

    LaunchedEffect(Unit) {
        SamsungHardwareGuard.samplePowerTelemetry(context)
    }

    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) {
        reliability = AutomationEngine.computeReliabilityScore(context, prefs)
        SamsungHardwareGuard.samplePowerTelemetry(context)
    }

    DisposableEffect(Unit) {
        LexoraListenerService.setSensorLabActive(true)
        onDispose { LexoraListenerService.setSensorLabActive(false) }
    }

    val shakeRecent = (System.currentTimeMillis() - telemetry.shakeDetectedAtMs) < 1500L

    Column(modifier = Modifier.fillMaxSize()) {
        OsSubPageHeader(
            title = tr(isBn, "হার্ডওয়্যার, সেন্সর ল্যাব ও অপটিমাইজ", "Hardware, Sensor Lab & Diagnostics"),
            subtitle = tr(isBn, "রিলায়েবিলিটি স্কোর, লাইভ সেন্সর টেস্ট ও OS রেডিনেস", "Reliability Score, Live Sensor Lab & OS Setup"),
            palette = palette,
            onBack = onBack
        )

        LazyColumn(
            modifier = Modifier.fillMaxSize().padding(horizontal = 16.dp),
            contentPadding = PaddingValues(top = 6.dp, bottom = 18.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            item {
                SecurityShieldBadgeBar(
                    strongBoxActive = posture.isStrongBoxSupported,
                    flagSecureActive = prefs.secureScreenShieldEnabled,
                    palette = palette,
                    isBn = isBn
                )
            }

            item {
                OsSectionHeader(tr(isBn, "ব্যাকগ্রাউন্ড ও স্ক্রিন-অফ রিলায়েবিলিটি স্কোর", "Screen-Off & OS Reliability Score"), palette)
                OsBentoCard(palette = palette) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text("${reliability.scorePct}%", color = if (reliability.scorePct >= 85) palette.emerald else Color(0xFFF59E0B), fontSize = 34.sp, fontWeight = FontWeight.ExtraBold, style = TabularTextStyle)
                        Spacer(Modifier.width(14.dp))
                        Column(modifier = Modifier.weight(1f)) {
                            Text("Standby Bucket: ${reliability.standbyBucketLabel}", color = palette.primary, fontWeight = FontWeight.Bold, fontSize = 13.sp)
                            Text("Oboe C++ Gapless: ${if (NativeAudioBridge.isNativeAvailable) "Active" else "Fallback"} • DB: ${if (LexoraDatabase.isSqlCipherActive) "SQLCipher" else "Standard"}", color = palette.emerald, fontSize = 11.sp, fontWeight = FontWeight.SemiBold)
                            Text("TTS: ${telemetry.ttsEnginePkg} • Cert: ${posture.signingCertSha256}", color = palette.textSecondary, fontSize = 10.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
                    }
                    Spacer(Modifier.height(10.dp))
                    Button(
                        onClick = {
                            AutomationEngine.scheduleScreenOffSelfTest(context, 5)
                            Toast.makeText(context, tr(isBn, "এখনই ফোন লক করুন! ৫ সেকেন্ড পর বন্ধ স্ক্রিনে কথা বলবে।", "Lock phone now! Self-test fires in 5 seconds."), Toast.LENGTH_LONG).show()
                        },
                        colors = ButtonDefaults.buttonColors(containerColor = palette.primary, contentColor = palette.bgDeep),
                        shape = RoundedCornerShape(14.dp),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Icon(Icons.Rounded.Timer, null, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(6.dp))
                        Text(tr(isBn, "৫-সেকেন্ড Screen-Off সেলফ-টেস্ট চালান", "Run 5s Screen-Off Self-Test"), fontWeight = FontWeight.Bold, fontSize = 12.sp)
                    }
                    Spacer(Modifier.height(10.dp))
                    CheckRow(tr(isBn, "১. নোটিফিকেশন অ্যাক্সেস", "1. Notification Access"), reliability.notifGranted, palette) {
                        context.startActivity(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS))
                    }
                    CheckRow(tr(isBn, "২. ব্যাটারি: No Restrictions", "2. Battery Unrestricted"), reliability.batteryUnrestricted, palette) {
                        runCatching { context.startActivity(Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, Uri.parse("package:${context.packageName}"))) }
                    }
                    CheckRow(tr(isBn, "৩. Exact Alarm (24/7)", "3. Exact Alarm (24/7)"), reliability.exactAlarmAllowed, palette) {
                        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                            runCatching { context.startActivity(Intent(Settings.ACTION_REQUEST_SCHEDULE_EXACT_ALARM, Uri.parse("package:${context.packageName}"))) }
                        }
                    }
                    CheckRow(tr(isBn, "৪. কলার নাম ও কল পারমিশন", "4. Caller ID & Phone State"), ContextCompat.checkSelfPermission(context, Manifest.permission.READ_PHONE_STATE) == PackageManager.PERMISSION_GRANTED, palette) {
                        val perms = mutableListOf(Manifest.permission.READ_PHONE_STATE, Manifest.permission.READ_CONTACTS)
                        if (Build.VERSION.SDK_INT >= 33) perms.add(Manifest.permission.POST_NOTIFICATIONS)
                        permLauncher.launch(perms.toTypedArray())
                    }
                    Spacer(Modifier.height(6.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                        OutlinedButton(onClick = { openOemAutostartSettings(context) }, modifier = Modifier.weight(1f), shape = RoundedCornerShape(12.dp)) {
                            Text("Autostart", fontSize = 11.sp, color = palette.textPrimary)
                        }
                        OutlinedButton(onClick = { openImmortalChannelSettings(context) }, modifier = Modifier.weight(1f), shape = RoundedCornerShape(12.dp)) {
                            Text(tr(isBn, "আইকন লুকান", "Hide Icon"), fontSize = 11.sp, color = palette.textPrimary)
                        }
                        OutlinedButton(onClick = {
                            runCatching { context.startActivity(Intent("com.android.settings.TTS_SETTINGS")) }
                                .onFailure { context.startActivity(Intent(Settings.ACTION_SETTINGS)) }
                        }, modifier = Modifier.weight(1f), shape = RoundedCornerShape(12.dp)) {
                            Text("TTS", fontSize = 11.sp, color = palette.textPrimary)
                        }
                    }
                }
            }

            item {
                OsSectionHeader(tr(isBn, "লাইভ সেন্সর ও চার্জিং ওয়াট ল্যাব", "Live Sensor & Power Telemetry Lab"), palette)
                OsBentoCard(palette = palette) {
                    Text(tr(isBn, "ফোন নাড়ুন, উল্টো রাখুন বা প্রক্সিমিটি সেন্সরে হাত দিন:", "Shake, flip face-down, or cover proximity sensor:"), color = palette.textSecondary, fontSize = 11.sp)
                    Spacer(Modifier.height(8.dp))
                    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        SensorBadge("G-Force: ${"%.1f".format(telemetry.lastGForce)}", shakeRecent, palette, Modifier.weight(1f))
                        SensorBadge("Face-Down", telemetry.isFaceDown, palette, Modifier.weight(1f))
                        SensorBadge("Pocket", telemetry.isInPocket, palette, Modifier.weight(1f))
                    }
                    Spacer(Modifier.height(10.dp))
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(14.dp))
                            .background(palette.bgDeep.copy(alpha = 0.6f))
                            .border(1.dp, palette.glassBorder, RoundedCornerShape(14.dp))
                            .padding(10.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Icon(Icons.Rounded.Bolt, null, tint = palette.emerald, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(8.dp))
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                "${if (isBn) powerTel.chargingTierBn else powerTel.chargingTierEn} • ${"%.1f".format(powerTel.watts)}W",
                                color = palette.textPrimary, fontWeight = FontWeight.Bold, fontSize = 12.sp, style = TabularTextStyle
                            )
                            Text(
                                "${powerTel.currentMa}mA @ ${powerTel.voltageMv}mV • Loose Cable: ${powerTel.looseCableEvents} • Loose Audio: ${powerTel.looseAudioEvents}",
                                color = palette.textSecondary, fontSize = 10.sp, style = TabularTextStyle
                            )
                        }
                    }
                }
            }

            if (thermalHist.isNotEmpty()) {
                item {
                    OsSectionHeader(tr(isBn, "ব্যাটারি থার্মাল স্পার্কলাইন ট্রেন্ড", "Battery Thermal Sparkline"), palette)
                    OsBentoCard(palette = palette) {
                        ThermalSparklineCanvas(thermalHist, palette)
                        Spacer(Modifier.height(8.dp))
                        val fmt = SimpleDateFormat("hh:mm a", Locale.getDefault())
                        thermalHist.take(6).forEach { (t, temp, bat) ->
                            Row(modifier = Modifier.fillMaxWidth().padding(vertical = 3.dp), horizontalArrangement = Arrangement.SpaceBetween) {
                                Text(fmt.format(Date(t)), color = palette.textSecondary, fontSize = 11.sp, style = TabularTextStyle)
                                Text("$bat% • ${temp}°C", color = if (temp >= 41) Color(0xFFF59E0B) else palette.emerald, fontWeight = FontWeight.Bold, fontSize = 12.sp, style = TabularTextStyle)
                            }
                        }
                    }
                }
            }

            item {
                OsSectionHeader(tr(isBn, "ডায়াগনস্টিক রিপোর্ট ও ক্যাশ ক্লিনার", "Diagnostics & Storage Cleaner"), palette)
                OsBentoCard(palette = palette) {
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                        OutlinedButton(
                            onClick = {
                                report = AutomationEngine.buildFullDiagnosticReport(context, prefs)
                                copyTextSafe(context, "LexoraDiagnostic", report)
                                Toast.makeText(context, tr(isBn, "রিপোর্ট কপি হয়েছে!", "Diagnostic copied!"), Toast.LENGTH_SHORT).show()
                            },
                            modifier = Modifier.weight(1f), shape = RoundedCornerShape(12.dp)
                        ) {
                            Icon(Icons.Rounded.ContentCopy, null, modifier = Modifier.size(15.dp))
                            Spacer(Modifier.width(4.dp))
                            Text(tr(isBn, "রিপোর্ট কপি", "Copy Report"), fontSize = 11.sp)
                        }
                        OutlinedButton(
                            onClick = {
                                val kb = AutomationEngine.clearTempAudioCache(context)
                                MasterAudioPipeline.clearClipCache(context)
                                Toast.makeText(context, tr(isBn, "${kb}KB ডিস্ক ও RAM/PCM ক্যাশ পরিষ্কার হয়েছে", "Cleared ${kb}KB + RAM/PCM clip cache"), Toast.LENGTH_SHORT).show()
                            },
                            modifier = Modifier.weight(1f), shape = RoundedCornerShape(12.dp)
                        ) {
                            Icon(Icons.Rounded.CleaningServices, null, modifier = Modifier.size(15.dp))
                            Spacer(Modifier.width(4.dp))
                            Text(tr(isBn, "ক্যাশ ক্লিন", "Clean Cache"), fontSize = 11.sp)
                        }
                    }
                    Spacer(Modifier.height(6.dp))
                    OutlinedButton(
                        onClick = {
                            MasterAudioPipeline.flushQueue()
                            Toast.makeText(context, tr(isBn, "স্পিচ কিউ খালি করা হয়েছে", "Speech queue flushed"), Toast.LENGTH_SHORT).show()
                        },
                        modifier = Modifier.fillMaxWidth(), shape = RoundedCornerShape(12.dp)
                    ) {
                        Text(tr(isBn, "অ্যাক্টিভ কিউ ফ্লাশ করুন (${MasterAudioPipeline.pendingQueueCount()})", "Flush Pending Queue (${MasterAudioPipeline.pendingQueueCount()})"), fontSize = 11.sp, color = palette.textPrimary)
                    }
                }
            }
        }
    }
}

@Composable
private fun SensorBadge(label: String, active: Boolean, palette: LexoraPalette, modifier: Modifier = Modifier) {
    Row(
        modifier = modifier
            .clip(RoundedCornerShape(14.dp))
            .background(if (active) palette.emerald.copy(alpha = 0.22f) else palette.bgDeep.copy(alpha = 0.6f))
            .border(1.dp, if (active) palette.emerald else palette.glassBorder, RoundedCornerShape(14.dp))
            .padding(vertical = 10.dp, horizontal = 8.dp),
        horizontalArrangement = Arrangement.Center,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Icon(Icons.Rounded.Sensors, null, tint = if (active) palette.emerald else palette.textSecondary, modifier = Modifier.size(14.dp))
        Spacer(Modifier.width(4.dp))
        Text(label, color = palette.textPrimary, fontSize = 11.sp, fontWeight = FontWeight.Bold, style = TabularTextStyle, maxLines = 1)
    }
}

@Composable
private fun CheckRow(title: String, ok: Boolean, palette: LexoraPalette, onFix: () -> Unit) {
    Row(modifier = Modifier.fillMaxWidth().padding(vertical = 3.dp), verticalAlignment = Alignment.CenterVertically) {
        Icon(if (ok) Icons.Rounded.CheckCircle else Icons.Rounded.Warning, null, tint = if (ok) palette.emerald else Color(0xFFF59E0B), modifier = Modifier.size(18.dp))
        Spacer(Modifier.width(8.dp))
        Text(title, color = palette.textPrimary, fontSize = 13.sp, modifier = Modifier.weight(1f))
        TextButton(onClick = onFix) {
            Text(if (ok) "OK" else "Fix", color = palette.primary, fontWeight = FontWeight.Bold, fontSize = 12.sp)
        }
    }
}

@Composable
fun TtsVoicesBrowserSubScreen(
    prefs: LexoraPrefs,
    palette: LexoraPalette,
    isBn: Boolean,
    tts: TextToSpeech?,
    onBack: () -> Unit
) {
    val context = LocalContext.current
    val voices = remember {
        val list = LexoraListenerService.getInstalledTtsVoices()
        if (list.isNotEmpty()) list else runCatching { tts?.voices?.toList().orEmpty() }.getOrDefault(emptyList())
    }.filter { it.locale.language == "bn" || it.locale.language == "en" || it.locale.language == "ar" }
        .sortedBy { "${it.locale.language}_${it.name}" }

    var pickedNames by remember { mutableStateOf(prefs.getTtsVoiceNames()) }
    var usePicked by remember { mutableStateOf(prefs.useSystemDefaultVoice) }
    var useInternal by remember { mutableStateOf(prefs.useInternalNeuralVoice) }

    Column(modifier = Modifier.fillMaxSize()) {
        OsSubPageHeader(
            title = tr(isBn, "ডিভাইস TTS ভয়েস ব্রাউজার", "Device TTS Voices Browser"),
            subtitle = tr(isBn, "ইনস্টল থাকা সব বাংলা ও ইংরেজি কণ্ঠস্বর টেস্ট ও নির্বাচন", "Inspect & select exact installed system voices"),
            palette = palette,
            onBack = onBack
        )

        LazyColumn(
            modifier = Modifier.fillMaxSize().padding(horizontal = 16.dp),
            contentPadding = PaddingValues(top = 6.dp, bottom = 18.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            item {
                OsBentoCard(palette = palette) {
                    OsToggleRow(
                        tr(isBn, "আমার বাছাই করা ভয়েস ব্যবহার করুন (সর্বোচ্চ ৩টি)", "Use My Picked Voices (up to 3)"),
                        tr(isBn, "বন্ধ করলে ফোনের নিজের ডিফল্ট ভয়েসই সব ভাষায় চলবে", "OFF: phone's own default voice is used for every language"),
                        usePicked, palette
                    ) {
                        usePicked = it
                        prefs.useSystemDefaultVoice = it
                        MasterAudioPipeline.clearClipCache(context)
                    }

                    OsToggleRow(
                        tr(isBn, "বাংলায় অ্যাপের নিজের অফলাইন ভয়েস", "App Internal Offline Voice (Bangla)"),
                        tr(isBn, "চালু করলে শুধু বাংলা লেখা অ্যাপের নিজের ভয়েসে পড়বে, বাকি সব ফোনের TTS-এ", "ON: only Bangla text uses the app voice; everything else uses phone TTS"),
                        useInternal, palette
                    ) {
                        useInternal = it
                        prefs.useInternalNeuralVoice = it
                        MasterAudioPipeline.clearClipCache(context)
                    }

                    Spacer(Modifier.height(10.dp))
                    Text(
                        tr(isBn, "নিচের লিস্ট থেকে যেকোনো ৩টি ভয়েস সিলেক্ট করুন", "Pick any 3 voices from the list below"),
                        color = palette.primary, fontSize = 12.sp, fontWeight = FontWeight.Bold
                    )
                    Text(
                        tr(isBn, "ছেলে বা মেয়ে, যেটা চান সেটাই সিলেক্ট করুন। বাংলা লেখা বাংলায়, আরবি লেখা আরবিতে, ইংরেজি লেখা ইংরেজিতে পড়বে — যে ভাষার জন্য যে ভয়েস সিলেক্ট করবেন সেটাই বলবে।", "Male or female, pick whatever you want. Bangla text speaks in Bangla, Arabic in Arabic, English in English — each language uses the voice you picked for it."),
                        color = palette.textSecondary, fontSize = 11.sp
                    )
                    Spacer(Modifier.height(6.dp))
                    Row(modifier = Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        if (pickedNames.isEmpty()) {
                            Text(
                                tr(isBn, "কোনো ভয়েস সিলেক্ট করা নেই — ফোনের ডিফল্ট ভয়েস চলছে", "No voice picked — phone default voice is active"),
                                color = palette.textSecondary, fontSize = 10.sp, fontWeight = FontWeight.Bold
                            )
                        }
                        pickedNames.forEach { name ->
                            FilterChip(
                                selected = true,
                                onClick = {
                                    val next = pickedNames.filter { it != name }
                                    pickedNames = next
                                    prefs.setTtsVoiceNames(next)
                                    MasterAudioPipeline.clearClipCache(context)
                                },
                                label = { Text(name, fontSize = 10.sp, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis) }
                            )
                        }
                    }
                    Text(
                        tr(isBn, "বাছাই করা ভয়েস: ${if (pickedNames.isEmpty()) "ফোনের ডিফল্ট" else pickedNames.size.toString() + "/3"}", "Picked voices: ${if (pickedNames.isEmpty()) "phone default" else pickedNames.size.toString() + "/3"}"),
                        color = palette.emerald, fontSize = 10.sp, fontWeight = FontWeight.Bold
                    )
                }
            }

            if (voices.isEmpty()) {
                item {
                    OsBentoCard(palette = palette) {
                        Text(tr(isBn, "TTS ভয়েস লোড হচ্ছে বা সিস্টেমে কোনো ভয়েস পাওয়া যায়নি।", "No Bangla/English voices reported yet. Open System TTS."), color = palette.textSecondary, fontSize = 12.sp)
                    }
                }
            } else {
                items(voices, key = { it.name }) { v: Voice ->
                    val chosen = pickedNames.contains(v.name)
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(18.dp))
                            .background(if (chosen) palette.primary.copy(alpha = 0.2f) else palette.glassSurface)
                            .border(1.dp, if (chosen) palette.primary else palette.glassBorder, RoundedCornerShape(18.dp))
                            .clickable {
                                val already = pickedNames.contains(v.name)
                                val next = when {
                                    already -> pickedNames.filter { it != v.name }
                                    pickedNames.size < 3 -> pickedNames + v.name
                                    else -> {
                                        Toast.makeText(context, tr(isBn, "সর্বোচ্চ ৩টি ভয়েস সিলেক্ট করা যাবে", "You can pick up to 3 voices"), Toast.LENGTH_SHORT).show()
                                        pickedNames
                                    }
                                }
                                pickedNames = next
                                prefs.setTtsVoiceNames(next)
                                prefs.useSystemDefaultVoice = true
                                usePicked = true
                                MasterAudioPipeline.clearClipCache(context)
                                runCatching { tts?.voice = v }
                                MasterAudioPipeline.speak(
                                    context = context,
                                    tts = tts,
                                    text = when (v.locale.language) {
                                        "bn" -> "ভয়েস টেস্ট সফল হয়েছে।"
                                        "ar" -> "تم تفعيل الصوت بنجاح."
                                        else -> "Lexora voice selection active."
                                    },
                                    prefs = prefs,
                                    effectiveLocaleTag = v.locale.toLanguageTag()
                                )
                            }
                            .padding(12.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Icon(Icons.Rounded.RecordVoiceOver, null, tint = if (chosen) palette.primary else palette.textSecondary, modifier = Modifier.size(20.dp))
                        Spacer(Modifier.width(10.dp))
                        Column(modifier = Modifier.weight(1f)) {
                            Text(v.name, color = palette.textPrimary, fontWeight = FontWeight.Bold, fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            Text(
                                "${v.locale.displayName} • ${if (v.isNetworkConnectionRequired) "Online" else "Offline"} • Latency ${v.latency}",
                                color = palette.textSecondary, fontSize = 10.sp
                            )
                        }
                        if (chosen) Icon(Icons.Rounded.CheckCircle, null, tint = palette.emerald, modifier = Modifier.size(18.dp))
                    }
                }
            }
        }
    }
}

@Composable
fun AnalyticsHistorySubScreen(
    prefs: LexoraPrefs,
    palette: LexoraPalette,
    isBn: Boolean,
    onBack: () -> Unit
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val histVm: HistorySearchViewModel = viewModel()
    val logSearch by histVm.searchQuery.collectAsStateWithLifecycle()
    val selectedCat by histVm.selectedCategory.collectAsStateWithLifecycle()
    val logs by histVm.allLogs.collectAsStateWithLifecycle()
    val vmFilteredLogs by histVm.filteredLogs.collectAsStateWithLifecycle()

    var bookmarks by remember { mutableStateOf(prefs.getPinnedBookmarks()) }
    var meetingLinks by remember { mutableStateOf(prefs.getSavedMeetingLinks()) }
    var semanticResults by remember { mutableStateOf<List<LexoraPrefs.LogEntry>?>(null) }
    var isSemanticBusy by remember { mutableStateOf(false) }
    var nanoReady by remember { mutableStateOf(false) }

    val topStats = remember(logs) { prefs.getTopAppStats() }
    val catStats = remember(logs) { prefs.getCategoryStats() }
    val hourlyPeaks = remember(logs) { prefs.getHourlyPeaks() }

    LaunchedEffect(Unit) {
        nanoReady = prefs.nanoAiEnabled && NanoCognitiveEngine.checkAvailability() == NanoAvailability.READY
    }

    val displayedLogs = remember(selectedCat, vmFilteredLogs, semanticResults) {
        val sem = semanticResults
        if (sem != null) {
            sem.filter { selectedCat == "ALL" || it.categoryTag == selectedCat }.take(40)
        } else {
            vmFilteredLogs
        }
    }

    var showExportDialog by remember { mutableStateOf(false) }
    var exportPassword by remember { mutableStateOf("") }
    var pendingExportPass by remember { mutableStateOf("") }
    var pendingEncryptedImportRaw by remember { mutableStateOf<String?>(null) }
    var importPassword by remember { mutableStateOf("") }

    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) {
        bookmarks = prefs.getPinnedBookmarks()
        meetingLinks = prefs.getSavedMeetingLinks()
    }

    val exportJsonLauncher = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/json")) { uri ->
        uri?.let {
            val payload = prefs.exportEncryptedConfig(pendingExportPass)
            context.contentResolver.openOutputStream(it)?.use { os -> os.write(payload.toByteArray()) }
            Toast.makeText(context, tr(isBn, "ব্যাকআপ সেভ হয়েছে", "Backup saved"), Toast.LENGTH_SHORT).show()
        }
    }
    val exportEncLauncher = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/octet-stream")) { uri ->
        uri?.let {
            val payload = prefs.exportEncryptedConfig(pendingExportPass)
            context.contentResolver.openOutputStream(it)?.use { os -> os.write(payload.toByteArray()) }
            Toast.makeText(context, tr(isBn, "এনক্রিপ্টেড .lexora ব্যাকআপ সেভ হয়েছে!", "Encrypted .lexora backup saved!"), Toast.LENGTH_SHORT).show()
        }
    }
    val importAnyLauncher = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        uri?.let {
            val txt = context.contentResolver.openInputStream(it)?.bufferedReader()?.readText() ?: ""
            if (LexoraHardwareCrypto.isEncryptedBackupPayload(txt)) {
                importPassword = ""
                pendingEncryptedImportRaw = txt
            } else {
                val ok = prefs.importConfigJson(txt)
                MasterAudioPipeline.clearClipCache(context)
                Toast.makeText(context, if (ok) tr(isBn, "রিস্টোর সম্পন্ন!", "Restored!") else "Invalid file", Toast.LENGTH_SHORT).show()
            }
        }
    }
    val exportTxtLauncher = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("text/plain")) { uri ->
        uri?.let {
            context.contentResolver.openOutputStream(it)?.use { os -> os.write(prefs.exportPlainTextReport().toByteArray()) }
            Toast.makeText(context, tr(isBn, "রিপোর্ট (.txt) সেভ হয়েছে", "TXT Report saved"), Toast.LENGTH_SHORT).show()
        }
    }

    Column(modifier = Modifier.fillMaxSize()) {
        OsSubPageHeader(
            title = tr(isBn, "অ্যানালিটিক্স, বুকমার্ক ও হিস্ট্রি", "Analytics, Bookmarks & History"),
            subtitle = tr(isBn, "SQLCipher FTS4 সার্চ, স্ক্যাম ফিল্টার ও এনক্রিপ্টেড ব্যাকআপ", "SQLCipher FTS4 Search, Scam Logs & Encrypted Backup"),
            palette = palette,
            onBack = onBack
        )

        LazyColumn(
            modifier = Modifier.fillMaxSize().padding(horizontal = 16.dp),
            contentPadding = PaddingValues(top = 6.dp, bottom = 18.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            item {
                OsSectionHeader(tr(isBn, "২৪-ঘণ্টার পিক আওয়ার হিটম্যাপ", "24-Hour Peak Notification Heatmap"), palette)
                OsBentoCard(palette = palette) {
                    PeakHourHeatmapChart(hourlyPeaks, palette)
                    if (catStats.isNotEmpty()) {
                        Spacer(Modifier.height(10.dp))
                        Text(tr(isBn, "ক্যাটাগরি ব্রেকডাউন", "Category Breakdown"), color = palette.primary, fontSize = 12.sp, fontWeight = FontWeight.Bold)
                        val maxC = catStats.maxOf { it.second }.coerceAtLeast(1)
                        catStats.forEach { (cat, cnt) -> AnalyticsProgressBar(cat, cnt, maxC, palette) }
                    }
                    if (topStats.isNotEmpty()) {
                        Spacer(Modifier.height(10.dp))
                        Text(tr(isBn, "শীর্ষ অ্যাপ (বেশি বিরক্তিকর অ্যাপ দ্রুত মিউট)", "Top Noisiest Apps"), color = palette.secondary, fontSize = 12.sp, fontWeight = FontWeight.Bold)
                        val maxA = topStats.maxOf { it.second }.coerceAtLeast(1)
                        topStats.forEach { (app, cnt) -> AnalyticsProgressBar(app, cnt, maxA, palette) }
                    }
                }
            }

            if (meetingLinks.isNotEmpty()) {
                item {
                    OsSectionHeader(tr(isBn, "মিটিং লিংক কুইক-জয়েন ভল্ট", "Meeting Quick-Join Vault"), palette)
                    OsBentoCard(palette = palette) {
                        meetingLinks.take(6).forEach { m ->
                            Row(modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                                Icon(Icons.Rounded.Link, null, tint = palette.primary, modifier = Modifier.size(16.dp))
                                Spacer(Modifier.width(8.dp))
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(m.app, color = palette.textPrimary, fontWeight = FontWeight.Bold, fontSize = 12.sp)
                                    Text(m.url, color = palette.textSecondary, fontSize = 10.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                }
                                TextButton(onClick = {
                                    runCatching { context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(m.url))) }
                                }) { Text(tr(isBn, "জয়েন", "Join"), fontSize = 11.sp, fontWeight = FontWeight.Bold) }
                            }
                        }
                    }
                }
            }

            if (bookmarks.isNotEmpty()) {
                item {
                    OsSectionHeader(tr(isBn, "পিন করা বুকমার্ক (${bookmarks.size})", "Starred Bookmarks (${bookmarks.size})"), palette)
                    OsBentoCard(palette = palette) {
                        bookmarks.take(8).forEach { b ->
                            Row(modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                                Icon(Icons.Rounded.Star, null, tint = Color(0xFFFBBF24), modifier = Modifier.size(16.dp))
                                Spacer(Modifier.width(8.dp))
                                Column(modifier = Modifier.weight(1f)) {
                                    Text("${b.app} • ${b.title}", color = palette.textPrimary, fontWeight = FontWeight.Bold, fontSize = 12.sp, maxLines = 1)
                                    Text(b.spoken, color = palette.textSecondary, fontSize = 11.sp, maxLines = 2, overflow = TextOverflow.Ellipsis)
                                }
                                IconButton(onClick = {
                                    prefs.unpinLogEntry(b.time)
                                    bookmarks = prefs.getPinnedBookmarks()
                                }) { Icon(Icons.Rounded.Delete, null, tint = Color(0xFFEF4444), modifier = Modifier.size(16.dp)) }
                            }
                        }
                    }
                }
            }

            item {
                OsSectionHeader(tr(isBn, "এনক্রিপ্টেড ব্যাকআপ ও স্মার্ট লগ সার্চ", "Encrypted Backup & Smart Log Search"), palette)
                OsBentoCard(palette = palette) {
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                        OutlinedButton(onClick = { exportPassword = ""; showExportDialog = true }, modifier = Modifier.weight(1f), shape = RoundedCornerShape(12.dp)) {
                            Icon(Icons.Rounded.Upload, null, modifier = Modifier.size(15.dp)); Spacer(Modifier.width(4.dp)); Text(tr(isBn, "ব্যাকআপ", "Backup"), fontSize = 11.sp)
                        }
                        OutlinedButton(onClick = { importAnyLauncher.launch(arrayOf("*/*")) }, modifier = Modifier.weight(1f), shape = RoundedCornerShape(12.dp)) {
                            Icon(Icons.Rounded.Download, null, modifier = Modifier.size(15.dp)); Spacer(Modifier.width(4.dp)); Text(tr(isBn, "রিস্টোর", "Restore"), fontSize = 11.sp)
                        }
                        OutlinedButton(onClick = { exportTxtLauncher.launch("Lexora_Report.txt") }, modifier = Modifier.weight(1f), shape = RoundedCornerShape(12.dp)) {
                            Text("TXT", fontSize = 11.sp)
                        }
                    }
                    Spacer(Modifier.height(10.dp))
                    OutlinedTextField(
                        value = logSearch,
                        onValueChange = {
                            histVm.updateSearchQuery(it)
                            semanticResults = null
                        },
                        label = { Text(tr(isBn, "সার্চ করুন (FTS4 বা Nano AI)...", "Search (FTS4 or Semantic AI)...")) },
                        trailingIcon = {
                            if (logSearch.isNotBlank()) {
                                FilledTonalButton(
                                    onClick = {
                                        isSemanticBusy = true
                                        scope.launch {
                                            semanticResults = NanoCognitiveEngine.semanticSearchLogs(logSearch, prefs, logs)
                                            isSemanticBusy = false
                                        }
                                    },
                                    shape = RoundedCornerShape(50),
                                    modifier = Modifier.padding(end = 6.dp)
                                ) {
                                    Icon(Icons.Rounded.AutoAwesome, null, modifier = Modifier.size(14.dp))
                                    Spacer(Modifier.width(4.dp))
                                    Text(if (isSemanticBusy) "..." else if (nanoReady) "AI" else "Deep", fontSize = 10.sp)
                                }
                            }
                        },
                        modifier = Modifier.fillMaxWidth(),
                        singleLine = true,
                        shape = RoundedCornerShape(12.dp)
                    )
                    Spacer(Modifier.height(8.dp))
                    Row(modifier = Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        listOf("ALL", "SCAM_RISK", "FINANCE", "VIP", "OTP_AUTH", "DELIVERY_RIDE", "MEETING", "SECURITY").forEach { cat ->
                            FilterChip(
                                selected = selectedCat == cat,
                                onClick = { histVm.updateCategory(cat) },
                                label = { Text(cat, fontSize = 10.sp) }
                            )
                        }
                    }
                    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            if (semanticResults != null) tr(isBn, "AI ফলাফল (${displayedLogs.size})", "AI Results (${displayedLogs.size})")
                            else tr(isBn, "ফলাফল (${displayedLogs.size})", "Records (${displayedLogs.size})"),
                            color = palette.primary, fontWeight = FontWeight.Bold, fontSize = 13.sp
                        )
                        TextButton(onClick = {
                            histVm.clearAllLogs()
                            semanticResults = null
                            LexoraStateHub.updateTelemetry { it.copy(spokenCount = prefs.getTotalSpokenCount()) }
                        }) {
                            Text(tr(isBn, "সব মুছুন", "Wipe All"), color = Color(0xFFEF4444), fontSize = 12.sp)
                        }
                    }

                    val fmt = SimpleDateFormat("hh:mm a", Locale.getDefault())
                    displayedLogs.forEach { entry ->
                        val isScam = entry.categoryTag == "SCAM_RISK"
                        Column(
                            modifier = Modifier
                                .padding(vertical = 6.dp)
                                .then(
                                    if (isScam) {
                                        Modifier
                                            .fillMaxWidth()
                                            .clip(RoundedCornerShape(12.dp))
                                            .background(Color(0x22EF4444))
                                            .padding(8.dp)
                                    } else {
                                        Modifier.fillMaxWidth()
                                    }
                                )
                        ) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Text(
                                    "${entry.app} • ${fmt.format(Date(entry.time))} • ${entry.categoryTag} P${entry.priorityScore}",
                                    color = if (isScam) Color(0xFFFCA5A5) else palette.primary,
                                    fontSize = 11.sp,
                                    fontWeight = FontWeight.Bold,
                                    style = TabularTextStyle,
                                    modifier = Modifier.weight(1f)
                                )
                                IconButton(
                                    onClick = {
                                        prefs.lastSpokenText = entry.spoken
                                        prefs.lastSpokenBangla = entry.spoken.any { it in '\u0980'..'\u09FF' }
                                        prefs.lastSpokenCategory = entry.categoryTag
                                        LexoraListenerService.replayLastSpoken(context)
                                    },
                                    modifier = Modifier.size(28.dp)
                                ) { Icon(Icons.Rounded.PlayArrow, null, tint = palette.primary, modifier = Modifier.size(17.dp)) }
                                IconButton(
                                    onClick = {
                                        prefs.pinLogEntry(entry)
                                        bookmarks = prefs.getPinnedBookmarks()
                                        Toast.makeText(context, tr(isBn, "বুকমার্কে সেভ হয়েছে", "Starred!"), Toast.LENGTH_SHORT).show()
                                    },
                                    modifier = Modifier.size(28.dp)
                                ) { Icon(Icons.Rounded.Bookmark, null, tint = Color(0xFFFBBF24), modifier = Modifier.size(16.dp)) }
                                IconButton(
                                    onClick = {
                                        AutomationEngine.scheduleSnoozeVoiceReminder(context, entry.app, entry.spoken, 15)
                                        Toast.makeText(context, tr(isBn, "১৫ মিনিট পর আবার মনে করিয়ে দেবে", "Voice reminder set for 15m"), Toast.LENGTH_SHORT).show()
                                    },
                                    modifier = Modifier.size(28.dp)
                                ) { Icon(Icons.Rounded.Snooze, null, tint = palette.secondary, modifier = Modifier.size(16.dp)) }
                                if (entry.extractedPhone.isNotEmpty()) {
                                    IconButton(
                                        onClick = { runCatching { context.startActivity(Intent(Intent.ACTION_DIAL, Uri.parse("tel:${entry.extractedPhone}"))) } },
                                        modifier = Modifier.size(28.dp)
                                    ) { Icon(Icons.Rounded.Phone, null, tint = palette.emerald, modifier = Modifier.size(16.dp)) }
                                }
                                if (entry.extractedUrl.isNotEmpty() && !isScam) {
                                    IconButton(
                                        onClick = {
                                            copyTextSafe(context, "URL", entry.extractedUrl)
                                            Toast.makeText(context, tr(isBn, "লিংক কপি হয়েছে", "URL Copied"), Toast.LENGTH_SHORT).show()
                                        },
                                        modifier = Modifier.size(28.dp)
                                    ) { Icon(Icons.Rounded.ContentCopy, null, tint = palette.tertiary, modifier = Modifier.size(16.dp)) }
                                }
                            }
                            Text(entry.spoken, color = palette.textSecondary, fontSize = 12.sp, maxLines = 3, overflow = TextOverflow.Ellipsis)
                        }
                        HorizontalDivider(color = palette.glassBorder)
                    }
                }
            }
        }
    }

    if (showExportDialog) {
        AlertDialog(
            onDismissRequest = { showExportDialog = false },
            containerColor = palette.bgDeep,
            title = { Text(tr(isBn, "ব্যাকআপ পাসওয়ার্ড (ঐচ্ছিক)", "Backup Encryption Password"), color = palette.textPrimary, fontWeight = FontWeight.Bold) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        tr(isBn, "পাসওয়ার্ড দিলে ১২০k PBKDF2 AES-256-GCM (.lexora) ফাইল তৈরি হবে; খালি রাখলে সাধারণ JSON হবে।", "Enter password for 120k-PBKDF2 AES-256-GCM (.lexora) backup, or leave blank for plain JSON."),
                        color = palette.textSecondary, fontSize = 12.sp
                    )
                    OutlinedTextField(
                        value = exportPassword,
                        onValueChange = { exportPassword = it },
                        label = { Text(tr(isBn, "পাসওয়ার্ড", "Password (Optional)")) },
                        leadingIcon = { Icon(Icons.Rounded.Lock, null, tint = palette.primary) },
                        visualTransformation = PasswordVisualTransformation(),
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                }
            },
            confirmButton = {
                Button(onClick = {
                    val pass = exportPassword.trim()
                    pendingExportPass = pass
                    showExportDialog = false
                    if (pass.isEmpty()) {
                        exportJsonLauncher.launch("Lexora_Apex_Backup.json")
                    } else {
                        exportEncLauncher.launch("Lexora_Apex_Backup.lexora")
                    }
                }) { Text(tr(isBn, "সেভ করুন", "Export")) }
            },
            dismissButton = { TextButton(onClick = { showExportDialog = false }) { Text(tr(isBn, "বাতিল", "Cancel")) } }
        )
    }

    pendingEncryptedImportRaw?.let { rawPayload ->
        AlertDialog(
            onDismissRequest = { pendingEncryptedImportRaw = null },
            containerColor = palette.bgDeep,
            title = { Text(tr(isBn, "এনক্রিপ্টেড ব্যাকআপ খুলুন", "Unlock .lexora Backup"), color = palette.textPrimary, fontWeight = FontWeight.Bold) },
            text = {
                OutlinedTextField(
                    value = importPassword,
                    onValueChange = { importPassword = it },
                    label = { Text(tr(isBn, "ব্যাকআপ পাসওয়ার্ড দিন", "Enter Backup Password")) },
                    leadingIcon = { Icon(Icons.Rounded.Lock, null, tint = palette.primary) },
                    visualTransformation = PasswordVisualTransformation(),
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
            },
            confirmButton = {
                Button(onClick = {
                    val ok = prefs.importEncryptedConfig(rawPayload, importPassword.trim())
                    if (ok) {
                        pendingEncryptedImportRaw = null
                        MasterAudioPipeline.clearClipCache(context)
                        Toast.makeText(context, tr(isBn, "এনক্রিপ্টেড ব্যাকআপ রিস্টোর হয়েছে!", "Encrypted backup restored!"), Toast.LENGTH_SHORT).show()
                    } else {
                        Toast.makeText(context, tr(isBn, "ভুল পাসওয়ার্ড!", "Wrong password!"), Toast.LENGTH_SHORT).show()
                    }
                }) { Text(tr(isBn, "রিস্টোর", "Unlock & Restore")) }
            },
            dismissButton = { TextButton(onClick = { pendingEncryptedImportRaw = null }) { Text(tr(isBn, "বাতিল", "Cancel")) } }
        )
    }
}

@Composable
fun ThemeAndBiometricSubScreen(
    prefs: LexoraPrefs,
    palette: LexoraPalette,
    currentTheme: LuxuryTheme,
    oledBlack: Boolean,
    onThemeChange: (LuxuryTheme) -> Unit,
    onOledChange: (Boolean) -> Unit,
    isBn: Boolean,
    onBack: () -> Unit
) {
    val context = LocalContext.current
    var bioLock by remember { mutableStateOf(prefs.biometricLockEnabled) }
    var relockSec by remember { mutableIntStateOf(prefs.biometricRelockTimeoutSec) }
    var screenShield by remember { mutableStateOf(prefs.secureScreenShieldEnabled) }
    var otpWipeSec by remember { mutableIntStateOf(prefs.clipboardOtpAutoWipeSec) }
    var stealthMode by remember { mutableStateOf(prefs.stealthDisguiseMode) }
    var retentionDays by remember { mutableIntStateOf(prefs.logRetentionDays) }
    var showForensicWipeDialog by remember { mutableStateOf(false) }

    Column(modifier = Modifier.fillMaxSize()) {
        OsSubPageHeader(
            title = tr(isBn, "OS থিম, OLED ও বায়োমেট্রিক লক", "OS Themes, OLED & Biometric Lock"),
            subtitle = tr(isBn, "Monet থিম, স্ক্রিন প্রাইভেসি শিল্ড ও ফরেনসিক ওয়াইপ", "Monet Themes, FLAG_SECURE Shield & Forensic Wipe"),
            palette = palette,
            onBack = onBack
        )

        LazyColumn(
            modifier = Modifier.fillMaxSize().padding(horizontal = 16.dp),
            contentPadding = PaddingValues(top = 6.dp, bottom = 18.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            item {
                OsSectionHeader(tr(isBn, "৭টি OS থিম ও ডিসপ্লে", "7 OS Themes & OLED Mode"), palette)
                OsBentoCard(palette = palette) {
                    Row(modifier = Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        LuxuryTheme.entries.forEach { th ->
                            val label = if (th == LuxuryTheme.FOLLOW_SYSTEM) tr(isBn, "ফোন ওয়ালপেপার রঙ", "Phone Wallpaper Colors") else th.name.replace("_", " ")
                            FilterChip(selected = currentTheme == th, onClick = { onThemeChange(th) }, label = { Text(label, fontSize = 11.sp) })
                        }
                    }
                    OsToggleRow(
                        tr(isBn, "OLED Pure-Black ব্যাটারি সেভার (#000000)", "OLED Pure-Black Mode (#000000)"),
                        tr(isBn, "AMOLED স্ক্রিনে ব্যাকগ্রাউন্ড পুরো কালো রেখে চার্জ বাঁচাবে", "True black canvas for zero OLED power draw"),
                        oledBlack, palette
                    ) { onOledChange(it) }
                }
            }

            item {
                OsSectionHeader(tr(isBn, "বায়োমেট্রিক ও জিরো-লিক প্রাইভেসি", "Biometric TEE & Zero-Leak Privacy"), palette)
                OsBentoCard(palette = palette) {
                    OsToggleRow(
                        tr(isBn, "হার্ডওয়্যার CryptoObject বায়োমেট্রিক লক", "Hardware CryptoObject Biometric Lock"),
                        tr(isBn, "TEE চিপ ভেরিফিকেশনসহ ফিঙ্গারপ্রিন্ট / ফেস / পিন লক", "Hardware-backed lock against bypasses"),
                        bioLock, palette
                    ) { bioLock = it; prefs.biometricLockEnabled = it }

                    OsToggleRow(
                        tr(isBn, "স্ক্রিনশট ও রিসেন্ট-অ্যাপ ব্লকার (FLAG_SECURE)", "Screenshot & Recents Privacy Shield"),
                        tr(isBn, "ভল্ট, ফিন্যান্স ও OTP স্ক্রিনে স্ক্রিন-রেকর্ড ও থাম্বনেইল ব্লক করবে", "Blocks screenshots & recents leaks in Vault/OTP"),
                        screenShield, palette
                    ) { screenShield = it; prefs.secureScreenShieldEnabled = it }

                    Text(tr(isBn, "অটো-রিলক টাইমার", "Auto-Relock After Leaving App"), color = palette.primary, fontSize = 12.sp, fontWeight = FontWeight.Bold)
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        listOf(0 to tr(isBn, "তাৎক্ষণিক", "Immediate"), 30 to "30s", 60 to "1m").forEach { (sec, lbl) ->
                            FilterChip(selected = relockSec == sec, onClick = { relockSec = sec; prefs.biometricRelockTimeoutSec = sec }, label = { Text(lbl, fontSize = 11.sp) })
                        }
                    }

                    Spacer(Modifier.height(4.dp))
                    Text(tr(isBn, "OTP ক্লিপবোর্ড অটো-ওয়াইপ", "OTP Clipboard Auto-Wipe"), color = palette.primary, fontSize = 12.sp, fontWeight = FontWeight.Bold)
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        listOf(30, 60, 120).forEach { sec ->
                            FilterChip(selected = otpWipeSec == sec, onClick = { otpWipeSec = sec; prefs.clipboardOtpAutoWipeSec = sec }, label = { Text("${sec}s", fontSize = 11.sp) })
                        }
                    }

                    HorizontalDivider(color = palette.glassBorder, modifier = Modifier.padding(vertical = 6.dp))
                    OsToggleRow(
                        tr(isBn, "স্টেলথ ডিসগাইজ (ছদ্মবেশী) মোড", "Stealth Disguise Mode (System Audio)"),
                        tr(isBn, "অ্যাপ নাম ও ভল্ট হেডার লুকিয়ে 'System Audio' বানাবে", "Hides Lexora title & icon behind System Audio alias"),
                        stealthMode, palette
                    ) {
                        stealthMode = it
                        prefs.stealthDisguiseMode = it
                        applyLauncherDisguiseSafely(context, it)
                    }

                    Spacer(Modifier.height(6.dp))
                    Text(tr(isBn, "লগ অটো-ক্লিন রিটেনশন: $retentionDays দিন", "Log Retention: $retentionDays Days"), color = palette.textPrimary, fontSize = 12.sp)
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        listOf(7, 15, 30, 90).forEach { d ->
                            FilterChip(selected = retentionDays == d, onClick = { retentionDays = d; prefs.logRetentionDays = d }, label = { Text("${d}d", fontSize = 11.sp) })
                        }
                    }

                    Spacer(Modifier.height(10.dp))
                    OutlinedButton(
                        onClick = { showForensicWipeDialog = true },
                        modifier = Modifier.fillMaxWidth(),
                        shape = RoundedCornerShape(14.dp)
                    ) {
                        Icon(Icons.Rounded.Delete, null, tint = Color(0xFFEF4444), modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(6.dp))
                        Text(tr(isBn, "১-ট্যাপ ফরেনসিক ওয়াইপ (সব গোপন হিস্ট্রি মুছুন)", "1-Tap Forensic Wipe (Purge All Sensitive Data)"), color = Color(0xFFEF4444), fontSize = 12.sp, fontWeight = FontWeight.Bold)
                    }
                }
            }
        }
    }

    if (showForensicWipeDialog) {
        AlertDialog(
            onDismissRequest = { showForensicWipeDialog = false },
            containerColor = palette.bgDeep,
            title = { Text(tr(isBn, "সব সংবেদনশীল ডেটা মুছবেন?", "Forensic Wipe All Data?"), color = palette.textPrimary, fontWeight = FontWeight.Bold) },
            text = {
                Text(
                    tr(isBn, "সব লগ, ফিন্যান্স লেজার, OTP, বুকমার্ক, মিটিং লিংক, অডিও ক্যাশ এবং ইন্ট্রুডার ছবি স্থায়ীভাবে শ্রেড করে মুছে ফেলা হবে।", "Permanently shreds all logs, finance records, OTPs, bookmarks, meeting links, audio cache, and intruder photos."),
                    color = palette.textSecondary, fontSize = 12.sp
                )
            },
            confirmButton = {
                Button(
                    onClick = {
                        showForensicWipeDialog = false
                        prefs.wipeSensitiveHistory()
                        IntruderCameraCapture.clearSavedPhotos(context)
                        MasterAudioPipeline.clearClipCache(context)
                        LexoraStateHub.updateTelemetry { it.copy(activeOtps = emptyList(), spokenCount = 0) }
                        Toast.makeText(context, tr(isBn, "সব সংবেদনশীল ডেটা স্থায়ীভাবে মুছে ফেলা হয়েছে", "Forensic wipe complete"), Toast.LENGTH_SHORT).show()
                    },
                    colors = ButtonDefaults.buttonColors(containerColor = Color(0xFFEF4444))
                ) { Text(tr(isBn, "সব মুছুন", "Shred All")) }
            },
            dismissButton = { TextButton(onClick = { showForensicWipeDialog = false }) { Text(tr(isBn, "বাতিল", "Cancel")) } }
        )
    }
}

private fun applyLauncherDisguiseSafely(context: Context, stealth: Boolean) {
    runCatching {
        val pm = context.packageManager
        val mainAlias = ComponentName(context, "com.lexora.app.MainLauncherAlias")
        val stealthAlias = ComponentName(context, "com.lexora.app.StealthLauncherAlias")
        pm.getActivityInfo(mainAlias, PackageManager.MATCH_DISABLED_COMPONENTS)
        pm.getActivityInfo(stealthAlias, PackageManager.MATCH_DISABLED_COMPONENTS)
        pm.setComponentEnabledSetting(
            stealthAlias,
            if (stealth) PackageManager.COMPONENT_ENABLED_STATE_ENABLED else PackageManager.COMPONENT_ENABLED_STATE_DISABLED,
            PackageManager.DONT_KILL_APP
        )
        pm.setComponentEnabledSetting(
            mainAlias,
            if (stealth) PackageManager.COMPONENT_ENABLED_STATE_DISABLED else PackageManager.COMPONENT_ENABLED_STATE_ENABLED,
            PackageManager.DONT_KILL_APP
        )
    }
}

@Composable
fun VoiceScheduleEditorDialog(
    initial: VoiceSchedule,
    palette: LexoraPalette,
    isBn: Boolean,
    onDismiss: () -> Unit,
    onSave: (VoiceSchedule) -> Unit
) {
    var label by remember { mutableStateOf(initial.label) }
    var startHr by remember { mutableIntStateOf(initial.startHour) }
    var startMin by remember { mutableIntStateOf(initial.startMinute) }
    var endHr by remember { mutableIntStateOf(initial.endHour) }
    var endMin by remember { mutableIntStateOf(initial.endMinute) }
    var selectedDays by remember { mutableStateOf(initial.days) }
    var allowVip by remember { mutableStateOf(initial.allowVipBreakthrough) }

    val weekDays = listOf(
        Calendar.SATURDAY to tr(isBn, "শনি", "Sat"),
        Calendar.SUNDAY to tr(isBn, "রবি", "Sun"),
        Calendar.MONDAY to tr(isBn, "সোম", "Mon"),
        Calendar.TUESDAY to tr(isBn, "মঙ্গল", "Tue"),
        Calendar.WEDNESDAY to tr(isBn, "বুধ", "Wed"),
        Calendar.THURSDAY to tr(isBn, "বৃহ", "Thu"),
        Calendar.FRIDAY to tr(isBn, "শুক্র", "Fri")
    )

    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = palette.bgDeep,
        title = {
            Text(tr(isBn, "ভয়েস শিডিউল সেটআপ", "Voice Schedule Setup"), color = palette.textPrimary, fontWeight = FontWeight.Bold)
        },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                OutlinedTextField(
                    value = label,
                    onValueChange = { label = it },
                    label = { Text(tr(isBn, "শিডিউলের নাম (যেমন: অফিস, নামাজ)", "Schedule Label")) },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                TimeStepperRow(tr(isBn, "ভয়েস বন্ধ শুরু:", "Mute Starts:"), startHr, startMin, palette) { h, m -> startHr = h; startMin = m }
                TimeStepperRow(tr(isBn, "আবার চালু হবে:", "Voice Resumes:"), endHr, endMin, palette) { h, m -> endHr = h; endMin = m }
                Text(tr(isBn, "দিন নির্বাচন (খালি = প্রতিদিন):", "Repeat Days (Empty = Every Day):"), color = palette.primary, fontSize = 12.sp, fontWeight = FontWeight.Bold)
                Row(modifier = Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    FilterChip(selected = selectedDays.isEmpty(), onClick = { selectedDays = emptySet() }, label = { Text(tr(isBn, "প্রতিদিন", "Every Day"), fontSize = 11.sp) })
                    weekDays.forEach { (dayConst, dayName) ->
                        val picked = selectedDays.contains(dayConst)
                        FilterChip(
                            selected = picked,
                            onClick = { selectedDays = if (picked) selectedDays - dayConst else selectedDays + dayConst },
                            label = { Text(dayName, fontSize = 11.sp) }
                        )
                    }
                }
                OsToggleRow(
                    tr(isBn, "জরুরি VIP শব্দ শুনতে দাও", "Allow VIP Breakthrough"),
                    tr(isBn, "শিডিউল চলাকালেও VIP শব্দ এলে বলবে", "VIP keywords still speak during schedule"),
                    allowVip, palette
                ) { allowVip = it }
            }
        },
        confirmButton = {
            Button(
                onClick = {
                    onSave(
                        initial.copy(
                            label = label.trim().ifBlank { "Scheduled Mute" },
                            startHour = startHr,
                            startMinute = startMin,
                            endHour = endHr,
                            endMinute = endMin,
                            days = selectedDays,
                            allowVipBreakthrough = allowVip
                        )
                    )
                },
                colors = ButtonDefaults.buttonColors(containerColor = palette.primary, contentColor = palette.bgDeep)
            ) { Text(tr(isBn, "সেভ করুন", "Save"), fontWeight = FontWeight.Bold) }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text(tr(isBn, "বাতিল", "Cancel"), color = palette.textSecondary) }
        }
    )
}

@Composable
fun TimeStepperRow(
    title: String,
    hour: Int,
    minute: Int,
    palette: LexoraPalette,
    onChange: (Int, Int) -> Unit
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(14.dp))
            .background(palette.glassSurface)
            .border(1.dp, palette.glassBorder, RoundedCornerShape(14.dp))
            .padding(10.dp)
    ) {
        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
            Text(title, color = palette.textSecondary, fontSize = 12.sp)
            Text(LexoraPrefs.formatTime12h(hour, minute), color = palette.primary, fontWeight = FontWeight.ExtraBold, fontSize = 15.sp, style = TabularTextStyle)
        }
        Spacer(Modifier.height(6.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.fillMaxWidth()) {
            OutlinedButton(onClick = { onChange((hour + 23) % 24, minute) }, modifier = Modifier.weight(1f), shape = RoundedCornerShape(10.dp)) { Text("-1h", fontSize = 11.sp, color = palette.textPrimary) }
            OutlinedButton(onClick = { onChange((hour + 1) % 24, minute) }, modifier = Modifier.weight(1f), shape = RoundedCornerShape(10.dp)) { Text("+1h", fontSize = 11.sp, color = palette.textPrimary) }
            OutlinedButton(onClick = { onChange(hour, (minute - 15 + 60) % 60) }, modifier = Modifier.weight(1f), shape = RoundedCornerShape(10.dp)) { Text("-15m", fontSize = 11.sp, color = palette.textPrimary) }
            OutlinedButton(onClick = { onChange(hour, (minute + 15) % 60) }, modifier = Modifier.weight(1f), shape = RoundedCornerShape(10.dp)) { Text("+15m", fontSize = 11.sp, color = palette.textPrimary) }
        }
    }
}

private fun openOemAutostartSettings(context: Context) {
    DeviceBrandEngine.openAutostartSettings(context)
}

@Composable
fun SmartDeviceCenterSubScreen(
    palette: LexoraPalette,
    isBn: Boolean,
    onBack: () -> Unit
) {
    val context = LocalContext.current
    val profile = remember { DeviceBrandEngine.detectProfile(context) }
    var checks by remember { mutableStateOf(DeviceBrandEngine.setupChecks(context)) }
    val caps = remember(profile) { DeviceBrandEngine.capabilityRows(profile) }
    val okCount = checks.count { it.ok }

    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) {
        checks = DeviceBrandEngine.setupChecks(context)
    }

    Column(modifier = Modifier.fillMaxSize()) {
        OsSubPageHeader(
            title = tr(isBn, "স্মার্ট ডিভাইস সেন্টার", "Smart Device Center"),
            subtitle = tr(isBn, "Redmi, Samsung, Pixel, OnePlus — সব ব্র্যান্ড ও Android 12–17", "Redmi, Samsung, Pixel, OnePlus — all brands, Android 12–17"),
            palette = palette,
            onBack = onBack
        )

        LazyColumn(
            modifier = Modifier.fillMaxSize().padding(horizontal = 16.dp),
            contentPadding = PaddingValues(top = 6.dp, bottom = 18.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            item {
                OsSectionHeader(tr(isBn, "আপনার ফোন প্রোফাইল", "Your Phone Profile"), palette, badgeText = profile.tier.name)
                OsBentoCard(palette = palette) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(Icons.Rounded.PhoneAndroid, null, tint = palette.primary, modifier = Modifier.size(26.dp))
                        Spacer(Modifier.width(10.dp))
                        Column(modifier = Modifier.weight(1f)) {
                            Text(profile.deviceName, color = palette.textPrimary, fontWeight = FontWeight.ExtraBold, fontSize = 16.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            Text("${profile.brand.displayName} • ${profile.osSkin}", color = palette.primary, fontWeight = FontWeight.SemiBold, fontSize = 12.sp)
                            Text("Android ${profile.androidRelease} (API ${profile.apiLevel})", color = palette.textSecondary, fontSize = 11.sp, style = TabularTextStyle)
                        }
                    }
                    Spacer(Modifier.height(10.dp))
                    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        SensorBadge(if (profile.ramGb > 0) "${profile.ramGb}GB RAM" else "RAM", true, palette, Modifier.weight(1f))
                        SensorBadge("${profile.cpuCores} CPU", true, palette, Modifier.weight(1f))
                        SensorBadge(profile.primaryAbi.ifBlank { "CPU" }, true, palette, Modifier.weight(1f))
                    }
                    Spacer(Modifier.height(8.dp))
                    Text(
                        tr(
                            isBn,
                            "টিয়ার: ${profile.tier.labelBn} • একই অ্যাপ Android 11 (API 30) থেকে Android 17 পর্যন্ত চলে।",
                            "Tier: ${profile.tier.labelEn} • One app runs from Android 11 (API 30) to Android 17."
                        ),
                        color = palette.textSecondary, fontSize = 11.sp
                    )
                }
            }

            item {
                OsSectionHeader(tr(isBn, "ফোন রেডি করুন ($okCount/${checks.size})", "Phone Readiness ($okCount/${checks.size})"), palette)
                OsBentoCard(palette = palette) {
                    checks.forEach { c ->
                        Row(
                            modifier = Modifier.fillMaxWidth().padding(vertical = 3.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Icon(
                                if (c.ok) Icons.Rounded.CheckCircle else Icons.Rounded.Warning,
                                null,
                                tint = if (c.ok) palette.emerald else Color(0xFFF59E0B),
                                modifier = Modifier.size(18.dp)
                            )
                            Spacer(Modifier.width(8.dp))
                            Text(if (isBn) c.titleBn else c.titleEn, color = palette.textPrimary, fontSize = 13.sp, modifier = Modifier.weight(1f))
                            TextButton(onClick = { DeviceBrandEngine.openSetup(context, c.action) }) {
                                Text(
                                    if (c.ok) "OK" else tr(isBn, "ঠিক করুন", "Fix"),
                                    color = palette.primary, fontWeight = FontWeight.Bold, fontSize = 12.sp
                                )
                            }
                        }
                    }
                }
            }

            item {
                OsSectionHeader(tr(isBn, "${profile.brand.displayName} ব্যাকগ্রাউন্ড সেটিংস", "${profile.brand.displayName} Background Settings"), palette)
                OsBentoCard(palette = palette) {
                    Text(
                        tr(
                            isBn,
                            "প্রতিটি ব্র্যান্ডের ব্যাটারি ও অটোস্টার্ট মেনু আলাদা। নিচের বাটনে ট্যাপ করলে সরাসরি আপনার ফোনের সঠিক পেজ খুলবে।",
                            "Each brand has its own battery and autostart menu. Tap a button to open the right page on your phone."
                        ),
                        color = palette.textSecondary, fontSize = 11.sp
                    )
                    Spacer(Modifier.height(8.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                        OutlinedButton(onClick = { DeviceBrandEngine.openSetup(context, SetupAction.AUTOSTART) }, modifier = Modifier.weight(1f), shape = RoundedCornerShape(12.dp)) {
                            Text(tr(isBn, "অটোস্টার্ট", "Autostart"), fontSize = 11.sp, color = palette.textPrimary)
                        }
                        OutlinedButton(onClick = { DeviceBrandEngine.openSetup(context, SetupAction.BATTERY_UNRESTRICTED) }, modifier = Modifier.weight(1f), shape = RoundedCornerShape(12.dp)) {
                            Text(tr(isBn, "ব্যাটারি", "Battery"), fontSize = 11.sp, color = palette.textPrimary)
                        }
                        OutlinedButton(onClick = {
                            runCatching { context.startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:${context.packageName}"))) }
                        }, modifier = Modifier.weight(1f), shape = RoundedCornerShape(12.dp)) {
                            Text(tr(isBn, "অ্যাপ ইনফো", "App Info"), fontSize = 11.sp, color = palette.textPrimary)
                        }
                    }
                    Spacer(Modifier.height(6.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                        OutlinedButton(onClick = { DeviceBrandEngine.openSetup(context, SetupAction.ACCESSIBILITY) }, modifier = Modifier.weight(1f), shape = RoundedCornerShape(12.dp)) {
                            Text(tr(isBn, "অ্যাক্সেসিবিলিটি", "Accessibility"), fontSize = 11.sp, color = palette.textPrimary)
                        }
                        OutlinedButton(onClick = { DeviceBrandEngine.openSetup(context, SetupAction.NOTIFICATION_ACCESS) }, modifier = Modifier.weight(1f), shape = RoundedCornerShape(12.dp)) {
                            Text(tr(isBn, "নোটিফিকেশন", "Notifications"), fontSize = 11.sp, color = palette.textPrimary)
                        }
                        OutlinedButton(onClick = { DeviceBrandEngine.openSetup(context, SetupAction.EXACT_ALARM) }, modifier = Modifier.weight(1f), shape = RoundedCornerShape(12.dp)) {
                            Text(tr(isBn, "অ্যালার্ম", "Alarm"), fontSize = 11.sp, color = palette.textPrimary)
                        }
                    }
                }
            }

            item {
                OsSectionHeader(tr(isBn, "Android 12 → 17 স্মার্ট ফিচার স্ট্যাটাস", "Android 12 → 17 Smart Feature Status"), palette)
                OsBentoCard(palette = palette) {
                    caps.forEach { (label, active) ->
                        Row(
                            modifier = Modifier.fillMaxWidth().padding(vertical = 3.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Icon(
                                if (active) Icons.Rounded.CheckCircle else Icons.Rounded.Schedule,
                                null,
                                tint = if (active) palette.emerald else palette.textSecondary,
                                modifier = Modifier.size(16.dp)
                            )
                            Spacer(Modifier.width(8.dp))
                            Text(label, color = palette.textPrimary, fontSize = 12.sp, modifier = Modifier.weight(1f))
                            Text(
                                if (active) tr(isBn, "এই ফোনে", "On phone") else tr(isBn, "উচ্চতর Android-এ", "Newer Android"),
                                color = if (active) palette.emerald else palette.textSecondary,
                                fontSize = 10.sp, fontWeight = FontWeight.SemiBold
                            )
                        }
                    }
                    Spacer(Modifier.height(8.dp))
                    Text(
                        tr(
                            isBn,
                            "নোট: iPhone আলাদা সিস্টেম (iOS), তাই এই Android APK সেখানে চলে না। Samsung DeX, Bixby, Pixel Now Playing-এর মতো কোম্পানির নিজস্ব বন্ধ সার্ভিস তৃতীয় পক্ষের অ্যাপ থেকে চালানো যায় না।",
                            "Note: iPhone runs iOS, so this Android APK cannot run there. Closed brand services like Samsung DeX, Bixby or Pixel Now Playing cannot be controlled by third-party apps."
                        ),
                        color = palette.textSecondary, fontSize = 10.sp
                    )
                }
            }
        }
    }
}

private fun openImmortalChannelSettings(context: Context) {
    runCatching {
        val i = Intent(Settings.ACTION_CHANNEL_NOTIFICATION_SETTINGS).apply {
            putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName)
            putExtra(Settings.EXTRA_CHANNEL_ID, ImmortalKeepAliveService.CHANNEL_ID)
        }
        context.startActivity(i)
    }.onFailure {
        runCatching { context.startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:${context.packageName}"))) }
    }
}
