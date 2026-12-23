package com.lexora.app.engine

import android.Manifest
import android.app.ActivityManager
import android.app.AlarmManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.PowerManager
import android.provider.Settings
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat

/**
 * Cross-brand device layer: detects the phone brand and OS skin, exposes a
 * performance tier, and opens the correct battery / autostart / permission
 * page for Xiaomi (MIUI / HyperOS), Samsung (One UI), Google (Pixel),
 * OnePlus (OxygenOS), OPPO / realme (ColorOS), vivo / iQOO, Huawei, HONOR,
 * Nothing, Motorola, Sony, ASUS and Transsion phones.
 *
 * Every API used here exists on Android 11 (API 30) and newer; newer-Android
 * features are checked with runtime guards so the same APK runs from
 * Android 11 to Android 17.
 */
enum class BrandFamily(val displayName: String) {
    XIAOMI("Xiaomi / Redmi / POCO"),
    SAMSUNG("Samsung Galaxy"),
    GOOGLE("Google Pixel"),
    ONEPLUS("OnePlus"),
    OPPO("OPPO"),
    REALME("realme"),
    VIVO("vivo / iQOO"),
    HUAWEI("Huawei"),
    HONOR("HONOR"),
    NOTHING("Nothing"),
    MOTOROLA("Motorola"),
    SONY("Sony"),
    ASUS("ASUS / ROG"),
    TRANSSION("Infinix / Tecno / itel"),
    OTHER("Android")
}

enum class DeviceTier {
    LITE, BALANCED, FLAGSHIP;

    val labelEn: String
        get() = when (this) {
            LITE -> "Lite / Fast"
            BALANCED -> "Balanced"
            FLAGSHIP -> "Flagship"
        }

    val labelBn: String
        get() = when (this) {
            LITE -> "লাইট / ফাস্ট"
            BALANCED -> "ব্যালান্সড"
            FLAGSHIP -> "ফ্ল্যাগশিপ"
        }
}

enum class SetupAction {
    NOTIFICATION_ACCESS,
    BATTERY_UNRESTRICTED,
    EXACT_ALARM,
    POST_NOTIFICATIONS,
    ACCESSIBILITY,
    RECORD_AUDIO,
    AUTOSTART
}

data class SetupCheck(
    val action: SetupAction,
    val titleEn: String,
    val titleBn: String,
    val ok: Boolean
)

data class DeviceBrandProfile(
    val deviceName: String,
    val brand: BrandFamily,
    val osSkin: String,
    val androidRelease: String,
    val apiLevel: Int,
    val ramGb: Int,
    val cpuCores: Int,
    val primaryAbi: String,
    val tier: DeviceTier,
    val supportsNpu: Boolean,
    val isFoldable: Boolean,
    val hasDesktopMode: Boolean
)

object DeviceBrandEngine {

    private const val FEATURE_NPU = "android.hardware.neural_processing_unit"
    private const val FEATURE_DESKTOP_MODE = "android.software.activities_on_secondary_displays"

    // ---------------------------------------------------------------- pure logic

    /** Maps manufacturer / brand strings to a brand family. Pure, unit-tested. */
    fun resolveBrand(manufacturer: String, brand: String): BrandFamily {
        val all = "${manufacturer.lowercase()} ${brand.lowercase()}"
        return when {
            all.contains("xiaomi") || all.contains("redmi") || all.contains("poco") || all.contains("blackshark") -> BrandFamily.XIAOMI
            all.contains("samsung") -> BrandFamily.SAMSUNG
            all.contains("google") -> BrandFamily.GOOGLE
            all.contains("oneplus") -> BrandFamily.ONEPLUS
            all.contains("realme") -> BrandFamily.REALME
            all.contains("oppo") -> BrandFamily.OPPO
            all.contains("vivo") || all.contains("iqoo") -> BrandFamily.VIVO
            all.contains("honor") -> BrandFamily.HONOR
            all.contains("huawei") -> BrandFamily.HUAWEI
            all.contains("nothing") -> BrandFamily.NOTHING
            all.contains("motorola") || all.contains("moto") -> BrandFamily.MOTOROLA
            all.contains("sony") -> BrandFamily.SONY
            all.contains("asus") -> BrandFamily.ASUS
            all.contains("infinix") || all.contains("tecno") || all.contains("itel") || all.contains("transsion") -> BrandFamily.TRANSSION
            else -> BrandFamily.OTHER
        }
    }

