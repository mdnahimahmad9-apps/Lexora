package com.lexora.app.calendar

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import com.lexora.app.data.LexoraPrefs
import com.lexora.app.service.IslamicVoiceService
import java.time.LocalDateTime

/**
 * Fired by the exact alarm for Ramadan / prayer reminders.
 * Works with the screen off and the app closed.
 */
class IslamicReminderReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val appCtx = context.applicationContext
        val pending = goAsync()
        Thread({
            try {
                val prefs = LexoraPrefs(appCtx)
                val now = LocalDateTime.now()
                val due = IslamicReminderEngine.eventsDue(appCtx, now)
                    .filter { it.key != prefs.islamicLastFiredKey }
                if (due.isNotEmpty() && prefs.islamicRemindersEnabled) {
                    prefs.islamicLastFiredKey = due.last().key
                    IslamicVoiceService.speakNow(appCtx, due.flatMap { it.segments })
                }
                val base = due.lastOrNull()?.triggerAt?.let { if (it.isAfter(now)) it else now } ?: now
                IslamicReminderScheduler.scheduleNext(appCtx, base)
            } catch (_: Throwable) {
                runCatching { IslamicReminderScheduler.scheduleNext(appCtx) }
            } finally {
                runCatching { pending.finish() }
            }
        }, "LexoraIslamicAlarm").start()
    }
}
