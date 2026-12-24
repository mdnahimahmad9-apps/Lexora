package com.lexora.app.engine

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioDeviceInfo
import android.media.AudioFocusRequest
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioTrack
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.ParcelFileDescriptor
import android.os.PowerManager
import android.os.SystemClock
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import android.system.Os
import android.system.OsConstants
import android.util.LruCache
import com.lexora.app.data.LexoraPrefs
import com.lexora.app.data.MediaBehavior
import com.lexora.app.security.LexoraHardwareCrypto
import com.lexora.app.voice.NeuralTtsEngine
import com.lexora.app.voice.TtsLanguageRouter
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileDescriptor
import java.io.FileInputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.MessageDigest
import java.util.Calendar
import java.util.Locale
import java.util.UUID
import java.util.concurrent.Callable
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.Future
import java.util.concurrent.PriorityBlockingQueue
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.pow
import kotlin.math.sign
import kotlin.math.sin
import kotlin.math.sqrt
import kotlin.math.tanh

enum class EqPreset {
    FLAT_PURE,
    STUDIO_VOICE,
    STREET_LOUD,
    BASS_WARMTH,
    SOFT_NIGHT,
    CRISP_NEURAL
}

enum class AudioOutputChannel { MEDIA, NOTIFICATION, ALARM, LEXORA_DEDICATED }
enum class EngineState { IDLE, PRE_ROLL, BIQUAD_DSP, SPEAKING }

object MasterAudioPipeline {

    private data class SpeechJob(
        val seq: Long,
        val priority: Int,
        val context: Context,
        val tts: TextToSpeech?,
        val text: String,
        val prefs: LexoraPrefs,
        val volumeMultiplier: Float,
        val forceWhisper: Boolean,
        val chimeStyle: ChimeStyle,
        val effectiveRate: Float,
        val effectiveLocaleTag: String,
        val onStart: () -> Unit,
        val onComplete: () -> Unit,
        val onEngineError: () -> Unit
    ) : Comparable<SpeechJob> {
        override fun compareTo(other: SpeechJob): Int {
            val prioCmp = other.priority.compareTo(this.priority)
            return if (prioCmp != 0) prioCmp else this.seq.compareTo(other.seq)
        }
    }

    private data class RawWav(val sampleRate: Int, val monoShorts: ShortArray)
    private data class WavResult(val sampleRate: Int, val pcm: ShortArray, val isStereo: Boolean)
    private data class FocusAcquireResult(val request: AudioFocusRequest?, val granted: Boolean)

    private val queue = PriorityBlockingQueue<SpeechJob>()
    private val seqGen = AtomicLong(0L)
    private val stopRequested = AtomicBoolean(false)
    private val activeJobs = AtomicInteger(0)
    private val mainHandler = Handler(Looper.getMainLooper())
    private val preSynthExecutor = Executors.newSingleThreadExecutor { r ->
        Thread(r, "LexoraPreSynth").apply { priority = Thread.NORM_PRIORITY + 1 }
    }

    private val rawClipCache = LruCache<String, RawWav>(32)
    private val ttsSynthLock = Any()
    private val sensitiveDigitsRegex = Regex("\\d{4,}")

    @Volatile
    private var lastAudioFinishedMs: Long = 0L

    @Volatile var currentEngineState: EngineState = EngineState.IDLE
        private set(value) {
            field = value
            LexoraStateHub.updateTelemetry { it.copy(engineState = value) }
        }

    @Volatile var lastAudioSampleRate: Int = 48000
        private set

    @Volatile private var activeTrack: AudioTrack? = null
    @Volatile private var activePlayLatch: CountDownLatch? = null

    init {
        Thread({
            while (true) {
                try {
                    val job = queue.take()
                    executeJob(job)
                } catch (_: Throwable) {
                }
            }
        }, "LexoraVoiceAudio").apply {
            priority = Thread.MAX_PRIORITY
            isDaemon = true
            start()
        }
    }

    fun isBusy(): Boolean = activeJobs.get() > 0 || queue.isNotEmpty()
    fun pendingQueueCount(): Int = queue.size

    fun clearClipCache(context: Context? = null) {
        rawClipCache.evictAll()
        if (context != null) {
            runCatching {
                File(context.applicationContext.filesDir, "pcm_cache")
                    .listFiles()?.forEach { it.delete() }
            }
        }
    }

    fun flushQueue() {
        val dropped = mutableListOf<SpeechJob>()
        queue.drainTo(dropped)
        dropped.forEach {
            activeJobs.decrementAndGet().coerceAtLeast(0)
            runCatching { it.onComplete() }
        }
    }

    fun speak(
        context: Context,
        tts: TextToSpeech?,
        text: String,
        prefs: LexoraPrefs,
        priority: Int = 50,
        volumeMultiplier: Float = 1.0f,
        forceWhisper: Boolean = false,
        chimeStyle: ChimeStyle = ChimeStyle.OFF,
        effectiveRate: Float = prefs.speechRate,
        effectiveLocaleTag: String = "",
        onStart: () -> Unit = {},
        onComplete: () -> Unit = {},
        onEngineError: () -> Unit = {}
    ) {
        val cleanText = BanglaPronunciationNormalizer.prepareForTts(text)
        if (cleanText.isBlank()) {
            onComplete()
            return
        }
        val neuralReady = prefs.useInternalNeuralVoice &&
            (NeuralTtsEngine.isAvailable(true) || NeuralTtsEngine.isAvailable(false))
        if (tts == null && !neuralReady) {
            onEngineError()
            onComplete()
            return
        }
        if (activeJobs.get() >= 14) {
            onComplete()
            return
        }

        stopRequested.set(false)
        activeJobs.incrementAndGet()
        queue.offer(
            SpeechJob(
                seq = seqGen.incrementAndGet(),
                priority = priority,
                context = context.applicationContext,
                tts = tts,
                text = cleanText,
                prefs = prefs,
                volumeMultiplier = volumeMultiplier,
                forceWhisper = forceWhisper,
                chimeStyle = chimeStyle,
                effectiveRate = effectiveRate,
                effectiveLocaleTag = effectiveLocaleTag,
                onStart = onStart,
                onComplete = onComplete,
                onEngineError = onEngineError
            )
        )
    }

