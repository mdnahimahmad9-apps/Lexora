package com.lexora.app.voice

import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import com.lexora.app.textintegrity.TextIntegrity
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger

/**
 * Apex-Edge Layer 3: script-segmented streaming TTS.
 *
 * A retrieved passage is cut on ICU4J sentence boundaries. The first sentence
 * is spoken immediately, and each following sentence is synthesised while the
 * previous one plays (the queue advances from [UtteranceProgressListener]).
 * Every sentence is split once more by script ([TtsScriptRouter]) and each run
 * gets its own language voice, so Bangla, Arabic and Latin never tangle and the
 * Arabic harakat stay intact.
 */
object StreamingTts {

    private const val MIN_CHARS = 24

    private val sessionIds = AtomicInteger(0)

    @Volatile
    private var listenerInstalled = false

    private val pending = ConcurrentHashMap<String, ArrayDeque<Chunk>>()
    private val onFinish = ConcurrentHashMap<String, () -> Unit>()

    private data class Chunk(val text: String)

    /** Splits a passage into ordered sentence chunks. */
    fun chunks(text: String): List<Pair<String, SpeechLang>> {
        val out = ArrayList<Pair<String, SpeechLang>>()
        val clean = TextIntegrity.contentDisplay(text)
        for (sentence in TextIntegrity.splitSentences(clean, Locale.getDefault())) {
            val piece = TextNormalizer.normalizeForSpeech(sentence).trim()
            if (piece.isNotEmpty()) out.add(piece to TtsScriptRouter.detectPrimary(piece))
        }
        return out
    }

    /**
     * Speaks [text] sentence by sentence using the phone's main System TTS.
     * Returns the session id, so a new request can cancel the old one.
     * [done] runs on the TTS thread.
     */
    fun speak(tts: TextToSpeech?, text: String, done: (() -> Unit)? = null): Int {
        val id = sessionIds.incrementAndGet()
        if (tts == null || text.isBlank()) {
            done?.invoke()
            return id
        }
        installListener(tts)
        val key = id.toString()
        val queue = ArrayDeque<Chunk>()
        for ((piece, _) in chunks(text)) queue.addLast(Chunk(piece))
        if (queue.isEmpty()) {
            done?.invoke()
            return id
        }
        pending[key] = queue
        if (done != null) onFinish[key] = done
        speakNext(tts, key, first = true)
        return id
    }

    fun stop(tts: TextToSpeech?) {
        pending.values.forEach { it.clear() }
        pending.clear()
        onFinish.clear()
        runCatching { tts?.stop() }
    }

    private fun speakNext(tts: TextToSpeech, key: String, first: Boolean) {
        val queue = pending[key]
        if (queue == null || queue.isEmpty()) {
            pending.remove(key)
            onFinish.remove(key)?.invoke()
            return
        }
        val chunk = queue.removeFirst()
        ensureScriptLocale(tts, chunk.text)
        val mode = if (first) TextToSpeech.QUEUE_FLUSH else TextToSpeech.QUEUE_ADD
        val result = tts.speak(chunk.text, mode, null, "$key-${queue.size}")
        if (result != TextToSpeech.SUCCESS) {
            speakNext(tts, key, first = false)
        }
    }

    private fun ensureScriptLocale(tts: TextToSpeech, text: String) {
        val desired = when {
            text.any { it in '\u0980'..'\u09FF' } -> Locale.forLanguageTag("bn-BD")
            text.any { it in '\u0600'..'\u06FF' } -> Locale.forLanguageTag("ar-SA")
            else -> Locale.US
        }
        runCatching {
            val current = tts.voice?.locale?.language
            if (!current.equals(desired.language, ignoreCase = true) &&
                tts.isLanguageAvailable(desired) >= TextToSpeech.LANG_AVAILABLE
            ) {
                tts.language = desired
            }
        }
    }

    @Synchronized
    private fun installListener(tts: TextToSpeech) {
        if (listenerInstalled) return
        runCatching {
            tts.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
                override fun onStart(utteranceId: String?) = Unit

                override fun onDone(utteranceId: String?) {
                    val key = utteranceId?.substringBeforeLast('-') ?: return
                    speakNext(tts, key, first = false)
                }

                @Deprecated("Deprecated in Java")
                override fun onError(utteranceId: String?) {
                    val key = utteranceId?.substringBeforeLast('-') ?: return
                    speakNext(tts, key, first = false)
                }

                override fun onError(utteranceId: String?, errorCode: Int) {
                    val key = utteranceId?.substringBeforeLast('-') ?: return
                    speakNext(tts, key, first = false)
                }
            })
            listenerInstalled = true
        }
    }
}