    /** Chooses a performance tier from RAM, CPU cores and API level. Pure, unit-tested. */
    fun resolveTier(ramMb: Int, cores: Int, apiLevel: Int): DeviceTier {
        return when {
            ramMb in 1..4096 || cores in 1..4 -> DeviceTier.LITE
            ramMb >= 8192 && cores >= 8 && apiLevel >= 33 -> DeviceTier.FLAGSHIP
            else -> DeviceTier.BALANCED
        }
    }

    /** Resolves a readable OS skin name from system properties. Pure, unit-tested. */
    fun resolveOsSkin(family: BrandFamily, versions: Map<String, String>, androidRelease: String): String {
        fun v(key: String): String = versions[key]?.trim().orEmpty()
        return when (family) {
            BrandFamily.XIAOMI -> {
                val hyper = v("ro.mi.os.version.name").ifBlank { v("ro.mi.os.version.incremental") }
                val miui = v("ro.miui.ui.version.name")
                when {
                    hyper.isNotBlank() -> "HyperOS $hyper"
                    miui.isNotBlank() -> "MIUI $miui"
                    else -> "MIUI / HyperOS"
                }
            }
            BrandFamily.SAMSUNG -> {
                val raw = v("ro.build.version.oneui")
                val label = raw.toIntOrNull()?.let { code ->
                    if (code >= 10000) "${code / 10000}.${(code % 10000) / 100}" else raw
                } ?: raw
                if (label.isNotBlank()) "One UI $label" else "One UI"
            }
            BrandFamily.ONEPLUS -> {
                val os = v("ro.build.version.oplusrom").ifBlank { v("ro.build.version.opporom") }
                if (os.isNotBlank()) "OxygenOS $os" else "OxygenOS"
            }
            BrandFamily.OPPO -> {
                val os = v("ro.build.version.oplusrom").ifBlank { v("ro.build.version.opporom") }
                if (os.isNotBlank()) "ColorOS $os" else "ColorOS"
            }
            BrandFamily.REALME -> {
                val os = v("ro.build.version.oplusrom").ifBlank { v("ro.build.version.opporom") }
                if (os.isNotBlank()) "realme UI $os" else "realme UI"
            }
            BrandFamily.VIVO -> {
                val os = v("ro.vivo.os.version")
                if (os.isNotBlank()) "OriginOS $os" else "OriginOS / Funtouch"
            }
            BrandFamily.HUAWEI -> {
                val harmony = v("hw_sc.build.platform.version")
                val emui = v("ro.build.version.emui")
                when {
                    harmony.isNotBlank() -> "HarmonyOS $harmony"
                    emui.isNotBlank() -> "EMUI $emui"
                    else -> "EMUI / HarmonyOS"
                }
            }
            BrandFamily.HONOR -> {
                val magic = v("ro.build.version.magic")
                if (magic.isNotBlank()) "MagicOS $magic" else "MagicOS"
            }
            BrandFamily.NOTHING -> "Nothing OS"
            BrandFamily.GOOGLE -> "Pixel Android $androidRelease"
            BrandFamily.MOTOROLA -> "Motorola Android $androidRelease"
            BrandFamily.SONY -> "Sony Android $androidRelease"
            BrandFamily.ASUS -> "ROG / Zen UI $androidRelease"
            BrandFamily.TRANSSION -> "HiOS / XOS"
            BrandFamily.OTHER -> "Android $androidRelease"
        }
    }

    // ---------------------------------------------------------------- detection

    private fun systemProp(key: String): String = runCatching {
        val cls = Class.forName("android.os.SystemProperties")
        val method = cls.getMethod("get", String::class.java)
        (method.invoke(null, key) as? String).orEmpty()
    }.getOrDefault("")

