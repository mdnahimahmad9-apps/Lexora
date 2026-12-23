package com.lexora.knowledge.voice

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import androidx.core.content.ContextCompat
import com.k2fsa.sherpa.onnx.FeatureConfig
import com.k2fsa.sherpa.onnx.OnlineModelConfig
import com.k2fsa.sherpa.onnx.OnlineRecognizer
import com.k2fsa.sherpa.onnx.OnlineRecognizerConfig
import com.k2fsa.sherpa.onnx.OnlineStream
import com.k2fsa.sherpa.onnx.OnlineTransducerModelConfig
import com.k2fsa.sherpa.onnx.SileroVadModelConfig
import com.k2fsa.sherpa.onnx.Vad
import com.k2fsa.sherpa.onnx.VadModelConfig
import java.io.File
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Hands-free speech input with Silero VAD + Sherpa-ONNX streaming ASR.
 *
 *  - Silero VAD (silero_vad.onnx, 512-sample frames @16 kHz) finds where the
 *    user starts and stops speaking, so no button press is needed.
 *  - Sherpa-ONNX streaming Zipformer transcribes while the user talks. One
 *    offline model per language is bundled in assets/sherpa (Bangla, Arabic,
 *    English) and copied once to app storage.
 *  - Models are created for one question and released right after, so the RAM
 *    cost disappears between questions.
 */
object SherpaVoice {

    private const val SAMPLE_RATE = 16000
    private const val FRAME = 512
    private const val MAX_SECONDS = 14
    private const val MODEL_DIR = "sherpa_models"

    private val running = AtomicBoolean(false)

    @Volatile private var worker: Thread? = null
    @Volatile private var activeRecorder: AudioRecord? = null
    @Volatile private var activeVad: Vad? = null
    @Volatile private var activeRecognizer: OnlineRecognizer? = null
    @Volatile private var activeStream: OnlineStream? = null
    @Volatile private var activeLang: String? = null

    fun modelLang(appLanguage: String): String = when (appLanguage) {
        "bn" -> "bn"
        "ar" -> "ar"
        else -> "en"
    }

    fun isListening(): Boolean = running.get()

    fun isLangLoaded(lang: String): Boolean = activeLang == lang

    /**
     * Copies the VAD and the selected ASR model from assets to app storage
     * (only when missing) and returns true when they are ready.
     */
    @Synchronized
    fun ensureReady(context: Context, lang: String): Boolean {
        val app = context.applicationContext
        val root = File(app.filesDir, MODEL_DIR).apply { mkdirs() }
        val vadFile = File(File(root, "vad"), "silero_vad.onnx")
        if (!vadFile.exists() || vadFile.length() < 100_000L) {
            copyTree(app, "sherpa/vad", File(root, "vad"))
        }
        val dir = File(root, "asr_$lang")
        val marker = File(dir, ".ready")
        if (!marker.exists() || !File(dir, "encoder.onnx").exists() || !File(dir, "tokens.txt").exists()) {
            copyTree(app, "sherpa/asr_$lang", dir)
            if (File(dir, "encoder.onnx").exists() && File(dir, "tokens.txt").exists()) {
                marker.writeText("1")
            }
        }
        return vadFile.exists() && File(dir, "encoder.onnx").exists() && File(dir, "tokens.txt").exists()
    }

    private fun copyTree(app: Context, assetDir: String, target: File) {
        val names = runCatching { app.assets.list(assetDir)?.toList().orEmpty() }.getOrDefault(emptyList())
        if (names.isEmpty()) return
        target.mkdirs()
        for (name in names) {
            val out = File(target, name)
            val wanted = runCatching { app.assets.openFd("$assetDir/$name").use { it.length } }.getOrNull()
            if (out.exists() && (wanted == null || out.length() == wanted)) continue
            runCatching {
                app.assets.open("$assetDir/$name").use { input ->
                    out.outputStream().use { o -> input.copyTo(o) }
                }
            }
        }
    }

