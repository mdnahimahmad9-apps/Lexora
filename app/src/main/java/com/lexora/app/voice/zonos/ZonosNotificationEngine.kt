package com.lexora.app.voice.zonos

import android.app.ActivityManager
import android.content.Context
import android.database.ContentObserver
import android.media.AudioAttributes
import android.media.AudioManager
import android.speech.tts.TextToSpeech
import com.lexora.app.data.LexoraPrefs
import com.lexora.app.engine.MasterAudioPipeline
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.runBlocking
import java.io.File
import java.util.PriorityQueue
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledFuture
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong

/**
 * Snapshot of device memory state used by [ZonosRamGuardPolicy].
 * Pure Kotlin so RAM decisions are directly unit-testable on the JVM.
 */
data class RamSnapshot(
    val availMemBytes: Long,
    val totalMemBytes: Long = 0L,
    val thresholdBytes: Long = 0L,
    val lowMemory: Boolean = false
) {
    val availMemMb: Long
        get() = (availMemBytes.coerceAtLeast(0L)) / (1024L * 1024L)
}

/**
 * Result of checking whether ZONOS3-Mini may safely load or run on current device RAM.
 */
data class RamGuardDecision(
    val allowed: Boolean,
    val reason: String = ""
)

/**
 * Pure-Kotlin RAM guard policy protecting Android devices from OOM kills when loading
 * ZONOS3-Mini (~663 MB backbone + ~450 MB ZAC decoder + runtime buffers).
 */
object ZonosRamGuardPolicy {

    const val MB = 1024L * 1024L

    /** Minimum free RAM required before cold-loading backbone-ptq.gguf + zac-keep2.gguf. */
    const val MIN_AVAILABLE_RAM_TO_LOAD_BYTES = 1_536L * MB

    /** Minimum free RAM floor to keep running inference when weights are already resident. */
    const val MIN_AVAILABLE_RAM_WHILE_LOADED_BYTES = 768L * MB

    /** Minimum free RAM required for transient spk-encoder.gguf (~45 MB) embedding extraction. */
    const val MIN_AVAILABLE_RAM_FOR_EMBEDDING_BYTES = 512L * MB

    /** Idle timeout before automatically calling ZonosNativeBridge.releaseEngine(). */
    const val IDLE_UNLOAD_DELAY_MS = 3L * 60L * 1000L

    // Exact ComponentCallbacks2 constants kept here so policy tests run without Android runtime.
    const val TRIM_RUNNING_LOW = 10
    const val TRIM_RUNNING_CRITICAL = 15
    const val TRIM_UI_HIDDEN = 20
    const val TRIM_BACKGROUND = 40
    const val TRIM_MODERATE = 60
    const val TRIM_COMPLETE = 80

    fun canLoadEngine(snapshot: RamSnapshot, alreadyLoaded: Boolean = false): RamGuardDecision {
        if (snapshot.lowMemory) {
            return RamGuardDecision(false, "System reports critical low memory")
        }
        if (snapshot.thresholdBytes > 0L && snapshot.availMemBytes <= snapshot.thresholdBytes) {
            return RamGuardDecision(
                false,
                "Available RAM (${snapshot.availMemMb} MB) is at or below system threshold"
            )
        }
        val required = if (alreadyLoaded) {
            MIN_AVAILABLE_RAM_WHILE_LOADED_BYTES
        } else {
            MIN_AVAILABLE_RAM_TO_LOAD_BYTES
        }
        if (snapshot.availMemBytes < required) {
            val requiredMb = required / MB
            return RamGuardDecision(
                false,
                "Insufficient free RAM (${snapshot.availMemMb} MB < $requiredMb MB required)"
            )
        }
        return RamGuardDecision(true)
    }

    fun canRunEmbeddingExtraction(snapshot: RamSnapshot): RamGuardDecision {
        if (snapshot.lowMemory) {
            return RamGuardDecision(false, "System reports critical low memory")
        }
        if (snapshot.thresholdBytes > 0L && snapshot.availMemBytes <= snapshot.thresholdBytes) {
            return RamGuardDecision(
                false,
                "Available RAM (${snapshot.availMemMb} MB) is at or below system threshold"
            )
        }
        if (snapshot.availMemBytes < MIN_AVAILABLE_RAM_FOR_EMBEDDING_BYTES) {
            val requiredMb = MIN_AVAILABLE_RAM_FOR_EMBEDDING_BYTES / MB
            return RamGuardDecision(
                false,
                "Insufficient free RAM for speaker encoder (${snapshot.availMemMb} MB < $requiredMb MB)"
            )
        }
        return RamGuardDecision(true)
    }

