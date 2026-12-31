package com.lexora.app.ui

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.provider.Settings
import android.speech.tts.TextToSpeech
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.Bedtime
import androidx.compose.material.icons.rounded.Bolt
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.DirectionsCar
import androidx.compose.material.icons.rounded.DoNotDisturbOn
import androidx.compose.material.icons.rounded.FlashlightOn
import androidx.compose.material.icons.rounded.History
import androidx.compose.material.icons.rounded.Language
import androidx.compose.material.icons.rounded.MenuBook
import androidx.compose.material.icons.rounded.Mic
import androidx.compose.material.icons.rounded.NotificationsActive
import androidx.compose.material.icons.rounded.Palette
import androidx.compose.material.icons.rounded.Password
import androidx.compose.material.icons.rounded.PhoneAndroid
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Replay
import androidx.compose.material.icons.rounded.Reply
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.Sensors
import androidx.compose.material.icons.rounded.Shield
import androidx.compose.material.icons.rounded.Snooze
import androidx.compose.material.icons.rounded.Timer
import androidx.compose.material.icons.rounded.TwoWheeler
import androidx.compose.material.icons.rounded.Warning
import androidx.compose.material.icons.rounded.Work
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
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
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.lexora.app.data.LexoraPrefs
import com.lexora.app.data.SmartProfile
import com.lexora.app.engine.LexoraStateHub
import com.lexora.app.engine.AutomationEngine
import com.lexora.app.engine.EngineState
import com.lexora.app.engine.HandsFreeReplyEngine
import com.lexora.app.engine.MasterAudioPipeline
import com.lexora.app.engine.NanoCognitiveEngine
import com.lexora.app.engine.SamsungHardwareGuard
import com.lexora.app.engine.StudioChimeEngine
import com.lexora.app.engine.nanoAiEnabled
import com.lexora.app.security.LexoraHardwareCrypto
import com.lexora.app.service.LexoraListenerService
import com.lexora.app.service.LexoraQuickTileService
import com.lexora.app.service.HealthWatchdogWorker
import com.lexora.app.service.ImmortalKeepAliveService
import com.lexora.app.widget.LexoraWidgetProvider
import androidx.compose.material3.FilterChip

