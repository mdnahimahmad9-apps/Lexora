package com.lexora.app.receiver

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.UserManager
import android.provider.Telephony
import com.lexora.app.data.LexoraPrefs
import com.lexora.app.security.AntiTheftManager
import com.lexora.app.security.DirectBootSecurityCore
import java.util.Locale
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong

class AntiTheftSmsReceiver : BroadcastReceiver() {

    companion object {
        private const val LOCKOUT_WINDOW_MS = 10 * 60_000L
        private const val LOCKOUT_DURATION_MS = 15 * 60_000L
        private const val MAX_UNAUTHORIZED_ATTEMPTS = 3

        private val failedCount = AtomicInteger(0)
        private val firstFailAtMs = AtomicLong(0L)
        private val lockoutUntilMs = AtomicLong(0L)
        private val validSuffixes = setOf("STOP", "LOC", "LOCK", "STATUS", "RING", "SAY")
    }

    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != Telephony.Sms.Intents.SMS_RECEIVED_ACTION) return

        val appCtx = context.applicationContext
        val messages = runCatching { Telephony.Sms.Intents.getMessagesFromIntent(intent) }
            .getOrNull() ?: return

        val um = appCtx.getSystemService(Context.USER_SERVICE) as? UserManager
        val isUnlocked = um?.isUserUnlocked != false

        if (!isUnlocked) {
            handleDirectBootMessages(appCtx, messages)
            return
        }

        val prefs = LexoraPrefs(appCtx)
        DirectBootSecurityCore.syncFromUserUnlockedPrefs(appCtx, prefs)

        val secret = prefs.antiTheftSecretCode.trim()
        if (secret.length < 4) return

        val now = System.currentTimeMillis()
        for (sms in messages) {
            val body = sms.messageBody?.trim() ?: continue
            if (body.isEmpty() || !body.contains(secret, ignoreCase = true)) continue

            val sender = sms.originatingAddress?.trim().orEmpty().ifBlank { "Unknown" }

            if (now < lockoutUntilMs.get()) {
                prefs.appendSecurityEvent(
                    "SMS_LOCKOUT_BLOCKED",
                    "Blocked SMS command during active 15m brute-force lockout ($sender)"
                )
                return
            }

            if (prefs.trustedOnlySmsCommands && !isTrustedSender(sender, prefs.trustedPhoneNumber)) {
                recordUnauthorizedAttempt(prefs, sender, now)
                continue
            }

            failedCount.set(0)

            val safeControlToken = Regex("(^|\\s)${Regex.escape(secret)}(_[A-Z]+)?(\\s|$)", RegexOption.IGNORE_CASE)
            if (!safeControlToken.containsMatchIn(body) &&
                !body.contains("${secret}_", ignoreCase = true) &&
                !body.equals(secret, ignoreCase = true)
            ) {
                continue
            }

            when {
                body.contains("${secret}_STOP", ignoreCase = true) -> {
                    prefs.appendSecurityEvent("SMS_STOP", "Siren stopped by $sender")
                    AntiTheftManager.stopSiren(appCtx)
                    break
                }
                prefs.antiTheftSilentPingEnabled && body.contains("${secret}_LOC", ignoreCase = true) -> {
                    AntiTheftManager.sendSilentLocationPing(appCtx, sender)
                    break
                }
                prefs.antiTheftRemoteLockEnabled && body.contains("${secret}_LOCK", ignoreCase = true) -> {
                    AntiTheftManager.lockDeviceNow(appCtx)
                    break
                }
                body.contains("${secret}_STATUS", ignoreCase = true) -> {
                    AntiTheftManager.sendStatusReportSms(appCtx, sender)
                    break
                }
                prefs.antiTheftRemoteRingEnabled && body.contains("${secret}_RING", ignoreCase = true) -> {
                    AntiTheftManager.ringFindMyPhone(appCtx)
                    break
                }
                prefs.antiTheftRemoteShoutEnabled && body.contains("${secret}_SAY", ignoreCase = true) -> {
                    val idx = body.indexOf("${secret}_SAY", ignoreCase = true)
                    val shoutMsg = body.substring(idx + "${secret}_SAY".length)
                        .replace(Regex("[\\p{Cntrl}]"), " ")
                        .trim()
                        .take(220)
                    AntiTheftManager.triggerRemoteShout(appCtx, shoutMsg)
                    break
                }
                prefs.antiTheftSmsEnabled -> {
                    AntiTheftManager.triggerFullTheftProtocol(appCtx, "Secret SMS from $sender")
                    break
                }
            }
        }
    }

    private fun handleDirectBootMessages(
        appCtx: Context,
        messages: Array<android.telephony.SmsMessage>
    ) {
        if (!DirectBootSecurityCore.isDirectBootArmed(appCtx)) return
        val now = System.currentTimeMillis()
        if (now < lockoutUntilMs.get()) return

        val trustedPhone = DirectBootSecurityCore.getTrustedPhoneDirectBoot(appCtx)

        for (sms in messages) {
            val body = sms.messageBody?.trim() ?: continue
            if (body.isEmpty()) continue
            val sender = sms.originatingAddress?.trim().orEmpty().ifBlank { "Unknown" }

            val tokens = body.split(Regex("\\s+")).filter { it.isNotEmpty() }
            var matchedCmd: String? = null
            var shoutPayload = ""

            for ((idx, tok) in tokens.withIndex()) {
                val under = tok.lastIndexOf('_')
                if (under > 0 && under < tok.lastIndex) {
                    val prefix = tok.substring(0, under)
                    val suffix = tok.substring(under + 1).uppercase(Locale.ENGLISH)
                    if (suffix in validSuffixes && DirectBootSecurityCore.verifySecretConstantTime(appCtx, prefix)) {
                        matchedCmd = suffix
                        if (suffix == "SAY" && idx + 1 < tokens.size) {
                            shoutPayload = tokens.drop(idx + 1).joinToString(" ").take(220)
                        }
                        break
                    }
                } else if (DirectBootSecurityCore.verifySecretConstantTime(appCtx, tok)) {
                    matchedCmd = "FULL"
                    break
                }
            }

            if (matchedCmd == null) continue

            if (trustedPhone.isNotEmpty() && !isTrustedSender(sender, trustedPhone)) {
                val prev = firstFailAtMs.get()
                if (now - prev > LOCKOUT_WINDOW_MS) {
                    firstFailAtMs.set(now)
                    failedCount.set(1)
                } else if (failedCount.incrementAndGet() >= MAX_UNAUTHORIZED_ATTEMPTS) {
                    lockoutUntilMs.set(now + LOCKOUT_DURATION_MS)
                    failedCount.set(0)
                    return
                }
                continue
            }

            failedCount.set(0)
            AntiTheftManager.executeDirectBootCommand(
                context = appCtx,
                command = matchedCmd,
                sender = sender,
                trustedFallback = trustedPhone,
                shoutMessage = shoutPayload
            )
            break
        }
    }

    private fun isTrustedSender(sender: String, trustedNumber: String): Boolean {
        val trustedDigits = trustedNumber.filter { it.isDigit() }
        val senderDigits = sender.filter { it.isDigit() }
        if (trustedDigits.length < 7 || senderDigits.length < 7) return false
        val compareLen = minOf(trustedDigits.length, senderDigits.length, 10)
        return senderDigits.takeLast(compareLen) == trustedDigits.takeLast(compareLen)
    }

    private fun recordUnauthorizedAttempt(prefs: LexoraPrefs, sender: String, now: Long) {
        val prevWindowStart = firstFailAtMs.get()
        if (now - prevWindowStart > LOCKOUT_WINDOW_MS) {
            firstFailAtMs.set(now)
            failedCount.set(1)
        } else if (failedCount.incrementAndGet() >= MAX_UNAUTHORIZED_ATTEMPTS) {
            lockoutUntilMs.set(now + LOCKOUT_DURATION_MS)
            failedCount.set(0)
            prefs.appendSecurityEvent(
                "SMS_BRUTEFORCE_LOCKOUT",
                "3 unauthorized SMS attempts! Locked untrusted SMS for 15m (last: $sender)"
            )
            return
        }
        prefs.appendSecurityEvent("SMS_REJECTED", "Unauthorized command attempt from $sender")
    }
}
