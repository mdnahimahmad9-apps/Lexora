package com.lexora.app.service

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.media.AudioAttributes
import android.media.AudioManager
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.PowerManager
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import androidx.core.app.NotificationCompat
import com.lexora.app.MainActivity
import com.lexora.app.R
import com.lexora.app.calendar.SpokenSegment
import com.lexora.app.data.LexoraPrefs
import com.lexora.app.voice.TextNormalizer
import com.lexora.app.voice.TtsLanguageRouter
import com.lexora.app.voice.zonos.ZonosNotificationEngine
import java.util.Locale

/**
 * Self-contained background voice announcer for Islamic reminders.
 * Works with the screen off and the app closed: uses the app's unified voice
 * system (ZONOS3-Mini when ready, otherwise the phone's System TTS voice).
 */
class IslamicVoiceService : Service(), TextToSpeech.OnInitListener {

    companion object {
        private const val CHANNEL_ID = "lexora_islamic_voice"
        private const val NOTIF_ID = 947
        private const val EXTRA_TEXTS = "islamic_texts"
        private const val EXTRA_LANGS = "islamic_langs"

        fun speakNow(context: Context, segments: List<SpokenSegment>) {
            if (segments.isEmpty()) return
            val appCtx = context.applicationContext
            val texts = ArrayList<String>(segments.size)
            val langs = ArrayList<String>(segments.size)
            segments.forEach {
                texts.add(it.text)
                langs.add(it.lang)
            }
            val intent = Intent(appCtx, IslamicVoiceService::class.java).apply {
                putStringArrayListExtra(EXTRA_TEXTS, texts)
                putStringArrayListExtra(EXTRA_LANGS, langs)
            }
            runCatching { appCtx.startForegroundService(intent) }
        }
    }

