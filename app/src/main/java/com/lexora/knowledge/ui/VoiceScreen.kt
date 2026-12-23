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
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.GraphicEq
import androidx.compose.material.icons.rounded.NotificationsActive
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.RecordVoiceOver
import androidx.compose.material.icons.rounded.VolumeUp
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.app.NotificationManagerCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.lexora.knowledge.data.LexoraPrefs
import com.lexora.knowledge.service.AssistantExchange
import com.lexora.knowledge.ui.theme.LexoraColors
import com.lexora.knowledge.ui.theme.LexoraGradient
import com.lexora.knowledge.ui.theme.LexoraGradientCool
import com.lexora.knowledge.ui.theme.LexoraGradientWarm
import com.lexora.knowledge.voice.LexoraVoiceEngine
import java.util.Locale

@Composable
fun VoiceScreen(
    isBn: Boolean,
    exchange: AssistantExchange,
    onRequestListen: () -> Unit,
    onOpenNotificationSettings: () -> Unit
) {
    val context = LocalContext.current
    val prefs = remember { LexoraPrefs.get() }
    val state by LexoraVoiceEngine.state.collectAsStateWithLifecycle()
    val revision by prefs.revision.collectAsStateWithLifecycle()

    var rate by remember(revision) { mutableStateOf(prefs.speechRate) }
    var pitch by remember(revision) { mutableStateOf(prefs.speechPitch) }
    var filter by remember { mutableStateOf("all") }
    var showVoices by remember { mutableStateOf(false) }
    val listenerEnabled = remember(revision) {
        runCatching {
            NotificationManagerCompat.getEnabledListenerPackages(context).contains(context.packageName)
        }.getOrDefault(false)
    }
    var notificationsOn by remember(revision) { mutableStateOf(prefs.notificationsEnabled) }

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
                    if (isBn) "ভয়েস স্টুডিও" else "Voice studio",
                    style = MaterialTheme.typography.headlineMedium,
                    color = LexoraColors.TextPrimary
                )
                Text(
                    if (isBn) "ফোনের সিস্টেম TTS — আলাদা কোনো ভয়েস ইঞ্জিন নেই"
                    else "Phone system TTS — no extra voice engine inside",
                    style = MaterialTheme.typography.bodySmall,
                    color = LexoraColors.TextSecondary
                )
            }
        }

        Spacer(Modifier.height(18.dp))

        // Engine + locked voice
        GlassCard(accent = LexoraGradient) {
            Column {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Box(
                        modifier = Modifier
                            .size(42.dp)
                            .clip(RoundedCornerShape(14.dp))
                            .background(LexoraColors.Indigo.copy(alpha = 0.2f)),
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(Icons.Rounded.GraphicEq, null, tint = LexoraColors.Cyan, modifier = Modifier.size(22.dp))
                    }
                    Spacer(Modifier.width(12.dp))
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            if (isBn) "সিস্টেম ভয়েস ইঞ্জিন" else "System voice engine",
                            style = MaterialTheme.typography.titleMedium,
                            color = LexoraColors.TextPrimary
                        )
                        Text(
                            state.engineName,
                            style = MaterialTheme.typography.bodySmall,
                            color = LexoraColors.TextSecondary
                        )
                    }
                    InfoChip(
                        text = when {
                            state.capturing -> if (isBn) "ক্যাপচার…" else "Capturing…"
                            state.ready -> if (isBn) "প্রস্তুত" else "Ready"
                            else -> if (isBn) "চালু হচ্ছে" else "Starting"
                        },
                        color = if (state.ready) LexoraColors.Mint else LexoraColors.Amber
                    )
                }
                Spacer(Modifier.height(14.dp))
                KeyValueRow(if (isBn) "ফোনের ডিফল্ট ভয়েস" else "Phone default voice", state.defaultVoiceName ?: "—")
                Spacer(Modifier.height(6.dp))
                KeyValueRow(if (isBn) "লক করা ভয়েস" else "Locked voice", state.selectedVoiceName ?: "—")

                Spacer(Modifier.height(12.dp))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    LexoraPill(
                        text = if (showVoices) (if (isBn) "তালিকা লুকান" else "Hide list") else (if (isBn) "ভয়েস বদলান" else "Change voice"),
                        selected = showVoices,
                        onClick = { showVoices = !showVoices }
                    )
                    Spacer(Modifier.width(8.dp))
                    if (state.voices.isNotEmpty()) {
                        Text(
                            if (isBn) "${state.voices.size} টি ভয়েস পাওয়া গেছে" else "${state.voices.size} voices found",
                            color = LexoraColors.TextMuted,
                            fontSize = 11.sp
                        )
                    }
                }

                if (showVoices) {
                    Spacer(Modifier.height(10.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        val filters = listOf("all" to (if (isBn) "সব" else "All"), "bn" to "বাংলা", "ar" to "العربية", "en" to "English")
                        for ((key, label) in filters) {
                            LexoraPill(text = label, selected = filter == key) { filter = key }
                        }
                    }
                    Spacer(Modifier.height(8.dp))
                    val filtered = state.voices.filter { filter == "all" || it.language == filter }.take(40)
                    if (filtered.isEmpty()) {
                        Text(
                            if (isBn) "এই ভাষার কোনো ভয়েস ফোনে নেই। ফোনের TTS সেটিংসে ভাষা ডাউনলোড করুন।"
                            else "No voice for this language on the phone. Download it in system TTS settings.",
                            color = LexoraColors.TextSecondary,
                            fontSize = 12.sp
                        )
                    } else {
                        for (v in filtered) {
                            val selected = v.name == state.selectedVoiceName
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(RoundedCornerShape(12.dp))
                                    .padding(vertical = 6.dp, horizontal = 4.dp)
                                    .clickableNoIndication {
                                        LexoraVoiceEngine.selectVoice(v.name)
                                    },
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Icon(
                                    if (selected) Icons.Rounded.CheckCircle else Icons.Rounded.VolumeUp,
                                    null,
                                    tint = if (selected) LexoraColors.Mint else LexoraColors.TextMuted,
                                    modifier = Modifier.size(18.dp)
                                )
                                Spacer(Modifier.width(8.dp))
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        v.name,
                                        color = if (selected) LexoraColors.TextPrimary else LexoraColors.TextSecondary,
                                        fontSize = 12.sp,
                                        fontWeight = if (selected) FontWeight.Bold else FontWeight.Normal,
                                        maxLines = 1
                                    )
                                    Text(
                                        v.languageTag + (if (v.needsNetwork) (if (isBn) " · নেটওয়ার্ক লাগে" else " · needs network") else (if (isBn) " · অফলাইন" else " · offline")),
                                        color = LexoraColors.TextMuted,
                                        fontSize = 10.5.sp
                                    )
                                }
                            }
                        }
                    }
                }
                Spacer(Modifier.height(12.dp))
                Text(
                    if (state.lastError != null) state.lastError!! else
                        if (isBn) "যে ভয়েস নিচে বেছে নেওয়া হবে, সেটিই বাংলা, আরবি ও ইংরেজি — তিন ভাষাতেই ব্যবহার হবে।"
                        else "The voice you choose below is used for Bangla, Arabic and English alike.",
                    color = if (state.lastError != null) LexoraColors.Rose else LexoraColors.TextSecondary,
                    fontSize = 12.sp,
                    lineHeight = 18.sp
                )
            }
        }

        Spacer(Modifier.height(16.dp))

        // Voice lock mode
        GlassCard(accent = LexoraGradientCool) {
            Column {
                Text(
                    if (isBn) "এক কণ্ঠের নিয়ম" else "One-voice rule",
                    style = MaterialTheme.typography.titleMedium,
                    color = LexoraColors.TextPrimary
                )
                Spacer(Modifier.height(4.dp))
                Text(
                    if (isBn) "স্মার্ট: লক করা ভয়েস যে ভাষা সমর্থন করে সেখানে সেটিই, না পারলে একই ইঞ্জিনের নিকটতম অফলাইন ভয়েস (একই গতি ও পিচে)। ফোর্স: সব ভাষা লক করা ভয়েসেই পাঠানো হয়।"
                    else "Smart: use the locked voice where it supports the language, else the nearest offline voice of the same engine (same rate and pitch). Force: send every language to the locked voice.",
                    color = LexoraColors.TextSecondary,
                    fontSize = 12.sp,
                    lineHeight = 18.sp
                )
                Spacer(Modifier.height(12.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    LexoraPill(
                        text = if (isBn) "স্মার্ট" else "Smart",
                        selected = prefs.voiceLockMode == "smart"
                    ) { prefs.voiceLockMode = "smart" }
                    LexoraPill(
                        text = if (isBn) "ফোর্স (একই ভয়েস)" else "Force (same voice)",
                        selected = prefs.voiceLockMode == "force",
                        accent = LexoraGradientWarm
                    ) { prefs.voiceLockMode = "force" }
                }

                Spacer(Modifier.height(16.dp))
                SliderRow(
                    label = if (isBn) "কথার গতি" else "Speech rate",
                    valueText = String.format(Locale.US, "%.2fx", rate),
                    value = rate,
                    range = 0.5f..2.0f,
                    onChange = { rate = it },
                    onFinished = { prefs.speechRate = rate }
                )
                Spacer(Modifier.height(6.dp))
                SliderRow(
                    label = if (isBn) "কণ্ঠের পিচ" else "Pitch",
                    valueText = String.format(Locale.US, "%.2fx", pitch),
                    value = pitch,
                    range = 0.5f..2.0f,
                    onChange = { pitch = it },
                    onFinished = { prefs.speechPitch = pitch }
                )
            }
        }

        Spacer(Modifier.height(16.dp))

        // Samples
        GlassCard(accent = LexoraGradientWarm) {
            Column {
                Text(
                    if (isBn) "তিন ভাষায় শুনুন" else "Listen in three languages",
                    style = MaterialTheme.typography.titleMedium,
                    color = LexoraColors.TextPrimary
                )
                Spacer(Modifier.height(4.dp))
                Text(
                    if (isBn) "একই সিলেক্ট করা কণ্ঠেই বাংলা, আরবি আর ইংরেজি পড়বে। মিশ্র বাক্যে ভাষা নিজে বদলাবে।"
                    else "The same selected voice reads Bangla, Arabic and English. Mixed sentences switch language by script.",
                    color = LexoraColors.TextSecondary,
                    fontSize = 12.sp
                )
                Spacer(Modifier.height(12.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    LexoraPill(
                        text = "বাংলা",
                        selected = false,
                        accent = LexoraGradientCool,
                        modifier = Modifier.weight(1f)
                    ) { LexoraVoiceEngine.speak("আজ শুক্রবার, আকাশ পরিষ্কার। বাংলায় কথা বলছি আপনার নিজের কণ্ঠে।") }
                    LexoraPill(
                        text = "English",
                        selected = false,
                        accent = LexoraGradientCool,
                        modifier = Modifier.weight(1f)
                    ) { LexoraVoiceEngine.speak("Today is Friday. I am speaking English with your own system voice.") }
                }
                Spacer(Modifier.height(8.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    LexoraPill(
                        text = "العربية",
                        selected = false,
                        accent = LexoraGradientWarm,
                        modifier = Modifier.weight(1f)
                    ) { LexoraVoiceEngine.speak("اليوم يوم الجمعة. أنا أتحدث العربية بصوتك.") }
                    LexoraPill(
                        text = if (isBn) "মিশ্র বাক্য" else "Mixed",
                        selected = false,
                        accent = LexoraGradient,
                        modifier = Modifier.weight(1f)
                    ) {
                        LexoraVoiceEngine.speak(
                            "Hello, আমি বাংলায় বলছি, وأنا أتحدث العربية أيضاً. আজ ২৫ ডিসেম্বর ২০২৬।"
                        )
                    }
                }
                Spacer(Modifier.height(12.dp))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    GradientButton(
                        text = if (state.speaking) (if (isBn) "থামান" else "Stop") else (if (isBn) "চালু নমুনা" else "Play sample"),
                        icon = Icons.Rounded.VolumeUp,
                        onClick = {
                            if (state.speaking) LexoraVoiceEngine.stop()
                            else LexoraVoiceEngine.speak(
                                if (isBn) "লেক্সোরা ভয়েস ইঞ্জিন প্রস্তুত। বাংলা, আরবি আর ইংরেজি, সব একই কণ্ঠে।"
                                else "Lexora voice engine is ready. Bangla, Arabic and English, all in one voice."
                            )
                        }
                    )
                }
            }
        }

        Spacer(Modifier.height(16.dp))

        // Reference sample (zero-touch voice capture)
        GlassCard(accent = listOf(LexoraColors.Cyan, LexoraColors.Mint)) {
            Column {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        if (isBn) "সিস্টেম ভয়েস ক্যাপচার" else "System voice capture",
                        style = MaterialTheme.typography.titleMedium,
                        color = LexoraColors.TextPrimary,
                        modifier = Modifier.weight(1f)
                    )
                    InfoChip(
                        text = if (state.profile.createdAt > 0L) (if (isBn) "সংরক্ষিত" else "Saved") else (if (isBn) "নেওয়া হচ্ছে" else "Pending"),
                        color = if (state.profile.createdAt > 0L) LexoraColors.Mint else LexoraColors.Amber
                    )
                }
                Spacer(Modifier.height(4.dp))
                Text(
                    if (isBn) "মাইক্রোফোন ছাড়াই: সিস্টেম TTS দিয়ে একটি ক্যালিব্রেশন বাক্য WAV ফাইলে রেন্ডার করে সেই ভয়েসের পিচ ও উজ্জ্বলতা মাপা হয়। ভয়েস বদলালে নিজেই আবার ক্যাপচার হয়।"
                    else "No microphone needed: the system TTS renders a calibration sentence to WAV and the voice's pitch and brightness are measured. It re-captures by itself when the voice changes.",
                    color = LexoraColors.TextSecondary,
                    fontSize = 12.sp,
                    lineHeight = 18.sp
                )
                Spacer(Modifier.height(12.dp))
                KeyValueRow(
                    if (isBn) "মাপা পিচ" else "Measured pitch",
                    if (state.profile.pitchHz > 0f) String.format(Locale.US, "%.1f Hz", state.profile.pitchHz) else "—"
                )
                Spacer(Modifier.height(5.dp))
                KeyValueRow(
                    if (isBn) "উজ্জ্বলতা (zero-crossing)" else "Brightness (zero-crossing)",
                    if (state.profile.brightness > 0f) String.format(Locale.US, "%.0f /s", state.profile.brightness) else "—"
                )
                Spacer(Modifier.height(5.dp))
                KeyValueRow(
                    if (isBn) "নমুনার দৈর্ঘ্য" else "Sample length",
                    if (state.profile.durationMs > 0L) "${state.profile.durationMs / 1000.0}s WAV" else "—"
                )
                Spacer(Modifier.height(12.dp))
                GradientButton(
                    text = if (state.capturing) (if (isBn) "ক্যাপচার চলছে…" else "Capturing…") else (if (isBn) "আবার ক্যাপচার করুন" else "Capture again"),
                    icon = Icons.Rounded.Refresh,
                    gradient = listOf(LexoraColors.Mint, LexoraColors.Cyan),
                    enabled = !state.capturing && state.ready,
                    onClick = { LexoraVoiceEngine.captureReference() }
                )
            }
        }

        Spacer(Modifier.height(16.dp))

        // Notification reader
        GlassCard(accent = LexoraGradientCool) {
            Column {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Box(
                        modifier = Modifier
                            .size(38.dp)
                            .clip(RoundedCornerShape(13.dp))
                            .background(LexoraColors.Cyan.copy(alpha = 0.16f)),
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(Icons.Rounded.NotificationsActive, null, tint = LexoraColors.Cyan, modifier = Modifier.size(20.dp))
                    }
                    Spacer(Modifier.width(11.dp))
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            if (isBn) "নোটিফিকেশন পড়ে শোনাও" else "Read notifications aloud",
                            style = MaterialTheme.typography.titleMedium,
                            color = LexoraColors.TextPrimary
                        )
                        Text(
                            if (listenerEnabled) (if (isBn) "অনুমতি দেওয়া আছে" else "Access granted")
                            else (if (isBn) "অনুমতি দরকার" else "Access needed"),
                            color = if (listenerEnabled) LexoraColors.Mint else LexoraColors.Amber,
                            fontSize = 11.5.sp
                        )
                    }
                    Switch(
                        checked = notificationsOn,
                        onCheckedChange = { checked ->
                            if (checked && !listenerEnabled) {
                                onOpenNotificationSettings()
                            } else {
                                notificationsOn = checked
                                prefs.notificationsEnabled = checked
                            }
                        },
                        colors = SwitchDefaults.colors(
                            checkedThumbColor = Color.White,
                            checkedTrackColor = LexoraColors.Indigo,
                            uncheckedThumbColor = LexoraColors.TextSecondary,
                            uncheckedTrackColor = LexoraColors.CardHigh
                        )
                    )
                }
                if (!listenerEnabled) {
                    Spacer(Modifier.height(10.dp))
                    LexoraPill(
                        text = if (isBn) "নোটিফিকেশন অ্যাক্সেস চালু করুন" else "Open notification access",
                        selected = false,
                        accent = LexoraGradientCool
                    ) { onOpenNotificationSettings() }
                }
                if (prefs.lastSpoken.isNotBlank()) {
                    Spacer(Modifier.height(10.dp))
                    Text(
                        if (isBn) "সর্বশেষ পড়া: ${prefs.lastSpoken.take(140)}" else "Last spoken: ${prefs.lastSpoken.take(140)}",
                        color = LexoraColors.TextMuted,
                        fontSize = 11.sp,
                        maxLines = 2
                    )
                }
            }
        }

        Spacer(Modifier.height(16.dp))

        // Ask assistant
        GlassCard(accent = LexoraGradientWarm) {
            Column {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            if (isBn) "হাতে-না-হাতে প্রশ্ন" else "Hands-free question",
                            style = MaterialTheme.typography.titleMedium,
                            color = LexoraColors.TextPrimary
                        )
                        Spacer(Modifier.height(3.dp))
                        Text(
                            if (isBn) "ফোনের অফলাইন স্পিচ রিকগনিশন ব্যবহার করে প্রশ্ন করুন। উত্তর সিস্টেম ভয়েসে শোনা যাবে।"
                            else "Ask with the phone's offline speech recognition. The answer is spoken by the system voice.",
                            color = LexoraColors.TextSecondary,
                            fontSize = 12.sp
                        )
                    }
                    Spacer(Modifier.width(10.dp))
                    VoiceOrb(listening = exchange.isListening, size = 68.dp) { onRequestListen() }
                }
                if (exchange.error != null) {
                    Spacer(Modifier.height(8.dp))
                    Text(exchange.error, color = LexoraColors.Rose, fontSize = 12.sp)
                }
                if (exchange.answer.isNotBlank()) {
                    Spacer(Modifier.height(10.dp))
                    Text("“${exchange.question}”", color = LexoraColors.Cyan, fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                    Spacer(Modifier.height(4.dp))
                    Text(exchange.answer, style = MaterialTheme.typography.bodyMedium, color = LexoraColors.TextPrimary)
                }
            }
        }

        Spacer(Modifier.height(30.dp))
    }
}

