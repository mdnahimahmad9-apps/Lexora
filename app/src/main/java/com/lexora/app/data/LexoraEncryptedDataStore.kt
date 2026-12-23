package com.lexora.app.data

import android.content.Context
import android.content.SharedPreferences
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.doublePreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import com.lexora.app.security.LexoraHardwareCrypto
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map

private val Context.lexoraSecureDataStore: DataStore<Preferences> by preferencesDataStore(
    name = "lexora_apex_encrypted_ds"
)

object LexoraEncryptedDataStore {

    private val KEY_MIGRATED = booleanPreferencesKey("ds_migrated_v1")
    private val KEY_TRUSTED_PHONE_ENC = stringPreferencesKey("ds_trusted_phone_enc")
    private val KEY_SECRET_CODE_ENC = stringPreferencesKey("ds_secret_code_enc")
    private val KEY_THEME = stringPreferencesKey("ds_luxury_theme")
    private val KEY_OLED_BLACK = booleanPreferencesKey("ds_oled_black")
    private val KEY_APP_LANG = stringPreferencesKey("ds_app_lang")
    private val KEY_BIOMETRIC_LOCK = booleanPreferencesKey("ds_biometric_lock")
    private val KEY_STEALTH_MODE = booleanPreferencesKey("ds_stealth_mode")
    private val KEY_DAILY_BUDGET = doublePreferencesKey("ds_daily_budget")
    private val KEY_LOG_RETENTION_DAYS = intPreferencesKey("ds_log_retention_days")

    suspend fun syncFromLegacyIfNeeded(context: Context, legacySp: SharedPreferences) {
        val appCtx = context.applicationContext
        val ds = appCtx.lexoraSecureDataStore
        val alreadyMigrated = ds.data.map { it[KEY_MIGRATED] == true }.first()
        if (alreadyMigrated) return

        val prefs = LexoraPrefs(appCtx)
        ds.edit { p ->
            p[KEY_MIGRATED] = true
            p[KEY_TRUSTED_PHONE_ENC] = LexoraHardwareCrypto.encrypt(appCtx, prefs.trustedPhoneNumber)
            p[KEY_SECRET_CODE_ENC] = LexoraHardwareCrypto.encrypt(appCtx, prefs.antiTheftSecretCode)
            p[KEY_THEME] = prefs.luxuryTheme.name
            p[KEY_OLED_BLACK] = prefs.oledPureBlack
            p[KEY_APP_LANG] = prefs.appLanguage
            p[KEY_BIOMETRIC_LOCK] = prefs.biometricLockEnabled
            p[KEY_STEALTH_MODE] = prefs.stealthDisguiseMode
            p[KEY_DAILY_BUDGET] = prefs.dailySpendBudgetLimit
            p[KEY_LOG_RETENTION_DAYS] = prefs.logRetentionDays
        }
        // Keep legacy flag synced cleanly
        legacySp.edit().putBoolean("ds_synced_once", true).apply()
    }

    fun observeTrustedPhone(context: Context): Flow<String> {
        val appCtx = context.applicationContext
        return appCtx.lexoraSecureDataStore.data.map { prefs ->
            val enc = prefs[KEY_TRUSTED_PHONE_ENC].orEmpty()
            if (enc.isEmpty()) "" else LexoraHardwareCrypto.decrypt(appCtx, enc)
        }
    }

    suspend fun saveTrustedPhone(context: Context, phone: String) {
        val appCtx = context.applicationContext
        val enc = if (phone.isEmpty()) "" else LexoraHardwareCrypto.encrypt(appCtx, phone)
        appCtx.lexoraSecureDataStore.edit { it[KEY_TRUSTED_PHONE_ENC] = enc }
    }

    fun observeSecretCode(context: Context): Flow<String> {
        val appCtx = context.applicationContext
        return appCtx.lexoraSecureDataStore.data.map { prefs ->
            val enc = prefs[KEY_SECRET_CODE_ENC].orEmpty()
            if (enc.isEmpty()) "#LEXORA99" else LexoraHardwareCrypto.decrypt(appCtx, enc).ifBlank { "#LEXORA99" }
        }
    }

    suspend fun saveSecretCode(context: Context, code: String) {
        val appCtx = context.applicationContext
        val enc = if (code.isEmpty()) "" else LexoraHardwareCrypto.encrypt(appCtx, code)
        appCtx.lexoraSecureDataStore.edit { it[KEY_SECRET_CODE_ENC] = enc }
    }

    fun observeTheme(context: Context): Flow<LuxuryTheme> =
        context.applicationContext.lexoraSecureDataStore.data.map { prefs ->
            runCatching {
                LuxuryTheme.valueOf(prefs[KEY_THEME] ?: LuxuryTheme.SOLAR_EMBER.name)
            }.getOrDefault(LuxuryTheme.SOLAR_EMBER)
        }

    suspend fun saveTheme(context: Context, theme: LuxuryTheme) {
        context.applicationContext.lexoraSecureDataStore.edit { it[KEY_THEME] = theme.name }
    }

    fun observeOledPureBlack(context: Context): Flow<Boolean> =
        context.applicationContext.lexoraSecureDataStore.data.map { it[KEY_OLED_BLACK] ?: false }

    suspend fun saveOledPureBlack(context: Context, enabled: Boolean) {
        context.applicationContext.lexoraSecureDataStore.edit { it[KEY_OLED_BLACK] = enabled }
    }

    fun observeAppLanguage(context: Context): Flow<String> =
        context.applicationContext.lexoraSecureDataStore.data.map { it[KEY_APP_LANG] ?: "bn" }

    suspend fun saveAppLanguage(context: Context, lang: String) {
        context.applicationContext.lexoraSecureDataStore.edit { it[KEY_APP_LANG] = lang }
    }

    fun observeDailyBudget(context: Context): Flow<Double> =
        context.applicationContext.lexoraSecureDataStore.data.map { it[KEY_DAILY_BUDGET] ?: 0.0 }

    suspend fun saveDailyBudget(context: Context, limit: Double) {
        context.applicationContext.lexoraSecureDataStore.edit { it[KEY_DAILY_BUDGET] = limit.coerceAtLeast(0.0) }
    }
}
