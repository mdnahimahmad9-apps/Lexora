package com.lexora.app.widget

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.service.notification.NotificationListenerService
import androidx.compose.runtime.Composable
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.glance.GlanceId
import androidx.glance.GlanceModifier
import androidx.glance.GlanceTheme
import androidx.glance.action.ActionParameters
import androidx.glance.action.actionStartActivity
import androidx.glance.action.clickable
import androidx.glance.appwidget.GlanceAppWidget
import androidx.glance.appwidget.GlanceAppWidgetReceiver
import androidx.glance.appwidget.action.ActionCallback
import androidx.glance.appwidget.action.actionRunCallback
import androidx.glance.appwidget.cornerRadius
import androidx.glance.appwidget.provideContent
import androidx.glance.appwidget.updateAll
import androidx.glance.background
import androidx.glance.layout.Alignment
import androidx.glance.layout.Box
import androidx.glance.layout.Column
import androidx.glance.layout.Row
import androidx.glance.layout.Spacer
import androidx.glance.layout.fillMaxSize
import androidx.glance.layout.padding
import androidx.glance.layout.width
import androidx.glance.text.FontWeight
import androidx.glance.text.Text
import androidx.glance.text.TextStyle
import com.lexora.app.MainActivity
import com.lexora.app.data.LexoraPrefs
import com.lexora.app.engine.LexoraStateHub
import com.lexora.app.engine.MasterAudioPipeline
import com.lexora.app.service.LexoraListenerService
import com.lexora.app.service.HealthWatchdogWorker
import com.lexora.app.service.ImmortalKeepAliveService
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

class LexoraGlanceWidget : GlanceAppWidget() {

    override suspend fun provideGlance(context: Context, id: GlanceId) {
        val prefs = LexoraPrefs(context)
        val isOn = prefs.masterSwitch
        val count = prefs.getTotalSpokenCount()
        val activeSched = prefs.getActiveScheduleNow()
        val isSnoozed = prefs.pausedUntilMs > System.currentTimeMillis()
        val stealth = prefs.stealthDisguiseMode
        val hidePrivateTotals = prefs.biometricLockEnabled || stealth

        val titleText = if (stealth) "System Audio" else "Lexora • Prism"
        val bn = prefs.appLanguage == "bn"
        val statusText = when {
            !isOn -> if (bn) "স্ট্যান্ডবাই • $count" else "Standby • $count"
            isSnoozed -> if (bn) "৩০ মি. স্নুজড • $count" else "Snoozed 30m • $count"
            activeSched != null -> if (bn) "মিউট (${activeSched.label})" else "Muted (${activeSched.label})"
            hidePrivateTotals -> if (bn) "সচল • সুরক্ষিত ($count)" else "OS Active • Shielded ($count)"
            else -> {
                val (inAmt, outAmt) = prefs.getTodayFinanceSummary()
                if (inAmt > 0.0 || outAmt > 0.0) {
                    if (bn) "সচল • +৳${inAmt.toInt()} / -৳${outAmt.toInt()}" else "OS Active • +৳${inAmt.toInt()} / -৳${outAmt.toInt()}"
                } else {
                    if (bn) "সচল • $count" else "OS Active • $count"
                }
            }
        }

        provideContent {
            GlanceTheme {
                GlanceWidgetContent(
                    titleText = titleText,
                    isOn = isOn,
                    isSnoozed = isSnoozed,
                    statusText = statusText
                )
            }
        }
    }

