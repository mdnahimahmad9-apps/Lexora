package com.lexora.app.engine

import android.app.AlarmManager
import android.app.PendingIntent
import android.app.usage.UsageStatsManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.PowerManager
import android.os.SystemClock
import android.provider.Settings
import android.text.TextUtils
import com.lexora.app.data.LexoraPrefs
import com.lexora.app.data.VoiceSchedule
import com.lexora.app.receiver.ImmortalReviveReceiver
import com.lexora.app.service.LexoraListenerService
import java.io.File
import java.util.Calendar
import java.util.Locale

object AutomationEngine {

    const val ACTION_SCREEN_OFF_TEST = "com.lexora.app.ACTION_SCREEN_OFF_TEST"
    const val ACTION_SNOOZE_REMINDER = "com.lexora.app.ACTION_SNOOZE_REMINDER"
    const val ACTION_POMODORO_FIRE = "com.lexora.app.ACTION_POMODORO_FIRE"
    const val ACTION_REMINDER_FIRE = "com.lexora.app.ACTION_REMINDER_FIRE"
    const val ACTION_CLOCK_CHIME_FIRE = "com.lexora.app.ACTION_CLOCK_CHIME_FIRE"
    const val EXTRA_REMINDER_TEXT = "extra_rem_text"

    private const val REQ_SCREEN_OFF_TEST = 7701
    private const val REQ_POMODORO_FIRE = 7702
    private const val REQ_REMINDER_FIRE = 7703
    private const val REQ_CLOCK_CHIME_FIRE = 7704

    fun scheduleScreenOffSelfTest(context: Context, delaySec: Int = 5) {
        runCatching {
            val am = context.getSystemService(Context.ALARM_SERVICE) as AlarmManager
            val intent = Intent(context, ImmortalReviveReceiver::class.java).apply {
                action = ACTION_SCREEN_OFF_TEST
            }
            val pi = PendingIntent.getBroadcast(
                context,
                REQ_SCREEN_OFF_TEST,
                intent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
            val triggerAt = SystemClock.elapsedRealtime() + (delaySec * 1000L)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && !am.canScheduleExactAlarms()) {
                am.setAndAllowWhileIdle(AlarmManager.ELAPSED_REALTIME_WAKEUP, triggerAt, pi)
            } else {
                am.setExactAndAllowWhileIdle(AlarmManager.ELAPSED_REALTIME_WAKEUP, triggerAt, pi)
            }
        }
    }

    fun scheduleSnoozeVoiceReminder(context: Context, title: String, spokenText: String, delayMinutes: Int) {
        runCatching {
            val am = context.getSystemService(Context.ALARM_SERVICE) as AlarmManager
            val reqCode = ((System.currentTimeMillis() and 0x7FFF).toInt()) + 8000
            val intent = Intent(context, ImmortalReviveReceiver::class.java).apply {
                action = ACTION_SNOOZE_REMINDER
                putExtra(EXTRA_REMINDER_TEXT, "Scheduled reminder about $title. $spokenText")
            }
            val pi = PendingIntent.getBroadcast(
                context,
                reqCode,
                intent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
            val triggerAt = SystemClock.elapsedRealtime() + (delayMinutes * 60_000L)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && !am.canScheduleExactAlarms()) {
                am.setAndAllowWhileIdle(AlarmManager.ELAPSED_REALTIME_WAKEUP, triggerAt, pi)
            } else {
                am.setExactAndAllowWhileIdle(AlarmManager.ELAPSED_REALTIME_WAKEUP, triggerAt, pi)
            }
        }
    }