    /**
     * Releases native ZONOS3-Mini weights on genuine memory pressure levels while ignoring
     * [TRIM_UI_HIDDEN] (20) so screen-off notification reading stays warm until the 3-min timer.
     */
    fun shouldTrimMemory(level: Int): Boolean = when (level) {
        TRIM_RUNNING_LOW,
        TRIM_RUNNING_CRITICAL,
        TRIM_BACKGROUND,
        TRIM_MODERATE,
        TRIM_COMPLETE -> true
        else -> false
    }
}

/**
 * Reason ZONOS3-Mini did not speak an utterance.
 */
enum class ZonosFallbackReason(val label: String) {
    DISABLED_BY_USER("ZONOS3-Mini is turned off"),
    MODELS_NOT_READY("ZONOS3-Mini GGUF models are not downloaded or verified"),
    LOW_RAM("Low available RAM"),
    EMPTY_TEXT("Text is empty after normalization"),
    VOICE_SAMPLING_FAILED("System TTS calibration sampling failed"),
    EMBEDDING_EXTRACTION_FAILED("Speaker embedding extraction failed"),
    NATIVE_LOAD_OR_INIT_FAILED("Native ZONOS3-Mini init failed"),
    SYNTHESIS_FAILED("Native ZONOS3-Mini synthesis failed"),
    PLAYBACK_FAILED("AudioTrack streaming initialization failed"),
    CANCELLED("Cancelled by newer request or user stop")
}

/**
 * Pure-Kotlin routing and fallback decision helpers.
 */
object ZonosRoutingPolicy {

    const val URGENT_PRIORITY_THRESHOLD = 95

    /**
     * Returns `null` if eligible to run ZONOS3-Mini, otherwise the fallback reason.
     */
    fun evaluateEligibility(
        zonosEnabled: Boolean,
        modelsReady: Boolean,
        ramAllowed: Boolean
    ): ZonosFallbackReason? = when {
        !zonosEnabled -> ZonosFallbackReason.DISABLED_BY_USER
        !modelsReady -> ZonosFallbackReason.MODELS_NOT_READY
        !ramAllowed -> ZonosFallbackReason.LOW_RAM
        else -> null
    }

    /**
     * True when the caller must fall back to Android System TTS so no notification is missed.
     */
    fun shouldFallbackToSystemTts(reason: ZonosFallbackReason?): Boolean =
        reason != null &&
            reason != ZonosFallbackReason.CANCELLED &&
            reason != ZonosFallbackReason.EMPTY_TEXT

    /**
     * True when a new request should interrupt currently playing lower-priority speech and flush
     * stale queued entries.
     */
    fun isUrgentInterrupt(priority: Int, explicitInterrupt: Boolean = false): Boolean =
        explicitInterrupt || priority >= URGENT_PRIORITY_THRESHOLD
}

/**
 * Pure-Kotlin bounded priority queue for serialized speech requests.
 * Higher [priority] runs first; equal priorities run FIFO by monotonic [seq].
 */
class ZonosSpeechQueue<T>(
    private val maxCapacity: Int = DEFAULT_MAX_CAPACITY
) {
    data class Entry<T>(
        val payload: T,
        val priority: Int,
        val seq: Long
    ) : Comparable<Entry<T>> {
        override fun compareTo(other: Entry<T>): Int {
            val byPriority = other.priority.compareTo(priority) // higher priority first
            return if (byPriority != 0) byPriority else seq.compareTo(other.seq)
        }
    }

    private val lock = Any()
    private val heap = PriorityQueue<Entry<T>>()
    private val seqGen = AtomicLong(0L)

    val size: Int
        get() = synchronized(lock) { heap.size }

    fun isEmpty(): Boolean = synchronized(lock) { heap.isEmpty() }

    /**
     * Enqueues [payload] with [priority]. When [interrupt] is true, drops queued items with
     * strictly lower priority than [priority] so urgent notifications speak next immediately.
     * Returns dropped payloads so callers can release wake locks / run completion callbacks.
     */
    fun enqueue(
        payload: T,
        priority: Int,
        interrupt: Boolean = false
    ): List<T> = synchronized(lock) {
        val dropped = ArrayList<T>()
        if (interrupt) {
            val kept = ArrayList<Entry<T>>()
            for (entry in heap) {
                if (entry.priority >= priority) kept.add(entry) else dropped.add(entry.payload)
            }
            heap.clear()
            heap.addAll(kept)
        }

        if (heap.size >= maxCapacity) {
            // Evict the lowest-priority (and oldest among lowest) entry to keep RAM bounded.
            val victim = heap.maxWithOrNull(
                compareBy<Entry<T>>({ -it.priority }, { -it.seq })
            )
            if (victim != null) {
                if (priority > victim.priority) {
                    heap.remove(victim)
                    dropped.add(victim.payload)
                } else {
                    dropped.add(payload)
                    return@synchronized dropped
                }
            }
        }

        heap.offer(Entry(payload = payload, priority = priority, seq = seqGen.incrementAndGet()))
        dropped
    }

    fun poll(): T? = synchronized(lock) { heap.poll()?.payload }

    fun clear(): List<T> = synchronized(lock) {
        val removed = ArrayList<T>(heap.size)
        while (heap.isNotEmpty()) {
            removed.add(heap.poll()!!.payload)
        }
        removed
    }

    companion object {
        const val DEFAULT_MAX_CAPACITY = 16
    }
}

