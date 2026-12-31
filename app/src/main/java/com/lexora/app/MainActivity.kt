package com.lexora.app

import android.content.ComponentName
import android.content.Intent
import android.graphics.Color as AndroidColor
import android.os.Build
import android.os.Bundle
import android.service.notification.NotificationListenerService
import android.speech.tts.TextToSpeech
import android.view.WindowManager
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.biometric.AuthenticationRequest
import androidx.biometric.AuthenticationRequest.Companion.biometricRequest
import androidx.biometric.AuthenticationRequest.Companion.credentialRequest
import androidx.biometric.AuthenticationResult
import androidx.biometric.BiometricManager
import androidx.biometric.BiometricPrompt
import androidx.biometric.compose.rememberAuthenticationLauncher
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Fingerprint
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialExpressiveTheme
import androidx.compose.material3.MotionScheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.lexora.app.data.LuxuryTheme
import com.lexora.app.ui.AppearanceTabScreen
import com.lexora.app.ui.LauncherIconManager
import androidx.core.splashscreen.SplashScreen.Companion.installSplashScreen
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.navigation3.runtime.entryProvider
import androidx.navigation3.ui.NavDisplay
import com.lexora.app.data.LexoraPrefs
import com.lexora.app.engine.LexoraStateHub
import com.lexora.app.engine.AutomationEngine
import com.lexora.app.engine.NanoCognitiveEngine
import com.lexora.app.engine.StudioChimeEngine
import com.lexora.app.engine.nanoAiEnabled
import com.lexora.app.security.LexoraHardwareCrypto
import com.lexora.app.security.DirectBootSecurityCore
import com.lexora.app.service.LexoraListenerService
import com.lexora.app.service.LexoraVoiceWakeService
import com.lexora.app.service.HealthWatchdogWorker
import com.lexora.app.service.ImmortalKeepAliveService
import com.lexora.app.ui.AnalyticsHistorySubScreen
import com.lexora.app.ui.AudioDspSystemTabScreen
import com.lexora.app.ui.LexoraAppViewModel
import com.lexora.app.ui.LexoraPalette
import com.lexora.app.ui.LexoraSystemTab
import com.lexora.app.ui.AuroraMeshBackground
import com.lexora.app.ui.ApexCalendarScreen
import com.lexora.app.ui.CalendarVoiceHubScreen
import com.lexora.app.ui.RamadanCalendarScreen
import com.lexora.app.ui.KnowledgeScreen
import com.lexora.app.ui.CognitiveBrainScreen
import com.lexora.app.ui.CoreSystemTabScreen
import com.lexora.app.ui.FinanceAndOtpSubScreen
import com.lexora.app.ui.HardwareSensorLabSubScreen
import com.lexora.app.ui.PomodoroRoutinesSubScreen
import com.lexora.app.ui.LexoraLogo
import com.lexora.app.ui.ScrollableFiveSquircleDock
import com.lexora.app.ui.SmartDeviceCenterSubScreen
import com.lexora.app.ui.SubPage
import com.lexora.app.ui.SystemSettingsTabScreen
import com.lexora.app.ui.ThemeAndBiometricSubScreen
import com.lexora.app.ui.TitaniumVaultScreen
import com.lexora.app.ui.VoiceSystemTabScreen
import com.lexora.app.ui.paletteFor
import com.lexora.app.ui.tr
import com.lexora.app.widget.LexoraWidgetProvider
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.util.Locale

class MainActivity : ComponentActivity(), TextToSpeech.OnInitListener {

    private var previewTts: TextToSpeech? = null
    private lateinit var prefs: LexoraPrefs
    private var lastBackgroundedAtMs: Long = 0L
    private var pendingShortcutTab by mutableStateOf<LexoraSystemTab?>(null)
    private var isUnlockedState = mutableStateOf(true)

    @OptIn(ExperimentalMaterial3ExpressiveApi::class)
    override fun onCreate(savedInstanceState: Bundle?) {
        installSplashScreen()
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.dark(AndroidColor.TRANSPARENT),
            navigationBarStyle = SystemBarStyle.dark(AndroidColor.TRANSPARENT)
        )
        super.onCreate(savedInstanceState)