@Composable
fun CoreSystemTabScreen(
    prefs: LexoraPrefs,
    palette: LexoraPalette,
    isBn: Boolean,
    onToggleLang: () -> Unit,
    onOpenSubPage: (SubPage) -> Unit,
    tts: TextToSpeech?
) {
    val context = LocalContext.current
    val telemetry by LexoraStateHub.telemetry.collectAsStateWithLifecycle()
    val posture = remember { LexoraHardwareCrypto.inspectSecurityPosture(context) }

    var masterOn by remember { mutableStateOf(prefs.masterSwitch) }
    var activeProfile by remember { mutableStateOf(prefs.activeProfile) }
    var pauseStatus by remember { mutableStateOf(prefs.pausedUntilMs > System.currentTimeMillis()) }
    var whisperOn by remember { mutableStateOf(prefs.whisperNightMode) }
    var presentationOn by remember { mutableStateOf(prefs.presentationFocusShield) }
    var activeSchedule by remember { mutableStateOf(prefs.getActiveScheduleNow()) }
    var isNotifGranted by remember { mutableStateOf(isNotificationAccessGranted(context)) }
    var reliability by remember { mutableStateOf(AutomationEngine.computeReliabilityScore(context, prefs)) }
    var canQuickReply by remember { mutableStateOf(prefs.handsFreeReplyEnabled && HandsFreeReplyEngine.hasFreshReplyTarget()) }
    var quickAiSuggestions by remember { mutableStateOf<List<String>>(emptyList()) }
    var onboardingDismissed by remember { mutableStateOf(prefs.onboardingDismissed) }
    var hasCallPerm by remember {
        mutableStateOf(ContextCompat.checkSelfPermission(context, Manifest.permission.READ_PHONE_STATE) == PackageManager.PERMISSION_GRANTED)
    }

    val onboardingPermLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        hasCallPerm = ContextCompat.checkSelfPermission(context, Manifest.permission.READ_PHONE_STATE) == PackageManager.PERMISSION_GRANTED
        reliability = AutomationEngine.computeReliabilityScore(context, prefs)
    }

    LaunchedEffect(Unit) {
        LexoraStateHub.updateTelemetry {
            it.copy(
                diagMsg = prefs.lastDiagnosticMsg,
                spokenCount = prefs.getTotalSpokenCount(),
                activeOtps = prefs.getActiveOtps()
            )
        }
    }

    LaunchedEffect(canQuickReply, prefs.lastSpokenText) {
        if (canQuickReply && prefs.nanoAiEnabled && prefs.lastSpokenText.isNotBlank()) {
            quickAiSuggestions = NanoCognitiveEngine.generateSmartReplies("Contact", prefs.lastSpokenText)
        } else {
            quickAiSuggestions = emptyList()
        }
    }

    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) {
        isNotifGranted = isNotificationAccessGranted(context)
        activeSchedule = prefs.getActiveScheduleNow()
        reliability = AutomationEngine.computeReliabilityScore(context, prefs)
        pauseStatus = prefs.pausedUntilMs > System.currentTimeMillis()
        canQuickReply = prefs.handsFreeReplyEnabled && HandsFreeReplyEngine.hasFreshReplyTarget()
        hasCallPerm = ContextCompat.checkSelfPermission(context, Manifest.permission.READ_PHONE_STATE) == PackageManager.PERMISSION_GRANTED
        LexoraStateHub.updateTelemetry {
            it.copy(
                diagMsg = prefs.lastDiagnosticMsg,
                spokenCount = prefs.getTotalSpokenCount(),
                activeOtps = prefs.getActiveOtps()
            )
        }
    }

    LazyColumn(
        modifier = Modifier
            .fillMaxSize()
            .statusBarsPadding()
            .padding(horizontal = 16.dp),
        contentPadding = PaddingValues(top = 10.dp, bottom = 18.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        item {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    LexoraLogo(palette = palette, sizeDp = 44.dp)
                    Spacer(Modifier.width(10.dp))
                    Column {
                        Text(
                            if (prefs.stealthDisguiseMode) "System Audio" else "Lexora",
                            color = palette.textPrimary, fontSize = 22.sp, fontWeight = FontWeight.ExtraBold
                        )
                        Text(
                            tr(isBn, "প্রিজম ${LexoraPrefs.VERSION_TAG} • লেক্সোরা কোর", "Prism ${LexoraPrefs.VERSION_TAG} • Lexora Core"),
                            color = palette.primary, fontSize = 11.sp, fontWeight = FontWeight.SemiBold
                        )
                    }
                }
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text(
                        "${reliability.scorePct}%",
                        color = if (reliability.scorePct >= 85) palette.emerald else Color(0xFFF59E0B),
                        fontSize = 11.sp,
                        fontWeight = FontWeight.ExtraBold,
                        style = TabularTextStyle,
                        modifier = Modifier
                            .clip(RoundedCornerShape(50))
                            .background(palette.glassSurface)
                            .border(1.dp, palette.glassBorder, RoundedCornerShape(50))
                            .clickable { onOpenSubPage(SubPage.HARDWARE_SENSOR_LAB) }
                            .padding(horizontal = 10.dp, vertical = 6.dp)
                    )
                    FilledTonalButton(
                        onClick = onToggleLang,
                        colors = ButtonDefaults.filledTonalButtonColors(containerColor = palette.glassSurface, contentColor = palette.primary),
                        shape = RoundedCornerShape(50)
                    ) {
                        Icon(Icons.Rounded.Language, null, modifier = Modifier.size(15.dp))
                        Spacer(Modifier.width(4.dp))
                        Text(if (isBn) "EN" else "বাং", fontWeight = FontWeight.Bold, fontSize = 11.sp)
                    }
                }
            }
        }

        item {
            OsTelemetryStrip(
                batPct = telemetry.batteryPct,
                tempC = telemetry.batteryTempC,
                isCharging = telemetry.isCharging,
                audioRoute = telemetry.audioRoute,
                networkLabel = telemetry.networkLabel,
                engineState = telemetry.engineState,
                palette = palette
            )
            Spacer(Modifier.height(6.dp))
            SecurityShieldBadgeBar(
                strongBoxActive = posture.isStrongBoxSupported,
                flagSecureActive = prefs.secureScreenShieldEnabled,
                palette = palette,
                isBn = isBn
            )
        }

        if ((!isNotifGranted || reliability.scorePct < 80) && !onboardingDismissed) {
            item {
                OsBentoCard(palette = palette) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Icon(Icons.Rounded.Shield, null, tint = palette.primary, modifier = Modifier.size(18.dp))
                            Spacer(Modifier.width(6.dp))
                            Text(
                                tr(isBn, "১০০% সেটআপ শিল্ড উইজার্ড", "100% Reliability Setup Wizard"),
                                color = palette.textPrimary, fontWeight = FontWeight.Bold, fontSize = 13.sp
                            )
                        }
                        if (isNotifGranted) {
                            TextButton(onClick = { onboardingDismissed = true; prefs.onboardingDismissed = true }) {
                                Text(tr(isBn, "লুকান", "Hide"), fontSize = 11.sp, color = palette.textSecondary)
                            }
                        }
                    }
                    Spacer(Modifier.height(6.dp))
                    CoreSetupStepRow(tr(isBn, "১. নোটিফিকেশন অ্যাক্সেস", "1. Notification Access"), reliability.notifGranted, palette) {
                        context.startActivity(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS))
                    }
                    CoreSetupStepRow(tr(isBn, "২. ব্যাটারি: No Restrictions", "2. Battery Unrestricted"), reliability.batteryUnrestricted, palette) {
                        runCatching { context.startActivity(Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, Uri.parse("package:${context.packageName}"))) }
                    }
                    CoreSetupStepRow(tr(isBn, "৩. ২৪/৭ Exact Alarm", "3. 24/7 Exact Alarm"), reliability.exactAlarmAllowed, palette) {
                        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                            runCatching { context.startActivity(Intent(Settings.ACTION_REQUEST_SCHEDULE_EXACT_ALARM, Uri.parse("package:${context.packageName}"))) }
                        }
                    }
                    CoreSetupStepRow(tr(isBn, "৪. কলার আইডি ও অ্যালার্ট", "4. Caller ID & Alert Perms"), hasCallPerm, palette) {
                        val perms = mutableListOf(Manifest.permission.READ_PHONE_STATE, Manifest.permission.READ_CONTACTS)
                        if (Build.VERSION.SDK_INT >= 33) perms.add(Manifest.permission.POST_NOTIFICATIONS)
                        onboardingPermLauncher.launch(perms.toTypedArray())
                    }
                }
            }
        }

        if (telemetry.activeOtps.isNotEmpty()) {
            val latest = telemetry.activeOtps.first()
            item {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(18.dp))
                        .background(palette.primary.copy(alpha = 0.16f))
                        .border(1.dp, palette.primary, RoundedCornerShape(18.dp))
                        .clickable {
                            copySensitiveOtpSafe(context, latest.code, prefs.clipboardOtpAutoWipeSec)
                            Toast.makeText(
                                context,
                                tr(isBn, "OTP কপি হয়েছে (${prefs.clipboardOtpAutoWipeSec}s পর মুছবে): ${latest.code}", "OTP Copied (auto-wipes in ${prefs.clipboardOtpAutoWipeSec}s)"),
                                Toast.LENGTH_SHORT
                            ).show()
                        }
                        .padding(horizontal = 14.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Icon(Icons.Rounded.Password, null, tint = palette.primary, modifier = Modifier.size(20.dp))
                    Spacer(Modifier.width(10.dp))
                    Column(modifier = Modifier.weight(1f)) {
                        Text(tr(isBn, "লাইভ OTP: ${latest.code}", "Live OTP Detected: ${latest.code}"), color = palette.textPrimary, fontWeight = FontWeight.ExtraBold, fontSize = 14.sp, style = TabularTextStyle)
                        Text(tr(isBn, "${latest.sender} • ট্যাপে সুরক্ষিত কপি", "${latest.sender} • Tap for shielded copy"), color = palette.textSecondary, fontSize = 11.sp)
                    }
                    Icon(Icons.Rounded.ContentCopy, null, tint = palette.primary, modifier = Modifier.size(18.dp))
                }
            }
        }

        if (canQuickReply) {
            item {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(18.dp))
                        .background(palette.emerald.copy(alpha = 0.16f))
                        .border(1.dp, palette.emerald, RoundedCornerShape(18.dp))
                        .clickable {
                            LexoraListenerService.triggerHandsFreeReply(context)
                            canQuickReply = HandsFreeReplyEngine.hasFreshReplyTarget()
                        }
                        .padding(horizontal = 14.dp, vertical = 10.dp)
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(Icons.Rounded.Reply, null, tint = palette.emerald, modifier = Modifier.size(20.dp))
                        Spacer(Modifier.width(10.dp))
                        Column(modifier = Modifier.weight(1f)) {
                            Text(tr(isBn, "হ্যান্ডস-ফ্রি ভয়েস রিপ্লাই প্রস্তুত", "Hands-Free Voice Reply Ready"), color = palette.textPrimary, fontWeight = FontWeight.Bold, fontSize = 13.sp)
                            Text(tr(isBn, "ট্যাপ করে ভয়েসে বা AI চিপ থেকে উত্তর দিন", "Tap to speak or pick AI quick reply"), color = palette.textSecondary, fontSize = 11.sp)
                        }
                        Icon(Icons.Rounded.Mic, null, tint = palette.emerald, modifier = Modifier.size(18.dp))
                    }
                    if (quickAiSuggestions.isNotEmpty()) {
                        Spacer(Modifier.height(6.dp))
                        Row(modifier = Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            quickAiSuggestions.forEach { replyChip ->
                                FilterChip(
                                    selected = false,
                                    onClick = {
                                        val (ok, sender) = HandsFreeReplyEngine.sendQuickReply(context, replyChip)
                                        if (ok) {
                                            Toast.makeText(context, tr(isBn, "$sender-কে পাঠানো হয়েছে", "Sent to $sender"), Toast.LENGTH_SHORT).show()
                                            canQuickReply = HandsFreeReplyEngine.hasFreshReplyTarget()
                                        }
                                    },
                                    label = { Text(replyChip, fontSize = 11.sp) }
                                )
                            }
                        }
                    }
                }
            }
        }

        // Master Power Orb
        item {
            OsBentoCard(palette = palette) {
                SingularityPowerOrb(
                    isActive = masterOn && isNotifGranted,
                    palette = palette,
                    isVoiceScheduledOff = masterOn && isNotifGranted && activeSchedule != null,
                    isSpeaking = telemetry.engineState != EngineState.IDLE,
                    onClick = {
                        masterOn = !masterOn
                        prefs.masterSwitch = masterOn
                        prefs.pausedUntilMs = 0L
                        pauseStatus = false
                        if (masterOn) {
                            ImmortalKeepAliveService.start(context)
                            ImmortalKeepAliveService.ensureListenerBound(context)
                            HealthWatchdogWorker.schedule(context)
                        } else {
                            MasterAudioPipeline.stopAll(tts)
                            context.stopService(Intent(context, ImmortalKeepAliveService::class.java))
                        }
                        LexoraWidgetProvider.refreshAll(context)
                        LexoraQuickTileService.requestSync(context)
                    }
                )
                Spacer(Modifier.height(8.dp))
                Column(horizontalAlignment = Alignment.CenterHorizontally, modifier = Modifier.fillMaxWidth()) {
                    if (!isNotifGranted) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(12.dp))
                                .background(Color(0x33EF4444))
                                .border(1.dp, Color(0xFFEF4444), RoundedCornerShape(12.dp))
                                .clickable { context.startActivity(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS)) }
                                .padding(horizontal = 12.dp, vertical = 8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.Center
                        ) {
                            Icon(Icons.Rounded.Warning, null, tint = Color(0xFFFCA5A5), modifier = Modifier.size(18.dp))
                            Spacer(Modifier.width(6.dp))
                            Text(tr(isBn, "Notification Access বন্ধ! চালু করতে ট্যাপ করুন", "Notification Access OFF! Tap to enable"), color = Color(0xFFFEE2E2), fontWeight = FontWeight.Bold, fontSize = 12.sp)
                        }
                    } else if (masterOn && activeSchedule != null) {
                        val sched = activeSchedule!!
                        val endStr = LexoraPrefs.formatTime12h(sched.endHour, sched.endMinute)
                        Text(tr(isBn, "২৪/৭ সচল • ভয়েস শিডিউলে বন্ধ (${sched.label})", "24/7 Active • Voice Muted (${sched.label})"), color = Color(0xFFFBBF24), fontWeight = FontWeight.Bold, fontSize = 13.sp)
                        Text(tr(isBn, "$endStr পর্যন্ত নীরব • লগ ও শিল্ড চালু", "Muted until $endStr • Shield ON"), color = palette.textSecondary, fontSize = 11.sp, style = TabularTextStyle)
                    } else {
                        Text(
                            if (masterOn) tr(isBn, "Gapless Chunked Oboe ইঞ্জিন সচল", "Gapless Chunked Oboe Engine Active")
                            else tr(isBn, "স্ট্যান্ডবাই (চালু করতে অরবে চাপুন)", "Standby (Tap Orb to Activate)"),
                            color = palette.textPrimary, fontWeight = FontWeight.Bold, fontSize = 14.sp
                        )
                        Text(telemetry.diagMsg, color = palette.emerald, fontSize = 11.sp, fontWeight = FontWeight.SemiBold)
                    }
                    Spacer(Modifier.height(4.dp))
                    val boostText = if (prefs.preAmpBoostDb > 0) " +${prefs.preAmpBoostDb}dB" else ""
                    Text(
                        tr(isBn, "ভলিউম: ${prefs.independentVolumePct}%$boostText • পঠিত: ${telemetry.spokenCount} • Lexora", "Vol: ${prefs.independentVolumePct}%$boostText • Spoken: ${telemetry.spokenCount} • Lexora"),
                        color = palette.textSecondary, fontSize = 11.sp, style = TabularTextStyle
                    )
                }
            }
        }

        // Quick Controls Grid
        item {
            OsSectionHeader(tr(isBn, "কুইক OS কন্ট্রোল", "Quick OS Controls"), palette)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                CoreControlTileButton(Icons.Rounded.Replay, tr(isBn, "রিপ্লে", "Replay"), false, palette, Modifier.weight(1f)) {
                    if (prefs.lastSpokenText.isBlank()) {
                        Toast.makeText(context, tr(isBn, "এখনো কোনো নোটিফিকেশন পড়া হয়নি", "Nothing spoken yet"), Toast.LENGTH_SHORT).show()
                    } else {
                        LexoraListenerService.replayLastSpoken(context)
                    }
                }
                CoreControlTileButton(Icons.Rounded.Timer, tr(isBn, "৫s লক টেস্ট", "5s Off Test"), false, palette, Modifier.weight(1f)) {
                    AutomationEngine.scheduleScreenOffSelfTest(context, 5)
                    Toast.makeText(context, tr(isBn, "ফোন লক করুন! ৫s পর বন্ধ স্ক্রিনে বলবে।", "Lock phone! Fires in 5s."), Toast.LENGTH_LONG).show()
                }
                CoreControlTileButton(Icons.Rounded.Snooze, if (pauseStatus) tr(isBn, "রিজিউম", "Resume") else "Mute 30m", pauseStatus, palette, Modifier.weight(1f)) {
                    if (pauseStatus) {
                        prefs.pausedUntilMs = 0L; pauseStatus = false
                    } else {
                        prefs.pausedUntilMs = System.currentTimeMillis() + 30 * 60_000L; pauseStatus = true
                    }
                    ImmortalKeepAliveService.refreshNotification(context)
                    LexoraWidgetProvider.refreshAll(context)
                    LexoraQuickTileService.requestSync(context)
                }
            }
            Spacer(Modifier.height(8.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                CoreControlTileButton(Icons.Rounded.Bedtime, tr(isBn, "হুইস্পার", "Whisper"), whisperOn, palette, Modifier.weight(1f)) {
                    whisperOn = !whisperOn; prefs.whisperNightMode = whisperOn
                }
                CoreControlTileButton(Icons.Rounded.DoNotDisturbOn, tr(isBn, "ফোকাস শিল্ড", "Focus Shield"), presentationOn, palette, Modifier.weight(1f)) {
                    presentationOn = !presentationOn; prefs.presentationFocusShield = presentationOn
                    ImmortalKeepAliveService.refreshNotification(context)
                }
                CoreControlTileButton(Icons.Rounded.PlayArrow, tr(isBn, "সাউন্ড টেস্ট", "Audio Test"), false, palette, Modifier.weight(1f)) {
                    prefs.pausedUntilMs = 0L; pauseStatus = false
                    StudioChimeEngine.playChime(prefs.chimeStyle, prefs)
                    com.lexora.app.voice.SmartMultilingualVoiceEngine.speak(
                        context = context,
                        tts = tts,
                        text = tr(isBn, "লেক্সোরা প্রিজম ওএস। কোর প্রস্তুত। জিরো-লিক কোর প্রস্তুত।", "Lexora Prism OS. Core ready. Zero-leak core ready."),
                        prefs = prefs,
                        priority = com.lexora.app.voice.SpeakPriority.URGENT
                    )
                }
            }
            if (prefs.lastSpokenText.isNotBlank()) {
                Spacer(Modifier.height(6.dp))
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(14.dp))
                        .background(palette.glassSurface)
                        .clickable {
                            copyTextSafe(context, "LastSpoken", prefs.lastSpokenText)
                            Toast.makeText(context, tr(isBn, "শেষ লেখা কপি হয়েছে", "Last spoken copied"), Toast.LENGTH_SHORT).show()
                        }
                        .padding(horizontal = 12.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        tr(isBn, "শেষ: ${prefs.lastSpokenText}", "Last: ${prefs.lastSpokenText}"),
                        color = palette.textSecondary, fontSize = 11.sp, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f)
                    )
                    Icon(Icons.Rounded.ContentCopy, null, tint = palette.primary, modifier = Modifier.size(14.dp))
                }
            }
        }

        // 6 Smart OS Profiles
        item {
            OsSectionHeader(tr(isBn, "৬টি স্মার্ট প্রোফাইল", "6 Smart OS Profiles"), palette)
            Row(modifier = Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                val profiles = listOf(
                    Triple(SmartProfile.NORMAL, tr(isBn, "নরমাল", "Normal"), Icons.Rounded.NotificationsActive),
                    Triple(SmartProfile.OFFICE, tr(isBn, "অফিস", "Office"), Icons.Rounded.Work),
                    Triple(SmartProfile.RIDING, tr(isBn, "রাইডিং", "Riding"), Icons.Rounded.TwoWheeler),
                    Triple(SmartProfile.DRIVING, tr(isBn, "ড্রাইভিং", "Driving"), Icons.Rounded.DirectionsCar),
                    Triple(SmartProfile.STUDY, tr(isBn, "পড়া/নামাজ", "Study"), Icons.Rounded.MenuBook),
                    Triple(SmartProfile.NIGHT, tr(isBn, "রাত", "Night"), Icons.Rounded.Bedtime)
                )
                profiles.forEach { (prof, label, icon) ->
                    val selected = activeProfile == prof
                    Column(
                        modifier = Modifier
                            .width(74.dp)
                            .clip(RoundedCornerShape(18.dp))
                            .background(
                                if (selected) Brush.verticalGradient(listOf(palette.primary.copy(alpha = 0.28f), palette.secondary.copy(alpha = 0.14f)))
                                else Brush.verticalGradient(listOf(palette.glassSurface, palette.glassSurface))
                            )
                            .border(1.dp, if (selected) palette.primary else palette.glassBorder, RoundedCornerShape(18.dp))
                            .clickable {
                                activeProfile = prof
                                prefs.applyProfilePreset(prof)
                                whisperOn = prefs.whisperNightMode
                                if (prefs.profileVoiceConfirm) {
                                    com.lexora.app.voice.SmartMultilingualVoiceEngine.speak(
                                        context, tts,
                                        tr(isBn, "${label} প্রোফাইল চালু হয়েছে", "${label} profile active"),
                                        prefs,
                                        com.lexora.app.voice.SpeakPriority.URGENT
                                    )
                                }
                            }
                            .padding(vertical = 12.dp),
                        horizontalAlignment = Alignment.CenterHorizontally
                    ) {
                        Icon(icon, null, tint = if (selected) palette.primary else palette.textSecondary, modifier = Modifier.size(20.dp))
                        Spacer(Modifier.height(4.dp))
                        Text(label, color = if (selected) palette.textPrimary else palette.textSecondary, fontSize = 11.sp, fontWeight = FontWeight.Bold, maxLines = 1)
                    }
                }
            }
        }
    }
}

