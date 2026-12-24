package com.lexora.app.voice

import android.content.Context
import android.speech.tts.TextToSpeech
import com.lexora.app.data.LexoraPrefs
import com.lexora.app.engine.MasterAudioPipeline
import java.util.concurrent.Executors
import java.util.concurrent.PriorityBlockingQueue
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong

/** Queue priority for the one voice persona. URGENT talks first. */
enum class SpeakPriority(val weight: Int) {
    URGENT(0),
    NORMAL(1),
    LOW(2)
}

/** One language run inside a mixed sentence, e.g. a Bangla part and an English part. */
data class VoiceSegment(
    val text: String,
    val lang: String,
    val bcp47: String
)

private data class SpeakRequest(
    val text: String,
    val priority: SpeakPriority,
    val seq: Long
) : Comparable<SpeakRequest> {
    override fun compareTo(other: SpeakRequest): Int {
        val byPriority = priority.weight.compareTo(other.priority.weight)
        return if (byPriority != 0) byPriority else seq.compareTo(other.seq)
    }
}

/**
 * SmartMultilingualVoiceEngine — the single voice entry point of the app.
 *
 * Phase 1 (this build):
 *  - one persona: the voice the user picked in Android system settings;
 *  - Unicode NFC normalisation and Arabic BiDi isolation before speaking;
 *  - script splitting of mixed Bangla / Arabic / English text into one breath;
 *  - a thread-safe priority queue with flush for urgent alerts;
 *  - safe fallback to the existing offline audio pipeline, so a notification is
 *    never missed while the neural stage is not loaded yet.
 *
 * Later phases plug the Sherpa-ONNX voices and the DSP harmonizer into
 * [synthesize], without changing this public API.
 */
object SmartMultilingualVoiceEngine {

    const val VERSION = "1.0-phase1"

    private val queue = PriorityBlockingQueue<SpeakRequest>()
    private val seq = AtomicLong(0)
    private val workerBusy = AtomicBoolean(false)
    private val generation = AtomicLong(0)

    private val worker = Executors.newSingleThreadExecutor { r ->
        Thread(r, "LexoraSmartVoice").apply { isDaemon = true }
    }

    /** Cleans text and shields Arabic runs so word order never flips. */
    fun prepare(text: String): String {
        val cleaned = TextNormalizer.clean(text)
        if (cleaned.isEmpty()) return ""
        return TextNormalizer.shieldArabic(cleaned)
    }

    /** Splits mixed text into language runs, in reading order. */
    fun segments(text: String): List<VoiceSegment> {
        val prepared = prepare(text)
        if (prepared.isEmpty()) return emptyList()
        return TtsScriptRouter.split(prepared).map { chunk ->
            VoiceSegment(
                text = chunk.text,
                lang = chunk.lang.code,
                bcp47 = chunk.lang.bcp47
            )
        }
    }

    /**
     * Speaks [text] with the app persona.
     *
     * @param priority URGENT cuts the queue and speaks at once.
     */
    fun speak(
        context: Context,
        tts: TextToSpeech?,
        text: String,
        prefs: LexoraPrefs,
        priority: SpeakPriority = SpeakPriority.NORMAL
    ) {
        val raw = text.trim()
        if (raw.isEmpty()) return
        val appCtx = context.applicationContext
        if (TtsLanguageRouter.useZonosVoice(appCtx, prefs)) {
            val zonosPriority = when (priority) {
                SpeakPriority.URGENT -> 100
                SpeakPriority.NORMAL -> 50
                SpeakPriority.LOW -> 20
            }
            val preparedFallback = prepare(raw)
            com.lexora.app.voice.zonos.ZonosNotificationEngine.speak(
                context = appCtx,
                text = raw,
                prefs = prefs,
                priority = zonosPriority,
                interrupt = priority == SpeakPriority.URGENT,
                onFallbackToSystemTts = {
                    if (preparedFallback.isNotEmpty()) {
                        speakNow(appCtx, tts, preparedFallback, prefs)
                    }
                }
            )
            return
        }
        val prepared = prepare(text)
        if (prepared.isEmpty()) return
        if (priority == SpeakPriority.URGENT) {
            flush()
            generation.incrementAndGet()
            speakNow(appCtx, tts, prepared, prefs)
            return
        }
        queue.put(SpeakRequest(prepared, priority, seq.incrementAndGet()))
        pump(appCtx, tts, prefs)
    }

    /** Drops every queued sentence. The sentence already playing is not cut. */
    fun flush() {
        queue.clear()
        runCatching { com.lexora.app.voice.zonos.ZonosNotificationEngine.flushQueue() }
    }

    fun pendingCount(): Int = queue.size

    private fun pump(context: Context, tts: TextToSpeech?, prefs: LexoraPrefs) {
        if (!workerBusy.compareAndSet(false, true)) return
        worker.execute {
            try {
                while (true) {
                    val request = queue.poll() ?: break
                    val stamp = generation.get()
                    speakNow(context, tts, request.text, prefs)
                    if (stamp != generation.get()) break
                }
            } finally {
                workerBusy.set(false)
                // A request that arrived during the last poll must still run.
                if (queue.isNotEmpty()) pump(context, tts, prefs)
            }
        }
    }

    private fun speakNow(context: Context, tts: TextToSpeech?, prepared: String, prefs: LexoraPrefs) {
        runCatching {
            MasterAudioPipeline.speak(
                context = context,
                tts = tts,
                text = prepared,
                prefs = prefs
            )
        }
    }

    /** Frees the neural stage, if a later phase has loaded it. */
    fun release() {
        flush()
        runCatching { NeuralTtsEngine.releaseAll() }
        runCatching { com.lexora.app.voice.zonos.ZonosNotificationEngine.releaseEngineAsync("release") }
    }
}
