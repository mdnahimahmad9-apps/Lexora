package com.lexora.app.data

import android.content.Context
import android.content.SharedPreferences
import android.os.Looper
import com.lexora.app.engine.AudioOutputChannel
import com.lexora.app.engine.ChimeStyle
import com.lexora.app.engine.EqPreset
import com.lexora.app.security.LexoraHardwareCrypto
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import org.json.JSONArray
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale
import java.util.UUID
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

enum class SmartProfile { NORMAL, OFFICE, RIDING, NIGHT, DRIVING, STUDY }
enum class ReadMode { TITLE_ONLY, FULL_MESSAGE, SMART_SUMMARY }
enum class MediaBehavior { DUCK, PAUSE, IGNORE }
enum class LuxuryTheme {
    FOLLOW_SYSTEM,
    SOLAR_EMBER,
    MIDNIGHT_PRISM,
    ROYAL_ORCHID,
    CORAL_BLOOM,
    TITAN_SLATE,
    GLACIER_GLASS
}

enum class AppLogoStyle(
    val titleEn: String,
    val titleBn: String,
    val subtitleEn: String,
    val subtitleBn: String
) {
    PRISM_ORIGINAL(
        "Prism Classic",
        "প্রিজম ক্লাসিক",
        "Original App Logo",
        "অরিজিনাল অ্যাপ লোগো"
    ),
    EMERALD_ROYAL(
        "Custom Logo 2",
        "কাস্টম লোগো ২",
        "Signature Crest",
        "আপনার দেওয়া লোগো ২"
    ),
    OBSIDIAN_CYBER(
        "Custom Logo 3",
        "কাস্টম লোগো ৩",
        "Royal Emblem",
        "আপনার দেওয়া লোগো ৩"
    )
}

enum class AppLogoShape(
    val titleEn: String,
    val titleBn: String
) {
    SQUIRCLE("Squircle", "স্কুইর্কেল"),
    ROUND("Round", "রাউন্ড"),
    SHIELD("Shield", "শিল্ড")
}

data class VoiceSchedule(
    val id: String = UUID.randomUUID().toString(),
    val label: String,
    val startHour: Int,
    val startMinute: Int,
    val endHour: Int,
    val endMinute: Int,
    val days: Set<Int> = emptySet(),
    val enabled: Boolean = true,
    val allowVipBreakthrough: Boolean = false
)

@androidx.compose.runtime.Immutable
data class FinanceTx(
    val time: Long,
    val provider: String,
    val type: String,
    val amount: Double,
    val rawTitle: String
)

@androidx.compose.runtime.Immutable
data class OtpEntry(
    val time: Long,
    val code: String,
    val sender: String
)

@androidx.compose.runtime.Immutable
data class SpokenReminder(
    val id: String = UUID.randomUUID().toString(),
    val label: String,
    val hour: Int,
    val minute: Int,
    val enabled: Boolean = true
)

@androidx.compose.runtime.Immutable
data class MeetingLinkEntry(
    val time: Long,
    val app: String,
    val url: String
)

data class SecurityEvent(
    val time: Long,
    val eventType: String,
    val detail: String
)

class LexoraPrefs(context: Context) {
    companion object {
        const val APP_NAME = "Lexora"
        const val CREATOR_NAME = "NAHIM"
        const val VERSION_TAG = "1.2.0-PRISM"
        private val logLock = Any()
        private val finLock = Any()
        private val otpLock = Any()
        private val secLock = Any()
        private val gpsLock = Any()

        private val dbExecutor = Executors.newSingleThreadExecutor { r ->
            Thread(r, "LexoraDbIo").apply { isDaemon = true }
        }
        private val warmupStarted = AtomicBoolean(false)

        @Volatile private var vipKeywordsCache: List<String>? = null
        @Volatile private var spotlightKeywordsCache: List<String>? = null
        @Volatile private var blacklistWordsCache: List<String>? = null
        @Volatile private var mutedCategoriesCache: Set<String>? = null
        @Volatile private var blockedAppsCache: Set<String>? = null
        @Volatile private var whitelistedAppsCache: Set<String>? = null
        @Volatile private var voiceSchedulesCache: List<VoiceSchedule>? = null
        @Volatile private var pronunciationMapCache: Map<String, String>? = null
        @Volatile private var financeTxsCache: List<FinanceTx>? = null
        @Volatile private var offlineLogsCache: List<LogEntry>? = null
        @Volatile private var totalSpokenCountCache: Int? = null
        @Volatile private var trustedPhoneCache: String? = null
        @Volatile private var secretCodeCache: String? = null
        @Volatile private var activeOtpsCache: List<OtpEntry>? = null
        @Volatile private var lastSpokenCache: String? = null

        fun invalidateAllCaches() {
            vipKeywordsCache = null
            spotlightKeywordsCache = null
            blacklistWordsCache = null
            mutedCategoriesCache = null
            blockedAppsCache = null
            whitelistedAppsCache = null
            voiceSchedulesCache = null
            pronunciationMapCache = null
            financeTxsCache = null
            offlineLogsCache = null
            totalSpokenCountCache = null
            trustedPhoneCache = null
            secretCodeCache = null
            activeOtpsCache = null
            lastSpokenCache = null
            warmupStarted.set(false)
        }

        fun formatTime12h(hour24: Int, minute: Int): String {
            val h = when {
                hour24 == 0 -> 12
                hour24 > 12 -> hour24 - 12
                else -> hour24
            }
            val amPm = if (hour24 < 12) "AM" else "PM"
            return String.format(Locale.ENGLISH, "%d:%02d %s", h, minute, amPm)
        }
    }

    private val appContext: Context = context.applicationContext

    val sp: SharedPreferences = appContext
        .getSharedPreferences("lexora_os_singularity_v7_prefs", Context.MODE_PRIVATE)

    init {
        warmupCachesIfNeeded()
    }

    fun warmupCachesIfNeeded() {
        if ((financeTxsCache != null && offlineLogsCache != null) || !warmupStarted.compareAndSet(false, true)) {
            return
        }
        dbExecutor.execute {
            runCatching { getFinanceTxs() }
            runCatching { getOfflineLogs() }
        }
    }

    var lastDiagnosticMsg: String
        get() = sp.getString("last_diag_msg", "Ready • Enable Notification Access") ?: "Ready"
        set(v) = sp.edit().putString("last_diag_msg", v).apply()

    var masterSwitch: Boolean
        get() = sp.getBoolean("master_switch", true)
        set(v) = sp.edit().putBoolean("master_switch", v).apply()

    /** Tier-2 only: allow the optional on-device LiteRT-LM planner. */
    var tier2LlmEnabled: Boolean
        get() = sp.getBoolean("tier2_llm", false)
        set(v) = sp.edit().putBoolean("tier2_llm", v).apply()

    var immortalAnchorEnabled: Boolean
        get() = sp.getBoolean("immortal_anchor", true)
        set(v) = sp.edit().putBoolean("immortal_anchor", v).apply()

    var onboardingDismissed: Boolean
        get() = sp.getBoolean("onboarding_dismissed", false)
        set(v) = sp.edit().putBoolean("onboarding_dismissed", v).apply()

    var appLanguage: String
        get() = sp.getString("app_lang", "bn") ?: "bn"
        set(v) = sp.edit().putString("app_lang", v).apply()

    var luxuryTheme: LuxuryTheme
        get() = runCatching {
            LuxuryTheme.valueOf(
                sp.getString("luxury_theme", LuxuryTheme.SOLAR_EMBER.name)
                    ?: LuxuryTheme.SOLAR_EMBER.name
            )
        }.getOrDefault(LuxuryTheme.SOLAR_EMBER)
        set(v) = sp.edit().putString("luxury_theme", v.name).apply()

    var oledPureBlack: Boolean
        get() = sp.getBoolean("oled_pure_black", false)
        set(v) = sp.edit().putBoolean("oled_pure_black", v).apply()

    var biometricLockEnabled: Boolean
        get() = sp.getBoolean("biometric_lock", false)
        set(v) = sp.edit().putBoolean("biometric_lock", v).apply()

    var biometricRelockTimeoutSec: Int
        get() = sp.getInt("bio_relock_sec", 0)
        set(v) = sp.edit().putInt("bio_relock_sec", v).apply()

    var secureScreenShieldEnabled: Boolean
        get() = sp.getBoolean("secure_screen_shield", true)
        set(v) = sp.edit().putBoolean("secure_screen_shield", v).apply()

    var clipboardOtpAutoWipeSec: Int
        get() = sp.getInt("clipboard_otp_wipe_sec", 60).coerceIn(15, 180)
        set(v) = sp.edit().putInt("clipboard_otp_wipe_sec", v.coerceIn(15, 180)).apply()

    var stealthDisguiseMode: Boolean
        get() = sp.getBoolean("stealth_disguise", false)
        set(v) = sp.edit().putBoolean("stealth_disguise", v).apply()

    var hapticFeedbackEnabled: Boolean
        get() = sp.getBoolean("haptic_feedback", true)
        set(v) = sp.edit().putBoolean("haptic_feedback", v).apply()

    var activeProfile: SmartProfile
        get() = runCatching {
            SmartProfile.valueOf(
                sp.getString("active_profile", SmartProfile.NORMAL.name) ?: SmartProfile.NORMAL.name
            )
        }.getOrDefault(SmartProfile.NORMAL)
        set(v) = sp.edit().putString("active_profile", v.name).apply()

    var profileVoiceConfirm: Boolean
        get() = sp.getBoolean("profile_voice_confirm", false)
        set(v) = sp.edit().putBoolean("profile_voice_confirm", v).apply()

    var btAutoProfileEnabled: Boolean
        get() = sp.getBoolean("bt_auto_profile_on", false)
        set(v) = sp.edit().putBoolean("bt_auto_profile_on", v).apply()

    var btRidingDeviceName: String
        get() = sp.getString("bt_riding_device", "") ?: ""
        set(v) = sp.edit().putString("bt_riding_device", v).apply()

    var btDrivingDeviceName: String
        get() = sp.getString("bt_driving_device", "") ?: ""
        set(v) = sp.edit().putString("bt_driving_device", v).apply()

    var btPrevProfileBeforeAuto: String
        get() = sp.getString("bt_prev_profile", "") ?: ""
        set(v) = sp.edit().putString("bt_prev_profile", v).apply()

    var handsFreeReplyEnabled: Boolean
        get() = sp.getBoolean("hands_free_reply_on", false)
        set(v) = sp.edit().putBoolean("hands_free_reply_on", v).apply()

    var handsFreeVoiceDictation: Boolean
        get() = sp.getBoolean("hands_free_voice_dictation", true)
        set(v) = sp.edit().putBoolean("hands_free_voice_dictation", v).apply()

    var defaultQuickReply: String
        get() = sp.getString("default_quick_reply", "Okay, I will call or text you shortly.")
            ?: "Okay, I will call or text you shortly."
        set(v) = sp.edit().putString("default_quick_reply", v).apply()

    var autoReplyInDrivingMode: Boolean
        get() = sp.getBoolean("auto_reply_driving", false)
        set(v) = sp.edit().putBoolean("auto_reply_driving", v).apply()

    var drivingAutoReplyMessage: String
        get() = sp.getString("driving_auto_reply_msg", "I am riding or driving right now. Will contact you shortly.")
            ?: "I am riding or driving right now. Will contact you shortly."
        set(v) = sp.edit().putString("driving_auto_reply_msg", v).apply()

    var independentVolumePct: Int
        get() = sp.getInt("ind_volume_pct", 100).coerceIn(10, 300)
        set(v) = sp.edit().putInt("ind_volume_pct", v.coerceIn(10, 300)).apply()

