package com.lexora.app.books

import android.Manifest
import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import com.lexora.app.R

/**
 * Posts offline Book Q&A answers (question + book name + page + full answer)
 * to the Android notification bar with a 5-minute auto-expiry timeout.
 */
object BookNotificationHelper {

    private const val CHANNEL_ID = "lexora_book_qa_channel"
    private const val NOTIF_ID = 4401
    private const val TIMEOUT_MS = 5L * 60L * 1000L

    fun postBookAnswer(context: Context, question: String, answer: BookAnswer): Boolean {
        val appCtx = context.applicationContext
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            ContextCompat.checkSelfPermission(appCtx, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) {
            return false
        }

        val nm = appCtx.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        val channel = NotificationChannel(
            CHANNEL_ID,
            "Book Q&A",
            NotificationManager.IMPORTANCE_LOW
        ).apply {
            description = "Offline book answers (auto-clears after 5 minutes)"
            setShowBadge(false)
            setSound(null, null)
            enableVibration(false)
        }
        nm.createNotificationChannel(channel)

        val topHit = answer.hits.firstOrNull()
        val bookTitle = topHit?.bookTitle?.takeIf { it.isNotBlank() } ?: "Book"
        val pageLabel = topHit?.pageLabel?.takeIf { it.isNotBlank() } ?: "-"
        val isBn = answer.lang == "bn"

        val title = if (isBn) "📖 $bookTitle • পৃষ্ঠা $pageLabel" else "📖 $bookTitle • Page $pageLabel"
        val body = buildString {
            append(if (isBn) "প্রশ্ন: " else "Q: ")
            append(question.trim())
            append("\n\n")
            append(if (isBn) "উত্তর: " else "Answer: ")
            append(answer.text.trim())
        }

        val notif = NotificationCompat.Builder(appCtx, CHANNEL_ID)
            .setSmallIcon(R.mipmap.ic_launcher)
            .setContentTitle(title)
            .setContentText(answer.text.trim())
            .setStyle(NotificationCompat.BigTextStyle().bigText(body))
            .setSilent(true)
            .setAutoCancel(true)
            .setTimeoutAfter(TIMEOUT_MS)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .build()

        nm.notify(NOTIF_ID, notif)
        return true
    }

    fun spokenConfirmation(isBn: Boolean): String =
        if (isBn) "আপনার নোটিফিকেশন বারে প্রশ্নটি পাঠিয়ে দেওয়া হয়েছে, দেখে নিতে পারেন।"
        else "Your question and answer have been sent to your notification bar, you can check it there."
}
