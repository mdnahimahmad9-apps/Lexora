package com.lexora.app.security

import android.app.KeyguardManager
import android.content.Context
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.os.Build
import android.os.Debug
import android.provider.Settings
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyPermanentlyInvalidatedException
import android.security.keystore.KeyProperties
import android.util.Base64
import com.google.crypto.tink.Aead
import com.google.crypto.tink.KeyTemplates
import com.google.crypto.tink.RegistryConfiguration
import com.google.crypto.tink.aead.AeadConfig
import com.google.crypto.tink.integration.android.AndroidKeysetManager
import java.security.KeyStore
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Arrays
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.PBEKeySpec
import javax.crypto.spec.SecretKeySpec

data class SecurityPosture(
    val isStrongBoxSupported: Boolean,
    val isDeviceSecure: Boolean,
    val isDebuggerAttached: Boolean,
    val isAdbEnabled: Boolean,
    val isDebuggableBuild: Boolean,
    val signingCertSha256: String,
    val isTinkAeadActive: Boolean = false
)

object LexoraHardwareCrypto {

    private const val ANDROID_KEYSTORE = "AndroidKeyStore"
    private const val KEY_ALIAS = "lexora_singularity_vault_key_v1"
    private const val KEY_ALIAS_BIOMETRIC = "lexora_apex_bio_gate_key_v1"
    private const val VAULT_PREFS = "lexora_hw_key_vault"
    private const val KEY_WRAPPED_DB_PASS = "wrapped_sqlcipher_pass_v1"

    private const val TINK_KEYSET_CE = "lexora_tink_keyset_ce_v1"
    private const val TINK_PREFS_CE = "lexora_tink_keyset_prefs_ce"
    private const val TINK_MASTER_CE = "android-keystore://lexora_tink_master_ce_v1"

    private const val TINK_KEYSET_DE = "lexora_tink_keyset_de_v1"
    private const val TINK_PREFS_DE = "lexora_tink_keyset_prefs_de"
    private const val TINK_MASTER_DE = "android-keystore://lexora_tink_master_de_v1"

    private const val TRANSFORMATION = "AES/GCM/NoPadding"
    private const val PREFIX_TINK = "TINK_V1:"
    private const val PREFIX_LEGACY = "ENC_V1:"
    private const val BACKUP_PREFIX_V1 = "LEXORA_ENC_V1:"
    private const val BACKUP_PREFIX_V2 = "LEXORA_ENC_V2:"
    private const val PBKDF2_ITERATIONS_V1 = 60_000
    private const val PBKDF2_ITERATIONS_V2 = 120_000

    private val TINK_MAGIC = byteArrayOf('A'.code.toByte(), 'T'.code.toByte(), 'N'.code.toByte(), 'K'.code.toByte())
    private val LEGACY_MAGIC = byteArrayOf('A'.code.toByte(), 'E'.code.toByte(), 'N'.code.toByte(), 'C'.code.toByte())
    private val AD_STRING = "com.lexora.app:str_v1".toByteArray(Charsets.UTF_8)
    private val AD_BINARY = "com.lexora.app:bin_v1".toByteArray(Charsets.UTF_8)
    private val BIO_CHALLENGE = "LEXORA_TEE_GATE_VERIFY".toByteArray(Charsets.UTF_8)

    @Volatile private var cachedLegacyKey: SecretKey? = null
    @Volatile private var cachedTinkCe: Aead? = null
    @Volatile private var cachedTinkDe: Aead? = null
    @Volatile private var tinkRegistered = false

    fun encrypt(context: Context, plainText: String): String {
        if (plainText.isEmpty()) return ""
        if (plainText.startsWith(PREFIX_TINK) || plainText.startsWith(PREFIX_LEGACY)) return plainText

        val plainBytes = plainText.toByteArray(Charsets.UTF_8)
        try {
            val aead = getOrCreateTinkAead(context)
            if (aead != null) {
                val cipherBytes = runCatching { aead.encrypt(plainBytes, AD_STRING) }.getOrNull()
                if (cipherBytes != null) {
                    return "$PREFIX_TINK${Base64.encodeToString(cipherBytes, Base64.NO_WRAP)}"
                }
            }
            return encryptLegacyString(context, plainBytes, plainText)
        } finally {
            zeroize(plainBytes)
        }
    }