    var preAmpBoostDb: Int
        get() = sp.getInt("preamp_boost_db", 0).coerceIn(0, 18)
        set(v) = sp.edit().putInt("preamp_boost_db", v.coerceIn(0, 18)).apply()

    var vocalClarityPct: Int
        get() = sp.getInt("vocal_clarity_pct", 0).coerceIn(0, 100)
        set(v) = sp.edit().putInt("vocal_clarity_pct", v.coerceIn(0, 100)).apply()

    var ambientClarityBoost: Boolean
        get() = sp.getBoolean("ambient_clarity_boost", false)
        set(v) = sp.edit().putBoolean("ambient_clarity_boost", v).apply()

    var spatialStereoEnabled: Boolean
        get() = sp.getBoolean("spatial_stereo", false)
        set(v) = sp.edit().putBoolean("spatial_stereo", v).apply()

    var whisperNightMode: Boolean
        get() = sp.getBoolean("whisper_night_mode", false)
        set(v) = sp.edit().putBoolean("whisper_night_mode", v).apply()

    var deEsserEnabled: Boolean
        get() = sp.getBoolean("de_esser_enabled", false)
        set(v) = sp.edit().putBoolean("de_esser_enabled", v).apply()

    var fadeInRampEnabled: Boolean
        get() = sp.getBoolean("fade_in_ramp", true)
        set(v) = sp.edit().putBoolean("fade_in_ramp", v).apply()

    var nightSoftVolumeEnabled: Boolean
        get() = sp.getBoolean("night_soft_vol", true)
        set(v) = sp.edit().putBoolean("night_soft_vol", v).apply()

    var eqPreset: EqPreset
        get() = runCatching {
            EqPreset.valueOf(sp.getString("eq_preset", EqPreset.FLAT_PURE.name) ?: EqPreset.FLAT_PURE.name)
        }.getOrDefault(EqPreset.FLAT_PURE)
        set(v) = sp.edit().putString("eq_preset", v.name).apply()

    var audioOutputChannel: AudioOutputChannel
        get() = runCatching {
            AudioOutputChannel.valueOf(
                sp.getString("audio_out_channel", AudioOutputChannel.MEDIA.name) ?: AudioOutputChannel.MEDIA.name
            )
        }.getOrDefault(AudioOutputChannel.MEDIA)
        set(v) = sp.edit().putString("audio_out_channel", v.name).apply()

    var overrideHardwareVolume: Boolean
        get() = sp.getBoolean("override_hw_vol", false)
        set(v) = sp.edit().putBoolean("override_hw_vol", v).apply()

    var naturalPunctuationPauses: Boolean
        get() = sp.getBoolean("natural_pauses", true)
        set(v) = sp.edit().putBoolean("natural_pauses", v).apply()

    var categoryChimesEnabled: Boolean
        get() = sp.getBoolean("category_chimes", true)
        set(v) = sp.edit().putBoolean("category_chimes", v).apply()

    var hapticAlertsEnabled: Boolean
        get() = sp.getBoolean("haptic_alerts", false)
        set(v) = sp.edit().putBoolean("haptic_alerts", v).apply()

    var selectedVoiceName: String
        get() = sp.getString("selected_tts_voice", "") ?: ""
        set(v) = sp.edit().putString("selected_tts_voice", v).apply()

    var lastSpokenText: String
        get() {
            lastSpokenCache?.let { return it }
            val raw = sp.getString("last_spoken_text", "") ?: ""
            if (raw.isEmpty()) return "".also { lastSpokenCache = it }
            val plain = LexoraHardwareCrypto.decrypt(appContext, raw)
            if (!raw.startsWith("ENC_V1:") && plain.isNotEmpty()) {
                val enc = LexoraHardwareCrypto.encrypt(appContext, plain)
                if (enc.startsWith("ENC_V1:")) sp.edit().putString("last_spoken_text", enc).apply()
            }
            lastSpokenCache = plain
            return plain
        }
        set(v) {
            lastSpokenCache = v
            val stored = if (v.isEmpty()) "" else LexoraHardwareCrypto.encrypt(appContext, v)
            sp.edit().putString("last_spoken_text", stored).apply()
        }

    var lastSpokenBangla: Boolean
        get() = sp.getBoolean("last_spoken_bn", false)
        set(v) = sp.edit().putBoolean("last_spoken_bn", v).apply()

    var lastSpokenCategory: String
        get() = sp.getString("last_spoken_cat", "MESSAGE") ?: "MESSAGE"
        set(v) = sp.edit().putString("last_spoken_cat", v).apply()

    var dailySpendBudgetLimit: Double
        get() = sp.getFloat("daily_spend_budget", 0f).toDouble().coerceAtLeast(0.0)
        set(v) = sp.edit().putFloat("daily_spend_budget", v.toFloat().coerceAtLeast(0f)).apply()

    var lastBudgetAlertDay: Int
        get() = sp.getInt("last_budget_alert_day", -1)
        set(v) = sp.edit().putInt("last_budget_alert_day", v).apply()

    var smartPromoFilterEnabled: Boolean
        get() = sp.getBoolean("smart_promo_filter", false)
        set(v) = sp.edit().putBoolean("smart_promo_filter", v).apply()

    var priorityThreshold: Int
        get() = sp.getInt("priority_threshold", 0).coerceIn(0, 90)
        set(v) = sp.edit().putInt("priority_threshold", v.coerceIn(0, 90)).apply()

    var crossAppDedupeEnabled: Boolean
        get() = sp.getBoolean("cross_app_dedupe", true)
        set(v) = sp.edit().putBoolean("cross_app_dedupe", v).apply()

    var smartSenderBundleEnabled: Boolean
        get() = sp.getBoolean("smart_sender_bundle", true)
        set(v) = sp.edit().putBoolean("smart_sender_bundle", v).apply()

    var conversationMemoryEnabled: Boolean
        get() = sp.getBoolean("conversation_memory", true)
        set(v) = sp.edit().putBoolean("conversation_memory", v).apply()

    var otpVaultEnabled: Boolean
        get() = sp.getBoolean("otp_vault_enabled", true)
        set(v) = sp.edit().putBoolean("otp_vault_enabled", v).apply()

    var skipSilentNotifications: Boolean
        get() = sp.getBoolean("skip_silent_notifs", false)
        set(v) = sp.edit().putBoolean("skip_silent_notifs", v).apply()

    var dynamicGreetingEnabled: Boolean
        get() = sp.getBoolean("dynamic_greeting", false)
        set(v) = sp.edit().putBoolean("dynamic_greeting", v).apply()

    var dynamicSignOffText: String
        get() = sp.getString("dynamic_signoff", "") ?: ""
        set(v) = sp.edit().putString("dynamic_signoff", v).apply()

    var emojiMeaningMode: Boolean
        get() = sp.getBoolean("emoji_meaning_mode", false)
        set(v) = sp.edit().putBoolean("emoji_meaning_mode", v).apply()

    var banglishBridgeEnabled: Boolean
        get() = sp.getBoolean("banglish_bridge", true)
        set(v) = sp.edit().putBoolean("banglish_bridge", v).apply()

    var senderRateLimitSec: Int
        get() = sp.getInt("sender_rate_limit_sec", 0).coerceIn(0, 60)
        set(v) = sp.edit().putInt("sender_rate_limit_sec", v.coerceIn(0, 60)).apply()

    var spotlightKeywordsRaw: String
        get() = sp.getString("spotlight_keywords", "") ?: ""
        set(v) {
            spotlightKeywordsCache = null
            sp.edit().putString("spotlight_keywords", v).apply()
        }

    fun getSpotlightKeywords(): List<String> =
        spotlightKeywordsCache ?: spotlightKeywordsRaw.split(",").map { it.trim() }.filter { it.isNotEmpty() }.also {
            spotlightKeywordsCache = it
        }

    fun getMutedCategories(): Set<String> =
        mutedCategoriesCache ?: (sp.getStringSet("muted_categories", emptySet())?.toSet() ?: emptySet()).also {
            mutedCategoriesCache = it
        }

    fun setMutedCategories(set: Set<String>) {
        val copy = set.toSet()
        mutedCategoriesCache = copy
        sp.edit().putStringSet("muted_categories", copy).apply()
    }

    var whitelistOnlyMode: Boolean
        get() = sp.getBoolean("whitelist_only_mode", false)
        set(v) = sp.edit().putBoolean("whitelist_only_mode", v).apply()

    fun getBlockedApps(): Set<String> =
        blockedAppsCache ?: (sp.getStringSet("blocked_apps", emptySet())?.toSet() ?: emptySet()).also {
            blockedAppsCache = it
        }

    fun setBlockedApps(set: Set<String>) {
        val copy = set.toSet()
        blockedAppsCache = copy
        sp.edit().putStringSet("blocked_apps", copy).apply()
    }

    fun getWhitelistedApps(): Set<String> =
        whitelistedAppsCache ?: (sp.getStringSet("whitelisted_apps", emptySet())?.toSet() ?: emptySet()).also {
            whitelistedAppsCache = it
        }

    fun setWhitelistedApps(set: Set<String>) {
        val copy = set.toSet()
        whitelistedAppsCache = copy
        sp.edit().putStringSet("whitelisted_apps", copy).apply()
    }

    fun getPart1ForApp(pkg: String): String = sp.getString("tpl_part1_$pkg", null) ?: globalPart1
    fun getPart2ForApp(pkg: String): String = sp.getString("tpl_part2_$pkg", null) ?: globalPart2
    fun setAppTemplate(pkg: String, p1: String, p2: String) {
        sp.edit().putString("tpl_part1_$pkg", p1).putString("tpl_part2_$pkg", p2).apply()
    }

    fun getAppVolumeMultiplier(pkg: String): Float = sp.getFloat("app_vol_mult_$pkg", 1.0f).coerceIn(0.4f, 1.5f)
    fun getAppSpeedMultiplier(pkg: String): Float = sp.getFloat("app_spd_mult_$pkg", 1.0f).coerceIn(0.6f, 1.5f)
    fun getAppWhisperOverride(pkg: String): Boolean = sp.getBoolean("app_whisper_$pkg", false)
    fun setAppAudioRule(pkg: String, volMult: Float, speedMult: Float, alwaysWhisper: Boolean) {
        sp.edit()
            .putFloat("app_vol_mult_$pkg", volMult.coerceIn(0.4f, 1.5f))
            .putFloat("app_spd_mult_$pkg", speedMult.coerceIn(0.6f, 1.5f))
            .putBoolean("app_whisper_$pkg", alwaysWhisper)
            .apply()
    }

    var pomodoroActive: Boolean
        get() = sp.getBoolean("pomo_active", false)
        set(v) = sp.edit().putBoolean("pomo_active", v).apply()

    var pomodoroEndMs: Long
        get() = sp.getLong("pomo_end_ms", 0L)
        set(v) = sp.edit().putLong("pomo_end_ms", v).apply()

    var pomodoroIsBreak: Boolean
        get() = sp.getBoolean("pomo_is_break", false)
        set(v) = sp.edit().putBoolean("pomo_is_break", v).apply()

    var pomodoroFocusMins: Int
        get() = sp.getInt("pomo_focus_mins", 25).coerceIn(5, 90)
        set(v) = sp.edit().putInt("pomo_focus_mins", v.coerceIn(5, 90)).apply()

    var pomodoroBreakMins: Int
        get() = sp.getInt("pomo_break_mins", 5).coerceIn(1, 30)
        set(v) = sp.edit().putInt("pomo_break_mins", v.coerceIn(1, 30)).apply()

    var pomodoroCompletedCount: Int
        get() = sp.getInt("pomo_completed", 0)
        set(v) = sp.edit().putInt("pomo_completed", v).apply()

    var pomodoroHalfwayAnnounced: Boolean
        get() = sp.getBoolean("pomo_halfway_done", false)
        set(v) = sp.edit().putBoolean("pomo_halfway_done", v).apply()

