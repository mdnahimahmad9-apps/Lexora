package com.lexora.app.security

import android.Manifest
import android.app.KeyguardManager
import android.app.admin.DevicePolicyManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraManager
import android.location.Location
import android.location.LocationManager
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioTrack
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.Uri
import android.os.BatteryManager
import android.os.Build
import android.os.Bundle
import android.os.CancellationSignal
import android.os.Handler
import android.os.Looper
import android.os.UserManager
import android.telecom.TelecomManager
import android.telephony.SmsManager
import androidx.core.content.ContextCompat
import com.lexora.app.data.LexoraPrefs
import com.lexora.app.engine.MasterAudioPipeline
import com.lexora.app.receiver.LexoraDeviceAdminReceiver
import com.lexora.app.service.LexoraListenerService
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

object AntiTheftManager {

    private val isSirenRunning = AtomicBoolean(false)
    @Volatile private var sirenStopLatch: CountDownLatch? = null
    @Volatile private var lastTriggerMs = 0L
    @Volatile private var lastPingMs = 0L
    @Volatile private var lastGaspMs = 0L
    @Volatile private var savedAlarmVolume: Int? = null
    @Volatile private var cachedSirenPcm: ShortArray? = null
    @Volatile private var sirenFocusRequest: AudioFocusRequest? = null
    @Volatile private var cachedTorchId: String? = null

    fun isSirenActive(): Boolean = isSirenRunning.get()

    private fun isUserUnlocked(context: Context): Boolean {
        val um = context.applicationContext.getSystemService(Context.USER_SERVICE) as? UserManager
        return um?.isUserUnlocked != false
    }

