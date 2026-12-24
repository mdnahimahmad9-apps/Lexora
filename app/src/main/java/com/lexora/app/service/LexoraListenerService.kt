package com.lexora.app.service

import android.Manifest
import android.app.KeyguardManager
import android.app.Notification
import android.app.NotificationManager
import android.app.Person
import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.location.LocationManager
import android.media.AudioDeviceCallback
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.media.session.MediaSession
import android.media.session.PlaybackState
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.net.Uri
import android.os.BatteryManager
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.os.SystemClock
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import android.provider.ContactsContract
import android.provider.Settings
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.speech.tts.TextToSpeech
import android.speech.tts.Voice
import android.telephony.PhoneStateListener
import android.telephony.TelephonyCallback
import android.telephony.TelephonyManager
import android.view.KeyEvent
import androidx.core.content.ContextCompat
import com.lexora.app.data.LexoraPrefs
import com.lexora.app.data.SmartProfile
import com.lexora.app.engine.AdvancedTextProcessor
import com.lexora.app.engine.LexoraStateHub
import com.lexora.app.engine.AutomationEngine
import com.lexora.app.engine.ChimeStyle
import com.lexora.app.engine.HandsFreeReplyEngine
import com.lexora.app.engine.MasterAudioPipeline
import com.lexora.app.engine.SamsungHardwareGuard
import com.lexora.app.engine.SpeechSegment
import com.lexora.app.engine.StudioChimeEngine
import com.lexora.app.device.MemoryGuard
import com.lexora.app.security.AntiTheftManager
import com.lexora.app.voice.NeuralTtsEngine
import com.lexora.app.voice.TtsLanguageRouter
import com.lexora.app.voice.zonos.ZonosNotificationEngine
import com.lexora.app.widget.LexoraWidgetProvider
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicInteger
import kotlin.math.sqrt

class LexoraListenerService : NotificationListenerService(), TextToSpeech.OnInitListener, SensorEventListener {

    companion object {
        @Volatile
        var isListenerBound: Boolean = false
            private set

        @Volatile
        private var activeInstance: LexoraListenerService? = null

        @Volatile var liveLastGForce: Float = 0f
        @Volatile var liveIsFaceDown: Boolean = false
        @Volatile var liveIsInPocket: Boolean = false
        @Volatile var liveShakeDetectedAtMs: Long = 0L
        @Volatile var liveLastAudioRoute: String = "Speaker"
        @Volatile var liveBatteryPct: Int = 100
        @Volatile var liveBatteryTempC: Int = 30
        @Volatile var liveIsCharging: Boolean = false
        @Volatile var liveNetworkLabel: String = "Offline"
        @Volatile var liveTtsEnginePkg: String = "System TTS"
        @Volatile var liveBanglaSupported: Boolean = true
        @Volatile var liveTtsReady: Boolean = false

        private var sensorLabListeners = 0

        private const val ACTION_WIFI_AP_STATE_CHANGED = "android.net.wifi.WIFI_AP_STATE_CHANGED"
        private const val EXTRA_WIFI_AP_STATE = "wifi_state"
        private const val WIFI_AP_STATE_DISABLED = 11
        private const val WIFI_AP_STATE_ENABLED = 13

        fun syncMotionGuard() {
            activeInstance?.let { svc ->
                svc.mainHandler.post { svc.refreshSensorRegistrations() }
            }
        }

        fun setSensorLabActive(active: Boolean) {
            sensorLabListeners = if (active) (sensorLabListeners + 1) else (sensorLabListeners - 1).coerceAtLeast(0)
            activeInstance?.let { svc ->
                svc.mainHandler.post { svc.refreshSensorRegistrations() }
            }
        }

        fun getInstalledTtsVoices(): List<Voice> {
            val eng = activeInstance?.tts ?: return emptyList()
            return runCatching { eng.voices?.toList().orEmpty() }.getOrDefault(emptyList())
        }

        fun replayLastSpoken(context: Context) {
            val prefs = LexoraPrefs(context)
            val txt = prefs.lastSpokenText
            if (txt.isBlank()) return
            activeInstance?.let { svc ->
                svc.mainHandler.post {
                    svc.enqueueSpeech(
                        text = txt,
                        isBangla = prefs.lastSpokenBangla,
                        categoryTag = prefs.lastSpokenCategory,
                        priority = 95,
                        segments = AdvancedTextProcessor.splitByScript(txt),
                        alreadyRetried = false
                    )
                }
            }
        }

        fun triggerHandsFreeReply(context: Context): Boolean {
            val svc = activeInstance ?: return false
            if (!HandsFreeReplyEngine.hasFreshReplyTarget()) return false
            svc.mainHandler.post { svc.executeHandsFreeQuickReply() }
            return true
        }

        fun speakSecurityShout(text: String) {
            activeInstance?.let { svc ->
                svc.mainHandler.post {
                    svc.enqueueSpeech(
                        text = text,
                        isBangla = false,
                        categoryTag = "SECURITY",
                        priority = 100,
                        volumeMultiplier = 1.5f,
                        alreadyRetried = false
                    )
                }
            }
        }

        fun triggerScreenOffDiagnosticTest(context: Context) {
            val prefs = LexoraPrefs(context)
            val bn = prefs.appLanguage == "bn"
            val svc = activeInstance
            if (svc != null) {
                svc.mainHandler.post {
                    svc.enqueueSpeech(
                        text = if (bn) "নেক্সোরা স্ক্রিন-অফ ডায়াগনস্টিক সফল। জিরো-লেটেন্সি ওয়েক কোর সম্পূর্ণ সচল।" else "Lexora Screen-Off Diagnostic Passed. Zero latency wake core is 100 percent operational.",
                        isBangla = bn,
                        categoryTag = "VIP",
                        priority = 100,
                        alreadyRetried = false
                    )
                }
            } else {
                prefs.lastDiagnosticMsg = "Screen-Off Test Fired (Rebinding Listener...)"
                LexoraStateHub.updateTelemetry { it.copy(diagMsg = prefs.lastDiagnosticMsg) }
                ImmortalKeepAliveService.start(context)
                ImmortalKeepAliveService.ensureListenerBound(context)
            }
        }

        fun triggerSnoozeOrReminderSpeech(context: Context, text: String) {
            activeInstance?.let { svc ->
                svc.mainHandler.post {
                    svc.enqueueSpeech(
                        text = text,
                        isBangla = false,
                        categoryTag = "MEETING",
                        priority = 92,
                        alreadyRetried = false
                    )
                }
            } ?: run {
                ImmortalKeepAliveService.start(context)
                ImmortalKeepAliveService.ensureListenerBound(context)
            }
        }

        fun triggerPomodoroAlarmFire(context: Context) {
            activeInstance?.let { svc ->
                svc.mainHandler.post { svc.checkPomodoroTick() }
            } ?: run {
                ImmortalKeepAliveService.start(context)
                ImmortalKeepAliveService.ensureListenerBound(context)
            }
        }

        fun triggerReminderAlarmFire(context: Context, label: String) {
            activeInstance?.let { svc ->
                svc.mainHandler.post { svc.handleExactReminderFire(label) }
            } ?: run {
                ImmortalKeepAliveService.start(context)
                ImmortalKeepAliveService.ensureListenerBound(context)
            }
        }

        fun triggerClockChimeAlarmFire(context: Context) {
            activeInstance?.let { svc ->
                svc.mainHandler.post {
                    svc.checkHourlyTimeChime()
                    svc.checkEveningWrapUpBriefing()
                    AutomationEngine.scheduleExactHourlyCheck(context.applicationContext, LexoraPrefs(context))
                }
            } ?: run {
                ImmortalKeepAliveService.start(context)
                ImmortalKeepAliveService.ensureListenerBound(context)
            }
        }
    }

    private lateinit var prefs: LexoraPrefs
    private lateinit var audioManager: AudioManager
    private lateinit var powerManager: PowerManager
    private lateinit var sensorManager: SensorManager
    private lateinit var connectivityManager: ConnectivityManager
    private lateinit var telephonyManager: TelephonyManager
    private lateinit var locationManager: LocationManager

    private val notificationExecutor: ExecutorService = Executors.newSingleThreadExecutor { r ->
        Thread(r, "LexoraNotifWorker").apply { priority = Thread.NORM_PRIORITY + 1 }
    }

    private var mediaSession: MediaSession? = null
    private var mediaButtonTapCount = 0
    private val mediaTapCommitRunnable = Runnable {
        val taps = mediaButtonTapCount
        mediaButtonTapCount = 0
        when {
            taps >= 3 && prefs.handsFreeReplyEnabled && HandsFreeReplyEngine.hasFreshReplyTarget() ->
                executeHandsFreeQuickReply()
            taps >= 2 -> replayLastSpoken(applicationContext)
        }
    }
    private var activeSpeechRecognizer: SpeechRecognizer? = null

    @Volatile private var tts: TextToSpeech? = null
    @Volatile private var isTtsReady = false
    @Volatile private var isTtsInitializing = false
    private var ttsInitStartedAtMs = 0L
    private var defaultSystemLocale: Locale = Locale.getDefault()

    private data class QueuedSpeech(
        val text: String,
        val isBangla: Boolean,
        val categoryTag: String,
        val priority: Int,
        val volumeMult: Float,
        val speedMult: Float,
        val forceWhisper: Boolean,
        val playChime: Boolean,
        val alreadyRetried: Boolean
    )

    private val pendingSpeech = mutableListOf<QueuedSpeech>()
    private val pendingLock = Any()

    private val voiceDispatchQueue = ArrayDeque<QueuedSpeech>()
    private var isDispatchingVoice = false

    private var wakeLock: PowerManager.WakeLock? = null
    private val wakeHoldCount = AtomicInteger(0)
    private val wakeLockSync = Any()

    private val mainHandler = Handler(Looper.getMainLooper())
    private var monitorsRegistered = false
    private var monitorsArmedAtMs = 0L
    private var pendingChargerInfoRunnable: Runnable? = null

    private var telephonyCallback: Any? = null
    @Suppress("DEPRECATION")
    private var legacyPhoneListener: PhoneStateListener? = null

    private val lastAppSpokenTime = ConcurrentHashMap<String, Long>()
    private val lastAppHash = ConcurrentHashMap<String, Int>()
    private val lastSenderTime = ConcurrentHashMap<String, Long>()
    private val lastAutoReplySentMs = ConcurrentHashMap<String, Long>()
    private val senderEscalationMap = ConcurrentHashMap<String, MutableList<Long>>()
    private val lastRecentGlobalHashTime = ConcurrentHashMap<Int, Long>()
    private val burstCounterMap = ConcurrentHashMap<String, MutableList<Long>>()
    private val burstCooldownMap = ConcurrentHashMap<String, Long>()
    private val missedNightBuffer = mutableListOf<String>()
    private val missedScheduleBuffer = mutableListOf<String>()

    private var announcedLowPct = false
    private var announced80Pct = false
    private var announcedFullPct = false
    private var announcedOverheat = false
    private var announcedCold = false
    private var lastThermalSnapMs = 0L
    private var lastReminderMinuteKey = ""
    private var lastClockChimeKey = ""

    @Volatile private var isSpeakingNow = false
    @Volatile private var isCallActive = false
    private var wasRinging = false
    private var lastCallerName: String? = null
    private var lastShakeTime = 0L

    @Volatile private var wifiConnected = false
    @Volatile private var mobileDataConnected = false
    @Volatile private var vpnConnected = false
    @Volatile private var btAudioConnected = false
    @Volatile private var wiredHeadsetConnected = false
    @Volatile private var lastBtName: String = ""
    @Volatile private var airplaneModeOn = false
    @Volatile private var locationEnabled = false
    @Volatile private var batterySaverOn = false
    @Volatile private var hotspotOn = false

