package com.lexora.app.engine

import com.lexora.app.data.LexoraPrefs
import com.google.mlkit.genai.common.DownloadStatus
import com.google.mlkit.genai.common.FeatureStatus
import com.google.mlkit.genai.prompt.Generation
import com.google.mlkit.genai.prompt.GenerativeModel
import com.google.mlkit.genai.prompt.TextPart
import com.google.mlkit.genai.prompt.generateContentRequest
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.util.Locale

var LexoraPrefs.nanoAiEnabled: Boolean
    get() = sp.getBoolean("nano_ai_enabled", true)
    set(v) = sp.edit().putBoolean("nano_ai_enabled", v).apply()

enum class NanoAvailability {
    READY,
    DOWNLOADABLE,
    DOWNLOADING,
    UNAVAILABLE
}

object NanoCognitiveEngine {

    private val client: GenerativeModel by lazy { Generation.getClient() }

    suspend fun checkAvailability(): NanoAvailability = withContext(Dispatchers.IO) {
        runCatching {
            when (client.checkStatus()) {
                FeatureStatus.AVAILABLE -> NanoAvailability.READY
                FeatureStatus.DOWNLOADABLE -> NanoAvailability.DOWNLOADABLE
                FeatureStatus.DOWNLOADING -> NanoAvailability.DOWNLOADING
                else -> NanoAvailability.UNAVAILABLE
            }
        }.getOrDefault(NanoAvailability.UNAVAILABLE)
    }

    suspend fun warmup() = withContext(Dispatchers.IO) {
        runCatching {
            if (client.checkStatus() == FeatureStatus.AVAILABLE) {
                client.warmup()
            }
        }
    }

    suspend fun downloadNanoModel(onStatusText: (String) -> Unit): Boolean = withContext(Dispatchers.IO) {
        runCatching {
            when (client.checkStatus()) {
                FeatureStatus.AVAILABLE -> {
                    onStatusText("Gemini Nano Ready")
                    true
                }
                FeatureStatus.DOWNLOADING -> {
                    onStatusText("AICore Download In Progress...")
                    false
                }
                FeatureStatus.DOWNLOADABLE -> {
                    var completed = false
                    client.download().collect { status ->
                        when (status) {
                            is DownloadStatus.DownloadStarted -> onStatusText("Starting AICore Nano Download...")
                            is DownloadStatus.DownloadProgress -> {
                                val mb = status.totalBytesDownloaded / (1024L * 1024L)
                                onStatusText("Downloading Nano: ${mb}MB")
                            }
                            DownloadStatus.DownloadCompleted -> {
                                onStatusText("Gemini Nano Ready!")
                                completed = true
                            }
                            is DownloadStatus.DownloadFailed -> {
                                onStatusText("Failed: ${status.e.message ?: "Error"}")
                            }
                        }
                    }
                    completed
                }
                else -> {
                    onStatusText("Device NPU Not Supported (Offline Fallback Active)")
                    false
                }
            }
        }.getOrDefault(false)
    }

    suspend fun summarizeNotification(sender: String, body: String): String? = withContext(Dispatchers.IO) {
        val cleanBody = body.trim().take(1200)
        if (cleanBody.length < 40) return@withContext null
        runCatching {
            if (client.checkStatus() != FeatureStatus.AVAILABLE) return@runCatching null
            withTimeoutOrNull(4500L) {
                val prompt = buildString {
                    appendLine("Summarize this phone notification into ONE short, natural spoken sentence (max 22 words). Preserve any numbers, amounts, or times. Output only the summary sentence.")
                    appendLine("Sender: $sender")
                    appendLine("Message: $cleanBody")
                }
                val req = generateContentRequest(TextPart(prompt)) {
                    temperature = 0.2f
                    topK = 16
                    maxOutputTokens = 80
                }
                client.generateContent(req).candidates.firstOrNull()?.text?.trim()?.takeIf { it.isNotEmpty() }
            }
        }.getOrNull()
    }

    suspend fun generateSmartReplies(sender: String, body: String): List<String> = withContext(Dispatchers.IO) {
        val fallback = listOf(
            "Okay, got it!",
            "I'm busy right now, will call you shortly.",
            "On my way."
        )
        val cleanBody = body.trim().take(600)
        if (cleanBody.isEmpty()) return@withContext fallback

        val aiReplies = runCatching {
            if (client.checkStatus() != FeatureStatus.AVAILABLE) return@runCatching null
            withTimeoutOrNull(4000L) {
                val prompt = buildString {
                    appendLine("Generate 3 short, polite reply options (max 8 words each) for this message, separated by newlines with no numbering or bullets.")
                    appendLine("From: $sender")
                    appendLine("Message: $cleanBody")
                }
                val req = generateContentRequest(TextPart(prompt)) {
                    temperature = 0.4f
                    topK = 24
                    maxOutputTokens = 90
                }
                val raw = client.generateContent(req).candidates.firstOrNull()?.text.orEmpty()
                raw.lines()
                    .map { it.trim().trimStart('-', '*', '•', '1', '2', '3', '.', ')').trim() }
                    .filter { it.length in 2..80 }
                    .take(3)
                    .takeIf { it.isNotEmpty() }
            }
        }.getOrNull()

        aiReplies ?: fallback
    }

    suspend fun semanticSearchLogs(
        query: String,
        prefs: LexoraPrefs,
        logs: List<LexoraPrefs.LogEntry>
    ): List<LexoraPrefs.LogEntry> = withContext(Dispatchers.IO) {
        val q = query.trim()
        if (q.isEmpty()) return@withContext logs

        val ftsHits = prefs.searchOfflineLogs(q)
        val candidates = logs.take(32)
        if (candidates.isEmpty()) return@withContext ftsHits

        val aiMatched: List<LexoraPrefs.LogEntry> = runCatching {
            if (client.checkStatus() != FeatureStatus.AVAILABLE) return@runCatching emptyList()
            withTimeoutOrNull(5000L) {
                val listing = buildString {
                    candidates.forEachIndexed { idx, e ->
                        appendLine("[$idx] ${e.app} (${e.categoryTag}): ${e.title} - ${e.spoken.take(90)}")
                    }
                }
                val prompt = buildString {
                    appendLine("Find the indices of logs semantically relevant to the search query: \"$q\".")
                    appendLine("Understand intent and Bengali/English meaning (e.g. money = bKash/Nagad/Bank, ride = Uber/Pathao).")
                    appendLine("Return ONLY comma-separated index numbers like: 0, 4, 7. Return NONE if nothing matches.")
                    appendLine(listing)
                }
                val req = generateContentRequest(TextPart(prompt)) {
                    temperature = 0.1f
                    topK = 10
                    maxOutputTokens = 48
                }
                val raw = client.generateContent(req).candidates.firstOrNull()?.text.orEmpty().uppercase(Locale.ENGLISH)
                if (raw.contains("NONE")) {
                    emptyList()
                } else {
                    Regex("\\d+").findAll(raw)
                        .mapNotNull { it.value.toIntOrNull() }
                        .filter { it in candidates.indices }
                        .distinct()
                        .map { candidates[it] }
                        .toList()
                }
            } ?: emptyList()
        }.getOrDefault(emptyList())

        (aiMatched + ftsHits).distinctBy { "${it.time}_${it.spoken}" }
    }
}