    fun detectProfile(context: Context): DeviceBrandProfile {
        val app = context.applicationContext
        val pm = app.packageManager

        val ramMb = runCatching {
            val am = app.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager
            val info = ActivityManager.MemoryInfo()
            am?.getMemoryInfo(info)
            (info.totalMem / (1024L * 1024L)).toInt()
        }.getOrDefault(0)
        val ramGb = if (ramMb > 0) ((ramMb + 512) / 1024).coerceAtLeast(1) else 0
        val cores = Runtime.getRuntime().availableProcessors().coerceAtLeast(1)
        val api = Build.VERSION.SDK_INT

        val family = resolveBrand(Build.MANUFACTURER.orEmpty(), Build.BRAND.orEmpty())
        val versions = mapOf(
            "ro.miui.ui.version.name" to systemProp("ro.miui.ui.version.name"),
            "ro.mi.os.version.name" to systemProp("ro.mi.os.version.name"),
            "ro.mi.os.version.incremental" to systemProp("ro.mi.os.version.incremental"),
            "ro.build.version.oneui" to systemProp("ro.build.version.oneui"),
            "ro.build.version.oplusrom" to systemProp("ro.build.version.oplusrom"),
            "ro.build.version.opporom" to systemProp("ro.build.version.opporom"),
            "ro.vivo.os.version" to systemProp("ro.vivo.os.version"),
            "ro.build.version.emui" to systemProp("ro.build.version.emui"),
            "hw_sc.build.platform.version" to systemProp("hw_sc.build.platform.version"),
            "ro.build.version.magic" to systemProp("ro.build.version.magic")
        )

        val npu = runCatching { pm.hasSystemFeature(FEATURE_NPU) }.getOrDefault(false)
        val foldable = runCatching { pm.hasSystemFeature(PackageManager.FEATURE_SENSOR_HINGE_ANGLE) }.getOrDefault(false)
        val desktop = runCatching { pm.hasSystemFeature(FEATURE_DESKTOP_MODE) }.getOrDefault(false)

        val model = Build.MODEL.orEmpty().trim().ifBlank { "${family.displayName} phone" }
        val release = Build.VERSION.RELEASE.orEmpty().ifBlank { api.toString() }
        val abi = Build.SUPPORTED_ABIS?.firstOrNull().orEmpty()

        return DeviceBrandProfile(
            deviceName = model,
            brand = family,
            osSkin = resolveOsSkin(family, versions, release),
            androidRelease = release,
            apiLevel = api,
            ramGb = ramGb,
            cpuCores = cores,
            primaryAbi = abi,
            tier = resolveTier(ramMb, cores, api),
            supportsNpu = npu,
            isFoldable = foldable,
            hasDesktopMode = desktop
        )
    }

    // ---------------------------------------------------------------- checks

    fun setupChecks(context: Context): List<SetupCheck> {
        val app = context.applicationContext
        val power = app.getSystemService(Context.POWER_SERVICE) as? PowerManager
        val alarm = app.getSystemService(Context.ALARM_SERVICE) as? AlarmManager

        val listenerOk = runCatching {
            val enabled = Settings.Secure.getString(app.contentResolver, "enabled_notification_listeners").orEmpty()
            enabled.split(':').any { it.contains(app.packageName) }
        }.getOrDefault(false)

        val batteryFree = runCatching {
            power?.isIgnoringBatteryOptimizations(app.packageName) == true
        }.getOrDefault(false)

        val exactAlarmOk = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            runCatching { alarm?.canScheduleExactAlarms() == true }.getOrDefault(false)
        } else true

        val notificationsOk = runCatching {
            NotificationManagerCompat.from(app).areNotificationsEnabled()
        }.getOrDefault(true)

        val accessibilityOk = runCatching {
            val enabled = Settings.Secure.getString(
                app.contentResolver,
                Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES
            ).orEmpty()
            enabled.split(':').any { it.startsWith(app.packageName) }
        }.getOrDefault(false)

