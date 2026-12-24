package com.lexora.app.ui

import android.Manifest
import android.app.admin.DevicePolicyManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.Canvas as AndroidCanvas
import android.graphics.drawable.BitmapDrawable
import android.net.Uri
import android.provider.Settings
import android.speech.tts.TextToSpeech
import android.telephony.SubscriptionManager
import android.text.TextUtils
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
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
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.CameraAlt
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.NotificationsOff
import androidx.compose.material.icons.rounded.Phone
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.Security
import androidx.compose.material.icons.rounded.Sms
import androidx.compose.material.icons.rounded.VerifiedUser
import androidx.compose.material.icons.rounded.Warning
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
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
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import com.lexora.app.data.LexoraDatabase
import com.lexora.app.data.LexoraPrefs
import com.lexora.app.data.ReadMode
import com.lexora.app.engine.AdvancedTextProcessor
import com.lexora.app.engine.MasterAudioPipeline
import com.lexora.app.engine.NanoAvailability
import com.lexora.app.engine.NanoCognitiveEngine
import com.lexora.app.engine.StudioChimeEngine
import com.lexora.app.engine.nanoAiEnabled
import com.lexora.app.receiver.LexoraDeviceAdminReceiver
import com.lexora.app.security.AntiTheftManager
import com.lexora.app.security.LexoraHardwareCrypto
import com.lexora.app.security.DirectBootSecurityCore
import com.lexora.app.security.IntruderCameraCapture
import com.lexora.app.service.LexoraListenerService
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

@Composable
fun CognitiveBrainScreen(
    prefs: LexoraPrefs,
    palette: LexoraPalette,
    isBn: Boolean,
    tts: TextToSpeech?
) {
    var subMode by remember { mutableIntStateOf(0) }

    Column(modifier = Modifier.fillMaxSize().statusBarsPadding().padding(horizontal = 16.dp)) {
        Spacer(Modifier.height(8.dp))
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(18.dp))
                .background(palette.glassSurface)
                .border(1.dp, palette.glassBorder, RoundedCornerShape(18.dp))
                .padding(4.dp),
            horizontalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            listOf(
                0 to tr(isBn, "অফলাইন ব্রেইন ও স্ক্যাম শিল্ড", "Offline Brain & Scam Shield"),
                1 to tr(isBn, "অ্যাপ ম্যাট্রিক্স ও রুলস", "App Matrix & Rules")
            ).forEach { (idx, title) ->
                val sel = subMode == idx
                Box(
                    modifier = Modifier
                        .weight(1f)
                        .clip(RoundedCornerShape(14.dp))
                        .background(if (sel) palette.primary.copy(alpha = 0.25f) else Color.Transparent)
                        .clickable { subMode = idx }
                        .padding(vertical = 10.dp),
                    contentAlignment = Alignment.Center
                ) {
                    Text(title, color = if (sel) palette.primary else palette.textSecondary, fontWeight = FontWeight.Bold, fontSize = 12.sp)
                }
            }
        }
        Spacer(Modifier.height(10.dp))

        if (subMode == 0) {
            NeuralTextBrainView(prefs, palette, isBn, tts)
        } else {
            AppMatrixView(prefs, palette, isBn)
        }
    }
}