/**
 * Live UI telemetry snapshot rendered inside `ZonosModelDownloaderCard`.
 */
data class ZonosEngineUiState(
    val isEnabled: Boolean = false,
    val nativeState: ZonosNativeBridge.EngineState = ZonosNativeBridge.EngineState.UNLOADED,
    val isSpeaking: Boolean = false,
    val isBusyAction: Boolean = false,
    val statusMessage: String = "",
    val lastFallbackReason: String = "",
    val voiceSignature: VoiceSignature? = null,
    val hasValidSampleWav: Boolean = false,
    val hasValidEmbedding: Boolean = false,
    val needsEmbeddingExtraction: Boolean = true,
    val lastAvailableRamMb: Long = 0L,
    val pendingQueueCount: Int = 0
)

/**
 * Phase 5 singleton integrating ZONOS3-Mini end-to-end into Lexora's notification pipeline:
 * - Thread-safe priority serialized queue with urgent interrupt & immediate cancellation
 * - Smart RAM guard (`ActivityManager.MemoryInfo` + `ComponentCallbacks2.onTrimMemory()`)
 * - Automatic 3-minute idle unload timer calling [ZonosNativeBridge.releaseEngine]
 * - End-to-end sampling -> 192-d speaker embedding -> text normalization -> streaming playback
 * - 100% safe fallback to Android System TTS on any disabled/missing/low-RAM/error path
 */
object ZonosNotificationEngine {

    const val MIXED_TEST_SENTENCE =
        "Hello! আপনার বাংলা নোটিফিকেশন প্রস্তুত, এবং السَّلَامُ عَلَيْكُمْ وَرَحْمَةُ اللَّهِ — ZONOS3-Mini test complete."

    private data class SpeakJob(
        val rawText: String,
        val priority: Int,
        val speedScale: Float,
        val audioUsage: Int,
        val interrupt: Boolean,
        val jobGeneration: Long,
        val onStart: () -> Unit,
        val onComplete: () -> Unit,
        val onFallbackToSystemTts: (ZonosFallbackReason) -> Unit
    )

    private val queue = ZonosSpeechQueue<SpeakJob>()
    private val workerBusy = AtomicBoolean(false)
    private val cancelGeneration = AtomicLong(0L)
    private val idleGeneration = AtomicLong(0L)
    private val engineLock = Any()
    private val idleLock = Any()

    @Volatile
    private var activePlayer: ZonosAudioStreamPlayer? = null

    @Volatile
    private var activeJobCancelled = false

    @Volatile
    private var idleUnloadFuture: ScheduledFuture<*>? = null

    @Volatile
    private var settingsObserver: ContentObserver? = null

    @Volatile
    private var appContextRef: Context? = null

    private val workerExecutor = Executors.newSingleThreadExecutor { r ->
        Thread(r, "LexoraZonosWorker").apply {
            isDaemon = true
            priority = Thread.NORM_PRIORITY
        }
    }

    private val idleScheduler = Executors.newSingleThreadScheduledExecutor { r ->
        Thread(r, "LexoraZonosIdleTimer").apply { isDaemon = true }
    }

    private val _uiState = MutableStateFlow(ZonosEngineUiState())
    val uiState: StateFlow<ZonosEngineUiState> = _uiState.asStateFlow()

    /**
     * Fast eligibility gate used by `TtsLanguageRouter`, `LexoraListenerService`, and
     * `SmartMultilingualVoiceEngine` to decide whether to route into ZONOS3-Mini.
     */
    fun isReadyToRoute(context: Context, prefs: LexoraPrefs): Boolean {
        val appCtx = context.applicationContext
        appContextRef = appCtx
        if (!prefs.useZonosOfflineVoice) return false
        return ZonosModelStorage.areAllModelsReady(appCtx)
    }

    /**
     * Registers a `ContentObserver` on Android System TTS defaults so voice/pitch/rate changes
     * invalidate the cached embedding profile cleanly.
     */
    fun registerSettingsObserver(context: Context) {
        val appCtx = context.applicationContext
        appContextRef = appCtx
        if (settingsObserver != null) return
        settingsObserver = SystemVoiceSampler.registerSettingsObserver(appCtx) {
            refreshProfileStateAsync(appCtx)
        }
    }

