package com.lexora.app.service

import android.app.AlarmManager
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.SystemClock
import android.provider.Settings
import android.service.notification.NotificationListenerService
import android.text.TextUtils
import androidx.core.app.NotificationCompat
import com.lexora.app.MainActivity
import com.lexora.app.R
import com.lexora.app.data.LexoraPrefs
import com.lexora.app.engine.LexoraStateHub
import com.lexora.app.engine.AutomationEngine
import com.lexora.app.engine.MasterAudioPipeline
import com.lexora.app.receiver.ImmortalReviveReceiver
import com.lexora.app.widget.LexoraWidgetProvider

class ImmortalKeepAliveService : Service() {

    private val handler = Handler(Looper.getMainLooper())
    private var lastPostedSignature: String = ""

    private val periodicCheck = object : Runnable {
        override fun run() {
            val prefs = LexoraPrefs(applicationContext)
            if (prefs.masterSwitch) {
                ensureListenerBound(applicationContext)
                checkAndWarnNotifAccess(applicationContext)
                if (prefs.immortalAnchorEnabled) {
                    startAnchorNotification(prefs, onlyIfChanged = true)
                }
                handler.postDelayed(this, 180_000L)
            }
        }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val prefs = LexoraPrefs(applicationContext)
        when (intent?.action) {
            ACTION_SHADE_REPLAY -> {
                LexoraListenerService.replayLastSpoken(applicationContext)
                return START_STICKY
            }
            ACTION_SHADE_MUTE30 -> {
                val isSnoozed = prefs.pausedUntilMs > System.currentTimeMillis()
                prefs.pausedUntilMs = if (isSnoozed) 0L else System.currentTimeMillis() + 30 * 60_000L
                val statusMsg = if (!isSnoozed) "Snoozed 30m" else "Prism Core Ready • 0ms Wake"
                prefs.lastDiagnosticMsg = statusMsg
                LexoraStateHub.updateTelemetry { it.copy(diagMsg = statusMsg) }
                LexoraWidgetProvider.refreshAll(applicationContext)
                LexoraQuickTileService.requestSync(applicationContext)
                if (prefs.immortalAnchorEnabled) startAnchorNotification(prefs, onlyIfChanged = false)
                return START_STICKY
            }
            ACTION_SHADE_STOP -> {
                MasterAudioPipeline.stopAll(null)
                return START_STICKY
            }
        }

        if (!prefs.masterSwitch) {
            stopSelf()
            return START_NOT_STICKY
        }

        if (prefs.immortalAnchorEnabled) {
            startAnchorNotification(prefs, onlyIfChanged = false)
        }

        ensureListenerBound(applicationContext)
        checkAndWarnNotifAccess(applicationContext)
        scheduleHeartbeat(applicationContext, 5 * 60 * 1000L)
        LexoraQuickTileService.requestSync(applicationContext)
        handler.removeCallbacks(periodicCheck)
        handler.postDelayed(periodicCheck, 180_000L)
        return START_STICKY
    }

