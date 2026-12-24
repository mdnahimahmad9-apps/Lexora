package com.lexora.app.ui

import android.content.Intent
import android.provider.Settings
import android.speech.tts.TextToSpeech
import android.widget.Toast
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
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.RestartAlt
import androidx.compose.material.icons.rounded.VolumeUp
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import com.lexora.app.data.LexoraPrefs
import com.lexora.app.engine.AlarmVolumeLink
import com.lexora.app.engine.AudioOutputChannel
import com.lexora.app.engine.EqPreset
import com.lexora.app.engine.MasterAudioPipeline
import com.lexora.app.engine.NativeAudioBridge
import com.lexora.app.service.LexoraVolumeAccessibilityService

@Composable
fun AudioDspSystemTabScreen(
    prefs: LexoraPrefs,
    palette: LexoraPalette,
    isBn: Boolean,
    tts: TextToSpeech?
) {
    val context = LocalContext.current

    var indVolume by remember { mutableIntStateOf(prefs.independentVolumePct) }
    var linkAlarm by remember { mutableStateOf(prefs.linkVolumeToAlarm) }
    var alarmLevel by remember { mutableIntStateOf(AlarmVolumeLink.currentVolume(context)) }
    val alarmMax = remember { AlarmVolumeLink.maxVolume(context) }
    var preAmpDb by remember { mutableIntStateOf(prefs.preAmpBoostDb) }
    var clarityPct by remember { mutableIntStateOf(prefs.vocalClarityPct) }
    var ambientBoost by remember { mutableStateOf(prefs.ambientClarityBoost) }
    var spatialStereo by remember { mutableStateOf(prefs.spatialStereoEnabled) }
    var whisperNight by remember { mutableStateOf(prefs.whisperNightMode) }
    var deEsser by remember { mutableStateOf(prefs.deEsserEnabled) }
    var fadeInRamp by remember { mutableStateOf(prefs.fadeInRampEnabled) }
    var nightSoft by remember { mutableStateOf(prefs.nightSoftVolumeEnabled) }
    var eqPreset by remember { mutableStateOf(prefs.eqPreset) }
    var outChannel by remember { mutableStateOf(prefs.audioOutputChannel) }
    var overrideHwVol by remember { mutableStateOf(prefs.overrideHardwareVolume) }

    var volOrbServiceOn by remember { mutableStateOf(LexoraVolumeAccessibilityService.isServiceEnabled(context)) }
    var volOrbEnabled by remember { mutableStateOf(LexoraVolumeAccessibilityService.isVolumeHudEnabled(context)) }

    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) {
        volOrbServiceOn = LexoraVolumeAccessibilityService.isServiceEnabled(context)
        volOrbEnabled = LexoraVolumeAccessibilityService.isVolumeHudEnabled(context)
        indVolume = prefs.independentVolumePct
        linkAlarm = prefs.linkVolumeToAlarm
        alarmLevel = AlarmVolumeLink.currentVolume(context)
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
                        Text(tr(isBn, "অডিও DSP ল্যাব", "Audio DSP Lab"), color = palette.textPrimary, fontSize = 20.sp, fontWeight = FontWeight.ExtraBold)
                        Text(
                            if (NativeAudioBridge.isNativeAvailable) "C++ Oboe NEON • Chunked 0ms" else "Kotlin DSP Engine",
                            color = palette.emerald, fontSize = 11.sp, fontWeight = FontWeight.SemiBold
                        )
                    }
                }
                Button(
                    onClick = {
                        com.lexora.app.voice.SmartMultilingualVoiceEngine.speak(
                            context = context,
                            tts = tts,
                            text = if (isBn) "নেক্সোরা DSP সচল। গেইন $indVolume শতাংশ, EQ ${eqPreset.name.lowercase().replace("_", " ")}।" else "Lexora DSP active. Gain $indVolume percent, EQ ${eqPreset.name.lowercase().replace("_", " ")}.",
                            prefs = prefs,
                            priority = com.lexora.app.voice.SpeakPriority.URGENT
                        )
                    },
                    colors = ButtonDefaults.buttonColors(containerColor = palette.primary, contentColor = palette.bgDeep),
                    shape = RoundedCornerShape(50)
                ) {
                    Icon(Icons.Rounded.PlayArrow, null, modifier = Modifier.size(16.dp))
                    Spacer(Modifier.width(4.dp))
                    Text(tr(isBn, "DSP টেস্ট", "Test"), fontWeight = FontWeight.Bold, fontSize = 11.sp)
                }
            }
        }

        // 1. Independent App Volume Orb & Stream Routing
        item {
            OsSectionHeader(
                tr(isBn, "স্বাধীন App Volume ও ফ্লোটিং লোগো", "Independent App Volume & Floating Logo"),
                palette,
                badgeText = if (volOrbServiceOn) "LOGO ACTIVE" else "SETUP"
            )
            OsBentoCard(palette = palette) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.weight(1f)) {
                        Icon(
                            Icons.Rounded.VolumeUp,
                            null,
                            tint = if (volOrbServiceOn) palette.emerald else Color(0xFFF59E0B),
                            modifier = Modifier.size(20.dp)
                        )
                        Spacer(Modifier.width(8.dp))
                        Column {
                            Text(
                                if (volOrbServiceOn) tr(isBn, "ভলিউম লোগো সার্ভিস সচল", "Volume Logo Service Active")
                                else tr(isBn, "ভলিউম লোগো সার্ভিস চালু করুন", "Enable Volume Logo Service"),
                                color = palette.textPrimary, fontWeight = FontWeight.Bold, fontSize = 13.sp
                            )
                            Text(
                                tr(isBn, "হোম ও লক স্ক্রিনে Lexora লোগো — ট্যাপ করলেই রঙিন লম্বালম্বী স্লাইডার", "Lexora logo on home & lock screen — tap for a vertical colored slider"),
                                color = palette.textSecondary, fontSize = 11.sp
                            )
                        }
                    }
                    FilledTonalButton(
                        onClick = {
                            if (volOrbServiceOn) {
                                LexoraVolumeAccessibilityService.showHudPreview(context)
                            } else {
                                runCatching { context.startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)) }
                                Toast.makeText(
                                    context,
                                    tr(isBn, "Accessibility-তে গিয়ে 'Lexora Volume Orb' চালু করুন", "Enable 'Lexora Volume Orb' in Accessibility"),
                                    Toast.LENGTH_LONG
                                ).show()
                            }
                        },
                        shape = RoundedCornerShape(50)
                    ) {
                        Text(if (volOrbServiceOn) tr(isBn, "দেখুন", "Open") else tr(isBn, "চালু", "Enable"), fontSize = 11.sp, fontWeight = FontWeight.Bold)
                    }
                }

                Spacer(Modifier.height(6.dp))
                OsToggleRow(
                    tr(isBn, "পাশে ছোট তীর (অ্যাপ ভলিউম স্লাইডার)", "Small Edge Arrow (App Volume Slider)"),
                    tr(isBn, "পাশের ছোট তীরে চাপ দিলে শুধু অ্যাপের ভলিউমের স্লাইডার আসবে। তীর টেনে উপরে-নিচে সরানো যায়", "Tap the edge arrow to open the app-volume slider. Drag the arrow up/down to move it"),
                    volOrbEnabled, palette
                ) {
                    volOrbEnabled = it
                    LexoraVolumeAccessibilityService.setVolumeHudEnabled(context, it)
                }

                OsToggleRow(
                    tr(isBn, "স্বাধীন অডিও স্ট্রিম (LEXORA_DEDICATED)", "Dedicated Stream Isolation"),
                    tr(isBn, "ফোনের মিডিয়া ভলিউম থেকে সম্পূর্ণ আলাদা রাখে", "Keeps Lexora separate from phone media volume"),
                    outChannel == AudioOutputChannel.LEXORA_DEDICATED, palette
                ) { useDedicated ->
                    val next = if (useDedicated) AudioOutputChannel.LEXORA_DEDICATED else AudioOutputChannel.MEDIA
                    outChannel = next
                    prefs.audioOutputChannel = next
                }

                Spacer(Modifier.height(4.dp))
                Text(tr(isBn, "অডিও আউটপুট চ্যানেল", "Audio Stream Channel"), color = palette.primary, fontSize = 12.sp, fontWeight = FontWeight.Bold)
                Row(modifier = Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    AudioOutputChannel.entries.forEach { ch ->
                        FilterChip(selected = outChannel == ch, onClick = { outChannel = ch; prefs.audioOutputChannel = ch }, label = { Text(ch.name, fontSize = 11.sp) })
                    }
                }

                OsToggleRow(
                    tr(isBn, "হার্ডওয়্যার ভলিউম সাময়িক বাড়ানো", "Temporarily Raise Hardware Stream"),
                    tr(isBn, "বন্ধ থাকলে শুধু অ্যাপের নিজের ভলিউম কাজ করবে", "Keep OFF to use app volume only"),
                    overrideHwVol, palette
                ) { overrideHwVol = it; prefs.overrideHardwareVolume = it }
            }
        }

        // 2. Biquad EQ Curve, Gain & Pre-Amp
        item {
            OsSectionHeader(tr(isBn, "Biquad Parametric EQ ও ৩০০% গেইন", "Biquad Parametric EQ & 300% Gain"), palette)
            OsBentoCard(palette = palette) {
                EqResponseCurveCanvas(eqPreset, clarityPct, deEsser, palette)
                Spacer(Modifier.height(10.dp))

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        if (linkAlarm)
                            tr(isBn, "ফোনের অ্যালার্ম ভলিউম: $alarmLevel/$alarmMax", "Phone alarm volume: $alarmLevel/$alarmMax")
                        else
                            tr(isBn, "ভলিউম গেইন: $indVolume%", "Voice Gain: $indVolume%"),
                        color = palette.primary, fontSize = 13.sp, fontWeight = FontWeight.Bold, style = TabularTextStyle
                    )
                    TextButton(onClick = {
                        prefs.resetAudioToFactoryPure()
                        MasterAudioPipeline.clearClipCache()
                        indVolume = 100; preAmpDb = 0; clarityPct = 0; ambientBoost = false
                        spatialStereo = false; whisperNight = false; deEsser = false
                        eqPreset = EqPreset.FLAT_PURE; overrideHwVol = false
                        Toast.makeText(context, tr(isBn, "পিওর ডিফল্টে রিসেট হয়েছে", "Reset to Factory Pure"), Toast.LENGTH_SHORT).show()
                    }) {
                        Icon(Icons.Rounded.RestartAlt, null, tint = palette.primary, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(4.dp))
                        Text(tr(isBn, "পিওর রিসেট", "Factory Pure"), color = palette.primary, fontSize = 11.sp, fontWeight = FontWeight.Bold)
                    }
                }
                OsToggleRow(
                    tr(isBn, "অ্যাপ ভলিউম ফোনের অ্যালার্মের সাথে যুক্ত", "Link app volume to phone alarm"),
                    tr(isBn, "অ্যালার্মের ভলিউম বাড়ালে অ্যাপের আওয়াজ বাড়বে, কমালে কমবে", "Raise the alarm volume and Lexora speaks louder; lower it and Lexora gets quieter"),
                    linkAlarm, palette
                ) { wantOn ->
                    linkAlarm = wantOn
                    prefs.linkVolumeToAlarm = wantOn
                    if (wantOn) {
                        indVolume = 100
                        prefs.independentVolumePct = 100
                        alarmLevel = AlarmVolumeLink.currentVolume(context)
                    }
                    MasterAudioPipeline.clearClipCache(context)
                }
                if (linkAlarm) {
                    OmegaSlider(
                        alarmLevel.toFloat(),
                        {
                            alarmLevel = it.toInt()
                            AlarmVolumeLink.setVolume(context, alarmLevel)
                        },
                        0f..alarmMax.toFloat(),
                        palette
                    )
                    Text(
                        tr(isBn, "অ্যালার্ম ও অ্যাপের সাউন্ড একই ভলিউমে চলছে", "Lexora and the phone alarm now share one volume"),
                        color = palette.textSecondary, fontSize = 10.sp
                    )
                } else {
                    OmegaSlider(indVolume.toFloat(), { indVolume = it.toInt(); prefs.independentVolumePct = indVolume }, 10f..300f, palette)
                }

                Text(
                    tr(isBn, "ম্যানুয়াল প্রি-অ্যাম্প বুস্ট: +$preAmpDb dB", "Pre-Amp Boost: +$preAmpDb dB"),
                    color = palette.textPrimary, fontSize = 12.sp, fontWeight = FontWeight.SemiBold, style = TabularTextStyle
                )
                OmegaSlider(preAmpDb.toFloat(), { preAmpDb = it.toInt(); prefs.preAmpBoostDb = preAmpDb }, 0f..18f, palette)

                Text(
                    tr(isBn, "ভোকাল ক্ল্যারিটি: $clarityPct%", "Vocal Clarity: $clarityPct%"),
                    color = palette.textPrimary, fontSize = 12.sp, fontWeight = FontWeight.SemiBold, style = TabularTextStyle
                )
                OmegaSlider(clarityPct.toFloat(), { clarityPct = it.toInt(); prefs.vocalClarityPct = clarityPct }, 0f..100f, palette)

                Spacer(Modifier.height(4.dp))
                Text(tr(isBn, "EQ সাউন্ড প্রোফাইল", "Parametric EQ Preset"), color = palette.primary, fontSize = 12.sp, fontWeight = FontWeight.Bold)
                Row(modifier = Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    EqPreset.entries.forEach { preset ->
                        FilterChip(
                            selected = eqPreset == preset,
                            onClick = { eqPreset = preset; prefs.eqPreset = preset },
                            label = { Text(preset.name.replace("_", " "), fontSize = 11.sp) }
                        )
                    }
                }
            }
        }

        // 3. Spatial & Acoustic Enhancements
        item {
            OsSectionHeader(tr(isBn, "Spatial Stereo ও অ্যাকুস্টিক শিল্ড", "Spatial Stereo & Acoustic Shield"), palette)
            OsBentoCard(palette = palette) {
                OsToggleRow(
                    tr(isBn, "Spatial Stereo Haas (হেডফোন 3D)", "Spatial Stereo Haas (Headset 3D)"),
                    tr(isBn, "শুধু ইয়ারফোনে থ্রি-ডি বিস্তৃত সাউন্ড (স্পিকারে নিরাপদ বাইপাস)", "Binaural spatial width on earphones"),
                    spatialStereo, palette
                ) { spatialStereo = it; prefs.spatialStereoEnabled = it }

                OsToggleRow(
                    tr(isBn, "নাইট হুইস্পার মোড", "Night Whisper Mode"),
                    tr(isBn, "রাতের বেলা কোমল ও নিম্ন-স্পাইক ভয়েস", "Ultra-soft damped acoustic profile"),
                    whisperNight, palette
                ) { whisperNight = it; prefs.whisperNightMode = it }

                OsToggleRow(
                    tr(isBn, "আউটডোর অ্যাম্বিয়েন্ট RMS লেভেলিং", "Outdoor Ambient RMS Leveling"),
                    tr(isBn, "NEON দিয়ে আস্তে শোনা মেসেজ ব্যালেন্স করবে", "Dynamically lifts soft TTS audio"),
                    ambientBoost, palette
                ) { ambientBoost = it; prefs.ambientClarityBoost = it }

                OsToggleRow(
                    tr(isBn, "Biquad De-Esser (৬.৫kHz সফট কাট)", "Biquad De-Esser (6.5kHz Cut)"),
                    tr(isBn, "তীক্ষ্ণ 'স/শ' ঝনঝনানি কমাবে", "Removes harsh vocal sibilance"),
                    deEsser, palette
                ) { deEsser = it; prefs.deEsserEnabled = it }

                OsToggleRow(
                    tr(isBn, "৫৫ms স্মুথ ফেড-ইন র‍্যাম্প", "55ms Smooth Volume Fade-In"),
                    tr(isBn, "হঠাৎ চমকে ওঠা বন্ধ করে কোমলভাবে শুরু", "Prevents sudden loud audio startle"),
                    fadeInRamp, palette
                ) { fadeInRamp = it; prefs.fadeInRampEnabled = it }

                OsToggleRow(
                    tr(isBn, "রাত ১১টা–৬টা অটো-সফট ভলিউম", "Late-Night Soft Scaling (11PM–6AM)"),
                    tr(isBn, "রাতে VIP কল এলেও ৫৮% সফট ভলিউমে বলবে", "Scales night audio cleanly"),
                    nightSoft, palette
                ) { nightSoft = it; prefs.nightSoftVolumeEnabled = it }
            }
        }
    }
}