        window.decorView.filterTouchesWhenObscured = true

        prefs = LexoraPrefs(applicationContext)
        isUnlockedState.value = !prefs.biometricLockEnabled
        previewTts = TextToSpeech(applicationContext, this)

        // Apex-Edge: lifecycle memory guard + background static-table & service warmup.
        com.lexora.app.device.MemoryGuard.install(applicationContext)
        com.lexora.app.ai.LiteRtLmRouter.enabled = prefs.tier2LlmEnabled
        Thread({
            android.os.Process.setThreadPriority(android.os.Process.THREAD_PRIORITY_BACKGROUND)
            runCatching { StudioChimeEngine.warmupCache() }
            runCatching { HealthWatchdogWorker.schedule(applicationContext) }
            runCatching { LexoraWidgetProvider.refreshAll(applicationContext) }
            runCatching { com.lexora.app.books.Embedder.ensure(applicationContext) }
            // Tier-2 devices may also load the neural MiniLM index; Tier 1 never does.
            if (com.lexora.app.device.DeviceCapabilityManager.isTier2(applicationContext)) {
                runCatching {
                    kotlinx.coroutines.runBlocking {
                        com.lexora.app.books.NeuralEmbedder.initialize(applicationContext)
                    }
                }
                runCatching { com.lexora.app.books.VectorIndex.rebuildIfNeeded(applicationContext) }
            }
        }, "LexoraStartupWarmup").apply { isDaemon = true }.start()

        ensureServicesBound()
        handleShortcutIntent(intent)

        setContent {
            val context = LocalContext.current
            val appVm: LexoraAppViewModel = viewModel()
            val appLang by appVm.appLanguage.collectAsStateWithLifecycle()
            val isBn = appLang == "bn"
            val currentTheme by appVm.theme.collectAsStateWithLifecycle()
            val oledBlack by appVm.oledPureBlack.collectAsStateWithLifecycle()

            var currentTab by remember { mutableStateOf(LexoraSystemTab.CORE) }
            val navBackStack = remember { mutableStateListOf(SubPage.NONE) }
            val currentSubPage = navBackStack.lastOrNull() ?: SubPage.NONE
            val isUnlocked by remember { isUnlockedState }
            var pendingCryptoVerify by remember { mutableStateOf(false) }
            val palette = remember(currentTheme, oledBlack) { paletteFor(currentTheme, context, oledBlack) }

            val isSensitiveRoute = !isUnlocked ||
                currentTab == LexoraSystemTab.SHIELD ||
                currentTab == LexoraSystemTab.FINANCE ||
                currentSubPage == SubPage.FINANCE_OTP ||
                currentSubPage == SubPage.ANALYTICS_HISTORY ||
                currentSubPage == SubPage.THEME_BIOMETRIC

            DisposableEffect(isSensitiveRoute, prefs.secureScreenShieldEnabled, prefs.biometricLockEnabled) {
                val shouldBlockScreenCapture = !isUnlocked || (prefs.secureScreenShieldEnabled && isSensitiveRoute)
                if (shouldBlockScreenCapture) {
                    window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
                } else {
                    window.clearFlags(WindowManager.LayoutParams.FLAG_SECURE)
                }
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    setRecentsScreenshotEnabled(!prefs.biometricLockEnabled && !prefs.secureScreenShieldEnabled)
                }
                onDispose {}
            }