    fun decrypt(context: Context, storedText: String): String {
        if (storedText.isEmpty()) return ""
        if (storedText.startsWith(PREFIX_TINK)) {
            return runCatching {
                val aead = getOrCreateTinkAead(context) ?: return ""
                val cipherBytes = Base64.decode(storedText.removePrefix(PREFIX_TINK), Base64.NO_WRAP)
                val plainBytes = aead.decrypt(cipherBytes, AD_STRING)
                try {
                    String(plainBytes, Charsets.UTF_8)
                } finally {
                    zeroize(plainBytes)
                }
            }.getOrDefault("")
        }
        if (storedText.startsWith(PREFIX_LEGACY)) {
            return decryptLegacyString(context, storedText)
        }
        return storedText
    }

    fun encryptBytes(context: Context, plainBytes: ByteArray): ByteArray? {
        if (plainBytes.isEmpty()) return null
        val aead = getOrCreateTinkAead(context)
        if (aead != null) {
            val cipher = runCatching { aead.encrypt(plainBytes, AD_BINARY) }.getOrNull()
            if (cipher != null) {
                return ByteArray(TINK_MAGIC.size + cipher.size).apply {
                    System.arraycopy(TINK_MAGIC, 0, this, 0, TINK_MAGIC.size)
                    System.arraycopy(cipher, 0, this, TINK_MAGIC.size, cipher.size)
                }
            }
        }
        return encryptLegacyBytes(context, plainBytes)
    }

    fun decryptBytes(context: Context, blob: ByteArray): ByteArray? {
        if (blob.size > TINK_MAGIC.size && matchesHeader(blob, TINK_MAGIC)) {
            return runCatching {
                val aead = getOrCreateTinkAead(context) ?: return null
                val cipherBytes = blob.copyOfRange(TINK_MAGIC.size, blob.size)
                aead.decrypt(cipherBytes, AD_BINARY)
            }.getOrNull()
        }
        if (blob.size > LEGACY_MAGIC.size + 12 && matchesHeader(blob, LEGACY_MAGIC)) {
            return decryptLegacyBytes(context, blob)
        }
        return null
    }

    @Synchronized
    fun getOrCreateSqlCipherPassphrase(context: Context): ByteArray {
        val appCtx = context.applicationContext
        val prefs = appCtx.getSharedPreferences(VAULT_PREFS, Context.MODE_PRIVATE)
        val existingWrapped = prefs.getString(KEY_WRAPPED_DB_PASS, null)
        if (!existingWrapped.isNullOrBlank()) {
            val unwrappedB64 = decrypt(appCtx, existingWrapped)
            if (unwrappedB64.isNotBlank()) {
                val decoded = runCatching { Base64.decode(unwrappedB64, Base64.NO_WRAP) }.getOrNull()
                if (decoded != null && decoded.size >= 32) {
                    return decoded
                }
            }
        }

        val freshKey = ByteArray(32).also { SecureRandom().nextBytes(it) }
        val b64 = Base64.encodeToString(freshKey, Base64.NO_WRAP)
        val wrapped = encrypt(appCtx, b64)
        if (wrapped.startsWith(PREFIX_TINK) || wrapped.startsWith(PREFIX_LEGACY)) {
            prefs.edit().putString(KEY_WRAPPED_DB_PASS, wrapped).apply()
        }
        return freshKey
    }

    fun createBiometricUnlockCipher(context: Context): Cipher? {
        val appCtx = context.applicationContext
        val km = appCtx.getSystemService(Context.KEYGUARD_SERVICE) as? KeyguardManager
        if (km?.isDeviceSecure != true) return null

        return runCatching {
            val key = getOrCreateBiometricKey(appCtx) ?: return null
            val cipher = Cipher.getInstance(TRANSFORMATION)
            try {
                cipher.init(Cipher.ENCRYPT_MODE, key)
            } catch (_: KeyPermanentlyInvalidatedException) {
                deleteKeyAlias(KEY_ALIAS_BIOMETRIC)
                val fresh = getOrCreateBiometricKey(appCtx) ?: return null
                cipher.init(Cipher.ENCRYPT_MODE, fresh)
            }
            cipher
        }.getOrNull()
    }

    fun verifyBiometricCryptoResult(unlockedCipher: Cipher?): Boolean {
        if (unlockedCipher == null) return false
        return runCatching {
            val out = unlockedCipher.doFinal(BIO_CHALLENGE)
            out != null && out.isNotEmpty()
        }.getOrDefault(false)
    }

