package com.lexora.app.receiver

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import com.lexora.app.data.LexoraPrefs
import com.lexora.app.service.HealthWatchdogWorker
import com.lexora.app.service.ImmortalKeepAliveService

class SystemRecoveryReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val prefs = LexoraPrefs(context)
        if (prefs.masterSwitch) {
            ImmortalKeepAliveService.start(context)
            ImmortalKeepAliveService.ensureListenerBound(context)
            HealthWatchdogWorker.schedule(context)
            ImmortalKeepAliveService.scheduleHeartbeat(context, 5 * 60 * 1000L)
        }
        runCatching { com.lexora.app.calendar.IslamicReminderScheduler.scheduleNext(context) }
    }
}