    @Composable
    private fun GlanceWidgetContent(
        titleText: String,
        isOn: Boolean,
        isSnoozed: Boolean,
        statusText: String
    ) {
        Row(
            modifier = GlanceModifier
                .fillMaxSize()
                .cornerRadius(22.dp)
                .background(GlanceTheme.colors.surface)
                .clickable(actionStartActivity<MainActivity>())
                .padding(horizontal = 12.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(modifier = GlanceModifier.defaultWeight()) {
                Text(
                    text = titleText,
                    style = TextStyle(
                        color = GlanceTheme.colors.onSurface,
                        fontSize = 13.sp,
                        fontWeight = FontWeight.Bold
                    ),
                    maxLines = 1
                )
                Text(
                    text = statusText,
                    style = TextStyle(
                        color = GlanceTheme.colors.onSurfaceVariant,
                        fontSize = 11.sp
                    ),
                    maxLines = 1
                )
            }

            Spacer(GlanceModifier.width(6.dp))

            WidgetActionPill(
                label = "↺",
                modifier = GlanceModifier.clickable(actionRunCallback<ReplayActionCallback>())
            )

            Spacer(GlanceModifier.width(6.dp))

            WidgetActionPill(
                label = if (isSnoozed) "LIVE" else "30m",
                modifier = GlanceModifier.clickable(actionRunCallback<Mute30ActionCallback>())
            )

            Spacer(GlanceModifier.width(6.dp))

            Box(
                modifier = GlanceModifier
                    .cornerRadius(12.dp)
                    .background(if (isOn) GlanceTheme.colors.primary else GlanceTheme.colors.surfaceVariant)
                    .clickable(actionRunCallback<ToggleMasterActionCallback>())
                    .padding(horizontal = 12.dp, vertical = 7.dp),
                contentAlignment = Alignment.Center
            ) {
                Text(
                    text = if (isOn) "ON" else "OFF",
                    style = TextStyle(
                        color = if (isOn) GlanceTheme.colors.onPrimary else GlanceTheme.colors.onSurfaceVariant,
                        fontSize = 11.sp,
                        fontWeight = FontWeight.Bold
                    )
                )
            }
        }
    }

    @Composable
    private fun WidgetActionPill(label: String, modifier: GlanceModifier) {
        Box(
            modifier = modifier
                .cornerRadius(12.dp)
                .background(GlanceTheme.colors.secondaryContainer)
                .padding(horizontal = 10.dp, vertical = 7.dp),
            contentAlignment = Alignment.Center
        ) {
            Text(
                text = label,
                style = TextStyle(
                    color = GlanceTheme.colors.onSecondaryContainer,
                    fontSize = 11.sp,
                    fontWeight = FontWeight.Bold
                )
            )
        }
    }

    companion object {
        private val widgetScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

        fun refreshAsync(context: Context) {
            val appCtx = context.applicationContext
            widgetScope.launch {
                runCatching { LexoraGlanceWidget().updateAll(appCtx) }
            }
        }
    }
}

class ToggleMasterActionCallback : ActionCallback {
    override suspend fun onAction(context: Context, glanceId: GlanceId, parameters: ActionParameters) {
        val prefs = LexoraPrefs(context)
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
            LexoraStateHub.updateTelemetry { it.copy(diagMsg = "OS-Apex Ready • Gapless 0ms Core") }
        } else {
            MasterAudioPipeline.stopAll(null)
            runCatching { context.stopService(Intent(context, ImmortalKeepAliveService::class.java)) }
            LexoraStateHub.updateTelemetry { it.copy(diagMsg = "Standby") }
        }
        LexoraWidgetProvider.refreshAll(context)
        LexoraGlanceWidget().updateAll(context)
    }
}

class Mute30ActionCallback : ActionCallback {
    override suspend fun onAction(context: Context, glanceId: GlanceId, parameters: ActionParameters) {
        val prefs = LexoraPrefs(context)
        val isSnoozed = prefs.pausedUntilMs > System.currentTimeMillis()
        prefs.pausedUntilMs = if (isSnoozed) 0L else System.currentTimeMillis() + 30 * 60_000L
        LexoraStateHub.updateTelemetry {
            it.copy(diagMsg = if (!isSnoozed) "Snoozed 30m" else "OS-Apex Ready • Gapless 0ms Core")
        }
        ImmortalKeepAliveService.refreshNotification(context)
        LexoraWidgetProvider.refreshAll(context)
        LexoraGlanceWidget().updateAll(context)
    }
}

class ReplayActionCallback : ActionCallback {
    override suspend fun onAction(context: Context, glanceId: GlanceId, parameters: ActionParameters) {
        LexoraListenerService.replayLastSpoken(context)
    }
}

class LexoraGlanceWidgetReceiver : GlanceAppWidgetReceiver() {
    override val glanceAppWidget: GlanceAppWidget = LexoraGlanceWidget()
}
