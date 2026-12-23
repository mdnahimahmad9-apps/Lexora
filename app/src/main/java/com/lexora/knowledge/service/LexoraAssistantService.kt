package com.lexora.knowledge.service

import android.Manifest
import android.app.Notification
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import androidx.core.content.ContextCompat
import com.lexora.knowledge.LexoraApp
import com.lexora.knowledge.MainActivity
import com.lexora.knowledge.books.BookReasoner
import com.lexora.knowledge.books.BookStore
import com.lexora.knowledge.calendar.CalendarReasoner
import com.lexora.knowledge.calendar.CalendarStore
import com.lexora.knowledge.data.HijriPrefs
import com.lexora.knowledge.data.LexoraPrefs
import com.lexora.knowledge.voice.LexoraVoiceEngine
import com.lexora.knowledge.voice.SherpaVoice
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import java.util.Locale

/**
 * Foreground microphone service for hands-free questions.
 *
 * Speech input uses Silero VAD + Sherpa-ONNX streaming ASR (100% offline, see
 * [SherpaVoice]). The question is resolved against the local calendar store or
 * the local book index, then spoken through the locked system TTS voice.
 */
class LexoraAssistantService : Service() {

    private val main = Handler(Looper.getMainLooper())
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private var resultDelivered = false

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        createChannel()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val prefs = LexoraPrefs.get()
        val isBn = prefs.appLanguage == "bn"
        startForegroundSafely(
            if (isBn) "লেক্সোরা শুনছে…" else "Lexora is listening…",
            if (isBn) "প্রশ্ন করুন" else "Ask your question"
        )
        when (intent?.action) {
            ACTION_STOP -> {
                stopEverything()
                return START_NOT_STICKY
            }
            ACTION_ASK -> {
                val text = intent.getStringExtra(EXTRA_TEXT).orEmpty().trim()
                if (text.isNotEmpty()) {
                    handleQuestion(text)
                } else {
                    startListening()
                }
            }
            else -> startListening()
        }
        return START_NOT_STICKY
    }

    private fun createChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val nm = getSystemService(NotificationManager::class.java)
            if (nm.getNotificationChannel(LexoraApp.CHANNEL_VOICE) == null) {
                nm.createNotificationChannel(
                    android.app.NotificationChannel(
                        LexoraApp.CHANNEL_VOICE,
                        "Lexora Voice",
                        NotificationManager.IMPORTANCE_LOW
                    )
                )
            }
        }
    }

    private fun startForegroundSafely(title: String, text: String) {
        val open = PendingIntent.getActivity(
            this, 0, Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        val notification: Notification = Notification.Builder(this, LexoraApp.CHANNEL_VOICE)
            .setContentTitle(title)
            .setContentText(text)
            .setSmallIcon(com.lexora.app.R.drawable.ic_lexora_launcher)
            .setContentIntent(open)
            .setOngoing(true)
            .build()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            startForeground(
                NOTIFICATION_ID,
                notification,
                ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE
            )
        } else {
            startForeground(NOTIFICATION_ID, notification)
        }
    }

    private fun startListening() {
        AssistantBus.setListening()
        val prefs = LexoraPrefs.get()
        val isBn = prefs.appLanguage == "bn"
        resultDelivered = false

        if (ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            val msg = if (isBn) "মাইক্রোফোন অনুমতি দরকার।" else "Microphone permission is needed."
            failListening(msg)
            return
        }

        val lang = SherpaVoice.modelLang(prefs.appLanguage)
        Thread({
            // First run copies the VAD + ASR model from assets to app storage.
            val ready = runCatching { SherpaVoice.ensureReady(applicationContext, lang) }.getOrDefault(false)
            main.post {
                if (!ready) {
                    val msg = if (isBn) "অফলাইন ভয়েস মডেল পাওয়া যায়নি। টেক্সট লিখে প্রশ্ন করুন।"
                    else "Offline voice models are missing. Please type your question."
                    failListening(msg)
                    return@post
                }
                SherpaVoice.start(
                    context = applicationContext,
                    lang = lang,
                    onSpeechStart = {},
                    onResult = { text -> main.post { onSpeechRecognised(text, isBn) } },
                    onError = { kind -> main.post { onSpeechError(kind, isBn) } }
                )
            }
        }, "LexoraAsrPrepare").start()

        main.postDelayed({
            if (!resultDelivered) {
                resultDelivered = true
                val msg = if (isBn) "কোনো কথা শোনা যায়নি। টেক্সট লিখে প্রশ্ন করুন।"
                else "No speech was heard. Please type your question."
                SherpaVoice.cancel()
                failListening(msg)
            }
        }, 30000L)
    }

    private fun onSpeechRecognised(text: String, isBn: Boolean) {
        if (resultDelivered) return
        val clean = text.trim()
        if (clean.isEmpty()) {
            onSpeechError("empty", isBn)
            return
        }
        resultDelivered = true
        handleQuestion(clean)
    }

    private fun onSpeechError(kind: String, isBn: Boolean) {
        if (resultDelivered) return
        resultDelivered = true
        val msg = when (kind) {
            "empty" -> if (isBn) "কিছু বোঝা যায়নি। আবার চেষ্টা করুন।" else "I did not catch that. Please try again."
            "permission" -> if (isBn) "মাইক্রোফোন অনুমতি দরকার।" else "Microphone permission is needed."
            "missing" -> if (isBn) "অফলাইন ভয়েস মডেল পাওয়া যায়নি। টেক্সট লিখে প্রশ্ন করুন।" else "Offline voice models are missing. Please type your question."
            else -> if (isBn) "ভয়েস শোনা যায়নি। টেক্সট লিখে প্রশ্ন করুন।" else "Voice input failed. Please type your question."
        }
        failListening(msg)
    }

    private fun failListening(msg: String) {
        AssistantBus.publishError(msg)
        LexoraVoiceEngine.speak(msg, flush = true) { stopEverything() }
        main.postDelayed({ stopEverything() }, 4500L)
    }

    // ---- Question routing ----

    private fun handleQuestion(question: String) {
        scope.launch {
            val isBn = LexoraPrefs.get().appLanguage == "bn"
            val lower = question.lowercase(Locale.ENGLISH)
            val calendarHints = listOf(
                "তারিখ", "কত তারিখ", "ছুটি", "বার", "আজ", "কাল", "পরশু", "শুক্র", "শনি", "রবি", "সোম", "মঙ্গল", "বুধ", "বৃহস্পতি",
                "হিজরি", "রমজান", "বাংলা মাস", "ক্যালেন্ডার", "date", "holiday", "calendar", "today", "tomorrow", "friday",
                "monday", "saturday", "sunday", "رمضان", "التاريخ", "اليوم"
            )
            val bookHints = listOf("বই", "পৃষ্ঠা", "অধ্যায়", "লেখক", "book", "page", "chapter", "author", "كتاب")
            val hasBookHint = bookHints.any { lower.contains(it) }
            val hasCalendarHint = calendarHints.any { lower.contains(it) }
            val bookCount = runCatching { BookStore.get(this@LexoraAssistantService).stats().first }.getOrDefault(0)

            val useBook = when {
                hasBookHint -> true
                hasCalendarHint -> false
                bookCount > 0 -> true
                else -> false
            }

            val answer: String
            val source: String
            if (useBook) {
                val res = BookReasoner.answer(this@LexoraAssistantService, question)
                answer = res.text
                source = if (res.hits.isEmpty()) "Books" else "বই: ${res.hits.first().bookTitle}"
            } else {
                val today = java.time.LocalDate.now()
                val res = CalendarReasoner.answer(
                    question = question,
                    today = today,
                    store = CalendarStore.get(this@LexoraAssistantService),
                    hijriOffset = HijriPrefs.offset(this@LexoraAssistantService)
                )
                answer = res.text
                source = if (res.days.any { it.fromImportedCalendar }) "ইমপোর্ট করা ক্যালেন্ডার" else "ক্যালেন্ডার"
            }
            AssistantBus.publish(question, answer, source)
            LexoraVoiceEngine.speak(answer, flush = true) { stopEverything() }
            main.postDelayed({ stopEverything() }, 9000L)
        }
    }

    private fun stopEverything() {
        SherpaVoice.cancel()
        runCatching { stopForeground(STOP_FOREGROUND_REMOVE) }
        stopSelf()
    }

    override fun onDestroy() {
        SherpaVoice.cancel()
        scope.cancel()
        super.onDestroy()
    }

    companion object {
        const val ACTION_LISTEN = "com.lexora.knowledge.ACTION_LISTEN"
        const val ACTION_ASK = "com.lexora.knowledge.ACTION_ASK"
        const val ACTION_STOP = "com.lexora.knowledge.ACTION_STOP"
        const val EXTRA_TEXT = "com.lexora.knowledge.EXTRA_TEXT"
        private const val NOTIFICATION_ID = 4201

        fun listen(context: Context) {
            val intent = Intent(context, LexoraAssistantService::class.java).setAction(ACTION_LISTEN)
            runCatching { context.startForegroundService(intent) }
        }

        fun ask(context: Context, text: String) {
            val intent = Intent(context, LexoraAssistantService::class.java)
                .setAction(ACTION_ASK)
                .putExtra(EXTRA_TEXT, text)
            runCatching { context.startForegroundService(intent) }
        }

        fun stop(context: Context) {
            val intent = Intent(context, LexoraAssistantService::class.java).setAction(ACTION_STOP)
            runCatching { context.startService(intent) }
        }
    }
}
