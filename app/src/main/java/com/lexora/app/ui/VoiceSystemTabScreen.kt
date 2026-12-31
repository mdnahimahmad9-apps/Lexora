package com.lexora.app.ui

import android.Manifest
import android.annotation.SuppressLint
import android.bluetooth.BluetoothManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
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
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.ui.draw.clip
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
import androidx.compose.material.icons.rounded.Bluetooth
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.DirectionsCar
import androidx.compose.material.icons.rounded.Fingerprint
import androidx.compose.material.icons.rounded.Mic
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.RecordVoiceOver
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import com.lexora.app.data.LexoraPrefs
import com.lexora.app.data.MediaBehavior
import com.lexora.app.engine.LexoraStateHub
import com.lexora.app.engine.ChimeStyle
import com.lexora.app.engine.MasterAudioPipeline
import com.lexora.app.engine.StudioChimeEngine
import com.lexora.app.service.LexoraVoiceWakeService
import com.lexora.app.voice.OwnerVoiceBiometricEngine
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.math.abs

@Composable
fun VoiceSystemTabScreen(
    prefs: LexoraPrefs,
    palette: LexoraPalette,
    isBn: Boolean,
    tts: TextToSpeech?,
    onOpenSubPage: (SubPage) -> Unit
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val telemetry by LexoraStateHub.telemetry.collectAsStateWithLifecycle()

    var speechRate by remember { mutableFloatStateOf(prefs.speechRate) }
    var speechPitch by remember { mutableFloatStateOf(prefs.speechPitch) }
    var repeatCount by remember { mutableIntStateOf(prefs.repeatUrgentCount) }
    var turboSpeed by remember { mutableStateOf(prefs.turboSpeedLongText) }
    var adaptiveSpeed by remember { mutableStateOf(prefs.adaptiveSpeedLongText) }
    var catSpeed by remember { mutableStateOf(prefs.categorySpeedOverride) }
    var natPauses by remember { mutableStateOf(prefs.naturalPunctuationPauses) }
    var chimeStyle by remember { mutableStateOf(prefs.chimeStyle) }
    var catChimes by remember { mutableStateOf(prefs.categoryChimesEnabled) }
    var hapticAlerts by remember { mutableStateOf(prefs.hapticAlertsEnabled) }
    var mediaBehavior by remember { mutableStateOf(prefs.mediaBehavior) }
    var useSystemBanglaVoice by remember { mutableStateOf(prefs.useSystemBanglaVoice) }

    // Voice Biometrics State
    var bioLockOn by remember { mutableStateOf(OwnerVoiceBiometricEngine.isVoiceLockEnabled(context)) }
    var bioCount by remember { mutableIntStateOf(OwnerVoiceBiometricEngine.getEnrolledCount(context)) }
    var bioThreshold by remember { mutableFloatStateOf(OwnerVoiceBiometricEngine.getVerificationThreshold(context)) }
    var isEnrollingBio by remember { mutableStateOf(false) }

    // Hands-Free & BT Auto-Profile State
    var handsFreeOn by remember { mutableStateOf(prefs.handsFreeReplyEnabled) }
    var handsFreeVoice by remember { mutableStateOf(prefs.handsFreeVoiceDictation) }
    var quickReplyText by remember { mutableStateOf(prefs.defaultQuickReply) }
    var autoReplyDriving by remember { mutableStateOf(prefs.autoReplyInDrivingMode) }
    var drivingAutoMsg by remember { mutableStateOf(prefs.drivingAutoReplyMessage) }
    var btAutoProfile by remember { mutableStateOf(prefs.btAutoProfileEnabled) }
    var btRidingDev by remember { mutableStateOf(prefs.btRidingDeviceName) }
    var btDrivingDev by remember { mutableStateOf(prefs.btDrivingDeviceName) }
    var pairedBtNames by remember { mutableStateOf<List<String>>(emptyList()) }

    val loadPairedDevices: () -> Unit = {
        val hasBt = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            ContextCompat.checkSelfPermission(context, Manifest.permission.BLUETOOTH_CONNECT) == PackageManager.PERMISSION_GRANTED
        } else true
        if (hasBt) {
            pairedBtNames = runCatching {
                val bm = context.getSystemService(Context.BLUETOOTH_SERVICE) as BluetoothManager
                bm.adapter?.bondedDevices?.mapNotNull { it.name?.trim() }?.filter { it.isNotEmpty() }?.distinct()?.sorted().orEmpty()
            }.getOrDefault(emptyList())
        }
    }

    LaunchedEffect(Unit) { loadPairedDevices() }

    val permLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        loadPairedDevices()
        Toast.makeText(context, tr(isBn, "মাইক ও ব্লুটুথ পারমিশন আপডেট হয়েছে", "Mic & BT permissions updated"), Toast.LENGTH_SHORT).show()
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
                    LexoraLogo(palette = palette, sizeDp = 38.dp)
                    Spacer(Modifier.width(10.dp))
                    Column {
                        Text(tr(isBn, "ভয়েস স্টুডিও", "Voice Studio"), color = palette.textPrimary, fontSize = 20.sp, fontWeight = FontWeight.ExtraBold)
                        Text(telemetry.ttsEnginePkg, color = palette.primary, fontSize = 11.sp, fontWeight = FontWeight.SemiBold)
                    }
                }
                Button(
                    onClick = {
                        StudioChimeEngine.playChime(chimeStyle, prefs)
                        com.lexora.app.voice.SmartMultilingualVoiceEngine.speak(
                            context = context,
                            tts = tts,
                            text = if (isBn) "নেক্সোরা ভয়েস স্টুডিও টেস্ট সফল হয়েছে।" else "Lexora Voice Studio ready.",
                            prefs = prefs,
                            priority = com.lexora.app.voice.SpeakPriority.URGENT
                        )
                    },
                    colors = ButtonDefaults.buttonColors(containerColor = palette.primary, contentColor = palette.bgDeep),
                    shape = RoundedCornerShape(50)
                ) {
                    Icon(Icons.Rounded.PlayArrow, null, modifier = Modifier.size(16.dp))
                    Spacer(Modifier.width(4.dp))
                    Text(tr(isBn, "টেস্ট", "Test"), fontWeight = FontWeight.Bold, fontSize = 11.sp)
                }
            }
        }

        // Bangla-Only Voice Switch (ON = Phone System Voice / Male, OFF = Built-in Female Bangla)
        item {
            OsSectionHeader(
                tr(isBn, "বাংলা ভয়েস সিস্টেম", "Bangla Voice System"),
                palette,
                badgeText = if (useSystemBanglaVoice) "SYSTEM" else "FEMALE"
            )
            OsBentoCard(palette = palette) {
                OsToggleRow(
                    tr(isBn, "বাংলার জন্য ফোনের সিস্টেম ভয়েস (Male)", "Use Phone System Voice for Bangla"),
                    tr(
                        isBn,
                        "অন থাকলে শুধু বাংলা পড়তে ফোনের সিস্টেম ভয়েস চলবে; অফ থাকলে অ্যাপের ইন-বিল্ড বাংলা ফিমেল ভয়েস চলবে। অন্য সব ভাষা ফোনের সিস্টেম ভয়েসেই চলবে।",
                        "ON: uses phone System TTS for Bangla. OFF: uses built-in female Bangla voice. All other languages follow System TTS."
                    ),
                    useSystemBanglaVoice,
                    palette
                ) { enabled ->
                    useSystemBanglaVoice = enabled
                    prefs.useSystemBanglaVoice = enabled
                }

                Spacer(Modifier.height(10.dp))
                var arabicTarget by remember { mutableStateOf(prefs.arabicTtsTarget) }
                Text(
                    tr(isBn, "আরবি লেখা কোন ভয়েসে পড়বে?", "Arabic Text Voice Target"),
                    color = palette.textPrimary,
                    fontSize = 12.sp,
                    fontWeight = FontWeight.Bold
                )
                Spacer(Modifier.height(6.dp))
                Row(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    listOf(
                        "ar" to tr(isBn, "আরবি / সিস্টেম", "Arabic / System"),
                        "en" to tr(isBn, "ইংরেজি মডেল", "English Model"),
                        "bn" to tr(isBn, "বাংলা মডেল", "Bangla Model")
                    ).forEach { (key, label) ->
                        val selected = arabicTarget == key
                        Box(
                            modifier = Modifier
                                .weight(1f)
                                .clip(RoundedCornerShape(12.dp))
                                .background(if (selected) palette.primary else palette.glassSurface)
                                .border(1.dp, if (selected) palette.primary else palette.glassBorder, RoundedCornerShape(12.dp))
                                .clickable {
                                    arabicTarget = key
                                    prefs.arabicTtsTarget = key
                                }
                                .padding(vertical = 8.dp, horizontal = 6.dp),
                            contentAlignment = Alignment.Center
                        ) {
                            Text(
                                label,
                                color = if (selected) palette.bgDeep else palette.textPrimary,
                                fontSize = 11.sp,
                                fontWeight = FontWeight.Bold,
                                maxLines = 1
                            )
                        }
                    }
                }
            }
        }

        // 1. Owner Voice Biometrics (3D-Speaker ERes2Net)
        item {
            OsSectionHeader(
                tr(isBn, "মালিকের কণ্ঠস্বর লক (Voice Biometrics)", "Owner Voice Biometrics (3D-Speaker)"),
                palette,
                badgeText = if (bioLockOn) "LOCKED" else "$bioCount/3"
            )
            OsBentoCard(palette = palette) {
                OsToggleRow(
                    tr(isBn, "শুধুমাত্র আমার কণ্ঠস্বর চিনবে", "Verify Owner Voice Before Wake"),
                    tr(isBn, "বাইরের মানুষ বা রেকর্ড করা অডিও ওয়েক-ওয়ার্ড ট্রিগার করতে পারবে না", "Blocks unauthorized voices & playback spoofs"),
                    bioLockOn, palette
                ) { wantOn ->
                    if (wantOn && bioCount == 0) {
                        Toast.makeText(context, tr(isBn, "প্রথমে নিচে আপনার কণ্ঠের স্যাম্পল রেকর্ড করুন", "Enroll at least 1 voice sample first"), Toast.LENGTH_SHORT).show()
                    } else {
                        bioLockOn = wantOn
                        OwnerVoiceBiometricEngine.setVoiceLockEnabled(context, wantOn)
                    }
                }

                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                    Button(
                        enabled = !isEnrollingBio,
                        onClick = {
                            if (ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
                                permLauncher.launch(arrayOf(Manifest.permission.RECORD_AUDIO))
                                return@Button
                            }
                            isEnrollingBio = true
                            scope.launch {
                                val ok = recordAndEnrollBioSample(context)
                                isEnrollingBio = false
                                bioCount = OwnerVoiceBiometricEngine.getEnrolledCount(context)
                                Toast.makeText(
                                    context,
                                    if (ok) tr(isBn, "আপনার কণ্ঠ এনরোল হয়েছে ($bioCount/3)!", "Voice print enrolled ($bioCount/3)!")
                                    else tr(isBn, "স্পষ্ট শোনা যায়নি, আবার ২ সেকেন্ড বলুন", "Speak clearly for 2s and retry"),
                                    Toast.LENGTH_SHORT
                                ).show()
                            }
                        },
                        colors = ButtonDefaults.buttonColors(containerColor = palette.primary, contentColor = palette.bgDeep),
                        shape = RoundedCornerShape(14.dp),
                        modifier = Modifier.weight(1f)
                    ) {
                        Icon(Icons.Rounded.Fingerprint, null, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(6.dp))
                        Text(
                            if (isEnrollingBio) tr(isBn, "বলুন (২.২s)...", "Speak (2.2s)...")
                            else tr(isBn, "কণ্ঠ এনরোল ($bioCount/3)", "Enroll Voice ($bioCount/3)"),
                            fontWeight = FontWeight.Bold, fontSize = 12.sp
                        )
                    }
                    if (bioCount > 0) {
                        IconButton(onClick = {
                            OwnerVoiceBiometricEngine.clearEnrollment(context)
                            bioCount = 0
                            bioLockOn = false
                        }) {
                            Icon(Icons.Rounded.Delete, null, tint = Color(0xFFEF4444))
                        }
                    }
                }

                Spacer(Modifier.height(6.dp))
                Text(tr(isBn, "ভয়েস ম্যাচ স্ট্রিক্টনেস", "Voice Match Strictness"), color = palette.textSecondary, fontSize = 11.sp)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    listOf(0.65f to tr(isBn, "স্ট্রিক্ট", "Strict"), 0.56f to tr(isBn, "ব্যালেন্সড", "Balanced"), 0.48f to tr(isBn, "সহজ", "Relaxed")).forEach { (thr, lbl) ->
                        FilterChip(
                            selected = abs(bioThreshold - thr) < 0.03f,
                            onClick = { bioThreshold = thr; OwnerVoiceBiometricEngine.setVerificationThreshold(context, thr) },
                            label = { Text(lbl, fontSize = 11.sp) }
                        )
                    }
                }
            }
        }

        // 2. Speech Rate & Pitch
        item {
            OsSectionHeader(tr(isBn, "স্পিচ গতি ও পিচ", "Speech Rate & Pitch"), palette)
            OsBentoCard(palette = palette) {
                Text(tr(isBn, "গতি (Speed): ${"%.1f".format(speechRate)}x", "Speed: ${"%.1f".format(speechRate)}x"), color = palette.textPrimary, fontSize = 12.sp, style = TabularTextStyle)
                OmegaSlider(speechRate, { speechRate = it; prefs.speechRate = it }, 0.5f..2.0f, palette)

                Text(tr(isBn, "পিচ (Pitch): ${"%.1f".format(speechPitch)}", "Pitch: ${"%.1f".format(speechPitch)}"), color = palette.textPrimary, fontSize = 12.sp, style = TabularTextStyle)
                OmegaSlider(speechPitch, { speechPitch = it; prefs.speechPitch = it }, 0.6f..1.6f, palette)

                Text(tr(isBn, "VIP রিপিট সংখ্যা: ${repeatCount}x", "Urgent VIP Repeat: ${repeatCount}x"), color = palette.textPrimary, fontSize = 12.sp, style = TabularTextStyle)
                OmegaSlider(repeatCount.toFloat(), { repeatCount = it.toInt(); prefs.repeatUrgentCount = repeatCount }, 1f..3f, palette)

                OsToggleRow(tr(isBn, "টার্বো রিড মোড (২.৫x দ্রুত)", "Turbo Read Mode (Up to 2.5x)"), tr(isBn, "বড় প্যারাগ্রাফ দ্রুত পড়বে", "Reads long articles rapidly"), turboSpeed, palette) { turboSpeed = it; prefs.turboSpeedLongText = it }
                OsToggleRow(tr(isBn, "অ্যাডাপ্টিভ লং-টেক্সট স্পিড", "Adaptive Long-Text Speed"), tr(isBn, "লম্বা মেসেজে সামান্য গতি বাড়াবে", "Mild speed boost on long texts"), adaptiveSpeed, palette) { adaptiveSpeed = it; prefs.adaptiveSpeedLongText = it }
                OsToggleRow(tr(isBn, "ক্যাটাগরি অনুযায়ী স্পিড", "Per-Category Speed Override"), tr(isBn, "বিকাশ/OTP ধীরে এবং সাধারণ মেসেজ দ্রুত পড়বে", "Finance slower, general faster"), catSpeed, palette) { catSpeed = it; prefs.categorySpeedOverride = it }
                OsToggleRow(tr(isBn, "স্বাভাবিক বিরতি ও কণ্ঠস্বর", "Natural Breath Pauses"), tr(isBn, "দাঁড়ি/কমার পর স্পষ্ট বিরতি", "Clean sentence pauses"), natPauses, palette) { natPauses = it; prefs.naturalPunctuationPauses = it }
            }
        }

        // 3. 10-Chime Acoustic Deck & Focus Routing
        item {
            OsSectionHeader(tr(isBn, "১০টি ৪৮kHz চিম ও ফোকাস বিহেভিয়ার", "10 Studio Chimes & Focus Behavior"), palette)
            OsBentoCard(palette = palette) {
                Row(modifier = Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    ChimeStyle.entries.forEach { style ->
                        FilterChip(
                            selected = chimeStyle == style,
                            onClick = {
                                chimeStyle = style; prefs.chimeStyle = style
                                StudioChimeEngine.playChime(style, prefs)
                            },
                            label = { Text(style.name.replace("_", " "), fontSize = 11.sp) }
                        )
                    }
                }
                OsToggleRow(tr(isBn, "ক্যাটাগরি অনুযায়ী আলাদা চিম", "Category-Adaptive Auto Chimes"), tr(isBn, "Finance, VIP ও Security-তে আলাদা টোন বাজবে", "Distinct chime per alert type"), catChimes, palette) { catChimes = it; prefs.categoryChimesEnabled = it }
                OsToggleRow(tr(isBn, "মোর্স-কোড ট্যাকটাইল ভাইব্রেশন", "Category Tactile Morse Haptics"), tr(isBn, "VIP ও বিকাশ মেসেজে আলাদা ভাইব্রেশন প্যাটার্ন", "Custom vibration pattern per category"), hapticAlerts, palette) { hapticAlerts = it; prefs.hapticAlertsEnabled = it }

                Spacer(Modifier.height(4.dp))
                Text(tr(isBn, "মিডিয়া ফোকাস মোড", "Media Focus Behavior"), color = palette.primary, fontSize = 12.sp, fontWeight = FontWeight.Bold)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    MediaBehavior.entries.forEach { mb ->
                        FilterChip(selected = mediaBehavior == mb, onClick = { mediaBehavior = mb; prefs.mediaBehavior = mb }, label = { Text(mb.name, fontSize = 11.sp) })
                    }
                }
            }
        }

        // 4. Hands-Free Voice Reply & Bluetooth Auto-Profile
        item {
            OsSectionHeader(tr(isBn, "হ্যান্ডস-ফ্রি রিপ্লাই ও ব্লুটুথ অটো-প্রোফাইল", "Hands-Free Reply & BT Auto-Profile"), palette)
            OsBentoCard(palette = palette) {
                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                    OutlinedButton(
                        onClick = {
                            val list = mutableListOf(Manifest.permission.RECORD_AUDIO)
                            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) list.add(Manifest.permission.BLUETOOTH_CONNECT)
                            permLauncher.launch(list.toTypedArray())
                        },
                        shape = RoundedCornerShape(50)
                    ) {
                        Icon(Icons.Rounded.Mic, null, tint = palette.primary, modifier = Modifier.size(14.dp))
                        Spacer(Modifier.width(4.dp))
                        Text(tr(isBn, "মাইক ও BT পারমিশন", "Mic & BT Perms"), fontSize = 11.sp, color = palette.primary)
                    }
                }

                OsToggleRow(tr(isBn, "হ্যান্ডস-ফ্রি ভয়েস রিপ্লাই ও কমান্ড", "Hands-Free Voice Reply & Commands"), tr(isBn, "ইয়ারবাডে ৩ ট্যাপে ভয়েস রিপ্লাই বা 'finance'/'replay'/'mute' চলবে", "Triple-tap headset for reply or offline commands"), handsFreeOn, palette) { handsFreeOn = it; prefs.handsFreeReplyEnabled = it }
                OsToggleRow(tr(isBn, "অফলাইন মাইক ডিক্টেশন", "Offline Voice Dictation"), tr(isBn, "বন্ধ থাকলে ডিফল্ট রিপ্লাই সরাসরি পাঠাবে", "OFF sends default quick text automatically"), handsFreeVoice, palette) { handsFreeVoice = it; prefs.handsFreeVoiceDictation = it }

                OutlinedTextField(
                    value = quickReplyText,
                    onValueChange = { quickReplyText = it; prefs.defaultQuickReply = it },
                    label = { Text(tr(isBn, "ডিফল্ট কুইক রিপ্লাই", "Default Quick Reply")) },
                    modifier = Modifier.fillMaxWidth(),
                    singleLine = true,
                    shape = RoundedCornerShape(12.dp)
                )

                HorizontalDivider(color = palette.glassBorder, modifier = Modifier.padding(vertical = 8.dp))

                OsToggleRow(tr(isBn, "ড্রাইভিং/রাইডিং মোডে সেফ অটো-রিপ্লাই", "Safe Driving/Riding Auto-Responder"), tr(isBn, "৩০ মিনিটে ১ বার ব্যক্তিগত মেসেজে অটো উত্তর দেবে", "Sends 1 safe reply per sender every 30m"), autoReplyDriving, palette) { autoReplyDriving = it; prefs.autoReplyInDrivingMode = it }
                if (autoReplyDriving) {
                    OutlinedTextField(
                        value = drivingAutoMsg,
                        onValueChange = { drivingAutoMsg = it; prefs.drivingAutoReplyMessage = it },
                        label = { Text(tr(isBn, "অটো-রিপ্লাই মেসেজ", "Driving Auto-Reply Message")) },
                        modifier = Modifier.fillMaxWidth(),
                        singleLine = true,
                        shape = RoundedCornerShape(12.dp)
                    )
                }

                HorizontalDivider(color = palette.glassBorder, modifier = Modifier.padding(vertical = 8.dp))

                OsToggleRow(tr(isBn, "ব্লুটুথ অটো-প্রোফাইল সুইচ", "Bluetooth Auto-Profile Switch"), tr(isBn, "হেলমেট/গাড়ির BT কানেক্ট হলে অটো প্রোফাইল বদলাবে", "Auto switches Riding/Driving on BT connect"), btAutoProfile, palette) { btAutoProfile = it; prefs.btAutoProfileEnabled = it }
                OutlinedTextField(
                    value = btRidingDev,
                    onValueChange = { btRidingDev = it; prefs.btRidingDeviceName = it },
                    label = { Text(tr(isBn, "রাইডিং BT ফিল্টার (CSV)", "Riding BT Device Filter")) },
                    leadingIcon = { Icon(Icons.Rounded.Bluetooth, null, tint = palette.primary) },
                    modifier = Modifier.fillMaxWidth(),
                    singleLine = true,
                    shape = RoundedCornerShape(12.dp)
                )
                Spacer(Modifier.height(6.dp))
                OutlinedTextField(
                    value = btDrivingDev,
                    onValueChange = { btDrivingDev = it; prefs.btDrivingDeviceName = it },
                    label = { Text(tr(isBn, "ড্রাইভিং BT ফিল্টার (CSV)", "Driving / Car BT Filter")) },
                    leadingIcon = { Icon(Icons.Rounded.DirectionsCar, null, tint = palette.secondary) },
                    modifier = Modifier.fillMaxWidth(),
                    singleLine = true,
                    shape = RoundedCornerShape(12.dp)
                )

                if (pairedBtNames.isNotEmpty()) {
                    Spacer(Modifier.height(6.dp))
                    Text(tr(isBn, "পেয়ার্ড ডিভাইস (ট্যাপ করে Riding-এ দিন):", "Paired Devices (Tap to add to Riding):"), color = palette.primary, fontSize = 11.sp, fontWeight = FontWeight.Bold)
                    Row(modifier = Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        pairedBtNames.forEach { devName ->
                            val isRiding = btRidingDev.contains(devName, ignoreCase = true)
                            FilterChip(
                                selected = isRiding,
                                onClick = {
                                    val next = if (btRidingDev.isBlank()) devName else if (isRiding) btRidingDev else "$btRidingDev, $devName"
                                    btRidingDev = next
                                    prefs.btRidingDeviceName = next
                                },
                                label = { Text(devName, fontSize = 10.sp) }
                            )
                        }
                    }
                }
            }
        }
    }
}

@SuppressLint("MissingPermission")
private suspend fun recordAndEnrollBioSample(context: Context): Boolean = withContext(Dispatchers.IO) {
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
        OwnerVoiceBiometricEngine.enrollOwnerVoice(context, actual)
    } catch (_: Throwable) {
        false
    } finally {
        runCatching { recorder?.stop() }
        runCatching { recorder?.release() }
        LexoraVoiceWakeService.setTrainingPause(false)
    }
}
