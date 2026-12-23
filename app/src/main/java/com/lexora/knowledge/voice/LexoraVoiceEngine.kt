package com.lexora.knowledge.voice

import android.content.Context
import android.media.AudioManager
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import android.speech.tts.Voice
import com.lexora.knowledge.data.LexoraPrefs
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import java.io.File
import java.util.Locale
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

data class LexoraVoiceItem(
    val name: String,
    val label: String,
    val languageTag: String,
    val language: String,
    val needsNetwork: Boolean,
    val quality: Int
)

data class VoiceProfileInfo(
    val pitchHz: Float = 0f,
    val brightness: Float = 0f,
    val durationMs: Long = 0L,
    val createdAt: Long = 0L,
    val samplePath: String? = null,
    val signature: String? = null
)

data class VoiceUiState(
    val ready: Boolean = false,
    val capturing: Boolean = false,
    val engineName: String = "System TTS",
    val defaultVoiceName: String? = null,
    val selectedVoiceName: String? = null,
    val voices: List<LexoraVoiceItem> = emptyList(),
    val speaking: Boolean = false,
    val lastError: String? = null,
    val profile: VoiceProfileInfo = VoiceProfileInfo()
)

/**
 * Lexora's single voice gateway. It uses ONLY the phone's own system TTS engine.
 *
 *  - Voice lock: the system voice selected in Lexora is kept as the voice profile.
 *    In SMART mode it is used wherever it supports the language; when the engine
 *    has no such capability, the closest offline voice of the same engine is used
 *    with the same rate and pitch so the character stays consistent.
 *  - Script routing: Bangla, Arabic and English chunks are sent one after another
 *    with the right language, so a mixed sentence reads naturally.
 *  - Zero-touch sampling: on first launch (and whenever the system voice changes)
 *    a calibration sentence is rendered with synthesizeToFile() into
 *    ref_system_voice.wav and fingerprinted. No microphone is needed.
 */
object LexoraVoiceEngine {

    private lateinit var appContext: Context
    private lateinit var prefs: LexoraPrefs
    private var tts: TextToSpeech? = null
    @Volatile
    private var initialized = false

    private val mainHandler = Handler(Looper.getMainLooper())
    private val _state = MutableStateFlow(VoiceUiState())
    val state: StateFlow<VoiceUiState> = _state

    private var voiceMap: Map<String, Voice> = emptyMap()
    private val pending = ArrayDeque<ScriptChunk>()
    private var generation = 0
    private var utteranceSeq = 0
    private var currentUtteranceId: String? = null
    private var pendingOnDone: (() -> Unit)? = null

    // Reference capture
    private var refLatch: CountDownLatch? = null
    private val refSuccess = AtomicBoolean(false)
    private var refUtteranceId: String? = null

    private val utteranceListener = object : UtteranceProgressListener() {
        override fun onStart(utteranceId: String?) {
            mainHandler.post { _state.update { it.copy(speaking = true) } }
        }

        override fun onDone(utteranceId: String?) {
            if (utteranceId != null && utteranceId == refUtteranceId) {
                refSuccess.set(true)
                refLatch?.countDown()
                return
            }
            mainHandler.post {
                if (utteranceId != currentUtteranceId) return@post
                speakNext(generation)
            }
        }

        @Deprecated("Deprecated in Java")
        override fun onError(utteranceId: String?) {
            onError(utteranceId, TextToSpeech.ERROR)
        }

        override fun onError(utteranceId: String?, errorCode: Int) {
            if (utteranceId != null && utteranceId == refUtteranceId) {
                refSuccess.set(false)
                refLatch?.countDown()
                return
            }
            mainHandler.post {
                if (utteranceId != currentUtteranceId) return@post
                _state.update { it.copy(lastError = "TTS error $errorCode") }
                speakNext(generation)
            }
        }

        override fun onStop(utteranceId: String?, interrupted: Boolean) {
            // Flush/stop while moving to the next chunk is expected. Nothing to do.
        }
    }

    fun init(context: Context) {
        if (initialized) return
        initialized = true
        appContext = context.applicationContext
        prefs = LexoraPrefs.get()
        val engine = TextToSpeech(appContext) { status ->
            mainHandler.post { handleInit(status) }
        }
        tts = engine
    }

    private fun handleInit(status: Int) {
        if (status != TextToSpeech.SUCCESS) {
            _state.update { it.copy(ready = false, lastError = "System TTS is not available") }
            return
        }
        val engine = tts ?: return
        engine.setOnUtteranceProgressListener(utteranceListener)
        loadVoices()
        _state.update { it.copy(ready = true, lastError = null) }
        captureReferenceIfNeeded()
    }