        val micOk = ContextCompat.checkSelfPermission(app, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED

        return listOf(
            SetupCheck(SetupAction.NOTIFICATION_ACCESS, "Notification access", "নোটিফিকেশন পড়ার অনুমতি", listenerOk),
            SetupCheck(SetupAction.BATTERY_UNRESTRICTED, "Battery: no restriction", "ব্যাটারি আনরেস্ট্রিক্টেড", batteryFree),
            SetupCheck(SetupAction.EXACT_ALARM, "Exact alarm (24/7 reminders)", "Exact alarm (২৪/৭ রিমাইন্ডার)", exactAlarmOk),
            SetupCheck(SetupAction.POST_NOTIFICATIONS, "Notifications allowed", "নোটিফিকেশন অনুমতি", notificationsOk),
            SetupCheck(SetupAction.ACCESSIBILITY, "Volume arrow accessibility", "ভলিউম তীর অ্যাক্সেসিবিলিটি", accessibilityOk),
            SetupCheck(SetupAction.RECORD_AUDIO, "Microphone (voice wake)", "মাইক্রোফোন (ভয়েস ওয়েক)", micOk)
        )
    }

    /** Features that are available on this phone from Android 12 to Android 17. */
    fun capabilityRows(profile: DeviceBrandProfile): List<Pair<String, Boolean>> {
        val api = profile.apiLevel
        return listOf(
            "Android 12: Splash screen + Exact alarm" to (api >= 31),
            "Android 13: Notification permission + per-app language" to (api >= 33),
            "Android 14: Foreground service types" to (api >= 34),
            "Android 15: Edge-to-edge layout" to (api >= 35),
            "Android 16/17: Promoted notification + App Functions" to (api >= 36),
            "NPU edge AI chip" to profile.supportsNpu,
            "Desktop / DeX-style mode" to profile.hasDesktopMode,
            "Foldable hinge support" to profile.isFoldable
        )
    }

    // ---------------------------------------------------------------- settings

    private fun launch(context: Context, intent: Intent): Boolean =
        runCatching { context.startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }.isSuccess

    private fun appDetails(context: Context): Intent =
        Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:${context.packageName}"))

