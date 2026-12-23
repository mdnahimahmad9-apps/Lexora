package com.lexora.app.engine

import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraManager
import android.os.BatteryManager
import android.os.Build
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlin.math.abs
import kotlin.math.roundToInt

data class HardwarePowerTelemetry(
    val watts: Double = 0.0,
    val voltageMv: Int = 0,
    val currentMa: Int = 0,
    val chargingTierEn: String = "Standby",
    val chargingTierBn: String = "স্ট্যান্ডবাই",
    val remainingMins: Int = -1,
    val looseCableEvents: Int = 0,
    val looseAudioEvents: Int = 0
)

object SamsungHardwareGuard {

    private const val PREFS_NAME = "lexora_samsung_hw_prefs"
    private const val KEY_LOOSE_CABLE = "hw_loose_cable_alert"
    private const val KEY_LOOSE_AUDIO = "hw_loose_audio_alert"
    private const val KEY_CHARGING_WATT = "hw_charging_watt_alert"
    private const val KEY_THERMAL_THROTTLE = "hw_thermal_throttle_alert"

    private val _powerTelemetry = MutableStateFlow(HardwarePowerTelemetry())
    val powerTelemetry: StateFlow<HardwarePowerTelemetry> = _powerTelemetry.asStateFlow()

    private val powerFlipTimestamps = ArrayDeque<Long>(8)
    private val audioFlipTimestamps = ArrayDeque<Long>(8)

    @Volatile private var lastLooseCableAlertMs = 0L
    @Volatile private var lastLooseAudioAlertMs = 0L
    @Volatile private var peakSessionWatts = 0.0
    @Volatile private var sessionConnectedAtMs = 0L
    @Volatile private var throttleWarnedInSession = false

    fun isLooseCableAlertEnabled(context: Context): Boolean =
        context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .getBoolean(KEY_LOOSE_CABLE, true)

    fun setLooseCableAlertEnabled(context: Context, on: Boolean) {
        context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit().putBoolean(KEY_LOOSE_CABLE, on).apply()
    }

    fun isLooseAudioAlertEnabled(context: Context): Boolean =
        context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .getBoolean(KEY_LOOSE_AUDIO, true)

    fun setLooseAudioAlertEnabled(context: Context, on: Boolean) {
        context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit().putBoolean(KEY_LOOSE_AUDIO, on).apply()
    }

    fun isChargingWattAlertEnabled(context: Context): Boolean =
        context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .getBoolean(KEY_CHARGING_WATT, true)

    fun setChargingWattAlertEnabled(context: Context, on: Boolean) {
        context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit().putBoolean(KEY_CHARGING_WATT, on).apply()
    }

    fun isThermalThrottleAlertEnabled(context: Context): Boolean =
        context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .getBoolean(KEY_THERMAL_THROTTLE, true)

    fun setThermalThrottleAlertEnabled(context: Context, on: Boolean) {
        context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit().putBoolean(KEY_THERMAL_THROTTLE, on).apply()
    }

    /**
     * Records a power connect/disconnect edge and returns true if a loose cable flap (>=3 edges in 8s) occurred.
     */
    @Synchronized
    fun recordPowerConnectionEdge(context: Context, connected: Boolean): Boolean {
        val now = System.currentTimeMillis()
        if (connected && powerFlipTimestamps.isEmpty()) {
            sessionConnectedAtMs = now
            peakSessionWatts = 0.0
            throttleWarnedInSession = false
        } else if (!connected && (now - sessionConnectedAtMs) > 10_000L) {
            peakSessionWatts = 0.0
            throttleWarnedInSession = false
        }

        while (powerFlipTimestamps.isNotEmpty() && (now - powerFlipTimestamps.first()) > 8_000L) {
            powerFlipTimestamps.removeFirst()
        }
        powerFlipTimestamps.addLast(now)

        if (!isLooseCableAlertEnabled(context)) return false
        if (powerFlipTimestamps.size >= 3 && (now - lastLooseCableAlertMs) > 20_000L) {
            lastLooseCableAlertMs = now
            powerFlipTimestamps.clear()
            _powerTelemetry.update { it.copy(looseCableEvents = it.looseCableEvents + 1) }
            return true
        }
        return false
    }

    /**
     * Records a headset/BT audio route edge and returns true if loose audio connection (>=3 edges in 8s) occurred.
     */
    @Synchronized
    fun recordAudioRouteEdge(context: Context): Boolean {
        val now = System.currentTimeMillis()
        while (audioFlipTimestamps.isNotEmpty() && (now - audioFlipTimestamps.first()) > 8_000L) {
            audioFlipTimestamps.removeFirst()
        }
        audioFlipTimestamps.addLast(now)

        if (!isLooseAudioAlertEnabled(context)) return false
        if (audioFlipTimestamps.size >= 3 && (now - lastLooseAudioAlertMs) > 20_000L) {
            lastLooseAudioAlertMs = now
            audioFlipTimestamps.clear()
            _powerTelemetry.update { it.copy(looseAudioEvents = it.looseAudioEvents + 1) }
            return true
        }
        return false
    }

