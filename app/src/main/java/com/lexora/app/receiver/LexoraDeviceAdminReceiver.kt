package com.lexora.app.receiver

import android.app.admin.DeviceAdminReceiver
import android.content.Context
import android.content.Intent
import android.os.UserHandle
import android.os.UserManager
import com.lexora.app.data.LexoraPrefs
import com.lexora.app.security.AntiTheftManager
import com.lexora.app.security.DirectBootSecurityCore
import com.lexora.app.security.IntruderCameraCapture

class LexoraDeviceAdminReceiver : DeviceAdminReceiver() {

    companion object {
        private const val DE_PIN_PREFS = "lexora_de_pin_trap"
        private const val KEY_DE_COUNT = "de_wrong_pin_count"
        private const val KEY_DE_LAST_MS = "de_last_wrong_pin_ms"
    }

    override fun onPasswordFailed(context: Context, intent: Intent, user: UserHandle) {
        super.onPasswordFailed(context, intent, user)
        val appCtx = context.applicationContext
        val um = appCtx.getSystemService(Context.USER_SERVICE) as? UserManager
        val isUnlocked = um?.isUserUnlocked != false

        if (!isUnlocked) {
            if (!DirectBootSecurityCore.isDirectBootArmed(appCtx)) return
            val deSp = appCtx.createDeviceProtectedStorageContext()
                .getSharedPreferences(DE_PIN_PREFS, Context.MODE_PRIVATE)
            val now = System.currentTimeMillis()
            val lastMs = deSp.getLong(KEY_DE_LAST_MS, 0L)
            var count = if (now - lastMs > 5 * 60_000L) 0 else deSp.getInt(KEY_DE_COUNT, 0)
            count++
            deSp.edit().putLong(KEY_DE_LAST_MS, now).putInt(KEY_DE_COUNT, count).apply()

            if (count >= 3) {
                deSp.edit().putInt(KEY_DE_COUNT, 0).apply()
                AntiTheftManager.triggerFullTheftProtocol(appCtx, "$count Wrong Unlock Attempts (Direct Boot)")
            }
            return
        }

        val prefs = LexoraPrefs(appCtx)
        if (!prefs.antiTheftWrongPinEnabled) return

        val now = System.currentTimeMillis()
        if (now - prefs.lastWrongPinMs > 5 * 60_000L) {
            prefs.wrongPinCount = 0
        }
        prefs.lastWrongPinMs = now
        val count = prefs.wrongPinCount + 1
        prefs.wrongPinCount = count
        prefs.appendSecurityEvent("WRONG_PIN", "Failed unlock attempt #$count")

        if (count >= prefs.maxWrongPinAttempts) {
            prefs.wrongPinCount = 0
            IntruderCameraCapture.captureSilentFrontPhoto(appCtx, "$count Wrong Unlock Attempts")
            AntiTheftManager.triggerFullTheftProtocol(appCtx, "$count Wrong Unlock Attempts")
        }
    }

    override fun onPasswordSucceeded(context: Context, intent: Intent, user: UserHandle) {
        super.onPasswordSucceeded(context, intent, user)
        val appCtx = context.applicationContext
        runCatching {
            appCtx.createDeviceProtectedStorageContext()
                .getSharedPreferences(DE_PIN_PREFS, Context.MODE_PRIVATE)
                .edit().putInt(KEY_DE_COUNT, 0).apply()
        }
        val um = appCtx.getSystemService(Context.USER_SERVICE) as? UserManager
        if (um?.isUserUnlocked != false) {
            LexoraPrefs(appCtx).wrongPinCount = 0
        }
    }
}
