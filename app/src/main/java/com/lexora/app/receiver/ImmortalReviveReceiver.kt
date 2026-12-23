package com.lexora.app.receiver

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import com.lexora.app.data.LexoraPrefs
import com.lexora.app.engine.AutomationEngine
import com.lexora.app.service.LexoraListenerService
import com.lexora.app.service.HealthWatchdogWorker
import com.lexora.app.service.ImmortalKeepAliveService

class ImmortalReviveReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        when (intent.action) {
            AutomationEngine.ACTION_SCREEN_OFF_TEST -> {
                LexoraListenerService.triggerScreenOffDiagnosticTest(context)
                return
            }
            AutomationEngine.ACTION_SNOOZE_REMINDER -> {
                val msg = intent.getStringExtra(AutomationEngine.EXTRA_REMINDER_TEXT) ?: return
                LexoraListenerService.triggerSnoozeOrReminderSpeech(context, msg)
                return
            }
            AutomationEngine.ACTION_POMODORO_FIRE -> {
                LexoraListenerService.triggerPomodoroAlarmFire(context)
                return
            }
            AutomationEngine.ACTION_REMINDER_FIRE -> {
                val label = intent.getStringExtra(AutomationEngine.EXTRA_REMINDER_TEXT) ?: "Daily Reminder"
                LexoraListenerService.triggerReminderAlarmFire(context, label)
                return
            }
            AutomationEngine.ACTION_CLOCK_CHIME_FIRE -> {
                LexoraListenerService.triggerClockChimeAlarmFire(context)
                return
            }
        }

        val prefs = LexoraPrefs(context)
        if (!prefs.masterSwitch) return

        ImmortalKeepAliveService.start(context)
        ImmortalKeepAliveService.ensureListenerBound(context)
        HealthWatchdogWorker.schedule(context)
        ImmortalKeepAliveService.scheduleHeartbeat(context, 5 * 60 * 1000L)
    }
}