    /**
     * Computes live charging wattage (W), speed tier, and remaining minutes.
     */
    fun samplePowerTelemetry(context: Context, batteryIntent: Intent? = null): HardwarePowerTelemetry {
        val appCtx = context.applicationContext
        val bm = appCtx.getSystemService(Context.BATTERY_SERVICE) as BatteryManager
        val intent = batteryIntent ?: appCtx.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))

        val status = intent?.getIntExtra(BatteryManager.EXTRA_STATUS, -1) ?: -1
        val isCharging = status == BatteryManager.BATTERY_STATUS_CHARGING || status == BatteryManager.BATTERY_STATUS_FULL
        val voltageMv = intent?.getIntExtra(BatteryManager.EXTRA_VOLTAGE, 0) ?: 0
        val rawCurrent = bm.getIntProperty(BatteryManager.BATTERY_PROPERTY_CURRENT_NOW)

        // Normalize microamperes (Samsung/Pixel) vs milliamperes (some MediaTek/Xiaomi kernels)
        val absRaw = abs(rawCurrent)
        val currentMa = when {
            absRaw == 0 || absRaw == Int.MIN_VALUE -> 0
            absRaw <= 22_000 -> absRaw
            else -> absRaw / 1000
        }

        val watts = if (isCharging && voltageMv > 0 && currentMa > 0) {
            (currentMa / 1000.0) * (voltageMv / 1000.0)
        } else {
            0.0
        }

        if (watts > peakSessionWatts) {
            peakSessionWatts = watts
        }

        val remMs = if (isCharging) runCatching { bm.computeChargeTimeRemaining() }.getOrDefault(-1L) else -1L
        val remMins = if (remMs > 60_000L) (remMs / 60_000L).toInt() else -1

        val (tierEn, tierBn) = when {
            !isCharging -> "Discharging" to "ডিসচার্জিং"
            watts >= 35.0 -> "Super Fast Charging 2.0" to "সুপার ফাস্ট চার্জিং ২.০"
            watts >= 22.0 -> "Super Fast Charging" to "সুপার ফাস্ট চার্জিং"
            watts >= 14.0 -> "Fast Charging" to "ফাস্ট চার্জিং"
            watts >= 7.5 -> "Normal Charging" to "নরমাল চার্জিং"
            watts > 0.5 -> "Slow Charging" to "স্লো চার্জিং"
            else -> "Charging" to "চার্জিং চলছে"
        }

        val snapshot = HardwarePowerTelemetry(
            watts = watts,
            voltageMv = voltageMv,
            currentMa = currentMa,
            chargingTierEn = tierEn,
            chargingTierBn = tierBn,
            remainingMins = remMins,
            looseCableEvents = _powerTelemetry.value.looseCableEvents,
            looseAudioEvents = _powerTelemetry.value.looseAudioEvents
        )
        _powerTelemetry.value = snapshot
        return snapshot
    }

    fun buildChargingAnnouncement(context: Context): Pair<String, String>? {
        if (!isChargingWattAlertEnabled(context)) return null
        val snap = samplePowerTelemetry(context)
        val w = snap.watts.roundToInt()
        if (w <= 0) return null

        val timeEn = if (snap.remainingMins in 2..480) " About ${snap.remainingMins} minutes to full." else ""
        val timeBn = if (snap.remainingMins in 2..480) " ফুল হতে প্রায় ${snap.remainingMins} মিনিট লাগবে।" else ""

        val en = "${snap.chargingTierEn} at around $w watts.$timeEn"
        val bn = "${snap.chargingTierBn} চলছে, প্রায় $w ওয়াট।$timeBn"
        return en to bn
    }

    fun checkThermalChargingThrottle(context: Context, tempC: Int, batPct: Int, isCharging: Boolean): Pair<String, String>? {
        if (!isCharging || !isThermalThrottleAlertEnabled(context) || throttleWarnedInSession) return null
        val snap = _powerTelemetry.value
        val onChargerSec = (System.currentTimeMillis() - sessionConnectedAtMs) / 1000L
        if (onChargerSec > 30L && tempC >= 41 && batPct < 82 && peakSessionWatts >= 18.0 && snap.watts in 0.5..7.5) {
            throttleWarnedInSession = true
            val en = "Thermal notice: Charging slowed to ${snap.watts.roundToInt()} watts because battery temperature reached $tempC degrees."
            val bn = "থার্মাল সতর্কতা: ফোনের তাপমাত্রা $tempC ডিগ্রি হওয়ায় ফাস্ট চার্জিং স্লো হয়ে ${snap.watts.roundToInt()} ওয়াটে নেমে এসেছে।"
            return en to bn
        }
        return null
    }

    fun getMaxTorchLevels(context: Context): Int {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) return 1
        return runCatching {
            val cm = context.getSystemService(Context.CAMERA_SERVICE) as CameraManager
            val id = cm.cameraIdList.firstOrNull {
                cm.getCameraCharacteristics(it).get(CameraCharacteristics.FLASH_INFO_AVAILABLE) == true
            } ?: return@runCatching 1
            cm.getCameraCharacteristics(id)
                .get(CameraCharacteristics.FLASH_INFO_STRENGTH_MAXIMUM_LEVEL)
                ?: 1
        }.getOrDefault(1)
    }

    fun setTorchStrengthPct(context: Context, pct: Int): Boolean {
        return runCatching {
            val cm = context.getSystemService(Context.CAMERA_SERVICE) as CameraManager
            val id = cm.cameraIdList.firstOrNull {
                cm.getCameraCharacteristics(it).get(CameraCharacteristics.FLASH_INFO_AVAILABLE) == true
            } ?: return@runCatching false

            if (pct <= 0) {
                cm.setTorchMode(id, false)
                return@runCatching true
            }

            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                val maxLevel = cm.getCameraCharacteristics(id)
                    .get(CameraCharacteristics.FLASH_INFO_STRENGTH_MAXIMUM_LEVEL) ?: 1
                if (maxLevel > 1) {
                    val target = ((pct.coerceIn(1, 100) / 100.0) * maxLevel).roundToInt().coerceIn(1, maxLevel)
                    cm.turnOnTorchWithStrengthLevel(id, target)
                    return@runCatching true
                }
            }
            cm.setTorchMode(id, true)
            true
        }.getOrDefault(false)
    }
}