    /**
     * Executes remote SMS commands safely BEFORE the user unlocks the phone after a reboot
     * (Direct Boot mode), without touching Credential-Encrypted (CE) storage.
     */
    fun executeDirectBootCommand(
        context: Context,
        command: String,
        sender: String,
        trustedFallback: String,
        shoutMessage: String = ""
    ) {
        val appCtx = context.applicationContext
        val target = trustedFallback.ifBlank { sender }.trim()

        when (command) {
            "STOP" -> stopSiren(appCtx)
            "LOCK" -> {
                val dpm = appCtx.getSystemService(Context.DEVICE_POLICY_SERVICE) as DevicePolicyManager
                val adminCn = ComponentName(appCtx, LexoraDeviceAdminReceiver::class.java)
                if (dpm.isAdminActive(adminCn)) {
                    runCatching { dpm.lockNow() }
                }
            }
            "RING" -> {
                MasterAudioPipeline.stopAll(null)
                startSiren(appCtx, withFlashStrobe = true, durationSec = 20)
            }
            "LOC", "STATUS" -> {
                if (target.isEmpty() || target.equals("Unknown", ignoreCase = true)) return
                val bm = appCtx.getSystemService(Context.BATTERY_SERVICE) as BatteryManager
                val batPct = bm.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY)
                fetchBestLocationDirectBootSafe(appCtx, prefs = null) { loc ->
                    val gps = if (loc != null) {
                        val lat = "%.6f".format(loc.latitude)
                        val lon = "%.6f".format(loc.longitude)
                        "GPS: https://maps.google.com/?q=$lat,$lon (Acc: ${loc.accuracy.toInt()}m)"
                    } else {
                        "Device in Direct-Boot lock; GPS unavailable."
                    }
                    sendSmsSafely(appCtx, target, "Lexora Direct-Boot Ping | Bat: $batPct% | $gps")
                }
            }
            "SAY" -> {
                // In Direct Boot before unlock, trigger loud alarm burst + shout if listener bound
                if (shoutMessage.isNotBlank()) {
                    LexoraListenerService.speakSecurityShout(shoutMessage)
                }
                startSiren(appCtx, withFlashStrobe = true, durationSec = 15)
            }
            else -> {
                // FULL protocol in Direct Boot
                MasterAudioPipeline.stopAll(null)
                startSiren(appCtx, withFlashStrobe = true, durationSec = 180)
                if (target.isNotEmpty() && !target.equals("Unknown", ignoreCase = true)) {
                    val bm = appCtx.getSystemService(Context.BATTERY_SERVICE) as BatteryManager
                    val batPct = bm.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY)
                    fetchBestLocationDirectBootSafe(appCtx, prefs = null) { loc ->
                        val gps = if (loc != null) {
                            val lat = "%.6f".format(loc.latitude)
                            val lon = "%.6f".format(loc.longitude)
                            "GPS: https://maps.google.com/?q=$lat,$lon"
                        } else {
                            "GPS disabled."
                        }
                        sendSmsSafely(appCtx, target, "ALERT Lexora Direct-Boot! Bat: $batPct%. $gps")
                        Handler(Looper.getMainLooper()).postDelayed({
                            placeCallSafely(appCtx, target)
                        }, 1500L)
                    }
                }
            }
        }
    }

    fun triggerFullTheftProtocol(context: Context, reason: String) {
        val appCtx = context.applicationContext
        val now = System.currentTimeMillis()
        if (now - lastTriggerMs < 15_000L) return
        lastTriggerMs = now

        if (!isUserUnlocked(appCtx)) {
            executeDirectBootCommand(
                context = appCtx,
                command = "FULL",
                sender = "",
                trustedFallback = DirectBootSecurityCore.getTrustedPhoneDirectBoot(appCtx)
            )
            return
        }

        val prefs = LexoraPrefs(appCtx)
        prefs.appendSecurityEvent("THEFT_PROTOCOL", reason)
        prefs.appendOfflineLog(
            "SECURITY",
            "Anti-Theft Triggered",
            reason,
            incrementSpokenCount = false,
            priorityScore = 100,
            categoryTag = "SECURITY"
        )
        IntruderCameraCapture.captureSilentFrontPhoto(appCtx, reason)
        MasterAudioPipeline.stopAll(null)

        if (prefs.antiTheftDeterrentVoice) {
            LexoraListenerService.speakSecurityShout("Unauthorized access detected. GPS coordinates transmitted to owner.")
            Handler(Looper.getMainLooper()).postDelayed({
                startSiren(appCtx, prefs.antiTheftFlashStrobe, durationSec = 180)
            }, 2400L)
        } else {
            Handler(Looper.getMainLooper()).postDelayed({
                startSiren(appCtx, prefs.antiTheftFlashStrobe, durationSec = 180)
            }, 900L)
        }
        sendLocationSmsAndCall(appCtx, prefs, reason, allowCall = prefs.antiTheftAutoCall)
    }

    fun triggerCovertSos(context: Context, reason: String = "Covert SOS Panic Triggered") {
        val appCtx = context.applicationContext
        if (!isUserUnlocked(appCtx)) {
            val trusted = DirectBootSecurityCore.getTrustedPhoneDirectBoot(appCtx)
            if (trusted.isNotEmpty()) {
                executeDirectBootCommand(appCtx, "LOC", trusted, trusted)
            }
            return
        }
        val prefs = LexoraPrefs(appCtx)
        prefs.appendSecurityEvent("COVERT_SOS", reason)
        prefs.appendOfflineLog(
            "SECURITY",
            "Covert SOS",
            reason,
            incrementSpokenCount = false,
            priorityScore = 100,
            categoryTag = "SECURITY"
        )
        sendLocationSmsAndCall(appCtx, prefs, reason, allowCall = prefs.antiTheftAutoCall)
    }

    fun ringFindMyPhone(context: Context) {
        val appCtx = context.applicationContext
        if (isUserUnlocked(appCtx)) {
            LexoraPrefs(appCtx).appendSecurityEvent("FIND_MY_RING", "20s Find-My-Phone ring triggered")
        }
        MasterAudioPipeline.stopAll(null)
        startSiren(appCtx, withFlashStrobe = true, durationSec = 20)
    }

    fun lockDeviceNow(context: Context) {
        val appCtx = context.applicationContext
        val dpm = appCtx.getSystemService(Context.DEVICE_POLICY_SERVICE) as DevicePolicyManager
        val adminCn = ComponentName(appCtx, LexoraDeviceAdminReceiver::class.java)
        val locked = if (dpm.isAdminActive(adminCn)) {
            runCatching { dpm.lockNow(); true }.getOrDefault(false)
        } else false

        if (isUserUnlocked(appCtx)) {
            val prefs = LexoraPrefs(appCtx)
            if (locked) {
                prefs.appendSecurityEvent("REMOTE_LOCK", "Screen locked via Device Admin")
            } else {
                prefs.appendSecurityEvent("REMOTE_LOCK_FAIL", "Device Admin not active")
            }
        }
    }

    fun triggerRemoteShout(context: Context, message: String) {
        val appCtx = context.applicationContext
        val clean = message.replace(Regex("[\\p{Cntrl}]"), " ").trim().ifBlank { "Return this phone immediately!" }
        if (isUserUnlocked(appCtx)) {
            LexoraPrefs(appCtx).appendSecurityEvent("REMOTE_SHOUT", clean)
        }
        runCatching {
            val am = appCtx.getSystemService(Context.AUDIO_SERVICE) as AudioManager
            val maxVol = am.getStreamMaxVolume(AudioManager.STREAM_ALARM)
            am.setStreamVolume(AudioManager.STREAM_ALARM, maxVol, 0)
        }
        LexoraListenerService.speakSecurityShout(clean)
    }

    fun sendSilentLocationPing(context: Context, requesterSender: String?) {
        val appCtx = context.applicationContext
        val now = System.currentTimeMillis()
        if (now - lastPingMs < 6_000L) return
        lastPingMs = now

        if (!isUserUnlocked(appCtx)) {
            val trusted = DirectBootSecurityCore.getTrustedPhoneDirectBoot(appCtx)
            executeDirectBootCommand(appCtx, "LOC", requesterSender.orEmpty(), trusted)
            return
        }

        val prefs = LexoraPrefs(appCtx)
        val targetNumber = resolveVerifiedTarget(prefs, requesterSender)
        if (targetNumber.isEmpty()) return

        val bm = appCtx.getSystemService(Context.BATTERY_SERVICE) as BatteryManager
        val batPct = bm.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY)

        fetchBestLocationDirectBootSafe(appCtx, prefs) { loc ->
            val gpsText = formatLocationString(prefs, loc)
            val msg = "Lexora Silent Ping | Bat: $batPct% | $gpsText"
            sendSmsSafely(appCtx, targetNumber, msg)
        }
        prefs.appendSecurityEvent("SILENT_PING", "GPS ping sent to $targetNumber")
    }

    fun sendStatusReportSms(context: Context, requesterSender: String?) {
        val appCtx = context.applicationContext
        if (!isUserUnlocked(appCtx)) return
        val prefs = LexoraPrefs(appCtx)
        val targetNumber = resolveVerifiedTarget(prefs, requesterSender)
        if (targetNumber.isEmpty()) return

        val bm = appCtx.getSystemService(Context.BATTERY_SERVICE) as BatteryManager
        val batPct = bm.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY)
        val batIntent = appCtx.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
        val tempC = (batIntent?.getIntExtra(BatteryManager.EXTRA_TEMPERATURE, 0) ?: 0) / 10
        val charging = bm.isCharging

        val cm = appCtx.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
        val netLabel = runCatching {
            val active = cm.activeNetwork
            val caps = cm.getNetworkCapabilities(active)
            when {
                caps == null -> "Offline"
                caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) -> "Wi-Fi"
                caps.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) -> "MobileData"
                else -> "Online"
            }
        }.getOrDefault("Unknown")

        val km = appCtx.getSystemService(Context.KEYGUARD_SERVICE) as KeyguardManager
        val guards = buildList {
            if (prefs.antiTheftChargerGuardArmed) add("Charger")
            if (prefs.antiTheftHeadphoneGuardArmed) add("Headset")
            if (prefs.antiTheftMotionGuardArmed) add("Motion")
            if (prefs.antiTheftTamperGuardArmed) add("Tamper")
            if (prefs.antiTheftWrongPinEnabled) add("PINTrap")
            if (DirectBootSecurityCore.isSimSwapGuardEnabled(appCtx)) add("SIM")
        }.joinToString(",").ifEmpty { "None" }

        val msg = "Lexora STATUS | Bat:$batPct% (${tempC}C, Chg:$charging) | Net:$netLabel | Locked:${km.isKeyguardLocked} | Guards:[$guards]"
        sendSmsSafely(appCtx, targetNumber, msg)
        prefs.appendSecurityEvent("REMOTE_STATUS", "Sent to $targetNumber")
    }

    fun sendLowBatteryLastGasp(context: Context, batPct: Int) {
        val appCtx = context.applicationContext
        if (!isUserUnlocked(appCtx)) return
        val prefs = LexoraPrefs(appCtx)
        if (!prefs.antiTheftLowBatLastGasp) return
        val anyArmed = prefs.antiTheftSmsEnabled || prefs.antiTheftWrongPinEnabled ||
            prefs.antiTheftChargerGuardArmed || prefs.antiTheftMotionGuardArmed || prefs.antiTheftTamperGuardArmed
        if (!anyArmed) return
        val now = System.currentTimeMillis()
        if (now - lastGaspMs < 15 * 60_000L) return
        lastGaspMs = now

        val trusted = prefs.trustedPhoneNumber.trim()
        if (trusted.isEmpty()) return

        fetchBestLocationDirectBootSafe(appCtx, prefs) { loc ->
            val gpsText = formatLocationString(prefs, loc)
            val msg = "Lexora LAST-GASP ($batPct% Battery)! $gpsText"
            sendSmsSafely(appCtx, trusted, msg)
        }
        prefs.appendSecurityEvent("LOW_BAT_GASP", "Sent at $batPct%")
    }

    private fun resolveVerifiedTarget(prefs: LexoraPrefs, requesterSender: String?): String {
        val trusted = prefs.trustedPhoneNumber.trim()
        val req = requesterSender?.trim().orEmpty()
        if (req.isEmpty() || req.equals("Unknown", ignoreCase = true)) return trusted
        if (!prefs.trustedOnlySmsCommands) return req
        val tDigits = trusted.filter { it.isDigit() }
        val rDigits = req.filter { it.isDigit() }
        if (tDigits.length < 7 || rDigits.length < 7) return trusted
        val len = minOf(tDigits.length, rDigits.length, 10)
        return if (rDigits.takeLast(len) == tDigits.takeLast(len)) req else trusted
    }

    private fun formatLocationString(prefs: LexoraPrefs, loc: Location?): String {
        if (loc != null) {
            val lat = "%.6f".format(loc.latitude)
            val lon = "%.6f".format(loc.longitude)
            val acc = loc.accuracy.toInt()
            return "GPS: https://maps.google.com/?q=$lat,$lon (Acc: ${acc}m)"
        }
        val cachedTime = prefs.lastKnownGpsTimeMs
        val cachedLat = prefs.lastKnownGpsLat
        val cachedLon = prefs.lastKnownGpsLon
        val ageMin = ((System.currentTimeMillis() - cachedTime) / 60_000L).coerceAtLeast(0L)
        return if (cachedTime > 0L && (cachedLat != 0.0 || cachedLon != 0.0) && ageMin <= 1440L) {
            val lat = "%.6f".format(cachedLat)
            val lon = "%.6f".format(cachedLon)
            "GPS off; Last Known (${ageMin}m ago): https://maps.google.com/?q=$lat,$lon"
        } else {
            "GPS disabled on phone."
        }
    }

    private fun buildOneSecondSirenLoop(sampleRate: Int = 48000): ShortArray {
        cachedSirenPcm?.let { return it }
        val buf = ShortArray(sampleRate)
        var phase1 = 0.0
        var phase2 = 0.0
        val fadeSamples = (sampleRate * 0.008).toInt()
        for (i in 0 until sampleRate) {
            val cyclePos = i.toDouble() / sampleRate
            val freq = if (cyclePos < 0.5) {
                780.0 + (cyclePos * 2.0 * 740.0)
            } else {
                1520.0 - ((cyclePos - 0.5) * 2.0 * 740.0)
            }
            phase1 += 2.0 * PI * freq / sampleRate
            phase2 += 2.0 * PI * (freq * 1.5) / sampleRate
            val edgeEnv = when {
                i < fadeSamples -> 0.5 * (1.0 - cos(PI * i / fadeSamples))
                i > sampleRate - fadeSamples -> 0.5 * (1.0 - cos(PI * (sampleRate - i) / fadeSamples))
                else -> 1.0
            }
            val wave = (0.72 * sin(phase1) + 0.28 * sin(phase2)) * edgeEnv
            buf[i] = (wave * 0.95 * Short.MAX_VALUE).toInt().toShort()
        }
        cachedSirenPcm = buf
        return buf
    }

    fun startSiren(context: Context, withFlashStrobe: Boolean = true, durationSec: Int = 180) {
        if (!isSirenRunning.compareAndSet(false, true)) return
        val appCtx = context.applicationContext

        runCatching {
            val am = appCtx.getSystemService(Context.AUDIO_SERVICE) as AudioManager
            val req = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT)
                .setAudioAttributes(
                    AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_ALARM)
                        .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                        .build()
                )
                .build()
            sirenFocusRequest = req
            am.requestAudioFocus(req)

            savedAlarmVolume = am.getStreamVolume(AudioManager.STREAM_ALARM)
            val maxVol = am.getStreamMaxVolume(AudioManager.STREAM_ALARM)
            am.setStreamVolume(AudioManager.STREAM_ALARM, maxVol, 0)
        }

        val latch = CountDownLatch(1)
        sirenStopLatch = latch

        Thread({
            var track: AudioTrack? = null
            try {
                val sampleRate = 48000
                val loopPcm = buildOneSecondSirenLoop(sampleRate)

                track = AudioTrack.Builder()
                    .setAudioAttributes(
                        AudioAttributes.Builder()
                            .setUsage(AudioAttributes.USAGE_ALARM)
                            .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                            .build()
                    )
                    .setAudioFormat(
                        AudioFormat.Builder()
                            .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                            .setSampleRate(sampleRate)
                            .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                            .build()
                    )
                    .setBufferSizeInBytes(loopPcm.size * 2)
                    .setTransferMode(AudioTrack.MODE_STATIC)
                    .build()

                track.write(loopPcm, 0, loopPcm.size)
                track.setLoopPoints(0, loopPcm.size, -1)
                track.play()

                latch.await(durationSec.toLong(), TimeUnit.SECONDS)
            } catch (_: Throwable) {
            } finally {
                runCatching {
                    track?.stop()
                    track?.release()
                }
                sirenStopLatch = null
                isSirenRunning.set(false)
                setTorch(appCtx, false)
                releaseSirenFocus(appCtx)
            }
        }, "LexoraStaticSiren").start()

        if (withFlashStrobe) {
            startFlashStrobe(appCtx)
        }
    }

    fun stopSiren(context: Context) {
        val appCtx = context.applicationContext
        isSirenRunning.set(false)
        sirenStopLatch?.countDown()
        setTorch(appCtx, false)
        releaseSirenFocus(appCtx)
        savedAlarmVolume?.let { prevVol ->
            runCatching {
                val am = appCtx.getSystemService(Context.AUDIO_SERVICE) as AudioManager
                am.setStreamVolume(AudioManager.STREAM_ALARM, prevVol, 0)
            }
            savedAlarmVolume = null
        }
    }

    private fun releaseSirenFocus(appCtx: Context) {
        sirenFocusRequest?.let { req ->
            runCatching {
                val am = appCtx.getSystemService(Context.AUDIO_SERVICE) as AudioManager
                am.abandonAudioFocusRequest(req)
            }
            sirenFocusRequest = null
        }
    }

    private fun startFlashStrobe(context: Context) {
        Thread({
            var state = false
            while (isSirenRunning.get()) {
                state = !state
                setTorch(context, state)
                runCatching { Thread.sleep(200L) }
            }
            setTorch(context, false)
        }, "LexoraStrobe").start()
    }

    private fun setTorch(context: Context, on: Boolean) {
        runCatching {
            val cm = context.getSystemService(Context.CAMERA_SERVICE) as CameraManager
            val id = cachedTorchId ?: cm.cameraIdList.firstOrNull { camId ->
                cm.getCameraCharacteristics(camId).get(CameraCharacteristics.FLASH_INFO_AVAILABLE) == true
            }?.also { cachedTorchId = it } ?: return
            cm.setTorchMode(id, on)
        }
    }

    private fun sendLocationSmsAndCall(context: Context, prefs: LexoraPrefs, reason: String, allowCall: Boolean) {
        val trustedNumber = prefs.trustedPhoneNumber.trim()
        if (trustedNumber.isEmpty()) return

        val bm = context.getSystemService(Context.BATTERY_SERVICE) as BatteryManager
        val batPct = bm.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY)

        fetchBestLocationDirectBootSafe(context, prefs) { loc ->
            val gpsText = formatLocationString(prefs, loc)
            val msg = "ALERT Lexora! $reason. Bat: $batPct%. $gpsText"

            if (prefs.antiTheftSendSms) {
                sendSmsSafely(context, trustedNumber, msg)
            }
            if (allowCall) {
                Handler(Looper.getMainLooper()).postDelayed({
                    placeCallSafely(context, trustedNumber)
                }, 1500L)
            }
        }
    }

    private fun fetchBestLocationDirectBootSafe(
        context: Context,
        prefs: LexoraPrefs?,
        onResult: (Location?) -> Unit
    ) {
        val hasFine = ContextCompat.checkSelfPermission(
            context,
            Manifest.permission.ACCESS_FINE_LOCATION
        ) == PackageManager.PERMISSION_GRANTED
        val hasCoarse = ContextCompat.checkSelfPermission(
            context,
            Manifest.permission.ACCESS_COARSE_LOCATION
        ) == PackageManager.PERMISSION_GRANTED
        if (!hasFine && !hasCoarse) {
            onResult(null)
            return
        }

        val lm = context.getSystemService(Context.LOCATION_SERVICE) as LocationManager
        val fallbackLoc = runCatching {
            listOf(
                LocationManager.GPS_PROVIDER,
                LocationManager.NETWORK_PROVIDER,
                LocationManager.PASSIVE_PROVIDER
            ).mapNotNull { p -> runCatching { lm.getLastKnownLocation(p) }.getOrNull() }
                .maxByOrNull { it.time }
        }.getOrNull()

        val provider = when {
            Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && lm.isProviderEnabled(LocationManager.FUSED_PROVIDER) ->
                LocationManager.FUSED_PROVIDER
            lm.isProviderEnabled(LocationManager.GPS_PROVIDER) ->
                LocationManager.GPS_PROVIDER
            else ->
                LocationManager.NETWORK_PROVIDER
        }

        val delivered = AtomicBoolean(false)
        val signal = CancellationSignal()
        Handler(Looper.getMainLooper()).postDelayed({
            if (delivered.compareAndSet(false, true)) {
                signal.cancel()
                if (prefs != null && fallbackLoc != null) {
                    prefs.lastKnownGpsLat = fallbackLoc.latitude
                    prefs.lastKnownGpsLon = fallbackLoc.longitude
                    prefs.lastKnownGpsTimeMs = System.currentTimeMillis()
                }
                onResult(fallbackLoc)
            }
        }, 5000L)

        runCatching {
            lm.getCurrentLocation(provider, signal, context.mainExecutor) { freshLoc ->
                if (delivered.compareAndSet(false, true)) {
                    val best = freshLoc ?: fallbackLoc
                    if (prefs != null && best != null) {
                        prefs.lastKnownGpsLat = best.latitude
                        prefs.lastKnownGpsLon = best.longitude
                        prefs.lastKnownGpsTimeMs = System.currentTimeMillis()
                    }
                    onResult(best)
                }
            }
        }.onFailure {
            if (delivered.compareAndSet(false, true)) onResult(fallbackLoc)
        }
    }

    private fun sendSmsSafely(context: Context, number: String, message: String) {
        if (ContextCompat.checkSelfPermission(context, Manifest.permission.SEND_SMS) != PackageManager.PERMISSION_GRANTED) return
        runCatching {
            val smsManager = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                context.getSystemService(SmsManager::class.java)
            } else {
                @Suppress("DEPRECATION")
                SmsManager.getDefault()
            }
            val parts = smsManager.divideMessage(message)
            smsManager.sendMultipartTextMessage(number, null, parts, null, null)
        }
    }

    private fun placeCallSafely(context: Context, number: String) {
        if (ContextCompat.checkSelfPermission(context, Manifest.permission.CALL_PHONE) != PackageManager.PERMISSION_GRANTED) return
        runCatching {
            val tm = context.getSystemService(Context.TELECOM_SERVICE) as TelecomManager
            tm.placeCall(Uri.fromParts("tel", number, null), Bundle())
        }.onFailure {
            runCatching {
                val intent = Intent(Intent.ACTION_CALL, Uri.parse("tel:$number")).apply {
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                }
                context.startActivity(intent)
            }
        }
    }
}