    var presentationFocusShield: Boolean
        get() = sp.getBoolean("presentation_shield", false)
        set(v) = sp.edit().putBoolean("presentation_shield", v).apply()

    var autoSilentInMedia: Boolean
        get() = sp.getBoolean("auto_silent_media", false)
        set(v) = sp.edit().putBoolean("auto_silent_media", v).apply()

    var headphonePlugDigestEnabled: Boolean
        get() = sp.getBoolean("headphone_plug_digest", true)
        set(v) = sp.edit().putBoolean("headphone_plug_digest", v).apply()

    var pocketProximityMute: Boolean
        get() = sp.getBoolean("pocket_proximity_mute", false)
        set(v) = sp.edit().putBoolean("pocket_proximity_mute", v).apply()

    var battery80HealthAlert: Boolean
        get() = sp.getBoolean("battery_80_health", false)
        set(v) = sp.edit().putBoolean("battery_80_health", v).apply()

    var halfHourlyChime: Boolean
        get() = sp.getBoolean("half_hourly_chime", false)
        set(v) = sp.edit().putBoolean("half_hourly_chime", v).apply()

    var hourlyChimeStartHour: Int
        get() = sp.getInt("hourly_start_hr", 7).coerceIn(0, 23)
        set(v) = sp.edit().putInt("hourly_start_hr", v.coerceIn(0, 23)).apply()

    var hourlyChimeEndHour: Int
        get() = sp.getInt("hourly_end_hr", 22).coerceIn(0, 23)
        set(v) = sp.edit().putInt("hourly_end_hr", v.coerceIn(0, 23)).apply()

    var wellnessReminderEnabled: Boolean
        get() = sp.getBoolean("wellness_reminder", false)
        set(v) = sp.edit().putBoolean("wellness_reminder", v).apply()

    var eveningBriefingEnabled: Boolean
        get() = sp.getBoolean("evening_briefing_on", false)
        set(v) = sp.edit().putBoolean("evening_briefing_on", v).apply()

    var lastEveningBriefingDay: Int
        get() = sp.getInt("last_evening_day", -1)
        set(v) = sp.edit().putInt("last_evening_day", v).apply()

    var powerConnectedAtMs: Long
        get() = sp.getLong("power_conn_ms", 0L)
        set(v) = sp.edit().putLong("power_conn_ms", v).apply()

    var powerConnectedPct: Int
        get() = sp.getInt("power_conn_pct", -1)
        set(v) = sp.edit().putInt("power_conn_pct", v).apply()

    fun getSpokenReminders(): List<SpokenReminder> {
        val raw = sp.getString("spoken_reminders_json", "[]") ?: "[]"
        val list = mutableListOf<SpokenReminder>()
        runCatching {
            val arr = JSONArray(raw)
            for (i in 0 until arr.length()) {
                val o = arr.getJSONObject(i)
                list.add(
                    SpokenReminder(
                        id = o.optString("id", UUID.randomUUID().toString()),
                        label = o.optString("label", "Reminder"),
                        hour = o.optInt("hour", 9).coerceIn(0, 23),
                        minute = o.optInt("minute", 0).coerceIn(0, 59),
                        enabled = o.optBoolean("enabled", true)
                    )
                )
            }
        }
        return list
    }

    fun saveSpokenReminders(list: List<SpokenReminder>) {
        val arr = JSONArray()
        list.forEach { r ->
            arr.put(JSONObject().apply {
                put("id", r.id)
                put("label", r.label)
                put("hour", r.hour)
                put("minute", r.minute)
                put("enabled", r.enabled)
            })
        }
        sp.edit().putString("spoken_reminders_json", arr.toString()).apply()
    }

    var voiceSchedulesEnabled: Boolean
        get() = sp.getBoolean("voice_schedules_enabled", true)
        set(v) = sp.edit().putBoolean("voice_schedules_enabled", v).apply()

    var announceMissedAfterSchedule: Boolean
        get() = sp.getBoolean("announce_missed_after_schedule", true)
        set(v) = sp.edit().putBoolean("announce_missed_after_schedule", v).apply()

    var wasInScheduleMute: Boolean
        get() = sp.getBoolean("was_in_schedule_mute", false)
        set(v) = sp.edit().putBoolean("was_in_schedule_mute", v).apply()

    var lastActiveScheduleLabel: String
        get() = sp.getString("last_active_sched_label", "") ?: ""
        set(v) = sp.edit().putString("last_active_sched_label", v).apply()

    fun getVoiceSchedules(): List<VoiceSchedule> {
        voiceSchedulesCache?.let { return it }
        val raw = sp.getString("voice_schedules_json", "[]") ?: "[]"
        val list = mutableListOf<VoiceSchedule>()
        runCatching {
            val arr = JSONArray(raw)
            for (i in 0 until arr.length()) {
                val o = arr.getJSONObject(i)
                val daysArr = o.optJSONArray("days")
                val days = mutableSetOf<Int>()
                if (daysArr != null) {
                    for (d in 0 until daysArr.length()) {
                        days.add(daysArr.getInt(d))
                    }
                }
                list.add(
                    VoiceSchedule(
                        id = o.optString("id", UUID.randomUUID().toString()),
                        label = o.optString("label", "Voice Mute"),
                        startHour = o.optInt("startHour", 23).coerceIn(0, 23),
                        startMinute = o.optInt("startMinute", 0).coerceIn(0, 59),
                        endHour = o.optInt("endHour", 6).coerceIn(0, 23),
                        endMinute = o.optInt("endMinute", 0).coerceIn(0, 59),
                        days = days,
                        enabled = o.optBoolean("enabled", true),
                        allowVipBreakthrough = o.optBoolean("allowVip", false)
                    )
                )
            }
        }
        val frozen = list.toList()
        voiceSchedulesCache = frozen
        return frozen
    }

    fun saveVoiceSchedules(list: List<VoiceSchedule>) {
        val frozen = list.toList()
        voiceSchedulesCache = frozen
        val arr = JSONArray()
        frozen.forEach { s ->
            val o = JSONObject().apply {
                put("id", s.id)
                put("label", s.label)
                put("startHour", s.startHour)
                put("startMinute", s.startMinute)
                put("endHour", s.endHour)
                put("endMinute", s.endMinute)
                put("days", JSONArray(s.days.toList()))
                put("enabled", s.enabled)
                put("allowVip", s.allowVipBreakthrough)
            }
            arr.put(o)
        }
        sp.edit().putString("voice_schedules_json", arr.toString()).apply()
    }

    fun getActiveScheduleNow(cal: Calendar = Calendar.getInstance()): VoiceSchedule? {
        if (!voiceSchedulesEnabled) return null
        return getVoiceSchedules().firstOrNull { it.enabled && isTimeInSchedule(it, cal) }
    }

    fun isTimeInSchedule(schedule: VoiceSchedule, cal: Calendar = Calendar.getInstance()): Boolean {
        val startMins = schedule.startHour * 60 + schedule.startMinute
        val endMins = schedule.endHour * 60 + schedule.endMinute
        if (startMins == endMins) return false

        val nowMins = cal.get(Calendar.HOUR_OF_DAY) * 60 + cal.get(Calendar.MINUTE)
        val today = cal.get(Calendar.DAY_OF_WEEK)

        return if (startMins < endMins) {
            val dayMatch = schedule.days.isEmpty() || schedule.days.contains(today)
            dayMatch && (nowMins in startMins until endMins)
        } else {
            if (nowMins >= startMins) {
                schedule.days.isEmpty() || schedule.days.contains(today)
            } else if (nowMins < endMins) {
                val yesterdayCal = (cal.clone() as Calendar).apply { add(Calendar.DAY_OF_YEAR, -1) }
                val yesterday = yesterdayCal.get(Calendar.DAY_OF_WEEK)
                schedule.days.isEmpty() || schedule.days.contains(yesterday)
            } else {
                false
            }
        }
    }

    fun addMissedScheduleItem(item: String) {
        val arr = runCatching { JSONArray(sp.getString("missed_sched_list", "[]")) }.getOrDefault(JSONArray())
        val next = JSONArray().apply {
            put(item)
            for (i in 0 until minOf(arr.length(), 39)) put(arr.get(i))
        }
        sp.edit().putString("missed_sched_list", next.toString()).apply()
    }

    fun getMissedScheduleList(): List<String> {
        val arr = runCatching { JSONArray(sp.getString("missed_sched_list", "[]")) }.getOrDefault(JSONArray())
        val list = mutableListOf<String>()
        for (i in 0 until arr.length()) list.add(arr.optString(i))
        return list
    }

    fun clearMissedScheduleList() {
        sp.edit().putString("missed_sched_list", "[]").apply()
    }

    var dailyBriefingEnabled: Boolean
        get() = sp.getBoolean("daily_briefing_on", true)
        set(v) = sp.edit().putBoolean("daily_briefing_on", v).apply()

    var lastBriefingDay: Int
        get() = sp.getInt("last_briefing_day", -1)
        set(v) = sp.edit().putInt("last_briefing_day", v).apply()

    var trustedPhoneNumber: String
        get() {
            trustedPhoneCache?.let { return it }
            val raw = sp.getString("trusted_phone", "") ?: ""
            if (raw.isEmpty()) return "".also { trustedPhoneCache = it }
            val plain = LexoraHardwareCrypto.decrypt(appContext, raw)
            if (!raw.startsWith("ENC_V1:") && plain.isNotEmpty()) {
                val enc = LexoraHardwareCrypto.encrypt(appContext, plain)
                if (enc.startsWith("ENC_V1:")) sp.edit().putString("trusted_phone", enc).apply()
            }
            trustedPhoneCache = plain
            return plain
        }
        set(v) {
            trustedPhoneCache = v
            val stored = LexoraHardwareCrypto.encrypt(appContext, v)
            sp.edit().putString("trusted_phone", stored).apply()
        }

    var antiTheftSecretCode: String
        get() {
            secretCodeCache?.let { return it }
            val raw = sp.getString("theft_secret_code", null)
            if (raw == null) return "#LEXORA99".also { secretCodeCache = it }
            if (raw.isEmpty()) return "".also { secretCodeCache = it }
            val plain = LexoraHardwareCrypto.decrypt(appContext, raw)
            if (!raw.startsWith("ENC_V1:") && plain.isNotEmpty()) {
                val enc = LexoraHardwareCrypto.encrypt(appContext, plain)
                if (enc.startsWith("ENC_V1:")) sp.edit().putString("theft_secret_code", enc).apply()
            }
            secretCodeCache = plain
            return plain
        }
        set(v) {
            secretCodeCache = v
            val stored = LexoraHardwareCrypto.encrypt(appContext, v)
            sp.edit().putString("theft_secret_code", stored).apply()
        }

    var trustedOnlySmsCommands: Boolean
        get() = sp.getBoolean("theft_trusted_only", false)
        set(v) = sp.edit().putBoolean("theft_trusted_only", v).apply()

    var antiTheftSmsEnabled: Boolean
        get() = sp.getBoolean("theft_sms_on", false)
        set(v) = sp.edit().putBoolean("theft_sms_on", v).apply()

    var antiTheftSilentPingEnabled: Boolean
        get() = sp.getBoolean("theft_silent_ping", true)
        set(v) = sp.edit().putBoolean("theft_silent_ping", v).apply()

    var antiTheftRemoteLockEnabled: Boolean
        get() = sp.getBoolean("theft_remote_lock", true)
        set(v) = sp.edit().putBoolean("theft_remote_lock", v).apply()

    var antiTheftRemoteShoutEnabled: Boolean
        get() = sp.getBoolean("theft_remote_shout", true)
        set(v) = sp.edit().putBoolean("theft_remote_shout", v).apply()