@Composable
private fun NeuralTextBrainView(prefs: LexoraPrefs, palette: LexoraPalette, isBn: Boolean, tts: TextToSpeech?) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()

    var nanoOn by remember { mutableStateOf(prefs.nanoAiEnabled) }
    var nanoStatus by remember { mutableStateOf(NanoAvailability.UNAVAILABLE) }
    var nanoStatusMsg by remember { mutableStateOf("") }
    var nanoSummaryOut by remember { mutableStateOf("") }
    var nanoReplyChips by remember { mutableStateOf<List<String>>(emptyList()) }
    var isNanoBusy by remember { mutableStateOf(false) }

    LaunchedEffect(Unit) {
        nanoStatus = NanoCognitiveEngine.checkAvailability()
    }

    var part1 by remember { mutableStateOf(prefs.globalPart1) }
    var part2 by remember { mutableStateOf(prefs.globalPart2) }
    var signOff by remember { mutableStateOf(prefs.dynamicSignOffText) }
    var readMode by remember { mutableStateOf(prefs.readMode) }
    var sampleSender by remember { mutableStateOf("") }
    var sampleBody by remember { mutableStateOf("") }
    var sandboxResultBadge by remember { mutableStateOf("") }
    var sandboxIsScam by remember { mutableStateOf(false) }

    var promoFilter by remember { mutableStateOf(prefs.smartPromoFilterEnabled) }
    var priorityMin by remember { mutableIntStateOf(prefs.priorityThreshold) }
    var crossDedupe by remember { mutableStateOf(prefs.crossAppDedupeEnabled) }
    var convoMem by remember { mutableStateOf(prefs.conversationMemoryEnabled) }
    var finParser by remember { mutableStateOf(prefs.smartFinancialParser) }
    var grpSep by remember { mutableStateOf(prefs.groupChatSeparate) }
    var burstSum by remember { mutableStateOf(prefs.burstSummarizerEnabled) }
    var banglishBridge by remember { mutableStateOf(prefs.banglishBridgeEnabled) }
    var emojiMeaning by remember { mutableStateOf(prefs.emojiMeaningMode) }
    var skipSilent by remember { mutableStateOf(prefs.skipSilentNotifications) }
    var dynGreeting by remember { mutableStateOf(prefs.dynamicGreetingEnabled) }
    var cleanUrls by remember { mutableStateOf(prefs.cleanUrls) }
    var cleanEmoji by remember { mutableStateOf(prefs.cleanEmojis) }
    var hideOtp by remember { mutableStateOf(prefs.hideOtpMessages) }
    var digitMode by remember { mutableStateOf(prefs.digitByDigitNumbers) }
    var abbr by remember { mutableStateOf(prefs.expandAbbreviations) }
    var timestamp by remember { mutableStateOf(prefs.includeTimestamp) }
    var senderRate by remember { mutableIntStateOf(prefs.senderRateLimitSec) }

    var vipWords by remember { mutableStateOf(prefs.vipKeywordsRaw) }
    var spotlightWords by remember { mutableStateOf(prefs.spotlightKeywordsRaw) }
    var blackWords by remember { mutableStateOf(prefs.blacklistWordsRaw) }
    var regexSkip by remember { mutableStateOf(prefs.customRegexSkip) }
    var mutedCats by remember { mutableStateOf(prefs.getMutedCategories()) }

    var dictMap by remember { mutableStateOf(prefs.getPronunciationMap().toMap()) }
    var newKey by remember { mutableStateOf("") }
    var newVal by remember { mutableStateOf("") }

    LazyColumn(
        contentPadding = PaddingValues(bottom = 18.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        item {
            OsSectionHeader(tr(isBn, "অন-ডিভাইস ব্রেইন ও ঐচ্ছিক Gemini Nano", "Offline Brain & Optional AICore NPU"), palette)
            OsBentoCard(palette = palette) {
                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        when (nanoStatus) {
                            NanoAvailability.READY -> tr(isBn, "NPU স্ট্যাটাস: Gemini Nano রেডি", "NPU Status: Gemini Nano Ready")
                            NanoAvailability.DOWNLOADABLE -> tr(isBn, "NPU স্ট্যাটাস: AICore ডাউনলোডযোগ্য", "NPU Status: Ready to Download")
                            NanoAvailability.DOWNLOADING -> tr(isBn, "ডাউনলোড চলছে...", "Downloading via AICore...")
                            NanoAvailability.UNAVAILABLE -> tr(isBn, "১০০% অফলাইন ডিটারমিনিস্টিক ইঞ্জিন সচল", "100% Offline Deterministic Engine Active")
                        },
                        color = when (nanoStatus) {
                            NanoAvailability.READY -> palette.emerald
                            NanoAvailability.DOWNLOADABLE, NanoAvailability.DOWNLOADING -> Color(0xFFFBBF24)
                            NanoAvailability.UNAVAILABLE -> palette.primary
                        },
                        fontWeight = FontWeight.Bold,
                        fontSize = 12.sp
                    )
                    if (nanoStatus == NanoAvailability.DOWNLOADABLE) {
                        FilledTonalButton(
                            onClick = {
                                scope.launch {
                                    NanoCognitiveEngine.downloadNanoModel { nanoStatusMsg = it }
                                    nanoStatus = NanoCognitiveEngine.checkAvailability()
                                }
                            },
                            shape = RoundedCornerShape(50)
                        ) {
                            Text(tr(isBn, "ডাউনলোড", "Download"), fontSize = 11.sp)
                        }
                    }
                }
                if (nanoStatusMsg.isNotEmpty()) {
                    Text(nanoStatusMsg, color = palette.primary, fontSize = 11.sp)
                }
                OsToggleRow(
                    tr(isBn, "AICore Gemini Nano বোনাস (১০০% অফলাইন)", "Optional On-Device Gemini Nano"),
                    tr(isBn, "থাকলে NPU ব্যবহার করবে, না থাকলেও অফলাইন ইঞ্জিন ১০০% কাজ করবে", "Core works 100% offline even without NPU"),
                    nanoOn, palette
                ) { nanoOn = it; prefs.nanoAiEnabled = it }
            }
        }

        item {
            OsSectionHeader(tr(isBn, "২-পার্ট টেমপ্লেট, স্ক্যাম ও স্যান্ডবক্স স্টুডিও", "2-Part Template, Scam & Sandbox"), palette)
            OsBentoCard(palette = palette) {
                Row(modifier = Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    FilterChip(selected = readMode == ReadMode.TITLE_ONLY, onClick = { readMode = ReadMode.TITLE_ONLY; prefs.readMode = readMode }, label = { Text(tr(isBn, "শুধু নাম", "Name Only")) })
                    FilterChip(selected = readMode == ReadMode.SMART_SUMMARY, onClick = { readMode = ReadMode.SMART_SUMMARY; prefs.readMode = readMode }, label = { Text(tr(isBn, "স্মার্ট সামারি", "Summary")) })
                    FilterChip(selected = readMode == ReadMode.FULL_MESSAGE, onClick = { readMode = ReadMode.FULL_MESSAGE; prefs.readMode = readMode }, label = { Text(tr(isBn, "সম্পূর্ণ", "Full")) })
                }
                Spacer(Modifier.height(8.dp))
                OutlinedTextField(value = part1, onValueChange = { part1 = it; prefs.globalPart1 = it }, label = { Text(tr(isBn, "১ম অংশ (নামের আগে)", "Part 1 (Before Name)")) }, modifier = Modifier.fillMaxWidth(), singleLine = true, shape = RoundedCornerShape(12.dp))
                Spacer(Modifier.height(6.dp))
                OutlinedTextField(value = part2, onValueChange = { part2 = it; prefs.globalPart2 = it }, label = { Text(tr(isBn, "২য় অংশ (নামের পরে)", "Part 2 (After Name)")) }, modifier = Modifier.fillMaxWidth(), singleLine = true, shape = RoundedCornerShape(12.dp))
                Spacer(Modifier.height(6.dp))
                OutlinedTextField(value = signOff, onValueChange = { signOff = it; prefs.dynamicSignOffText = it }, label = { Text(tr(isBn, "ভয়েস সাইন-অফ (ঐচ্ছিক)", "Voice Sign-Off (Optional)")) }, modifier = Modifier.fillMaxWidth(), singleLine = true, shape = RoundedCornerShape(12.dp))

                Spacer(Modifier.height(10.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(value = sampleSender, onValueChange = { sampleSender = it }, label = { Text(tr(isBn, "প্রেরক", "Sender")) }, placeholder = { Text("bKash") }, modifier = Modifier.weight(1f), singleLine = true, shape = RoundedCornerShape(12.dp))
                    OutlinedTextField(value = sampleBody, onValueChange = { sampleBody = it }, label = { Text(tr(isBn, "মেসেজ", "Message")) }, placeholder = { Text("You received Tk 5000") }, modifier = Modifier.weight(1.5f), singleLine = true, shape = RoundedCornerShape(12.dp))
                }
                Spacer(Modifier.height(8.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                    Button(
                        onClick = {
                            val sTitle = sampleSender.ifBlank { "bKash" }
                            val sBody = sampleBody.ifBlank { "You have received Tk 2500.00 from 01711000000." }
                            val res = AdvancedTextProcessor.process(prefs, "com.test", "Preview", sTitle, sBody, null, false)
                            if (res != null) {
                                sandboxIsScam = res.isScamRisk
                                sandboxResultBadge = "[${res.categoryTag} • P${res.priorityScore}] ${res.text}"
                                val ch = StudioChimeEngine.resolveChimeForCategory(prefs, res.categoryTag)
                                StudioChimeEngine.playChime(ch, prefs)
                                com.lexora.app.voice.SmartMultilingualVoiceEngine.speak(context, tts, res.text, prefs, com.lexora.app.voice.SpeakPriority.URGENT)
                            }
                        },
                        colors = ButtonDefaults.buttonColors(containerColor = palette.primary, contentColor = palette.bgDeep),
                        shape = RoundedCornerShape(14.dp), modifier = Modifier.weight(1f)
                    ) {
                        Icon(Icons.Rounded.PlayArrow, null, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(4.dp))
                        Text(tr(isBn, "টেস্ট করুন", "Test"), fontWeight = FontWeight.Bold, fontSize = 12.sp)
                    }
                    OutlinedButton(
                        onClick = {
                            val sTitle = sampleSender.ifBlank { "Manager" }
                            val sBody = sampleBody.ifBlank { "Hey, the 4 PM client meeting moved to 5:30 PM today. Please bring the budget report." }
                            isNanoBusy = true
                            scope.launch {
                                val sum = NanoCognitiveEngine.summarizeNotification(sTitle, sBody)
                                val reps = NanoCognitiveEngine.generateSmartReplies(sTitle, sBody)
                                nanoSummaryOut = sum ?: tr(isBn, "অফলাইন প্রসেসর: $sTitle - ${sBody.take(70)}", "Offline Summary: $sTitle - ${sBody.take(70)}")
                                nanoReplyChips = reps
                                isNanoBusy = false
                                com.lexora.app.voice.SmartMultilingualVoiceEngine.speak(context, tts, nanoSummaryOut, prefs, com.lexora.app.voice.SpeakPriority.URGENT)
                            }
                        },
                        shape = RoundedCornerShape(14.dp),
                        modifier = Modifier.weight(1.2f)
                    ) {
                        Icon(Icons.Rounded.AutoAwesome, null, tint = palette.tertiary, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(4.dp))
                        Text(if (isNanoBusy) "..." else tr(isBn, "স্মার্ট সামারি", "Summary"), fontSize = 12.sp, color = palette.textPrimary)
                    }
                }
                if (sandboxResultBadge.isNotEmpty()) {
                    Spacer(Modifier.height(6.dp))
                    Text(
                        sandboxResultBadge,
                        color = if (sandboxIsScam) Color(0xFFFCA5A5) else palette.emerald,
                        fontSize = 11.sp,
                        fontWeight = FontWeight.SemiBold
                    )
                }
                if (nanoSummaryOut.isNotEmpty()) {
                    Spacer(Modifier.height(6.dp))
                    Text(nanoSummaryOut, color = palette.emerald, fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                }
                if (nanoReplyChips.isNotEmpty()) {
                    Spacer(Modifier.height(4.dp))
                    Row(modifier = Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        nanoReplyChips.forEach { rep ->
                            FilterChip(
                                selected = false,
                                onClick = { com.lexora.app.voice.SmartMultilingualVoiceEngine.speak(context, tts, rep, prefs, com.lexora.app.voice.SpeakPriority.URGENT) },
                                label = { Text(rep, fontSize = 11.sp) }
                            )
                        }
                    }
                }
            }
        }

        item {
            OsSectionHeader(tr(isBn, "অফলাইন ইন্টেন্ট ও ফিল্টারিং ইঞ্জিন", "Offline Intent & Filters"), palette)
            OsBentoCard(palette = palette) {
                OsToggleRow(tr(isBn, "বিজ্ঞাপন / প্রোমো অটো ফিল্টার", "Smart Promo & Ad Auto-Filter"), tr(isBn, "অফার/ডিসকাউন্ট/ফ্ল্যাশ-সেল স্প্যাম বাদ দেবে", "Skips promotional spam"), promoFilter, palette) { promoFilter = it; prefs.smartPromoFilterEnabled = it }
                Text(tr(isBn, "মিনিমাম প্রায়োরিটি গেট: $priorityMin (0 = সব)", "Minimum Priority Gate: $priorityMin (0 = All)"), color = palette.textPrimary, fontSize = 12.sp, style = TabularTextStyle)
                OmegaSlider(priorityMin.toFloat(), { priorityMin = it.toInt(); prefs.priorityThreshold = priorityMin }, 0f..90f, palette)

                Text(tr(isBn, "ক্যাটাগরি মিউট (১-ট্যাপ)", "1-Tap Mute Categories"), color = palette.primary, fontSize = 12.sp, fontWeight = FontWeight.Bold)
                Row(modifier = Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    listOf("PROMO", "MESSAGE", "DELIVERY_RIDE", "MEETING").forEach { cat ->
                        val isMuted = mutedCats.contains(cat)
                        FilterChip(
                            selected = isMuted,
                            onClick = {
                                val next = mutedCats.toMutableSet()
                                if (isMuted) next.remove(cat) else next.add(cat)
                                mutedCats = next; prefs.setMutedCategories(next)
                            },
                            label = { Text(if (isMuted) "Muted: $cat" else cat, fontSize = 10.sp) }
                        )
                    }
                }

                OsToggleRow(tr(isBn, "কনভারসেশন কনটেক্সট মেমোরি", "Conversation Context Memory"), tr(isBn, "একই ব্যক্তি ২ মিনিটে আবার লিখলে 'again' বলে শুরু করবে", "Says 'Rahim again' on follow-up texts"), convoMem, palette) { convoMem = it; prefs.conversationMemoryEnabled = it }
                OsToggleRow(tr(isBn, "ক্রস-অ্যাপ ডুপ্লিকেট সাপ্রেশন", "Cross-App Duplicate Suppression"), tr(isBn, "২০ সেকেন্ডে একই লেখা দুবার আসলে একবার বলবে", "Prevents Messenger+Lite double read"), crossDedupe, palette) { crossDedupe = it; prefs.crossAppDedupeEnabled = it }
                OsToggleRow(tr(isBn, "বিকাশ/নগদ/ব্যাংক/বিল স্মার্ট পার্সার", "bKash/Bank/Utility Smart Parser"), tr(isBn, "টাকার পরিমাণ, ব্যালেন্স ও TrxID পরিষ্কার করে পড়বে", "Logs & reads clean transaction summary"), finParser, palette) { finParser = it; prefs.smartFinancialParser = it }
                OsToggleRow(tr(isBn, "বাংলিশ ফনেটিক ব্রিজ v2 (১৫০+ শব্দ)", "Banglish Phonetic Bridge v2 (150+ Words)"), tr(isBn, "kmn, kothay, aschi, bashay-কে শুদ্ধ বাংলায় বলবে", "Converts Banglish directly to Bangla"), banglishBridge, palette) { banglishBridge = it; prefs.banglishBridgeEnabled = it }
                OsToggleRow(tr(isBn, "ইমোজি অর্থ অনুবাদ মোড", "Smart Emoji-to-Meaning Mode"), tr(isBn, "ইমোজি বাদ না দিয়ে অর্থ বলবে", "Speaks key emoji meanings"), emojiMeaning, palette) { emojiMeaning = it; prefs.emojiMeaningMode = it }
                OsToggleRow(tr(isBn, "সাইলেন্ট নোটিফিকেশন অটো-স্কিপ", "Skip Silent / Min Priority Alerts"), tr(isBn, "লো-প্রায়োরিটি সাইলেন্ট চ্যানেল পড়বে না", "Ignores silent OS background alerts"), skipSilent, palette) { skipSilent = it; prefs.skipSilentNotifications = it }
                OsToggleRow(tr(isBn, "ডাইনামিক সময়ভিত্তিক গ্রিটিং", "Dynamic Time Greeting Prefix"), tr(isBn, "সকাল/দুপুর/সন্ধ্যার শুভেচ্ছাসহ শুরু করবে", "Adds time-of-day greeting"), dynGreeting, palette) { dynGreeting = it; prefs.dynamicGreetingEnabled = it }
                OsToggleRow(tr(isBn, "গ্রুপ চ্যাট আলাদা করা", "Group Chat Separation"), tr(isBn, "প্রেরক ও গ্রুপের নাম আলাদা বলবে", "Reads sender in group"), grpSep, palette) { grpSep = it; prefs.groupChatSeparate = it }
                OsToggleRow(tr(isBn, "বার্স্ট স্প্যাম সামারাইজার", "Burst Spam Summarizer"), tr(isBn, "৮ সেকেন্ডে ৪+ মেসেজ এলে সারসংক্ষেপ বলবে", "Summarizes rapid spam with latest sender"), burstSum, palette) { burstSum = it; prefs.burstSummarizerEnabled = it }
                OsToggleRow(tr(isBn, "লিংক (URL) পরিষ্কার করা", "Clean Web Links"), tr(isBn, "লিংকের বদলে 'a web link' বলবে", "Replaces URLs cleanly"), cleanUrls, palette) { cleanUrls = it; prefs.cleanUrls = it }
                OsToggleRow(tr(isBn, "ইমোজি বাদ দেওয়া", "Strip Remaining Emojis"), tr(isBn, "অপ্রয়োজনীয় প্রতীক বাদ দেবে", "Clean text speech"), cleanEmoji, palette) { cleanEmoji = it; prefs.cleanEmojis = it }
                OsToggleRow(tr(isBn, "ভয়েসে OTP লুকানো (ভল্টে সেভ থাকবে)", "Hide OTP from Voice"), tr(isBn, "OTP উচ্চস্বরে না পড়ে ভল্টে রাখবে", "Protects OTP audio"), hideOtp, palette) { hideOtp = it; prefs.hideOtpMessages = it }
                OsToggleRow(tr(isBn, "ডিজিট-বাই-ডিজিট নম্বর", "Digit-by-Digit Numbers"), tr(isBn, "ফোন নম্বর একটি করে বলবে", "Reads numbers digit-by-digit"), digitMode, palette) { digitMode = it; prefs.digitByDigitNumbers = it }
                OsToggleRow(tr(isBn, "অ্যাব্রিভিয়েশন এক্সপ্যান্ড", "Expand Abbreviations"), tr(isBn, "MSG, ASAP, COD পূর্ণ রূপে পড়া", "Expands shorthand"), abbr, palette) { abbr = it; prefs.expandAbbreviations = it }
                OsToggleRow(tr(isBn, "সময় বলে দেওয়া", "Include Time Tag"), tr(isBn, "সময়সহ পড়া", "Prepends timestamp"), timestamp, palette) { timestamp = it; prefs.includeTimestamp = it }

                Text(tr(isBn, "পার-সেন্ডার ফ্লাড লিমিট: ${senderRate}s", "Per-Sender Flood Limit: ${senderRate}s"), color = palette.textPrimary, fontSize = 12.sp, style = TabularTextStyle)
                OmegaSlider(senderRate.toFloat(), { senderRate = it.toInt(); prefs.senderRateLimitSec = senderRate }, 0f..60f, palette)

                OutlinedTextField(value = vipWords, onValueChange = { vipWords = it; prefs.vipKeywordsRaw = it }, label = { Text(tr(isBn, "VIP শব্দ (কমা দিয়ে)", "VIP Keywords")) }, modifier = Modifier.fillMaxWidth(), singleLine = true, shape = RoundedCornerShape(12.dp))
                Spacer(Modifier.height(6.dp))
                OutlinedTextField(value = spotlightWords, onValueChange = { spotlightWords = it; prefs.spotlightKeywordsRaw = it }, label = { Text(tr(isBn, "স্পটলাইট শব্দ (বিশেষ চিম+হ্যাপটিক)", "Spotlight Keywords")) }, modifier = Modifier.fillMaxWidth(), singleLine = true, shape = RoundedCornerShape(12.dp))
                Spacer(Modifier.height(6.dp))
                OutlinedTextField(value = blackWords, onValueChange = { blackWords = it; prefs.blacklistWordsRaw = it }, label = { Text(tr(isBn, "ব্ল্যাকলিস্ট শব্দ", "Blacklist Words")) }, modifier = Modifier.fillMaxWidth(), singleLine = true, shape = RoundedCornerShape(12.dp))
                Spacer(Modifier.height(6.dp))
                OutlinedTextField(value = regexSkip, onValueChange = { regexSkip = it; prefs.customRegexSkip = it }, label = { Text("Custom Regex Skip") }, modifier = Modifier.fillMaxWidth(), singleLine = true, shape = RoundedCornerShape(12.dp))
            }
        }

        item {
            OsSectionHeader(tr(isBn, "কাস্টম উচ্চারণ ডিকশনারি", "Pronunciation Dictionary"), palette)
            OsBentoCard(palette = palette) {
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                    OutlinedTextField(value = newKey, onValueChange = { newKey = it }, label = { Text(tr(isBn, "শব্দ", "Key")) }, modifier = Modifier.weight(1f), singleLine = true, shape = RoundedCornerShape(12.dp))
                    OutlinedTextField(value = newVal, onValueChange = { newVal = it }, label = { Text(tr(isBn, "উচ্চারণ", "Spoken")) }, modifier = Modifier.weight(1.3f), singleLine = true, shape = RoundedCornerShape(12.dp))
                    IconButton(onClick = {
                        if (newKey.isNotBlank() && newVal.isNotBlank()) {
                            val updated = dictMap.toMutableMap().apply { put(newKey.trim(), newVal.trim()) }
                            prefs.savePronunciationMap(updated); dictMap = updated; newKey = ""; newVal = ""
                        }
                    }) { Icon(Icons.Rounded.Add, null, tint = palette.primary) }
                }
                dictMap.forEach { (k, v) ->
                    Row(modifier = Modifier.fillMaxWidth().padding(vertical = 3.dp), verticalAlignment = Alignment.CenterVertically) {
                        Text("$k  →  $v", color = palette.textPrimary, fontSize = 12.sp, modifier = Modifier.weight(1f))
                        IconButton(onClick = {
                            val updated = dictMap.toMutableMap().apply { remove(k) }
                            prefs.savePronunciationMap(updated); dictMap = updated
                        }) { Icon(Icons.Rounded.Delete, null, tint = Color(0xFFEF4444), modifier = Modifier.size(17.dp)) }
                    }
                }
            }
        }
    }
}

