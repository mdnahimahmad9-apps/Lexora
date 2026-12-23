package com.lexora.app.receiver

import android.Manifest
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.UserManager
import android.telephony.SubscriptionManager
import androidx.core.content.ContextCompat
import com.lexora.app.security.AntiTheftManager
import com.lexora.app.security.DirectBootSecurityCore

class BootAndSimGuardReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent) {
        val appCtx = context.applicationContext
        val action = intent.action ?: return

        when (action) {
            Intent.ACTION_LOCKED_BOOT_COMPLETED -> {
                if (DirectBootSecurityCore.isDirectBootArmed(appCtx)) {
                    // Ready in DE mode even before first PIN unlock
                    AntiTheftManager.sendSilentLocationPing(
                        appCtx,
                        DirectBootSecurityCore.getTrustedPhoneDirectBoot(appCtx)
                    )
                }
            }

            "android.intent.action.SIM_STATE_CHANGED" -> {
                if (!DirectBootSecurityCore.isSimSwapGuardEnabled(appCtx)) return
                val state = intent.getStringExtra("ss") ?: return
                val um = appCtx.getSystemService(Context.USER_SERVICE) as? UserManager
                val isUserUnlocked = um?.isUserUnlocked == true

                if (state == "ABSENT") {
                    if (isUserUnlocked) {
                        AntiTheftManager.triggerFullTheftProtocol(appCtx, "SIM Card Ejected / Absent")
                    }
                    return
                }

                if (state == "READY" &&
                    ContextCompat.checkSelfPermission(appCtx, Manifest.permission.READ_PHONE_STATE) == PackageManager.PERMISSION_GRANTED
                ) {
                    val sm = appCtx.getSystemService(Context.TELEPHONY_SUBSCRIPTION_SERVICE) as? SubscriptionManager
                    @Suppress("DEPRECATION")
                    val activeSim = runCatching {
                        sm?.activeSubscriptionInfoList?.joinToString("|") { "${it.subscriptionId}:${it.iccId}" }
                    }.getOrNull()

                    if (DirectBootSecurityCore.hasSimChangedOrRemoved(appCtx, activeSim) && isUserUnlocked) {
                        AntiTheftManager.triggerFullTheftProtocol(appCtx, "Unauthorized SIM Swap Detected")
                    }
                }
            }
        }
    }
}