    var antiTheftRemoteRingEnabled: Boolean
        get() = sp.getBoolean("theft_remote_ring", true)
        set(v) = sp.edit().putBoolean("theft_remote_ring", v).apply()

    var antiTheftWrongPinEnabled: Boolean
        get() = sp.getBoolean("theft_wrong_pin_on", false)
        set(v) = sp.edit().putBoolean("theft_wrong_pin_on", v).apply()

    var maxWrongPinAttempts: Int
        get() = sp.getInt("max_wrong_pin", 3)
        set(v) = sp.edit().putInt("max_wrong_pin", v).apply()

    var antiTheftChargerGuardArmed: Boolean
        get() = sp.getBoolean("theft_charger_armed", false)
        set(v) = sp.edit().putBoolean("theft_charger_armed", v).apply()

    var antiTheftChargerGraceSec: Int
        get() = sp.getInt("theft_charger_grace_sec", 0)
        set(v) = sp.edit().putInt("theft_charger_grace_sec", v).apply()

    var antiTheftHeadphoneGuardArmed: Boolean
        get() = sp.getBoolean("theft_headphone_armed", false)
        set(v) = sp.edit().putBoolean("theft_headphone_armed", v).apply()

    var antiTheftMotionGuardArmed: Boolean
        get() = sp.getBoolean("theft_motion_armed", false)
        set(v) = sp.edit().putBoolean("theft_motion_armed", v).apply()

    var antiTheftTamperGuardArmed: Boolean
        get() = sp.getBoolean("theft_tamper_armed", false)
        set(v) = sp.edit().putBoolean("theft_tamper_armed", v).apply()

    var antiTheftLowBatLastGasp: Boolean
        get() = sp.getBoolean("theft_low_bat_gasp", true)
        set(v) = sp.edit().putBoolean("theft_low_bat_gasp", v).apply()

    var antiTheftDeterrentVoice: Boolean
        get() = sp.getBoolean("theft_deterrent_voice", true)
        set(v) = sp.edit().putBoolean("theft_deterrent_voice", v).apply()

    var motionGuardArmedAtMs: Long
        get() = sp.getLong("motion_guard_armed_at", 0L)
        set(v) = sp.edit().putLong("motion_guard_armed_at", v).apply()

    var antiTheftFlashStrobe: Boolean
        get() = sp.getBoolean("theft_flash_strobe", true)
        set(v) = sp.edit().putBoolean("theft_flash_strobe", v).apply()

    var antiTheftSendSms: Boolean
        get() = sp.getBoolean("theft_send_sms", true)
        set(v) = sp.edit().putBoolean("theft_send_sms", v).apply()

    var antiTheftAutoCall: Boolean
        get() = sp.getBoolean("theft_auto_call", true)
        set(v) = sp.edit().putBoolean("theft_auto_call", v).apply()

    var wrongPinCount: Int
        get() = sp.getInt("wrong_pin_count", 0)
        set(v) = sp.edit().putInt("wrong_pin_count", v).apply()

    var lastWrongPinMs: Long
        get() = sp.getLong("last_wrong_pin_ms", 0L)
        set(v) = sp.edit().putLong("last_wrong_pin_ms", v).apply()

    private fun readEncryptedGpsPair(): Pair<Double, Double> = synchronized(gpsLock) {
        val enc = sp.getString("last_gps_enc", null)
        if (!enc.isNullOrBlank()) {
            val plain = LexoraHardwareCrypto.decrypt(appContext, enc)
            val parts = plain.split(",")
            if (parts.size == 2) {
                val lat = parts[0].toDoubleOrNull() ?: 0.0
                val lon = parts[1].toDoubleOrNull() ?: 0.0
                return lat to lon
            }
        }
        val legacyLat = sp.getFloat("last_gps_lat", 0f).toDouble()
        val legacyLon = sp.getFloat("last_gps_lon", 0f).toDouble()
        if (legacyLat != 0.0 || legacyLon != 0.0) {
            val encVal = LexoraHardwareCrypto.encrypt(appContext, "$legacyLat,$legacyLon")
            sp.edit().putString("last_gps_enc", encVal).remove("last_gps_lat").remove("last_gps_lon").apply()
        }
        return legacyLat to legacyLon
    }

    var lastKnownGpsLat: Double
        get() = readEncryptedGpsPair().first
        set(v) = synchronized(gpsLock) {
            val (_, lon) = readEncryptedGpsPair()
            val enc = LexoraHardwareCrypto.encrypt(appContext, "$v,$lon")
            sp.edit().putString("last_gps_enc", enc).remove("last_gps_lat").remove("last_gps_lon").apply()
        }

    var lastKnownGpsLon: Double
        get() = readEncryptedGpsPair().second
        set(v) = synchronized(gpsLock) {
            val (lat, _) = readEncryptedGpsPair()
            val enc = LexoraHardwareCrypto.encrypt(appContext, "$lat,$v")
            sp.edit().putString("last_gps_enc", enc).remove("last_gps_lat").remove("last_gps_lon").apply()
        }

    var lastKnownGpsTimeMs: Long
        get() = sp.getLong("last_gps_time", 0L)
        set(v) = sp.edit().putLong("last_gps_time", v).apply()

    var readMode: ReadMode
        get() = runCatching {
            ReadMode.valueOf(sp.getString("read_mode", ReadMode.FULL_MESSAGE.name) ?: ReadMode.FULL_MESSAGE.name)
        }.getOrDefault(ReadMode.FULL_MESSAGE)
        set(v) = sp.edit().putString("read_mode", v.name).apply()

    var globalPart1: String
        get() = sp.getString("tpl_part1_global", "Notification from") ?: "Notification from"
        set(v) = sp.edit().putString("tpl_part1_global", v).apply()

    var globalPart2: String
        get() = sp.getString("tpl_part2_global", "") ?: ""
        set(v) = sp.edit().putString("tpl_part2_global", v).apply()

    var customRegexSkip: String
        get() = sp.getString("custom_regex_skip", "") ?: ""
        set(v) = sp.edit().putString("custom_regex_skip", v).apply()

    var useSystemDefaultVoice: Boolean
        get() = sp.getBoolean("use_system_default_voice", true)
        set(v) = sp.edit().putBoolean("use_system_default_voice", v).apply()

    var autoBilingualVoice: Boolean
        get() = sp.getBoolean("auto_bilingual_voice", true)
        set(v) = sp.edit().putBoolean("auto_bilingual_voice", v).apply()

    /** Ordered TTS language selection: "en", "bn", "ar". First entry is the default voice. */
    var ttsSelectedLanguagesRaw: String
        get() = sp.getString("tts_selected_languages", "en,bn") ?: "en,bn"
        set(v) = sp.edit().putString("tts_selected_languages", v).apply()

    fun getTtsLanguages(): List<String> {
        val valid = ttsSelectedLanguagesRaw.split(",")
            .map { it.trim().lowercase(Locale.ENGLISH) }
            .filter { it == "en" || it == "bn" || it == "ar" }
            .distinct()
            .take(3)
        return valid.ifEmpty { listOf("en") }
    }

    fun setTtsLanguages(langs: List<String>) {
        val clean = langs.map { it.trim().lowercase(Locale.ENGLISH) }
            .filter { it == "en" || it == "bn" || it == "ar" }
            .distinct()
            .take(3)
        ttsSelectedLanguagesRaw = clean.ifEmpty { listOf("en") }.joinToString(",")
    }

    /** Up to 3 phone TTS voices picked in the TTS browser (stored as voice.name). */
    var ttsSelectedVoiceNamesRaw: String
        get() = sp.getString("tts_selected_voice_names", "") ?: ""
        set(v) = sp.edit().putString("tts_selected_voice_names", v).apply()

    fun getTtsVoiceNames(): List<String> =
        ttsSelectedVoiceNamesRaw.split("\n")
            .map { it.trim() }
            .filter { it.isNotEmpty() }
            .distinct()
            .take(3)

    fun setTtsVoiceNames(names: List<String>) {
        val clean = names.map { it.trim() }.filter { it.isNotEmpty() }.distinct().take(3)
        ttsSelectedVoiceNamesRaw = clean.joinToString("\n")
        selectedVoiceName = clean.firstOrNull().orEmpty()
    }

    /** App-internal offline neural voice (Bangla only). OFF by default: phone TTS is used everywhere. */
    var useInternalNeuralVoice: Boolean
        get() = false
        set(v) = Unit

    /** Opt-in ZONOS3-Mini unified offline voice (1 cloned persona for EN / BN / AR). OFF by default. */
    var useZonosOfflineVoice: Boolean
        get() = sp.getBoolean("use_zonos_offline_voice", false)
        set(v) = sp.edit().putBoolean("use_zonos_offline_voice", v).apply()

    /**
     * Bangla-only TTS switch:
     * - false (default): use app's built-in female Bangla voice selection.
     * - true: use phone's System TTS Bangla voice (including male voice).
     * Does not affect English, Arabic, or any other language.
     */
    var useSystemBanglaVoice: Boolean
        get() = sp.getBoolean("use_system_bangla_voice", false)
        set(v) = sp.edit().putBoolean("use_system_bangla_voice", v).apply()

    /**
     * Built-in Arabic TTS voice target:
     * - "ar": Arabic / phone System TTS voice (default)
     * - "en": English voice model
     * - "bn": Bangla voice model
     */
    var arabicTtsTarget: String
        get() = sp.getString("arabic_tts_target", "ar")?.lowercase() ?: "ar"
        set(v) = sp.edit().putString("arabic_tts_target", v.lowercase()).apply()

    var appLogoStyle: AppLogoStyle
        get() = runCatching {
            AppLogoStyle.valueOf(sp.getString("app_logo_style", AppLogoStyle.PRISM_ORIGINAL.name) ?: AppLogoStyle.PRISM_ORIGINAL.name)
        }.getOrDefault(AppLogoStyle.PRISM_ORIGINAL)
        set(v) = sp.edit().putString("app_logo_style", v.name).apply()

    var appLogoShape: AppLogoShape
        get() = runCatching {
            AppLogoShape.valueOf(sp.getString("app_logo_shape", AppLogoShape.SQUIRCLE.name) ?: AppLogoShape.SQUIRCLE.name)
        }.getOrDefault(AppLogoShape.SQUIRCLE)
        set(v) = sp.edit().putString("app_logo_shape", v.name).apply()

    var speechRate: Float
        get() = sp.getFloat("speech_rate", 1.0f)
        set(v) = sp.edit().putFloat("speech_rate", v).apply()

    var speechPitch: Float
        get() = sp.getFloat("speech_pitch", 1.0f)
        set(v) = sp.edit().putFloat("speech_pitch", v).apply()

    /** Optional online speech recognition. OFF by default: everything stays on the phone. */
    var onlineVoiceRecognitionEnabled: Boolean
        get() = sp.getBoolean("online_voice_recognition", false)
        set(v) = sp.edit().putBoolean("online_voice_recognition", v).apply()

    // ---------- Automatic Islamic Voice Reminders (Ramadan + Namaz) ----------
    var islamicRemindersEnabled: Boolean
        get() = sp.getBoolean("islamic_reminders_enabled", true)
        set(v) = sp.edit().putBoolean("islamic_reminders_enabled", v).apply()

    var ramadanSehriDuaEnabled: Boolean
        get() = sp.getBoolean("islamic_ramadan_sehri_dua", true)
        set(v) = sp.edit().putBoolean("islamic_ramadan_sehri_dua", v).apply()

    var ramadanSehriCountdownEnabled: Boolean
        get() = sp.getBoolean("islamic_ramadan_sehri_countdown", true)
        set(v) = sp.edit().putBoolean("islamic_ramadan_sehri_countdown", v).apply()

