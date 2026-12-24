package com.lexora.app.service

import android.Manifest
import android.annotation.SuppressLint
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioRecord
import android.media.MediaRecorder
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.PowerManager
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.speech.tts.TextToSpeech
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import com.lexora.app.MainActivity
import com.lexora.app.R
import com.lexora.app.data.LexoraPrefs
import com.lexora.app.engine.ChimeStyle
import com.lexora.app.engine.MasterAudioPipeline
import com.lexora.app.engine.StudioChimeEngine
import com.lexora.app.security.AntiTheftManager
import com.lexora.app.voice.ClosedDomainVoiceRouter
import com.lexora.app.voice.NativeWakeBridge
import com.lexora.app.voice.NeuralTtsEngine
import com.lexora.app.voice.OwnerVoiceBiometricEngine
import com.lexora.app.voice.SherpaAssetModelManager
import com.lexora.app.voice.TtsLanguageRouter
import com.lexora.app.voice.VoiceAnswerPayload
import com.lexora.app.voice.VoiceSlot
import com.k2fsa.sherpa.onnx.FeatureConfig
import com.k2fsa.sherpa.onnx.KeywordSpotter
import com.k2fsa.sherpa.onnx.KeywordSpotterConfig
import com.k2fsa.sherpa.onnx.OnlineModelConfig
import com.k2fsa.sherpa.onnx.OnlineRecognizer
import com.k2fsa.sherpa.onnx.OnlineRecognizerConfig
import com.k2fsa.sherpa.onnx.OnlineStream
import com.k2fsa.sherpa.onnx.OnlineTransducerModelConfig
import com.k2fsa.sherpa.onnx.SileroVadModelConfig
import com.k2fsa.sherpa.onnx.Vad
import com.k2fsa.sherpa.onnx.VadModelConfig
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import java.io.File
import java.util.Locale
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.sqrt

enum class WakeState {
    STOPPED,
    LISTENING,
    WOKEN_ASR,
    SPEAKING,
    PAUSED_BUSY
}

data class WakeTelemetry(
    val state: WakeState = WakeState.STOPPED,
    val liveRms: Float = 0f,
    val noiseFloor: Float = 0.006f,
    val sileroVadActive: Boolean = false,
    val lastVoiceBioScore: Float = 1f,
    val lastHeard: String = "",
    val lastReply: String = ""
)

class LexoraVoiceWakeService : Service(), TextToSpeech.OnInitListener, SensorEventListener {