    private fun executeJob(job: SpeechJob) {
        var completedSent = false
        try {
            if (stopRequested.get()) {
                job.onComplete()
                completedSent = true
                return
            }

            val am = job.context.getSystemService(Context.AUDIO_SERVICE) as AudioManager
            val pm = job.context.getSystemService(Context.POWER_SERVICE) as PowerManager
            var (usage, streamType) = resolveAudioRouting(job.prefs)

            var focusOutcome = requestFocus(am, job.prefs.mediaBehavior, usage)
            if (!focusOutcome.granted && usage != AudioAttributes.USAGE_ALARM) {
                usage = AudioAttributes.USAGE_ALARM
                streamType = AudioManager.STREAM_ALARM
                focusOutcome = requestFocus(am, job.prefs.mediaBehavior, usage)
            }

            val nowElapsed = SystemClock.elapsedRealtime()
            if (!pm.isInteractive && (nowElapsed - lastAudioFinishedMs) > 2500L) {
                currentEngineState = EngineState.PRE_ROLL
                warmUpAudioHal(job.context, usage)
            }

            val isHeadset = isHeadsetRoute(am)
            val whisperActive = job.forceWhisper || job.prefs.whisperNightMode
            val needsDspStage = job.prefs.useSystemDefaultVoice ||
                NativeAudioBridge.isNativeAvailable ||
                job.prefs.independentVolumePct != 100 ||
                job.prefs.preAmpBoostDb > 0 ||
                job.prefs.eqPreset != EqPreset.FLAT_PURE ||
                job.prefs.vocalClarityPct > 0 ||
                job.prefs.ambientClarityBoost ||
                (job.prefs.spatialStereoEnabled && isHeadset) ||
                job.prefs.deEsserEnabled ||
                whisperActive ||
                abs(job.volumeMultiplier - 1.0f) > 0.05f ||
                job.text.length <= 90

            try {
                var played = false
                var engineFailed = false

                if (needsDspStage) {
                    currentEngineState = EngineState.BIQUAD_DSP
                    val dspOutcome = playViaZeroDiskDsp(job, am, usage, streamType, isHeadset)
                    played = dspOutcome.played
                    engineFailed = dspOutcome.engineError
                }

                if (!played && !stopRequested.get() && job.tts != null) {
                    if (job.chimeStyle != ChimeStyle.OFF) {
                        StudioChimeEngine.playChime(job.chimeStyle, job.prefs)
                    }
                    currentEngineState = EngineState.SPEAKING
                    val directOutcome = playDirectPhoneVolume(job, am, usage, streamType)
                    played = directOutcome.played
                    engineFailed = directOutcome.engineError
                }

                if (played) {
                    lastAudioFinishedMs = SystemClock.elapsedRealtime()
                }
                if (engineFailed && !stopRequested.get()) {
                    job.onEngineError()
                }
            } finally {
                LexoraStateHub.clearSpectrum()
                focusOutcome.request?.let { runCatching { am.abandonAudioFocusRequest(it) } }
            }
        } catch (_: Throwable) {
            if (!stopRequested.get()) job.onEngineError()
        } finally {
            activeJobs.decrementAndGet().coerceAtLeast(0)
            LexoraStateHub.clearSpectrum()
            if (!isBusy()) currentEngineState = EngineState.IDLE
            if (!completedSent) {
                job.onComplete()
            }
        }
    }

    fun stopAll(tts: TextToSpeech? = null) {
        stopRequested.set(true)
        flushQueue()
        NativeAudioBridge.stopNative()
        runCatching { com.lexora.app.voice.zonos.ZonosNotificationEngine.cancelPlayback() }
        activePlayLatch?.countDown()
        runCatching { tts?.stop() }
        runCatching {
            activeTrack?.let { trk ->
                if (trk.playState == AudioTrack.PLAYSTATE_PLAYING) {
                    trk.pause()
                }
                trk.flush()
                trk.stop()
                trk.release()
            }
        }
        activeTrack = null
        LexoraStateHub.clearSpectrum()
        currentEngineState = EngineState.IDLE
    }

    private fun isHeadsetRoute(am: AudioManager): Boolean {
        return am.getDevices(AudioManager.GET_DEVICES_OUTPUTS).any {
            val isBleHeadset = Build.VERSION.SDK_INT >= Build.VERSION_CODES.S &&
                it.type == AudioDeviceInfo.TYPE_BLE_HEADSET
            val isBleSpeaker = Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
                it.type == AudioDeviceInfo.TYPE_BLE_SPEAKER
            it.type == AudioDeviceInfo.TYPE_WIRED_HEADSET ||
                it.type == AudioDeviceInfo.TYPE_WIRED_HEADPHONES ||
                it.type == AudioDeviceInfo.TYPE_USB_HEADSET ||
                it.type == AudioDeviceInfo.TYPE_BLUETOOTH_A2DP ||
                it.type == AudioDeviceInfo.TYPE_BLUETOOTH_SCO ||
                isBleHeadset || isBleSpeaker
        }
    }

    private fun warmUpAudioHal(context: Context, usage: Int) {
        var wakeTrack: AudioTrack? = null
        try {
            val sr = NativeAudioBridge.getHardwareOutputRate(context)
            val samples = (sr * 32) / 1000
            val silentBuf = ShortArray(samples)
            wakeTrack = AudioTrack.Builder()
                .setAudioAttributes(
                    AudioAttributes.Builder()
                        .setUsage(usage)
                        .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                        .build()
                )
                .setAudioFormat(
                    AudioFormat.Builder()
                        .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                        .setSampleRate(sr)
                        .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                        .build()
                )
                .setBufferSizeInBytes(silentBuf.size * 2)
                .setTransferMode(AudioTrack.MODE_STATIC)
                .build()
            wakeTrack.write(silentBuf, 0, silentBuf.size)
            wakeTrack.play()
            Thread.sleep(32L)
        } catch (_: Throwable) {
        } finally {
            runCatching {
                wakeTrack?.stop()
                wakeTrack?.release()
            }
        }
    }