            val openSubPage: (SubPage) -> Unit = { target ->
                when (target) {
                    SubPage.NONE -> while (navBackStack.size > 1) navBackStack.removeLastOrNull()
                    SubPage.CALENDAR_VOICE -> {
                        while (navBackStack.size > 1) navBackStack.removeLastOrNull()
                        currentTab = LexoraSystemTab.CALENDAR
                    }
                    SubPage.FINANCE_OTP -> {
                        while (navBackStack.size > 1) navBackStack.removeLastOrNull()
                        currentTab = LexoraSystemTab.FINANCE
                    }
                    SubPage.POMODORO_ROUTINES -> {
                        while (navBackStack.size > 1) navBackStack.removeLastOrNull()
                        currentTab = LexoraSystemTab.FOCUS
                    }
                    else -> {
                        if (navBackStack.lastOrNull() != target) {
                            navBackStack.add(target)
                        }
                    }
                }
            }
            val popSubPage: () -> Unit = {
                if (navBackStack.size > 1) {
                    navBackStack.removeLastOrNull()
                }
            }

            BackHandler(enabled = currentSubPage == SubPage.NONE && currentTab != LexoraSystemTab.CORE) {
                currentTab = LexoraSystemTab.CORE
            }

            LaunchedEffect(pendingShortcutTab) {
                pendingShortcutTab?.let { target ->
                    currentTab = target
                    pendingShortcutTab = null
                }
            }

            LaunchedEffect(Unit) {
                withContext(Dispatchers.IO) {
                    DirectBootSecurityCore.syncFromUserUnlockedPrefs(applicationContext, prefs)
                    val posture = LexoraHardwareCrypto.inspectSecurityPosture(applicationContext)
                    if (posture.isDebuggerAttached) {
                        prefs.appendSecurityEvent("DEBUGGER_ATTACHED", "Runtime debugger detected on launch")
                    }
                }
                if (prefs.nanoAiEnabled) {
                    NanoCognitiveEngine.warmup()
                }
            }

            val authLauncher = rememberAuthenticationLauncher { result ->
                when (result) {
                    is AuthenticationResult.Success -> {
                        if (pendingCryptoVerify) {
                            pendingCryptoVerify = false
                            if (LexoraHardwareCrypto.verifyBiometricCryptoResult(result.crypto?.cipher)) {
                                isUnlockedState.value = true
                            } else {
                                Toast.makeText(
                                    context,
                                    tr(isBn, "হার্ডওয়্যার ভেরিফিকেশন ব্যর্থ হয়েছে", "Hardware crypto verification failed"),
                                    Toast.LENGTH_SHORT
                                ).show()
                            }
                        } else {
                            isUnlockedState.value = true
                        }
                    }
                    is AuthenticationResult.Error -> pendingCryptoVerify = false
                    is AuthenticationResult.CustomFallbackSelected -> pendingCryptoVerify = false
                }
            }

            val launchBiometric: () -> Unit = {
                val bm = BiometricManager.from(this@MainActivity)
                val titleStr = if (prefs.stealthDisguiseMode) "System Audio" else "Lexora Prism"
                val subStr = if (isBn) "অ্যাপ আনলক করতে ভেরিফাই করুন" else "Authenticate to unlock Lexora"

                val canStrong = bm.canAuthenticate(BiometricManager.Authenticators.BIOMETRIC_STRONG) == BiometricManager.BIOMETRIC_SUCCESS
                val canWeakOrCred = bm.canAuthenticate(
                    BiometricManager.Authenticators.BIOMETRIC_WEAK or BiometricManager.Authenticators.DEVICE_CREDENTIAL
                ) == BiometricManager.BIOMETRIC_SUCCESS
                val canCredOnly = bm.canAuthenticate(BiometricManager.Authenticators.DEVICE_CREDENTIAL) == BiometricManager.BIOMETRIC_SUCCESS

                if (canStrong) {
                    val cipher = LexoraHardwareCrypto.createBiometricUnlockCipher(this@MainActivity)
                    if (cipher != null) {
                        pendingCryptoVerify = true
                        authLauncher.launch(
                            biometricRequest(
                                title = titleStr,
                                AuthenticationRequest.Biometric.Fallback.DeviceCredential
                            ) {
                                setSubtitle(subStr)
                                setMinStrength(
                                    AuthenticationRequest.Biometric.Strength.Class3(
                                        BiometricPrompt.CryptoObject(cipher)
                                    )
                                )
                            }
                        )
                    } else {
                        pendingCryptoVerify = false
                        authLauncher.launch(
                            biometricRequest(
                                title = titleStr,
                                AuthenticationRequest.Biometric.Fallback.DeviceCredential
                            ) { setSubtitle(subStr) }
                        )
                    }
                } else if (canWeakOrCred) {
                    pendingCryptoVerify = false
                    authLauncher.launch(
                        biometricRequest(
                            title = titleStr,
                            AuthenticationRequest.Biometric.Fallback.DeviceCredential
                        ) { setSubtitle(subStr) }
                    )
                } else if (canCredOnly) {
                    pendingCryptoVerify = false
                    authLauncher.launch(
                        credentialRequest(title = titleStr) { setSubtitle(subStr) }
                    )
                } else {
                    pendingCryptoVerify = false
                    isUnlockedState.value = true
                }
            }