    fun encryptWithPassword(plainText: String, password: String): String {
        val salt = ByteArray(16).also { SecureRandom().nextBytes(it) }
        val iv = ByteArray(12).also { SecureRandom().nextBytes(it) }
        val passChars = password.toCharArray()
        val key = try {
            derivePasswordKey(passChars, salt, PBKDF2_ITERATIONS_V2)
        } finally {
            zeroize(passChars)
        }
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.ENCRYPT_MODE, key, GCMParameterSpec(128, iv))
        val plainBytes = plainText.toByteArray(Charsets.UTF_8)
        val cipherBytes = try {
            cipher.doFinal(plainBytes)
        } finally {
            zeroize(plainBytes)
        }
        val sB64 = Base64.encodeToString(salt, Base64.NO_WRAP)
        val iB64 = Base64.encodeToString(iv, Base64.NO_WRAP)
        val dB64 = Base64.encodeToString(cipherBytes, Base64.NO_WRAP)
        return "$BACKUP_PREFIX_V2$sB64:$iB64:$dB64"
    }

    fun decryptWithPassword(payloadText: String, password: String): String? {
        val trimmed = payloadText.trim()
        val (prefix, iterations) = when {
            trimmed.startsWith(BACKUP_PREFIX_V2) -> BACKUP_PREFIX_V2 to PBKDF2_ITERATIONS_V2
            trimmed.startsWith(BACKUP_PREFIX_V1) -> BACKUP_PREFIX_V1 to PBKDF2_ITERATIONS_V1
            else -> return null
        }
        return runCatching {
            val parts = trimmed.removePrefix(prefix).split(":")
            if (parts.size != 3) return null
            val salt = Base64.decode(parts[0], Base64.NO_WRAP)
            val iv = Base64.decode(parts[1], Base64.NO_WRAP)
            val cipherBytes = Base64.decode(parts[2], Base64.NO_WRAP)
            val passChars = password.toCharArray()
            val key = try {
                derivePasswordKey(passChars, salt, iterations)
            } finally {
                zeroize(passChars)
            }
            val cipher = Cipher.getInstance(TRANSFORMATION)
            cipher.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(128, iv))
            val plainBytes = cipher.doFinal(cipherBytes)
            try {
                String(plainBytes, Charsets.UTF_8)
            } finally {
                zeroize(plainBytes)
            }
        }.getOrNull()
    }

    fun isEncryptedBackupPayload(raw: String): Boolean {
        val t = raw.trim()
        return t.startsWith(BACKUP_PREFIX_V2) || t.startsWith(BACKUP_PREFIX_V1)
    }

    fun inspectSecurityPosture(context: Context): SecurityPosture {
        val appCtx = context.applicationContext
        val strongBox = appCtx.packageManager.hasSystemFeature(PackageManager.FEATURE_STRONGBOX_KEYSTORE)
        val km = appCtx.getSystemService(Context.KEYGUARD_SERVICE) as? KeyguardManager
        val isSecure = km?.isDeviceSecure == true
        val debugger = Debug.isDebuggerConnected() || Debug.waitingForDebugger()
        val adbOn = runCatching {
            Settings.Global.getInt(appCtx.contentResolver, Settings.Global.ADB_ENABLED, 0) != 0
        }.getOrDefault(false)
        val isDebuggable = (appCtx.applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE) != 0
        val certSha = readSigningCertSha256(appCtx)
        val tinkOk = getOrCreateTinkAead(appCtx) != null

        return SecurityPosture(
            isStrongBoxSupported = strongBox,
            isDeviceSecure = isSecure,
            isDebuggerAttached = debugger,
            isAdbEnabled = adbOn,
            isDebuggableBuild = isDebuggable,
            signingCertSha256 = certSha,
            isTinkAeadActive = tinkOk
        )
    }

    fun zeroize(bytes: ByteArray?) {
        if (bytes != null) Arrays.fill(bytes, 0.toByte())
    }

    fun zeroize(chars: CharArray?) {
        if (chars != null) Arrays.fill(chars, '\u0000')
    }

    @Synchronized
    private fun getOrCreateTinkAead(context: Context): Aead? {
        val isDe = context.isDeviceProtectedStorage
        if (isDe) {
            cachedTinkDe?.let { return it }
        } else {
            cachedTinkCe?.let { return it }
        }

        return runCatching {
            if (!tinkRegistered) {
                AeadConfig.register()
                tinkRegistered = true
            }
            val keysetName = if (isDe) TINK_KEYSET_DE else TINK_KEYSET_CE
            val prefFile = if (isDe) TINK_PREFS_DE else TINK_PREFS_CE
            val masterUri = if (isDe) TINK_MASTER_DE else TINK_MASTER_CE
            val targetCtx = if (isDe) context else context.applicationContext

            val handle = AndroidKeysetManager.Builder()
                .withSharedPref(targetCtx, keysetName, prefFile)
                .withKeyTemplate(KeyTemplates.get("AES256_GCM"))
                .withMasterKeyUri(masterUri)
                .build()
                .keysetHandle

            val aead = handle.getPrimitive(RegistryConfiguration.get(), Aead::class.java)
            if (isDe) cachedTinkDe = aead else cachedTinkCe = aead
            aead
        }.getOrNull()
    }

    private fun encryptLegacyString(context: Context, plainBytes: ByteArray, fallbackText: String): String =
        runCatching {
            val key = getOrCreateLegacyKey(context) ?: return fallbackText
            val cipher = Cipher.getInstance(TRANSFORMATION)
            cipher.init(Cipher.ENCRYPT_MODE, key)
            val ivB64 = Base64.encodeToString(cipher.iv, Base64.NO_WRAP)
            val dataB64 = Base64.encodeToString(cipher.doFinal(plainBytes), Base64.NO_WRAP)
            "$PREFIX_LEGACY$ivB64:$dataB64"
        }.getOrDefault(fallbackText)

    private fun decryptLegacyString(context: Context, storedText: String): String =
        runCatching {
            val payload = storedText.removePrefix(PREFIX_LEGACY)
            val sep = payload.indexOf(':')
            if (sep <= 0) return ""
            val iv = Base64.decode(payload.substring(0, sep), Base64.NO_WRAP)
            val cipherBytes = Base64.decode(payload.substring(sep + 1), Base64.NO_WRAP)
            val key = getOrCreateLegacyKey(context) ?: return ""
            val cipher = Cipher.getInstance(TRANSFORMATION)
            cipher.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(128, iv))
            val plainBytes = cipher.doFinal(cipherBytes)
            try {
                String(plainBytes, Charsets.UTF_8)
            } finally {
                zeroize(plainBytes)
            }
        }.getOrDefault("")

    private fun encryptLegacyBytes(context: Context, plainBytes: ByteArray): ByteArray? =
        runCatching {
            val key = getOrCreateLegacyKey(context) ?: return null
            val cipher = Cipher.getInstance(TRANSFORMATION)
            cipher.init(Cipher.ENCRYPT_MODE, key)
            val iv = cipher.iv
            if (iv.size != 12) return null
            val cipherBytes = cipher.doFinal(plainBytes)
            ByteArray(LEGACY_MAGIC.size + 12 + cipherBytes.size).apply {
                System.arraycopy(LEGACY_MAGIC, 0, this, 0, LEGACY_MAGIC.size)
                System.arraycopy(iv, 0, this, LEGACY_MAGIC.size, 12)
                System.arraycopy(cipherBytes, 0, this, LEGACY_MAGIC.size + 12, cipherBytes.size)
            }
        }.getOrNull()

    private fun decryptLegacyBytes(context: Context, blob: ByteArray): ByteArray? {
        val headerLen = LEGACY_MAGIC.size + 12
        return runCatching {
            val iv = blob.copyOfRange(LEGACY_MAGIC.size, headerLen)
            val cipherBytes = blob.copyOfRange(headerLen, blob.size)
            val key = getOrCreateLegacyKey(context) ?: return null
            val cipher = Cipher.getInstance(TRANSFORMATION)
            cipher.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(128, iv))
            cipher.doFinal(cipherBytes)
        }.getOrNull()
    }

    private fun matchesHeader(blob: ByteArray, magic: ByteArray): Boolean {
        for (i in magic.indices) {
            if (blob[i] != magic[i]) return false
        }
        return true
    }

    private fun readSigningCertSha256(context: Context): String = runCatching {
        val pm = context.packageManager
        val pkgInfo = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            pm.getPackageInfo(
                context.packageName,
                PackageManager.PackageInfoFlags.of(PackageManager.GET_SIGNING_CERTIFICATES.toLong())
            )
        } else {
            @Suppress("DEPRECATION")
            pm.getPackageInfo(context.packageName, PackageManager.GET_SIGNING_CERTIFICATES)
        }
        val sig = pkgInfo.signingInfo?.apkContentsSigners?.firstOrNull()
            ?: pkgInfo.signingInfo?.signingCertificateHistory?.firstOrNull()
            ?: return@runCatching "UNVERIFIED"
        val digest = MessageDigest.getInstance("SHA-256").digest(sig.toByteArray())
        digest.joinToString(":") { String.format("%02X", it) }.take(23)
    }.getOrDefault("UNVERIFIED")

    private fun derivePasswordKey(passChars: CharArray, salt: ByteArray, iterations: Int): SecretKeySpec {
        val factory = SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256")
        val spec = PBEKeySpec(passChars, salt, iterations, 256)
        val encoded = factory.generateSecret(spec).encoded
        return try {
            SecretKeySpec(encoded, "AES")
        } finally {
            zeroize(encoded)
            spec.clearPassword()
        }
    }

    @Synchronized
    private fun getOrCreateLegacyKey(context: Context): SecretKey? {
        cachedLegacyKey?.let { return it }
        return runCatching {
            val ks = KeyStore.getInstance(ANDROID_KEYSTORE).apply { load(null) }
            val existing = ks.getKey(KEY_ALIAS, null) as? SecretKey
            if (existing != null) {
                cachedLegacyKey = existing
                return existing
            }
            val hasStrongBox = context.packageManager.hasSystemFeature(PackageManager.FEATURE_STRONGBOX_KEYSTORE)
            val generated = if (hasStrongBox) {
                runCatching { generateAesKey(KEY_ALIAS, useStrongBox = true, requireUserAuth = false) }
                    .getOrElse { generateAesKey(KEY_ALIAS, useStrongBox = false, requireUserAuth = false) }
            } else {
                generateAesKey(KEY_ALIAS, useStrongBox = false, requireUserAuth = false)
            }
            cachedLegacyKey = generated
            generated
        }.getOrNull()
    }

    @Synchronized
    private fun getOrCreateBiometricKey(context: Context): SecretKey? {
        return runCatching {
            val ks = KeyStore.getInstance(ANDROID_KEYSTORE).apply { load(null) }
            val existing = ks.getKey(KEY_ALIAS_BIOMETRIC, null) as? SecretKey
            if (existing != null) return existing
            val hasStrongBox = context.packageManager.hasSystemFeature(PackageManager.FEATURE_STRONGBOX_KEYSTORE)
            if (hasStrongBox) {
                runCatching { generateAesKey(KEY_ALIAS_BIOMETRIC, useStrongBox = true, requireUserAuth = true) }
                    .getOrElse { generateAesKey(KEY_ALIAS_BIOMETRIC, useStrongBox = false, requireUserAuth = true) }
            } else {
                generateAesKey(KEY_ALIAS_BIOMETRIC, useStrongBox = false, requireUserAuth = true)
            }
        }.getOrNull()
    }

    private fun deleteKeyAlias(alias: String) {
        runCatching {
            val ks = KeyStore.getInstance(ANDROID_KEYSTORE).apply { load(null) }
            if (ks.containsAlias(alias)) ks.deleteEntry(alias)
        }
    }

    private fun generateAesKey(alias: String, useStrongBox: Boolean, requireUserAuth: Boolean): SecretKey {
        val kg = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, ANDROID_KEYSTORE)
        val builder = KeyGenParameterSpec.Builder(
            alias,
            KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT
        )
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
            .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
            .setKeySize(256)
            .setRandomizedEncryptionRequired(true)

        if (requireUserAuth) {
            builder.setUserAuthenticationRequired(true)
            builder.setInvalidatedByBiometricEnrollment(true)
            builder.setUserAuthenticationParameters(
                0,
                KeyProperties.AUTH_BIOMETRIC_STRONG or KeyProperties.AUTH_DEVICE_CREDENTIAL
            )
        }

        if (useStrongBox) {
            builder.setIsStrongBoxBacked(true)
        }
        kg.init(builder.build())
        return kg.generateKey()
    }
}