    fun unregisterSettingsObserver(context: Context) {
        val obs = settingsObserver ?: return
        settingsObserver = null
        SystemVoiceSampler.unregisterSettingsObserver(context.applicationContext, obs)
    }

    /**
     * Reads current device RAM snapshot via [ActivityManager.MemoryInfo].
     */
    fun readRamSnapshot(context: Context): RamSnapshot {
        val am = runCatching {
            context.applicationContext.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager
        }.getOrNull() ?: return RamSnapshot(availMemBytes = 0L, lowMemory = true)

        val info = ActivityManager.MemoryInfo()
        return runCatching {
            am.getMemoryInfo(info)
            RamSnapshot(
                availMemBytes = info.availMem,
                totalMemBytes = info.totalMem,
                thresholdBytes = info.threshold,
                lowMemory = info.lowMemory
            )
        }.getOrElse {
            RamSnapshot(availMemBytes = 0L, lowMemory = true)
        }
    }

    /**
     * Synchronizes UI telemetry with disk state (GGUF ready, sample WAV, 192-d embedding, RAM).
     */
    fun refreshProfileState(context: Context, prefs: LexoraPrefs? = null) {
        val appCtx = context.applicationContext
        appContextRef = appCtx
        val enabled = prefs?.useZonosOfflineVoice ?: LexoraPrefs(appCtx).useZonosOfflineVoice
        val sig = SystemVoiceSampler.readSavedSignature(appCtx)
        val wavOk = WavAudioNormalizer.isValidNormalizedWavFile(
            SystemVoiceSampler.referenceWavFile(appCtx)
        )
        val embOk = ZonosNativeBridge.isValidSpeakerEmbeddingFile(
            ZonosModelStorage.speakerEmbeddingFile(appCtx)
        )
        val needsExtract = sig == null || sig.needsEmbeddingExtraction || !embOk
        val ram = readRamSnapshot(appCtx)

        _uiState.update {
            it.copy(
                isEnabled = enabled,
                nativeState = ZonosNativeBridge.state,
                voiceSignature = sig,
                hasValidSampleWav = wavOk,
                hasValidEmbedding = embOk,
                needsEmbeddingExtraction = needsExtract,
                lastAvailableRamMb = ram.availMemMb,
                pendingQueueCount = queue.size
            )
        }
    }

    fun refreshProfileStateAsync(context: Context, prefs: LexoraPrefs? = null) {
        val appCtx = context.applicationContext
        workerExecutor.execute {
            runCatching { refreshProfileState(appCtx, prefs) }
        }
    }

    /**
     * Enqueues [text] for serialized ZONOS3-Mini synthesis with automatic safe fallback to
     * Android System TTS via [onFallbackToSystemTts].
     */
    fun speak(
        context: Context,
        text: String,
        prefs: LexoraPrefs,
        priority: Int = 50,
        speedScale: Float = prefs.speechRate,
        interrupt: Boolean = false,
        onStart: () -> Unit = {},
        onComplete: () -> Unit = {},
        onFallbackToSystemTts: (ZonosFallbackReason) -> Unit = {}
    ) {
        val appCtx = context.applicationContext
        appContextRef = appCtx
        val trimmed = text.trim()
        if (trimmed.isEmpty()) {
            onComplete()
            return
        }

        val modelsReady = ZonosModelStorage.areAllModelsReady(appCtx)
        val preCheck = ZonosRoutingPolicy.evaluateEligibility(
            zonosEnabled = prefs.useZonosOfflineVoice,
            modelsReady = modelsReady,
            ramAllowed = true
        )
        if (preCheck != null) {
            recordFallback(preCheck, preCheck.label)
            onFallbackToSystemTts(preCheck)
            return
        }

        val shouldInterrupt = ZonosRoutingPolicy.isUrgentInterrupt(priority, interrupt)
        val stamp = if (shouldInterrupt) {
            cancelCurrentPlaybackOnly()
            cancelGeneration.incrementAndGet()
        } else {
            cancelGeneration.get()
        }

        val audioUsage = resolveAudioUsage(appCtx, prefs)
        val job = SpeakJob(
            rawText = trimmed,
            priority = priority,
            speedScale = speedScale.coerceIn(0.6f, 1.8f),
            audioUsage = audioUsage,
            interrupt = shouldInterrupt,
            jobGeneration = stamp,
            onStart = onStart,
            onComplete = onComplete,
            onFallbackToSystemTts = onFallbackToSystemTts
        )

        val dropped = queue.enqueue(job, priority = priority, interrupt = shouldInterrupt)
        dropped.forEach { runCatching { it.onComplete() } }
        _uiState.update { it.copy(pendingQueueCount = queue.size) }

        cancelIdleUnloadTimer()
        pumpQueue(appCtx)
    }