            LaunchedEffect(isUnlocked) {
                if (prefs.biometricLockEnabled && !isUnlocked) {
                    launchBiometric()
                }
            }

            MaterialExpressiveTheme(
                colorScheme = darkColorScheme(
                    background = palette.bgDeep,
                    surface = palette.glassSurface,
                    primary = palette.primary,
                    secondary = palette.secondary,
                    onBackground = palette.textPrimary,
                    onSurface = palette.textPrimary
                ),
                motionScheme = MotionScheme.expressive()
            ) {
                BoxWithConstraints(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.TopCenter) {
                    val isWideScreen = this.maxWidth >= 600.dp
                    AuroraMeshBackground(palette = palette, oledPureBlack = oledBlack)

                    if (!isUnlocked) {
                        BiometricLockGate(
                            palette = palette,
                            isBn = isBn,
                            stealth = prefs.stealthDisguiseMode,
                            onUnlockClick = launchBiometric
                        )
                    } else {
                        Box(modifier = Modifier.widthIn(max = 1100.dp).fillMaxSize().imePadding()) {
                            NavDisplay(
                                backStack = navBackStack,
                                onBack = popSubPage,
                                entryProvider = entryProvider {
                                    entry<SubPage> { sub ->
                                        when (sub) {
                                            SubPage.FINANCE_OTP -> FinanceAndOtpSubScreen(prefs, palette, isBn, popSubPage)
                                            SubPage.POMODORO_ROUTINES -> PomodoroRoutinesSubScreen(prefs, palette, isBn, popSubPage)
                                            SubPage.HARDWARE_SENSOR_LAB -> HardwareSensorLabSubScreen(prefs, palette, isBn, popSubPage)
                                            SubPage.ANALYTICS_HISTORY -> AnalyticsHistorySubScreen(prefs, palette, isBn, popSubPage)
                                            SubPage.CALENDAR_VOICE -> CalendarVoiceHubScreen(prefs, palette, isBn, previewTts, popSubPage)
                                            SubPage.SMART_DEVICE_CENTER -> SmartDeviceCenterSubScreen(palette, isBn, popSubPage)
                                            SubPage.THEME_BIOMETRIC -> ThemeAndBiometricSubScreen(
                                                prefs = prefs,
                                                palette = palette,
                                                currentTheme = currentTheme,
                                                oledBlack = oledBlack,
                                                onThemeChange = { appVm.setTheme(it) },
                                                onOledChange = { appVm.setOledPureBlack(it) },
                                                isBn = isBn,
                                                onBack = popSubPage
                                            )
                                            SubPage.NONE -> {
                                                if (isWideScreen) {
                                                    Row(modifier = Modifier.fillMaxSize()) {
                                                        WideSquircleRail(
                                                            selectedTab = currentTab,
                                                            palette = palette,
                                                            isBn = isBn,
                                                            onSelectTab = { currentTab = it }
                                                        )
                                                        Box(modifier = Modifier.weight(1f).fillMaxHeight()) {
                                                            LauncherIconManager.syncFromPrefs(prefs)
                                                            TenSystemTabHost(
                                                                currentTab = currentTab,
                                                                prefs = prefs,
                                                                palette = palette,
                                                                currentTheme = currentTheme,
                                                                oledBlack = oledBlack,
                                                                onThemeChange = { appVm.setTheme(it) },
                                                                onOledChange = { appVm.setOledPureBlack(it) },
                                                                isBn = isBn,
                                                                previewTts = previewTts,
                                                                onToggleLang = { appVm.toggleLanguage() },
                                                                onOpenSubPage = openSubPage,
                                                                onReturnCore = { currentTab = LexoraSystemTab.CORE }
                                                            )
                                                        }
                                                    }
                                                } else {
                                                    Scaffold(
                                                        containerColor = Color.Transparent,
                                                        contentWindowInsets = WindowInsets(0, 0, 0, 0),
                                                        bottomBar = {
                                                            ScrollableFiveSquircleDock(
                                                                selectedTab = currentTab,
                                                                isBn = isBn,
                                                                palette = palette,
                                                                onSelectTab = { currentTab = it }
                                                            )
                                                        }
                                                    ) { innerPadding ->
                                                        LauncherIconManager.syncFromPrefs(prefs)
                                                        TenSystemTabHost(
                                                            currentTab = currentTab,
                                                            prefs = prefs,
                                                            palette = palette,
                                                            currentTheme = currentTheme,
                                                            oledBlack = oledBlack,
                                                            onThemeChange = { appVm.setTheme(it) },
                                                            onOledChange = { appVm.setOledPureBlack(it) },
                                                            isBn = isBn,
                                                            previewTts = previewTts,
                                                            onToggleLang = { appVm.toggleLanguage() },
                                                            onOpenSubPage = openSubPage,
                                                            onReturnCore = { currentTab = LexoraSystemTab.CORE },
                                                            modifier = Modifier.padding(innerPadding)
                                                        )
                                                    }
                                                }
                                            }
                                        }
                                    }
                                }
                            )
                        }
                    }
                }
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleShortcutIntent(intent)
    }