    private fun startAnchorNotification(prefs: LexoraPrefs, onlyIfChanged: Boolean) {
        val activeSchedule = prefs.getActiveScheduleNow()
        val isSnoozed = prefs.pausedUntilMs > System.currentTimeMillis()
        val pomoLive = prefs.pomodoroActive && prefs.pomodoroEndMs > System.currentTimeMillis()
        val bn = prefs.appLanguage == "bn"
        val statusText = when {
            isSnoozed -> if (bn) "স্নুজড • চালু করতে রিজিউমে চাপুন" else "Snoozed • Tap Resume to Re-enable"
            prefs.presentationFocusShield -> if (bn) "প্রেজেন্টেশন ফোকাস শিল্ড সচল" else "Presentation Focus Shield Active"
            activeSchedule != null ->
                if (bn) "২৪/৭ সচল • ভয়েস বন্ধ (${activeSchedule.label}, ${LexoraPrefs.formatTime12h(activeSchedule.endHour, activeSchedule.endMinute)} পর্যন্ত)"
                else "Running 24/7 • Voice Off (${activeSchedule.label} until ${LexoraPrefs.formatTime12h(activeSchedule.endHour, activeSchedule.endMinute)})"
            pomoLive && prefs.pomodoroIsBreak -> if (bn) "ব্রেক টাইমার সচল • লাইভ কাউন্টডাউন" else "Break Timer Active • Live Countdown"
            pomoLive -> if (bn) "ডিপ ফোকাস সচল • লাইভ কাউন্টডাউন" else "Deep Focus Active • Live Countdown"
            else -> if (bn) "২৪/৭ প্রিজম কোর শিল্ড সচল" else "24/7 Prism Core Shield Active"
        }
        val signature = "$isSnoozed|$pomoLive|${prefs.pomodoroEndMs}|$statusText"
        if (onlyIfChanged && signature == lastPostedSignature) return
        lastPostedSignature = signature

        runCatching {
            val nm = getSystemService(NotificationManager::class.java)
            if (nm.getNotificationChannel(CHANNEL_ID) == null) {
                nm.createNotificationChannel(
                    NotificationChannel(
                        CHANNEL_ID,
                        "Lexora 24/7 Guard",
                        NotificationManager.IMPORTANCE_LOW
                    ).apply {
                        setShowBadge(false)
                        enableLights(false)
                        enableVibration(false)
                        setSound(null, null)
                    }
                )
            }
            if (nm.getNotificationChannel(POMO_LIVE_CHANNEL_ID) == null) {
                nm.createNotificationChannel(
                    NotificationChannel(
                        POMO_LIVE_CHANNEL_ID,
                        "Lexora Flow Live Updates",
                        NotificationManager.IMPORTANCE_DEFAULT
                    ).apply {
                        setShowBadge(false)
                        enableLights(false)
                        enableVibration(false)
                        setSound(null, null)
                    }
                )
            }

            val openIntent = Intent(this, MainActivity::class.java).apply {
                addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP)
            }
            val openPi = PendingIntent.getActivity(
                this,
                901,
                openIntent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )

            val replayPi = PendingIntent.getService(
                this,
                911,
                Intent(this, ImmortalKeepAliveService::class.java).apply { action = ACTION_SHADE_REPLAY },
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
            val mutePi = PendingIntent.getService(
                this,
                912,
                Intent(this, ImmortalKeepAliveService::class.java).apply { action = ACTION_SHADE_MUTE30 },
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
            val stopPi = PendingIntent.getService(
                this,
                913,
                Intent(this, ImmortalKeepAliveService::class.java).apply { action = ACTION_SHADE_STOP },
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )

            val channelId = if (pomoLive) POMO_LIVE_CHANNEL_ID else CHANNEL_ID
            val builder = NotificationCompat.Builder(this, channelId)
                .setSmallIcon(R.drawable.ic_lexora_tile)
                .setContentTitle(if (pomoLive) "Lexora Flow" else "Lexora • Prism")
                .setContentText(statusText)
                .setStyle(NotificationCompat.BigTextStyle().bigText(statusText))
                .setContentIntent(openPi)
                .addAction(0, if (bn) "রিপ্লে" else "Replay", replayPi)
                .addAction(0, if (isSnoozed) (if (bn) "রিজিউম" else "Resume") else (if (bn) "৩০ মি. মিউট" else "Mute 30m"), mutePi)
                .addAction(0, if (bn) "স্টপ" else "Stop", stopPi)
                .setPriority(if (pomoLive) NotificationCompat.PRIORITY_DEFAULT else NotificationCompat.PRIORITY_LOW)
                .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)
                .setOngoing(true)
                .setColorized(false)
                .setSilent(true)

            if (pomoLive) {
                val remMs = (prefs.pomodoroEndMs - System.currentTimeMillis()).coerceAtLeast(0L)
                val chipLabel = if (prefs.pomodoroIsBreak) {
                    "BRK ${AutomationEngine.formatRemainingMs(remMs)}"
                } else {
                    AutomationEngine.formatRemainingMs(remMs)
                }
                builder
                    .setWhen(prefs.pomodoroEndMs)
                    .setShowWhen(true)
                    .setUsesChronometer(true)
                    .setChronometerCountDown(true)
                    .setRequestPromotedOngoing(true)
                    .setShortCriticalText(chipLabel)
            }

            val notification = builder.build()

            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                runCatching {
                    startForeground(
                        NOTIF_ID,
                        notification,
                        ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE or
                            ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK
                    )
                }.onFailure {
                    startForeground(
                        NOTIF_ID,
                        notification,
                        ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE
                    )
                }
            } else {
                startForeground(NOTIF_ID, notification)
            }
        }
    }

    private fun checkAndWarnNotifAccess(context: Context) {
        if (hasNotifAccess(context)) {
            runCatching {
                getSystemService(NotificationManager::class.java).cancel(WARN_NOTIF_ID)
            }
            return
        }
        runCatching {
            val nm = getSystemService(NotificationManager::class.java)
            val bn = LexoraPrefs(context).appLanguage == "bn"
            if (nm.getNotificationChannel(WARN_CHANNEL_ID) == null) {
                nm.createNotificationChannel(
                    NotificationChannel(
                        WARN_CHANNEL_ID,
                        "Lexora Access Watchdog",
                        NotificationManager.IMPORTANCE_HIGH
                    )
                )
            }
            val fixPi = PendingIntent.getActivity(
                context,
                920,
                Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS),
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
            val warnNotif = NotificationCompat.Builder(context, WARN_CHANNEL_ID)
                .setSmallIcon(R.drawable.ic_lexora_tile)
                .setContentTitle(if (bn) "Lexora: নোটিফিকেশন অ্যাক্সেস বন্ধ" else "Lexora: Notification Access Disabled")
                .setContentText(if (bn) "২৪/৭ ভয়েস চালু করতে এখানে ট্যাপ করুন।" else "Tap here to re-enable 24/7 voice reading.")
                .setContentIntent(fixPi)
                .setAutoCancel(true)
                .build()
            nm.notify(WARN_NOTIF_ID, warnNotif)
        }
    }

    override fun onTaskRemoved(rootIntent: Intent?) {
        val prefs = LexoraPrefs(applicationContext)
        if (prefs.masterSwitch) {
            scheduleReviveNow(applicationContext, 450L)
        }
        super.onTaskRemoved(rootIntent)
    }

    override fun onDestroy() {
        handler.removeCallbacks(periodicCheck)
        val prefs = LexoraPrefs(applicationContext)
        if (prefs.masterSwitch) {
            scheduleReviveNow(applicationContext, 550L)
        }
        super.onDestroy()
    }

    companion object {
        const val CHANNEL_ID = "lexora_immortal_guard"
        private const val POMO_LIVE_CHANNEL_ID = "lexora_pomo_live"
        private const val WARN_CHANNEL_ID = "lexora_watchdog_alert"
        private const val NOTIF_ID = 902
        private const val WARN_NOTIF_ID = 903
        private const val REQ_REVIVE = 4401
        private const val REQ_HEARTBEAT = 4402

        const val ACTION_SHADE_REPLAY = "com.lexora.app.ACTION_SHADE_REPLAY"
        const val ACTION_SHADE_MUTE30 = "com.lexora.app.ACTION_SHADE_MUTE30"
        const val ACTION_SHADE_STOP = "com.lexora.app.ACTION_SHADE_STOP"

        @Volatile private var lastToggleRebindMs = 0L

        fun start(context: Context) {
            val prefs = LexoraPrefs(context)
            if (!prefs.masterSwitch) return
            val intent = Intent(context, ImmortalKeepAliveService::class.java)
            runCatching {
                if (prefs.immortalAnchorEnabled) {
                    context.startForegroundService(intent)
                } else {
                    context.startService(intent)
                }
            }
        }

        fun refreshNotification(context: Context) {
            val prefs = LexoraPrefs(context)
            if (prefs.masterSwitch && prefs.immortalAnchorEnabled) {
                start(context)
            }
            LexoraQuickTileService.requestSync(context)
        }

        fun ensureListenerBound(context: Context) {
            val prefs = LexoraPrefs(context)
            if (!prefs.masterSwitch) return
            if (!hasNotifAccess(context)) return

            val cn = ComponentName(context, LexoraListenerService::class.java)
            if (!LexoraListenerService.isListenerBound) {
                runCatching { NotificationListenerService.requestRebind(cn) }
                val now = SystemClock.elapsedRealtime()
                if (now - lastToggleRebindMs > 30_000L) {
                    lastToggleRebindMs = now
                    runCatching {
                        val pm = context.packageManager
                        pm.setComponentEnabledSetting(
                            cn,
                            PackageManager.COMPONENT_ENABLED_STATE_DISABLED,
                            PackageManager.DONT_KILL_APP
                        )
                        pm.setComponentEnabledSetting(
                            cn,
                            PackageManager.COMPONENT_ENABLED_STATE_ENABLED,
                            PackageManager.DONT_KILL_APP
                        )
                    }
                }
            }
        }

        private fun hasNotifAccess(context: Context): Boolean {
            val flat = Settings.Secure.getString(
                context.contentResolver,
                "enabled_notification_listeners"
            ) ?: return false
            val cn = ComponentName(context, LexoraListenerService::class.java).flattenToString()
            return flat.split(":").any { TextUtils.equals(it, cn) }
        }

        fun scheduleReviveNow(context: Context, delayMs: Long) {
            scheduleAlarm(context, REQ_REVIVE, delayMs)
        }

        fun scheduleHeartbeat(context: Context, intervalMs: Long) {
            scheduleAlarm(context, REQ_HEARTBEAT, intervalMs)
        }

        private fun scheduleAlarm(context: Context, reqCode: Int, delayMs: Long) {
            runCatching {
                val am = context.getSystemService(Context.ALARM_SERVICE) as AlarmManager
                val intent = Intent(context, ImmortalReviveReceiver::class.java)
                val pi = PendingIntent.getBroadcast(
                    context,
                    reqCode,
                    intent,
                    PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
                )
                val triggerAt = SystemClock.elapsedRealtime() + delayMs
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && !am.canScheduleExactAlarms()) {
                    am.setAndAllowWhileIdle(AlarmManager.ELAPSED_REALTIME_WAKEUP, triggerAt, pi)
                } else {
                    am.setExactAndAllowWhileIdle(AlarmManager.ELAPSED_REALTIME_WAKEUP, triggerAt, pi)
                }
            }
        }
    }
}