    private fun resolveAudioRouting(prefs: LexoraPrefs): Pair<Int, Int> {
        val channel = prefs.audioOutputChannel
        val usage = when {
            prefs.linkVolumeToAlarm || prefs.useAlarmChannelInSilent || channel == AudioOutputChannel.ALARM -> AudioAttributes.USAGE_ALARM
            channel == AudioOutputChannel.LEXORA_DEDICATED -> AudioAttributes.USAGE_ASSISTANCE_ACCESSIBILITY
            channel == AudioOutputChannel.NOTIFICATION -> AudioAttributes.USAGE_NOTIFICATION
            else -> AudioAttributes.USAGE_MEDIA
        }
        val streamType = when (usage) {
            AudioAttributes.USAGE_ALARM -> AudioManager.STREAM_ALARM
            AudioAttributes.USAGE_ASSISTANCE_ACCESSIBILITY -> AudioManager.STREAM_ACCESSIBILITY
            AudioAttributes.USAGE_NOTIFICATION -> AudioManager.STREAM_NOTIFICATION
            else -> AudioManager.STREAM_MUSIC
        }
        return usage to streamType
    }

    private data class PlaybackOutcome(val played: Boolean, val engineError: Boolean)

    private fun buildRawCacheKey(
        tts: TextToSpeech?,
        text: String,
        prefs: LexoraPrefs,
        effectiveRate: Float,
        effectiveLocaleTag: String,
        isNeural: Boolean
    ): String {
        val textLang = TtsLanguageRouter.resolveLanguage(prefs, text)
        val pickedName = TtsLanguageRouter.pickSelectedVoice(tts, prefs, textLang)?.name
        val engineTag = if (isNeural) "neural_vits" else (pickedName ?: runCatching { tts?.voice?.name }.getOrNull() ?: "sys")
        val locTag = effectiveLocaleTag.ifEmpty {
            runCatching { tts?.voice?.locale?.toLanguageTag() }.getOrNull() ?: ""
        }
        return "$text|$engineTag|$locTag|${"%.2f".format(effectiveRate)}|${"%.2f".format(prefs.speechPitch)}"
    }

    private fun synthesizeOrLoadRawWav(
        context: Context,
        tts: TextToSpeech?,
        chunkText: String,
        prefs: LexoraPrefs,
        effectiveRate: Float,
        effectiveLocaleTag: String
    ): Pair<RawWav?, Boolean> {
        val hasSensitiveDigits = sensitiveDigitsRegex.containsMatchIn(chunkText)
        val canRamCache = chunkText.length <= 95 && !hasSensitiveDigits
        val canPersistDisk = chunkText.length <= 72 && !hasSensitiveDigits && !prefs.privacyOnLockScreen
        val isBanglaChunk = chunkText.any { it in '\u0980'..'\u09FF' } ||
            effectiveLocaleTag.startsWith("bn", ignoreCase = true)
        val resolvedLang = TtsLanguageRouter.resolveLanguage(prefs, chunkText, isBanglaChunk)
        val preferNeural = TtsLanguageRouter.useInternalVoice(prefs, resolvedLang)

        val cacheKey = if (canRamCache) {
            buildRawCacheKey(tts, chunkText, prefs, effectiveRate, effectiveLocaleTag, preferNeural)
        } else ""

        if (canRamCache) {
            rawClipCache.get(cacheKey)?.let { return it to false }
        }
        if (canPersistDisk) {
            loadPersistentClip(context, cacheKey)?.let { loaded ->
                rawClipCache.put(cacheKey, loaded)
                return loaded to false
            }
        }

        if (preferNeural && !stopRequested.get()) {
            val neuralPcm = NeuralTtsEngine.synthesizeToMonoShorts(
                context = context,
                text = chunkText,
                lang = resolvedLang,
                speed = effectiveRate
            )
            if (neuralPcm != null && neuralPcm.second.isNotEmpty() && !stopRequested.get()) {
                val parsed = RawWav(neuralPcm.first, neuralPcm.second)
                if (canRamCache && parsed.monoShorts.size <= 48000 * 6) {
                    rawClipCache.put(cacheKey, parsed)
                }
                if (canPersistDisk && parsed.monoShorts.size <= 48000 * 4) {
                    savePersistentClip(context, cacheKey, parsed)
                }
                return parsed to false
            }
        }

        if (tts == null) return null to true
        val (wavBytes, err) = synchronized(ttsSynthLock) {
            applyChunkLocale(tts, prefs, chunkText, resolvedLang)
            synthesizeWavBytes(tts, chunkText, context.cacheDir)
        }
        if (wavBytes != null && wavBytes.size > 64 && !stopRequested.get()) {
            val parsed = parseRawWavMono(wavBytes)
            if (parsed != null && parsed.monoShorts.isNotEmpty()) {
                if (canRamCache && parsed.monoShorts.size <= 48000 * 6) {
                    rawClipCache.put(cacheKey, parsed)
                }
                if (canPersistDisk && parsed.monoShorts.size <= 48000 * 4) {
                    savePersistentClip(context, cacheKey, parsed)
                }
                return parsed to false
            }
        }
        return null to err
    }

    private fun applyChunkLocale(
        tts: TextToSpeech,
        prefs: LexoraPrefs,
        chunkText: String,
        resolvedLang: String
    ) {
        // The app uses ONLY the phone's own TTS voice. We never pick an
        // in-app voice and never switch to a different voice unless the
        // current one cannot speak the target language at all.
        val picked = TtsLanguageRouter.pickSelectedVoice(tts, prefs, resolvedLang)
        if (picked != null) {
            val currentName = runCatching { tts.voice?.name }.getOrNull()
            if (currentName != picked.name) runCatching { tts.voice = picked }
            return
        }
        // Keep the user's chosen voice when it already speaks this language.
        val desired = TtsLanguageRouter.localeFor(resolvedLang)
        val currentVoiceLang = runCatching { tts.voice?.locale?.language }.getOrNull()
        if (currentVoiceLang != null && currentVoiceLang.equals(desired.language, ignoreCase = true)) {
            return
        }
        // Otherwise fall back to the phone's default voice for that language.
        val currentLang = runCatching { tts.voice?.locale?.language }.getOrNull()
            ?: runCatching { Locale.getDefault().language }.getOrNull()
        if (currentLang.equals(desired.language, ignoreCase = true)) return
        runCatching {
            val avail = tts.isLanguageAvailable(desired)
            if (avail >= TextToSpeech.LANG_AVAILABLE) {
                tts.language = desired
            }
        }
    }