@Composable
private fun AppIconBadge(pkg: String, label: String, palette: LexoraPalette) {
    val context = LocalContext.current
    var iconBmp by remember(pkg) { mutableStateOf<ImageBitmap?>(null) }

    LaunchedEffect(pkg) {
        iconBmp = withContext(Dispatchers.IO) {
            runCatching {
                val drawable = context.packageManager.getApplicationIcon(pkg)
                if (drawable is BitmapDrawable && drawable.bitmap != null) {
                    drawable.bitmap.asImageBitmap()
                } else {
                    val bmp = Bitmap.createBitmap(96, 96, Bitmap.Config.ARGB_8888)
                    val c = AndroidCanvas(bmp)
                    drawable.setBounds(0, 0, c.width, c.height)
                    drawable.draw(c)
                    bmp.asImageBitmap()
                }
            }.getOrNull()
        }
    }

    if (iconBmp != null) {
        Image(
            bitmap = iconBmp!!,
            contentDescription = label,
            modifier = Modifier.size(38.dp).clip(RoundedCornerShape(10.dp)),
            contentScale = ContentScale.Fit
        )
    } else {
        Box(
            modifier = Modifier
                .size(38.dp)
                .clip(CircleShape)
                .background(Brush.linearGradient(listOf(palette.primary.copy(alpha = 0.35f), palette.secondary.copy(alpha = 0.25f))))
                .border(1.dp, palette.primary.copy(alpha = 0.5f), CircleShape),
            contentAlignment = Alignment.Center
        ) { Text(label.take(1).uppercase(), color = Color.White, fontWeight = FontWeight.Bold, fontSize = 15.sp) }
    }
}