    /**
     * Immediately cancels active synthesis/playback and drops all queued utterances without
     * unloading already-resident model weights (they unload after 3 minutes idle).
     */
    fun stopAll() {
        cancelGeneration.incrementAndGet()
        val dropped = queue.clear()
        cancelCurrentPlaybackOnly()
        dropped.forEach { runCatching { it.onComplete() } }
        _uiState.update {
            it.copy(
                isSpeaking = false,
                pendingQueueCount = 0,
                nativeState = ZonosNativeBridge.state
            )
        }
        scheduleIdleUnloadIfLoaded()
    }

    /**
     * Drops queued utterances while letting any active playback finish.
     */
    fun flushQueue() {
        val dropped = queue.clear()
        dropped.forEach { runCatching { it.onComplete() } }
        _uiState.update { it.copy(pendingQueueCount = 0) }
    }

    /**
     * Cancels active playback only (safe to call from `MasterAudioPipeline.stopAll()`).
     */
    fun cancelPlayback() {
        cancelCurrentPlaybackOnly()
    }

    /**
     * Called by `MemoryGuard.onTrimMemory(level)` when Android reports memory pressure.
     */
    fun onTrimMemory(level: Int) {
        if (ZonosRamGuardPolicy.shouldTrimMemory(level)) {
            releaseForMemoryPressure("trim_level=$level")
        }
    }

    /**
     * Immediately cancels playback and schedules native engine release on the worker thread
     * so calling from the main thread never blocks or deadlocks.
     */
    fun releaseForMemoryPressure(reason: String = "low_memory") {
        cancelIdleUnloadTimer()
        cancelGeneration.incrementAndGet()
        val dropped = queue.clear()
        cancelCurrentPlaybackOnly()
        dropped.forEach { runCatching { it.onComplete() } }
        workerExecutor.execute {
            synchronized(engineLock) {
                if (ZonosNativeBridge.isEngineReady() ||
                    ZonosNativeBridge.state != ZonosNativeBridge.EngineState.UNLOADED
                ) {
                    ZonosNativeBridge.releaseEngine()
                }
            }
            _uiState.update {
                it.copy(
                    isSpeaking = false,
                    pendingQueueCount = 0,
                    nativeState = ZonosNativeBridge.state,
                    statusMessage = "Unloaded from RAM ($reason)"
                )
            }
        }
    }

    /**
     * Asynchronously releases model weights from RAM (e.g., when user toggles ZONOS OFF or
     * deletes model weights).
     */
    fun releaseEngineAsync(reason: String = "idle") {
        cancelIdleUnloadTimer()
        workerExecutor.execute {
            synchronized(engineLock) {
                ZonosNativeBridge.releaseEngine()
            }
            _uiState.update {
                it.copy(
                    nativeState = ZonosNativeBridge.state,
                    statusMessage = if (reason == "idle") "Unloaded after 3m idle" else "Unloaded ($reason)"
                )
            }
        }
    }

    /**
     * Cancels playback, clears queue, and frees native resources on service teardown.
     */
    fun stopAndRelease() {
        stopAll()
        releaseEngineAsync("shutdown")
    }

    /**
     * Voice Studio action: forces re-sampling of the active Android System TTS voice and
     * immediately re-extracts the 192-d speaker embedding via `spk-encoder.gguf`.
     */
    fun resampleSystemVoice(
        context: Context,
        prefs: LexoraPrefs,
        onFinished: (Boolean, String) -> Unit = { _, _ -> }
    ) {
        val appCtx = context.applicationContext
        appContextRef = appCtx
        if (_uiState.value.isBusyAction) {
            onFinished(false, "Already running another voice operation")
            return
        }

        _uiState.update {
            it.copy(
                isBusyAction = true,
                statusMessage = "Sampling System TTS voice..."
            )
        }

        workerExecutor.execute {
            var success = false
            var message = ""
            try {
                if (!ZonosModelStorage.areAllModelsReady(appCtx)) {
                    message = ZonosFallbackReason.MODELS_NOT_READY.label
                    return@execute
                }

                val sampleResult = runBlocking {
                    SystemVoiceSampler.ensureSampleForCurrentSystemVoice(
                        context = appCtx,
                        forceResample = true,
                        customPitch = prefs.speechPitch,
                        customSpeechRate = prefs.speechRate
                    )
                }
                if (sampleResult is SampleResult.Failed) {
                    message = sampleResult.reason
                    return@execute
                }
                if (sampleResult is SampleResult.Skipped) {
                    message = sampleResult.reason
                    return@execute
                }

                val ram = readRamSnapshot(appCtx)
                val ramDecision = ZonosRamGuardPolicy.canRunEmbeddingExtraction(ram)
                if (!ramDecision.allowed) {
                    message = ramDecision.reason
                    return@execute
                }

                _uiState.update { it.copy(statusMessage = "Extracting 192-d speaker embedding...") }
                val embOk = synchronized(engineLock) {
                    extractSpeakerEmbeddingLocked(appCtx)
                }
                if (!embOk) {
                    message = ZonosNativeBridge.getLastError()
                        .ifBlank { ZonosFallbackReason.EMBEDDING_EXTRACTION_FAILED.label }
                    return@execute
                }

                success = true
                val sig = SystemVoiceSampler.readSavedSignature(appCtx)
                val voiceLabel = sig?.voiceName?.ifBlank { sig.localeTag } ?: "System Voice"
                message = "Cloned $voiceLabel (${sig?.localeTag.orEmpty()})"
            } catch (t: Throwable) {
                message = t.message ?: t.javaClass.simpleName
            } finally {
                refreshProfileState(appCtx, prefs)
                _uiState.update {
                    it.copy(
                        isBusyAction = false,
                        statusMessage = message
                    )
                }
                onFinished(success, message)
            }
        }
    }