    companion object {
        private const val CHANNEL_ID = "lexora_voice_wake_guard"
        private const val NOTIF_ID = 944
        private const val PREFS_NAME = "lexora_voice_wake_prefs"
        private const val KEY_WAKE_ENABLED = "wake_enabled"
        private const val KEY_SENSITIVITY = "wake_sensitivity_dist"
        private const val KEY_POCKET_SHAKE = "wake_pocket_shake"

        // v11 anti-replay gate: minimum NEON FFT liveness score (0..1) to accept a spoken command
        private const val LIVENESS_MIN_SCORE = 0.18f

        private val _wakeTelemetry = MutableStateFlow(WakeTelemetry())
        val wakeTelemetry: StateFlow<WakeTelemetry> = _wakeTelemetry.asStateFlow()

        private val trainingPauseFlag = AtomicBoolean(false)

        fun isWakeEnabled(context: Context): Boolean =
            context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                .getBoolean(KEY_WAKE_ENABLED, false)

        fun setWakeEnabled(context: Context, enabled: Boolean) {
            context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                .edit().putBoolean(KEY_WAKE_ENABLED, enabled).apply()
            if (enabled) start(context) else stop(context)
        }

        fun getMatchThreshold(context: Context): Float =
            context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                .getFloat(KEY_SENSITIVITY, 0.78f).coerceIn(0.60f, 0.94f)

        fun setMatchThreshold(context: Context, dist: Float) {
            context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                .edit().putFloat(KEY_SENSITIVITY, dist.coerceIn(0.60f, 0.94f)).apply()
        }

        fun isPocketShakeEnabled(context: Context): Boolean =
            context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                .getBoolean(KEY_POCKET_SHAKE, false)

        fun setPocketShakeEnabled(context: Context, enabled: Boolean) {
            context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                .edit().putBoolean(KEY_POCKET_SHAKE, enabled).apply()
        }

        fun setTrainingPause(paused: Boolean) {
            trainingPauseFlag.set(paused)
        }

        fun start(context: Context) {
            val appCtx = context.applicationContext
            if (ContextCompat.checkSelfPermission(appCtx, Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
                return
            }
            val intent = Intent(appCtx, LexoraVoiceWakeService::class.java)
            runCatching { appCtx.startForegroundService(intent) }
        }

        fun stop(context: Context) {
            val appCtx = context.applicationContext
            runCatching { appCtx.stopService(Intent(appCtx, LexoraVoiceWakeService::class.java)) }
            _wakeTelemetry.update { it.copy(state = WakeState.STOPPED, liveRms = 0f) }
        }
    }

    private lateinit var prefs: LexoraPrefs
    private lateinit var audioManager: AudioManager
    private lateinit var powerManager: PowerManager
    private lateinit var sensorManager: SensorManager
    private val mainHandler = Handler(Looper.getMainLooper())
    private val queryExecutor = Executors.newSingleThreadExecutor { r ->
        Thread(r, "LexoraVoiceQueryIo").apply { isDaemon = true }
    }

    @Volatile private var tts: TextToSpeech? = null
    @Volatile private var ttsReady = false
    private val loopRunning = AtomicBoolean(false)
    private val asrActive = AtomicBoolean(false)
    private var captureThread: Thread? = null
    private var speechRecognizer: SpeechRecognizer? = null
    private var wakeLock: PowerManager.WakeLock? = null

    private var shakeCount = 0
    private var lastShakeAtMs = 0L

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        prefs = LexoraPrefs(applicationContext)
        audioManager = getSystemService(Context.AUDIO_SERVICE) as AudioManager
        powerManager = getSystemService(Context.POWER_SERVICE) as PowerManager
        sensorManager = getSystemService(Context.SENSOR_SERVICE) as SensorManager
        tts = TextToSpeech(applicationContext, this)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (!isWakeEnabled(applicationContext) ||
            ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED
        ) {
            stopSelf()
            return START_NOT_STICKY
        }

        val startedOk = startMicForeground()
        if (!startedOk) {
            stopSelf()
            return START_NOT_STICKY
        }

        startWakeCaptureLoop()
        registerPocketGestureSensor()
        return START_STICKY
    }