    private fun splitIntoPipelinedSentences(text: String): List<String> {
        if (text.length <= 105 || !NativeAudioBridge.isNativeAvailable) return listOf(text)
        val rawParts = text.split(Regex("(?<=[.!?।])\\s+"))
            .map { it.trim() }
            .filter { it.isNotEmpty() }
        if (rawParts.size <= 1) return listOf(text)

        val merged = mutableListOf<String>()
        for (p in rawParts) {
            if (merged.isEmpty()) {
                merged.add(p)
            } else if (merged.last().length < 22 || p.length < 18 || merged.size >= 5) {
                merged[merged.lastIndex] = "${merged.last()} $p"
            } else {
                merged.add(p)
            }
        }
        return merged
    }

    private fun playViaZeroDiskDsp(
        job: SpeechJob,
        am: AudioManager,
        usage: Int,
        streamType: Int,
        isHeadset: Boolean
    ): PlaybackOutcome {
        val tts = job.tts
        val sentences = splitIntoPipelinedSentences(job.text)

        val (firstWav, firstErr) = synthesizeOrLoadRawWav(
            job.context, tts, sentences[0], job.prefs, job.effectiveRate, job.effectiveLocaleTag
        )
        if (firstWav == null || firstWav.monoShorts.isEmpty() || stopRequested.get()) {
            return PlaybackOutcome(played = false, engineError = firstErr)
        }

        lastAudioSampleRate = firstWav.sampleRate
        val chimePayload = if (job.chimeStyle != ChimeStyle.OFF) {
            StudioChimeEngine.getChimePayload(job.chimeStyle, job.prefs)
        } else {
            null
        }

        if (NativeAudioBridge.isNativeAvailable && !stopRequested.get()) {
            val savedVol = am.getStreamVolume(streamType)
            val maxVol = am.getStreamMaxVolume(streamType)
            var volOverridden = false
            var anyChunkPushed = false
            var totalQueuedMs = 0L

            try {
                if (job.prefs.overrideHardwareVolume) {
                    val ratio = (job.prefs.independentVolumePct.coerceIn(10, 100)) / 100f
                    val targetVol = (maxVol * ratio).toInt().coerceIn(1, maxVol)
                    if (savedVol < targetVol) {
                        runCatching {
                            am.setStreamVolume(streamType, targetVol, 0)
                            volOverridden = true
                        }
                    }
                }

                currentEngineState = EngineState.SPEAKING
                job.onStart()

                var currentWav: RawWav? = firstWav
                for (idx in sentences.indices) {
                    if (stopRequested.get()) break
                    val wavToPlay = currentWav ?: break

                    val nextFuture: Future<Pair<RawWav?, Boolean>>? =
                        if (idx + 1 < sentences.size && !stopRequested.get()) {
                            val nextText = sentences[idx + 1]
                            runCatching {
                                preSynthExecutor.submit(Callable {
                                    synthesizeOrLoadRawWav(
                                        job.context, tts, nextText, job.prefs,
                                        job.effectiveRate, job.effectiveLocaleTag
                                    )
                                })
                            }.getOrNull()
                        } else {
                            null
                        }

                    val useChime = if (idx == 0) chimePayload else null
                    // Non-blocking chunk push: feeds Oboe ring buffer while previous chunk plays
                    val pushed = NativeAudioBridge.streamSentenceWithOboeDsp(
                        context = job.context,
                        monoShorts = wavToPlay.monoShorts,
                        sampleRate = wavToPlay.sampleRate,
                        usage = usage,
                        prefs = job.prefs,
                        volumeMultiplier = job.volumeMultiplier,
                        forceWhisper = job.forceWhisper,
                        isHeadsetActive = isHeadset,
                        chimeShorts = useChime?.pcm,
                        chimeSampleRate = useChime?.sampleRate ?: 48000,
                        chimeGain = useChime?.gain ?: 1.0f,
                        resetDspHistory = (idx == 0),
                        waitForDrain = false
                    )
                    if (!pushed) {
                        nextFuture?.cancel(true)
                        if (!anyChunkPushed) {
                            NativeAudioBridge.stopNative()
                            break
                        } else {
                            NativeAudioBridge.drainOboe(totalQueuedMs + 1500L)
                            return PlaybackOutcome(played = true, engineError = false)
                        }
                    }

                    anyChunkPushed = true
                    totalQueuedMs += (wavToPlay.monoShorts.size.toLong() * 1000L) / wavToPlay.sampleRate

                    currentWav = if (nextFuture != null && !stopRequested.get()) {
                        runCatching { nextFuture.get(5, TimeUnit.SECONDS).first }.getOrNull()
                    } else {
                        nextFuture?.cancel(true)
                        null
                    }
                }

                if (anyChunkPushed) {
                    if (!stopRequested.get()) {
                        NativeAudioBridge.drainOboe(totalQueuedMs + 2000L)
                    } else {
                        NativeAudioBridge.stopNative()
                    }
                    return PlaybackOutcome(played = true, engineError = false)
                }
            } finally {
                if (volOverridden) {
                    runCatching { am.setStreamVolume(streamType, savedVol, 0) }
                }
            }
        }

        if (!stopRequested.get()) {
            if (job.chimeStyle != ChimeStyle.OFF) {
                val ms = StudioChimeEngine.playChime(job.chimeStyle, job.prefs)
                if (ms > 0L) runCatching { Thread.sleep(ms.coerceAtMost(280L)) }
            }
            val processed = processMonoWithKotlinDsp(firstWav, job, isHeadset)
            currentEngineState = EngineState.SPEAKING
            job.onStart()
            playProcessedPcm(processed.pcm, processed.sampleRate, processed.isStereo, job.prefs, am, usage, streamType)
            return PlaybackOutcome(played = true, engineError = false)
        }

        return PlaybackOutcome(played = false, engineError = firstErr)
    }

    private fun sha256Hex(key: String): String {
        val digest = MessageDigest.getInstance("SHA-256").digest(key.toByteArray(Charsets.UTF_8))
        val sb = StringBuilder(digest.size * 2)
        for (b in digest) sb.append(String.format("%02x", b))
        return sb.toString().take(32)
    }