    /**
     * Voice Studio action: speaks a mixed English + Bangla + Arabic sentence using ZONOS3-Mini
     * (falling back cleanly to System TTS via [MasterAudioPipeline] on any error).
     */
    fun speakTestVoice(
        context: Context,
        prefs: LexoraPrefs,
        tts: TextToSpeech?,
        onStatus: (String) -> Unit = {}
    ) {
        val appCtx = context.applicationContext
        appContextRef = appCtx
        _uiState.update { it.copy(statusMessage = "Preparing EN + BN + AR test...") }
        onStatus("Preparing EN + BN + AR test...")

        // Test button runs even if the main toggle is OFF, provided the 3 GGUF models exist.
        if (!ZonosModelStorage.areAllModelsReady(appCtx)) {
            val msg = "Models not ready — using System TTS fallback"
            _uiState.update { it.copy(statusMessage = msg, lastFallbackReason = msg) }
            onStatus(msg)
            fallbackTestToSystemTts(appCtx, tts, prefs)
            return
        }

        val shouldInterrupt = true
        val stamp = cancelGeneration.incrementAndGet()
        cancelCurrentPlaybackOnly()

        val testJob = SpeakJob(
            rawText = MIXED_TEST_SENTENCE,
            priority = 100,
            speedScale = prefs.speechRate.coerceIn(0.6f, 1.8f),
            audioUsage = resolveAudioUsage(appCtx, prefs),
            interrupt = shouldInterrupt,
            jobGeneration = stamp,
            onStart = {
                _uiState.update { it.copy(statusMessage = "Speaking EN + BN + AR via ZONOS3-Mini...") }
                onStatus("Speaking EN + BN + AR via ZONOS3-Mini...")
            },
            onComplete = {
                _uiState.update { it.copy(statusMessage = "Test finished") }
                onStatus("Test finished")
            },
            onFallbackToSystemTts = { reason ->
                val msg = "Fallback to System TTS: ${reason.label}"
                _uiState.update { it.copy(statusMessage = msg, lastFallbackReason = msg) }
                onStatus(msg)
                fallbackTestToSystemTts(appCtx, tts, prefs)
            }
        )

        val dropped = queue.enqueue(testJob, priority = 100, interrupt = true)
        dropped.forEach { runCatching { it.onComplete() } }
        _uiState.update { it.copy(pendingQueueCount = queue.size) }
        cancelIdleUnloadTimer()
        pumpQueue(appCtx)
    }

    private fun fallbackTestToSystemTts(context: Context, tts: TextToSpeech?, prefs: LexoraPrefs) {
        runCatching {
            MasterAudioPipeline.speak(
                context = context,
                tts = tts,
                text = MIXED_TEST_SENTENCE,
                prefs = prefs,
                priority = 100
            )
        }
    }

    private fun resolveAudioUsage(context: Context, prefs: LexoraPrefs): Int {
        if (!prefs.useAlarmChannelInSilent) return AudioAttributes.USAGE_ASSISTANT
        val am = runCatching {
            context.getSystemService(Context.AUDIO_SERVICE) as? AudioManager
        }.getOrNull()
        val ringerMode = runCatching { am?.ringerMode }.getOrNull()
        return if (ringerMode == AudioManager.RINGER_MODE_SILENT ||
            ringerMode == AudioManager.RINGER_MODE_VIBRATE
        ) {
            AudioAttributes.USAGE_ALARM
        } else {
            AudioAttributes.USAGE_ASSISTANT
        }
    }

    private fun cancelCurrentPlaybackOnly() {
        activeJobCancelled = true
        runCatching { ZonosNativeBridge.requestCancel() }
        runCatching { activePlayer?.cancelImmediate() }
    }