    fun schedulePomodoroExactAlarm(context: Context, endWallMs: Long) {
        runCatching {
            val am = context.getSystemService(Context.ALARM_SERVICE) as AlarmManager
            val pi = PendingIntent.getBroadcast(
                context,
                REQ_POMODORO_FIRE,
                Intent(context, ImmortalReviveReceiver::class.java).apply { action = ACTION_POMODORO_FIRE },
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && !am.canScheduleExactAlarms()) {
                am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, endWallMs, pi)
            } else {
                am.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, endWallMs, pi)
            }
        }
    }

    fun cancelPomodoroExactAlarm(context: Context) {
        runCatching {
            val am = context.getSystemService(Context.ALARM_SERVICE) as AlarmManager
            val pi = PendingIntent.getBroadcast(
                context,
                REQ_POMODORO_FIRE,
                Intent(context, ImmortalReviveReceiver::class.java).apply { action = ACTION_POMODORO_FIRE },
                PendingIntent.FLAG_NO_CREATE or PendingIntent.FLAG_IMMUTABLE
            )
            if (pi != null) am.cancel(pi)
        }
    }

    fun scheduleNextSpokenReminder(context: Context, prefs: LexoraPrefs) {
        runCatching {
            val am = context.getSystemService(Context.ALARM_SERVICE) as AlarmManager
            val enabled = prefs.getSpokenReminders().filter { it.enabled }
            if (enabled.isEmpty()) {
                val existing = PendingIntent.getBroadcast(
                    context,
                    REQ_REMINDER_FIRE,
                    Intent(context, ImmortalReviveReceiver::class.java).apply { action = ACTION_REMINDER_FIRE },
                    PendingIntent.FLAG_NO_CREATE or PendingIntent.FLAG_IMMUTABLE
                )
                if (existing != null) am.cancel(existing)
                return
            }

            val now = System.currentTimeMillis()
            val nextPair = enabled.map { rem ->
                val cal = Calendar.getInstance().apply {
                    set(Calendar.HOUR_OF_DAY, rem.hour)
                    set(Calendar.MINUTE, rem.minute)
                    set(Calendar.SECOND, 0)
                    set(Calendar.MILLISECOND, 0)
                    if (timeInMillis <= now + 5_000L) {
                        add(Calendar.DAY_OF_YEAR, 1)
                    }
                }
                cal.timeInMillis to rem.label
            }.minByOrNull { it.first } ?: return

            val pi = PendingIntent.getBroadcast(
                context,
                REQ_REMINDER_FIRE,
                Intent(context, ImmortalReviveReceiver::class.java).apply {
                    action = ACTION_REMINDER_FIRE
                    putExtra(EXTRA_REMINDER_TEXT, nextPair.second)
                },
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && !am.canScheduleExactAlarms()) {
                am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, nextPair.first, pi)
            } else {
                am.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, nextPair.first, pi)
            }
        }
    }

    fun scheduleExactHourlyCheck(context: Context, prefs: LexoraPrefs) {
        runCatching {
            val am = context.getSystemService(Context.ALARM_SERVICE) as AlarmManager
            if (!prefs.masterSwitch || (!prefs.hourlyTimeChime && !prefs.halfHourlyChime)) {
                val existing = PendingIntent.getBroadcast(
                    context,
                    REQ_CLOCK_CHIME_FIRE,
                    Intent(context, ImmortalReviveReceiver::class.java).apply { action = ACTION_CLOCK_CHIME_FIRE },
                    PendingIntent.FLAG_NO_CREATE or PendingIntent.FLAG_IMMUTABLE
                )
                if (existing != null) am.cancel(existing)
                return
            }

            val cal = Calendar.getInstance().apply {
                set(Calendar.SECOND, 0)
                set(Calendar.MILLISECOND, 0)
                val min = get(Calendar.MINUTE)
                if (prefs.halfHourlyChime && min < 30) {
                    set(Calendar.MINUTE, 30)
                } else {
                    set(Calendar.MINUTE, 0)
                    add(Calendar.HOUR_OF_DAY, 1)
                }
            }

            val pi = PendingIntent.getBroadcast(
                context,
                REQ_CLOCK_CHIME_FIRE,
                Intent(context, ImmortalReviveReceiver::class.java).apply { action = ACTION_CLOCK_CHIME_FIRE },
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && !am.canScheduleExactAlarms()) {
                am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, cal.timeInMillis, pi)
            } else {
                am.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, cal.timeInMillis, pi)
            }
        }
    }

    fun generateFiveDailyPrayers(prefs: LexoraPrefs, isBn: Boolean): List<VoiceSchedule> {
        val current = prefs.getVoiceSchedules()
        val prayerTemplates = listOf(
            VoiceSchedule(label = if (isBn) "ফজর নামাজ" else "Fajr Prayer", startHour = 5, startMinute = 0, endHour = 5, endMinute = 30),
            VoiceSchedule(label = if (isBn) "জোহর নামাজ" else "Dhuhr Prayer", startHour = 13, startMinute = 15, endHour = 13, endMinute = 45),
            VoiceSchedule(label = if (isBn) "আসর নামাজ" else "Asr Prayer", startHour = 16, startMinute = 15, endHour = 16, endMinute = 45),
            VoiceSchedule(label = if (isBn) "মাগরিব নামাজ" else "Maghrib Prayer", startHour = 17, startMinute = 45, endHour = 18, endMinute = 15),
            VoiceSchedule(label = if (isBn) "এশা নামাজ" else "Isha Prayer", startHour = 19, startMinute = 30, endHour = 20, endMinute = 0)
        )
        val existingLabels = current.map { it.label.lowercase() }.toSet()
        val toAdd = prayerTemplates.filter { !existingLabels.contains(it.label.lowercase()) }
        val merged = current + toAdd
        prefs.saveVoiceSchedules(merged)
        return merged
    }

    fun startPomodoro(
        prefs: LexoraPrefs,
        focusMins: Int = prefs.pomodoroFocusMins,
        breakMins: Int = prefs.pomodoroBreakMins,
        isBreak: Boolean = false,
        context: Context? = null
    ) {
        prefs.pomodoroFocusMins = focusMins
        prefs.pomodoroBreakMins = breakMins
        prefs.pomodoroIsBreak = isBreak
        prefs.pomodoroHalfwayAnnounced = false
        val mins = if (isBreak) breakMins else focusMins
        val endMs = System.currentTimeMillis() + (mins * 60_000L)
        prefs.pomodoroEndMs = endMs
        prefs.pomodoroActive = true
        context?.let { schedulePomodoroExactAlarm(it, endMs) }
    }

    fun stopPomodoro(prefs: LexoraPrefs, context: Context? = null) {
        prefs.pomodoroActive = false
        prefs.pomodoroEndMs = 0L
        prefs.pomodoroHalfwayAnnounced = false
        context?.let { cancelPomodoroExactAlarm(it) }
    }

    fun formatRemainingMs(ms: Long): String {
        val totalSec = (ms / 1000L).coerceAtLeast(0L)
        val m = totalSec / 60L
        val s = totalSec % 60L
        return String.format(Locale.ENGLISH, "%02d:%02d", m, s)
    }

    data class ReliabilityReport(
        val scorePct: Int,
        val notifGranted: Boolean,
        val batteryUnrestricted: Boolean,
        val exactAlarmAllowed: Boolean,
        val listenerBound: Boolean,
        val standbyBucketLabel: String
    )

    fun computeReliabilityScore(context: Context, prefs: LexoraPrefs): ReliabilityReport {
        val pm = context.getSystemService(Context.POWER_SERVICE) as PowerManager
        val am = context.getSystemService(Context.ALARM_SERVICE) as AlarmManager

        val flat = Settings.Secure.getString(context.contentResolver, "enabled_notification_listeners") ?: ""
        val cn = ComponentName(context, LexoraListenerService::class.java).flattenToString()
        val notifOk = flat.split(":").any { TextUtils.equals(it, cn) }
        val batOk = pm.isIgnoringBatteryOptimizations(context.packageName)
        val alarmOk = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) am.canScheduleExactAlarms() else true
        val boundOk = LexoraListenerService.isListenerBound

        val usm = context.getSystemService(Context.USAGE_STATS_SERVICE) as? UsageStatsManager
        val bucket = runCatching { usm?.appStandbyBucket ?: UsageStatsManager.STANDBY_BUCKET_ACTIVE }
            .getOrDefault(UsageStatsManager.STANDBY_BUCKET_ACTIVE)
        val bucketName = when (bucket) {
            UsageStatsManager.STANDBY_BUCKET_ACTIVE -> "ACTIVE"
            UsageStatsManager.STANDBY_BUCKET_WORKING_SET -> "WORKING_SET"
            UsageStatsManager.STANDBY_BUCKET_FREQUENT -> "FREQUENT"
            UsageStatsManager.STANDBY_BUCKET_RARE -> "RARE"
            UsageStatsManager.STANDBY_BUCKET_RESTRICTED -> "RESTRICTED"
            else -> "EXEMPTED"
        }

        var score = 0
        if (notifOk) score += 30
        if (batOk) score += 25
        if (alarmOk) score += 15
        if (boundOk) score += 15
        if (prefs.immortalAnchorEnabled) score += 10
        if (bucket <= UsageStatsManager.STANDBY_BUCKET_WORKING_SET) score += 5

        return ReliabilityReport(score.coerceIn(0, 100), notifOk, batOk, alarmOk, boundOk, bucketName)
    }

    fun buildFullDiagnosticReport(context: Context, prefs: LexoraPrefs): String {
        val rep = computeReliabilityScore(context, prefs)
        val (inAmt, outAmt) = prefs.getTodayFinanceSummary()
        return buildString {
            appendLine("=== Lexora Prism Diagnostic ===")
            appendLine("Version: ${LexoraPrefs.VERSION_TAG}")
            appendLine("Device: ${Build.MANUFACTURER} ${Build.MODEL} (Android ${Build.VERSION.RELEASE} / SDK ${Build.VERSION.SDK_INT})")
            appendLine("Reliability Score: ${rep.scorePct}%")
            appendLine("Standby Bucket: ${rep.standbyBucketLabel}")
            appendLine("Notification Access: ${rep.notifGranted}")
            appendLine("Battery Unrestricted: ${rep.batteryUnrestricted}")
            appendLine("Exact Alarm: ${rep.exactAlarmAllowed}")
            appendLine("Listener Bound: ${rep.listenerBound}")
            appendLine("Volume: ${prefs.independentVolumePct}% | Pre-Amp: +${prefs.preAmpBoostDb}dB | EQ: ${prefs.eqPreset.name}")
            appendLine("Total Spoken: ${prefs.getTotalSpokenCount()} | Today Finance IN: $inAmt | OUT: $outAmt")
            appendLine("Last Diagnostic: ${prefs.lastDiagnosticMsg}")
        }
    }

    fun clearTempAudioCache(context: Context): Long {
        var bytesFreed = 0L
        runCatching {
            context.cacheDir.listFiles()?.forEach { file: File ->
                if (file.name.startsWith("lexora_") && file.name.endsWith(".wav")) {
                    bytesFreed += file.length()
                    file.delete()
                }
            }
        }
        return (bytesFreed / 1024L)
    }
}