@Composable
fun SystemSettingsTabScreen(
    prefs: LexoraPrefs,
    palette: LexoraPalette,
    isBn: Boolean,
    onOpenSubPage: (SubPage) -> Unit
) {
    val context = LocalContext.current
    var searchQuery by remember { mutableStateOf("") }

    val powerTel by SamsungHardwareGuard.powerTelemetry.collectAsStateWithLifecycle()
    var looseCableOn by remember { mutableStateOf(SamsungHardwareGuard.isLooseCableAlertEnabled(context)) }
    var looseAudioOn by remember { mutableStateOf(SamsungHardwareGuard.isLooseAudioAlertEnabled(context)) }
    var wattAlertOn by remember { mutableStateOf(SamsungHardwareGuard.isChargingWattAlertEnabled(context)) }
    var throttleAlertOn by remember { mutableStateOf(SamsungHardwareGuard.isThermalThrottleAlertEnabled(context)) }
    var torchPct by remember { mutableIntStateOf(0) }
    val maxTorchLevels = remember { SamsungHardwareGuard.getMaxTorchLevels(context) }

    LaunchedEffect(Unit) {
        SamsungHardwareGuard.samplePowerTelemetry(context)
    }

    var immortalOn by remember { mutableStateOf(prefs.immortalAnchorEnabled) }
    var profileConfirm by remember { mutableStateOf(prefs.profileVoiceConfirm) }
    var battAlerts by remember { mutableStateOf(prefs.announceBatteryAlerts) }
    var batt80Alert by remember { mutableStateOf(prefs.battery80HealthAlert) }
    var chargerAlerts by remember { mutableStateOf(prefs.announceChargerState) }
    var callerName by remember { mutableStateOf(prefs.announceCallerName) }
    var missedCall by remember { mutableStateOf(prefs.announceMissedCall) }
    var netAlerts by remember { mutableStateOf(prefs.announceNetworkChange) }
    var ringerAlerts by remember { mutableStateOf(prefs.announceRingerChange) }

    var lockPrivacy by remember { mutableStateOf(prefs.privacyOnLockScreen) }
    var muteScreenOn by remember { mutableStateOf(prefs.muteWhenScreenOn) }
    var autoSilentMedia by remember { mutableStateOf(prefs.autoSilentInMedia) }
    var pocketProx by remember { mutableStateOf(prefs.pocketProximityMute) }
    var headphoneOnly by remember { mutableStateOf(prefs.headphoneOnlyMode) }
    var chargingOnly by remember { mutableStateOf(prefs.speakingOnlyWhenCharging) }
    var shakeStop by remember { mutableStateOf(prefs.shakeToStop) }
    var faceDown by remember { mutableStateOf(prefs.faceDownMute) }
    var respectDnd by remember { mutableStateOf(prefs.respectSystemDnd) }
    var quietHours by remember { mutableStateOf(prefs.quietHoursEnabled) }
    var cooldown by remember { mutableIntStateOf(prefs.perAppCooldownSec) }

    val searchableShortcuts = remember(isBn) {
        listOf(
            Triple(tr(isBn, "স্মার্ট ডিভাইস সেন্টার (সব ব্র্যান্ড)", "Smart Device Center (All Brands)"), "redmi xiaomi samsung pixel google oneplus oppo realme vivo huawei honor autostart battery android 12 13 14 15 16 17", SubPage.SMART_DEVICE_CENTER),
            Triple(tr(isBn, "স্ক্রিন-অফ টেস্ট ও সেন্সর ল্যাব", "Hardware, Sensor Lab & Diagnostics"), "screen off sensor battery reliability diagnostic cache sqlcipher tink", SubPage.HARDWARE_SENSOR_LAB),
            Triple(tr(isBn, "অ্যানালিটিক্স, বুকমার্ক ও ব্যাকআপ", "Analytics, Bookmarks & Encrypted Backup"), "analytics heatmap history logs backup json export scam phishing", SubPage.ANALYTICS_HISTORY),
            Triple(tr(isBn, "OS থিম, OLED ও বায়োমেট্রিক লক", "OS Themes, OLED & Biometric Lock"), "theme monet wallpaper oled black fingerprint biometric stealth wipe", SubPage.THEME_BIOMETRIC)
        )
    }

    LazyColumn(
        modifier = Modifier
            .fillMaxSize()
            .statusBarsPadding()
            .padding(horizontal = 16.dp),
        contentPadding = PaddingValues(top = 10.dp, bottom = 18.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        item {
            Row(verticalAlignment = Alignment.CenterVertically) {
                LexoraLogo(palette = palette, sizeDp = 38.dp)
                Spacer(Modifier.width(10.dp))
                Column {
                    Text(tr(isBn, "সিস্টেম ও হার্ডওয়্যার", "System & Hardware"), color = palette.textPrimary, fontSize = 20.sp, fontWeight = FontWeight.ExtraBold)
                    Text(tr(isBn, "ডিভাইস গার্ড, অ্যানালিটিক্স ও থিম", "Device Guards, Analytics & Themes"), color = palette.primary, fontSize = 11.sp, fontWeight = FontWeight.SemiBold)
                }
            }
            Spacer(Modifier.height(8.dp))
            OutlinedTextField(
                value = searchQuery,
                onValueChange = { searchQuery = it },
                leadingIcon = { Icon(Icons.Rounded.Search, null, tint = palette.primary) },
                placeholder = { Text(tr(isBn, "হার্ডওয়্যার, ব্যাকআপ, থিম খুঁজুন...", "Search system tools...")) },
                modifier = Modifier.fillMaxWidth(),
                singleLine = true,
                shape = RoundedCornerShape(18.dp)
            )
        }

        if (searchQuery.isNotBlank()) {
            val matches = searchableShortcuts.filter {
                it.first.contains(searchQuery, true) || it.second.contains(searchQuery, true)
            }
            items(
                count = matches.size,
                key = { idx -> "${matches[idx].third.name}_${matches[idx].first}" }
            ) { idx ->
                val (title, _, page) = matches[idx]
                OsNavRow(title, tr(isBn, "সরাসরি খুলতে ট্যাপ করুন", "Tap to open tool"), Icons.Rounded.AutoAwesome, palette) {
                    onOpenSubPage(page)
                }
            }
        } else {
            item {
                OsNavRow(
                    tr(isBn, "স্মার্ট ডিভাইস সেন্টার (সব ব্র্যান্ড)", "Smart Device Center (All Brands)"),
                    tr(isBn, "Redmi, Samsung, Pixel, OnePlus — অটোস্টার্ট, ব্যাটারি, রেডিনেস ও Android 12–17 ফিচার", "Xiaomi, Samsung, Pixel, OnePlus setup, autostart & Android 12–17 features"),
                    Icons.Rounded.PhoneAndroid, palette, accent = palette.secondary
                ) { onOpenSubPage(SubPage.SMART_DEVICE_CENTER) }
            }
            item {
                OsNavRow(
                    tr(isBn, "হার্ডওয়্যার, সেন্সর ল্যাব ও ডায়াগনস্টিক", "Hardware, Sensor Lab & Diagnostics"),
                    tr(isBn, "৫s স্ক্রিন-অফ টেস্ট, সেন্সর, SQLCipher ও ক্যাশ ক্লিন", "5s screen-off test, sensors & SQLCipher status"),
                    Icons.Rounded.Sensors, palette, accent = palette.primary
                ) { onOpenSubPage(SubPage.HARDWARE_SENSOR_LAB) }
            }
            item {
                OsNavRow(
                    tr(isBn, "অ্যানালিটিক্স, হিস্ট্রি ও এনক্রিপ্টেড ব্যাকআপ", "Analytics, History & Encrypted Backup"),
                    tr(isBn, "হিটম্যাপ, স্ক্যাম লগ, FTS4 সার্চ ও .lexora ব্যাকআপ", "Heatmap, Scam Logs, FTS4 & Encrypted Backup"),
                    Icons.Rounded.History, palette, accent = palette.emerald
                ) { onOpenSubPage(SubPage.ANALYTICS_HISTORY) }
            }
            item {
                OsNavRow(
                    tr(isBn, "OS থিম, OLED ও বায়োমেট্রিক লক", "OS Themes, OLED & Biometric Lock"),
                    tr(isBn, "Monet, OLED কালো, FLAG_SECURE, স্টেলথ ও ওয়াইপ", "Monet, OLED, screenshot shield, stealth & wipe"),
                    Icons.Rounded.Palette, palette, accent = palette.secondary
                ) { onOpenSubPage(SubPage.THEME_BIOMETRIC) }
            }

            item {
                OsSectionHeader(
                    tr(isBn, "হার্ডওয়্যার গার্ড (সব ব্র্যান্ড: Samsung, Xiaomi, Pixel, OnePlus)", "Hardware Guard (All Brands: Samsung, Xiaomi, Pixel, OnePlus)"),
                    palette,
                    badgeText = if (powerTel.watts > 0.5) "${"%.1f".format(powerTel.watts)}W" else "READY"
                )
                OsBentoCard(palette = palette) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(14.dp))
                            .background(palette.bgDeep.copy(alpha = 0.6f))
                            .border(1.dp, palette.glassBorder, RoundedCornerShape(14.dp))
                            .padding(10.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Icon(Icons.Rounded.Bolt, null, tint = palette.emerald, modifier = Modifier.size(22.dp))
                        Spacer(Modifier.width(8.dp))
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                if (isBn) powerTel.chargingTierBn else powerTel.chargingTierEn,
                                color = palette.textPrimary, fontWeight = FontWeight.Bold, fontSize = 13.sp
                            )
                            val remStr = if (powerTel.remainingMins in 1..480) " • ~${powerTel.remainingMins}m left" else ""
                            Text(
                                "${"%.1f".format(powerTel.watts)}W (${powerTel.currentMa}mA @ ${powerTel.voltageMv}mV)$remStr",
                                color = palette.primary, fontSize = 11.sp, style = TabularTextStyle
                            )
                        }
                        TextButton(onClick = { SamsungHardwareGuard.samplePowerTelemetry(context) }) {
                            Text(tr(isBn, "রিফ্রেশ", "Refresh"), fontSize = 11.sp, color = palette.primary)
                        }
                    }

                    Spacer(Modifier.height(6.dp))
                    OsToggleRow(tr(isBn, "চার্জার কেবল লুজ কানেকশন সতর্কতা", "Loose Charger Cable Detector"), tr(isBn, "বারবার চার্জ ছেড়ে দিলে ভয়েসে সতর্ক করবে", "Alerts if charging flaps 3+ times in 8s"), looseCableOn, palette) {
                        looseCableOn = it; SamsungHardwareGuard.setLooseCableAlertEnabled(context, it)
                    }
                    OsToggleRow(tr(isBn, "ইয়ারফোন / BT লুজ কানেকশন অ্যালার্ট", "Loose Earphone / BT Alert"), tr(isBn, "হেডফোন কানেকশন ঘনঘন ছিন্ন হলে জানাবে", "Alerts on rapid audio disconnect/reconnect"), looseAudioOn, palette) {
                        looseAudioOn = it; SamsungHardwareGuard.setLooseAudioAlertEnabled(context, it)
                    }
                    OsToggleRow(tr(isBn, "রিয়েল-টাইম ফাস্ট চার্জিং ওয়াট ও সময়", "Real-Time Charging Wattage & ETA"), tr(isBn, "চার্জার লাগালে কত ওয়াট ও কত মিনিট লাগবে বলবে", "Speaks W tier & minutes to full charge"), wattAlertOn, palette) {
                        wattAlertOn = it; SamsungHardwareGuard.setChargingWattAlertEnabled(context, it)
                    }
                    OsToggleRow(tr(isBn, "থার্মাল চার্জিং থ্রটল অ্যালার্ট (৪১°C+)", "Thermal Charging Throttle Alert (>41°C)"), tr(isBn, "ফোন গরম হয়ে চার্জিং স্লো হলে সতর্ক করবে", "Warns if heat throttles charging wattage"), throttleAlertOn, palette) {
                        throttleAlertOn = it; SamsungHardwareGuard.setThermalThrottleAlertEnabled(context, it)
                    }

                    HorizontalDivider(color = palette.glassBorder, modifier = Modifier.padding(vertical = 6.dp))
                    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Icon(Icons.Rounded.FlashlightOn, null, tint = Color(0xFFFBBF24), modifier = Modifier.size(16.dp))
                            Spacer(Modifier.width(6.dp))
                            Text(tr(isBn, "টর্চ ব্রাইটনেস ডিমার: $torchPct%", "Torch Brightness: $torchPct%"), color = palette.textPrimary, fontSize = 12.sp, fontWeight = FontWeight.SemiBold, style = TabularTextStyle)
                        }
                        if (torchPct > 0) {
                            TextButton(onClick = { torchPct = 0; SamsungHardwareGuard.setTorchStrengthPct(context, 0) }) {
                                Text("OFF", color = Color(0xFFEF4444), fontSize = 11.sp)
                            }
                        }
                    }
                    OmegaSlider(torchPct.toFloat(), { torchPct = it.toInt(); SamsungHardwareGuard.setTorchStrengthPct(context, torchPct) }, 0f..100f, palette)
                    Text(tr(isBn, "ফ্ল্যাশ লেভেল সাপোর্ট: $maxTorchLevels স্তর", "Hardware Torch Levels: $maxTorchLevels"), color = palette.textSecondary, fontSize = 10.sp)
                }
            }

            item {
                OsSectionHeader(tr(isBn, "ডিভাইস ও কনটেক্সট অটোমেশন", "Device & Context Automation"), palette)
                OsBentoCard(palette = palette) {
                    OsToggleRow(tr(isBn, "Immortal 24/7 Anchor শিল্ড", "Immortal 24/7 Anchor Shield"), tr(isBn, "নোটিফিকেশন শেডে সরাসরি কন্ট্রোল ও হাই প্রাইওরিটি", "Keeps service alive with Shade controls"), immortalOn, palette) {
                        immortalOn = it; prefs.immortalAnchorEnabled = it
                        if (it && prefs.masterSwitch) ImmortalKeepAliveService.start(context)
                        LexoraQuickTileService.requestSync(context)
                    }
                    OsToggleRow(tr(isBn, "লক স্ক্রিন প্রাইভেসি শিল্ড", "Lock-Screen Privacy Shield"), tr(isBn, "ফোন লক থাকলে শুধু নাম বলবে", "Hides body when locked"), lockPrivacy, palette) { lockPrivacy = it; prefs.privacyOnLockScreen = it }
                    OsToggleRow(tr(isBn, "স্ক্রিন অন থাকলে চুপ", "Mute When Screen On"), tr(isBn, "ফোন চালানোর সময় ডিস্টার্ব করবে না", "Silent while screen is active"), muteScreenOn, palette) { muteScreenOn = it; prefs.muteWhenScreenOn = it }
                    OsToggleRow(tr(isBn, "গেমিং / মিডিয়া চললে অটো-সাইলেন্ট", "Auto-Silent During Active Media"), tr(isBn, "ভিডিও বা গান চললে কথা বলবে না", "Pauses voice during music/video"), autoSilentMedia, palette) { autoSilentMedia = it; prefs.autoSilentInMedia = it }
                    OsToggleRow(tr(isBn, "পকেট প্রক্সিমিটি অটো-মিউট", "In-Pocket Proximity Auto-Mute"), tr(isBn, "ফোন পকেটে ঢুকলে অটো চুপ থাকবে", "Mutes when proximity sensor covered"), pocketProx, palette) { pocketProx = it; prefs.pocketProximityMute = it; LexoraListenerService.syncMotionGuard() }
                    OsToggleRow(tr(isBn, "শুধু হেডফোন / ব্লুটুথে পড়বে", "Headphone / Bluetooth Only"), tr(isBn, "স্পিকারে নয়, শুধু ইয়ারফোনে বলবে", "Speaks only on headset/BT"), headphoneOnly, palette) { headphoneOnly = it; prefs.headphoneOnlyMode = it }
                    OsToggleRow(tr(isBn, "শুধু চার্জিং অবস্থায় পড়া", "Speak Only When Charging"), tr(isBn, "ডেস্ক মোড", "Desk speaker mode"), chargingOnly, palette) { chargingOnly = it; prefs.speakingOnlyWhenCharging = it }
                    OsToggleRow(tr(isBn, "ঝাঁকালে থেমে যাবে (Shake-to-Stop)", "Shake-to-Stop Gesture"), tr(isBn, "ফোন ঝাঁকালেই কথা থামবে", "Shake to silence"), shakeStop, palette) { shakeStop = it; prefs.shakeToStop = it }
                    OsToggleRow(tr(isBn, "ফোন উল্টো রাখলে চুপ", "Face-Down Table Mute"), tr(isBn, "উল্টো রাখলেই চুপ হবে", "Mutes face-down"), faceDown, palette) { faceDown = it; prefs.faceDownMute = it }
                    OsToggleRow(tr(isBn, "সিস্টেম DND মেনে চলা", "Respect System DND"), tr(isBn, "DND অন থাকলে চুপ", "Silent during DND"), respectDnd, palette) { respectDnd = it; prefs.respectSystemDnd = it }
                    OsToggleRow(tr(isBn, "রাতের নীরব সময় (১১টা–৬টা)", "Quiet Hours (11PM–6AM)"), tr(isBn, "সকালে আনলকে সামারি শোনাবে", "Morning summary on unlock"), quietHours, palette) { quietHours = it; prefs.quietHoursEnabled = it }

                    Text(tr(isBn, "অ্যাপ কুলডাউন: ${cooldown}s", "Per-App Cooldown: ${cooldown}s"), color = palette.textPrimary, fontSize = 12.sp, style = TabularTextStyle)
                    OmegaSlider(cooldown.toFloat(), { cooldown = it.toInt(); prefs.perAppCooldownSec = cooldown }, 0f..30f, palette)
                }
            }

            item {
                OsSectionHeader(tr(isBn, "টেলিমেট্রি ভয়েস অ্যালার্ট", "Telemetry Voice Alerts"), palette)
                OsBentoCard(palette = palette) {
                    OsToggleRow(tr(isBn, "৮০% ব্যাটারি হেলথ গার্ড", "80% Optimal Battery Health Guard"), tr(isBn, "৮০% হলে চার্জ খোলার অ্যালার্ট দেবে", "Alerts at 80% optimal lithium charge"), batt80Alert, palette) { batt80Alert = it; prefs.battery80HealthAlert = it }
                    OsToggleRow(tr(isBn, "ব্যাটারি লো / ফুল / তাপ সতর্কতা", "Battery Low / Full / Thermal Alerts"), tr(isBn, "১৫% লো, ১০০% ফুল ও ৪৩°C+ গরম হলে বলবে", "Smart thermal & charge alerts"), battAlerts, palette) { battAlerts = it; prefs.announceBatteryAlerts = it }
                    OsToggleRow(tr(isBn, "চার্জার কানেক্ট ও স্পিড সামারি", "Charger Plug & Speed Estimator"), tr(isBn, "কত মিনিটে কত % চার্জ হলো তা বলবে", "Reports charged % & minutes"), chargerAlerts, palette) { chargerAlerts = it; prefs.announceChargerState = it }
                    OsToggleRow(tr(isBn, "ইনকামিং কলার নাম ঘোষণা", "Incoming Caller Name"), tr(isBn, "কল এলে নাম বলে দেবে", "Speaks caller ID"), callerName, palette) { callerName = it; prefs.announceCallerName = it }
                    OsToggleRow(tr(isBn, "মিসড কল রিমাইন্ডার", "Missed Call Reminder"), tr(isBn, "মিসড কল ভয়েসে জানাবে", "Announces missed call"), missedCall, palette) { missedCall = it; prefs.announceMissedCall = it }
                    OsToggleRow(tr(isBn, "নেটওয়ার্ক ও ব্লুটুথ ডিভাইস নাম", "Network & Bluetooth Device Name"), tr(isBn, "ইয়ারবাডের নাম ও Wi-Fi/Data/VPN বলবে", "Announces BT product name & Wi-Fi/VPN"), netAlerts, palette) { netAlerts = it; prefs.announceNetworkChange = it }
                    OsToggleRow(tr(isBn, "রিংগার মোড পরিবর্তন", "Ringer Mode Alert"), tr(isBn, "সাইলেন্ট/ভাইব্রেট বদলালে বলবে", "Speaks ringer switch"), ringerAlerts, palette) { ringerAlerts = it; prefs.announceRingerChange = it }
                    OsToggleRow(tr(isBn, "প্রোফাইল বদলালে ভয়েস কনফার্ম", "Profile Switch Voice Confirmation"), tr(isBn, "প্রোফাইল বদলালে মুখে নিশ্চিত করবে", "Speaks profile change"), profileConfirm, palette) { profileConfirm = it; prefs.profileVoiceConfirm = it }
                }
            }

            item {
                OsSectionHeader(tr(isBn, "নির্মাতা", "Creator"), palette, badgeText = "NAHIM")
                OsBentoCard(palette = palette) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        LexoraLogo(palette = palette, sizeDp = 46.dp)
                        Spacer(Modifier.width(12.dp))
                        Column {
                            Text("NAHIM", color = palette.textPrimary, fontSize = 18.sp, fontWeight = FontWeight.ExtraBold, letterSpacing = 1.sp)
                            Text(
                                tr(isBn, "প্রতিষ্ঠাতা ও প্রধান ডেভেলপার • Lexora", "Founder & Lead Developer • Lexora"),
                                color = palette.primary, fontSize = 11.sp, fontWeight = FontWeight.SemiBold
                            )
                        }
                    }
                    Spacer(Modifier.height(8.dp))
                    Text(
                        tr(
                            isBn,
                            "Lexora Prism একটি সম্পূর্ণ অফলাইন, প্রাইভেসি-ফার্স্ট স্মার্ট অ্যাসিস্ট্যান্ট — NAHIM দ্বারা ডিজাইন ও ইঞ্জিনিয়ার্ড।",
                            "Lexora Prism is a fully offline, privacy-first smart assistant — designed and engineered by NAHIM."
                        ),
                        color = palette.textSecondary, fontSize = 11.sp
                    )
                    Spacer(Modifier.height(6.dp))
                    Text("Version ${LexoraPrefs.VERSION_TAG}", color = palette.textSecondary, fontSize = 10.sp, style = TabularTextStyle)
                }
            }
        }
    }
}

