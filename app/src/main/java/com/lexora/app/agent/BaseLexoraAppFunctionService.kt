package com.lexora.app.agent

import androidx.annotation.RequiresApi
import androidx.appfunctions.AppFunctionDeclaration
import androidx.appfunctions.AppFunctionService
import androidx.appfunctions.AppFunctionServiceEntryPoint
import com.lexora.app.data.LexoraPrefs
import com.lexora.app.engine.LexoraStateHub
import com.lexora.app.engine.AutomationEngine
import com.lexora.app.service.LexoraListenerService
import com.lexora.app.service.LexoraQuickTileService
import com.lexora.app.service.ImmortalKeepAliveService
import com.lexora.app.widget.LexoraWidgetProvider
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

@RequiresApi(36)
@AppFunctionServiceEntryPoint(
    serviceName = "LexoraAppFunctionService",
    appFunctionXmlFileName = "lexora_app_function_service"
)
abstract class BaseLexoraAppFunctionService : AppFunctionService() {

    /**
     * Replays the most recently spoken notification aloud on the phone.
     */
    @AppFunctionDeclaration(isDescribedByKDoc = true)
    suspend fun replayLastNotification(): String = withContext(Dispatchers.Main) {
        val ctx = applicationContext
        val prefs = LexoraPrefs(ctx)
        val last = prefs.lastSpokenText
        if (last.isBlank()) {
            "No notification has been spoken yet."
        } else {
            LexoraListenerService.replayLastSpoken(ctx)
            "Replaying: $last"
        }
    }

    /**
     * Snoozes or resumes Lexora voice notification announcements.
     *
     * @param minutes Duration in minutes to mute voice announcements (0 to resume immediately).
     */
    @AppFunctionDeclaration(isDescribedByKDoc = true)
    suspend fun snoozeVoiceAnnouncements(minutes: Int): String = withContext(Dispatchers.IO) {
        val ctx = applicationContext
        val prefs = LexoraPrefs(ctx)
        val safeMinutes = minutes.coerceIn(0, 480)
        if (safeMinutes == 0) {
            prefs.pausedUntilMs = 0L
            LexoraStateHub.updateTelemetry { it.copy(diagMsg = "Prism Core Ready • 0ms Wake") }
        } else {
            prefs.pausedUntilMs = System.currentTimeMillis() + (safeMinutes * 60_000L)
            LexoraStateHub.updateTelemetry { it.copy(diagMsg = "Snoozed ${safeMinutes}m") }
        }
        ImmortalKeepAliveService.refreshNotification(ctx)
        LexoraWidgetProvider.refreshAll(ctx)
        LexoraQuickTileService.requestSync(ctx)
        if (safeMinutes == 0) "Voice announcements resumed." else "Voice announcements muted for $safeMinutes minutes."
    }

    /**
     * Returns today's financial summary (money received and spent from bKash, Nagad, Rocket, and banks).
     */
    @AppFunctionDeclaration(isDescribedByKDoc = true)
    suspend fun getTodayFinanceReport(): String = withContext(Dispatchers.IO) {
        val prefs = LexoraPrefs(applicationContext)
        val (inAmt, outAmt) = prefs.getTodayFinanceSummary()
        val net = inAmt - outAmt
        "Today's Finance Summary: Received ${inAmt.toInt()} Taka, Spent ${outAmt.toInt()} Taka, Net ${net.toInt()} Taka."
    }

    /**
     * Starts or stops the Lexora Pomodoro Focus Voice Timer.
     *
     * @param start True to start a focus session, false to stop the active session.
     * @param focusMinutes Focus duration in minutes (default 25).
     */
    @AppFunctionDeclaration(isDescribedByKDoc = true)
    suspend fun controlFocusTimer(start: Boolean, focusMinutes: Int): String = withContext(Dispatchers.IO) {
        val ctx = applicationContext
        val prefs = LexoraPrefs(ctx)
        if (start) {
            val mins = if (focusMinutes in 5..90) focusMinutes else prefs.pomodoroFocusMins
            AutomationEngine.startPomodoro(prefs, mins, prefs.pomodoroBreakMins, isBreak = false, context = ctx)
            ImmortalKeepAliveService.refreshNotification(ctx)
            "Started ${mins}-minute deep focus timer."
        } else {
            AutomationEngine.stopPomodoro(prefs, ctx)
            ImmortalKeepAliveService.refreshNotification(ctx)
            "Focus timer stopped."
        }
    }

    /**
     * Searches recent spoken notification logs using the offline FTS4 database.
     *
     * @param query Keyword or sender name to search for.
     */
    @AppFunctionDeclaration(isDescribedByKDoc = true)
    suspend fun searchRecentNotifications(query: String): String = withContext(Dispatchers.IO) {
        val prefs = LexoraPrefs(applicationContext)
        val results = prefs.searchOfflineLogs(query.trim()).take(5)
        if (results.isEmpty()) {
            "No matching notifications found for '$query'."
        } else {
            results.joinToString(" | ") { "[${it.app}] ${it.spoken.take(100)}" }
        }
    }
}