    private val handler = Handler(Looper.getMainLooper())
    private lateinit var prefs: LexoraPrefs
    private var tts: TextToSpeech? = null
    private var ttsReady = false
    private var wakeLock: PowerManager.WakeLock? = null
    private var segments: List<SpokenSegment> = emptyList()
    private var index = 0
    private var activeUtteranceId: String = ""
    private var started = false
    private var foregroundStarted = false

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        prefs = LexoraPrefs(applicationContext)
        runCatching {
            val pm = getSystemService(Context.POWER_SERVICE) as PowerManager
            wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "Lexora:IslamicVoice").apply {
                setReferenceCounted(false)
                acquire(4 * 60 * 1000L)
            }
        }
        runCatching { tts = TextToSpeech(applicationContext, this) }
    }

    override fun onInit(status: Int) {
        ttsReady = status == TextToSpeech.SUCCESS
        if (!ttsReady && !TtsLanguageRouter.useZonosVoice(applicationContext, prefs)) {
            finishAndStop()
            return
        }
        val engine = tts
        if (ttsReady && engine != null) {
            engine.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
                override fun onStart(id: String?) {}
                override fun onDone(id: String?) {
                    if (id != null && id == activeUtteranceId) {
                        handler.post { onSegmentDone() }
                    }
                }
                @Deprecated("Deprecated in Java")
                override fun onError(id: String?) {
                    if (id != null && id == activeUtteranceId) {
                        handler.post { onSegmentDone() }
                    }
                }
                override fun onError(id: String?, errorCode: Int) {
                    if (id != null && id == activeUtteranceId) {
                        handler.post { onSegmentDone() }
                    }
                }
                override fun onStop(id: String?, interrupted: Boolean) {
                    if (id != null && id == activeUtteranceId) {
                        handler.post { finishAndStop() }
                    }
                }
            })
        }
        if (started && segments.isNotEmpty()) {
            handler.postDelayed({ speakCurrent() }, 150L)
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        startForegroundCompat()
        val texts = intent?.getStringArrayListExtra(EXTRA_TEXTS).orEmpty()
        val langs = intent?.getStringArrayListExtra(EXTRA_LANGS).orEmpty()
        val incoming = texts.mapIndexed { i, t -> SpokenSegment(t, langs.getOrNull(i) ?: "auto") }
        if (incoming.isEmpty()) {
            finishAndStop()
            return START_NOT_STICKY
        }
        handler.removeCallbacksAndMessages(null)
        runCatching { tts?.stop() }
        runCatching { ZonosNotificationEngine.flushQueue() }
        activeUtteranceId = ""
        segments = incoming
        index = 0
        started = true
        val canUseZonos = TtsLanguageRouter.useZonosVoice(applicationContext, prefs)
        if (canUseZonos || ttsReady) {
            handler.postDelayed({ speakCurrent() }, 250L)
        } else {
            // Safety: if TTS never initializes, do not stay in foreground forever.
            handler.postDelayed({
                if (!ttsReady && !TtsLanguageRouter.useZonosVoice(applicationContext, prefs)) {
                    finishAndStop()
                }
            }, 12_000L)
        }
        return START_NOT_STICKY
    }

    private fun startForegroundCompat() {
        if (foregroundStarted) return
        foregroundStarted = true
        runCatching {
            val nm = getSystemService(NotificationManager::class.java)
            if (nm.getNotificationChannel(CHANNEL_ID) == null) {
                nm.createNotificationChannel(
                    NotificationChannel(
                        CHANNEL_ID,
                        "Lexora Islamic Voice Reminders",
                        NotificationManager.IMPORTANCE_LOW
                    ).apply {
                        setShowBadge(false)
                        enableLights(false)
                        enableVibration(false)
                        setSound(null, null)
                    }
                )
            }
            val openPi = PendingIntent.getActivity(
                this,
                947,
                Intent(this, MainActivity::class.java).apply {
                    addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP)
                },
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
            val notif = NotificationCompat.Builder(this, CHANNEL_ID)
                .setSmallIcon(R.drawable.ic_lexora_tile)
                .setContentTitle("Lexora ইসলামিক রিমাইন্ডার")
                .setContentText("সেহরি, ইফতার ও নামাজের ভয়েস রিমাইন্ডার")
                .setContentIntent(openPi)
                .setPriority(NotificationCompat.PRIORITY_LOW)
                .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)
                .setSilent(true)
                .setOngoing(true)
                .build()
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                startForeground(NOTIF_ID, notif, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
            } else {
                startForeground(NOTIF_ID, notif)
            }
        }
    }

    private fun speakCurrent() {
        if (index >= segments.size) {
            finishAndStop()
            return
        }
        if (!started || segments.isEmpty()) return
        val seg = segments[index]
        val prepared = TextNormalizer.shieldArabic(TextNormalizer.clean(seg.text)).ifBlank { seg.text }
        val segIndex = index

        if (TtsLanguageRouter.useZonosVoice(applicationContext, prefs)) {
            ZonosNotificationEngine.speak(
                context = applicationContext,
                text = prepared,
                prefs = prefs,
                priority = 95,
                interrupt = segIndex == 0,
                onComplete = {
                    if (started && index == segIndex) {
                        handler.post { onSegmentDone() }
                    }
                },
                onFallbackToSystemTts = {
                    handler.post {
                        if (started && index == segIndex) {
                            speakSegmentWithSystemTts(seg)
                        }
                    }
                }
            )
            return
        }
        speakSegmentWithSystemTts(seg)
    }

    private fun speakSegmentWithSystemTts(seg: SpokenSegment) {
        val engine = tts
        if (engine == null || !ttsReady) {
            handler.postDelayed({ onSegmentDone() }, 200L)
            return
        }
        applyLanguageAndVoice(engine, seg.lang)
        val alarmLinked = prefs.linkVolumeToAlarm || prefs.useAlarmChannelInSilent
        val stream = if (alarmLinked) AudioManager.STREAM_ALARM else AudioManager.STREAM_MUSIC
        val usage = if (alarmLinked) AudioAttributes.USAGE_ALARM else AudioAttributes.USAGE_MEDIA
        runCatching {
            engine.setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(usage)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                    .build()
            )
        }
        activeUtteranceId = "isl_${System.nanoTime()}_$index"
        val params = Bundle().apply {
            putInt(TextToSpeech.Engine.KEY_PARAM_STREAM, stream)
            putFloat(TextToSpeech.Engine.KEY_PARAM_VOLUME, 0.95f)
            putString(TextToSpeech.Engine.KEY_PARAM_UTTERANCE_ID, activeUtteranceId)
        }
        val res = runCatching {
            engine.speak(seg.text, TextToSpeech.QUEUE_FLUSH, params, activeUtteranceId)
        }.getOrDefault(TextToSpeech.ERROR)
        if (res == TextToSpeech.ERROR) {
            handler.postDelayed({ onSegmentDone() }, 200L)
        }
    }

    private fun onSegmentDone() {
        if (!started) return
        index++
        speakCurrent()
    }

    private fun applyLanguageAndVoice(engine: TextToSpeech, langRaw: String) {
        val lang = when (langRaw) {
            "ar" -> "ar"
            "bn" -> "bn"
            "en" -> "en"
            else -> {
                val sample = segments.getOrNull(index)?.text.orEmpty()
                when {
                    sample.any { it in '\u0600'..'\u06FF' } -> "ar"
                    sample.any { it in '\u0980'..'\u09FF' } -> "bn"
                    else -> if (prefs.appLanguage == "bn") "bn" else "en"
                }
            }
        }
        val desired = when (lang) {
            "ar" -> Locale.forLanguageTag("ar-SA")
            "bn" -> Locale.forLanguageTag("bn-BD")
            else -> Locale.US
        }
        // Always follow the phone's System TTS default voice; only switch locale
        // when the active voice cannot speak the segment's language.
        val currentVoiceLang = runCatching { engine.voice?.locale?.language }.getOrNull()
        if (currentVoiceLang == null || !currentVoiceLang.equals(desired.language, ignoreCase = true)) {
            runCatching {
                val avail = engine.isLanguageAvailable(desired)
                if (avail >= TextToSpeech.LANG_AVAILABLE) {
                    engine.language = desired
                }
            }
        }
        runCatching {
            engine.setSpeechRate(prefs.speechRate.coerceIn(0.5f, 2.0f))
            engine.setPitch(prefs.speechPitch.coerceIn(0.6f, 1.6f))
        }
    }

    private fun finishAndStop() {
        started = false
        activeUtteranceId = ""
        handler.removeCallbacksAndMessages(null)
        runCatching { tts?.stop() }
        handler.postDelayed({ stopSelf() }, 250L)
    }

    override fun onDestroy() {
        handler.removeCallbacksAndMessages(null)
        runCatching { wakeLock?.let { if (it.isHeld) it.release() } }
        wakeLock = null
        runCatching { tts?.stop() }
        runCatching { tts?.shutdown() }
        tts = null
        super.onDestroy()
    }
}