@Composable
private fun AppMatrixView(prefs: LexoraPrefs, palette: LexoraPalette, isBn: Boolean) {
    val context = LocalContext.current
    var search by remember { mutableStateOf("") }
    var whitelistOnly by remember { mutableStateOf(prefs.whitelistOnlyMode) }
    var blockedApps by remember { mutableStateOf(prefs.getBlockedApps()) }
    var whitelistedApps by remember { mutableStateOf(prefs.getWhitelistedApps()) }
    var editAppPkg by remember { mutableStateOf<Pair<String, String>?>(null) }

    var installedApps by remember { mutableStateOf<List<Pair<String, String>>>(emptyList()) }
    var isLoadingApps by remember { mutableStateOf(true) }

    LaunchedEffect(Unit) {
        val loaded = withContext(Dispatchers.IO) {
            val pm = context.packageManager
            val launcherPkgs = pm.queryIntentActivities(
                Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER),
                0
            ).mapNotNull { it.activityInfo?.packageName }.toSet()

            pm.getInstalledApplications(PackageManager.GET_META_DATA)
                .filter {
                    it.packageName != context.packageName &&
                        (launcherPkgs.contains(it.packageName) ||
                            it.packageName.contains("messaging") ||
                            it.packageName.contains("dialer"))
                }
                .distinctBy { it.packageName }
                .map { it.packageName to pm.getApplicationLabel(it).toString() }
                .sortedBy { it.second.lowercase() }
        }
        installedApps = loaded
        isLoadingApps = false
    }

    val filtered by remember(search, installedApps) {
        derivedStateOf {
            if (search.isBlank()) installedApps
            else installedApps.filter { it.second.contains(search, ignoreCase = true) || it.first.contains(search, ignoreCase = true) }
        }
    }

    Column(modifier = Modifier.fillMaxSize()) {
        OsBentoCard(palette = palette) {
            OsToggleRow(
                tr(isBn, "Whitelist-Only মোড (শুধু বাছাইকৃত অ্যাপ)", "Whitelist-Only Mode (Invert Filter)"),
                tr(isBn, "অন করলে শুধু নিচে অন করা অ্যাপগুলো থেকেই কথা বলবে", "Only reads apps toggled ON below"),
                whitelistOnly, palette
            ) { whitelistOnly = it; prefs.whitelistOnlyMode = it }
        }
        Spacer(Modifier.height(8.dp))
        OutlinedTextField(
            value = search, onValueChange = { search = it },
            leadingIcon = { Icon(Icons.Rounded.Search, null, tint = palette.primary) },
            placeholder = { Text(tr(isBn, "অ্যাপ খুঁজুন (WhatsApp, Gmail, bKash)...", "Search apps...")) },
            modifier = Modifier.fillMaxWidth(), singleLine = true, shape = RoundedCornerShape(16.dp)
        )
        Spacer(Modifier.height(8.dp))
        if (isLoadingApps) {
            Box(modifier = Modifier.fillMaxWidth().padding(32.dp), contentAlignment = Alignment.Center) {
                CircularProgressIndicator(color = palette.primary, modifier = Modifier.size(32.dp))
            }
        } else {
            LazyColumn(verticalArrangement = Arrangement.spacedBy(8.dp), contentPadding = PaddingValues(bottom = 18.dp)) {
                items(filtered, key = { it.first }) { (pkg, label) ->
                    val isAllowed = if (whitelistOnly) whitelistedApps.contains(pkg) else !blockedApps.contains(pkg)
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(18.dp))
                            .background(palette.glassSurface)
                            .border(1.dp, palette.glassBorder, RoundedCornerShape(18.dp))
                            .clickable { editAppPkg = pkg to label }
                            .padding(horizontal = 12.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        AppIconBadge(pkg = pkg, label = label, palette = palette)
                        Spacer(Modifier.width(12.dp))
                        Column(modifier = Modifier.weight(1f)) {
                            Text(label, color = palette.textPrimary, fontWeight = FontWeight.SemiBold, fontSize = 14.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            Text(tr(isBn, "টেমপ্লেট, ভলিউম ও স্পিড সেট করতে ট্যাপ করুন", "Tap for template, volume & speed"), color = palette.textSecondary, fontSize = 10.sp)
                        }
                        Switch(
                            checked = isAllowed,
                            onCheckedChange = { allow ->
                                if (whitelistOnly) {
                                    val next = whitelistedApps.toMutableSet()
                                    if (allow) next.add(pkg) else next.remove(pkg)
                                    prefs.setWhitelistedApps(next); whitelistedApps = next
                                } else {
                                    val next = blockedApps.toMutableSet()
                                    if (allow) next.remove(pkg) else next.add(pkg)
                                    prefs.setBlockedApps(next); blockedApps = next
                                }
                            },
                            colors = SwitchDefaults.colors(checkedThumbColor = Color.White, checkedTrackColor = palette.primary)
                        )
                    }
                }
            }
        }
    }

    editAppPkg?.let { (pkg, name) ->
        var p1 by remember { mutableStateOf(prefs.getPart1ForApp(pkg)) }
        var p2 by remember { mutableStateOf(prefs.getPart2ForApp(pkg)) }
        var vMult by remember { mutableFloatStateOf(prefs.getAppVolumeMultiplier(pkg)) }
        var sMult by remember { mutableFloatStateOf(prefs.getAppSpeedMultiplier(pkg)) }
        var wOver by remember { mutableStateOf(prefs.getAppWhisperOverride(pkg)) }
        AlertDialog(
            onDismissRequest = { editAppPkg = null },
            containerColor = palette.bgDeep,
            title = { Text("$name • ${LexoraPrefs.CREATOR_NAME}", color = palette.textPrimary) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(value = p1, onValueChange = { p1 = it }, label = { Text("Part 1") })
                    OutlinedTextField(value = p2, onValueChange = { p2 = it }, label = { Text("Part 2") })
                    Text(tr(isBn, "অ্যাপ ভলিউম: ${(vMult * 100).toInt()}%", "App Volume: ${(vMult * 100).toInt()}%"), color = palette.primary, fontSize = 12.sp, style = TabularTextStyle)
                    OmegaSlider(vMult, { vMult = it }, 0.4f..1.5f, palette)
                    Text(tr(isBn, "অ্যাপ স্পিড: ${"%.1f".format(sMult)}x", "App Speed: ${"%.1f".format(sMult)}x"), color = palette.primary, fontSize = 12.sp, style = TabularTextStyle)
                    OmegaSlider(sMult, { sMult = it }, 0.6f..1.5f, palette)
                    OsToggleRow(tr(isBn, "সবসময় হুইস্পার (নরম কণ্ঠে পড়া)", "Always Whisper for this App"), tr(isBn, "এই অ্যাপটি সবসময় আস্তে বলবে", "Soft output for this app"), wOver, palette) { wOver = it }
                }
            },
            confirmButton = {
                Button(onClick = {
                    prefs.setAppTemplate(pkg, p1, p2)
                    prefs.setAppAudioRule(pkg, vMult, sMult, wOver)
                    editAppPkg = null
                }) { Text(tr(isBn, "সেভ", "Save")) }
            },
            dismissButton = { TextButton(onClick = { editAppPkg = null }) { Text(tr(isBn, "বাতিল", "Cancel")) } }
        )
    }
}

