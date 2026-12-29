package com.lexora.app.ui

import android.content.ComponentName
import android.content.Context
import android.content.pm.PackageManager
import com.lexora.app.data.AppLogoShape
import com.lexora.app.data.AppLogoStyle
import com.lexora.app.data.LexoraPrefs
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Manages switching Lexora's home-screen launcher icon & shape via <activity-alias>
 * components, while keeping StealthLauncherAlias ("System Audio") intact.
 */
object LauncherIconManager {

    private const val STEALTH_ALIAS = "com.lexora.app.StealthLauncherAlias"

    private val _liveConfig = MutableStateFlow(AppLogoStyle.PRISM_ORIGINAL to AppLogoShape.SQUIRCLE)
    val liveConfig: StateFlow<Pair<AppLogoStyle, AppLogoShape>> = _liveConfig.asStateFlow()

    fun syncFromPrefs(prefs: LexoraPrefs) {
        _liveConfig.value = prefs.appLogoStyle to prefs.appLogoShape
    }

    fun aliasFor(style: AppLogoStyle, shape: AppLogoShape): String = when (style) {
        AppLogoStyle.PRISM_ORIGINAL -> when (shape) {
            AppLogoShape.SQUIRCLE -> "com.lexora.app.MainLauncherAlias"
            AppLogoShape.ROUND -> "com.lexora.app.LogoPrismRoundAlias"
            AppLogoShape.SHIELD -> "com.lexora.app.LogoPrismShieldAlias"
        }
        AppLogoStyle.EMERALD_ROYAL -> when (shape) {
            AppLogoShape.SQUIRCLE -> "com.lexora.app.LogoEmeraldSquircleAlias"
            AppLogoShape.ROUND -> "com.lexora.app.LogoEmeraldRoundAlias"
            AppLogoShape.SHIELD -> "com.lexora.app.LogoEmeraldShieldAlias"
        }
        AppLogoStyle.OBSIDIAN_CYBER -> when (shape) {
            AppLogoShape.SQUIRCLE -> "com.lexora.app.LogoCyberSquircleAlias"
            AppLogoShape.ROUND -> "com.lexora.app.LogoCyberRoundAlias"
            AppLogoShape.SHIELD -> "com.lexora.app.LogoCyberShieldAlias"
        }
    }

    private val allLogoAliases: List<String> = AppLogoStyle.entries.flatMap { style ->
        AppLogoShape.entries.map { shape -> aliasFor(style, shape) }
    }

    /**
     * Persists [style] and [shape], updates in-app logo state immediately, and switches
     * the Android launcher icon <activity-alias> (disabling stealth disguise if active).
     */
    fun applyLauncherIcon(
        context: Context,
        prefs: LexoraPrefs,
        style: AppLogoStyle,
        shape: AppLogoShape
    ): Boolean {
        prefs.appLogoStyle = style
        prefs.appLogoShape = shape
        if (prefs.stealthDisguiseMode) {
            prefs.stealthDisguiseMode = false
        }
        _liveConfig.value = style to shape
        val targetAlias = aliasFor(style, shape)
        return runCatching {
            val pm = context.packageManager
            val targetCn = ComponentName(context, targetAlias)
            pm.getActivityInfo(targetCn, PackageManager.MATCH_DISABLED_COMPONENTS)
            pm.setComponentEnabledSetting(
                targetCn,
                PackageManager.COMPONENT_ENABLED_STATE_ENABLED,
                PackageManager.DONT_KILL_APP
            )
            for (alias in allLogoAliases) {
                if (alias != targetAlias) {
                    val cn = ComponentName(context, alias)
                    runCatching {
                        pm.setComponentEnabledSetting(
                            cn,
                            PackageManager.COMPONENT_ENABLED_STATE_DISABLED,
                            PackageManager.DONT_KILL_APP
                        )
                    }
                }
            }
            runCatching {
                pm.setComponentEnabledSetting(
                    ComponentName(context, STEALTH_ALIAS),
                    PackageManager.COMPONENT_ENABLED_STATE_DISABLED,
                    PackageManager.DONT_KILL_APP
                )
            }
            true
        }.getOrDefault(false)
    }

    /**
     * Toggles Stealth Camouflage ("System Audio"). When turned off, restores whichever
     * (AppLogoStyle, AppLogoShape) alias the user last selected.
     */
    fun applyStealthDisguise(context: Context, prefs: LexoraPrefs, stealth: Boolean) {
        val targetLogoAlias = aliasFor(prefs.appLogoStyle, prefs.appLogoShape)
        runCatching {
            val pm = context.packageManager
            val stealthCn = ComponentName(context, STEALTH_ALIAS)
            pm.getActivityInfo(stealthCn, PackageManager.MATCH_DISABLED_COMPONENTS)
            if (stealth) {
                pm.setComponentEnabledSetting(
                    stealthCn,
                    PackageManager.COMPONENT_ENABLED_STATE_ENABLED,
                    PackageManager.DONT_KILL_APP
                )
                for (alias in allLogoAliases) {
                    runCatching {
                        pm.setComponentEnabledSetting(
                            ComponentName(context, alias),
                            PackageManager.COMPONENT_ENABLED_STATE_DISABLED,
                            PackageManager.DONT_KILL_APP
                        )
                    }
                }
            } else {
                val targetCn = ComponentName(context, targetLogoAlias)
                pm.setComponentEnabledSetting(
                    targetCn,
                    PackageManager.COMPONENT_ENABLED_STATE_ENABLED,
                    PackageManager.DONT_KILL_APP
                )
                for (alias in allLogoAliases) {
                    if (alias != targetLogoAlias) {
                        runCatching {
                            pm.setComponentEnabledSetting(
                                ComponentName(context, alias),
                                PackageManager.COMPONENT_ENABLED_STATE_DISABLED,
                                PackageManager.DONT_KILL_APP
                            )
                        }
                    }
                }
                pm.setComponentEnabledSetting(
                    stealthCn,
                    PackageManager.COMPONENT_ENABLED_STATE_DISABLED,
                    PackageManager.DONT_KILL_APP
                )
            }
        }
    }
}
