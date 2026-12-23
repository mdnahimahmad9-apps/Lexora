package com.lexora.app.security

import android.content.Context
import com.lexora.app.data.LexoraPrefs
import java.security.MessageDigest

/**
 * Stores anti-theft trigger rules inside Device-Encrypted (DE) storage so SMS commands
 * and boot/SIM-swap traps still operate BEFORE the first PIN unlock after a reboot.
 * The secret code is stored only as a salted SHA-256 digest (constant-time verified).
 */
object DirectBootSecurityCore {

    private const val DE_PREFS_NAME = "lexora_direct_boot_guard_v1"
    private const val KEY_ARMED_DE = "de_antitheft_armed"
    private const val KEY_TRUSTED_PHONE_ENC = "de_trusted_phone_enc"
    private const val KEY_SECRET_HASH = "de_secret_sha256"
    private const val KEY_SIM_SERIAL_HASH = "de_sim_iccid_sha256"
    private const val KEY_SIM_GUARD_ON = "de_sim_guard_on"

    private fun dePrefs(context: Context) =
        context.applicationContext.createDeviceProtectedStorageContext()
            .getSharedPreferences(DE_PREFS_NAME, Context.MODE_PRIVATE)

    fun syncFromUserUnlockedPrefs(context: Context, prefs: LexoraPrefs) {
        val appCtx = context.applicationContext
        val sp = dePrefs(appCtx)
        val secret = prefs.antiTheftSecretCode.trim()
        val phone = prefs.trustedPhoneNumber.trim()
        val anyArmed = prefs.antiTheftSmsEnabled ||
            prefs.antiTheftRemoteLockEnabled ||
            prefs.antiTheftRemoteRingEnabled ||
            prefs.antiTheftSilentPingEnabled

        val encPhone = if (phone.isNotEmpty()) {
            LexoraHardwareCrypto.encrypt(appCtx.createDeviceProtectedStorageContext(), phone)
        } else ""

        sp.edit()
            .putBoolean(KEY_ARMED_DE, anyArmed)
            .putString(KEY_TRUSTED_PHONE_ENC, encPhone)
            .putString(KEY_SECRET_HASH, if (secret.length >= 4) sha256Hex("LEXORA_DE::$secret") else "")
            .apply()
    }

    fun isDirectBootArmed(context: Context): Boolean =
        dePrefs(context).getBoolean(KEY_ARMED_DE, false)

    fun verifySecretConstantTime(context: Context, candidateSecret: String): Boolean {
        val storedHex = dePrefs(context).getString(KEY_SECRET_HASH, "").orEmpty()
        if (storedHex.isEmpty() || candidateSecret.length < 4) return false
        val candHex = sha256Hex("LEXORA_DE::${candidateSecret.trim()}")
        return MessageDigest.isEqual(storedHex.toByteArray(Charsets.UTF_8), candHex.toByteArray(Charsets.UTF_8))
    }

    fun isSimSwapGuardEnabled(context: Context): Boolean =
        dePrefs(context).getBoolean(KEY_SIM_GUARD_ON, false)

    fun setSimSwapGuardEnabled(context: Context, enabled: Boolean, currentSimId: String?) {
        val sp = dePrefs(context)
        val hash = if (!currentSimId.isNullOrBlank()) sha256Hex("SIM::$currentSimId") else ""
        sp.edit()
            .putBoolean(KEY_SIM_GUARD_ON, enabled)
            .apply {
                if (enabled && hash.isNotEmpty()) putString(KEY_SIM_SERIAL_HASH, hash)
            }
            .apply()
    }

    fun hasSimChangedOrRemoved(context: Context, activeSimId: String?): Boolean {
        if (!isSimSwapGuardEnabled(context)) return false
        val savedHash = dePrefs(context).getString(KEY_SIM_SERIAL_HASH, "").orEmpty()
        if (savedHash.isEmpty()) return false
        if (activeSimId.isNullOrBlank()) return true
        val currentHash = sha256Hex("SIM::$activeSimId")
        return !MessageDigest.isEqual(savedHash.toByteArray(Charsets.UTF_8), currentHash.toByteArray(Charsets.UTF_8))
    }

    fun getTrustedPhoneDirectBoot(context: Context): String {
        val deCtx = context.applicationContext.createDeviceProtectedStorageContext()
        val enc = dePrefs(deCtx).getString(KEY_TRUSTED_PHONE_ENC, "").orEmpty()
        if (enc.isEmpty()) return ""
        return LexoraHardwareCrypto.decrypt(deCtx, enc)
    }

    private fun sha256Hex(input: String): String {
        val digest = MessageDigest.getInstance("SHA-256").digest(input.toByteArray(Charsets.UTF_8))
        return digest.joinToString("") { "%02x".format(it) }
    }
}