    private fun pumpQueue(context: Context) {
        if (!workerBusy.compareAndSet(false, true)) return
        workerExecutor.execute {
            try {
                while (true) {
                    val job = queue.poll() ?: break
                    _uiState.update { it.copy(pendingQueueCount = queue.size) }
                    executeJob(context, job)
                }
            } finally {
                workerBusy.set(false)
                _uiState.update { it.copy(pendingQueueCount = queue.size) }
                if (!queue.isEmpty()) {
                    pumpQueue(context)
                } else {
                    scheduleIdleUnloadIfLoaded()
                }
            }
        }
    }

    private fun executeJob(context: Context, job: SpeakJob) {
        if (job.interrupt && job.jobGeneration < cancelGeneration.get()) {
            runCatching { job.onComplete() }
            return
        }

        cancelIdleUnloadTimer()
        activeJobCancelled = false

        var player: ZonosAudioStreamPlayer? = null
        var startInvoked = false
        var fallbackReason: ZonosFallbackReason? = null

        try {
            // a) Verify all 3 GGUF model files exist and pass validation.
            if (!ZonosModelStorage.areAllModelsReady(context)) {
                fallbackReason = ZonosFallbackReason.MODELS_NOT_READY
                return
            }

            // b) Ensure calibrated System TTS reference WAV matches current voice.
            val sampleOutcome = runBlocking {
                SystemVoiceSampler.ensureSampleForCurrentSystemVoice(context)
            }
            val wavFile = SystemVoiceSampler.referenceWavFile(context)
            val embFile = ZonosModelStorage.speakerEmbeddingFile(context)
            val wavValid = WavAudioNormalizer.isValidNormalizedWavFile(wavFile)
            val embValid = ZonosNativeBridge.isValidSpeakerEmbeddingFile(embFile)

            if (sampleOutcome is SampleResult.Failed && !wavValid && !embValid) {
                fallbackReason = ZonosFallbackReason.VOICE_SAMPLING_FAILED
                return
            }

            // c) Extract 192-d speaker embedding once if stale or missing (spk-encoder auto-frees).
            val savedSig = SystemVoiceSampler.readSavedSignature(context)
            val needsEmbedding = savedSig == null || savedSig.needsEmbeddingExtraction || !embValid
            if (needsEmbedding) {
                if (!wavValid) {
                    fallbackReason = ZonosFallbackReason.VOICE_SAMPLING_FAILED
                    return
                }
                val ram = readRamSnapshot(context)
                val embRamDecision = ZonosRamGuardPolicy.canRunEmbeddingExtraction(ram)
                _uiState.update { it.copy(lastAvailableRamMb = ram.availMemMb) }
                if (!embRamDecision.allowed) {
                    fallbackReason = ZonosFallbackReason.LOW_RAM
                    return
                }
                _uiState.update { it.copy(statusMessage = "Extracting speaker voice profile...") }
                val extracted = synchronized(engineLock) {
                    extractSpeakerEmbeddingLocked(context)
                }
                if (!extracted) {
                    fallbackReason = ZonosFallbackReason.EMBEDDING_EXTRACTION_FAILED
                    return
                }
            }

            // d) Check RAM guard and initialize native backbone + ZAC decoder if needed.
            val ready = synchronized(engineLock) {
                val alreadyLoaded = ZonosNativeBridge.isEngineReady()
                val ram = readRamSnapshot(context)
                val decision = ZonosRamGuardPolicy.canLoadEngine(ram, alreadyLoaded = alreadyLoaded)
                _uiState.update { it.copy(lastAvailableRamMb = ram.availMemMb) }
                if (!decision.allowed) {
                    if (alreadyLoaded) {
                        ZonosNativeBridge.releaseEngine()
                    }
                    fallbackReason = ZonosFallbackReason.LOW_RAM
                    return@synchronized false
                }
                if (alreadyLoaded) return@synchronized true

                val backbone = modelFile(context, "backbone-ptq.gguf")
                val zac = modelFile(context, "zac-keep2.gguf")
                if (!backbone.exists() || !zac.exists()) {
                    fallbackReason = ZonosFallbackReason.MODELS_NOT_READY
                    return@synchronized false
                }
                _uiState.update {
                    it.copy(
                        nativeState = ZonosNativeBridge.EngineState.LOADING,
                        statusMessage = "Loading ZONOS3-Mini into RAM..."
                    )
                }
                val ok = ZonosNativeBridge.initEngine(
                    backbonePath = backbone.absolutePath,
                    zacDecoderPath = zac.absolutePath
                )
                if (!ok) {
                    fallbackReason = ZonosFallbackReason.NATIVE_LOAD_OR_INIT_FAILED
                }
                ok
            }
            if (!ready) return

            // e) Normalize unified multilingual text (ICU4J NFC, Harakat/কার-ফলা safe, no BiDi isolates).
            val normalizedText = MultilingualTextNormalizer.normalize(job.rawText).trim()
            if (normalizedText.isEmpty()) {
                fallbackReason = ZonosFallbackReason.EMPTY_TEXT
                return
            }

            if (activeJobCancelled) {
                fallbackReason = ZonosFallbackReason.CANCELLED
                return
            }

            // f) Stream 44.1 kHz mono PCM16 directly to AudioTrack (MODE_STREAM).
            player = ZonosAudioStreamPlayer(usage = job.audioUsage)
            activePlayer = player
            if (!player.start()) {
                fallbackReason = ZonosFallbackReason.PLAYBACK_FAILED
                return
            }

            _uiState.update {
                it.copy(
                    isSpeaking = true,
                    nativeState = ZonosNativeBridge.EngineState.SYNTHESIZING,
                    lastFallbackReason = "",
                    statusMessage = "Speaking via ZONOS3-Mini"
                )
            }
            startInvoked = true
            runCatching { job.onStart() }

            val ok = synchronized(engineLock) {
                ZonosNativeBridge.synthesizeChunkedStreaming(
                    normalizedText = normalizedText,
                    speakerEmbPath = embFile.absolutePath,
                    speedScale = job.speedScale,
                    listener = player.asSynthesisCallback()
                )
            }

            if (activeJobCancelled || player.isCancelled) {
                player.cancelImmediate()
                fallbackReason = ZonosFallbackReason.CANCELLED
            } else if (!ok) {
                player.cancelImmediate()
                fallbackReason = ZonosFallbackReason.SYNTHESIS_FAILED
            } else {
                player.finishAndStop()
            }
        } catch (t: Throwable) {
            player?.cancelImmediate()
            fallbackReason = if (activeJobCancelled) {
                ZonosFallbackReason.CANCELLED
            } else {
                ZonosFallbackReason.SYNTHESIS_FAILED
            }
            _uiState.update {
                it.copy(statusMessage = "ZONOS error: ${t.message ?: t.javaClass.simpleName}")
            }
        } finally {
            activePlayer = null
            runCatching { player?.release() }
            _uiState.update {
                it.copy(
                    isSpeaking = false,
                    nativeState = ZonosNativeBridge.state
                )
            }
        }

        if (ZonosRoutingPolicy.shouldFallbackToSystemTts(fallbackReason)) {
            val reason = fallbackReason!!
            val detail = ZonosNativeBridge.getLastError().ifBlank { reason.label }
            recordFallback(reason, detail)
            runCatching { job.onFallbackToSystemTts(reason) }
        } else {
            if (!startInvoked && fallbackReason == ZonosFallbackReason.EMPTY_TEXT) {
                // No-op completion for empty text.
            }
            runCatching { job.onComplete() }
        }
    }