    fun openSetup(context: Context, action: SetupAction): Boolean {
        val app = context.applicationContext
        val pkgUri = Uri.parse("package:${app.packageName}")
        val opened = when (action) {
            SetupAction.NOTIFICATION_ACCESS ->
                launch(app, Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS))
            SetupAction.BATTERY_UNRESTRICTED ->
                launch(app, Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, pkgUri)) ||
                    launch(app, Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS))
            SetupAction.EXACT_ALARM ->
                (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S &&
                    launch(app, Intent(Settings.ACTION_REQUEST_SCHEDULE_EXACT_ALARM, pkgUri))) ||
                    launch(app, appDetails(app))
            SetupAction.POST_NOTIFICATIONS ->
                launch(
                    app,
                    Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS)
                        .putExtra(Settings.EXTRA_APP_PACKAGE, app.packageName)
                ) || launch(app, appDetails(app))
            SetupAction.ACCESSIBILITY ->
                launch(app, Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
            SetupAction.RECORD_AUDIO ->
                launch(app, appDetails(app))
            SetupAction.AUTOSTART ->
                openAutostartSettings(app)
        }
        if (!opened) launch(app, appDetails(app))
        return opened
    }

    private fun oplusAutostart(): List<ComponentName> = listOf(
        ComponentName("com.oplus.safecenter", "com.oplus.safecenter.startupapp.StartupAppListActivity"),
        ComponentName("com.coloros.safecenter", "com.coloros.safecenter.permission.startup.StartupAppListActivity"),
        ComponentName("com.coloros.safecenter", "com.coloros.safecenter.startupapp.StartupAppListActivity"),
        ComponentName("com.oppo.safe", "com.oppo.safe.permission.startup.StartupAppListActivity")
    )

    private fun brandAutostart(family: BrandFamily): List<ComponentName> = when (family) {
        BrandFamily.XIAOMI -> listOf(
            ComponentName("com.miui.securitycenter", "com.miui.permcenter.autostart.AutoStartManagementActivity"),
            ComponentName("com.miui.securitycenter", "com.miui.securitycenter.MainActivity")
        )
        BrandFamily.SAMSUNG -> listOf(
            ComponentName("com.samsung.android.lool", "com.samsung.android.sm.ui.battery.BatteryActivity"),
            ComponentName("com.samsung.android.lool", "com.samsung.android.sm.battery.ui.BatteryActivity"),
            ComponentName("com.samsung.android.sm_cn", "com.samsung.android.sm.ui.battery.BatteryActivity")
        )
        BrandFamily.ONEPLUS -> listOf(
            ComponentName("com.oneplus.security", "com.oneplus.security.chainlaunch.view.ChainLaunchAppListActivity"),
            ComponentName("com.oplus.battery", "com.oplus.powermanager.fuelgaue.PowerUsageModelActivity")
        ) + oplusAutostart()
        BrandFamily.OPPO -> oplusAutostart() + listOf(
            ComponentName("com.oplus.battery", "com.oplus.powermanager.fuelgaue.PowerUsageModelActivity")
        )
        BrandFamily.REALME -> listOf(
            ComponentName("com.oplus.safecenter", "com.oplus.safecenter.startupapp.StartupAppListActivity"),
            ComponentName("com.coloros.safecenter", "com.coloros.safecenter.permission.startup.StartupAppListActivity"),
            ComponentName("com.oplus.battery", "com.oplus.powermanager.fuelgaue.PowerUsageModelActivity")
        )
        BrandFamily.VIVO -> listOf(
            ComponentName("com.iqoo.secure", "com.iqoo.secure.ui.phoneoptimize.AddWhiteListActivity"),
            ComponentName("com.vivo.permissionmanager", "com.vivo.permissionmanager.activity.BgStartUpManagerActivity"),
            ComponentName("com.iqoo.secure", "com.iqoo.secure.ui.phoneoptimize.BgStartUpManager")
        )
        BrandFamily.HUAWEI -> listOf(
            ComponentName("com.huawei.systemmanager", "com.huawei.systemmanager.startupmgr.ui.StartupNormalAppListActivity"),
            ComponentName("com.huawei.systemmanager", "com.huawei.systemmanager.optimize.process.ProtectActivity")
        )
        BrandFamily.HONOR -> listOf(
            ComponentName("com.hihonor.systemmanager", "com.hihonor.systemmanager.startupmgr.ui.StartupNormalAppListActivity"),
            ComponentName("com.hihonor.systemmanager", "com.hihonor.systemmanager.appcontrol.activity.StartupAppControlActivity")
        )
        BrandFamily.ASUS -> listOf(
            ComponentName("com.asus.mobilemanager", "com.asus.mobilemanager.MainActivity")
        )
        BrandFamily.TRANSSION -> listOf(
            ComponentName("com.transsion.phonemanager", "com.transsion.phonemanager.module.appmanager.autostart.AutoStartActivity")
        )
        else -> emptyList()
    }

    private fun genericAutostart(): List<ComponentName> = listOf(
        ComponentName("com.miui.securitycenter", "com.miui.permcenter.autostart.AutoStartManagementActivity"),
        ComponentName("com.oplus.safecenter", "com.oplus.safecenter.startupapp.StartupAppListActivity"),
        ComponentName("com.coloros.safecenter", "com.coloros.safecenter.permission.startup.StartupAppListActivity"),
        ComponentName("com.iqoo.secure", "com.iqoo.secure.ui.phoneoptimize.AddWhiteListActivity"),
        ComponentName("com.vivo.permissionmanager", "com.vivo.permissionmanager.activity.BgStartUpManagerActivity"),
        ComponentName("com.huawei.systemmanager", "com.huawei.systemmanager.startupmgr.ui.StartupNormalAppListActivity"),
        ComponentName("com.hihonor.systemmanager", "com.hihonor.systemmanager.startupmgr.ui.StartupNormalAppListActivity"),
        ComponentName("com.transsion.phonemanager", "com.transsion.phonemanager.module.appmanager.autostart.AutoStartActivity")
    )

    /** Opens the brand-correct autostart / battery protection page. */
    fun openAutostartSettings(context: Context): Boolean {
        val app = context.applicationContext
        val family = resolveBrand(Build.MANUFACTURER.orEmpty(), Build.BRAND.orEmpty())
        val candidates = brandAutostart(family) + genericAutostart()
        for (component in candidates) {
            if (launch(app, Intent().setComponent(component))) return true
        }
        return launch(app, appDetails(app))
    }
}
