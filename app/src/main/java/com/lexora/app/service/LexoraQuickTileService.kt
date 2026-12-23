package com.lexora.app.service

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.service.notification.NotificationListenerService
import android.service.quicksettings.Tile
import android.service.quicksettings.TileService
import com.lexora.app.data.LexoraPrefs
import com.lexora.app.engine.LexoraStateHub
import com.lexora.app.engine.MasterAudioPipeline
import com.lexora.app.widget.LexoraWidgetProvider

class LexoraQuickTileService : TileService() {

    override fun onStartListening() {
        super.onStartListening()
        updateTile()
    }

    override fun onClick() {
        super.onClick()
        val prefs = LexoraPrefs(this)
        prefs.masterSwitch = !prefs.masterSwitch
        if (prefs.masterSwitch) {
            runCatching {
                NotificationListenerService.requestRebind(
                    ComponentName(this, LexoraListenerService::class.java)
                )
            }
            ImmortalKeepAliveService.start(this)
            HealthWatchdogWorker.schedule(this)
            LexoraStateHub.updateTelemetry { it.copy(diagMsg = "Prism Core Ready • 0ms Wake") }
        } else {
            MasterAudioPipeline.stopAll(null)
            runCatching { stopService(Intent(this, ImmortalKeepAliveService::class.java)) }
            LexoraStateHub.updateTelemetry { it.copy(diagMsg = "Standby") }
        }
        LexoraWidgetProvider.refreshAll(this)
        updateTile()
    }

    private fun updateTile() {
        val prefs = LexoraPrefs(this)
        val activeSched = prefs.getActiveScheduleNow()
        val isSnoozed = prefs.pausedUntilMs > System.currentTimeMillis()
        val bn = prefs.appLanguage == "bn"
        qsTile?.apply {
            state = if (prefs.masterSwitch) Tile.STATE_ACTIVE else Tile.STATE_INACTIVE
            label = if (prefs.masterSwitch) "Lexora ON" else "Lexora OFF"
            subtitle = when {
                !prefs.masterSwitch -> if (bn) "স্ট্যান্ডবাই" else "Standby"
                isSnoozed -> if (bn) "স্নুজড" else "Snoozed"
                activeSched != null -> if (bn) "ভয়েস বন্ধ (${activeSched.label})" else "Voice Off (${activeSched.label})"
                prefs.pomodoroActive -> if (bn) "ফোকাস চলছে" else "Focus Running"
                else -> if (bn) "২৪/৭ সচল" else "OS 24/7 Active"
            }
            updateTile()
        }
    }

    companion object {
        fun requestSync(context: Context) {
            runCatching {
                val appCtx = context.applicationContext
                requestListeningState(appCtx, ComponentName(appCtx, LexoraQuickTileService::class.java))
            }
        }
    }
}