@Composable
private fun IntruderPhotoThumb(file: File, palette: LexoraPalette, onClick: () -> Unit) {
    val context = LocalContext.current
    var thumbBmp by remember(file.absolutePath) { mutableStateOf<ImageBitmap?>(null) }

    LaunchedEffect(file.absolutePath) {
        thumbBmp = withContext(Dispatchers.IO) {
            IntruderCameraCapture.loadDecryptedBitmap(context, file, sampleSize = 4)?.asImageBitmap()
        }
    }

    val fmt = remember { SimpleDateFormat("dd MMM HH:mm", Locale.getDefault()) }
    Column(
        modifier = Modifier
            .width(86.dp)
            .clip(RoundedCornerShape(14.dp))
            .background(palette.bgDeep.copy(alpha = 0.7f))
            .border(1.dp, palette.glassBorder, RoundedCornerShape(14.dp))
            .clickable(onClick = onClick)
            .padding(5.dp),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        if (thumbBmp != null) {
            Image(
                bitmap = thumbBmp!!,
                contentDescription = file.name,
                modifier = Modifier.size(72.dp).clip(RoundedCornerShape(10.dp)),
                contentScale = ContentScale.Crop
            )
        } else {
            Box(modifier = Modifier.size(72.dp), contentAlignment = Alignment.Center) {
                Icon(Icons.Rounded.CameraAlt, null, tint = palette.textSecondary)
            }
        }
        Spacer(Modifier.height(4.dp))
        Text(fmt.format(Date(file.lastModified())), color = palette.textSecondary, fontSize = 9.sp, style = TabularTextStyle, maxLines = 1)
    }
}