    private fun handleShortcutIntent(intent: Intent?) {
        when (intent?.action) {
            "com.lexora.app.SHORTCUT_REPLAY" -> {
                LexoraListenerService.replayLastSpoken(applicationContext)
            }
            "com.lexora.app.SHORTCUT_MUTE30" -> {
                prefs.pausedUntilMs = System.currentTimeMillis() + 30 * 60_000L
                LexoraStateHub.updateTelemetry { it.copy(diagMsg = "Snoozed 30m") }
                ImmortalKeepAliveService.refreshNotification(applicationContext)
                LexoraWidgetProvider.refreshAll(applicationContext)
                val bn = prefs.appLanguage == "bn"
                Toast.makeText(this, if (bn) "৩০ মিনিটের জন্য ভয়েস মিউট হয়েছে" else "Voice muted for 30 minutes", Toast.LENGTH_SHORT).show()
            }
            "com.lexora.app.SHORTCUT_FOCUS25" -> {
                AutomationEngine.startPomodoro(prefs, 25, 5, isBreak = false, context = applicationContext)
                ImmortalKeepAliveService.refreshNotification(applicationContext)
                pendingShortcutTab = LexoraSystemTab.FOCUS
            }
            "com.lexora.app.SHORTCUT_OFF_TEST" -> {
                AutomationEngine.scheduleScreenOffSelfTest(applicationContext, 5)
                Toast.makeText(this, if (prefs.appLanguage == "bn") "ফোন এখন লক করুন! ৫ সেকেন্ড পর টেস্ট চলবে।" else "Lock phone now! Self-test fires in 5s.", Toast.LENGTH_LONG).show()
            }
        }
    }

    override fun onStart() {
        super.onStart()
        if (prefs.biometricLockEnabled && lastBackgroundedAtMs > 0L) {
            val timeoutMs = prefs.biometricRelockTimeoutSec * 1000L
            if (System.currentTimeMillis() - lastBackgroundedAtMs >= timeoutMs) {
                isUnlockedState.value = false
            }
        }
    }