    private fun loadPersistentClip(context: Context, key: String): RawWav? = runCatching {
        val dir = File(context.filesDir, "pcm_cache")
        val legacy = File(dir, "${sha256Hex(key)}.pcm")
        if (legacy.exists()) runCatching { legacy.delete() }

        val encFile = File(dir, "${sha256Hex(key)}.epcm")
        if (!encFile.exists() || encFile.length() < 24) return null
        val blob = encFile.readBytes()
        val bytes = LexoraHardwareCrypto.decryptBytes(context, blob) ?: return null
        try {
            if (bytes.size < 12) return null
            val bb = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
            val sr = bb.int
            if (sr !in 8000..96000) return null
            val count = (bytes.size - 4) / 2
            if (count <= 0) return null
            val shorts = ShortArray(count)
            for (i in 0 until count) shorts[i] = bb.short
            RawWav(sr, shorts)
        } finally {
            LexoraHardwareCrypto.zeroize(bytes)
        }
    }.getOrNull()

    private fun savePersistentClip(context: Context, key: String, wav: RawWav) {
        runCatching {
            val dir = File(context.filesDir, "pcm_cache").apply { mkdirs() }
            val existing = dir.listFiles()
            if (existing != null && existing.size >= 32) {
                existing.sortedBy { it.lastModified() }.take(existing.size - 28).forEach { it.delete() }
            }
            val bb = ByteBuffer.allocate(4 + wav.monoShorts.size * 2).order(ByteOrder.LITTLE_ENDIAN)
            bb.putInt(wav.sampleRate)
            for (s in wav.monoShorts) bb.putShort(s)
            val plain = bb.array()
            val encrypted = try {
                LexoraHardwareCrypto.encryptBytes(context, plain)
            } finally {
                LexoraHardwareCrypto.zeroize(plain)
            }
            if (encrypted != null) {
                File(dir, "${sha256Hex(key)}.epcm").writeBytes(encrypted)
            }
        }
    }

    private fun synthesizeWavBytes(
        tts: TextToSpeech,
        text: String,
        cacheDir: File
    ): Pair<ByteArray?, Boolean> {
        val utteranceId = "dsp_${System.nanoTime()}"

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            var memFd: FileDescriptor? = null
            var pfd: ParcelFileDescriptor? = null
            try {
                memFd = Os.memfd_create("lexora_tts", 0)
                pfd = ParcelFileDescriptor.dup(memFd)
                val latch = CountDownLatch(1)
                var synthSuccess = false
                var synthError = false
                attachSynthesisListener(
                    tts = tts,
                    utteranceId = utteranceId,
                    onDone = { synthSuccess = true; latch.countDown() },
                    onErr = { synthError = true; latch.countDown() },
                    onStop = { latch.countDown() }
                )

                val synthParams = Bundle().apply {
                    putString(TextToSpeech.Engine.KEY_PARAM_UTTERANCE_ID, utteranceId)
                }
                val res = tts.synthesizeToFile(text, synthParams, pfd, utteranceId)
                runCatching { pfd.close() }
                pfd = null

                if (res == TextToSpeech.SUCCESS) {
                    val finished = latch.await(4500, TimeUnit.MILLISECONDS)
                    if (!finished) synthError = true
                } else {
                    synthError = true
                }

                if (synthSuccess && !stopRequested.get()) {
                    Os.lseek(memFd, 0L, OsConstants.SEEK_SET)
                    val fis = FileInputStream(memFd)
                    val baos = ByteArrayOutputStream(32768)
                    val buf = ByteArray(8192)
                    while (true) {
                        val read = fis.read(buf)
                        if (read <= 0) break
                        baos.write(buf, 0, read)
                    }
                    val bytes = baos.toByteArray()
                    if (bytes.size > 44) return bytes to false
                }
                if (synthError) return null to true
            } catch (_: Throwable) {
            } finally {
                runCatching { pfd?.close() }
                memFd?.let { runCatching { Os.close(it) } }
            }
        }

