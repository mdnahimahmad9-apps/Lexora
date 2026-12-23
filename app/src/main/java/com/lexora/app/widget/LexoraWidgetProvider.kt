package com.lexora.app.widget

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.service.notification.NotificationListenerService
import android.widget.RemoteViews
import com.lexora.app.MainActivity
import com.lexora.app.R
import com.lexora.app.data.LexoraPrefs
import com.lexora.app.engine.LexoraStateHub
import com.lexora.app.engine.MasterAudioPipeline
import com.lexora.app.service.LexoraListenerService
import com.lexora.app.service.HealthWatchdogWorker
import com.lexora.app.service.ImmortalKeepAliveService

class LexoraWidgetProvider : AppWidgetProvider() {

    override fun onUpdate(context: Context, appWidgetManager: AppWidgetManager, appWidgetIds: IntArray) {
        for (id in appWidgetIds) {
            updateWidget(context, appWidgetManager, id)
        }
    }

    override fun onReceive(context: Context, intent: Intent) {
        super.onReceive(context, intent)
        val prefs = LexoraPrefs(context)
        when (intent.action) {
            ACTION_TOGGLE_MASTER -> {
                prefs.masterSwitch = !prefs.masterSwitch
                prefs.pausedUntilMs = 0L
                if (prefs.masterSwitch) {
                    runCatching {
                        NotificationListenerService.requestRebind(
                            ComponentName(context, LexoraListenerService::class.java)
                        )
                    }
                    ImmortalKeepAliveService.start(context)
                    HealthWatchdogWorker.schedule(context)
                    LexoraStateHub.updateTelemetry { it.copy(diagMsg = "Prism Core Ready • 0ms Wake") }
                } else {
                    MasterAudioPipeline.stopAll(null)
                    runCatching { context.stopService(Intent(context, ImmortalKeepAliveService::class.java)) }
                    LexoraStateHub.updateTelemetry { it.copy(diagMsg = "Standby") }
                }
                refreshAll(context)
            }
            ACTION_MUTE_30M -> {
                val isSnoozed = prefs.pausedUntilMs > System.currentTimeMillis()
                prefs.pausedUntilMs = if (isSnoozed) 0L else System.currentTimeMillis() + 30 * 60_000L
                LexoraStateHub.updateTelemetry {
                    it.copy(diagMsg = if (!isSnoozed) "Snoozed 30m" else "Prism Core Ready • 0ms Wake")
                }
                ImmortalKeepAliveService.refreshNotification(context)
                refreshAll(context)
            }
            ACTION_REPLAY_LAST -> {
                LexoraListenerService.replayLastSpoken(context)
            }
        }
    }

    companion object {
        private const val ACTION_TOGGLE_MASTER = "com.lexora.app.ACTION_TOGGLE_MASTER"
        private const val ACTION_MUTE_30M = "com.lexora.app.ACTION_MUTE_30M"
        private const val ACTION_REPLAY_LAST = "com.lexora.app.ACTION_REPLAY_LAST"

        fun refreshAll(context: Context) {
            LexoraGlanceWidget.refreshAsync(context)
            val mgr = AppWidgetManager.getInstance(context)
            val ids = mgr.getAppWidgetIds(ComponentName(context, LexoraWidgetProvider::class.java))
            if (ids.isEmpty()) return
            for (id in ids) {
                updateWidget(context, mgr, id)
            }
        }

        private fun updateWidget(context: Context, mgr: AppWidgetManager, widgetId: Int) {
            val prefs = LexoraPrefs(context)
            val isOn = prefs.masterSwitch
            val count = prefs.getTotalSpokenCount()
            val activeSched = prefs.getActiveScheduleNow()
            val isSnoozed = prefs.pausedUntilMs > System.currentTimeMillis()

            val views = RemoteViews(context.packageName, R.layout.widget_lexora)
            val bn = prefs.appLanguage == "bn"
            val statusStr = when {
                !isOn -> if (bn) "স্ট্যান্ডবাই • পঠিত: $count" else "Standby • Spoken: $count"
                isSnoozed -> if (bn) "৩০ মি. স্নুজড • পঠিত: $count" else "Snoozed 30m • Spoken: $count"
                activeSched != null -> if (bn) "২৪/৭ • ভয়েস বন্ধ (${activeSched.label})" else "24/7 • Voice Off (${activeSched.label})"
                else -> if (bn) "সচল • পঠিত: $count" else "OS Active • Spoken: $count"
            }
            views.setTextViewText(R.id.widget_status, statusStr)
            views.setTextViewText(R.id.widget_mute_btn, if (isSnoozed) "LIVE" else "30m")
            views.setTextViewText(R.id.widget_toggle_btn, if (isOn) "ON" else "OFF")
            views.setTextColor(
                R.id.widget_toggle_btn,
                when {
                    !isOn -> Color.parseColor("#94A3B8")
                    activeSched != null -> Color.parseColor("#FBBF24")
                    else -> Color.parseColor("#38BDF8")
                }
            )

            val openPi = PendingIntent.getActivity(
                context,
                10,
                Intent(context, MainActivity::class.java),
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
            views.setOnClickPendingIntent(R.id.widget_root, openPi)

            val togglePi = PendingIntent.getBroadcast(
                context,
                11,
                Intent(context, LexoraWidgetProvider::class.java).apply { action = ACTION_TOGGLE_MASTER },
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
            views.setOnClickPendingIntent(R.id.widget_toggle_btn, togglePi)

            val mutePi = PendingIntent.getBroadcast(
                context,
                12,
                Intent(context, LexoraWidgetProvider::class.java).apply { action = ACTION_MUTE_30M },
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
            views.setOnClickPendingIntent(R.id.widget_mute_btn, mutePi)

            val replayPi = PendingIntent.getBroadcast(
                context,
                13,
                Intent(context, LexoraWidgetProvider::class.java).apply { action = ACTION_REPLAY_LAST },
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
            views.setOnClickPendingIntent(R.id.widget_replay_btn, replayPi)

            mgr.updateAppWidget(widgetId, views)
        }
    }
}