    override fun onStop() {
        super.onStop()
        lastBackgroundedAtMs = System.currentTimeMillis()
    }

    override fun onResume() {
        super.onResume()
        ensureServicesBound()
    }

    private fun ensureServicesBound() {
        if (prefs.masterSwitch) {
            ImmortalKeepAliveService.start(applicationContext)
            ImmortalKeepAliveService.ensureListenerBound(applicationContext)
            runCatching {
                NotificationListenerService.requestRebind(
                    ComponentName(applicationContext, LexoraListenerService::class.java)
                )
            }
        }
        if (LexoraVoiceWakeService.isWakeEnabled(applicationContext)) {
            LexoraVoiceWakeService.start(applicationContext)
        }
    }

    override fun onInit(status: Int) {
        // Use the phone's System TTS configuration without overriding language or voice.
    }

    override fun onDestroy() {
        runCatching { previewTts?.stop() }
        runCatching { previewTts?.shutdown() }
        previewTts = null
        super.onDestroy()
    }
}

@Composable
private fun TenSystemTabHost(
    currentTab: LexoraSystemTab,
    prefs: LexoraPrefs,
    palette: LexoraPalette,
    currentTheme: LuxuryTheme,
    oledBlack: Boolean,
    onThemeChange: (LuxuryTheme) -> Unit,
    onOledChange: (Boolean) -> Unit,
    isBn: Boolean,
    previewTts: TextToSpeech?,
    onToggleLang: () -> Unit,
    onOpenSubPage: (SubPage) -> Unit,
    onReturnCore: () -> Unit,
    modifier: Modifier = Modifier
) {
    Box(modifier = modifier.fillMaxSize()) {
        AnimatedContent(
            targetState = currentTab,
            transitionSpec = {
                (fadeIn(tween(220)) + scaleIn(initialScale = 0.96f, animationSpec = tween(220)))
                    .togetherWith(fadeOut(tween(160)))
            },
            label = "tenTabAnim"
        ) { tab ->
            when (tab) {
                LexoraSystemTab.CORE -> CoreSystemTabScreen(
                    prefs = prefs,
                    palette = palette,
                    isBn = isBn,
                    onToggleLang = onToggleLang,
                    onOpenSubPage = onOpenSubPage,
                    tts = previewTts
                )
                LexoraSystemTab.VOICE -> VoiceSystemTabScreen(
                    prefs = prefs,
                    palette = palette,
                    isBn = isBn,
                    tts = previewTts,
                    onOpenSubPage = onOpenSubPage
                )
                LexoraSystemTab.AUDIO_DSP -> AudioDspSystemTabScreen(
                    prefs = prefs,
                    palette = palette,
                    isBn = isBn,
                    tts = previewTts
                )
                LexoraSystemTab.BRAIN -> CognitiveBrainScreen(prefs, palette, isBn, previewTts)
                LexoraSystemTab.CALENDAR -> ApexCalendarScreen(
                    prefs, palette, isBn, previewTts, onReturnCore,
                    onOpenFullCalendar = { onOpenSubPage(SubPage.CALENDAR_VOICE) }
                )
                LexoraSystemTab.RAMADAN -> RamadanCalendarScreen(prefs, palette, isBn, previewTts, onReturnCore)
                LexoraSystemTab.KNOWLEDGE -> KnowledgeScreen(prefs, palette, isBn, previewTts, onReturnCore)
                LexoraSystemTab.FINANCE -> FinanceAndOtpSubScreen(prefs, palette, isBn, onReturnCore)
                LexoraSystemTab.FOCUS -> PomodoroRoutinesSubScreen(prefs, palette, isBn, onReturnCore)
                LexoraSystemTab.SHIELD -> TitaniumVaultScreen(prefs, palette, isBn)
                LexoraSystemTab.APPEARANCE -> AppearanceTabScreen(
                    prefs = prefs,
                    palette = palette,
                    currentTheme = currentTheme,
                    oledBlack = oledBlack,
                    onThemeChange = onThemeChange,
                    onOledChange = onOledChange,
                    isBn = isBn,
                    onToggleLang = onToggleLang
                )
                LexoraSystemTab.SYSTEM -> SystemSettingsTabScreen(prefs, palette, isBn, onOpenSubPage)
            }
        }
    }
}

