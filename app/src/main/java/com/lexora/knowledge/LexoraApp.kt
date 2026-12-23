package com.lexora.knowledge

import android.app.Application
import android.app.NotificationChannel
import android.app.NotificationManager
import android.os.Build
import com.lexora.knowledge.books.NeuralEmbedder
import com.lexora.knowledge.device.DeviceCapabilityManager
import com.lexora.knowledge.books.VectorIndex
import com.lexora.knowledge.data.LexoraPrefs
import com.lexora.knowledge.voice.LexoraVoiceEngine
import kotlinx.coroutines.runBlocking

class LexoraApp : Application(), android.content.ComponentCallbacks2 {
    override fun onCreate() {
        super.onCreate()
        LexoraPrefs.init(this)
        LexoraVoiceEngine.init(this)
        DeviceCapabilityManager.tier(this)
        createChannels()
        warmUpEmbedder()
        registerComponentCallbacks(this)
    }

    override fun onTrimMemory(level: Int) {
        if (level >= android.content.ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW) {
            // Release heavy on-demand engines; they reload on next use.
            runCatching { com.lexora.knowledge.voice.SherpaVoice.cancel() }
        }
        if (level >= android.content.ComponentCallbacks2.TRIM_MEMORY_UI_HIDDEN) {
            runCatching { com.lexora.knowledge.books.NeuralEmbedder.release() }
        }
    }

    override fun onLowMemory() {
        runCatching { com.lexora.knowledge.voice.SherpaVoice.cancel() }
    }

    /**
     * Loads the bundled multilingual MiniLM model off the main thread, then
     * fills any missing HNSW rows (books imported before the model was ready).
     */
    private fun warmUpEmbedder() {
        val app = this
        Thread({
            val ok = runCatching { runBlocking { NeuralEmbedder.initialize(app) } }.getOrDefault(false)
            if (ok) runCatching { VectorIndex.rebuildIfNeeded(app) }
        }, "lexora-embed-warmup").apply {
            priority = Thread.MIN_PRIORITY
            isDaemon = true
        }.start()
    }

    private fun createChannels() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val nm = getSystemService(NotificationManager::class.java)
            val voice = NotificationChannel(
                CHANNEL_VOICE,
                "Lexora Voice",
                NotificationManager.IMPORTANCE_LOW
            ).apply { description = "Keeps the Lexora voice assistant active." }
            val books = NotificationChannel(
                CHANNEL_IMPORT,
                "Lexora Import",
                NotificationManager.IMPORTANCE_LOW
            ).apply { description = "Progress for book and calendar import." }
            nm.createNotificationChannel(voice)
            nm.createNotificationChannel(books)
        }
    }

    companion object {
        const val CHANNEL_VOICE = "lexora_voice"
        const val CHANNEL_IMPORT = "lexora_import"
    }
}
