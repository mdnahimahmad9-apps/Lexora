package com.lexora.app.calendar

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.Build
import java.time.LocalDateTime
import java.time.ZoneId

/**
 * Schedules the next automatic Islamic voice reminder with an exact wake-up alarm.
 * One alarm at a time; after each fire the receiver asks for the next one.
 */
object IslamicReminderScheduler {

    const val ACTION_FIRE = "com.lexora.app.ACTION_ISLAMIC_REMINDER_FIRE"
    private const val REQUEST_CODE = 7810

    private fun pendingIntent(appCtx: Context): PendingIntent {
        val intent = Intent(appCtx, IslamicReminderReceiver::class.java).apply {
            action = ACTION_FIRE
        }
        return PendingIntent.getBroadcast(
            appCtx,
            REQUEST_CODE,
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
    }

    fun scheduleNext(context: Context, after: LocalDateTime = LocalDateTime.now()) {
        val appCtx = context.applicationContext
        runCatching {
            val am = appCtx.getSystemService(Context.ALARM_SERVICE) as AlarmManager
            val pi = pendingIntent(appCtx)
            val next = IslamicReminderEngine.nextEvent(appCtx, after)
            if (next == null) {
                am.cancel(pi)
                return
            }
            val triggerMs = next.triggerAt.atZone(ZoneId.systemDefault()).toInstant().toEpochMilli()
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && !am.canScheduleExactAlarms()) {
                am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, triggerMs, pi)
            } else {
                am.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, triggerMs, pi)
            }
        }
    }

    fun cancel(context: Context) {
        val appCtx = context.applicationContext
        runCatching {
            val am = appCtx.getSystemService(Context.ALARM_SERVICE) as AlarmManager
            am.cancel(pendingIntent(appCtx))
        }
    }
}