    private fun extractSpeakerEmbeddingLocked(context: Context): Boolean {
        val wavFile = SystemVoiceSampler.referenceWavFile(context)
        val spkEncoderFile = modelFile(context, "spk-encoder.gguf")
        val embFile = ZonosModelStorage.speakerEmbeddingFile(context)
        if (!wavFile.exists() || !spkEncoderFile.exists()) return false

        val ok = ZonosNativeBridge.extractSpeakerEmbedding(
            wavPath = wavFile.absolutePath,
            spkEncoderPath = spkEncoderFile.absolutePath,
            outEmbPath = embFile.absolutePath
        )
        if (!ok || !ZonosNativeBridge.isValidSpeakerEmbeddingFile(embFile)) {
            return false
        }
        SystemVoiceSampler.clearNeedsEmbeddingExtraction(context)
        return true
    }

    private fun modelFile(context: Context, fileName: String): File =
        File(ZonosModelStorage.modelsDir(context), fileName)

    private fun recordFallback(reason: ZonosFallbackReason, detail: String) {
        _uiState.update {
            it.copy(
                lastFallbackReason = detail,
                statusMessage = "Fallback: ${reason.label}"
            )
        }
    }

    private fun cancelIdleUnloadTimer() {
        synchronized(idleLock) {
            idleGeneration.incrementAndGet()
            idleUnloadFuture?.cancel(false)
            idleUnloadFuture = null
        }
    }

    private fun scheduleIdleUnloadIfLoaded() {
        if (!ZonosNativeBridge.isEngineReady()) return
        synchronized(idleLock) {
            idleUnloadFuture?.cancel(false)
            val stamp = idleGeneration.incrementAndGet()
            idleUnloadFuture = idleScheduler.schedule({
                if (stamp == idleGeneration.get() && queue.isEmpty() && !workerBusy.get()) {
                    releaseEngineAsync("idle")
                }
            }, ZonosRamGuardPolicy.IDLE_UNLOAD_DELAY_MS, TimeUnit.MILLISECONDS)
        }
    }
}