    private val systemEventsReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            when (intent?.action) {
                Intent.ACTION_SCREEN_OFF -> {
                    val engineOk = runCatching { tts?.engines?.isNotEmpty() == true }.getOrDefault(false)
                    if (!isTtsReady || tts == null || !engineOk) {
                        initTtsEngine(force = true)
                    }
                }
                Intent.ACTION_SCREEN_ON -> {
                    liveIsInPocket = false
                    LexoraStateHub.updateTelemetry { it.copy(isInPocket = false) }
                }
                Intent.ACTION_BATTERY_CHANGED -> handleBatteryChanged(intent)
                Intent.ACTION_POWER_CONNECTED -> {
                    prefs.powerConnectedAtMs = System.currentTimeMillis()
                    prefs.powerConnectedPct = liveBatteryPct
                    val looseCable = SamsungHardwareGuard.recordPowerConnectionEdge(applicationContext, true)
                    pendingChargerInfoRunnable?.let { mainHandler.removeCallbacks(it) }
                    if (looseCable) {
                        triggerCategoryVibration("SECURITY")
                        speakSystemAlert(
                            "Warning! Loose charger cable connection detected. Please check your cable.",
                            "সতর্কতা! চার্জার কেবল লুজ কানেকশন হয়েছে, অনুগ্রহ করে কেবলটি ঠিকমতো লাগান।"
                        )
                    } else if (prefs.announceChargerState) {
                        val delayed = Runnable {
                            if (!liveIsCharging) return@Runnable
                            val wattInfo = SamsungHardwareGuard.buildChargingAnnouncement(applicationContext)
                            if (wattInfo != null) {
                                speakSystemAlert(
                                    "Charger connected. ${wattInfo.first}",
                                    "চার্জার সংযুক্ত হয়েছে। ${wattInfo.second}"
                                )
                            } else {
                                speakSystemAlert("Charger connected", "চার্জার সংযুক্ত হয়েছে")
                            }
                        }
                        pendingChargerInfoRunnable = delayed
                        mainHandler.postDelayed(delayed, 1800L)
                    }
                }
                Intent.ACTION_POWER_DISCONNECTED -> {
                    pendingChargerInfoRunnable?.let { mainHandler.removeCallbacks(it) }
                    if (prefs.antiTheftChargerGuardArmed) {
                        val grace = prefs.antiTheftChargerGraceSec
                        if (grace > 0) {
                            mainHandler.postDelayed({
                                if (prefs.antiTheftChargerGuardArmed) {
                                    prefs.antiTheftChargerGuardArmed = false
                                    AntiTheftManager.triggerFullTheftProtocol(applicationContext, "Charger Unplugged While Armed")
                                }
                            }, grace * 1000L)
                        } else {
                            prefs.antiTheftChargerGuardArmed = false
                            AntiTheftManager.triggerFullTheftProtocol(applicationContext, "Charger Unplugged While Armed")
                        }
                    } else {
                        val looseCable = SamsungHardwareGuard.recordPowerConnectionEdge(applicationContext, false)
                        if (looseCable) {
                            triggerCategoryVibration("SECURITY")
                            speakSystemAlert(
                                "Warning! Loose charger cable detected.",
                                "সতর্কতা! চার্জারের কেবল লুজ হয়েছে, বারবার ডিসকানেক্ট হচ্ছে।"
                            )
                        } else if (prefs.announceChargerState) {
                            val connMs = prefs.powerConnectedAtMs
                            val startPct = prefs.powerConnectedPct
                            val gained = if (startPct in 0..100) liveBatteryPct - startPct else 0
                            val mins = if (connMs > 0L) ((System.currentTimeMillis() - connMs) / 60_000L).toInt() else 0
                            val enMsg = if (gained >= 3 && mins >= 1) {
                                "Charger disconnected. Charged plus $gained percent in $mins minutes."
                            } else {
                                "Charger disconnected"
                            }
                            val bnMsg = if (gained >= 3 && mins >= 1) {
                                "চার্জার খোলা হয়েছে। $mins মিনিটে $gained শতাংশ চার্জ হয়েছে।"
                            } else {
                                "চার্জার খোলা হয়েছে"
                            }
                            speakSystemAlert(enMsg, bnMsg)
                        }
                    }
                    prefs.powerConnectedAtMs = 0L
                }
                Intent.ACTION_USER_PRESENT -> deliverMorningBriefingIfReady()
                Intent.ACTION_TIME_TICK -> {
                    syncScheduleTransition()
                    checkPomodoroTick()
                    checkCustomSpokenReminders()
                    checkHourlyTimeChime()
                    checkEveningWrapUpBriefing()
                }
                AudioManager.RINGER_MODE_CHANGED_ACTION -> handleRingerModeChange()
                Intent.ACTION_AIRPLANE_MODE_CHANGED -> {
                    val nowOn = Settings.Global.getInt(contentResolver, Settings.Global.AIRPLANE_MODE_ON, 0) != 0
                    if (nowOn != airplaneModeOn) {
                        airplaneModeOn = nowOn
                        if (nowOn && prefs.antiTheftTamperGuardArmed) {
                            prefs.antiTheftTamperGuardArmed = false
                            AntiTheftManager.triggerFullTheftProtocol(applicationContext, "Airplane Mode Tampered While Armed")
                            return
                        }
                        if (isPastStartupGuard() && prefs.announceNetworkChange && prefs.masterSwitch) {
                            speakSystemAlert(
                                if (nowOn) "Airplane mode on" else "Airplane mode off",
                                if (nowOn) "এয়ারপ্লেন মোড চালু হয়েছে" else "এয়ারপ্লেন মোড বন্ধ হয়েছে"
                            )
                        }
                    }
                }
                LocationManager.MODE_CHANGED_ACTION -> {
                    val nowOn = locationManager.isLocationEnabled
                    if (nowOn != locationEnabled) {
                        locationEnabled = nowOn
                        if (isPastStartupGuard() && prefs.announceNetworkChange && prefs.masterSwitch) {
                            speakSystemAlert(
                                if (nowOn) "Location turned on" else "Location turned off",
                                if (nowOn) "লোকেশন চালু হয়েছে" else "লোকেশন বন্ধ হয়েছে"
                            )
                        }
                    }
                }
                PowerManager.ACTION_POWER_SAVE_MODE_CHANGED -> {
                    val nowOn = powerManager.isPowerSaveMode
                    if (nowOn != batterySaverOn) {
                        batterySaverOn = nowOn
                        if (isPastStartupGuard() && prefs.announceNetworkChange && prefs.masterSwitch) {
                            speakSystemAlert(
                                if (nowOn) "Battery saver on" else "Battery saver off",
                                if (nowOn) "ব্যাটারি সেভার চালু হয়েছে" else "ব্যাটারি সেভার বন্ধ হয়েছে"
                            )
                        }
                    }
                }
                ACTION_WIFI_AP_STATE_CHANGED -> {
                    val state = intent.getIntExtra(EXTRA_WIFI_AP_STATE, -1)
                    val nowOn = when (state) {
                        WIFI_AP_STATE_ENABLED -> true
                        WIFI_AP_STATE_DISABLED -> false
                        else -> hotspotOn
                    }
                    if (nowOn != hotspotOn) {
                        hotspotOn = nowOn
                        if (isPastStartupGuard() && prefs.announceNetworkChange && prefs.masterSwitch) {
                            speakSystemAlert(
                                if (nowOn) "Hotspot turned on" else "Hotspot turned off",
                                if (nowOn) "হটস্পট চালু হয়েছে" else "হটস্পট বন্ধ হয়েছে"
                            )
                        }
                    }
                }
            }
        }
    }

    private val wifiCallback = object : ConnectivityManager.NetworkCallback() {
        override fun onAvailable(network: Network) {
            val metered = runCatching {
                val caps = connectivityManager.getNetworkCapabilities(network)
                caps != null && !caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED)
            }.getOrDefault(false)
            if (!wifiConnected) {
                wifiConnected = true
                updateNetworkLabel()
                if (isPastStartupGuard() && prefs.announceNetworkChange && prefs.masterSwitch) {
                    speakSystemAlert(
                        if (metered) "Wi-Fi connected, metered" else "Wi-Fi connected",
                        if (metered) "মিটার্ড ওয়াই-ফাই সংযুক্ত হয়েছে" else "ওয়াই-ফাই সংযুক্ত হয়েছে"
                    )
                }
            }
        }

        override fun onLost(network: Network) {
            mainHandler.postDelayed({
                val stillHasWifi = hasActiveTransport(NetworkCapabilities.TRANSPORT_WIFI)
                if (!stillHasWifi && wifiConnected) {
                    wifiConnected = false
                    updateNetworkLabel()
                    if (isPastStartupGuard() && prefs.announceNetworkChange && prefs.masterSwitch) {
                        speakSystemAlert("Wi-Fi disconnected", "ওয়াই-ফাই বিচ্ছিন্ন হয়েছে")
                        if (hasActiveTransport(NetworkCapabilities.TRANSPORT_CELLULAR) && mobileDataConnected) {
                            speakSystemAlert("Mobile data connected", "মোবাইল ডেটা চালু হয়েছে")
                        }
                    }
                }
            }, 250L)
        }
    }

    private val mobileDataCallback = object : ConnectivityManager.NetworkCallback() {
        override fun onAvailable(network: Network) {
            if (!mobileDataConnected) {
                mobileDataConnected = true
                updateNetworkLabel()
                if (isPastStartupGuard() && prefs.announceNetworkChange && prefs.masterSwitch) {
                    speakSystemAlert("Mobile data connected", "মোবাইল ডেটা সংযুক্ত হয়েছে")
                }
            }
        }

        override fun onLost(network: Network) {
            mainHandler.postDelayed({
                val stillHasData = hasActiveTransport(NetworkCapabilities.TRANSPORT_CELLULAR)
                if (!stillHasData && mobileDataConnected) {
                    mobileDataConnected = false
                    updateNetworkLabel()
                    if (isPastStartupGuard() && prefs.announceNetworkChange && prefs.masterSwitch) {
                        speakSystemAlert("Mobile data disconnected", "মোবাইল ডেটা বিচ্ছিন্ন হয়েছে")
                    }
                }
            }, 250L)
        }
    }

    private val vpnCallback = object : ConnectivityManager.NetworkCallback() {
        override fun onAvailable(network: Network) {
            if (!vpnConnected) {
                vpnConnected = true
                updateNetworkLabel()
                if (isPastStartupGuard() && prefs.announceNetworkChange && prefs.masterSwitch) {
                    speakSystemAlert("VPN connected", "ভিপিএন সংযুক্ত হয়েছে")
                }
            }
        }

        override fun onLost(network: Network) {
            mainHandler.postDelayed({
                val stillHasVpn = hasActiveTransport(NetworkCapabilities.TRANSPORT_VPN, requireInternet = false)
                if (!stillHasVpn && vpnConnected) {
                    vpnConnected = false
                    updateNetworkLabel()
                    if (isPastStartupGuard() && prefs.announceNetworkChange && prefs.masterSwitch) {
                        speakSystemAlert("VPN disconnected", "ভিপিএন বিচ্ছিন্ন হয়েছে")
                    }
                }
            }, 250L)
        }
    }

    private val audioDeviceCallback = object : AudioDeviceCallback() {
        override fun onAudioDevicesAdded(addedDevices: Array<out AudioDeviceInfo>?) {
            syncExternalAudioStates(announce = true)
        }

        override fun onAudioDevicesRemoved(removedDevices: Array<out AudioDeviceInfo>?) {
            syncExternalAudioStates(announce = true)
        }
    }

    override fun onCreate() {
        super.onCreate()
        activeInstance = this
        prefs = LexoraPrefs(applicationContext)
        audioManager = getSystemService(Context.AUDIO_SERVICE) as AudioManager
        powerManager = getSystemService(Context.POWER_SERVICE) as PowerManager
        sensorManager = getSystemService(Context.SENSOR_SERVICE) as SensorManager
        connectivityManager = getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
        telephonyManager = getSystemService(Context.TELEPHONY_SERVICE) as TelephonyManager
        locationManager = getSystemService(Context.LOCATION_SERVICE) as LocationManager

        StudioChimeEngine.warmupCache()
        MemoryGuard.install(applicationContext)
        ZonosNotificationEngine.registerSettingsObserver(applicationContext)
        NeuralTtsEngine.warmupAsync(applicationContext)
        setupMediaSessionAnchor()
        initTtsEngine(force = true)
        ensureSystemMonitorsRegistered()
        syncSnapshotToHub()
        armDozeProofAlarms()

        HealthWatchdogWorker.schedule(applicationContext)
        if (prefs.masterSwitch) {
            ImmortalKeepAliveService.start(applicationContext)
            ImmortalKeepAliveService.scheduleHeartbeat(applicationContext, 5 * 60 * 1000L)
        }
    }

    private fun armDozeProofAlarms() {
        AutomationEngine.scheduleNextSpokenReminder(applicationContext, prefs)
        AutomationEngine.scheduleExactHourlyCheck(applicationContext, prefs)
        if (prefs.pomodoroActive && prefs.pomodoroEndMs > System.currentTimeMillis()) {
            AutomationEngine.schedulePomodoroExactAlarm(applicationContext, prefs.pomodoroEndMs)
        }
    }

    private fun syncSnapshotToHub() {
        LexoraStateHub.updateTelemetry {
            it.copy(
                spokenCount = prefs.getTotalSpokenCount(),
                diagMsg = prefs.lastDiagnosticMsg,
                activeOtps = prefs.getActiveOtps(),
                ttsReady = isTtsReady,
                ttsEnginePkg = liveTtsEnginePkg,
                banglaSupported = liveBanglaSupported,
                batteryPct = liveBatteryPct,
                batteryTempC = liveBatteryTempC,
                isCharging = liveIsCharging,
                audioRoute = liveLastAudioRoute,
                networkLabel = liveNetworkLabel
            )
        }
    }

    private fun setupMediaSessionAnchor() {
        runCatching {
            mediaSession = MediaSession(applicationContext, "LexoraSingularityAnchor").apply {
                setCallback(object : MediaSession.Callback() {
                    override fun onPause() = stopAllSpeechNow()
                    override fun onStop() = stopAllSpeechNow()
                    override fun onPlay() {
                        if (isSpeakingNow) stopAllSpeechNow() else replayLastSpoken(applicationContext)
                    }
                    override fun onSkipToNext() = replayLastSpoken(applicationContext)
                    override fun onSkipToPrevious() {
                        if (prefs.handsFreeReplyEnabled) executeHandsFreeQuickReply()
                    }

                    override fun onMediaButtonEvent(mediaButtonIntent: Intent): Boolean {
                        val ke = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                            mediaButtonIntent.getParcelableExtra(Intent.EXTRA_KEY_EVENT, KeyEvent::class.java)
                        } else {
                            @Suppress("DEPRECATION")
                            mediaButtonIntent.getParcelableExtra(Intent.EXTRA_KEY_EVENT)
                        }
                        if (ke != null && ke.action == KeyEvent.ACTION_DOWN) {
                            if ((ke.keyCode == KeyEvent.KEYCODE_MEDIA_PREVIOUS ||
                                    ke.keyCode == KeyEvent.KEYCODE_ASSIST ||
                                    ke.keyCode == KeyEvent.KEYCODE_VOICE_ASSIST) &&
                                prefs.handsFreeReplyEnabled
                            ) {
                                executeHandsFreeQuickReply()
                                return true
                            }
                            if (isSpeakingNow) {
                                mediaButtonTapCount = 0
                                mainHandler.removeCallbacks(mediaTapCommitRunnable)
                                stopAllSpeechNow()
                                return true
                            }
                            mediaButtonTapCount += 1
                            mainHandler.removeCallbacks(mediaTapCommitRunnable)
                            if (mediaButtonTapCount >= 3 && prefs.handsFreeReplyEnabled) {
                                mediaButtonTapCount = 0
                                executeHandsFreeQuickReply()
                                return true
                            }
                            mainHandler.postDelayed(mediaTapCommitRunnable, 420L)
                            return true
                        }
                        return super.onMediaButtonEvent(mediaButtonIntent)
                    }
                })
                setMediaSessionState(false)
            }
        }
    }

    private fun executeHandsFreeQuickReply() {
        val hasTarget = HandsFreeReplyEngine.hasFreshReplyTarget()
        val canDictate = prefs.handsFreeVoiceDictation &&
            ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED &&
            SpeechRecognizer.isRecognitionAvailable(this)

        if (!canDictate) {
            if (!hasTarget) {
                speakSystemAlert("No recent message to reply to", "উত্তর দেওয়ার মতো কোনো নতুন মেসেজ নেই")
                return
            }
            val (ok, sender) = HandsFreeReplyEngine.sendQuickReply(applicationContext, prefs.defaultQuickReply)
            if (ok) {
                updateDiag("Quick Reply Sent to $sender")
                speakSystemAlert("Quick reply sent to $sender", "$sender-কে দ্রুত উত্তর পাঠানো হয়েছে")
            }
            return
        }

        stopAllSpeechNow()
        StudioChimeEngine.playChime(ChimeStyle.AERO_PING, prefs)
        mainHandler.postDelayed({
            startOfflineReplyDictation()
        }, 220L)
    }

    private fun handleOfflineVoiceCommandOrReply(heardRaw: String) {
        val lower = heardRaw.lowercase(Locale.ENGLISH)
        when {
            lower.contains("replay") || lower.contains("last message") || lower.contains("আবার") -> {
                replayLastSpoken(applicationContext)
            }
            lower.contains("finance") || lower.contains("money") || lower.contains("balance") ||
                lower.contains("টাকা") || lower.contains("বিকাশ") || lower.contains("খরচ") -> {
                val (inAmt, outAmt) = prefs.getTodayFinanceSummary()
                val net = inAmt - outAmt
                speakSystemAlert(
                    "Today's finance: received ${inAmt.toInt()} Taka, spent ${outAmt.toInt()} Taka, net ${net.toInt()} Taka.",
                    "আজকের হিসাব: আয় ${inAmt.toInt()} টাকা, খরচ ${outAmt.toInt()} টাকা, নিট ${net.toInt()} টাকা।"
                )
            }
            lower.contains("mute") || lower.contains("snooze") || lower.contains("সাইলেন্ট") -> {
                prefs.pausedUntilMs = System.currentTimeMillis() + 30 * 60_000L
                updateDiag("Snoozed 30m via Voice")
                ImmortalKeepAliveService.refreshNotification(applicationContext)
                LexoraWidgetProvider.refreshAll(applicationContext)
                speakSystemAlert("Voice alerts snoozed for 30 minutes.", "৩০ মিনিটের জন্য ভয়েস অ্যালার্ট সাইলেন্ট করা হলো।")
            }
            HandsFreeReplyEngine.hasFreshReplyTarget() -> {
                val (ok, sender) = HandsFreeReplyEngine.sendQuickReply(applicationContext, heardRaw)
                if (ok) {
                    updateDiag("Replied to $sender: $heardRaw")
                    speakSystemAlert("Replied to $sender: $heardRaw")
                } else {
                    speakSystemAlert("Could not send reply", "উত্তর পাঠানো যায়নি")
                }
            }
            else -> {
                speakSystemAlert("No active message to reply to", "উত্তর দেওয়ার মতো কোনো সক্রিয় মেসেজ নেই")
            }
        }
    }

    private fun startOfflineReplyDictation() {
        runCatching {
            activeSpeechRecognizer?.destroy()
            val sr = SpeechRecognizer.createSpeechRecognizer(applicationContext)
            activeSpeechRecognizer = sr

            val timeoutRunnable = Runnable {
                runCatching { sr.stopListening() }
                runCatching { sr.destroy() }
                if (activeSpeechRecognizer === sr) activeSpeechRecognizer = null
            }
            mainHandler.postDelayed(timeoutRunnable, 8500L)

            sr.setRecognitionListener(object : RecognitionListener {
                override fun onReadyForSpeech(params: Bundle?) {}
                override fun onBeginningOfSpeech() {}
                override fun onRmsChanged(rmsdB: Float) {}
                override fun onBufferReceived(buffer: ByteArray?) {}
                override fun onEndOfSpeech() {}
                override fun onPartialResults(partialResults: Bundle?) {}
                override fun onEvent(eventType: Int, params: Bundle?) {}

                override fun onError(error: Int) {
                    mainHandler.removeCallbacks(timeoutRunnable)
                    runCatching { sr.destroy() }
                    if (activeSpeechRecognizer === sr) activeSpeechRecognizer = null
                    speakSystemAlert("Voice command cancelled", "ভয়েস কমান্ড বাতিল হয়েছে")
                }

                override fun onResults(results: Bundle?) {
                    mainHandler.removeCallbacks(timeoutRunnable)
                    val heard = results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                        ?.firstOrNull()?.trim().orEmpty()
                    runCatching { sr.destroy() }
                    if (activeSpeechRecognizer === sr) activeSpeechRecognizer = null

                    if (heard.isNotEmpty()) {
                        handleOfflineVoiceCommandOrReply(heard)
                    } else {
                        speakSystemAlert("Did not catch speech", "ভয়েস পরিষ্কার বোঝা যায়নি")
                    }
                }
            })

            val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
                putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
                putExtra(RecognizerIntent.EXTRA_PREFER_OFFLINE, true)
                putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 1)
            }
            sr.startListening(intent)
        }.onFailure {
            if (HandsFreeReplyEngine.hasFreshReplyTarget()) {
                val (ok, sender) = HandsFreeReplyEngine.sendQuickReply(applicationContext, prefs.defaultQuickReply)
                if (ok) speakSystemAlert("Quick reply sent to $sender", "$sender-কে দ্রুত উত্তর পাঠানো হয়েছে")
            }
        }
    }

    private fun stopAllSpeechNow() {
        mainHandler.post {
            voiceDispatchQueue.clear()
            isDispatchingVoice = false
        }
        MasterAudioPipeline.stopAll(tts)
        ZonosNotificationEngine.stopAll()
        finishSpeechCleanup()
    }

    private fun setMediaSessionState(playing: Boolean) {
        runCatching {
            mediaSession?.let { ms ->
                val state = PlaybackState.Builder()
                    .setActions(
                        PlaybackState.ACTION_PLAY_PAUSE or
                            PlaybackState.ACTION_PLAY or
                            PlaybackState.ACTION_PAUSE or
                            PlaybackState.ACTION_STOP or
                            PlaybackState.ACTION_SKIP_TO_NEXT or
                            PlaybackState.ACTION_SKIP_TO_PREVIOUS
                    )
                    .setState(
                        if (playing) PlaybackState.STATE_PLAYING else PlaybackState.STATE_PAUSED,
                        0L,
                        1.0f
                    )
                    .build()
                ms.setPlaybackState(state)
                ms.isActive = playing || (prefs.handsFreeReplyEnabled && HandsFreeReplyEngine.hasFreshReplyTarget())
            }
        }
    }

    @Synchronized
    private fun initTtsEngine(force: Boolean = false) {
        val now = SystemClock.elapsedRealtime()
        if (!force && isTtsInitializing && (now - ttsInitStartedAtMs) < 5000L) return
        isTtsInitializing = true
        ttsInitStartedAtMs = now
        isTtsReady = NeuralTtsEngine.isAvailable(true) || NeuralTtsEngine.isAvailable(false)
        liveTtsReady = isTtsReady
        LexoraStateHub.updateTelemetry { it.copy(ttsReady = isTtsReady) }
        runCatching { tts?.shutdown() }
        tts = TextToSpeech(applicationContext, this)
    }

    private fun ensureSystemMonitorsRegistered() {
        if (monitorsRegistered) return
        monitorsRegistered = true
        monitorsArmedAtMs = SystemClock.elapsedRealtime()

        wifiConnected = hasActiveTransport(NetworkCapabilities.TRANSPORT_WIFI)
        mobileDataConnected = hasActiveTransport(NetworkCapabilities.TRANSPORT_CELLULAR)
        vpnConnected = hasActiveTransport(NetworkCapabilities.TRANSPORT_VPN, requireInternet = false)
        updateNetworkLabel()
        airplaneModeOn = Settings.Global.getInt(contentResolver, Settings.Global.AIRPLANE_MODE_ON, 0) != 0
        locationEnabled = runCatching { locationManager.isLocationEnabled }.getOrDefault(false)
        batterySaverOn = powerManager.isPowerSaveMode
        syncExternalAudioStates(announce = false)

        val filter = IntentFilter().apply {
            addAction(Intent.ACTION_SCREEN_OFF)
            addAction(Intent.ACTION_SCREEN_ON)
            addAction(Intent.ACTION_BATTERY_CHANGED)
            addAction(Intent.ACTION_POWER_CONNECTED)
            addAction(Intent.ACTION_POWER_DISCONNECTED)
            addAction(Intent.ACTION_USER_PRESENT)
            addAction(Intent.ACTION_TIME_TICK)
            addAction(AudioManager.RINGER_MODE_CHANGED_ACTION)
            addAction(Intent.ACTION_AIRPLANE_MODE_CHANGED)
            addAction(LocationManager.MODE_CHANGED_ACTION)
            addAction(PowerManager.ACTION_POWER_SAVE_MODE_CHANGED)
            addAction(ACTION_WIFI_AP_STATE_CHANGED)
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            registerReceiver(systemEventsReceiver, filter, Context.RECEIVER_NOT_EXPORTED)
        } else {
            registerReceiver(systemEventsReceiver, filter)
        }

        runCatching {
            val wifiReq = NetworkRequest.Builder()
                .addTransportType(NetworkCapabilities.TRANSPORT_WIFI)
                .addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
                .build()
            connectivityManager.registerNetworkCallback(wifiReq, wifiCallback)
        }
        runCatching {
            val dataReq = NetworkRequest.Builder()
                .addTransportType(NetworkCapabilities.TRANSPORT_CELLULAR)
                .addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
                .build()
            connectivityManager.registerNetworkCallback(dataReq, mobileDataCallback)
        }
        runCatching {
            val vpnReq = NetworkRequest.Builder()
                .addTransportType(NetworkCapabilities.TRANSPORT_VPN)
                .removeCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN)
                .build()
            connectivityManager.registerNetworkCallback(vpnReq, vpnCallback)
        }
        runCatching {
            audioManager.registerAudioDeviceCallback(audioDeviceCallback, mainHandler)
        }
        registerCallMonitor()
    }

    private fun updateNetworkLabel() {
        val label = when {
            vpnConnected && wifiConnected -> "Wi-Fi + VPN"
            vpnConnected && mobileDataConnected -> "Data + VPN"
            wifiConnected -> "Wi-Fi"
            mobileDataConnected -> "Mobile Data"
            vpnConnected -> "VPN"
            else -> "Offline"
        }
        liveNetworkLabel = label
        LexoraStateHub.updateTelemetry { it.copy(networkLabel = label) }
    }

    private fun isPastStartupGuard(): Boolean =
        (SystemClock.elapsedRealtime() - monitorsArmedAtMs) >= 2500L

    private fun hasActiveTransport(transportType: Int, requireInternet: Boolean = true): Boolean {
        return runCatching {
            @Suppress("DEPRECATION")
            connectivityManager.allNetworks.any { net ->
                val caps = connectivityManager.getNetworkCapabilities(net) ?: return@any false
                val hasTransport = caps.hasTransport(transportType)
                if (!requireInternet) hasTransport else hasTransport && caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
            }
        }.getOrDefault(false)
    }

    private fun matchesBtFilter(deviceName: String, filterCsv: String): Boolean {
        val devLower = deviceName.lowercase(Locale.ENGLISH)
        return filterCsv.split(",")
            .map { it.trim().lowercase(Locale.ENGLISH) }
            .any { key -> key.isNotEmpty() && devLower.contains(key) }
    }

    private fun syncExternalAudioStates(announce: Boolean) {
        val outputs = audioManager.getDevices(AudioManager.GET_DEVICES_OUTPUTS)
        var detectedBtName = ""
        val hasBtNow = outputs.any { dev ->
            val isBleHeadset = Build.VERSION.SDK_INT >= Build.VERSION_CODES.S &&
                dev.type == AudioDeviceInfo.TYPE_BLE_HEADSET
            val isBleSpeaker = Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
                dev.type == AudioDeviceInfo.TYPE_BLE_SPEAKER
            val isBt = dev.type == AudioDeviceInfo.TYPE_BLUETOOTH_A2DP ||
                dev.type == AudioDeviceInfo.TYPE_BLUETOOTH_SCO ||
                isBleHeadset || isBleSpeaker
            if (isBt && detectedBtName.isEmpty()) {
                val pName = dev.productName?.toString()?.trim().orEmpty()
                if (pName.isNotEmpty() && !pName.equals(Build.MODEL, ignoreCase = true)) {
                    detectedBtName = pName
                }
            }
            isBt
        }
        val hasWiredNow = outputs.any { dev ->
            dev.type == AudioDeviceInfo.TYPE_WIRED_HEADSET ||
                dev.type == AudioDeviceInfo.TYPE_WIRED_HEADPHONES ||
                dev.type == AudioDeviceInfo.TYPE_USB_HEADSET
        }

        val route = when {
            hasBtNow -> if (detectedBtName.isNotEmpty()) detectedBtName else "Bluetooth"
            hasWiredNow -> "Wired Headset"
            else -> "Speaker"
        }
        liveLastAudioRoute = route
        LexoraStateHub.updateTelemetry { it.copy(audioRoute = route) }

        val justConnectedHeadset = (!btAudioConnected && hasBtNow) || (!wiredHeadsetConnected && hasWiredNow)
        val audioRouteChanged = (hasBtNow != btAudioConnected) || (hasWiredNow != wiredHeadsetConnected)

        if (audioRouteChanged && announce && isPastStartupGuard()) {
            val looseAudio = SamsungHardwareGuard.recordAudioRouteEdge(applicationContext)
            if (looseAudio && prefs.masterSwitch) {
                triggerCategoryVibration("SECURITY")
                speakSystemAlert(
                    "Warning! Loose earphone or audio connection detected.",
                    "সতর্কতা! ইয়ারফোন বা অডিও কানেকশন লুজ হয়ে বারবার ডিসকানেক্ট হচ্ছে।"
                )
            }
        }

        if (hasBtNow != btAudioConnected) {
            btAudioConnected = hasBtNow
            if (hasBtNow && detectedBtName.isNotEmpty()) lastBtName = detectedBtName

            var autoProfileMsg = ""
            if (prefs.btAutoProfileEnabled) {
                if (hasBtNow && detectedBtName.isNotEmpty()) {
                    val targetProfile = when {
                        matchesBtFilter(detectedBtName, prefs.btRidingDeviceName) -> SmartProfile.RIDING
                        matchesBtFilter(detectedBtName, prefs.btDrivingDeviceName) -> SmartProfile.DRIVING
                        else -> null
                    }
                    if (targetProfile != null && prefs.activeProfile != targetProfile) {
                        if (prefs.btPrevProfileBeforeAuto.isEmpty()) {
                            prefs.btPrevProfileBeforeAuto = prefs.activeProfile.name
                        }
                        prefs.applyProfilePreset(targetProfile)
                        autoProfileMsg = " ${targetProfile.name.lowercase(Locale.ENGLISH)} mode active."
                        updateDiag("Auto-Switched: ${targetProfile.name} ($detectedBtName)")
                    }
                } else if (!hasBtNow && prefs.btPrevProfileBeforeAuto.isNotEmpty()) {
                    val prev = runCatching { SmartProfile.valueOf(prefs.btPrevProfileBeforeAuto) }.getOrNull()
                    prefs.btPrevProfileBeforeAuto = ""
                    if (prev != null && prefs.activeProfile != prev) {
                        prefs.applyProfilePreset(prev)
                        autoProfileMsg = " ${prev.name.lowercase(Locale.ENGLISH)} mode restored."
                        updateDiag("Restored Profile: ${prev.name}")
                    }
                }
            }

            if (announce && isPastStartupGuard() && prefs.announceNetworkChange && prefs.masterSwitch) {
                val baseMsg = if (hasBtNow) {
                    if (detectedBtName.isNotEmpty()) "Connected to $detectedBtName." else "Bluetooth audio connected."
                } else {
                    if (lastBtName.isNotEmpty()) "$lastBtName disconnected." else "Bluetooth audio disconnected."
                }
                speakSystemAlert("$baseMsg$autoProfileMsg".trim())
            }
        }

        if (hasWiredNow != wiredHeadsetConnected) {
            val wasWired = wiredHeadsetConnected
            wiredHeadsetConnected = hasWiredNow
            if (wasWired && !hasWiredNow && prefs.antiTheftHeadphoneGuardArmed) {
                prefs.antiTheftHeadphoneGuardArmed = false
                AntiTheftManager.triggerFullTheftProtocol(applicationContext, "Wired Headset Unplugged While Armed")
                return
            }
            if (announce && isPastStartupGuard() && prefs.announceNetworkChange && prefs.masterSwitch) {
                speakSystemAlert(
                    if (hasWiredNow) "Headphones connected" else "Headphones disconnected",
                    if (hasWiredNow) "হেডফোন সংযুক্ত হয়েছে" else "হেডফোন খোলা হয়েছে"
                )
            }
        }

        if (justConnectedHeadset && announce && isPastStartupGuard() && prefs.headphonePlugDigestEnabled && prefs.masterSwitch) {
            val missedCount = missedNightBuffer.size + missedScheduleBuffer.size
            if (missedCount > 0 && prefs.getActiveScheduleNow() == null) {
                val preview = (missedScheduleBuffer + missedNightBuffer).take(3).joinToString(". ")
                missedNightBuffer.clear()
                missedScheduleBuffer.clear()
                prefs.clearMissedScheduleList()
                speakSystemAlert("Headset connected. You had $missedCount missed alerts. $preview")
            }
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (prefs.masterSwitch) {
            ImmortalKeepAliveService.start(applicationContext)
        }
        return START_STICKY
    }

    override fun onListenerConnected() {
        super.onListenerConnected()
        isListenerBound = true
        activeInstance = this
        syncScheduleTransition()
        updateDiag(buildReadyDiagnostic())
        ensureSystemMonitorsRegistered()
        armDozeProofAlarms()
        HealthWatchdogWorker.schedule(applicationContext)
        LexoraQuickTileService.requestSync(applicationContext)
        if (prefs.masterSwitch) {
            ImmortalKeepAliveService.start(applicationContext)
        }
        if (!isTtsReady) {
            initTtsEngine(force = false)
        }
        refreshSensorRegistrations()
    }

    override fun onListenerDisconnected() {
        isListenerBound = false
        updateDiag("Listener Reconnecting...")
        refreshSensorRegistrations()
        super.onListenerDisconnected()
        if (prefs.masterSwitch) {
            requestRebind(ComponentName(this, LexoraListenerService::class.java))
            ImmortalKeepAliveService.scheduleReviveNow(applicationContext, 450L)
        }
    }

    override fun onTaskRemoved(rootIntent: Intent?) {
        super.onTaskRemoved(rootIntent)
        if (prefs.masterSwitch) {
            requestRebind(ComponentName(this, LexoraListenerService::class.java))
            ImmortalKeepAliveService.scheduleReviveNow(applicationContext, 450L)
        }
    }

    override fun onInit(status: Int) {
        isTtsInitializing = false
        val neuralBnReady = prefs.useInternalNeuralVoice && NeuralTtsEngine.isAvailable(true)
        val neuralEnReady = prefs.useInternalNeuralVoice && NeuralTtsEngine.isAvailable(false)

        if (status == TextToSpeech.SUCCESS) {
            isTtsReady = true
            liveTtsReady = true
            defaultSystemLocale = tts?.voice?.locale ?: Locale.getDefault()
            val sysPkg = tts?.defaultEngine ?: "System TTS"
            liveTtsEnginePkg = if (neuralBnReady || neuralEnReady) "Neural VITS + $sysPkg" else sysPkg
            val bnLocale = Locale.forLanguageTag("bn-BD")
            val sysBn = runCatching {
                tts?.isLanguageAvailable(bnLocale) ?: TextToSpeech.LANG_NOT_SUPPORTED
            }.getOrDefault(TextToSpeech.LANG_NOT_SUPPORTED) >= TextToSpeech.LANG_AVAILABLE
            liveBanglaSupported = sysBn || neuralBnReady

            if (tts?.language == null) {
                runCatching { tts?.language = defaultSystemLocale }
            }
            val diag = buildReadyDiagnostic()
            prefs.lastDiagnosticMsg = diag
            LexoraStateHub.updateTelemetry {
                it.copy(
                    ttsReady = true,
                    ttsEnginePkg = liveTtsEnginePkg,
                    banglaSupported = liveBanglaSupported,
                    diagMsg = diag
                )
            }

            val queued = synchronized(pendingLock) {
                val copy = pendingSpeech.toList()
                pendingSpeech.clear()
                copy
            }
            queued.forEach { q -> voiceDispatchQueue.addLast(q) }
            if (queued.isNotEmpty()) dispatchNextVoiceJob()
        } else if (neuralBnReady || neuralEnReady) {
            isTtsReady = true
            liveTtsReady = true
            liveTtsEnginePkg = "Lexora Neural VITS (Offline)"
            liveBanglaSupported = neuralBnReady
            val diag = buildReadyDiagnostic()
            prefs.lastDiagnosticMsg = diag
            LexoraStateHub.updateTelemetry {
                it.copy(
                    ttsReady = true,
                    ttsEnginePkg = liveTtsEnginePkg,
                    banglaSupported = liveBanglaSupported,
                    diagMsg = diag
                )
            }
            val queued = synchronized(pendingLock) {
                val copy = pendingSpeech.toList()
                pendingSpeech.clear()
                copy
            }
            queued.forEach { q -> voiceDispatchQueue.addLast(q) }
            if (queued.isNotEmpty()) dispatchNextVoiceJob()
        } else {
            isTtsReady = false
            liveTtsReady = false
            updateDiag("TTS Init Failed ($status) — Check System TTS")
            val dropped = synchronized(pendingLock) {
                val copy = pendingSpeech.toList()
                pendingSpeech.clear()
                copy
            }
            repeat(dropped.size) { releaseWakeHold() }
        }
    }

    override fun onNotificationPosted(sbn: StatusBarNotification?) {
        super.onNotificationPosted(sbn)
        if (sbn == null || !prefs.masterSwitch) return
        if (prefs.presentationFocusShield) return
        if (System.currentTimeMillis() < prefs.pausedUntilMs) return
        if (sbn.packageName == packageName || isCallOngoing() || AntiTheftManager.isSirenActive()) return

        if (prefs.autoSilentInMedia && audioManager.isMusicActive) {
            updateDiag("Muted: Active Media Mode")
            return
        }

        val notification = sbn.notification
        if ((notification.flags and Notification.FLAG_ONGOING_EVENT) != 0) return
        if ((notification.flags and Notification.FLAG_GROUP_SUMMARY) != 0) return
        if (notification.category == Notification.CATEGORY_PROGRESS) return

        val extras = notification.extras
        if (extras != null) {
            val progMax = extras.getInt(Notification.EXTRA_PROGRESS_MAX, 0)
            val progIndet = extras.getBoolean(Notification.EXTRA_PROGRESS_INDETERMINATE, false)
            if (progMax > 0 || progIndet) return
        }

        val pkg = sbn.packageName
        if (prefs.whitelistOnlyMode) {
            if (!prefs.getWhitelistedApps().contains(pkg)) return
        } else {
            if (prefs.getBlockedApps().contains(pkg)) return
        }

        if (prefs.skipSilentNotifications) {
            val ranking = Ranking()
            val got = runCatching { currentRanking?.getRanking(sbn.key, ranking) == true }.getOrDefault(false)
            if (got && ranking.importance <= NotificationManager.IMPORTANCE_LOW) return
        }

        val (title, body, convoTitle) = extractNotificationContent(notification)
        if (title.isEmpty() && body.isEmpty()) return

        val shouldCaptureReply = prefs.handsFreeReplyEnabled ||
            (prefs.autoReplyInDrivingMode &&
                (prefs.activeProfile == SmartProfile.DRIVING || prefs.activeProfile == SmartProfile.RIDING))

        if (shouldCaptureReply) {
            HandsFreeReplyEngine.captureReplyTarget(pkg, getAppLabel(pkg), title, notification)
        }

        notificationExecutor.execute {
            processNotificationInBackground(pkg, title, body, convoTitle)
        }
    }

    private fun processNotificationInBackground(
        pkg: String,
        title: String,
        body: String,
        convoTitle: String?
    ) {
        if (!prefs.masterSwitch || isCallOngoing() || AntiTheftManager.isSirenActive()) return

        if (!isTtsReady) {
            mainHandler.post { initTtsEngine(force = false) }
        }

        val contentHash = "$title|$body".hashCode()
        val now = System.currentTimeMillis()

        if (prefs.crossAppDedupeEnabled) {
            val prevGlobal = lastRecentGlobalHashTime[contentHash] ?: 0L
            if ((now - prevGlobal) < 20_000L) return
            lastRecentGlobalHashTime[contentHash] = now
        }

        val senderKey = "$pkg|${title.lowercase(Locale.ENGLISH)}"
        val escList = senderEscalationMap.getOrPut(senderKey) { mutableListOf() }
        synchronized(escList) {
            escList.removeAll { now - it > 60_000L }
            escList.add(now)
        }
        val isEscalated = synchronized(escList) { escList.size >= 3 }

        val lastTime = lastAppSpokenTime[pkg] ?: 0L
        if (lastAppHash[pkg] == contentHash && (now - lastTime) < 10_000L) return
        if (!isEscalated && (now - lastTime) < (prefs.perAppCooldownSec * 1000L)) return

        val lastSenderMs = lastSenderTime[senderKey] ?: 0L
        if (!isEscalated && prefs.senderRateLimitSec > 0 && (now - lastSenderMs) < (prefs.senderRateLimitSec * 1000L)) return
        val isRepeatSenderRecent = (now - lastSenderMs) in 1L..120_000L
        lastSenderTime[senderKey] = now

        val appName = getAppLabel(pkg)
        val activeSchedule = prefs.getActiveScheduleNow()
        val keyguard = getSystemService(Context.KEYGUARD_SERVICE) as KeyguardManager

        val rawProcessed = AdvancedTextProcessor.process(
            prefs = prefs,
            packageName = pkg,
            appName = appName,
            rawTitle = title,
            rawBody = body,
            conversationTitle = convoTitle,
            isScreenLocked = keyguard.isKeyguardLocked,
            isRepeatSenderRecent = isRepeatSenderRecent
        ) ?: return

        val processed = if (isEscalated && rawProcessed.priorityScore < 95) {
            rawProcessed.copy(
                priorityScore = 95,
                isUrgentVip = true,
                categoryTag = if (rawProcessed.categoryTag == "MESSAGE") "VIP" else rawProcessed.categoryTag
            )
        } else {
            rawProcessed
        }

        if (processed.extractedOtp.isNotEmpty()) {
            LexoraStateHub.updateTelemetry { it.copy(activeOtps = prefs.getActiveOtps()) }
        }

        val isDirectPersonalMessage = (processed.categoryTag == "MESSAGE" || processed.categoryTag == "VIP") &&
            !processed.isScamRisk &&
            (convoTitle.isNullOrBlank() || convoTitle.equals(title, ignoreCase = true))
        if (prefs.autoReplyInDrivingMode &&
            (prefs.activeProfile == SmartProfile.DRIVING || prefs.activeProfile == SmartProfile.RIDING) &&
            isDirectPersonalMessage &&
            HandsFreeReplyEngine.hasFreshReplyTarget()
        ) {
            val prevAutoMs = lastAutoReplySentMs[senderKey] ?: 0L
            if ((now - prevAutoMs) > 30 * 60_000L) {
                val (sentOk, sentTo) = HandsFreeReplyEngine.sendQuickReply(applicationContext, prefs.drivingAutoReplyMessage)
                if (sentOk) {
                    lastAutoReplySentMs[senderKey] = now
                    updateDiag("Auto-Replied ($sentTo)")
                }
            }
        }

        if (activeSchedule != null) {
            prefs.wasInScheduleMute = true
            prefs.lastActiveScheduleLabel = activeSchedule.label
            if (!(activeSchedule.allowVipBreakthrough && processed.isUrgentVip)) {
                prefs.appendOfflineLog(
                    appName = "$appName [Scheduled Mute]",
                    title = title,
                    spokenText = processed.text,
                    incrementSpokenCount = false,
                    priorityScore = processed.priorityScore,
                    categoryTag = processed.categoryTag,
                    extractedPhone = processed.extractedPhone,
                    extractedOtp = processed.extractedOtp,
                    extractedUrl = processed.extractedUrl
                )
                val missedLine = "$appName: $title"
                if (missedScheduleBuffer.size < 50) missedScheduleBuffer.add(missedLine)
                prefs.addMissedScheduleItem(missedLine)
                updateDiag("Running 24/7 • Voice Off (${activeSchedule.label} until ${LexoraPrefs.formatTime12h(activeSchedule.endHour, activeSchedule.endMinute)})")
                ImmortalKeepAliveService.refreshNotification(applicationContext)
                LexoraWidgetProvider.refreshAll(applicationContext)
                return
            }
        } else {
            mainHandler.post { syncScheduleTransition() }
        }

        if (!processed.isUrgentVip) {
            if (isQuietHoursActive() || prefs.activeProfile == SmartProfile.NIGHT) {
                if (missedNightBuffer.size < 50) missedNightBuffer.add("$appName: $title")
                updateDiag("Running 24/7 • Quiet Hours")
                return
            }
            if (prefs.respectSystemDnd && isSystemDndActive()) {
                updateDiag("Muted: Phone DND Active")
                return
            }
            if (prefs.muteWhenScreenOn && powerManager.isInteractive) {
                updateDiag("Muted: Screen On Mode")
                return
            }
            if (prefs.pocketProximityMute && liveIsInPocket && !isHeadsetOrBluetoothConnected()) {
                updateDiag("Muted: Pocket Proximity")
                return
            }
            if (prefs.headphoneOnlyMode && !isHeadsetOrBluetoothConnected()) {
                updateDiag("Muted: Waiting Headset/BT")
                return
            }
            if (prefs.speakingOnlyWhenCharging && !isPhoneCharging()) {
                updateDiag("Muted: Waiting Charger")
                return
            }
        }

        if (prefs.burstSummarizerEnabled && !processed.isUrgentVip) {
            val times = burstCounterMap.getOrPut(pkg) { mutableListOf() }
            times.removeAll { now - it > 8_000L }
            times.add(now)
            val lastBurst = burstCooldownMap[pkg] ?: 0L
            if (times.size >= 4 && (now - lastBurst) > 12_000L) {
                burstCooldownMap[pkg] = now
                val burstCount = times.size
                times.clear()
                lastAppSpokenTime[pkg] = now
                val shortLatest = body.take(70).trim()
                val burstMsg = if (shortLatest.isNotEmpty()) {
                    "$burstCount rapid alerts from $appName. Latest from $title: $shortLatest"
                } else {
                    "$burstCount rapid alerts from $appName, latest from $title"
                }
                mainHandler.post {
                    enqueueSpeech(
                        text = burstMsg,
                        isBangla = processed.isBanglaDominant,
                        categoryTag = processed.categoryTag,
                        priority = 65,
                        segments = AdvancedTextProcessor.splitByScript(burstMsg),
                        alreadyRetried = false
                    )
                }
                return
            }
        }

        lastAppSpokenTime[pkg] = now
        lastAppHash[pkg] = contentHash

        prefs.lastSpokenText = processed.text
        prefs.lastSpokenBangla = processed.isBanglaDominant
        prefs.lastSpokenCategory = processed.categoryTag

        prefs.appendOfflineLog(
            appName = appName,
            title = title,
            spokenText = processed.text,
            incrementSpokenCount = true,
            priorityScore = processed.priorityScore,
            categoryTag = processed.categoryTag,
            extractedPhone = processed.extractedPhone,
            extractedOtp = processed.extractedOtp,
            extractedUrl = processed.extractedUrl
        )
        val diag = "Spoken [${processed.categoryTag}]: $appName"
        prefs.lastDiagnosticMsg = diag
        LexoraStateHub.updateTelemetry {
            it.copy(
                diagMsg = diag,
                spokenCount = prefs.getTotalSpokenCount(),
                activeOtps = prefs.getActiveOtps()
            )
        }
        LexoraWidgetProvider.refreshAll(applicationContext)

        if (prefs.hapticAlertsEnabled || processed.isSpotlight || processed.isScamRisk) {
            triggerCategoryVibration(if (processed.isScamRisk) "SECURITY" else processed.categoryTag)
        }

        val volMult = prefs.getAppVolumeMultiplier(pkg)
        val spdMult = prefs.getAppSpeedMultiplier(pkg)
        val appWhisper = prefs.getAppWhisperOverride(pkg)
        val repeatCount = if (processed.isUrgentVip && !processed.isScamRisk) prefs.repeatUrgentCount.coerceIn(1, 3) else 1
        val finalDelay = maxOf(prefs.delayBeforeSpeakMs, prefs.screenOnGraceDelayMs)

        val checkBudgetAfter: () -> Unit = {
            if (processed.categoryTag == "FINANCE") {
                val (exceeded, todayOut) = prefs.checkDailyBudgetExceeded()
                val todayDay = Calendar.getInstance().get(Calendar.DAY_OF_YEAR)
                if (exceeded && prefs.lastBudgetAlertDay != todayDay) {
                    prefs.lastBudgetAlertDay = todayDay
                    val cap = prefs.dailySpendBudgetLimit.toInt()
                    speakSystemAlert(
                        "Budget alert: Today's spending reached ${todayOut.toInt()} Taka, exceeding your $cap Taka limit.",
                        "বাজেট সতর্কতা: আজকের খরচ ${todayOut.toInt()} টাকা, যা আপনার $cap টাকার দৈনিক সীমা ছাড়িয়েছে।"
                    )
                }
            }
        }

        if (finalDelay <= 0L) {
            mainHandler.post {
                repeat(repeatCount) {
                    enqueueSpeech(
                        text = processed.text,
                        isBangla = processed.isBanglaDominant,
                        categoryTag = processed.categoryTag,
                        priority = processed.priorityScore,
                        volumeMultiplier = volMult,
                        speedMultiplier = spdMult,
                        forceWhisper = appWhisper,
                        segments = processed.segments,
                        alreadyRetried = false
                    )
                }
                checkBudgetAfter()
            }
        } else {
            acquireWakeHold()
            mainHandler.postDelayed({
                try {
                    if (!prefs.masterSwitch || isCallOngoing()) return@postDelayed
                    if (!processed.isUrgentVip && prefs.muteWhenScreenOn && powerManager.isInteractive) return@postDelayed
                    repeat(repeatCount) {
                        enqueueSpeech(
                            text = processed.text,
                            isBangla = processed.isBanglaDominant,
                            categoryTag = processed.categoryTag,
                            priority = processed.priorityScore,
                            volumeMultiplier = volMult,
                            speedMultiplier = spdMult,
                            forceWhisper = appWhisper,
                            segments = processed.segments,
                            alreadyRetried = false
                        )
                    }
                    checkBudgetAfter()
                } finally {
                    releaseWakeHold()
                }
            }, finalDelay)
        }
    }

    private fun extractNotificationContent(notification: Notification): Triple<String, String, String?> {
        val extras = notification.extras ?: return Triple("", "", null)
        var title = extras.getCharSequence(Notification.EXTRA_TITLE)?.toString()?.trim() ?: ""
        val bigText = extras.getCharSequence(Notification.EXTRA_BIG_TEXT)?.toString()?.trim()
        val normalText = extras.getCharSequence(Notification.EXTRA_TEXT)?.toString()?.trim()
        val subText = extras.getCharSequence(Notification.EXTRA_SUB_TEXT)?.toString()?.trim()
        val textLines = extras.getCharSequenceArray(Notification.EXTRA_TEXT_LINES)
            ?.lastOrNull()?.toString()?.trim()

        var body = bigText?.takeIf { it.isNotEmpty() }
            ?: normalText?.takeIf { it.isNotEmpty() }
            ?: textLines?.takeIf { it.isNotEmpty() }
            ?: subText
            ?: ""
        val convoTitle = extras.getCharSequence(Notification.EXTRA_CONVERSATION_TITLE)?.toString()?.trim()

        @Suppress("DEPRECATION")
        val msgArray = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            extras.getParcelableArray(Notification.EXTRA_MESSAGES, Bundle::class.java)
        } else {
            extras.getParcelableArray(Notification.EXTRA_MESSAGES)?.filterIsInstance<Bundle>()?.toTypedArray()
        }

        if (!msgArray.isNullOrEmpty()) {
            val lastBundle = msgArray.lastOrNull()
            if (lastBundle != null) {
                val latestText = lastBundle.getCharSequence("text")?.toString()?.trim()
                val legacySender = lastBundle.getCharSequence("sender")?.toString()?.trim()
                val personSender = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    lastBundle.getParcelable("sender_person", Person::class.java)?.name?.toString()?.trim()
                } else {
                    @Suppress("DEPRECATION")
                    lastBundle.getParcelable<Person>("sender_person")?.name?.toString()?.trim()
                }
                val resolvedSender = personSender?.takeIf { it.isNotEmpty() } ?: legacySender

                if (!latestText.isNullOrBlank()) {
                    if (msgArray.size >= 2 && latestText.length < 48) {
                        val prevBundle = msgArray[msgArray.size - 2]
                        val prevText = prevBundle.getCharSequence("text")?.toString()?.trim()
                        val prevSender = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                            prevBundle.getParcelable("sender_person", Person::class.java)?.name?.toString()?.trim()
                        } else {
                            @Suppress("DEPRECATION")
                            prevBundle.getParcelable<Person>("sender_person")?.name?.toString()?.trim()
                        } ?: prevBundle.getCharSequence("sender")?.toString()?.trim()

                        body = if (!prevText.isNullOrBlank() && prevText.length < 55 &&
                            (prevSender.isNullOrBlank() || prevSender == resolvedSender)
                        ) {
                            "$prevText. $latestText"
                        } else {
                            latestText
                        }
                    } else {
                        body = latestText
                    }
                }
                if (!resolvedSender.isNullOrBlank() && title.isBlank()) title = resolvedSender
            }
        }
        return Triple(title, body, convoTitle)
    }

    private fun enqueueSpeech(
        text: String,
        isBangla: Boolean,
        categoryTag: String = "MESSAGE",
        priority: Int = 60,
        volumeMultiplier: Float = 1.0f,
        speedMultiplier: Float = 1.0f,
        forceWhisper: Boolean = false,
        segments: List<SpeechSegment> = emptyList(),
        alreadyRetried: Boolean = false
    ) {
        if (text.isBlank()) return

        val bnReady = liveBanglaSupported || NeuralTtsEngine.isAvailable(true)
        val useMixedSegments = prefs.autoBilingualVoice &&
            bnReady &&
            segments.size > 1 &&
            segments.any { it.isBangla } &&
            segments.any { !it.isBangla }

        val jobsToQueue = if (useMixedSegments) {
            segments.mapIndexed { idx, seg ->
                QueuedSpeech(
                    text = seg.text,
                    isBangla = seg.isBangla,
                    categoryTag = categoryTag,
                    priority = priority,
                    volumeMult = volumeMultiplier,
                    speedMult = speedMultiplier,
                    forceWhisper = forceWhisper,
                    playChime = (idx == 0),
                    alreadyRetried = alreadyRetried
                )
            }
        } else {
            listOf(
                QueuedSpeech(
                    text = text,
                    isBangla = isBangla,
                    categoryTag = categoryTag,
                    priority = priority,
                    volumeMult = volumeMultiplier,
                    speedMult = speedMultiplier,
                    forceWhisper = forceWhisper,
                    playChime = true,
                    alreadyRetried = alreadyRetried
                )
            )
        }

        val neuralCapable = prefs.useInternalNeuralVoice &&
            (NeuralTtsEngine.isAvailable(true) || NeuralTtsEngine.isAvailable(false))
        val zonosCapable = TtsLanguageRouter.useZonosVoice(applicationContext, prefs)

        if (!isTtsReady && !neuralCapable && !zonosCapable) {
            synchronized(pendingLock) {
                jobsToQueue.forEach { q ->
                    if (pendingSpeech.size < 16) {
                        acquireWakeHold()
                        pendingSpeech.add(q)
                    }
                }
            }
            if (!isTtsInitializing) {
                initTtsEngine(force = false)
            }
            return
        }

        jobsToQueue.forEach { q ->
            if (voiceDispatchQueue.size < 20) {
                acquireWakeHold()
                if (q.priority >= 95 && !isDispatchingVoice) {
                    voiceDispatchQueue.addFirst(q)
                } else {
                    voiceDispatchQueue.addLast(q)
                }
            }
        }
        if (!isDispatchingVoice) {
            dispatchNextVoiceJob()
        }
    }

    private fun dispatchNextVoiceJob() {
        if (isDispatchingVoice) return
        val q = voiceDispatchQueue.removeFirstOrNull() ?: run {
            finishSpeechCleanup()
            return
        }

        if (!prefs.masterSwitch || (isCallOngoing() && q.categoryTag != "SECURITY")) {
            releaseWakeHold()
            dispatchNextVoiceJob()
            return
        }

        isDispatchingVoice = true
        val chime = if (q.playChime && !MasterAudioPipeline.isBusy()) {
            StudioChimeEngine.resolveChimeForCategory(prefs, q.categoryTag)
        } else {
            ChimeStyle.OFF
        }

        val engine = tts
        var effectiveRate = (prefs.speechRate * q.speedMult).coerceIn(0.5f, 2.5f)
        val resolvedLang = TtsLanguageRouter.resolveLanguage(prefs, q.text, q.isBangla)
        var effectiveLocaleTag = TtsLanguageRouter.localeTagFor(resolvedLang)

        if (engine != null) {
            val targetLocale = TtsLanguageRouter.localeFor(resolvedLang)
            val targetReady = runCatching {
                engine.isLanguageAvailable(targetLocale) >= TextToSpeech.LANG_AVAILABLE
            }.getOrDefault(false)
            val chosenVoice = TtsLanguageRouter.pickSelectedVoice(engine, prefs, resolvedLang)
            if (chosenVoice != null) {
                runCatching { engine.voice = chosenVoice }
                effectiveLocaleTag = chosenVoice.locale.toLanguageTag()
            } else if (targetReady) {
                runCatching { engine.language = targetLocale }
                effectiveLocaleTag = targetLocale.toLanguageTag()
            }

            if (prefs.categorySpeedOverride) {
                effectiveRate *= when (q.categoryTag) {
                    "FINANCE", "OTP_AUTH", "SCAM_RISK" -> 0.90f
                    "PROMO", "MESSAGE" -> 1.15f
                    else -> 1.0f
                }
            }
            if (prefs.turboSpeedLongText && q.text.length > 140) {
                effectiveRate = (effectiveRate + 0.45f).coerceAtMost(2.5f)
            } else if (prefs.adaptiveSpeedLongText && q.text.length > 140) {
                effectiveRate = (effectiveRate + 0.14f).coerceAtMost(2.0f)
            }
            effectiveRate = effectiveRate.coerceIn(0.5f, 2.5f)
            runCatching {
                engine.setSpeechRate(effectiveRate)
                engine.setPitch(prefs.speechPitch)
            }
        }

        val naturalText = if (prefs.naturalPunctuationPauses) {
            q.text.replace("। ", ". ").replace(", ", ", ")
        } else {
            q.text
        }

        val onSpeechStart: () -> Unit = {
            isSpeakingNow = true
            setMediaSessionState(true)
            mainHandler.post { refreshSensorRegistrations() }
        }
        val onSpeechComplete: () -> Unit = {
            releaseWakeHold()
            mainHandler.post {
                isDispatchingVoice = false
                if (voiceDispatchQueue.isNotEmpty()) {
                    dispatchNextVoiceJob()
                } else {
                    finishSpeechCleanup()
                }
            }
        }
        val speakWithSystemTts: (ChimeStyle) -> Unit = { fallbackChime ->
            MasterAudioPipeline.speak(
                context = applicationContext,
                tts = engine,
                text = naturalText,
                prefs = prefs,
                priority = q.priority,
                volumeMultiplier = q.volumeMult,
                forceWhisper = q.forceWhisper,
                chimeStyle = fallbackChime,
                effectiveRate = effectiveRate,
                effectiveLocaleTag = effectiveLocaleTag,
                onStart = onSpeechStart,
                onComplete = onSpeechComplete,
                onEngineError = {
                    if (!q.alreadyRetried) {
                        updateDiag("Fast Recovering Voice Engine...")
                        synchronized(pendingLock) {
                            if (pendingSpeech.size < 16) {
                                acquireWakeHold()
                                pendingSpeech.add(q.copy(alreadyRetried = true, playChime = false))
                            }
                        }
                        mainHandler.post { initTtsEngine(force = true) }
                    } else {
                        updateDiag("Voice Engine Error — Check System TTS")
                    }
                }
            )
        }

        if (TtsLanguageRouter.useZonosVoice(applicationContext, prefs)) {
            if (chime != ChimeStyle.OFF) {
                runCatching { StudioChimeEngine.playChime(chime, prefs) }
            }
            ZonosNotificationEngine.speak(
                context = applicationContext,
                text = q.text,
                prefs = prefs,
                priority = q.priority,
                speedScale = effectiveRate,
                interrupt = q.priority >= 95,
                onStart = onSpeechStart,
                onComplete = onSpeechComplete,
                onFallbackToSystemTts = { reason ->
                    updateDiag("ZONOS Fallback (${reason.name}) — System TTS")
                    // Avoid double chime on fallback if already played above.
                    speakWithSystemTts(ChimeStyle.OFF)
                }
            )
            return
        }

        speakWithSystemTts(chime)
    }

    fun speakSystemAlert(enMessage: String, bnMessage: String? = null) {
        if (!prefs.masterSwitch || isCallOngoing() || AntiTheftManager.isSirenActive()) return
        if (prefs.getActiveScheduleNow() != null || isQuietHoursActive()) return
        if (prefs.respectSystemDnd && isSystemDndActive()) return

        val bnReady = liveBanglaSupported || NeuralTtsEngine.isAvailable(true)
        val useBangla = prefs.appLanguage == "bn" && bnReady && !bnMessage.isNullOrBlank()
        val finalMsg = if (useBangla) bnMessage!! else enMessage
        mainHandler.post {
            enqueueSpeech(finalMsg, isBangla = useBangla, categoryTag = "SYSTEM", priority = 75, alreadyRetried = false)
        }
    }

    private fun updateDiag(msg: String) {
        prefs.lastDiagnosticMsg = msg
        LexoraStateHub.updateTelemetry { it.copy(diagMsg = msg) }
    }

    private fun triggerCategoryVibration(categoryTag: String) {
        runCatching {
            val timings = when (categoryTag) {
                "VIP", "SPOTLIGHT" -> longArrayOf(0, 70, 50, 70, 50, 110)
                "FINANCE" -> longArrayOf(0, 120, 60, 120)
                "SECURITY", "SCAM_RISK" -> longArrayOf(0, 200, 80, 200, 80, 200)
                else -> longArrayOf(0, 60)
            }
            val vib = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                (getSystemService(Context.VIBRATOR_MANAGER_SERVICE) as VibratorManager).defaultVibrator
            } else {
                @Suppress("DEPRECATION")
                getSystemService(Context.VIBRATOR_SERVICE) as Vibrator
            }
            vib.vibrate(VibrationEffect.createWaveform(timings, -1))
        }
    }

    private fun syncScheduleTransition() {
        val activeSchedule = prefs.getActiveScheduleNow()
        if (activeSchedule != null) {
            if (!prefs.wasInScheduleMute || prefs.lastActiveScheduleLabel != activeSchedule.label) {
                prefs.wasInScheduleMute = true
                prefs.lastActiveScheduleLabel = activeSchedule.label
                updateDiag("Running 24/7 • Voice Off (${activeSchedule.label} until ${LexoraPrefs.formatTime12h(activeSchedule.endHour, activeSchedule.endMinute)})")
                ImmortalKeepAliveService.refreshNotification(applicationContext)
                LexoraWidgetProvider.refreshAll(applicationContext)
            }
        } else if (prefs.wasInScheduleMute) {
            val endedLabel = prefs.lastActiveScheduleLabel.ifBlank { "Scheduled mute" }
            prefs.wasInScheduleMute = false
            prefs.lastActiveScheduleLabel = ""
            updateDiag(buildReadyDiagnostic())
            ImmortalKeepAliveService.refreshNotification(applicationContext)
            LexoraWidgetProvider.refreshAll(applicationContext)

            val missedCount = missedScheduleBuffer.size
            missedScheduleBuffer.clear()
            prefs.clearMissedScheduleList()
            if (prefs.masterSwitch && prefs.announceMissedAfterSchedule && missedCount > 0 && !isQuietHoursActive()) {
                enqueueSpeech(
                    "$endedLabel ended. You had $missedCount notifications while voice was scheduled off.",
                    isBangla = false,
                    categoryTag = "SYSTEM",
                    priority = 70
                )
            }
        }
    }

    private fun checkPomodoroTick() {
        if (!prefs.pomodoroActive) return
        val now = System.currentTimeMillis()
        val endMs = prefs.pomodoroEndMs
        if (endMs <= 0L) return

        val totalMs = (if (prefs.pomodoroIsBreak) prefs.pomodoroBreakMins else prefs.pomodoroFocusMins) * 60_000L
        val remaining = endMs - now
        if (!prefs.pomodoroIsBreak && !prefs.pomodoroHalfwayAnnounced && remaining in 1L..(totalMs / 2L)) {
            prefs.pomodoroHalfwayAnnounced = true
            speakSystemAlert("Focus session is halfway complete.", "ফোকাস সেশনের অর্ধেক সময় শেষ হয়েছে।")
        }

        if (now >= endMs) {
            if (!prefs.pomodoroIsBreak) {
                prefs.pomodoroCompletedCount += 1
                AutomationEngine.startPomodoro(
                    prefs = prefs,
                    focusMins = prefs.pomodoroFocusMins,
                    breakMins = prefs.pomodoroBreakMins,
                    isBreak = true,
                    context = applicationContext
                )
                StudioChimeEngine.playChime(ChimeStyle.LUXURY_BELL, prefs)
                enqueueSpeech(
                    "Focus session complete. Starting ${prefs.pomodoroBreakMins} minute break.",
                    isBangla = false,
                    categoryTag = "MEETING",
                    priority = 88
                )
            } else {
                AutomationEngine.stopPomodoro(prefs, applicationContext)
                StudioChimeEngine.playChime(ChimeStyle.HYPER_CHIME, prefs)
                enqueueSpeech(
                    "Break time over. Ready for next focus session.",
                    isBangla = false,
                    categoryTag = "MEETING",
                    priority = 88
                )
            }
            ImmortalKeepAliveService.refreshNotification(applicationContext)
        }
    }

    private fun handleExactReminderFire(label: String) {
        if (!prefs.masterSwitch) return
        val cal = Calendar.getInstance()
        val key = "${cal.get(Calendar.DAY_OF_YEAR)}_${cal.get(Calendar.HOUR_OF_DAY)}:${cal.get(Calendar.MINUTE)}"
        if (key != lastReminderMinuteKey) {
            lastReminderMinuteKey = key
            enqueueSpeech("Reminder: $label", isBangla = false, categoryTag = "MEETING", priority = 90)
        }
        AutomationEngine.scheduleNextSpokenReminder(applicationContext, prefs)
    }

    private fun checkCustomSpokenReminders() {
        if (!prefs.masterSwitch) return
        val cal = Calendar.getInstance()
        val hr = cal.get(Calendar.HOUR_OF_DAY)
        val min = cal.get(Calendar.MINUTE)
        val key = "${cal.get(Calendar.DAY_OF_YEAR)}_$hr:$min"
        if (key == lastReminderMinuteKey) return

        val matches = prefs.getSpokenReminders().filter { it.enabled && it.hour == hr && it.minute == min }
        if (matches.isNotEmpty()) {
            lastReminderMinuteKey = key
            matches.forEach { rem ->
                enqueueSpeech("Reminder: ${rem.label}", isBangla = false, categoryTag = "MEETING", priority = 90)
            }
            AutomationEngine.scheduleNextSpokenReminder(applicationContext, prefs)
        }
    }

    private fun buildReadyDiagnostic(): String {
        val activeSchedule = prefs.getActiveScheduleNow()
        return if (activeSchedule != null) {
            "Running 24/7 • Voice Off (${activeSchedule.label} until ${LexoraPrefs.formatTime12h(activeSchedule.endHour, activeSchedule.endMinute)})"
        } else if (isTtsReady) {
            "OS-Apex Ready • Zonos3 / System TTS + Gapless Oboe"
        } else {
            "Listener Connected • Warming Voice Engine"
        }
    }

    private fun isCallOngoing(): Boolean {
        val mode = audioManager.mode
        if (mode == AudioManager.MODE_IN_CALL || mode == AudioManager.MODE_IN_COMMUNICATION) return true
        if (isCallActive && ContextCompat.checkSelfPermission(this, Manifest.permission.READ_PHONE_STATE) == PackageManager.PERMISSION_GRANTED) {
            @Suppress("DEPRECATION")
            val state = runCatching { telephonyManager.callState }.getOrDefault(TelephonyManager.CALL_STATE_IDLE)
            if (state == TelephonyManager.CALL_STATE_IDLE) {
                isCallActive = false
            }
        }
        return isCallActive
    }

    private fun handleBatteryChanged(intent: Intent) {
        val level = intent.getIntExtra(BatteryManager.EXTRA_LEVEL, -1)
        val scale = intent.getIntExtra(BatteryManager.EXTRA_SCALE, 100)
        val pct = (level * 100) / scale.coerceAtLeast(1)
        val status = intent.getIntExtra(BatteryManager.EXTRA_STATUS, -1)
        val isCharging = status == BatteryManager.BATTERY_STATUS_CHARGING || status == BatteryManager.BATTERY_STATUS_FULL
        val tempC = intent.getIntExtra(BatteryManager.EXTRA_TEMPERATURE, 0) / 10

        liveBatteryPct = pct
        liveBatteryTempC = tempC
        liveIsCharging = isCharging
        LexoraStateHub.updateTelemetry {
            it.copy(batteryPct = pct, batteryTempC = tempC, isCharging = isCharging)
        }

        SamsungHardwareGuard.samplePowerTelemetry(applicationContext, intent)

        val now = System.currentTimeMillis()
        if (now - lastThermalSnapMs > 15 * 60_000L) {
            lastThermalSnapMs = now
            prefs.recordThermalSnapshot(tempC, pct)
        }

        if (!isCharging && pct <= 5) {
            AntiTheftManager.sendLowBatteryLastGasp(applicationContext, pct)
        }

        if (!prefs.masterSwitch || !prefs.announceBatteryAlerts) return

        val throttleAlert = SamsungHardwareGuard.checkThermalChargingThrottle(applicationContext, tempC, pct, isCharging)
        if (throttleAlert != null) {
            speakSystemAlert(throttleAlert.first, throttleAlert.second)
        }

        if (!isCharging && pct <= prefs.batteryLowAlertPct && !announcedLowPct) {
            announcedLowPct = true
            speakSystemAlert("Battery low, $pct percent remaining", "ব্যাটারি লো, আর $pct শতাংশ চার্জ বাকি আছে")
        } else if (pct > prefs.batteryLowAlertPct + 3) announcedLowPct = false

        if (prefs.battery80HealthAlert && isCharging && pct in 80..82 && !announced80Pct) {
            announced80Pct = true
            speakSystemAlert(
                "Battery reached 80 percent optimal health charge. You may unplug.",
                "ব্যাটারি ৮০ শতাংশ হেলথ লিমিটে পৌঁছেছে। এখন চার্জার খুলতে পারেন।"
            )
        } else if (pct < 76) announced80Pct = false

        if (isCharging && pct >= prefs.batteryFullAlertPct && !announcedFullPct) {
            announcedFullPct = true
            speakSystemAlert("Battery charged to $pct percent", "ব্যাটারি $pct শতাংশ পূর্ণ চার্জ হয়েছে")
        } else if (pct < prefs.batteryFullAlertPct - 5) announcedFullPct = false

        if (tempC >= prefs.batteryOverheatTempC && !announcedOverheat) {
            announcedOverheat = true
            speakSystemAlert(
                "Warning, phone temperature is high, $tempC degrees",
                "সতর্কতা, ফোনের তাপমাত্রা অনেক বেশি, $tempC ডিগ্রি সেলসিয়াস"
            )
        } else if (tempC < prefs.batteryOverheatTempC - 3) announcedOverheat = false

        if (tempC <= prefs.batteryColdAlertC && !announcedCold) {
            announcedCold = true
            speakSystemAlert("Battery temperature is very cold, $tempC degrees")
        } else if (tempC > prefs.batteryColdAlertC + 3) announcedCold = false
    }

    private fun registerCallMonitor() {
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.READ_PHONE_STATE) != PackageManager.PERMISSION_GRANTED) return
        runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                val cb = object : TelephonyCallback(), TelephonyCallback.CallStateListener {
                    override fun onCallStateChanged(state: Int) = handleCallState(state, null)
                }
                telephonyCallback = cb
                telephonyManager.registerTelephonyCallback(mainExecutor, cb)
            } else {
                @Suppress("DEPRECATION")
                val listener = object : PhoneStateListener() {
                    @Deprecated("Deprecated in Java")
                    override fun onCallStateChanged(state: Int, phoneNumber: String?) = handleCallState(state, phoneNumber)
                }
                legacyPhoneListener = listener
                @Suppress("DEPRECATION")
                telephonyManager.listen(listener, PhoneStateListener.LISTEN_CALL_STATE)
            }
        }
    }

    private fun handleCallState(state: Int, incomingNumber: String?) {
        when (state) {
            TelephonyManager.CALL_STATE_RINGING -> {
                isCallActive = false
                wasRinging = true
                val caller = resolveContactName(incomingNumber) ?: "Unknown caller"
                lastCallerName = caller
                if (prefs.announceCallerName && prefs.masterSwitch) {
                    speakSystemAlert("Incoming call from $caller", "$caller কল করছেন")
                }
            }
            TelephonyManager.CALL_STATE_OFFHOOK -> {
                isCallActive = true
                wasRinging = false
                stopAllSpeechNow()
            }
            TelephonyManager.CALL_STATE_IDLE -> {
                isCallActive = false
                if (wasRinging && prefs.announceMissedCall && prefs.masterSwitch) {
                    val missedFrom = lastCallerName ?: "someone"
                    speakSystemAlert("Missed call from $missedFrom", "$missedFrom-এর একটি মিসড কল আছে")
                }
                wasRinging = false
            }
        }
    }

    private fun resolveContactName(number: String?): String? {
        if (number.isNullOrBlank()) return null
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.READ_CONTACTS) != PackageManager.PERMISSION_GRANTED) return number
        val uri = Uri.withAppendedPath(ContactsContract.PhoneLookup.CONTENT_FILTER_URI, Uri.encode(number))
        return runCatching {
            contentResolver.query(uri, arrayOf(ContactsContract.PhoneLookup.DISPLAY_NAME), null, null, null)?.use { c ->
                if (c.moveToFirst()) c.getString(0) else number
            }
        }.getOrDefault(number)
    }

    private fun refreshSensorRegistrations() {
        val needAccel = prefs.antiTheftMotionGuardArmed ||
            sensorLabListeners > 0 ||
            (isSpeakingNow && (prefs.shakeToStop || prefs.faceDownMute))
        val needProx = prefs.pocketProximityMute || sensorLabListeners > 0

        sensorManager.unregisterListener(this)
        if (needAccel) {
            sensorManager.getDefaultSensor(Sensor.TYPE_ACCELEROMETER)?.let {
                sensorManager.registerListener(this, it, SensorManager.SENSOR_DELAY_UI)
            }
        }
        if (needProx) {
            sensorManager.getDefaultSensor(Sensor.TYPE_PROXIMITY)?.let {
                sensorManager.registerListener(this, it, SensorManager.SENSOR_DELAY_NORMAL)
            }
        }
    }

    override fun onSensorChanged(event: SensorEvent?) {
        if (event == null) return
        if (event.sensor.type == Sensor.TYPE_PROXIMITY) {
            val maxRange = event.sensor.maximumRange
            val inPocket = event.values[0] < minOf(maxRange, 4.0f)
            if (inPocket != liveIsInPocket) {
                liveIsInPocket = inPocket
                LexoraStateHub.updateTelemetry { it.copy(isInPocket = inPocket) }
            }
            return
        }
        if (event.sensor.type != Sensor.TYPE_ACCELEROMETER) return
        val x = event.values[0]
        val y = event.values[1]
        val z = event.values[2]
        val gForce = sqrt(x * x + y * y + z * z) - SensorManager.GRAVITY_EARTH

        liveLastGForce = gForce
        val faceDown = z < -8.5f
        liveIsFaceDown = faceDown
        if (gForce > prefs.shakeSensitivity) {
            liveShakeDetectedAtMs = System.currentTimeMillis()
        }
        if (sensorLabListeners > 0) {
            LexoraStateHub.updateTelemetry {
                it.copy(lastGForce = gForce, isFaceDown = faceDown, shakeDetectedAtMs = liveShakeDetectedAtMs)
            }
        }

        if (prefs.antiTheftMotionGuardArmed) {
            val elapsedSinceArmed = System.currentTimeMillis() - prefs.motionGuardArmedAtMs
            if (elapsedSinceArmed >= 5_000L && gForce > 8.5f) {
                prefs.antiTheftMotionGuardArmed = false
                AntiTheftManager.triggerFullTheftProtocol(applicationContext, "Phone Moved While Motion Guard Armed")
                return
            }
        }

        if (isSpeakingNow && prefs.faceDownMute && faceDown) {
            stopAllSpeechNow()
            return
        }

        val now = System.currentTimeMillis()
        if (isSpeakingNow && prefs.shakeToStop && gForce > prefs.shakeSensitivity && (now - lastShakeTime) > 800L) {
            lastShakeTime = now
            stopAllSpeechNow()
        }
    }

    override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) {}

    private fun finishSpeechCleanup() {
        if (!MasterAudioPipeline.isBusy() && voiceDispatchQueue.isEmpty()) {
            isSpeakingNow = false
            setMediaSessionState(false)
            mainHandler.post { refreshSensorRegistrations() }
            tryReleaseIdleWakeLock()
        }
    }

    private fun isHeadsetOrBluetoothConnected(): Boolean {
        return btAudioConnected || wiredHeadsetConnected || audioManager.getDevices(AudioManager.GET_DEVICES_OUTPUTS).any {
            val isBle = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) it.type == AudioDeviceInfo.TYPE_BLE_HEADSET else false
            it.type == AudioDeviceInfo.TYPE_WIRED_HEADSET || it.type == AudioDeviceInfo.TYPE_WIRED_HEADPHONES ||
                it.type == AudioDeviceInfo.TYPE_BLUETOOTH_A2DP || it.type == AudioDeviceInfo.TYPE_BLUETOOTH_SCO ||
                it.type == AudioDeviceInfo.TYPE_USB_HEADSET || isBle
        }
    }

    private fun isPhoneCharging(): Boolean {
        val bm = getSystemService(Context.BATTERY_SERVICE) as BatteryManager
        return bm.isCharging
    }

    private fun isQuietHoursActive(): Boolean {
        if (!prefs.quietHoursEnabled) return false
        val hr = Calendar.getInstance().get(Calendar.HOUR_OF_DAY)
        val s = prefs.quietStartHour
        val e = prefs.quietEndHour
        return if (s <= e) hr in s until e else (hr >= s || hr < e)
    }

    private fun isSystemDndActive(): Boolean {
        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        return nm.currentInterruptionFilter != NotificationManager.INTERRUPTION_FILTER_ALL
    }

    private fun isWithinClockWindow(hr: Int): Boolean {
        val s = prefs.hourlyChimeStartHour
        val e = prefs.hourlyChimeEndHour
        return if (s <= e) hr in s..e else (hr >= s || hr <= e)
    }

    private fun checkHourlyTimeChime() {
        if (!prefs.masterSwitch) return
        val cal = Calendar.getInstance()
        val hr24 = cal.get(Calendar.HOUR_OF_DAY)
        val min = cal.get(Calendar.MINUTE)
        if (!isWithinClockWindow(hr24)) return

        val clockKey = "${cal.get(Calendar.DAY_OF_YEAR)}_$hr24:$min"
        if (clockKey == lastClockChimeKey) return

        val hr = cal.get(Calendar.HOUR).let { if (it == 0) 12 else it }
        val amPm = if (cal.get(Calendar.AM_PM) == Calendar.AM) "AM" else "PM"

        if (prefs.hourlyTimeChime && min == 0) {
            lastClockChimeKey = clockKey
            val wellness = if (prefs.wellnessReminderEnabled) " Take a sip of water and stretch." else ""
            speakSystemAlert("It is $hr o'clock $amPm.$wellness")
        } else if (prefs.halfHourlyChime && min == 30) {
            lastClockChimeKey = clockKey
            speakSystemAlert("It is $hr 30 $amPm.")
        }
    }

    private fun deliverMorningBriefingIfReady() {
        if (!prefs.masterSwitch || isQuietHoursActive() || prefs.getActiveScheduleNow() != null) return
        val missedCount = missedNightBuffer.size
        if (missedCount > 0) missedNightBuffer.clear()

        val cal = Calendar.getInstance()
        val today = cal.get(Calendar.DAY_OF_YEAR)
        val hr = cal.get(Calendar.HOUR_OF_DAY)

        if (prefs.dailyBriefingEnabled && prefs.lastBriefingDay != today && hr in 5..11) {
            prefs.lastBriefingDay = today
            val bm = getSystemService(Context.BATTERY_SERVICE) as BatteryManager
            val pct = bm.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY)
            val timeStr = SimpleDateFormat("h:mm a", Locale.getDefault()).format(Date())
            val missedText = if (missedCount > 0) "You have $missedCount missed notifications." else "No missed notifications."
            val (inAmt, outAmt) = prefs.getTodayFinanceSummary()
            val finText = if (inAmt > 0 || outAmt > 0) " Finance today: received ${inAmt.toInt()} Taka, spent ${outAmt.toInt()} Taka." else ""
            speakSystemAlert("Good morning. Time is $timeStr, battery is $pct percent. $missedText$finText")
        } else if (missedCount > 0) {
            speakSystemAlert("You had $missedCount missed notifications during quiet hours")
        }
    }

    private fun checkEveningWrapUpBriefing() {
        if (!prefs.masterSwitch || !prefs.eveningBriefingEnabled) return
        val cal = Calendar.getInstance()
        val today = cal.get(Calendar.DAY_OF_YEAR)
        val hr = cal.get(Calendar.HOUR_OF_DAY)
        val min = cal.get(Calendar.MINUTE)
        if (hr == 21 && min == 0 && prefs.lastEveningBriefingDay != today) {
            prefs.lastEveningBriefingDay = today
            val spoken = prefs.getTotalSpokenCount()
            val (inAmt, outAmt) = prefs.getTodayFinanceSummary()
            val focusCount = prefs.pomodoroCompletedCount
            speakSystemAlert(
                "Evening summary. Total alerts spoken: $spoken. Today's finance received ${inAmt.toInt()} Taka and spent ${outAmt.toInt()} Taka. Completed focus sessions: $focusCount."
            )
        }
    }

    private fun handleRingerModeChange() {
        if (!prefs.masterSwitch) return
        if (prefs.announceRingerChange) {
            val modeText = when (audioManager.ringerMode) {
                AudioManager.RINGER_MODE_SILENT -> "Phone set to silent"
                AudioManager.RINGER_MODE_VIBRATE -> "Phone set to vibrate"
                else -> "Phone ringer normal"
            }
            if (audioManager.ringerMode != AudioManager.RINGER_MODE_SILENT) speakSystemAlert(modeText)
        }
        if (audioManager.ringerMode == AudioManager.RINGER_MODE_SILENT &&
            prefs.activeProfile != SmartProfile.NIGHT &&
            !prefs.useAlarmChannelInSilent
        ) {
            stopAllSpeechNow()
        }
    }

    private fun getAppLabel(pkg: String): String = runCatching {
        packageManager.getApplicationLabel(packageManager.getApplicationInfo(pkg, 0)).toString()
    }.getOrDefault("App")

    private fun acquireWakeHold() {
        synchronized(wakeLockSync) {
            wakeHoldCount.incrementAndGet()
            if (wakeLock == null) {
                wakeLock = powerManager.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "Lexora::SingularityWake").apply {
                    setReferenceCounted(false)
                }
            }
            runCatching { wakeLock?.acquire(45_000L) }
        }
    }

    private fun releaseWakeHold() {
        synchronized(wakeLockSync) {
            wakeHoldCount.decrementAndGet().coerceAtLeast(0)
            tryReleaseIdleWakeLock()
        }
    }

    private fun tryReleaseIdleWakeLock() {
        synchronized(wakeLockSync) {
            if (wakeHoldCount.get() <= 0 && !MasterAudioPipeline.isBusy()) {
                wakeHoldCount.set(0)
                if (wakeLock?.isHeld == true) {
                    runCatching { wakeLock?.release() }
                }
            }
        }
    }

    override fun onDestroy() {
        isListenerBound = false
        if (activeInstance === this) activeInstance = null
        mainHandler.removeCallbacks(mediaTapCommitRunnable)
        pendingChargerInfoRunnable?.let { mainHandler.removeCallbacks(it) }
        runCatching { activeSpeechRecognizer?.destroy() }
        activeSpeechRecognizer = null
        if (monitorsRegistered) {
            runCatching { unregisterReceiver(systemEventsReceiver) }
            runCatching { connectivityManager.unregisterNetworkCallback(wifiCallback) }
            runCatching { connectivityManager.unregisterNetworkCallback(mobileDataCallback) }
            runCatching { connectivityManager.unregisterNetworkCallback(vpnCallback) }
            runCatching { audioManager.unregisterAudioDeviceCallback(audioDeviceCallback) }
            monitorsRegistered = false
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            (telephonyCallback as? TelephonyCallback)?.let { cb ->
                runCatching { telephonyManager.unregisterTelephonyCallback(cb) }
            }
        } else {
            @Suppress("DEPRECATION")
            legacyPhoneListener?.let { l ->
                runCatching { telephonyManager.listen(l, PhoneStateListener.LISTEN_NONE) }
            }
        }
        sensorManager.unregisterListener(this)
        runCatching { mediaSession?.release() }
        runCatching { notificationExecutor.shutdownNow() }
        ZonosNotificationEngine.unregisterSettingsObserver(applicationContext)
        ZonosNotificationEngine.stopAndRelease()
        MasterAudioPipeline.stopAll(tts)
        runCatching { tts?.shutdown() }
        wakeHoldCount.set(0)
        tryReleaseIdleWakeLock()
        if (prefs.masterSwitch) {
            ImmortalKeepAliveService.scheduleReviveNow(applicationContext, 600L)
        }
        super.onDestroy()
    }
}