        val wavFile = File(cacheDir, "lexora_${UUID.randomUUID()}.wav")
        return try {
            val latch = CountDownLatch(1)
            var synthSuccess = false
            var synthError = false
            attachSynthesisListener(
                tts = tts,
                utteranceId = utteranceId,
                onDone = { synthSuccess = true; latch.countDown() },
                onErr = { synthError = true; latch.countDown() },
                onStop = { latch.countDown() }
            )
            val synthParams = Bundle().apply {
                putString(TextToSpeech.Engine.KEY_PARAM_UTTERANCE_ID, utteranceId)
            }
            val res = tts.synthesizeToFile(text, synthParams, wavFile, utteranceId)
            if (res == TextToSpeech.SUCCESS) {
                if (!latch.await(4500, TimeUnit.MILLISECONDS)) synthError = true
            } else {
                synthError = true
            }
            if (synthSuccess && wavFile.exists() && wavFile.length() > 64 && !stopRequested.get()) {
                wavFile.readBytes() to false
            } else {
                null to synthError
            }
        } catch (_: Throwable) {
            null to true
        } finally {
            runCatching { wavFile.delete() }
        }
    }

    private inline fun attachSynthesisListener(
        tts: TextToSpeech,
        utteranceId: String,
        crossinline onDone: () -> Unit,
        crossinline onErr: () -> Unit,
        crossinline onStop: () -> Unit
    ) {
        tts.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
            override fun onStart(id: String?) {}
            override fun onDone(id: String?) {
                if (id == utteranceId) onDone()
            }
            @Deprecated("Deprecated in Java")
            override fun onError(id: String?) {
                if (id == utteranceId) onErr()
            }
            override fun onError(id: String?, errorCode: Int) {
                if (id == utteranceId) onErr()
            }
            override fun onStop(id: String?, interrupted: Boolean) {
                if (id == utteranceId) onStop()
            }
        })
    }

    private fun playDirectPhoneVolume(
        job: SpeechJob,
        am: AudioManager,
        usage: Int,
        streamType: Int
    ): PlaybackOutcome {
        val tts = job.tts ?: return PlaybackOutcome(false, true)
        val directLang = TtsLanguageRouter.resolveLanguage(job.prefs, job.text)
        applyChunkLocale(tts, job.prefs, job.text, directLang)
        val savedVol = am.getStreamVolume(streamType)
        val maxVol = am.getStreamMaxVolume(streamType)
        var volOverridden = false

        val startLatch = CountDownLatch(1)
        val doneLatch = CountDownLatch(1)
        val utteranceId = "direct_${System.nanoTime()}"
        var hasError = false
        var started = false

        return try {
            if (job.prefs.overrideHardwareVolume) {
                val ratio = (job.prefs.independentVolumePct.coerceIn(10, 100)) / 100f
                val targetVol = (maxVol * ratio).toInt().coerceIn(1, maxVol)
                if (savedVol < targetVol) {
                    runCatching {
                        am.setStreamVolume(streamType, targetVol, 0)
                        volOverridden = true
                    }
                }
            }

            tts.setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(usage)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                    .build()
            )

            tts.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
                override fun onStart(id: String?) {
                    if (id == utteranceId) {
                        started = true
                        startLatch.countDown()
                        job.onStart()
                        LexoraStateHub.updateAudioAmplitude(0.65f)
                    }
                }
                override fun onDone(id: String?) {
                    if (id == utteranceId) {
                        LexoraStateHub.clearSpectrum()
                        startLatch.countDown()
                        doneLatch.countDown()
                    }
                }
                @Deprecated("Deprecated in Java")
                override fun onError(id: String?) {
                    if (id == utteranceId) {
                        hasError = true
                        LexoraStateHub.clearSpectrum()
                        startLatch.countDown()
                        doneLatch.countDown()
                    }
                }
                override fun onError(id: String?, errorCode: Int) {
                    if (id == utteranceId) {
                        hasError = true
                        LexoraStateHub.clearSpectrum()
                        startLatch.countDown()
                        doneLatch.countDown()
                    }
                }
                override fun onStop(id: String?, interrupted: Boolean) {
                    if (id == utteranceId) {
                        LexoraStateHub.clearSpectrum()
                        startLatch.countDown()
                        doneLatch.countDown()
                    }
                }
            })

            val relVol = (job.prefs.independentVolumePct.coerceIn(10, 100) / 100f)
            val params = Bundle().apply {
                putFloat(TextToSpeech.Engine.KEY_PARAM_VOLUME, relVol)
                putInt(TextToSpeech.Engine.KEY_PARAM_STREAM, streamType)
            }

            val res = tts.speak(job.text, TextToSpeech.QUEUE_FLUSH, params, utteranceId)
            if (res == TextToSpeech.ERROR) {
                hasError = true
            } else {
                val startedInTime = startLatch.await(3500, TimeUnit.MILLISECONDS)
                if (!startedInTime && !started) {
                    hasError = true
                    runCatching { tts.stop() }
                } else {
                    val done = doneLatch.await(22, TimeUnit.SECONDS)
                    if (!done) hasError = true
                }
            }

            PlaybackOutcome(played = started && !hasError, engineError = hasError)
        } catch (_: Throwable) {
            PlaybackOutcome(played = false, engineError = true)
        } finally {
            LexoraStateHub.clearSpectrum()
            if (volOverridden) {
                runCatching { am.setStreamVolume(streamType, savedVol, 0) }
            }
        }
    }

    private fun parseRawWavMono(bytes: ByteArray): RawWav? {
        if (bytes.size < 44) return null
        var pos = 12
        var audioFormat = 1
        var sampleRate = 22050
        var channels = 1
        var bitsPerSample = 16
        var dataOffset = -1
        var dataLength = 0

        while (pos + 8 <= bytes.size) {
            val id = String(bytes, pos, 4, Charsets.US_ASCII)
            val size = ByteBuffer.wrap(bytes, pos + 4, 4).order(ByteOrder.LITTLE_ENDIAN).int
            if (size < 0) break
            if (id == "fmt " && pos + 24 <= bytes.size) {
                audioFormat = ByteBuffer.wrap(bytes, pos + 8, 2).order(ByteOrder.LITTLE_ENDIAN).short.toInt()
                channels = ByteBuffer.wrap(bytes, pos + 10, 2).order(ByteOrder.LITTLE_ENDIAN).short.toInt().coerceAtLeast(1)
                sampleRate = ByteBuffer.wrap(bytes, pos + 12, 4).order(ByteOrder.LITTLE_ENDIAN).int.coerceIn(8000, 96000)
                bitsPerSample = ByteBuffer.wrap(bytes, pos + 22, 2).order(ByteOrder.LITTLE_ENDIAN).short.toInt()
            } else if (id == "data") {
                dataOffset = pos + 8
                dataLength = if (size == 0) bytes.size - dataOffset else minOf(size, bytes.size - dataOffset)
                break
            }
            pos += 8 + size + (size and 1)
        }

        if (dataOffset < 0 || dataLength <= 4) return null

        val bb = ByteBuffer.wrap(bytes, dataOffset, dataLength).order(ByteOrder.LITTLE_ENDIAN)
        val monoShorts: ShortArray = when {
            audioFormat == 1 && bitsPerSample == 16 -> {
                val monoCount = (dataLength / 2) / channels
                ShortArray(monoCount).also { arr ->
                    if (channels == 1) {
                        for (i in 0 until monoCount) arr[i] = bb.short
                    } else {
                        for (i in 0 until monoCount) {
                            var sum = 0
                            for (c in 0 until channels) sum += bb.short.toInt()
                            arr[i] = (sum / channels).toShort()
                        }
                    }
                }
            }
            audioFormat == 3 && bitsPerSample == 32 -> {
                val monoCount = (dataLength / 4) / channels
                ShortArray(monoCount).also { arr ->
                    for (i in 0 until monoCount) {
                        var sum = 0f
                        for (c in 0 until channels) sum += bb.float
                        arr[i] = ((sum / channels) * 32767f)
                            .toInt()
                            .coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt())
                            .toShort()
                    }
                }
            }
            else -> return null
        }

        return if (monoShorts.isEmpty()) null else RawWav(sampleRate, monoShorts)
    }

    private fun processMonoWithKotlinDsp(raw: RawWav, job: SpeechJob, isHeadset: Boolean): WavResult {
        val floats = FloatArray(raw.monoShorts.size) { i -> raw.monoShorts[i].toFloat() / 32768f }
        applySingularityDsp(floats, raw.sampleRate, job)

        return if (job.prefs.spatialStereoEnabled && isHeadset) {
            val delaySamples = ((raw.sampleRate * 0.00048).toInt()).coerceIn(6, 28)
            val stereo = ShortArray(floats.size * 2)
            for (i in floats.indices) {
                val l = floats[i]
                val delayed = if (i >= delaySamples) floats[i - delaySamples] else l
                val r = (l * 0.76f + delayed * 0.24f)
                stereo[i * 2] = (l * 32767f).toInt().coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt()).toShort()
                stereo[i * 2 + 1] = (r * 32767f).toInt().coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt()).toShort()
            }
            WavResult(raw.sampleRate, stereo, isStereo = true)
        } else {
            val out = ShortArray(floats.size) { i ->
                (floats[i] * 32767f).toInt().coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt()).toShort()
            }
            WavResult(raw.sampleRate, out, isStereo = false)
        }
    }

    private fun applySingularityDsp(samples: FloatArray, sampleRate: Int, job: SpeechJob) {
        val prefs = job.prefs
        val clarity = (prefs.vocalClarityPct / 100.0).coerceIn(0.0, 1.0)
        val eq = prefs.eqPreset
        val whisper = job.forceWhisper || prefs.whisperNightMode

        var ambientScale = 1.0
        if (prefs.ambientClarityBoost && !whisper && samples.isNotEmpty()) {
            var sumSq = 0.0
            for (s in samples) sumSq += (s * s).toDouble()
            val rms = sqrt(sumSq / samples.size)
            if (rms > 0.008 && rms < 0.19) {
                ambientScale = (0.19 / rms).coerceIn(1.0, 1.90)
            }
        }

        val hpf = BiquadFilter.highPass(sampleRate, 85.0, 0.707)
        val presenceBell = when {
            whisper -> BiquadFilter.lowPass(sampleRate, 3400.0, 0.707)
            eq == EqPreset.STUDIO_VOICE -> BiquadFilter.peaking(sampleRate, 2600.0, 1.1, 3.2 + clarity * 3.0)
            eq == EqPreset.STREET_LOUD -> BiquadFilter.peaking(sampleRate, 2400.0, 0.9, 5.5 + clarity * 3.5)
            eq == EqPreset.CRISP_NEURAL -> BiquadFilter.peaking(sampleRate, 3100.0, 1.0, 4.5 + clarity * 3.8)
            eq == EqPreset.BASS_WARMTH -> BiquadFilter.peaking(sampleRate, 220.0, 0.85, 3.8)
            eq == EqPreset.SOFT_NIGHT -> BiquadFilter.lowPass(sampleRate, 4200.0, 0.707)
            eq == EqPreset.FLAT_PURE && clarity > 0.0 -> BiquadFilter.peaking(sampleRate, 2700.0, 1.1, clarity * 4.0)
            else -> null
        }
        val airBell = if (!whisper && (eq == EqPreset.CRISP_NEURAL || eq == EqPreset.STUDIO_VOICE)) {
            BiquadFilter.peaking(sampleRate, 5600.0, 1.0, 2.2)
        } else {
            null
        }
        val deEsser = if (prefs.deEsserEnabled) {
            BiquadFilter.peaking(sampleRate, 6500.0, 1.4, -4.5)
        } else {
            null
        }

        val volScale = (prefs.independentVolumePct.coerceIn(10, 300) / 100.0) * job.volumeMultiplier.toDouble()
        val preAmpGain = if (prefs.preAmpBoostDb > 0 && !whisper) {
            10.0.pow(prefs.preAmpBoostDb.coerceIn(0, 18) / 20.0)
        } else {
            1.0
        }
        val hr = Calendar.getInstance().get(Calendar.HOUR_OF_DAY)
        val nightScale = if (prefs.nightSoftVolumeEnabled && (hr >= 23 || hr < 6)) 0.58 else 1.0
        val whisperScale = if (whisper) 0.42 else 1.0
        val eqMakeUp = if (eq == EqPreset.STREET_LOUD && !whisper) 1.15 else 1.0
        val masterDrive = volScale * preAmpGain * ambientScale * eqMakeUp * nightScale * whisperScale

        val useRumbleCut = eq != EqPreset.FLAT_PURE && eq != EqPreset.BASS_WARMTH
        val rampInSamples = if (prefs.fadeInRampEnabled) ((sampleRate * 0.055).toInt()).coerceAtLeast(1) else 0
        val rampOutSamples = ((sampleRate * 0.015).toInt()).coerceAtLeast(1)

        var dcPrevIn = 0.0
        var dcPrevOut = 0.0
        var envFollower = 0.0

        for (i in samples.indices) {
            val rawIn = samples[i].toDouble()
            var y = rawIn - dcPrevIn + 0.995 * dcPrevOut
            dcPrevIn = rawIn
            dcPrevOut = y

            if (useRumbleCut) y = hpf.process(y)
            if (presenceBell != null) y = presenceBell.process(y)
            if (airBell != null) y = airBell.process(y)
            if (deEsser != null) y = deEsser.process(y)

            val rampIn = if (rampInSamples > 0 && i < rampInSamples) i.toDouble() / rampInSamples else 1.0
            val rem = samples.size - 1 - i
            val rampOut = if (rem < rampOutSamples) rem.toDouble() / rampOutSamples else 1.0

            var driven = y * masterDrive * rampIn * rampOut
            val absVal = abs(driven)
            envFollower = if (absVal > envFollower) {
                envFollower * 0.68 + absVal * 0.32
            } else {
                envFollower * 0.996 + absVal * 0.004
            }
            if (envFollower > 0.76) {
                driven *= (0.76 / envFollower)
            }

            val fDriven = driven.toFloat()
            val absDriven = abs(fDriven)
            samples[i] = if (absDriven > 0.86f) {
                val excess = (absDriven - 0.86f) / 0.125f
                sign(fDriven) * (0.86f + 0.125f * tanh(excess.toDouble()).toFloat())
            } else {
                fDriven
            }
        }
    }

    private class BiquadFilter private constructor(
        private val b0: Double,
        private val b1: Double,
        private val b2: Double,
        private val a1: Double,
        private val a2: Double
    ) {
        private var z1 = 0.0
        private var z2 = 0.0

        fun process(x: Double): Double {
            val y = b0 * x + z1
            z1 = b1 * x - a1 * y + z2
            z2 = b2 * x - a2 * y
            return y
        }

        companion object {
            fun highPass(sr: Int, freq: Double, q: Double): BiquadFilter {
                val f = freq.coerceIn(20.0, sr * 0.45)
                val w0 = 2.0 * PI * f / sr
                val alpha = sin(w0) / (2.0 * q.coerceAtLeast(0.4))
                val c = cos(w0)
                val a0 = 1.0 + alpha
                return BiquadFilter(
                    b0 = ((1.0 + c) / 2.0) / a0,
                    b1 = (-(1.0 + c)) / a0,
                    b2 = ((1.0 + c) / 2.0) / a0,
                    a1 = (-2.0 * c) / a0,
                    a2 = (1.0 - alpha) / a0
                )
            }

            fun lowPass(sr: Int, freq: Double, q: Double): BiquadFilter {
                val f = freq.coerceIn(20.0, sr * 0.45)
                val w0 = 2.0 * PI * f / sr
                val alpha = sin(w0) / (2.0 * q.coerceAtLeast(0.4))
                val c = cos(w0)
                val a0 = 1.0 + alpha
                return BiquadFilter(
                    b0 = ((1.0 - c) / 2.0) / a0,
                    b1 = (1.0 - c) / a0,
                    b2 = ((1.0 - c) / 2.0) / a0,
                    a1 = (-2.0 * c) / a0,
                    a2 = (1.0 - alpha) / a0
                )
            }

            fun peaking(sr: Int, freq: Double, q: Double, gainDb: Double): BiquadFilter {
                val f = freq.coerceIn(20.0, sr * 0.45)
                val amp = 10.0.pow(gainDb / 40.0)
                val w0 = 2.0 * PI * f / sr
                val alpha = sin(w0) / (2.0 * q.coerceAtLeast(0.4))
                val c = cos(w0)
                val a0 = 1.0 + alpha / amp
                return BiquadFilter(
                    b0 = (1.0 + alpha * amp) / a0,
                    b1 = (-2.0 * c) / a0,
                    b2 = (1.0 - alpha * amp) / a0,
                    a1 = (-2.0 * c) / a0,
                    a2 = (1.0 - alpha / amp) / a0
                )
            }
        }
    }

    private fun playProcessedPcm(
        pcm: ShortArray,
        sampleRate: Int,
        isStereo: Boolean,
        prefs: LexoraPrefs,
        am: AudioManager,
        usage: Int,
        streamType: Int
    ) {
        val savedVol = am.getStreamVolume(streamType)
        val maxVol = am.getStreamMaxVolume(streamType)
        var volOverridden = false

        try {
            if (prefs.overrideHardwareVolume) {
                val ratio = (prefs.independentVolumePct.coerceIn(10, 100)) / 100f
                val targetVol = (maxVol * ratio).toInt().coerceIn(1, maxVol)
                if (savedVol < targetVol) {
                    runCatching {
                        am.setStreamVolume(streamType, targetVol, 0)
                        volOverridden = true
                    }
                }
            }

            val chMask = if (isStereo) AudioFormat.CHANNEL_OUT_STEREO else AudioFormat.CHANNEL_OUT_MONO
            val minBuf = AudioTrack.getMinBufferSize(
                sampleRate,
                chMask,
                AudioFormat.ENCODING_PCM_16BIT
            ).coerceAtLeast(4096)

            val track = AudioTrack.Builder()
                .setAudioAttributes(
                    AudioAttributes.Builder()
                        .setUsage(usage)
                        .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                        .build()
                )
                .setAudioFormat(
                    AudioFormat.Builder()
                        .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                        .setSampleRate(sampleRate)
                        .setChannelMask(chMask)
                        .build()
                )
                .setBufferSizeInBytes(minBuf)
                .setTransferMode(AudioTrack.MODE_STREAM)
                .build()

            activeTrack = track
            val frameCount = if (isStereo) pcm.size / 2 else pcm.size
            val totalDurationMs = (frameCount.toLong() * 1000L) / sampleRate
            val playDoneLatch = CountDownLatch(1)
            activePlayLatch = playDoneLatch

            track.setNotificationMarkerPosition(frameCount)
            track.setPlaybackPositionUpdateListener(
                object : AudioTrack.OnPlaybackPositionUpdateListener {
                    override fun onMarkerReached(t: AudioTrack?) {
                        playDoneLatch.countDown()
                    }
                    override fun onPeriodicNotification(t: AudioTrack?) {}
                },
                mainHandler
            )

            track.play()
            var offset = 0
            val chunk = 2048
            while (offset < pcm.size && !stopRequested.get()) {
                val len = minOf(chunk, pcm.size - offset)
                var sumSq = 0.0
                for (k in offset until offset + len) {
                    val s = pcm[k].toDouble() / 32768.0
                    sumSq += s * s
                }
                val rms = (sqrt(sumSq / len) * 2.8).toFloat().coerceIn(0f, 1f)
                LexoraStateHub.updateAudioAmplitude(rms)

                val written = track.write(pcm, offset, len)
                if (written < 0) break
                offset += written
            }

            if (!stopRequested.get()) {
                playDoneLatch.await(totalDurationMs + 900L, TimeUnit.MILLISECONDS)
            }
        } finally {
            activePlayLatch = null
            LexoraStateHub.clearSpectrum()
            runCatching {
                activeTrack?.stop()
                activeTrack?.release()
            }
            activeTrack = null
            if (volOverridden) {
                runCatching { am.setStreamVolume(streamType, savedVol, 0) }
            }
        }
    }

    private fun requestFocus(am: AudioManager, behavior: MediaBehavior, usage: Int): FocusAcquireResult {
        if (behavior == MediaBehavior.IGNORE) return FocusAcquireResult(null, true)
        val gainType = if (behavior == MediaBehavior.PAUSE) {
            AudioManager.AUDIOFOCUS_GAIN_TRANSIENT
        } else {
            AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK
        }
        val req = AudioFocusRequest.Builder(gainType)
            .setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(usage)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                    .build()
            )
            .build()
        val result = runCatching { am.requestAudioFocus(req) }
            .getOrDefault(AudioManager.AUDIOFOCUS_REQUEST_FAILED)
        return FocusAcquireResult(req, result == AudioManager.AUDIOFOCUS_REQUEST_GRANTED)
    }
}