    var ramadanSehriEndEnabled: Boolean
        get() = sp.getBoolean("islamic_ramadan_sehri_end", true)
        set(v) = sp.edit().putBoolean("islamic_ramadan_sehri_end", v).apply()

    var ramadanIftarBeforeEnabled: Boolean
        get() = sp.getBoolean("islamic_ramadan_iftar_before", true)
        set(v) = sp.edit().putBoolean("islamic_ramadan_iftar_before", v).apply()

    var ramadanIftarTimeEnabled: Boolean
        get() = sp.getBoolean("islamic_ramadan_iftar_time", true)
        set(v) = sp.edit().putBoolean("islamic_ramadan_iftar_time", v).apply()

    var namazRemindersEnabled: Boolean
        get() = sp.getBoolean("islamic_namaz_enabled", true)
        set(v) = sp.edit().putBoolean("islamic_namaz_enabled", v).apply()

    var namazBeforeEnabled: Boolean
        get() = sp.getBoolean("islamic_namaz_before", true)
        set(v) = sp.edit().putBoolean("islamic_namaz_before", v).apply()

    var namazAtTimeEnabled: Boolean
        get() = sp.getBoolean("islamic_namaz_at_time", true)
        set(v) = sp.edit().putBoolean("islamic_namaz_at_time", v).apply()

    var namazAfterEnabled: Boolean
        get() = sp.getBoolean("islamic_namaz_after", true)
        set(v) = sp.edit().putBoolean("islamic_namaz_after", v).apply()

    var namazBeforeMinutes: Int
        get() = sp.getInt("islamic_namaz_before_min", 15).coerceIn(5, 60)
        set(v) = sp.edit().putInt("islamic_namaz_before_min", v.coerceIn(5, 60)).apply()

    var namazAfterMinutes: Int
        get() = sp.getInt("islamic_namaz_after_min", 20).coerceIn(5, 90)
        set(v) = sp.edit().putInt("islamic_namaz_after_min", v.coerceIn(5, 90)).apply()

    var islamicSehriWindowMinutes: Int
        get() = sp.getInt("islamic_sehri_window_min", 90).coerceIn(30, 240)
        set(v) = sp.edit().putInt("islamic_sehri_window_min", v.coerceIn(30, 240)).apply()

    @Deprecated("Unused: all voices use active System TTS via SmartMultilingualVoiceEngine")
    var islamicCalmVoice: Boolean
        get() = sp.getBoolean("islamic_calm_male_voice", true)
        set(v) = sp.edit().putBoolean("islamic_calm_male_voice", v).apply()

    var islamicLastFiredKey: String
        get() = sp.getString("islamic_last_fired_key", "") ?: ""
        set(v) = sp.edit().putString("islamic_last_fired_key", v).apply()

    var adaptiveSpeedLongText: Boolean
        get() = sp.getBoolean("adaptive_speed", true)
        set(v) = sp.edit().putBoolean("adaptive_speed", v).apply()

    var turboSpeedLongText: Boolean
        get() = sp.getBoolean("turbo_speed_long", false)
        set(v) = sp.edit().putBoolean("turbo_speed_long", v).apply()

    var categorySpeedOverride: Boolean
        get() = sp.getBoolean("category_speed_override", false)
        set(v) = sp.edit().putBoolean("category_speed_override", v).apply()

    var mediaBehavior: MediaBehavior
        get() = runCatching {
            MediaBehavior.valueOf(
                sp.getString("media_behavior", MediaBehavior.DUCK.name) ?: MediaBehavior.DUCK.name
            )
        }.getOrDefault(MediaBehavior.DUCK)
        set(v) = sp.edit().putString("media_behavior", v.name).apply()

    var chimeStyle: ChimeStyle
        get() = runCatching {
            ChimeStyle.valueOf(
                sp.getString("chime_style", ChimeStyle.CRYSTAL_AURORA.name) ?: ChimeStyle.CRYSTAL_AURORA.name
            )
        }.getOrDefault(ChimeStyle.CRYSTAL_AURORA)
        set(v) = sp.edit().putString("chime_style", v.name).apply()

    var delayBeforeSpeakMs: Long
        get() = sp.getLong("delay_speak_ms", 0L)
        set(v) = sp.edit().putLong("delay_speak_ms", v).apply()

    var useAlarmChannelInSilent: Boolean
        get() = false
        set(@Suppress("UNUSED_PARAMETER") v) = Unit

    /**
     * Disabled: app volume is controlled inside the app and never linked to phone alarm.
     */
    var linkVolumeToAlarm: Boolean
        get() = false
        set(@Suppress("UNUSED_PARAMETER") v) = Unit

    var repeatUrgentCount: Int
        get() = sp.getInt("repeat_urgent_count", 1)
        set(v) = sp.edit().putInt("repeat_urgent_count", v).apply()

    var smartFinancialParser: Boolean
        get() = sp.getBoolean("smart_financial_parser", true)
        set(v) = sp.edit().putBoolean("smart_financial_parser", v).apply()

    var groupChatSeparate: Boolean
        get() = sp.getBoolean("group_chat_separate", true)
        set(v) = sp.edit().putBoolean("group_chat_separate", v).apply()

    var burstSummarizerEnabled: Boolean
        get() = sp.getBoolean("burst_summarizer", true)
        set(v) = sp.edit().putBoolean("burst_summarizer", v).apply()

    var cleanUrls: Boolean
        get() = sp.getBoolean("clean_urls", true)
        set(v) = sp.edit().putBoolean("clean_urls", v).apply()

    var cleanEmojis: Boolean
        get() = sp.getBoolean("clean_emojis", true)
        set(v) = sp.edit().putBoolean("clean_emojis", v).apply()

    var hideOtpMessages: Boolean
        get() = sp.getBoolean("hide_otp", false)
        set(v) = sp.edit().putBoolean("hide_otp", v).apply()

    var digitByDigitNumbers: Boolean
        get() = sp.getBoolean("digit_by_digit", false)
        set(v) = sp.edit().putBoolean("digit_by_digit", v).apply()

    var expandAbbreviations: Boolean
        get() = sp.getBoolean("expand_abbr", true)
        set(v) = sp.edit().putBoolean("expand_abbr", v).apply()

    var includeTimestamp: Boolean
        get() = sp.getBoolean("include_timestamp", false)
        set(v) = sp.edit().putBoolean("include_timestamp", v).apply()

    var maxSpeechChars: Int
        get() = sp.getInt("max_speech_chars", 360)
        set(v) = sp.edit().putInt("max_speech_chars", v).apply()

    var perAppCooldownSec: Int
        get() = sp.getInt("app_cooldown_sec", 2)
        set(v) = sp.edit().putInt("app_cooldown_sec", v).apply()

    var privacyOnLockScreen: Boolean
        get() = sp.getBoolean("privacy_on_lock", false)
        set(v) = sp.edit().putBoolean("privacy_on_lock", v).apply()

    var muteWhenScreenOn: Boolean
        get() = sp.getBoolean("mute_screen_on", false)
        set(v) = sp.edit().putBoolean("mute_screen_on", v).apply()

    var bookAnswerToNotificationEnabled: Boolean
        get() = sp.getBoolean("book_answer_to_notif", false)
        set(v) = sp.edit().putBoolean("book_answer_to_notif", v).apply()

    var screenOnGraceDelayMs: Long
        get() = sp.getLong("screen_grace_ms", 0L)
        set(v) = sp.edit().putLong("screen_grace_ms", v).apply()

    var headphoneOnlyMode: Boolean
        get() = sp.getBoolean("headphone_only", false)
        set(v) = sp.edit().putBoolean("headphone_only", v).apply()

    var speakingOnlyWhenCharging: Boolean
        get() = sp.getBoolean("only_when_charging", false)
        set(v) = sp.edit().putBoolean("only_when_charging", v).apply()

    var shakeToStop: Boolean
        get() = sp.getBoolean("shake_to_stop", true)
        set(v) = sp.edit().putBoolean("shake_to_stop", v).apply()

    var shakeSensitivity: Float
        get() = sp.getFloat("shake_sensitivity", 13.5f)
        set(v) = sp.edit().putFloat("shake_sensitivity", v).apply()

    var faceDownMute: Boolean
        get() = sp.getBoolean("face_down_mute", false)
        set(v) = sp.edit().putBoolean("face_down_mute", v).apply()

    var respectSystemDnd: Boolean
        get() = sp.getBoolean("respect_dnd", true)
        set(v) = sp.edit().putBoolean("respect_dnd", v).apply()

    var quietHoursEnabled: Boolean
        get() = sp.getBoolean("quiet_hours_on", false)
        set(v) = sp.edit().putBoolean("quiet_hours_on", v).apply()

    var quietStartHour: Int
        get() = sp.getInt("quiet_start_hr", 23)
        set(v) = sp.edit().putInt("quiet_start_hr", v).apply()

    var quietEndHour: Int
        get() = sp.getInt("quiet_end_hr", 6)
        set(v) = sp.edit().putInt("quiet_end_hr", v).apply()

    var batteryLowAlertPct: Int
        get() = sp.getInt("battery_low_pct", 15)
        set(v) = sp.edit().putInt("battery_low_pct", v).apply()

    var batteryFullAlertPct: Int
        get() = sp.getInt("battery_full_pct", 100)
        set(v) = sp.edit().putInt("battery_full_pct", v).apply()

    var batteryOverheatTempC: Int
        get() = sp.getInt("battery_overheat_c", 43)
        set(v) = sp.edit().putInt("battery_overheat_c", v).apply()

    var batteryColdAlertC: Int
        get() = sp.getInt("battery_cold_c", 5)
        set(v) = sp.edit().putInt("battery_cold_c", v).apply()

    var announceBatteryAlerts: Boolean
        get() = sp.getBoolean("announce_battery", true)
        set(v) = sp.edit().putBoolean("announce_battery", v).apply()

    var announceChargerState: Boolean
        get() = sp.getBoolean("announce_charger", true)
        set(v) = sp.edit().putBoolean("announce_charger", v).apply()

    var announceCallerName: Boolean
        get() = sp.getBoolean("announce_caller", true)
        set(v) = sp.edit().putBoolean("announce_caller", v).apply()

    var announceMissedCall: Boolean
        get() = sp.getBoolean("announce_missed_call", true)
        set(v) = sp.edit().putBoolean("announce_missed_call", v).apply()

    var announceNetworkChange: Boolean
        get() = sp.getBoolean("announce_network", false)
        set(v) = sp.edit().putBoolean("announce_network", v).apply()

    var announceRingerChange: Boolean
        get() = sp.getBoolean("announce_ringer", false)
        set(v) = sp.edit().putBoolean("announce_ringer", v).apply()

    var hourlyTimeChime: Boolean
        get() = sp.getBoolean("hourly_chime", false)
        set(v) = sp.edit().putBoolean("hourly_chime", v).apply()

    var pausedUntilMs: Long
        get() = sp.getLong("paused_until_ms", 0L)
        set(v) = sp.edit().putLong("paused_until_ms", v).apply()

    var vipKeywordsRaw: String
        get() = sp.getString("vip_keywords", "") ?: ""
        set(v) {
            vipKeywordsCache = null
            sp.edit().putString("vip_keywords", v).apply()
        }

    var blacklistWordsRaw: String
        get() = sp.getString("blacklist_words", "") ?: ""
        set(v) {
            blacklistWordsCache = null
            sp.edit().putString("blacklist_words", v).apply()
        }

    var logRetentionDays: Int
        get() = sp.getInt("log_retention_days", 30)
        set(v) = sp.edit().putInt("log_retention_days", v).apply()

    fun getVipKeywords(): List<String> =
        vipKeywordsCache ?: vipKeywordsRaw.split(",").map { it.trim() }.filter { it.isNotEmpty() }.also {
            vipKeywordsCache = it
        }

