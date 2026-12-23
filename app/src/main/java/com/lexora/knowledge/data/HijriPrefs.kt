package com.lexora.knowledge.data

import android.content.Context

/** Small local settings for the calendar (Hijri moon-sighting offset, -2..+2 days). */
object HijriPrefs {
    private const val PREF = "lexora_calendar_prefs"
    private const val KEY_OFFSET = "hijri_offset"

    fun offset(context: Context): Int =
        context.applicationContext.getSharedPreferences(PREF, Context.MODE_PRIVATE)
            .getInt(KEY_OFFSET, 0).coerceIn(-2, 2)

    fun setOffset(context: Context, days: Int) {
        context.applicationContext.getSharedPreferences(PREF, Context.MODE_PRIVATE)
            .edit().putInt(KEY_OFFSET, days.coerceIn(-2, 2)).apply()
    }
}