    private fun startMicForeground(): Boolean = runCatching {
        val nm = getSystemService(NotificationManager::class.java)
        if (nm.getNotificationChannel(CHANNEL_ID) == null) {
            nm.createNotificationChannel(
                NotificationChannel(
                    CHANNEL_ID,
                    "Lexora Voice Wake",
                    NotificationManager.IMPORTANCE_LOW
                ).apply {
                    setShowBadge(false)
                    enableLights(false)
                    enableVibration(false)
                    setSound(null, null)
                }
            )
        }

        val openPi = PendingIntent.getActivity(
            this,
            945,
            Intent(this, MainActivity::class.java).apply {
                addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP)
            },
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val notif = NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_lexora_tile)
            .setContentTitle(if (prefs.appLanguage == "bn") "Lexora ভয়েস ওয়েক • সক্রিয়" else "Lexora Neural Voice • Active")
            .setContentText(if (prefs.appLanguage == "bn") "সিলেরো VAD + ভয়েস বায়োমেট্রিক + অফলাইন AI" else "Silero VAD + Voice Biometrics + Offline AI")
            .setContentIntent(openPi)
            .setOngoing(true)
            .setSilent(true)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .build()

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            startForeground(NOTIF_ID, notif, ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE)
        } else {
            startForeground(NOTIF_ID, notif)
        }
        true
    }.getOrDefault(false)

    override fun onInit(status: Int) {
        if (status == TextToSpeech.SUCCESS) {
            ttsReady = true
            val targetLoc = if (prefs.appLanguage == "bn") Locale.forLanguageTag("bn-BD") else Locale.ENGLISH
            runCatching { tts?.language = targetLoc }
        }
    }

    private fun createSileroVad(): Vad? = runCatching {
        if (!SherpaAssetModelManager.ensureSileroVadReady(applicationContext)) return@runCatching null
        val vadFile = SherpaAssetModelManager.getSileroVadFile(applicationContext)
        val cfg = VadModelConfig(
            sileroVadModelConfig = SileroVadModelConfig(
                model = vadFile.absolutePath,
                threshold = 0.48f,
                minSilenceDuration = 0.25f,
                minSpeechDuration = 0.16f,
                windowSize = 512,
                maxSpeechDuration = 5.0f
            ),
            sampleRate = 16000,
            numThreads = 1,
            provider = "cpu"
        )
        Vad(assetManager = null, config = cfg)
    }.getOrNull()

    private fun createNeuralKws(): Pair<KeywordSpotter, OnlineStream>? = runCatching {
        if (!SherpaAssetModelManager.ensureKwsReady(applicationContext)) return@runCatching null
        val dir = SherpaAssetModelManager.getKwsDir(applicationContext)
        val bpe = File(dir, "bpe.model")
        val kwFile = File(dir, "lexora_keywords.txt")
        if (!kwFile.exists()) return@runCatching null

        val cfg = KeywordSpotterConfig(
            featConfig = FeatureConfig(sampleRate = 16000, featureDim = 80),
            modelConfig = OnlineModelConfig(
                transducer = OnlineTransducerModelConfig(
                    encoder = File(dir, "encoder.onnx").absolutePath,
                    decoder = File(dir, "decoder.onnx").absolutePath,
                    joiner = File(dir, "joiner.onnx").absolutePath
                ),
                tokens = File(dir, "tokens.txt").absolutePath,
                numThreads = 1,
                debug = false,
                provider = "cpu",
                modelingUnit = if (bpe.exists()) "bpe" else "cjkchar",
                bpeVocab = if (bpe.exists()) bpe.absolutePath else ""
            ),
            maxActivePaths = 4,
            numTrailingBlanks = 1,
            keywordsScore = 1.5f,
            keywordsThreshold = 0.25f,
            keywordsFile = kwFile.absolutePath
        )
        val kws = KeywordSpotter(assetManager = null, config = cfg)
        val stream = kws.createStream()
        kws to stream
    }.getOrNull()

    private fun createBanglaStreamingAsr(): OnlineRecognizer? = runCatching {
        if (!SherpaAssetModelManager.ensureBanglaAsrReady(applicationContext)) return@runCatching null
        val dir = SherpaAssetModelManager.getBanglaAsrDir(applicationContext)
        val bpe = File(dir, "bpe.model")
        val cfg = OnlineRecognizerConfig(
            featConfig = FeatureConfig(sampleRate = 16000, featureDim = 80),
            modelConfig = OnlineModelConfig(
                transducer = OnlineTransducerModelConfig(
                    encoder = File(dir, "encoder.onnx").absolutePath,
                    decoder = File(dir, "decoder.onnx").absolutePath,
                    joiner = File(dir, "joiner.onnx").absolutePath
                ),
                tokens = File(dir, "tokens.txt").absolutePath,
                numThreads = 2,
                debug = false,
                provider = "cpu",
                modelingUnit = if (bpe.exists()) "bpe" else "cjkchar",
                bpeVocab = if (bpe.exists()) bpe.absolutePath else ""
            ),
            decodingMethod = "greedy_search",
            enableEndpoint = true
        )
        OnlineRecognizer(assetManager = null, config = cfg)
    }.getOrNull()

    @SuppressLint("MissingPermission")
    private fun startWakeCaptureLoop() {
        if (!loopRunning.compareAndSet(false, true)) return

        captureThread = Thread({
            val sampleRate = 16000
            val frameSize = 512 // Exact 32ms Silero VAD window @ 16kHz
            val minBuf = AudioRecord.getMinBufferSize(
                sampleRate,
                AudioFormat.CHANNEL_IN_MONO,
                AudioFormat.ENCODING_PCM_16BIT
            ).coerceAtLeast(frameSize * 8)

            var recorder: AudioRecord? = null
            var sileroVad: Vad? = null
            var kwsPair: Pair<KeywordSpotter, OnlineStream>? = null
            var bnAsr: OnlineRecognizer? = null

            try {
                recorder = runCatching {
                    AudioRecord(
                        MediaRecorder.AudioSource.VOICE_RECOGNITION,
                        sampleRate,
                        AudioFormat.CHANNEL_IN_MONO,
                        AudioFormat.ENCODING_PCM_16BIT,
                        minBuf
                    )
                }.getOrNull()

                if (recorder == null || recorder.state != AudioRecord.STATE_INITIALIZED) {
                    recorder?.release()
                    recorder = AudioRecord(
                        MediaRecorder.AudioSource.MIC,
                        sampleRate,
                        AudioFormat.CHANNEL_IN_MONO,
                        AudioFormat.ENCODING_PCM_16BIT,
                        minBuf
                    )
                }

                if (recorder.state != AudioRecord.STATE_INITIALIZED) return@Thread

                sileroVad = createSileroVad()
                kwsPair = createNeuralKws()
                bnAsr = createBanglaStreamingAsr()

                _wakeTelemetry.update { it.copy(sileroVadActive = sileroVad != null) }

                NativeWakeBridge.resetNoiseFloor()
                recorder.startRecording()
                _wakeTelemetry.update { it.copy(state = WakeState.LISTENING) }

                val frame = ShortArray(frameSize)
                val floatFrame = FloatArray(frameSize)
                val metrics = FloatArray(3)
                val preRoll = ArrayDeque<ShortArray>(12)
                val bioRing = ArrayDeque<ShortArray>(42) // ~1.34s rolling audio for voice biometric check
                val utteranceBuf = ArrayList<Short>(sampleRate * 3)
                var inSpeech = false
                var silenceFrames = 0
                var uiTick = 0

                while (loopRunning.get()) {
                    val busy = trainingPauseFlag.get() ||
                        asrActive.get() ||
                        MasterAudioPipeline.isBusy() ||
                        AntiTheftManager.isSirenActive() ||
                        isCallActive()

                    if (busy) {
                        if (recorder.recordingState == AudioRecord.RECORDSTATE_RECORDING) {
                            runCatching { recorder.stop() }
                        }
                        inSpeech = false
                        utteranceBuf.clear()
                        preRoll.clear()
                        bioRing.clear()
                        sileroVad?.clear()
                        if (!asrActive.get()) {
                            _wakeTelemetry.update { it.copy(state = WakeState.PAUSED_BUSY, liveRms = 0f) }
                        }
                        Thread.sleep(90L)
                        continue
                    }

                    if (recorder.recordingState != AudioRecord.RECORDSTATE_RECORDING) {
                        runCatching { recorder.startRecording() }
                        _wakeTelemetry.update { it.copy(state = WakeState.LISTENING) }
                    }

                    val read = recorder.read(frame, 0, frameSize)
                    if (read <= 0) {
                        Thread.sleep(15L)
                        continue
                    }

                    for (i in 0 until read) {
                        floatFrame[i] = frame[i].toFloat() / 32768.0f
                    }
                    if (bioRing.size >= 40) bioRing.removeFirst()
                    bioRing.addLast(frame.copyOf(read))

                    val dspSpeech = NativeWakeBridge.analyzeVadFrame(frame, metrics)
                    val isSpeech = if (sileroVad != null && read == frameSize) {
                        sileroVad.acceptWaveform(floatFrame)
                        val neuralSpeech = sileroVad.isSpeechDetected()
                        if (!sileroVad.empty()) sileroVad.pop()
                        neuralSpeech
                    } else {
                        dspSpeech
                    }

                    uiTick++
                    if (uiTick % 2 == 0) {
                        _wakeTelemetry.update {
                            it.copy(
                                state = WakeState.LISTENING,
                                liveRms = (metrics[0] * 12f).coerceIn(0f, 1f),
                                noiseFloor = metrics[2]
                            )
                        }
                    }

                    // 1) Parallel Neural KWS Stream ("Hey Lexora") + Voice Biometric Gate
                    var kwsWakeTriggered = false
                    kwsPair?.let { (kws, kwsStream) ->
                        if (isSpeech || inSpeech) {
                            kwsStream.acceptWaveform(samples = floatFrame.copyOf(read), sampleRate = sampleRate)
                            while (kws.isReady(kwsStream)) {
                                kws.decode(kwsStream)
                            }
                            val kw = kws.getResult(kwsStream).keyword
                            if (kw.isNotBlank()) {
                                kws.reset(kwsStream)
                                val bioPcm = flattenQueueShorts(bioRing)
                                val (verified, score) = OwnerVoiceBiometricEngine.verifyOwnerVoice(applicationContext, bioPcm)
                                _wakeTelemetry.update { it.copy(lastVoiceBioScore = score) }

                                if (verified) {
                                    kwsWakeTriggered = true
                                    inSpeech = false
                                    utteranceBuf.clear()
                                    preRoll.clear()
                                    _wakeTelemetry.update {
                                        it.copy(state = WakeState.WOKEN_ASR, lastHeard = "Neural KWS: $kw")
                                    }
                                    runBanglaOrFallbackAsrWindow(recorder, sileroVad, bnAsr)
                                } else {
                                    _wakeTelemetry.update {
                                        it.copy(lastHeard = "Voice Bio Rejected (${"%.2f".format(score)})")
                                    }
                                }
                            }
                        }
                    }
                    if (kwsWakeTriggered) continue

                    // 2) C++ NEON MFCC-DTW Personalized Wake & Instant Command Stream
                    if (!inSpeech) {
                        if (preRoll.size >= 10) preRoll.removeFirst()
                        preRoll.addLast(frame.copyOf(read))

                        if (isSpeech) {
                            inSpeech = true
                            silenceFrames = 0
                            utteranceBuf.clear()
                            preRoll.forEach { old ->
                                for (s in old) utteranceBuf.add(s)
                            }
                            preRoll.clear()
                        }
                    } else {
                        for (i in 0 until read) utteranceBuf.add(frame[i])
                        if (isSpeech) silenceFrames = 0 else silenceFrames++

                        if (silenceFrames >= 14 || utteranceBuf.size >= sampleRate * 27 / 10) {
                            inSpeech = false
                            val samples = utteranceBuf.toShortArray()
                            utteranceBuf.clear()
                            if (samples.size >= sampleRate / 4) {
                                handleDtwUtterance(samples, recorder, sileroVad, bnAsr)
                            }
                        }
                    }
                }
            } catch (_: Throwable) {
            } finally {
                runCatching { sileroVad?.release() }
                runCatching { kwsPair?.second?.release() }
                runCatching { kwsPair?.first?.release() }
                runCatching { bnAsr?.release() }
                runCatching { recorder?.stop() }
                runCatching { recorder?.release() }
                _wakeTelemetry.update { it.copy(state = WakeState.STOPPED, liveRms = 0f) }
            }
        }, "LexoraVoiceWakeLoop").apply {
            priority = Thread.NORM_PRIORITY + 1
            isDaemon = true
            start()
        }
    }

    private fun flattenQueueShorts(q: ArrayDeque<ShortArray>): ShortArray {
        val total = q.sumOf { it.size }
        val out = ShortArray(total)
        var pos = 0
        for (chunk in q) {
            System.arraycopy(chunk, 0, out, pos, chunk.size)
            pos += chunk.size
        }
        return out
    }

    private fun handleDtwUtterance(
        samples16k: ShortArray,
        recorder: AudioRecord,
        sileroVad: Vad?,
        bnAsr: OnlineRecognizer?
    ) {
        val mfcc = NativeWakeBridge.extractMfcc(samples16k)
        if (mfcc.isEmpty()) return

        val threshold = getMatchThreshold(applicationContext)
        val directCmd = NativeWakeBridge.matchTrainedCommand(applicationContext, mfcc, threshold)
        val wakeHit = if (directCmd == null) NativeWakeBridge.matchWakeWord(applicationContext, mfcc, threshold) else null
        if (directCmd == null && wakeHit == null) return

        // v11 anti-replay liveness gate: reject synthetic / replayed speaker audio
        val liveness = NativeWakeBridge.computeLivenessScore(samples16k)
        if (liveness < LIVENESS_MIN_SCORE) {
            _wakeTelemetry.update {
                it.copy(lastHeard = "Anti-Replay Rejected (${"%.2f".format(liveness)})")
            }
            return
        }

        val (verified, score) = OwnerVoiceBiometricEngine.verifyOwnerVoice(applicationContext, samples16k)
        _wakeTelemetry.update { it.copy(lastVoiceBioScore = score) }
        if (!verified) {
            _wakeTelemetry.update { it.copy(lastHeard = "Voice Bio Rejected (${"%.2f".format(score)})") }
            return
        }

        if (directCmd != null) {
            val payload = ClosedDomainVoiceRouter.resolveSpokenResponse(applicationContext, directCmd.slot)
            _wakeTelemetry.update {
                it.copy(
                    lastHeard = "DTW: ${directCmd.slot.name} (${"%.2f".format(directCmd.distance)})",
                    lastReply = payload.text
                )
            }
            speakInstantPayload(payload)
        } else if (wakeHit != null) {
            _wakeTelemetry.update {
                it.copy(
                    state = WakeState.WOKEN_ASR,
                    lastHeard = "DTW Wake (${"%.2f".format(wakeHit.distance)})"
                )
            }
            runBanglaOrFallbackAsrWindow(recorder, sileroVad, bnAsr)
        }
    }

    private fun runBanglaOrFallbackAsrWindow(
        recorder: AudioRecord,
        sileroVad: Vad?,
        bnAsr: OnlineRecognizer?
    ) {
        asrActive.set(true)
        acquireShortWakeLock()
        StudioChimeEngine.playChime(ChimeStyle.AERO_PING, prefs)

        if (bnAsr == null) {
            runCatching { recorder.stop() }
            mainHandler.post { launchSystemOfflineAsrFallback() }
            return
        }

        Thread.sleep(200L)
        val flushBuf = ShortArray(512)
        for (k in 0 until 4) {
            recorder.read(flushBuf, 0, flushBuf.size)
        }
        sileroVad?.clear()

        val asrStream = bnAsr.createStream()
        val frame = ShortArray(512)
        val floatFrame = FloatArray(512)
        val metrics = FloatArray(3)
        val dtwBuf = ArrayList<Short>(16000 * 5)
        var heardAnySpeech = false
        var silenceFrames = 0
        val maxFrames = 155 // ~5.0s window @ 32ms/frame

        try {
            for (step in 0 until maxFrames) {
                if (!loopRunning.get() || trainingPauseFlag.get()) break
                val read = recorder.read(frame, 0, frame.size)
                if (read <= 0) continue

                for (i in 0 until read) {
                    floatFrame[i] = frame[i].toFloat() / 32768.0f
                    dtwBuf.add(frame[i])
                }

                val isSpeech = if (sileroVad != null && read == frame.size) {
                    sileroVad.acceptWaveform(floatFrame)
                    val s = sileroVad.isSpeechDetected()
                    if (!sileroVad.empty()) sileroVad.pop()
                    s
                } else {
                    NativeWakeBridge.analyzeVadFrame(frame, metrics)
                }

                if (isSpeech) {
                    heardAnySpeech = true
                    silenceFrames = 0
                } else if (heardAnySpeech) {
                    silenceFrames++
                }

                asrStream.acceptWaveform(samples = floatFrame.copyOf(read), sampleRate = 16000)
                while (bnAsr.isReady(asrStream)) {
                    bnAsr.decode(asrStream)
                }

                if (bnAsr.isEndpoint(asrStream) && heardAnySpeech) break
                if (heardAnySpeech && silenceFrames >= 20) break
            }

            asrStream.acceptWaveform(samples = FloatArray(4800), sampleRate = 16000)
            while (bnAsr.isReady(asrStream)) {
                bnAsr.decode(asrStream)
            }

            val recognizedText = bnAsr.getResult(asrStream).text.trim()
            val resolvedPayload = ClosedDomainVoiceRouter.resolveVoiceQuery(
                context = applicationContext,
                rawText = recognizedText,
                requireWakeWord = false
            )
            if (resolvedPayload != null) {
                _wakeTelemetry.update {
                    it.copy(lastHeard = recognizedText, lastReply = resolvedPayload.text)
                }
                asrActive.set(false)
                speakInstantPayload(resolvedPayload)
                return
            }

            if (dtwBuf.size >= 4000) {
                val dtwSamples = dtwBuf.toShortArray()
                val liveness = NativeWakeBridge.computeLivenessScore(dtwSamples)
                if (liveness < LIVENESS_MIN_SCORE) {
                    _wakeTelemetry.update {
                        it.copy(
                            state = WakeState.LISTENING,
                            lastHeard = "Anti-Replay Rejected (${"%.2f".format(liveness)})"
                        )
                    }
                    return
                }
                val qMfcc = NativeWakeBridge.extractMfcc(dtwSamples)
                val cmdHit = NativeWakeBridge.matchTrainedCommand(
                    applicationContext,
                    qMfcc,
                    getMatchThreshold(applicationContext) + 0.04f
                )
                if (cmdHit != null) {
                    val payload = ClosedDomainVoiceRouter.resolveSpokenResponse(applicationContext, cmdHit.slot)
                    _wakeTelemetry.update {
                        it.copy(lastHeard = "DTW: ${cmdHit.slot.name}", lastReply = payload.text)
                    }
                    asrActive.set(false)
                    speakInstantPayload(payload)
                    return
                }
            }

            _wakeTelemetry.update {
                it.copy(
                    state = WakeState.LISTENING,
                    lastHeard = if (recognizedText.isNotEmpty()) "$recognizedText [Ignored]" else ""
                )
            }
        } catch (_: Throwable) {
        } finally {
            runCatching { asrStream.release() }
            asrActive.set(false)
            releaseShortWakeLock()
        }
    }

    private fun launchSystemOfflineAsrFallback() {
        if (!SpeechRecognizer.isRecognitionAvailable(this)) {
            asrActive.set(false)
            speakInstantPayload(ClosedDomainVoiceRouter.resolveSpokenResponse(applicationContext, VoiceSlot.CAL_ALL))
            return
        }

        mainHandler.postDelayed({
            runCatching {
                speechRecognizer?.destroy()
                val sr = SpeechRecognizer.createSpeechRecognizer(applicationContext)
                speechRecognizer = sr

                val timeoutTask = Runnable {
                    runCatching { sr.stopListening() }
                    runCatching { sr.destroy() }
                    if (speechRecognizer === sr) speechRecognizer = null
                    asrActive.set(false)
                    releaseShortWakeLock()
                }
                mainHandler.postDelayed(timeoutTask, 5500L)

                sr.setRecognitionListener(object : RecognitionListener {
                    override fun onReadyForSpeech(params: Bundle?) {}
                    override fun onBeginningOfSpeech() {}
                    override fun onRmsChanged(rmsdB: Float) {}
                    override fun onBufferReceived(buffer: ByteArray?) {}
                    override fun onEndOfSpeech() {}
                    override fun onPartialResults(partialResults: Bundle?) {}
                    override fun onEvent(eventType: Int, params: Bundle?) {}

                    override fun onError(error: Int) {
                        mainHandler.removeCallbacks(timeoutTask)
                        runCatching { sr.destroy() }
                        if (speechRecognizer === sr) speechRecognizer = null
                        asrActive.set(false)
                        releaseShortWakeLock()
                    }

                    override fun onResults(results: Bundle?) {
                        mainHandler.removeCallbacks(timeoutTask)
                        val candidates = results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION).orEmpty()
                        runCatching { sr.destroy() }
                        if (speechRecognizer === sr) speechRecognizer = null
                        asrActive.set(false)

                        queryExecutor.execute {
                            var matchedPayload: VoiceAnswerPayload? = null
                            var matchedPhrase = ""
                            for (c in candidates) {
                                val res = ClosedDomainVoiceRouter.resolveVoiceQuery(
                                    context = applicationContext,
                                    rawText = c,
                                    requireWakeWord = false
                                )
                                if (res != null) {
                                    matchedPayload = res
                                    matchedPhrase = c
                                    break
                                }
                            }

                            if (matchedPayload != null) {
                                val finalPayload = matchedPayload
                                _wakeTelemetry.update {
                                    it.copy(lastHeard = matchedPhrase, lastReply = finalPayload.text)
                                }
                                speakInstantPayload(finalPayload)
                            } else {
                                _wakeTelemetry.update {
                                    it.copy(lastHeard = candidates.firstOrNull().orEmpty() + " [Ignored]")
                                }
                                releaseShortWakeLock()
                            }
                        }
                    }
                })

                val langTag = if (prefs.appLanguage == "bn") "bn-BD" else "en-US"
                val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
                    putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
                    putExtra(RecognizerIntent.EXTRA_LANGUAGE, langTag)
                    putExtra(RecognizerIntent.EXTRA_LANGUAGE_PREFERENCE, langTag)
                    putExtra(RecognizerIntent.EXTRA_PREFER_OFFLINE, !prefs.onlineVoiceRecognitionEnabled)
                    putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 4)
                }
                sr.startListening(intent)
            }.onFailure {
                asrActive.set(false)
                releaseShortWakeLock()
            }
        }, 160L)
    }

    private fun speakInstantPayload(payload: VoiceAnswerPayload) {
        val resolvedLang = TtsLanguageRouter.resolveLanguage(prefs, payload.text, payload.isBangla)
        val zonosReady = TtsLanguageRouter.useZonosVoice(applicationContext, prefs)
        val engine = tts
        if (!zonosReady && (!ttsReady || engine == null)) {
            releaseShortWakeLock()
            return
        }
        acquireShortWakeLock()
        mainHandler.post {
            _wakeTelemetry.update { it.copy(state = WakeState.SPEAKING) }
            val locale = TtsLanguageRouter.localeFor(resolvedLang)
            val fallbackToSystemTts: () -> Unit = {
                if (engine != null && ttsReady) {
                    val picked = TtsLanguageRouter.pickSelectedVoice(engine, prefs, resolvedLang)
                    runCatching {
                        if (picked != null) {
                            engine.voice = picked
                        } else {
                            val currentVoiceLang = engine.voice?.locale?.language
                            if (currentVoiceLang == null || !currentVoiceLang.equals(locale.language, ignoreCase = true)) {
                                engine.language = locale
                            }
                        }
                        engine.setSpeechRate(prefs.speechRate)
                        engine.setPitch(prefs.speechPitch)
                    }
                    MasterAudioPipeline.speak(
                        context = applicationContext,
                        tts = engine,
                        text = payload.text,
                        prefs = prefs,
                        priority = 100,
                        chimeStyle = ChimeStyle.AERO_PING,
                        effectiveRate = prefs.speechRate,
                        effectiveLocaleTag = locale.toLanguageTag(),
                        onComplete = {
                            _wakeTelemetry.update {
                                it.copy(state = if (loopRunning.get()) WakeState.LISTENING else WakeState.STOPPED)
                            }
                            releaseShortWakeLock()
                        },
                        onEngineError = {
                            releaseShortWakeLock()
                        }
                    )
                } else {
                    _wakeTelemetry.update {
                        it.copy(state = if (loopRunning.get()) WakeState.LISTENING else WakeState.STOPPED)
                    }
                    releaseShortWakeLock()
                }
            }
            if (zonosReady) {
                StudioChimeEngine.playChime(ChimeStyle.AERO_PING, prefs)
                com.lexora.app.voice.zonos.ZonosNotificationEngine.speak(
                    context = applicationContext,
                    text = payload.text,
                    prefs = prefs,
                    priority = 100,
                    interrupt = true,
                    speedScale = prefs.speechRate,
                    onComplete = {
                        _wakeTelemetry.update {
                            it.copy(state = if (loopRunning.get()) WakeState.LISTENING else WakeState.STOPPED)
                        }
                        releaseShortWakeLock()
                    },
                    onFallbackToSystemTts = { _ -> fallbackToSystemTts() }
                )
            } else {
                fallbackToSystemTts()
            }
        }
    }

    private fun registerPocketGestureSensor() {
        sensorManager.unregisterListener(this)
        if (isPocketShakeEnabled(applicationContext)) {
            sensorManager.getDefaultSensor(Sensor.TYPE_ACCELEROMETER)?.let {
                sensorManager.registerListener(this, it, SensorManager.SENSOR_DELAY_UI)
            }
        }
    }

    override fun onSensorChanged(event: SensorEvent?) {
        if (event == null || event.sensor.type != Sensor.TYPE_ACCELEROMETER) return
        if (!isPocketShakeEnabled(applicationContext) || !isWakeEnabled(applicationContext)) return
        if (MasterAudioPipeline.isBusy() || asrActive.get() || isCallActive()) return

        val x = event.values[0]
        val y = event.values[1]
        val z = event.values[2]
        val gForce = sqrt(x * x + y * y + z * z) - SensorManager.GRAVITY_EARTH
        val now = System.currentTimeMillis()
        if (gForce > 14.5f) {
            if (now - lastShakeAtMs in 200L..1400L) {
                shakeCount++
            } else if (now - lastShakeAtMs > 1400L) {
                shakeCount = 1
            }
            lastShakeAtMs = now
            if (shakeCount >= 2) {
                shakeCount = 0
                val payload = ClosedDomainVoiceRouter.resolveSpokenResponse(applicationContext, VoiceSlot.CAL_ALL)
                _wakeTelemetry.update { it.copy(lastHeard = "Pocket Shake Query", lastReply = payload.text) }
                speakInstantPayload(payload)
            }
        }
    }

    override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) {}

    private fun isCallActive(): Boolean {
        val mode = audioManager.mode
        return mode == AudioManager.MODE_IN_CALL || mode == AudioManager.MODE_IN_COMMUNICATION
    }

    private fun acquireShortWakeLock() {
        runCatching {
            if (wakeLock == null) {
                wakeLock = powerManager.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "Lexora::VoiceWakeReply").apply {
                    setReferenceCounted(false)
                }
            }
            wakeLock?.acquire(35_000L)
        }
    }

    private fun releaseShortWakeLock() {
        runCatching {
            if (wakeLock?.isHeld == true) wakeLock?.release()
        }
    }

    override fun onDestroy() {
        loopRunning.set(false)
        asrActive.set(false)
        sensorManager.unregisterListener(this)
        runCatching { captureThread?.interrupt() }
        captureThread = null
        runCatching { queryExecutor.shutdownNow() }
        mainHandler.post {
            runCatching { speechRecognizer?.destroy() }
            speechRecognizer = null
        }
        runCatching { tts?.stop() }
        runCatching { tts?.shutdown() }
        tts = null
        releaseShortWakeLock()
        _wakeTelemetry.update { it.copy(state = WakeState.STOPPED, liveRms = 0f) }
        super.onDestroy()
    }
}