    fun getBlacklistWords(): List<String> =
        blacklistWordsCache ?: blacklistWordsRaw.split(",").map { it.trim() }.filter { it.isNotEmpty() }.also {
            blacklistWordsCache = it
        }

    fun getPronunciationMap(): MutableMap<String, String> {
        pronunciationMapCache?.let { return it.toMutableMap() }
        val raw = sp.getString("pronunciation_dict", """{"৳":"Taka","Tk":"Taka"}""") ?: "{}"
        val map = mutableMapOf<String, String>()
        runCatching {
            val obj = JSONObject(raw)
            obj.keys().forEach { k -> map[k] = obj.getString(k) }
        }
        pronunciationMapCache = map.toMap()
        return map
    }

    fun savePronunciationMap(map: Map<String, String>) {
        val copy = map.toMap()
        pronunciationMapCache = copy
        val obj = JSONObject()
        copy.forEach { (k, v) -> obj.put(k, v) }
        sp.edit().putString("pronunciation_dict", obj.toString()).apply()
    }

    private fun migrateLegacyFinanceIfNeeded(dao: LexoraDao) {
        if (sp.getBoolean("room_migrated_fin", false)) return
        val raw = sp.getString("finance_ledger_json", "[]") ?: "[]"
        runCatching {
            val arr = JSONArray(raw)
            for (i in 0 until arr.length()) {
                val o = arr.getJSONObject(i)
                dao.insertFinance(
                    FinanceEntity(
                        time = o.optLong("time"),
                        provider = o.optString("provider", "Account"),
                        type = o.optString("type", "IN"),
                        amount = o.optDouble("amount", 0.0),
                        rawTitle = o.optString("rawTitle", "")
                    )
                )
            }
        }
        sp.edit().putBoolean("room_migrated_fin", true).remove("finance_ledger_json").apply()
    }

    fun observeFinanceTxsFlow(): Flow<List<FinanceTx>> {
        val dao = LexoraDatabase.get(appContext).dao()
        return dao.observeRecentFinance(500).map { list ->
            list.map { FinanceTx(it.time, it.provider, it.type, it.amount, it.rawTitle) }
        }
    }

    fun observeLogsFlow(): Flow<List<LogEntry>> {
        val dao = LexoraDatabase.get(appContext).dao()
        val cutoff = System.currentTimeMillis() - (logRetentionDays * 86_400_000L)
        return dao.observeRecentLogs(cutoff, 500).map { list ->
            list.map { it.toLogEntry() }
        }
    }

    fun recordFinanceTx(provider: String, type: String, amount: Double, rawTitle: String) {
        if (amount <= 0.0) return
        val now = System.currentTimeMillis()
        val newTx = FinanceTx(now, provider, type, amount, rawTitle)
        financeTxsCache = (listOf(newTx) + (financeTxsCache ?: emptyList())).take(500)

        val insertBlock = {
            synchronized(finLock) {
                val dao = LexoraDatabase.get(appContext).dao()
                migrateLegacyFinanceIfNeeded(dao)
                dao.insertFinance(
                    FinanceEntity(
                        time = now,
                        provider = provider,
                        type = type,
                        amount = amount,
                        rawTitle = rawTitle
                    )
                )
            }
        }
        if (Looper.myLooper() == Looper.getMainLooper()) {
            dbExecutor.execute { insertBlock() }
        } else {
            insertBlock()
        }
    }

    fun getFinanceTxs(): List<FinanceTx> {
        financeTxsCache?.let { return it }
        if (Looper.myLooper() == Looper.getMainLooper()) {
            warmupCachesIfNeeded()
            return emptyList()
        }
        return synchronized(finLock) {
            financeTxsCache?.let { return@synchronized it }
            val dao = LexoraDatabase.get(appContext).dao()
            migrateLegacyFinanceIfNeeded(dao)
            val loaded = dao.getRecentFinance(500).map {
                FinanceTx(it.time, it.provider, it.type, it.amount, it.rawTitle)
            }
            financeTxsCache = loaded
            loaded
        }
    }

    fun getTodayFinanceSummary(): Pair<Double, Double> {
        val cal = Calendar.getInstance().apply {
            set(Calendar.HOUR_OF_DAY, 0)
            set(Calendar.MINUTE, 0)
            set(Calendar.SECOND, 0)
        }
        val startOfDay = cal.timeInMillis
        var totalIn = 0.0
        var totalOut = 0.0
        getFinanceTxs().filter { it.time >= startOfDay }.forEach { tx ->
            if (tx.type == "IN") totalIn += tx.amount else totalOut += tx.amount
        }
        return totalIn to totalOut
    }

    fun checkDailyBudgetExceeded(): Pair<Boolean, Double> {
        val cap = dailySpendBudgetLimit
        if (cap <= 0.0) return false to 0.0
        val (_, todayOut) = getTodayFinanceSummary()
        return (todayOut > cap) to todayOut
    }

    fun getProviderTotals(): List<Pair<String, Double>> {
        val map = mutableMapOf<String, Double>()
        getFinanceTxs().forEach { tx ->
            map[tx.provider] = (map[tx.provider] ?: 0.0) + tx.amount
        }
        return map.entries.sortedByDescending { it.value }.map { it.key to it.value }
    }

    fun clearFinanceTxs() {
        financeTxsCache = emptyList()
        sp.edit().putBoolean("room_migrated_fin", true).remove("finance_ledger_json").apply()
        dbExecutor.execute {
            synchronized(finLock) {
                LexoraDatabase.get(appContext).dao().clearAllFinance()
            }
        }
    }