@Composable
private fun CoreSetupStepRow(title: String, ok: Boolean, palette: LexoraPalette, onFix: () -> Unit) {
    Row(modifier = Modifier.fillMaxWidth().padding(vertical = 2.dp), verticalAlignment = Alignment.CenterVertically) {
        Icon(if (ok) Icons.Rounded.CheckCircle else Icons.Rounded.Warning, null, tint = if (ok) palette.emerald else Color(0xFFF59E0B), modifier = Modifier.size(16.dp))
        Spacer(Modifier.width(8.dp))
        Text(title, color = palette.textPrimary, fontSize = 12.sp, modifier = Modifier.weight(1f))
        TextButton(onClick = onFix) {
            Text(if (ok) "OK" else "Enable", color = if (ok) palette.emerald else palette.primary, fontWeight = FontWeight.Bold, fontSize = 11.sp)
        }
    }
}

@Composable
private fun CoreControlTileButton(
    icon: ImageVector,
    label: String,
    active: Boolean,
    palette: LexoraPalette,
    modifier: Modifier = Modifier,
    onClick: () -> Unit
) {
    Column(
        modifier = modifier
            .clip(RoundedCornerShape(18.dp))
            .background(if (active) palette.primary.copy(alpha = 0.24f) else palette.glassSurface)
            .border(1.dp, if (active) palette.primary else palette.glassBorder, RoundedCornerShape(18.dp))
            .clickable(onClick = onClick)
            .padding(vertical = 12.dp, horizontal = 6.dp),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Icon(icon, null, tint = if (active) palette.primary else palette.textPrimary, modifier = Modifier.size(20.dp))
        Spacer(Modifier.height(4.dp))
        Text(label, color = palette.textPrimary, fontSize = 11.sp, fontWeight = FontWeight.Bold, maxLines = 1)
    }
}