    /** Re-checks the system default voice (call from onResume). */
    fun refreshFromSystem() {
        if (!_state.value.ready) return
        if (tts == null) return
        loadVoices()
        captureReferenceIfNeeded()
        _state.update {
            it.copy(selectedVoiceName = prefs.voiceName, profile = currentProfile())
        }
    }

    private fun loadVoices() {
        val engine = tts ?: return
        val current = runCatching { engine.voices?.toList().orEmpty() }.getOrDefault(emptyList())
        voiceMap = current.associateBy { it.name }
        val def = runCatching { engine.defaultVoice }.getOrNull()
            ?: runCatching { engine.voice }.getOrNull()
        val sorted = current.map { v ->
            LexoraVoiceItem(
                name = v.name,
                label = v.name,
                languageTag = v.locale.toLanguageTag(),
                language = v.locale.language,
                needsNetwork = runCatching { v.isNetworkConnectionRequired }.getOrDefault(false),
                quality = runCatching { v.quality }.getOrDefault(0)
            )
        }.sortedWith(
            compareBy<LexoraVoiceItem> { it.needsNetwork }
                .thenByDescending { it.quality }
                .thenBy { it.languageTag }
        )

        if (prefs.voiceName.isNullOrBlank() || current.none { it.name == prefs.voiceName }) {
            prefs.voiceName = def?.name
        }
        _state.update {
            it.copy(
                engineName = runCatching { engine.defaultEngine }.getOrNull()?.substringAfterLast('.') ?: "System TTS",
                defaultVoiceName = def?.name,
                selectedVoiceName = prefs.voiceName,
                voices = sorted,
                profile = currentProfile()
            )
        }
    }

    private fun currentSignature(): String {
        val engine = tts
        val def = runCatching { engine?.defaultVoice }.getOrNull() ?: runCatching { engine?.voice }.getOrNull()
        val pkg = runCatching { engine?.defaultEngine }.getOrNull() ?: "tts"
        return "$pkg|${def?.name}|${def?.locale?.toLanguageTag()}|${prefs.voiceName}"
    }

    private fun currentProfile() = VoiceProfileInfo(
        pitchHz = prefs.profilePitchHz,
        brightness = prefs.profileBrightness,
        durationMs = prefs.profileDurationMs,
        createdAt = prefs.profileCreatedAt,
        samplePath = prefs.profilePath,
        signature = prefs.profileSignature
    )

    private fun captureReferenceIfNeeded() {
        val sample = prefs.profilePath?.let { File(it) }
        if (prefs.profileSignature == currentSignature() && sample != null && sample.exists() && sample.length() > 1024) {
            return
        }
        captureReference()
    }

    /**
     * Renders a 5-7 second calibration sentence with the selected system voice
     * (synthesizeToFile) and stores its acoustic fingerprint locally.
     */
    fun captureReference() {
        val engine = tts ?: return
        if (_state.value.capturing) return
        val dir = File(appContext.filesDir, "voice").apply { mkdirs() }
        val file = File(dir, "ref_system_voice.wav")
        val id = "lexora-ref-${System.currentTimeMillis()}"
        refUtteranceId = id
        refSuccess.set(false)
        val latch = CountDownLatch(1)
        refLatch = latch
        _state.update { it.copy(capturing = true) }

        val params = Bundle().apply {
            putInt(TextToSpeech.Engine.KEY_PARAM_STREAM, AudioManager.STREAM_MUSIC)
        }
        val started = runCatching {
            engine.synthesizeToFile(ReferenceSampler.CALIBRATION_SENTENCE, params, file, id)
        }.getOrDefault(TextToSpeech.ERROR)

        if (started != TextToSpeech.SUCCESS) {
            _state.update { it.copy(capturing = false, lastError = "Could not render the reference sample") }
            return
        }

        Thread {
            val finished = runCatching { latch.await(20, TimeUnit.SECONDS) }.getOrDefault(false)
            if (finished && refSuccess.get()) {
                val fp = ReferenceSampler.analyzeWav(file)
                if (fp != null) {
                    prefs.profileSignature = currentSignature()
                    prefs.profilePitchHz = fp.pitchHz
                    prefs.profileBrightness = fp.brightness
                    prefs.profileDurationMs = fp.durationMs
                    prefs.profileCreatedAt = System.currentTimeMillis()
                    prefs.profilePath = file.absolutePath
                }
            }
            refLatch = null
            refUtteranceId = null
            mainHandler.post {
                _state.update {
                    it.copy(
                        capturing = false,
                        profile = currentProfile(),
                        lastError = if (finished && refSuccess.get()) it.lastError else "Reference sample failed"
                    )
                }
            }
        }.start()
    }

    fun selectVoice(name: String) {
        prefs.voiceName = name
        _state.update { it.copy(selectedVoiceName = name) }
        captureReferenceIfNeeded()
    }