    fun exportFinanceCsv(): String {
        val fmt = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.ENGLISH)
        val sb = StringBuilder()
        sb.appendLine("DateTime,Provider,Type,Amount,SourceTitle")
        getFinanceTxs().forEach { tx ->
            val safeTitle = "\"${tx.rawTitle.replace("\"", "\"\"")}\""
            val safeProv = "\"${tx.provider.replace("\"", "\"\"")}\""
            sb.appendLine("${fmt.format(Date(tx.time))},$safeProv,${tx.type},${tx.amount},$safeTitle")
        }
        return sb.toString()
    }

    fun saveOtpEntry(code: String, sender: String) {
        if (!otpVaultEnabled || code.isBlank()) return
        synchronized(otpLock) {
            val now = System.currentTimeMillis()
            val active = getActiveOtps().filter { it.code != code }.take(8)
            val updated = listOf(OtpEntry(now, code, sender)) + active
            activeOtpsCache = updated

            val arr = JSONArray().apply {
                updated.forEach { e ->
                    put(JSONObject().apply {
                        put("time", e.time)
                        put("code", e.code)
                        put("sender", e.sender)
                    })
                }
            }
            val encrypted = LexoraHardwareCrypto.encrypt(appContext, arr.toString())
            sp.edit().putString("otp_vault_json", encrypted).apply()
        }
    }

    fun getActiveOtps(): List<OtpEntry> = synchronized(otpLock) {
        val now = System.currentTimeMillis()
        activeOtpsCache?.let { cached ->
            val valid = cached.filter { now - it.time <= 180_000L }
            if (valid.size == cached.size) return valid
            activeOtpsCache = valid
            if (valid.isEmpty()) {
                sp.edit().putString("otp_vault_json", "").apply()
            }
            return valid
        }

        val rawStored = sp.getString("otp_vault_json", "") ?: ""
        if (rawStored.isEmpty() || rawStored == "[]") {
            activeOtpsCache = emptyList()
            return emptyList()
        }
        val jsonStr = LexoraHardwareCrypto.decrypt(appContext, rawStored).ifBlank { "[]" }
        val arr = runCatching { JSONArray(jsonStr) }.getOrDefault(JSONArray())
        val list = mutableListOf<OtpEntry>()
        for (i in 0 until arr.length()) {
            val o = arr.getJSONObject(i)
            val t = o.optLong("time")
            if (now - t <= 180_000L) {
                list.add(OtpEntry(t, o.optString("code"), o.optString("sender")))
            }
        }
        val frozen = list.toList()
        activeOtpsCache = frozen
        frozen
    }

    fun clearAllOtps() = synchronized(otpLock) {
        activeOtpsCache = emptyList()
        sp.edit().putString("otp_vault_json", "").apply()
    }

    fun saveMeetingLink(app: String, url: String) {
        if (url.isBlank()) return
        synchronized(logLock) {
            val existing = getSavedMeetingLinks()
            val arr = JSONArray().apply {
                put(JSONObject().apply {
                    put("time", System.currentTimeMillis())
                    put("app", app)
                    put("url", url)
                })
                existing.filter { it.url != url }.take(19).forEach { e ->
                    put(JSONObject().apply {
                        put("time", e.time)
                        put("app", e.app)
                        put("url", e.url)
                    })
                }
            }
            val encrypted = LexoraHardwareCrypto.encrypt(appContext, arr.toString())
            sp.edit().putString("meeting_links_json", encrypted).apply()
        }
    }

    fun getSavedMeetingLinks(): List<MeetingLinkEntry> = synchronized(logLock) {
        val raw = sp.getString("meeting_links_json", "[]") ?: "[]"
        if (raw.isEmpty() || raw == "[]") return emptyList()
        val jsonStr = LexoraHardwareCrypto.decrypt(appContext, raw).ifBlank { "[]" }
        if (!raw.startsWith("ENC_V1:") && jsonStr != "[]") {
            val enc = LexoraHardwareCrypto.encrypt(appContext, jsonStr)
            if (enc.startsWith("ENC_V1:")) sp.edit().putString("meeting_links_json", enc).apply()
        }
        val arr = runCatching { JSONArray(jsonStr) }.getOrDefault(JSONArray())
        val list = mutableListOf<MeetingLinkEntry>()
        for (i in 0 until arr.length()) {
            val o = arr.getJSONObject(i)
            list.add(MeetingLinkEntry(o.optLong("time"), o.optString("app"), o.optString("url")))
        }
        list
    }

    fun clearMeetingLinks() = synchronized(logLock) {
        sp.edit().putString("meeting_links_json", "").apply()
    }

    fun appendSecurityEvent(eventType: String, detail: String) {
        synchronized(secLock) {
            val existing = getSecurityEvents()
            val arr = JSONArray().apply {
                put(JSONObject().apply {
                    put("time", System.currentTimeMillis())
                    put("type", eventType)
                    put("detail", detail)
                })
                existing.take(99).forEach { ev ->
                    put(JSONObject().apply {
                        put("time", ev.time)
                        put("type", ev.eventType)
                        put("detail", ev.detail)
                    })
                }
            }
            val encrypted = LexoraHardwareCrypto.encrypt(appContext, arr.toString())
            sp.edit().putString("security_audit_json", encrypted).apply()
        }
    }

    fun getSecurityEvents(): List<SecurityEvent> = synchronized(secLock) {
        val raw = sp.getString("security_audit_json", "[]") ?: "[]"
        if (raw.isEmpty() || raw == "[]") return emptyList()
        val jsonStr = LexoraHardwareCrypto.decrypt(appContext, raw).ifBlank { "[]" }
        if (!raw.startsWith("ENC_V1:") && jsonStr != "[]") {
            val enc = LexoraHardwareCrypto.encrypt(appContext, jsonStr)
            if (enc.startsWith("ENC_V1:")) sp.edit().putString("security_audit_json", enc).apply()
        }
        val arr = runCatching { JSONArray(jsonStr) }.getOrDefault(JSONArray())
        val list = mutableListOf<SecurityEvent>()
        for (i in 0 until arr.length()) {
            val o = arr.getJSONObject(i)
            list.add(SecurityEvent(o.optLong("time"), o.optString("type"), o.optString("detail")))
        }
        list
    }

    fun clearSecurityEvents() = synchronized(secLock) {
        sp.edit().putString("security_audit_json", "").apply()
    }

    data class LogEntry(
        val time: Long,
        val app: String,
        val title: String,
        val spoken: String,
        val priorityScore: Int = 50,
        val categoryTag: String = "MESSAGE",
        val extractedPhone: String = "",
        val extractedOtp: String = "",
        val extractedUrl: String = ""
    )

    private fun LogEntity.toLogEntry(): LogEntry = LogEntry(
        time = time,
        app = app,
        title = title,
        spoken = spoken,
        priorityScore = priorityScore,
        categoryTag = categoryTag,
        extractedPhone = extractedPhone,
        extractedOtp = extractedOtp,
        extractedUrl = extractedUrl
    )

    private fun migrateLegacyLogsIfNeeded(dao: LexoraDao) {
        if (sp.getBoolean("room_migrated_logs", false)) return
        val raw = sp.getString("offline_logs", "[]") ?: "[]"
        runCatching {
            val arr = JSONArray(raw)
            for (i in 0 until arr.length()) {
                val o = arr.getJSONObject(i)
                dao.insertLog(
                    LogEntity(
                        time = o.optLong("time"),
                        app = o.optString("app"),
                        title = o.optString("title"),
                        spoken = o.optString("spoken"),
                        priorityScore = o.optInt("priority", 50),
                        categoryTag = o.optString("cat", "MESSAGE"),
                        extractedPhone = o.optString("phone", ""),
                        extractedOtp = o.optString("otp", ""),
                        extractedUrl = o.optString("url", "")
                    )
                )
            }
        }
        sp.edit().putBoolean("room_migrated_logs", true).remove("offline_logs").apply()
    }

    fun pinLogEntry(entry: LogEntry) {
        synchronized(logLock) {
            val existing = getPinnedBookmarks()
            val arr = JSONArray().apply {
                put(entryToJson(entry))
                existing.filter { it.time != entry.time }.take(49).forEach { e ->
                    put(entryToJson(e))
                }
            }
            val encrypted = LexoraHardwareCrypto.encrypt(appContext, arr.toString())
            sp.edit().putString("pinned_bookmarks_json", encrypted).apply()
        }
    }

    fun unpinLogEntry(timeMs: Long) {
        synchronized(logLock) {
            val remaining = getPinnedBookmarks().filter { it.time != timeMs }
            val arr = JSONArray().apply { remaining.forEach { put(entryToJson(it)) } }
            val encrypted = if (remaining.isEmpty()) "" else LexoraHardwareCrypto.encrypt(appContext, arr.toString())
            sp.edit().putString("pinned_bookmarks_json", encrypted).apply()
        }
    }

    private fun entryToJson(entry: LogEntry) = JSONObject().apply {
        put("time", entry.time)
        put("app", entry.app)
        put("title", entry.title)
        put("spoken", entry.spoken)
        put("priority", entry.priorityScore)
        put("cat", entry.categoryTag)
        put("phone", entry.extractedPhone)
        put("otp", entry.extractedOtp)
        put("url", entry.extractedUrl)
    }

    fun getPinnedBookmarks(): List<LogEntry> = synchronized(logLock) {
        val raw = sp.getString("pinned_bookmarks_json", "[]") ?: "[]"
        if (raw.isEmpty() || raw == "[]") return emptyList()
        val jsonStr = LexoraHardwareCrypto.decrypt(appContext, raw).ifBlank { "[]" }
        if (!raw.startsWith("ENC_V1:") && jsonStr != "[]") {
            val enc = LexoraHardwareCrypto.encrypt(appContext, jsonStr)
            if (enc.startsWith("ENC_V1:")) sp.edit().putString("pinned_bookmarks_json", enc).apply()
        }
        val arr = runCatching { JSONArray(jsonStr) }.getOrDefault(JSONArray())
        val list = mutableListOf<LogEntry>()
        for (i in 0 until arr.length()) {
            val o = arr.getJSONObject(i)
            list.add(
                LogEntry(
                    time = o.optLong("time"),
                    app = o.optString("app"),
                    title = o.optString("title"),
                    spoken = o.optString("spoken"),
                    priorityScore = o.optInt("priority", 50),
                    categoryTag = o.optString("cat", "MESSAGE"),
                    extractedPhone = o.optString("phone", ""),
                    extractedOtp = o.optString("otp", ""),
                    extractedUrl = o.optString("url", "")
                )
            )
        }
        list
    }

    fun getOfflineLogs(): List<LogEntry> {
        val cutoff = System.currentTimeMillis() - (logRetentionDays * 86_400_000L)
        offlineLogsCache?.let { cached ->
            return cached.filter { it.time >= cutoff }
        }
        if (Looper.myLooper() == Looper.getMainLooper()) {
            warmupCachesIfNeeded()
            return emptyList()
        }
        return synchronized(logLock) {
            offlineLogsCache?.let { return@synchronized it.filter { e -> e.time >= cutoff } }
            val dao = LexoraDatabase.get(appContext).dao()
            migrateLegacyLogsIfNeeded(dao)
            val loaded = dao.getRecentLogs(cutoff, 500).map { it.toLogEntry() }
            offlineLogsCache = loaded
            loaded
        }
    }

    fun searchOfflineLogs(query: String): List<LogEntry> {
        val trimmed = query.trim()
        if (trimmed.isEmpty()) return getOfflineLogs()
        if (Looper.myLooper() == Looper.getMainLooper()) {
            return getOfflineLogs().filter {
                it.spoken.contains(trimmed, true) || it.app.contains(trimmed, true) || it.title.contains(trimmed, true)
            }
        }
        return synchronized(logLock) {
            val ftsQuery = LexoraDatabase.sanitizeFtsQuery(trimmed)
            if (ftsQuery.isEmpty()) {
                return@synchronized getOfflineLogs().filter {
                    it.spoken.contains(trimmed, true) || it.app.contains(trimmed, true) || it.title.contains(trimmed, true)
                }
            }
            val dao = LexoraDatabase.get(appContext).dao()
            migrateLegacyLogsIfNeeded(dao)
            runCatching {
                dao.searchLogsFts(ftsQuery).map { it.toLogEntry() }
            }.getOrElse {
                getOfflineLogs().filter {
                    it.spoken.contains(trimmed, true) || it.app.contains(trimmed, true) || it.title.contains(trimmed, true)
                }
            }
        }
    }

    fun appendOfflineLog(
        appName: String,
        title: String,
        spokenText: String,
        incrementSpokenCount: Boolean = true,
        priorityScore: Int = 50,
        categoryTag: String = "MESSAGE",
        extractedPhone: String = "",
        extractedOtp: String = "",
        extractedUrl: String = ""
    ) {
        val now = System.currentTimeMillis()
        val newEntry = LogEntry(
            time = now,
            app = appName,
            title = title,
            spoken = spokenText,
            priorityScore = priorityScore,
            categoryTag = categoryTag,
            extractedPhone = extractedPhone,
            extractedOtp = extractedOtp,
            extractedUrl = extractedUrl
        )
        offlineLogsCache = (listOf(newEntry) + (offlineLogsCache ?: emptyList())).take(500)

        var newCountVal = -1
        if (incrementSpokenCount) {
            val count = getTotalSpokenCount() + 1
            totalSpokenCountCache = count
            newCountVal = count

            val statsObj = runCatching { JSONObject(sp.getString("app_stats_json", "{}")) }.getOrDefault(JSONObject())
            statsObj.put(appName, statsObj.optInt(appName, 0) + 1)
            val catObj = runCatching { JSONObject(sp.getString("cat_stats_json", "{}")) }.getOrDefault(JSONObject())
            catObj.put(categoryTag, catObj.optInt(categoryTag, 0) + 1)

            val hr = Calendar.getInstance().get(Calendar.HOUR_OF_DAY)
            val peakObj = runCatching { JSONObject(sp.getString("peak_hours_json", "{}")) }.getOrDefault(JSONObject())
            peakObj.put(hr.toString(), peakObj.optInt(hr.toString(), 0) + 1)

            sp.edit()
                .putInt("total_spoken_count", count)
                .putString("app_stats_json", statsObj.toString())
                .putString("cat_stats_json", catObj.toString())
                .putString("peak_hours_json", peakObj.toString())
                .apply()
        }

        val dbWork = {
            synchronized(logLock) {
                val dao = LexoraDatabase.get(appContext).dao()
                migrateLegacyLogsIfNeeded(dao)
                dao.insertLog(
                    LogEntity(
                        time = now,
                        app = appName,
                        title = title,
                        spoken = spokenText,
                        priorityScore = priorityScore,
                        categoryTag = categoryTag,
                        extractedPhone = extractedPhone,
                        extractedOtp = extractedOtp,
                        extractedUrl = extractedUrl
                    )
                )
                if (newCountVal > 0 && newCountVal % 50 == 0) {
                    val cutoff = now - (logRetentionDays * 86_400_000L)
                    dao.pruneLogsBefore(cutoff)
                }
            }
        }
        if (Looper.myLooper() == Looper.getMainLooper()) {
            dbExecutor.execute { dbWork() }
        } else {
            dbWork()
        }
    }

    fun getTopAppStats(): List<Pair<String, Int>> = synchronized(logLock) {
        val obj = runCatching { JSONObject(sp.getString("app_stats_json", "{}")) }.getOrDefault(JSONObject())
        val list = mutableListOf<Pair<String, Int>>()
        obj.keys().forEach { k -> list.add(k to obj.optInt(k, 0)) }
        list.sortedByDescending { it.second }.take(6)
    }

    fun getCategoryStats(): List<Pair<String, Int>> = synchronized(logLock) {
        val obj = runCatching { JSONObject(sp.getString("cat_stats_json", "{}")) }.getOrDefault(JSONObject())
        val list = mutableListOf<Pair<String, Int>>()
        obj.keys().forEach { k -> list.add(k to obj.optInt(k, 0)) }
        list.sortedByDescending { it.second }.take(8)
    }

    fun getHourlyPeaks(): IntArray = synchronized(logLock) {
        val obj = runCatching { JSONObject(sp.getString("peak_hours_json", "{}")) }.getOrDefault(JSONObject())
        IntArray(24) { h -> obj.optInt(h.toString(), 0) }
    }

    fun recordThermalSnapshot(tempC: Int, batPct: Int) {
        synchronized(logLock) {
            val arr = runCatching { JSONArray(sp.getString("thermal_trend_json", "[]")) }.getOrDefault(JSONArray())
            val next = JSONArray().apply {
                put(JSONObject().apply {
                    put("time", System.currentTimeMillis())
                    put("temp", tempC)
                    put("bat", batPct)
                })
                for (i in 0 until minOf(arr.length(), 23)) put(arr.get(i))
            }
            sp.edit().putString("thermal_trend_json", next.toString()).apply()
        }
    }

    fun getThermalHistory(): List<Triple<Long, Int, Int>> = synchronized(logLock) {
        val arr = runCatching { JSONArray(sp.getString("thermal_trend_json", "[]")) }.getOrDefault(JSONArray())
        val list = mutableListOf<Triple<Long, Int, Int>>()
        for (i in 0 until arr.length()) {
            val o = arr.getJSONObject(i)
            list.add(Triple(o.optLong("time"), o.optInt("temp"), o.optInt("bat")))
        }
        list
    }

    fun getTotalSpokenCount(): Int =
        totalSpokenCountCache ?: sp.getInt("total_spoken_count", 0).also { totalSpokenCountCache = it }

    fun clearAllLogs() {
        offlineLogsCache = emptyList()
        sp.edit()
            .putBoolean("room_migrated_logs", true)
            .remove("offline_logs")
            .putString("app_stats_json", "{}")
            .putString("cat_stats_json", "{}")
            .putString("peak_hours_json", "{}")
            .apply()
        dbExecutor.execute {
            synchronized(logLock) {
                LexoraDatabase.get(appContext).dao().clearAllLogs()
            }
        }
    }

    fun wipeSensitiveHistory() {
        clearAllOtps()
        clearAllLogs()
        clearFinanceTxs()
        clearMeetingLinks()
        clearSecurityEvents()
        lastSpokenText = ""
        sp.edit().putString("pinned_bookmarks_json", "").apply()
    }

    fun resetAudioToFactoryPure() {
        independentVolumePct = 100
        preAmpBoostDb = 0
        vocalClarityPct = 0
        ambientClarityBoost = false
        spatialStereoEnabled = false
        whisperNightMode = false
        deEsserEnabled = false
        eqPreset = EqPreset.FLAT_PURE
        overrideHardwareVolume = false
        speechRate = 1.0f
        speechPitch = 1.0f
    }

    fun exportPlainTextReport(): String {
        val fmt = SimpleDateFormat("yyyy-MM-dd hh:mm a", Locale.ENGLISH)
        val sb = StringBuilder()
        sb.appendLine("=== Lexora Prism Report ===")
        sb.appendLine("Generated: ${fmt.format(Date())}")
        sb.appendLine("Total Spoken: ${getTotalSpokenCount()}")
        val (inAmt, outAmt) = getTodayFinanceSummary()
        sb.appendLine("Today Finance IN: $inAmt | OUT: $outAmt")
        sb.appendLine("--- Recent Logs ---")
        getOfflineLogs().take(40).forEach { e ->
            sb.appendLine("[${fmt.format(Date(e.time))}] (${e.categoryTag}/P${e.priorityScore}) ${e.app}: ${e.spoken}")
        }
        return sb.toString()
    }

    fun applyProfilePreset(profile: SmartProfile) {
        activeProfile = profile
        when (profile) {
            SmartProfile.NORMAL -> {
                readMode = ReadMode.FULL_MESSAGE
                headphoneOnlyMode = false
                privacyOnLockScreen = false
                quietHoursEnabled = false
                muteWhenScreenOn = false
                whisperNightMode = false
            }
            SmartProfile.OFFICE -> {
                readMode = ReadMode.TITLE_ONLY
                privacyOnLockScreen = true
                headphoneOnlyMode = false
                muteWhenScreenOn = true
                whisperNightMode = false
            }
            SmartProfile.RIDING -> {
                readMode = ReadMode.TITLE_ONLY
                headphoneOnlyMode = true
                shakeToStop = true
                muteWhenScreenOn = false
                whisperNightMode = false
            }
            SmartProfile.NIGHT -> {
                quietHoursEnabled = true
                privacyOnLockScreen = true
                whisperNightMode = true
            }
            SmartProfile.DRIVING -> {
                readMode = ReadMode.FULL_MESSAGE
                headphoneOnlyMode = true
                adaptiveSpeedLongText = true
                shakeToStop = true
                whisperNightMode = false
            }
            SmartProfile.STUDY -> {
                readMode = ReadMode.SMART_SUMMARY
                muteWhenScreenOn = true
                privacyOnLockScreen = true
                whisperNightMode = false
            }
        }
    }

    fun exportConfigJson(): String {
        val obj = JSONObject()
        obj.put("creator", CREATOR_NAME)
        obj.put("app", APP_NAME)
        obj.put("version", VERSION_TAG)
        obj.put("globalPart1", globalPart1)
        obj.put("globalPart2", globalPart2)
        obj.put("readMode", readMode.name)
        obj.put("luxuryTheme", luxuryTheme.name)
        obj.put("oledPureBlack", oledPureBlack)
        obj.put("chimeStyle", chimeStyle.name)
        obj.put("independentVolumePct", independentVolumePct)
        obj.put("preAmpBoostDb", preAmpBoostDb)
        obj.put("vocalClarityPct", vocalClarityPct)
        obj.put("ambientClarityBoost", ambientClarityBoost)
        obj.put("spatialStereoEnabled", spatialStereoEnabled)
        obj.put("whisperNightMode", whisperNightMode)
        obj.put("deEsserEnabled", deEsserEnabled)
        obj.put("eqPreset", eqPreset.name)
        obj.put("audioOutputChannel", audioOutputChannel.name)
        obj.put("overrideHardwareVolume", overrideHardwareVolume)
        obj.put("speechRate", speechRate.toDouble())
        obj.put("speechPitch", speechPitch.toDouble())
        obj.put("smartPromoFilterEnabled", smartPromoFilterEnabled)
        obj.put("priorityThreshold", priorityThreshold)
        obj.put("whitelistOnlyMode", whitelistOnlyMode)
        obj.put("pronunciation", sp.getString("pronunciation_dict", "{}"))
        obj.put("voiceSchedules", sp.getString("voice_schedules_json", "[]"))
        obj.put("spokenReminders", sp.getString("spoken_reminders_json", "[]"))
        obj.put("voiceSchedulesEnabled", voiceSchedulesEnabled)
        obj.put("announceMissedAfterSchedule", announceMissedAfterSchedule)
        obj.put("vip", vipKeywordsRaw)
        obj.put("blacklist", blacklistWordsRaw)
        obj.put("spotlight", spotlightKeywordsRaw)
        obj.put("trustedPhone", trustedPhoneNumber)
        obj.put("btAutoProfileEnabled", btAutoProfileEnabled)
        obj.put("btRidingDeviceName", btRidingDeviceName)
        obj.put("btDrivingDeviceName", btDrivingDeviceName)
        obj.put("handsFreeReplyEnabled", handsFreeReplyEnabled)
        obj.put("handsFreeVoiceDictation", handsFreeVoiceDictation)
        obj.put("defaultQuickReply", defaultQuickReply)
        obj.put("dailySpendBudgetLimit", dailySpendBudgetLimit)
        obj.put("autoReplyInDrivingMode", autoReplyInDrivingMode)
        obj.put("drivingAutoReplyMessage", drivingAutoReplyMessage)
        obj.put("secureScreenShieldEnabled", secureScreenShieldEnabled)
        return obj.toString(2)
    }

    fun importConfigJson(raw: String): Boolean = runCatching {
        val obj = JSONObject(raw)
        if (obj.has("globalPart1")) globalPart1 = obj.getString("globalPart1")
        if (obj.has("globalPart2")) globalPart2 = obj.getString("globalPart2")
        if (obj.has("readMode")) readMode = ReadMode.valueOf(obj.getString("readMode"))
        if (obj.has("luxuryTheme")) luxuryTheme = LuxuryTheme.valueOf(obj.getString("luxuryTheme"))
        if (obj.has("oledPureBlack")) oledPureBlack = obj.getBoolean("oledPureBlack")
        if (obj.has("chimeStyle")) chimeStyle = ChimeStyle.valueOf(obj.getString("chimeStyle"))
        if (obj.has("independentVolumePct")) independentVolumePct = obj.getInt("independentVolumePct")
        if (obj.has("preAmpBoostDb")) preAmpBoostDb = obj.getInt("preAmpBoostDb")
        if (obj.has("vocalClarityPct")) vocalClarityPct = obj.getInt("vocalClarityPct")
        if (obj.has("ambientClarityBoost")) ambientClarityBoost = obj.getBoolean("ambientClarityBoost")
        if (obj.has("spatialStereoEnabled")) spatialStereoEnabled = obj.getBoolean("spatialStereoEnabled")
        if (obj.has("whisperNightMode")) whisperNightMode = obj.getBoolean("whisperNightMode")
        if (obj.has("deEsserEnabled")) deEsserEnabled = obj.getBoolean("deEsserEnabled")
        if (obj.has("eqPreset")) eqPreset = EqPreset.valueOf(obj.getString("eqPreset"))
        if (obj.has("audioOutputChannel")) audioOutputChannel = AudioOutputChannel.valueOf(obj.getString("audioOutputChannel"))
        if (obj.has("overrideHardwareVolume")) overrideHardwareVolume = obj.getBoolean("overrideHardwareVolume")
        if (obj.has("speechRate")) speechRate = obj.getDouble("speechRate").toFloat()
        if (obj.has("speechPitch")) speechPitch = obj.getDouble("speechPitch").toFloat()
        if (obj.has("smartPromoFilterEnabled")) smartPromoFilterEnabled = obj.getBoolean("smartPromoFilterEnabled")
        if (obj.has("priorityThreshold")) priorityThreshold = obj.getInt("priorityThreshold")
        if (obj.has("whitelistOnlyMode")) whitelistOnlyMode = obj.getBoolean("whitelistOnlyMode")
        if (obj.has("pronunciation")) {
            pronunciationMapCache = null
            sp.edit().putString("pronunciation_dict", obj.getString("pronunciation")).apply()
        }
        if (obj.has("voiceSchedules")) {
            voiceSchedulesCache = null
            sp.edit().putString("voice_schedules_json", obj.getString("voiceSchedules")).apply()
        }
        if (obj.has("spokenReminders")) sp.edit().putString("spoken_reminders_json", obj.getString("spokenReminders")).apply()
        if (obj.has("voiceSchedulesEnabled")) voiceSchedulesEnabled = obj.getBoolean("voiceSchedulesEnabled")
        if (obj.has("announceMissedAfterSchedule")) announceMissedAfterSchedule = obj.getBoolean("announceMissedAfterSchedule")
        if (obj.has("vip")) vipKeywordsRaw = obj.getString("vip")
        if (obj.has("blacklist")) blacklistWordsRaw = obj.getString("blacklist")
        if (obj.has("spotlight")) spotlightKeywordsRaw = obj.getString("spotlight")
        if (obj.has("trustedPhone")) trustedPhoneNumber = obj.getString("trustedPhone")
        if (obj.has("btAutoProfileEnabled")) btAutoProfileEnabled = obj.getBoolean("btAutoProfileEnabled")
        if (obj.has("btRidingDeviceName")) btRidingDeviceName = obj.getString("btRidingDeviceName")
        if (obj.has("btDrivingDeviceName")) btDrivingDeviceName = obj.getString("btDrivingDeviceName")
        if (obj.has("handsFreeReplyEnabled")) handsFreeReplyEnabled = obj.getBoolean("handsFreeReplyEnabled")
        if (obj.has("handsFreeVoiceDictation")) handsFreeVoiceDictation = obj.getBoolean("handsFreeVoiceDictation")
        if (obj.has("defaultQuickReply")) defaultQuickReply = obj.getString("defaultQuickReply")
        if (obj.has("dailySpendBudgetLimit")) dailySpendBudgetLimit = obj.getDouble("dailySpendBudgetLimit")
        if (obj.has("autoReplyInDrivingMode")) autoReplyInDrivingMode = obj.getBoolean("autoReplyInDrivingMode")
        if (obj.has("drivingAutoReplyMessage")) drivingAutoReplyMessage = obj.getString("drivingAutoReplyMessage")
        if (obj.has("secureScreenShieldEnabled")) secureScreenShieldEnabled = obj.getBoolean("secureScreenShieldEnabled")
        true
    }.getOrDefault(false)

    fun exportEncryptedConfig(password: String): String {
        val plain = exportConfigJson()
        return if (password.isBlank()) plain else LexoraHardwareCrypto.encryptWithPassword(plain, password)
    }

    fun importEncryptedConfig(raw: String, password: String): Boolean {
        val trimmed = raw.trim()
        if (LexoraHardwareCrypto.isEncryptedBackupPayload(trimmed)) {
            if (password.isBlank()) return false
            val decrypted = LexoraHardwareCrypto.decryptWithPassword(trimmed, password) ?: return false
            return importConfigJson(decrypted)
        }
        return importConfigJson(trimmed)
    }
}