@Composable
fun TitaniumVaultScreen(prefs: LexoraPrefs, palette: LexoraPalette, isBn: Boolean) {
    val context = LocalContext.current
    val dpm = context.getSystemService(Context.DEVICE_POLICY_SERVICE) as DevicePolicyManager
    val adminCn = ComponentName(context, LexoraDeviceAdminReceiver::class.java)
    val posture = remember { LexoraHardwareCrypto.inspectSecurityPosture(context) }

    var trustedPhone by remember { mutableStateOf(prefs.trustedPhoneNumber) }
    var secretCode by remember { mutableStateOf(prefs.antiTheftSecretCode) }
    var trustedOnly by remember { mutableStateOf(prefs.trustedOnlySmsCommands) }
    var smsTrigger by remember { mutableStateOf(prefs.antiTheftSmsEnabled) }
    var silentPing by remember { mutableStateOf(prefs.antiTheftSilentPingEnabled) }
    var remoteLock by remember { mutableStateOf(prefs.antiTheftRemoteLockEnabled) }
    var remoteShout by remember { mutableStateOf(prefs.antiTheftRemoteShoutEnabled) }
    var remoteRing by remember { mutableStateOf(prefs.antiTheftRemoteRingEnabled) }
    var wrongPinTrap by remember { mutableStateOf(prefs.antiTheftWrongPinEnabled) }
    var simSwapGuard by remember { mutableStateOf(DirectBootSecurityCore.isSimSwapGuardEnabled(context)) }
    var chargerGuard by remember { mutableStateOf(prefs.antiTheftChargerGuardArmed) }
    var chargerGrace by remember { mutableStateOf(prefs.antiTheftChargerGraceSec > 0) }
    var headphoneGuard by remember { mutableStateOf(prefs.antiTheftHeadphoneGuardArmed) }
    var motionGuard by remember { mutableStateOf(prefs.antiTheftMotionGuardArmed) }
    var tamperGuard by remember { mutableStateOf(prefs.antiTheftTamperGuardArmed) }
    var lowBatGasp by remember { mutableStateOf(prefs.antiTheftLowBatLastGasp) }
    var deterrentVoice by remember { mutableStateOf(prefs.antiTheftDeterrentVoice) }
    var flashStrobe by remember { mutableStateOf(prefs.antiTheftFlashStrobe) }
    var sendSms by remember { mutableStateOf(prefs.antiTheftSendSms) }
    var autoCall by remember { mutableStateOf(prefs.antiTheftAutoCall) }
    var sirenActive by remember { mutableStateOf(AntiTheftManager.isSirenActive()) }
    var isAdminActive by remember { mutableStateOf(dpm.isAdminActive(adminCn)) }
    var hasCameraPerm by remember {
        mutableStateOf(ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED)
    }
    var intruderPhotos by remember { mutableStateOf(IntruderCameraCapture.getSavedPhotos(context)) }
    var previewPhotoFile by remember { mutableStateOf<File?>(null) }
    var showSosConfirm by remember { mutableStateOf(false) }
    var auditEvents by remember { mutableStateOf(prefs.getSecurityEvents()) }

    val syncDirectBoot: () -> Unit = {
        DirectBootSecurityCore.syncFromUserUnlockedPrefs(context, prefs)
    }

    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) {
        sirenActive = AntiTheftManager.isSirenActive()
        isAdminActive = dpm.isAdminActive(adminCn)
        hasCameraPerm = ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED
        intruderPhotos = IntruderCameraCapture.getSavedPhotos(context)
        auditEvents = prefs.getSecurityEvents()
    }

    val secPermLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        hasCameraPerm = ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED
        Toast.makeText(context, tr(isBn, "নিরাপত্তা ও ক্যামেরা পারমিশন আপডেট হয়েছে", "Security & Camera permissions updated"), Toast.LENGTH_SHORT).show()
    }

    LazyColumn(
        modifier = Modifier.fillMaxSize().statusBarsPadding().padding(horizontal = 16.dp),
        contentPadding = PaddingValues(top = 10.dp, bottom = 18.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        item {
            OsSectionHeader(
                if (prefs.stealthDisguiseMode) "Acoustic Security Utility" else tr(isBn, "টাইটানিয়াম সাইবার-শিল্ড ভল্ট", "Titanium Cyber-Shield Vault"),
                palette,
                badgeText = if (DirectBootSecurityCore.isDirectBootArmed(context)) "DIRECT-BOOT ON" else "SHIELD"
            )
            SecurityShieldBadgeBar(
                strongBoxActive = posture.isStrongBoxSupported,
                flagSecureActive = prefs.secureScreenShieldEnabled,
                palette = palette,
                isBn = isBn
            )
            Spacer(Modifier.height(6.dp))
            if (posture.isAdbEnabled) {
                Row(
                    modifier = Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp)).background(Color(0x26F59E0B)).padding(10.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Icon(Icons.Rounded.Warning, null, tint = Color(0xFFFBBF24), modifier = Modifier.size(16.dp))
                    Spacer(Modifier.width(8.dp))
                    Text(tr(isBn, "সতর্কতা: ফোনে USB Debugging (ADB) চালু আছে", "Warning: USB Debugging (ADB) is enabled"), color = Color(0xFFFDE68A), fontSize = 11.sp, fontWeight = FontWeight.Bold)
                }
                Spacer(Modifier.height(6.dp))
            }
            if (secretCode.equals("#LEXORA99", ignoreCase = true) || secretCode.equals("#LEXORA99", ignoreCase = true)) {
                Row(
                    modifier = Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp)).background(Color(0x26EF4444)).padding(10.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Icon(Icons.Rounded.Warning, null, tint = Color(0xFFFCA5A5), modifier = Modifier.size(16.dp))
                    Spacer(Modifier.width(8.dp))
                    Text(tr(isBn, "নিরাপত্তার জন্য ডিফল্ট #LEXORA99 কোড পরিবর্তন করে নিজস্ব কোড দিন", "Security tip: Change default #LEXORA99 secret code below"), color = Color(0xFFFEE2E2), fontSize = 11.sp, fontWeight = FontWeight.Bold)
                }
                Spacer(Modifier.height(6.dp))
            }

            OsBentoCard(palette = palette) {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                    Button(
                        onClick = {
                            if (sirenActive) {
                                AntiTheftManager.stopSiren(context); sirenActive = false
                            } else {
                                AntiTheftManager.startSiren(context, flashStrobe); sirenActive = true
                            }
                        },
                        colors = ButtonDefaults.buttonColors(containerColor = if (sirenActive) Color(0xFFEF4444) else palette.primary, contentColor = Color.White),
                        shape = RoundedCornerShape(14.dp), modifier = Modifier.weight(1f)
                    ) {
                        Icon(if (sirenActive) Icons.Rounded.NotificationsOff else Icons.Rounded.Security, null, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(4.dp))
                        Text(if (sirenActive) tr(isBn, "থামান", "Stop") else tr(isBn, "সাইরেন", "Siren"), fontWeight = FontWeight.Bold, fontSize = 11.sp)
                    }
                    OutlinedButton(onClick = { showSosConfirm = true }, shape = RoundedCornerShape(14.dp), modifier = Modifier.weight(1f)) {
                        Text(tr(isBn, "গোপন SOS", "Covert SOS"), color = Color(0xFFFB7185), fontSize = 11.sp, fontWeight = FontWeight.Bold)
                    }
                    OutlinedButton(
                        onClick = {
                            secPermLauncher.launch(
                                arrayOf(
                                    Manifest.permission.ACCESS_FINE_LOCATION,
                                    Manifest.permission.ACCESS_COARSE_LOCATION,
                                    Manifest.permission.SEND_SMS,
                                    Manifest.permission.RECEIVE_SMS,
                                    Manifest.permission.CALL_PHONE,
                                    Manifest.permission.CAMERA,
                                    Manifest.permission.READ_PHONE_STATE
                                )
                            )
                        },
                        shape = RoundedCornerShape(14.dp), modifier = Modifier.weight(1f)
                    ) {
                        Icon(Icons.Rounded.VerifiedUser, null, tint = palette.primary, modifier = Modifier.size(15.dp))
                        Spacer(Modifier.width(4.dp))
                        Text(tr(isBn, "অনুমতি", "Perms"), color = palette.textPrimary, fontSize = 11.sp)
                    }
                }
                Spacer(Modifier.height(10.dp))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    OutlinedTextField(
                        value = trustedPhone,
                        onValueChange = {
                            trustedPhone = it
                            prefs.trustedPhoneNumber = it
                            syncDirectBoot()
                        },
                        label = { Text(tr(isBn, "বিশ্বস্ত জরুরি নম্বর", "Trusted Emergency Number")) },
                        leadingIcon = { Icon(Icons.Rounded.Phone, null, tint = palette.primary) },
                        modifier = Modifier.weight(1f), singleLine = true, shape = RoundedCornerShape(14.dp)
                    )
                    if (trustedPhone.isNotBlank()) {
                        IconButton(onClick = { runCatching { context.startActivity(Intent(Intent.ACTION_DIAL, Uri.parse("tel:$trustedPhone"))) } }) {
                            Icon(Icons.Rounded.Phone, null, tint = palette.emerald)
                        }
                    }
                }
                Spacer(Modifier.height(8.dp))
                OutlinedTextField(
                    value = secretCode,
                    onValueChange = {
                        secretCode = it
                        prefs.antiTheftSecretCode = it
                        syncDirectBoot()
                    },
                    label = { Text(tr(isBn, "গোপন SMS কোড", "Secret SMS Code")) },
                    leadingIcon = { Icon(Icons.Rounded.Sms, null, tint = palette.primary) },
                    modifier = Modifier.fillMaxWidth(), singleLine = true, shape = RoundedCornerShape(14.dp)
                )
                Spacer(Modifier.height(6.dp))
                Text(
                    "SMS: ${secretCode}_LOC | ${secretCode}_LOCK | ${secretCode}_RING | ${secretCode}_STATUS | ${secretCode}_SAY <msg> | ${secretCode}_STOP",
                    color = palette.primary, fontSize = 10.sp, fontWeight = FontWeight.SemiBold
                )
            }
        }

        item {
            OsSectionHeader(tr(isBn, "Tink AES-256 এনক্রিপ্টেড ইন্ট্রুডার ভল্ট (${intruderPhotos.size})", "Tink AES-256 Intruder Evidence (${intruderPhotos.size})"), palette)
            OsBentoCard(palette = palette) {
                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        if (hasCameraPerm) tr(isBn, "গোপন ফ্রন্ট-ক্যামেরা (RAM-এনক্রিপ্টেড)", "Silent Camera (In-RAM Encrypted .enc)")
                        else tr(isBn, "ক্যামেরা পারমিশন দেওয়া নেই", "Camera Permission Required"),
                        color = if (hasCameraPerm) palette.emerald else Color(0xFFF59E0B),
                        fontSize = 12.sp,
                        fontWeight = FontWeight.Bold
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        if (!hasCameraPerm) {
                            FilledTonalButton(
                                onClick = { secPermLauncher.launch(arrayOf(Manifest.permission.CAMERA)) },
                                shape = RoundedCornerShape(50)
                            ) {
                                Icon(Icons.Rounded.CameraAlt, null, modifier = Modifier.size(14.dp))
                                Spacer(Modifier.width(4.dp))
                                Text(tr(isBn, "চালু করুন", "Enable"), fontSize = 11.sp)
                            }
                        }
                        if (intruderPhotos.isNotEmpty()) {
                            TextButton(onClick = {
                                IntruderCameraCapture.clearSavedPhotos(context)
                                intruderPhotos = emptyList()
                            }) {
                                Text(tr(isBn, "সব মুছুন", "Shred All"), color = Color(0xFFEF4444), fontSize = 11.sp)
                            }
                        }
                    }
                }
                Spacer(Modifier.height(6.dp))
                if (intruderPhotos.isEmpty()) {
                    Text(
                        tr(isBn, "ভুল পিন বা চুরি ডিটেক্ট হলে চোরের গোপন ছবি ডিস্কে .jpg ছাড়াই Tink AES-256 এনক্রিপ্টেড হয়ে এখানে সেভ হবে।", "Silent intruder selfies are encrypted in RAM with Tink AES-256-GCM before saving."),
                        color = palette.textSecondary, fontSize = 11.sp
                    )
                } else {
                    Row(modifier = Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        intruderPhotos.forEach { file ->
                            IntruderPhotoThumb(file = file, palette = palette) { previewPhotoFile = file }
                        }
                    }
                }
            }
        }

        item {
            OsBentoCard(palette = palette) {
                Text(tr(isBn, "SMS ও Direct-Boot রিমোট কমান্ড", "SMS & Direct-Boot Remote Commands"), color = palette.primary, fontWeight = FontWeight.Bold, fontSize = 13.sp)
                OsToggleRow(tr(isBn, "শুধুমাত্র ট্রাস্টেড নম্বর থেকে SMS কমান্ড", "Trusted-Number-Only SMS Lock (10-Digit + Lockout)"), tr(isBn, "অন্য নম্বর থেকে ৩ বার ভুল চেষ্টায় ১৫ মিনিট লকআউট হবে", "Strict 10-digit verify & 15m brute-force lockout"), trustedOnly, palette) { trustedOnly = it; prefs.trustedOnlySmsCommands = it; syncDirectBoot() }
                OsToggleRow(tr(isBn, "গোপন SMS সাইরেন ট্রিগার ($secretCode)", "Secret SMS Full Trigger (Direct-Boot Ready)"), tr(isBn, "রিবুটের পর লক স্ক্রিনেও SMS পেলে সাইরেন ও GPS পাঠাবে", "Works even before first PIN unlock"), smsTrigger, palette) { smsTrigger = it; prefs.antiTheftSmsEnabled = it; syncDirectBoot() }
                OsToggleRow(tr(isBn, "সাইলেন্ট GPS পিং (${secretCode}_LOC)", "Silent GPS Ping (_LOC)"), tr(isBn, "সাইরেন ছাড়া নীরবে GPS ও ব্যাটারি % SMS করবে", "Replies silently with GPS"), silentPing, palette) { silentPing = it; prefs.antiTheftSilentPingEnabled = it; syncDirectBoot() }
                OsToggleRow(tr(isBn, "রিমোট স্ক্রিন লক (${secretCode}_LOCK)", "Remote Instant Lock (_LOCK)"), tr(isBn, "Device Admin দিয়ে সাথে সাথে ফোন লক করবে", "Forces screen lock via SMS"), remoteLock, palette) { remoteLock = it; prefs.antiTheftRemoteLockEnabled = it; syncDirectBoot() }
                OsToggleRow(tr(isBn, "রিমোট ৩০০% ভয়েস শাউট (${secretCode}_SAY)", "Remote 300% Voice Shout (_SAY)"), tr(isBn, "SMS-এ লেখা কথা ফোন চিৎকার করে বলবে", "Speaks your SMS warning at max alarm volume"), remoteShout, palette) { remoteShout = it; prefs.antiTheftRemoteShoutEnabled = it; syncDirectBoot() }
                OsToggleRow(tr(isBn, "ফাইন্ড-মাই-ফোন রিং (${secretCode}_RING)", "Find-My-Phone Ring (_RING)"), tr(isBn, "ঘরে ফোন হারালে ২০ সেকেন্ড রিং বাজবে", "20s loud ring without theft SMS"), remoteRing, palette) { remoteRing = it; prefs.antiTheftRemoteRingEnabled = it; syncDirectBoot() }

                HorizontalDivider(color = palette.glassBorder, modifier = Modifier.padding(vertical = 6.dp))
                Text(tr(isBn, "অ্যান্টি-থেফট হার্ডওয়্যার ও SIM গার্ড", "Hardware & SIM-Swap Theft Guards"), color = palette.primary, fontWeight = FontWeight.Bold, fontSize = 13.sp)
                OsToggleRow(
                    tr(isBn, "SIM কার্ড খোলা বা বদলানো গার্ড (SIM-Swap)", "SIM Eject / Unauthorized SIM-Swap Guard"),
                    tr(isBn, "সিম খুললে বা নতুন সিম ঢোকালেই সাইরেন + GPS SMS", "Locks current SIM ID & alarms on eject/swap"),
                    simSwapGuard, palette
                ) { wantOn ->
                    if (wantOn && ContextCompat.checkSelfPermission(context, Manifest.permission.READ_PHONE_STATE) != PackageManager.PERMISSION_GRANTED) {
                        secPermLauncher.launch(arrayOf(Manifest.permission.READ_PHONE_STATE))
                    } else {
                        val sm = context.getSystemService(Context.TELEPHONY_SUBSCRIPTION_SERVICE) as? SubscriptionManager
                        @Suppress("DEPRECATION")
                        val activeSim = runCatching {
                            sm?.activeSubscriptionInfoList?.joinToString("|") { "${it.subscriptionId}:${it.iccId}" }
                        }.getOrNull()
                        DirectBootSecurityCore.setSimSwapGuardEnabled(context, wantOn, activeSim)
                        simSwapGuard = wantOn
                    }
                }
                OsToggleRow(tr(isBn, "৩ বার ভুল পিন ইন্ট্রুডার ট্র্যাপ (Device Admin)", "3x Wrong PIN Trap (${if (isAdminActive) "Admin Active" else "Enable"})"), tr(isBn, "ভুল পাসওয়ার্ডে অ্যালার্ম + আনইনস্টল ও রিমোট লক", "Triggers on failed unlock"), wrongPinTrap, palette) {
                    wrongPinTrap = it; prefs.antiTheftWrongPinEnabled = it
                    if (it && !isAdminActive) {
                        val intent = Intent(DevicePolicyManager.ACTION_ADD_DEVICE_ADMIN).apply {
                            putExtra(DevicePolicyManager.EXTRA_DEVICE_ADMIN, adminCn)
                            putExtra(DevicePolicyManager.EXTRA_ADD_EXPLANATION, "Enables Lexora Wrong-PIN Trap, Remote Lock & Uninstall Guard by NAHIM")
                        }
                        context.startActivity(intent)
                    }
                    isAdminActive = dpm.isAdminActive(adminCn)
                }
                OsToggleRow(tr(isBn, "চার্জার-স্ন্যাচ গার্ড", "Charger-Snatch Guard"), tr(isBn, "চার্জার খুললেই অ্যালার্ম", "Triggers on unplug"), chargerGuard, palette) { chargerGuard = it; prefs.antiTheftChargerGuardArmed = it }
                OsToggleRow(tr(isBn, "চার্জারে ৫-সেকেন্ড ডিসআর্ম গ্রেস", "5s Charger Disarm Grace Window"), tr(isBn, "মালিক ৫ সেকেন্ডের মধ্যে বন্ধ করার সুযোগ পাবে", "5s delay before siren fires"), chargerGrace, palette) { chargerGrace = it; prefs.antiTheftChargerGraceSec = if (it) 5 else 0 }
                OsToggleRow(tr(isBn, "হেডফোন-স্ন্যাচ পাবলিক গার্ড", "Wired Headphone-Snatch Guard"), tr(isBn, "ভিড়ে তারযুক্ত হেডফোন টান দিলেই সাইরেন", "Triggers if wired headset is yanked"), headphoneGuard, palette) { headphoneGuard = it; prefs.antiTheftHeadphoneGuardArmed = it }
                OsToggleRow(tr(isBn, "পকেট / মোশন গার্ড (৫s কাউন্টডাউন)", "Pocket / Motion Guard (5s Delay)"), tr(isBn, "ফোন নাড়লেই সাইরেন", "5s grace, then triggers on motion"), motionGuard, palette) {
                    motionGuard = it; prefs.antiTheftMotionGuardArmed = it
                    if (it) {
                        prefs.motionGuardArmedAtMs = System.currentTimeMillis()
                        Toast.makeText(context, tr(isBn, "৫ সেকেন্ড পর মোশন গার্ড সক্রিয় হবে...", "Arming in 5s..."), Toast.LENGTH_SHORT).show()
                    }
                    LexoraListenerService.syncMotionGuard()
                }
                OsToggleRow(tr(isBn, "নেটওয়ার্ক / এয়ারপ্লেন ট্যাম্পার গার্ড", "Airplane Mode Tamper Guard"), tr(isBn, "এয়ারপ্লেন মোড অন করলেই সাইরেন + কল", "Triggers if thief toggles Airplane mode"), tamperGuard, palette) { tamperGuard = it; prefs.antiTheftTamperGuardArmed = it }
                OsToggleRow(tr(isBn, "৫% লো-ব্যাটারি লাস্ট-গ্যাস্প GPS SMS", "5% Low-Battery Last-Gasp SMS"), tr(isBn, "চার্জ শেষ হওয়ার আগে শেষ GPS পাঠাবে", "Sends final GPS before shutdown"), lowBatGasp, palette) { lowBatGasp = it; prefs.antiTheftLowBatLastGasp = it }
                OsToggleRow(tr(isBn, "সাইরেনের আগে ভয়েস ওয়ার্নিং", "Deterrent Voice Warning"), tr(isBn, "অপরাধীকে ভয়েসে সতর্ক করে সাইরেন বাজাবে", "Speaks warning before siren"), deterrentVoice, palette) { deterrentVoice = it; prefs.antiTheftDeterrentVoice = it }
                OsToggleRow(tr(isBn, "ফ্ল্যাশলাইট SOS স্ট্রব", "Flashlight SOS Strobe"), tr(isBn, "সাইরেনের সাথে ক্যামেরা ফ্ল্যাশ", "Flashes torch rapidly"), flashStrobe, palette) { flashStrobe = it; prefs.antiTheftFlashStrobe = it }
                OsToggleRow(tr(isBn, "GPS লোকেশন SMS পাঠানো", "Send GPS Maps SMS"), tr(isBn, "ম্যাপ লিংক SMS করবে", "Sends Google Maps link"), sendSms, palette) { sendSms = it; prefs.antiTheftSendSms = it }
                OsToggleRow(tr(isBn, "বিশ্বস্ত নম্বরে অটো কল", "Auto Emergency Call"), tr(isBn, "অটো কল করবে", "Places emergency call"), autoCall, palette) { autoCall = it; prefs.antiTheftAutoCall = it }
            }
        }

        item {
            OsSectionHeader(tr(isBn, "সিকিউরিটি পশ্চার ও অডিট (${auditEvents.size})", "Posture & Security Audit (${auditEvents.size})"), palette)
            OsBentoCard(palette = palette) {
                Text(
                    "Tink AEAD: ${posture.isTinkAeadActive} • SQLCipher: ${if (LexoraDatabase.isSqlCipherActive) "AES-256" else "OFF"} • StrongBox: ${posture.isStrongBoxSupported}",
                    color = palette.emerald, fontSize = 11.sp, fontWeight = FontWeight.SemiBold
                )
                Text(
                    "LockScreen: ${posture.isDeviceSecure} • APK Sign SHA-256: ${posture.signingCertSha256}",
                    color = palette.textSecondary, fontSize = 10.sp
                )
                HorizontalDivider(color = palette.glassBorder, modifier = Modifier.padding(vertical = 6.dp))
                if (auditEvents.isEmpty()) {
                    Text(tr(isBn, "কোনো সিকিউরিটি ইভেন্ট নেই।", "No security events recorded yet."), color = palette.textSecondary, fontSize = 12.sp)
                } else {
                    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                        TextButton(onClick = { prefs.clearSecurityEvents(); auditEvents = emptyList() }) {
                            Text(tr(isBn, "মুছুন", "Clear"), color = Color(0xFFEF4444), fontSize = 11.sp)
                        }
                    }
                    auditEvents.take(15).forEach { ev ->
                        Text("${ev.eventType} • ${ev.detail}", color = palette.textPrimary, fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                        HorizontalDivider(color = palette.glassBorder, modifier = Modifier.padding(vertical = 4.dp))
                    }
                }
            }
        }
    }

    previewPhotoFile?.let { file ->
        var fullBmp by remember(file.absolutePath) { mutableStateOf<ImageBitmap?>(null) }
        LaunchedEffect(file.absolutePath) {
            fullBmp = withContext(Dispatchers.IO) {
                IntruderCameraCapture.loadDecryptedBitmap(context, file, sampleSize = 1)?.asImageBitmap()
            }
        }
        AlertDialog(
            onDismissRequest = { previewPhotoFile = null },
            containerColor = palette.bgDeep,
            title = { Text(file.name, color = palette.textPrimary, fontSize = 14.sp, fontWeight = FontWeight.Bold) },
            text = {
                if (fullBmp != null) {
                    Image(
                        bitmap = fullBmp!!,
                        contentDescription = file.name,
                        modifier = Modifier.fillMaxWidth().height(280.dp).clip(RoundedCornerShape(14.dp)),
                        contentScale = ContentScale.Fit
                    )
                } else {
                    Box(modifier = Modifier.fillMaxWidth().height(120.dp), contentAlignment = Alignment.Center) {
                        CircularProgressIndicator(color = palette.primary)
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = {
                    IntruderCameraCapture.secureDeletePhoto(file)
                    intruderPhotos = IntruderCameraCapture.getSavedPhotos(context)
                    previewPhotoFile = null
                }) { Text(tr(isBn, "ছবি শ্রেড করুন", "Shred Photo"), color = Color(0xFFEF4444)) }
            },
            dismissButton = {
                TextButton(onClick = { previewPhotoFile = null }) { Text(tr(isBn, "বন্ধ করুন", "Close")) }
            }
        )
    }

    if (showSosConfirm) {
        AlertDialog(
            onDismissRequest = { showSosConfirm = false },
            containerColor = palette.bgDeep,
            title = { Text(tr(isBn, "গোপন SOS পাঠাবেন?", "Trigger Covert SOS?"), color = palette.textPrimary, fontWeight = FontWeight.Bold) },
            text = { Text(tr(isBn, "সাইরেন না বাজিয়ে আপনার বিশ্বস্ত নম্বরে গোপন GPS SMS ও কল পাঠানো হবে।", "Silently sends GPS SMS & emergency call without siren."), color = palette.textSecondary) },
            confirmButton = {
                Button(
                    onClick = {
                        showSosConfirm = false
                        AntiTheftManager.triggerCovertSos(context)
                        auditEvents = prefs.getSecurityEvents()
                        Toast.makeText(context, tr(isBn, "গোপন SOS পাঠানো হয়েছে", "Covert SOS sent"), Toast.LENGTH_SHORT).show()
                    },
                    colors = ButtonDefaults.buttonColors(containerColor = Color(0xFFEF4444))
                ) { Text(tr(isBn, "পাঠান", "Send SOS")) }
            },
            dismissButton = { TextButton(onClick = { showSosConfirm = false }) { Text(tr(isBn, "বাতিল", "Cancel")) } }
        )
    }
}

fun isNotificationAccessGranted(context: Context): Boolean {
    val flat = Settings.Secure.getString(context.contentResolver, "enabled_notification_listeners") ?: return false
    val cn = ComponentName(context, LexoraListenerService::class.java).flattenToString()
    return flat.split(":").any { TextUtils.equals(it, cn) }
}
