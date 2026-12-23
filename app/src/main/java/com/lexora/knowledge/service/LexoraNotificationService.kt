package com.lexora.knowledge.service

import android.app.Notification
import android.os.Handler
import android.os.Looper
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import com.lexora.knowledge.data.LexoraPrefs
import com.lexora.knowledge.voice.LexoraVoiceEngine
import com.lexora.knowledge.voice.TextNormalizer
import java.util.Locale

/**
 * Listens to system notifications and reads them aloud with the locked system
 * voice. Mixed Bangla / Arabic / English text is handled by
 * [LexoraVoiceEngine] script routing.
 */
class LexoraNotificationService : NotificationListenerService() {

    private val main = Handler(Looper.getMainLooper())
    private val recent = LinkedHashMap<String, Long>()

    override fun onNotificationPosted(sbn: StatusBarNotification?) {
        val prefs = LexoraPrefs.get()
        if (!prefs.notificationsEnabled) return
        val n = sbn?.notification ?: return
        if (sbn.packageName == packageName) return
        // Do not read our own foreground-service notification or group summaries.
        if ((n.flags and Notification.FLAG_GROUP_SUMMARY) != 0) return

        val extras = n.extras ?: return
        val title = extras.getCharSequence(Notification.EXTRA_TITLE)?.toString()?.trim().orEmpty()
        val text = extras.getCharSequence(Notification.EXTRA_TEXT)?.toString()?.trim().orEmpty()
        val bigText = extras.getCharSequence(Notification.EXTRA_BIG_TEXT)?.toString()?.trim().orEmpty()
        val lines = extras.getCharSequenceArray(Notification.EXTRA_TEXT_LINES)
            ?.mapNotNull { it?.toString()?.trim() }
            ?.filter { it.isNotEmpty() }
            .orEmpty()
        val body = when {
            bigText.length > text.length -> bigText
            lines.isNotEmpty() -> lines.joinToString(". ")
            else -> text
        }
        if (title.isBlank() && body.isBlank()) return
        // Skip media style notifications and silent/ongoing noise.
        if (extras.containsKey(Notification.EXTRA_MEDIA_SESSION)) return
        if (body.length < 2 && title.length < 2) return

        val now = System.currentTimeMillis()
        val key = "$title|$body"
        synchronized(recent) {
            val last = recent[key]
            if (last != null && now - last < 4000L) return
            recent[key] = now
            if (recent.size > 40) {
                val it = recent.entries.iterator()
                if (it.hasNext()) {
                    it.next()
                    it.remove()
                }
            }
        }

        val spoken = TextNormalizer.normalizeForDisplay(
            if (title.isNotBlank() && body.isNotBlank()) "$title। $body" else title.ifBlank { body }
        )
        // Avoid repeating the exact same text twice in a row.
        if (prefs.lastSpoken == spoken) return
        main.post {
            LexoraVoiceEngine.speak(spoken, flush = false)
        }
    }

    override fun onListenerConnected() {
        super.onListenerConnected()
        main.post {
            val prefs = LexoraPrefs.get()
            if (prefs.notificationsEnabled) {
                LexoraVoiceEngine.speak(
                    if (prefs.appLanguage == "bn") "লেক্সোরা নোটিফিকেশন রিডার চালু হয়েছে।"
                    else "Lexora notification reader is active.",
                    flush = false
                )
            }
        }
    }
}