    private fun selectedVoice(): Voice? {
        val name = prefs.voiceName ?: return null
        return voiceMap[name]
    }

    private fun resolveVoice(lang: SpeechLang): Voice? {
        val selected = selectedVoice()
        val force = prefs.voiceLockMode == "force"
        if (selected != null && (force || selected.locale.language.equals(lang.code, ignoreCase = true))) {
            return selected
        }
        val candidates = voiceMap.values.filter { it.locale.language.equals(lang.code, ignoreCase = true) }
        if (candidates.isEmpty()) return selected
        val preferredCountry = lang.locale().country
        return candidates.minWithOrNull(
            compareBy<Voice> { runCatching { it.isNetworkConnectionRequired }.getOrDefault(false) }
                .thenBy { if (it.locale.country.equals(preferredCountry, true)) 0 else 1 }
                .thenByDescending { runCatching { it.quality }.getOrDefault(0) }
        ) ?: selected
    }

    /** Speaks any text: mixed Bangla / Arabic / English is split by script and voiced in order. */
    fun speak(text: String, flush: Boolean = true, onDone: (() -> Unit)? = null): Boolean {
        val engine = tts
        if (engine == null || !_state.value.ready) {
            _state.update { it.copy(lastError = "Voice engine is starting") }
            return false
        }
        val normalized = TextNormalizer.normalizeForSpeech(text)
        val chunks = TtsScriptRouter.split(normalized).flatMap { splitLong(it) }
        if (chunks.isEmpty()) return false

        generation++
        currentUtteranceId = null
        if (flush) {
            runCatching { engine.stop() }
            pending.clear()
        }
        pending.addAll(chunks)
        if (onDone != null) pendingOnDone = onDone
        prefs.lastSpoken = normalized
        _state.update { it.copy(speaking = true, lastError = null) }
        speakNext(generation)
        return true
    }

    private fun splitLong(chunk: ScriptChunk): List<ScriptChunk> {
        if (chunk.text.length <= 320) return listOf(chunk)
        val out = ArrayList<ScriptChunk>()
        val sentences = chunk.text.split(Regex("(?<=[।.!?;])\\s+"))
        val buf = StringBuilder()
        for (s in sentences) {
            if (buf.length + s.length > 300 && buf.isNotEmpty()) {
                out.add(ScriptChunk(buf.toString().trim(), chunk.lang))
                buf.setLength(0)
            }
            if (s.length > 380) {
                var rest = s
                while (rest.length > 380) {
                    val cut = rest.lastIndexOf(' ', 360).let { if (it > 40) it else 360 }
                    out.add(ScriptChunk(rest.substring(0, cut).trim(), chunk.lang))
                    rest = rest.substring(cut).trim()
                }
                if (rest.isNotEmpty()) buf.append(rest).append(' ')
            } else {
                buf.append(s).append(' ')
            }
        }
        if (buf.isNotBlank()) out.add(ScriptChunk(buf.toString().trim(), chunk.lang))
        return out
    }

    private fun speakNext(gen: Int) {
        if (gen != generation) return
        val engine = tts
        val chunk = pending.removeFirstOrNull()
        if (engine == null || chunk == null) {
            currentUtteranceId = null
            _state.update { it.copy(speaking = false) }
            val done = pendingOnDone
            pendingOnDone = null
            mainHandler.post { done?.invoke() }
            return
        }
        val voice = resolveVoice(chunk.lang)
        val voiceSet = if (voice != null) {
            runCatching { engine.setVoice(voice) }.getOrDefault(TextToSpeech.ERROR)
        } else {
            TextToSpeech.ERROR
        }
        if (voiceSet != TextToSpeech.SUCCESS) {
            runCatching { engine.setLanguage(chunk.lang.locale()) }
        }
        engine.setSpeechRate(prefs.speechRate)
        engine.setPitch(prefs.speechPitch)

        val id = "lexora-$gen-${utteranceSeq++}"
        currentUtteranceId = id
        val params = Bundle().apply {
            putInt(TextToSpeech.Engine.KEY_PARAM_STREAM, AudioManager.STREAM_MUSIC)
        }
        val res = runCatching {
            engine.speak(chunk.text, TextToSpeech.QUEUE_FLUSH, params, id)
        }.getOrDefault(TextToSpeech.ERROR)
        if (res != TextToSpeech.SUCCESS) {
            currentUtteranceId = null
            mainHandler.post { speakNext(gen) }
        }
    }

    fun stop() {
        generation++
        pending.clear()
        currentUtteranceId = null
        pendingOnDone = null
        runCatching { tts?.stop() }
        _state.update { it.copy(speaking = false) }
    }

    fun localesFor(lang: SpeechLang): Locale = lang.locale()
}
