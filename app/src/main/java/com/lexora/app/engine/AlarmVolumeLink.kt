package com.lexora.app.engine

import android.content.Context
import android.media.AudioManager

/**
 * Ties the app voice to the phone's own alarm volume.
 *
 * When the link is on, speech and chimes play on the alarm stream, so the
 * hardware alarm slider moves the app volume with it: raise the phone alarm
 * and Lexora gets louder, lower it and Lexora gets quieter. When the link is
 * off, the app keeps its own in-app gain.
 */
object AlarmVolumeLink {

    private fun manager(context: Context): AudioManager? =
        runCatching {
            context.applicationContext.getSystemService(Context.AUDIO_SERVICE) as AudioManager
        }.getOrNull()

    fun maxVolume(context: Context): Int =
        runCatching { manager(context)?.getStreamMaxVolume(AudioManager.STREAM_ALARM) ?: 7 }
            .getOrDefault(7)
            .coerceAtLeast(1)

    fun currentVolume(context: Context): Int =
        runCatching { manager(context)?.getStreamVolume(AudioManager.STREAM_ALARM) ?: 0 }
            .getOrDefault(0)
            .coerceIn(0, maxVolume(context))

    fun setVolume(context: Context, level: Int): Boolean = runCatching {
        val am = manager(context) ?: return false
        val safe = level.coerceIn(0, maxVolume(context))
        am.setStreamVolume(AudioManager.STREAM_ALARM, safe, 0)
        true
    }.getOrDefault(false)

    /** Alarm level as a 0..100 percent value, for display. */
    fun percent(context: Context): Int {
        val max = maxVolume(context)
        return ((currentVolume(context) * 100f) / max).toInt().coerceIn(0, 100)
    }
}
