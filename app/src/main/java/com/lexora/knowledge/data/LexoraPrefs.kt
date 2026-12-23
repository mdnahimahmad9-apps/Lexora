package com.lexora.knowledge.data

import android.content.Context
import android.content.SharedPreferences
import kotlinx.coroutines.flow.MutableStateFlow

/**
 * Single source of truth for small user settings.
 * Everything is stored on-device (private SharedPreferences). No network is used.
 */
class LexoraPrefs private constructor(context: Context) {

    private val sp: SharedPreferences =
        context.applicationContext.getSharedPreferences("lexora_prefs", Context.MODE_PRIVATE)

    /** Bumped after any write so Compose screens can refresh cheaply. */
    val revision = MutableStateFlow(0L)

    private fun touch() {
        revision.value = revision.value + 1L
    }

    var appLanguage: String
        get() = sp.getString("app_lang", "bn") ?: "bn"
        set(value) {
            sp.edit().putString("app_lang", value).apply()
            touch()
        }

    /** Name of the Android system TTS voice the user locked. Null = engine default. */
    var voiceName: String?
        get() = sp.getString("voice_name", null)
        set(value) {
            sp.edit().putString("voice_name", value).apply()
            touch()
        }

    /**
     * SMART  = keep the locked voice while it supports the chunk language, otherwise
     *          pick the closest offline voice of the same engine and keep rate/pitch.
     * FORCE  = always send every language to the locked voice.
     */
    var voiceLockMode: String
        get() = sp.getString("voice_lock_mode", "smart") ?: "smart"
        set(value) {
            sp.edit().putString("voice_lock_mode", value).apply()
            touch()
        }

    var speechRate: Float
        get() = sp.getFloat("speech_rate", 1.0f)
        set(value) {
            sp.edit().putFloat("speech_rate", value.coerceIn(0.5f, 2.0f)).apply()
            touch()
        }

    var speechPitch: Float
        get() = sp.getFloat("speech_pitch", 1.0f)
        set(value) {
            sp.edit().putFloat("speech_pitch", value.coerceIn(0.5f, 2.0f)).apply()
            touch()
        }

    var notificationsEnabled: Boolean
        get() = sp.getBoolean("notifications_enabled", false)
        set(value) {
            sp.edit().putBoolean("notifications_enabled", value).apply()
            touch()
        }

    var lastSpoken: String
        get() = sp.getString("last_spoken", "") ?: ""
        set(value) {
            sp.edit().putString("last_spoken", value).apply()
        }

    // ---- Captured system voice profile (zero-touch reference sample) ----
    var profileSignature: String?
        get() = sp.getString("profile_sig", null)
        set(value) { sp.edit().putString("profile_sig", value).apply() }

    var profilePitchHz: Float
        get() = sp.getFloat("profile_pitch", 0f)
        set(value) { sp.edit().putFloat("profile_pitch", value).apply() }

    var profileBrightness: Float
        get() = sp.getFloat("profile_brightness", 0f)
        set(value) { sp.edit().putFloat("profile_brightness", value).apply() }

    var profileDurationMs: Long
        get() = sp.getLong("profile_duration", 0L)
        set(value) { sp.edit().putLong("profile_duration", value).apply() }

    var profileCreatedAt: Long
        get() = sp.getLong("profile_created", 0L)
        set(value) { sp.edit().putLong("profile_created", value).apply() }

    var profilePath: String?
        get() = sp.getString("profile_path", null)
        set(value) { sp.edit().putString("profile_path", value).apply() }

    var ocrReady: Boolean
        get() = sp.getBoolean("ocr_ready", false)
        set(value) { sp.edit().putBoolean("ocr_ready", value).apply() }

    companion object {
        @Volatile
        private var instance: LexoraPrefs? = null

        fun init(context: Context) {
            if (instance == null) {
                synchronized(this) {
                    if (instance == null) instance = LexoraPrefs(context)
                }
            }
        }

        fun get(): LexoraPrefs = requireNotNull(instance) { "LexoraPrefs.init(context) was not called" }
    }
}