@Composable
private fun KeyValueRow(label: String, value: String) {
    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
        Text(label, color = LexoraColors.TextSecondary, fontSize = 12.5.sp, modifier = Modifier.weight(1f))
        Text(
            value,
            color = LexoraColors.TextPrimary,
            fontSize = 12.5.sp,
            fontWeight = FontWeight.SemiBold,
            maxLines = 1
        )
    }
}

@Composable
private fun SliderRow(
    label: String,
    valueText: String,
    value: Float,
    range: ClosedFloatingPointRange<Float>,
    onChange: (Float) -> Unit,
    onFinished: () -> Unit
) {
    Column {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(label, color = LexoraColors.TextSecondary, fontSize = 12.5.sp, modifier = Modifier.weight(1f))
            Text(valueText, color = LexoraColors.Cyan, fontSize = 12.5.sp, fontWeight = FontWeight.Bold)
        }
        Slider(
            value = value,
            onValueChange = onChange,
            onValueChangeFinished = onFinished,
            valueRange = range,
            colors = SliderDefaults.colors(
                thumbColor = LexoraColors.Cyan,
                activeTrackColor = LexoraColors.Indigo,
                inactiveTrackColor = LexoraColors.CardHigh
            )
        )
    }
}

/** Clickable without ripple, keeps the row visuals calm. */
@Composable
private fun Modifier.clickableNoIndication(onClick: () -> Unit): Modifier {
    return this.then(
        clickable(
            interactionSource = remember { androidx.compose.foundation.interaction.MutableInteractionSource() },
            indication = null
        ) { onClick() }
    )
}
