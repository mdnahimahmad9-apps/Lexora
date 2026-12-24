package com.lexora.app.device

import android.content.ComponentCallbacks2
import android.content.Context
import android.content.res.Configuration

/**
 * Apex-Edge Phase 5 lifecycle memory guard.
 *
 * The OS tells the app when RAM runs low. At that point every heavy engine that
 * can be rebuilt is released: the static Model2Vec mapping, the neural MiniLM
 * session and any running voice capture. The book index and the verified
 * calendar tables stay on disk, so nothing is lost - the engines simply reload
 * on the next query.
 */
object MemoryGuard : ComponentCallbacks2 {

    @Volatile
    private var installed = false

    /** Called from the activity; safe to call again. */
    fun install(context: Context) {
        if (installed) return
        runCatching {
            context.applicationContext.registerComponentCallbacks(this)
            installed = true
        }
    }

    override fun onTrimMemory(level: Int) {
        runCatching { com.lexora.app.voice.zonos.ZonosNotificationEngine.onTrimMemory(level) }
        when (level) {
            ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW,
            ComponentCallbacks2.TRIM_MEMORY_RUNNING_CRITICAL,
            ComponentCallbacks2.TRIM_MEMORY_COMPLETE,
            ComponentCallbacks2.TRIM_MEMORY_MODERATE -> releaseHeavyEngines()
        }
    }

    override fun onLowMemory() {
        releaseHeavyEngines()
    }

    override fun onConfigurationChanged(newConfig: Configuration) = Unit

    /** Releases everything that can be reloaded on demand. */
    fun releaseHeavyEngines() {
        runCatching { com.lexora.app.books.Model2VecEmbedder.release() }
        runCatching { com.lexora.app.books.Embedder.reset() }
        runCatching { com.lexora.app.books.NeuralEmbedder.release() }
        runCatching { com.lexora.app.voice.SherpaVoice.cancel() }
        runCatching { com.lexora.app.voice.zonos.ZonosNotificationEngine.releaseForMemoryPressure("low_memory") }
    }
}