@Composable
private fun WideSquircleRail(
    selectedTab: LexoraSystemTab,
    palette: LexoraPalette,
    isBn: Boolean,
    onSelectTab: (LexoraSystemTab) -> Unit
) {
    val haptic = LocalHapticFeedback.current
    LazyColumn(
        modifier = Modifier
            .statusBarsPadding()
            .navigationBarsPadding()
            .padding(start = 12.dp, top = 12.dp, bottom = 12.dp)
            .width(86.dp)
            .fillMaxHeight()
            .clip(RoundedCornerShape(28.dp))
            .background(palette.glassSurface.copy(alpha = 0.94f))
            .border(1.dp, palette.glassBorder, RoundedCornerShape(28.dp)),
        contentPadding = PaddingValues(vertical = 10.dp, horizontal = 8.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        items(LexoraSystemTab.entries, key = { it.name }) { tab ->
            val selected = tab == selectedTab
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(18.dp))
                    .clickable {
                        haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                        onSelectTab(tab)
                    }
                    .padding(vertical = 4.dp),
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                Box(
                    modifier = Modifier
                        .size(46.dp)
                        .clip(RoundedCornerShape(15.dp))
                        .background(
                            if (tab.isLightTile) Brush.linearGradient(listOf(Color.White, Color(0xFFF1F5F9)))
                            else Brush.linearGradient(listOf(tab.gradStart, tab.gradEnd))
                        )
                        .border(
                            width = if (selected) 2.2.dp else 0.8.dp,
                            color = if (selected) tab.gradStart else Color.White.copy(alpha = 0.2f),
                            shape = RoundedCornerShape(15.dp)
                        ),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        tab.icon,
                        tab.titleEn,
                        tint = if (tab.isLightTile) tab.gradStart else Color.White,
                        modifier = Modifier.size(22.dp)
                    )
                }
                Spacer(Modifier.height(3.dp))
                Text(
                    if (isBn) tab.titleBn else tab.titleEn,
                    color = if (selected) Color.White else palette.textSecondary,
                    fontSize = 10.sp,
                    fontWeight = if (selected) FontWeight.ExtraBold else FontWeight.SemiBold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }
    }
}

@Composable
private fun BiometricLockGate(palette: LexoraPalette, isBn: Boolean, stealth: Boolean, onUnlockClick: () -> Unit) {
    Column(
        modifier = Modifier.fillMaxSize().padding(32.dp),
        verticalArrangement = Arrangement.Center,
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        LexoraLogo(palette = palette, sizeDp = 96.dp)
        Spacer(Modifier.height(18.dp))
        Text(if (stealth) "System Audio" else "Lexora", color = palette.textPrimary, fontSize = 30.sp, fontWeight = FontWeight.ExtraBold)
        Text(tr(isBn, "সুরক্ষিত প্রিজম ইঞ্জিন • সিকিউর কোর", "Prism Engine • Secure Core"), color = palette.primary, fontSize = 13.sp)
        Spacer(Modifier.height(4.dp))
        Text("Crafted by NAHIM", color = palette.textSecondary, fontSize = 11.sp, fontWeight = FontWeight.SemiBold)
        Spacer(Modifier.height(28.dp))
        Button(
            onClick = onUnlockClick,
            colors = ButtonDefaults.buttonColors(containerColor = palette.primary, contentColor = palette.bgDeep),
            shape = RoundedCornerShape(50),
            modifier = Modifier.height(52.dp).fillMaxWidth(0.75f)
        ) {
            Icon(Icons.Rounded.Fingerprint, null)
            Spacer(Modifier.width(8.dp))
            Text(tr(isBn, "আনলক করুন", "Unlock Lexora"), fontWeight = FontWeight.Bold, fontSize = 15.sp)
        }
    }
}