    /**
     * Starts one VAD + streaming ASR session. Callbacks run on a background
     * thread; the caller posts them to the main thread.
     * onError kinds: "permission", "missing", "empty", "failed".
     */
    @SuppressLint("MissingPermission")
    fun start(
        context: Context,
        lang: String,
        onSpeechStart: () -> Unit,
        onResult: (String) -> Unit,
        onError: (String) -> Unit
    ) {
        val app = context.applicationContext
        if (ContextCompat.checkSelfPermission(app, Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            onError("permission")
            return
        }
        if (!running.compareAndSet(false, true)) return
        activeLang = lang
        worker = Thread({
            var vad: Vad? = null
            var recognizer: OnlineRecognizer? = null
            var stream: OnlineStream? = null
            var recorder: AudioRecord? = null
            var delivered = false
            try {
                if (!ensureReady(app, lang)) {
                    delivered = true
                    onError("missing")
                    return@Thread
                }
                val root = File(app.filesDir, MODEL_DIR)
                val dir = File(root, "asr_$lang")
                val bpe = File(dir, "bpe.model")

                val vadConfig = VadModelConfig(
                    sileroVadModelConfig = SileroVadModelConfig(
                        model = File(root, "vad/silero_vad.onnx").absolutePath,
                        threshold = 0.45f,
                        minSilenceDuration = 0.35f,
                        minSpeechDuration = 0.16f,
                        windowSize = FRAME,
                        maxSpeechDuration = 8.0f
                    ),
                    sampleRate = SAMPLE_RATE,
                    numThreads = 1,
                    provider = "cpu"
                )
                vad = Vad(assetManager = null, config = vadConfig).also { activeVad = it }

                val cfg = OnlineRecognizerConfig(
                    featConfig = FeatureConfig(sampleRate = SAMPLE_RATE, featureDim = 80),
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
                recognizer = OnlineRecognizer(assetManager = null, config = cfg).also { activeRecognizer = it }
                val silero = vad
                val rec = recognizer
                stream = rec.createStream().also { activeStream = it }
                val asrStream = stream

                val minBuf = AudioRecord.getMinBufferSize(
                    SAMPLE_RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT
                ).coerceAtLeast(FRAME * 2 * 4)
                recorder = AudioRecord(
                    MediaRecorder.AudioSource.VOICE_RECOGNITION,
                    SAMPLE_RATE,
                    AudioFormat.CHANNEL_IN_MONO,
                    AudioFormat.ENCODING_PCM_16BIT,
                    minBuf
                ).also { activeRecorder = it }
                if (recorder.state != AudioRecord.STATE_INITIALIZED) {
                    delivered = true
                    onError("failed")
                    return@Thread
                }
                recorder.startRecording()

                val shorts = ShortArray(FRAME)
                val floats = FloatArray(FRAME)
                val maxFrames = MAX_SECONDS * SAMPLE_RATE / FRAME
                var heardSpeech = false
                var silenceFrames = 0
                for (step in 0 until maxFrames) {
                    if (!running.get()) break
                    val read = recorder.read(shorts, 0, FRAME)
                    if (read <= 0) continue
                    for (i in 0 until read) floats[i] = shorts[i] / 32768.0f

                    if (silero != null && read == FRAME) {
                        silero.acceptWaveform(floats)
                        val speech = silero.isSpeechDetected()
                        while (!silero.empty()) silero.pop()
                        if (speech && !heardSpeech) {
                            heardSpeech = true
                            runCatching { onSpeechStart() }
                        }
                        if (speech) silenceFrames = 0 else if (heardSpeech) silenceFrames++
                    }

                    asrStream.acceptWaveform(
                        samples = if (read == FRAME) floats else floats.copyOf(read),
                        sampleRate = SAMPLE_RATE
                    )
                    while (rec.isReady(asrStream)) rec.decode(asrStream)

                    if (heardSpeech && (rec.isEndpoint(asrStream) || silenceFrames >= 22)) break
                }

                // Flush the last chunk with half a second of silence.
                asrStream.acceptWaveform(samples = FloatArray(SAMPLE_RATE / 2), sampleRate = SAMPLE_RATE)
                while (rec.isReady(asrStream)) rec.decode(asrStream)
                val text = rec.getResult(asrStream).text.trim()
                delivered = true
                if (text.isNotEmpty()) onResult(text) else onError("empty")
            } catch (_: Throwable) {
                if (!delivered) {
                    delivered = true
                    onError("failed")
                }
            } finally {
                running.set(false)
                activeLang = null
                activeStream = null
                activeRecognizer = null
                activeVad = null
                activeRecorder = null
                runCatching { recorder?.stop() }
                runCatching { recorder?.release() }
                runCatching { stream?.release() }
                runCatching { recognizer?.release() }
                runCatching { vad?.release() }
            }
        }, "LexoraSherpaAsr")
        worker?.start()
    }

    fun cancel() {
        running.set(false)
        runCatching { activeRecorder?.stop() }
        runCatching { worker?.interrupt() }
    }
}
