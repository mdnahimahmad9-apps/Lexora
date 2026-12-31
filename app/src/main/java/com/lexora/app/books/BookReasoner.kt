package com.lexora.app.books

import android.content.Context
import com.lexora.app.voice.SpeechLang
import com.lexora.app.voice.TextNormalizer
import com.lexora.app.voice.TtsScriptRouter
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * Cognitive dialog framer for book questions.
 * It never reads raw text: it finds the best passage with [HybridSearch] and
 * presents it like a confident speaker, naming the book and the page/section.
 */
object BookReasoner {

    private val commandPhrases = listOf(
        "বই থেকে বলো", "বই থেকে বল", "বই থেকে", "বইয়ে", "বই অনুযায়ী", "বই অনুসারে",
        "বইটা থেকে", "বইটি থেকে", "পৃষ্ঠা থেকে", "answer from the book", "from the book",
        "according to the book", "in the book", "search the book", "tell me from"
    )

    suspend fun answer(
        context: Context,
        question: String,
        forceLang: SpeechLang? = null,
        bookIdFilter: Long? = null
    ): BookAnswer =
        withContext(Dispatchers.IO) {
            val lang = forceLang ?: TtsScriptRouter.detectPrimary(question)
            val store = BookStore.get(context)
            val (bookCount, _, _) = store.stats()
            if (bookCount == 0) {
                return@withContext BookAnswer(
                    if (lang == SpeechLang.ENGLISH) "Your library is empty. Add a book first, then ask me again."
                    else "আপনার লাইব্রেরি এখনো খালি। আগে একটি বই যোগ করুন, তারপর আবার জিজ্ঞাসা করুন।",
                    emptyList(),
                    lang.code
                )
            }
            // Tier-2 only: the optional on-device planner may split a compound
            // question. It never writes facts - retrieval stays verbatim.
            val planned = com.lexora.app.ai.LiteRtLmRouter.planQuery(context, question)
                .firstOrNull()
                .orEmpty()
                .ifBlank { question }
            val cleaned = cleanQuestion(planned)
            val rawHits = HybridSearch.search(context, cleaned.ifBlank { planned }, if (bookIdFilter != null) 15 else 5)
            val hits = if (bookIdFilter != null) rawHits.filter { it.bookId == bookIdFilter }.take(5) else rawHits
            if (hits.isEmpty()) {
                return@withContext BookAnswer(
                    if (lang == SpeechLang.ENGLISH) "I could not find anything about that in your books. Try asking with different words."
                    else "আপনার বইগুলোতে এই বিষয়ে কিছু পাইনি। অন্য শব্দে জিজ্ঞাসা করে দেখুন।",
                    emptyList(),
                    lang.code
                )
            }
            val top = hits.first()
            val primaryExcerpt = pickSentences(top.text, cleaned.ifBlank { question }, maxChars = 650)

            // Optional Gemini synthesis when the user has a Gemini API key saved:
            // strictly grounded in the retrieved verbatim chunks with exact page numbers.
            val geminiText = if (com.lexora.app.calendar.GeminiCalendarVisionReader.hasApiKey(context)) {
                synthesizeWithGemini(context, question, hits, lang)
            } else null

            val text = geminiText ?: if (lang == SpeechLang.ENGLISH) {
                buildString {
                    append("According to “${top.bookTitle}” (${top.pageLabel}): ")
                    append(primaryExcerpt.trimEnd('.', '!', '?', '।'))
                    append(".")
                    val extra = hits.drop(1).filter {
                        it.bookId != top.bookId || it.pageLabel != top.pageLabel
                    }.take(2)
                    extra.forEach { h ->
                        val snip = pickSentences(h.text, cleaned.ifBlank { question }, maxChars = 320)
                        append("\n\nAlso in “${h.bookTitle}” (${h.pageLabel}): ")
                        append(snip.trimEnd('.', '!', '?', '।'))
                        append(".")
                    }
                }.trim()
            } else {
                buildString {
                    append("“${top.bookTitle}” বইয়ের ${top.pageLabel} অনুযায়ী: ")
                    append(primaryExcerpt.trimEnd('.', '!', '?', '।'))
                    append("।")
                    val extra = hits.drop(1).filter {
                        it.bookId != top.bookId || it.pageLabel != top.pageLabel
                    }.take(2)
                    extra.forEach { h ->
                        val snip = pickSentences(h.text, cleaned.ifBlank { question }, maxChars = 320)
                        append("\n\nআরও উল্লেখ আছে “${h.bookTitle}” বইয়ের ${h.pageLabel}-এ: ")
                        append(snip.trimEnd('.', '!', '?', '।'))
                        append("।")
                    }
                }.trim()
            }
            BookAnswer(text, hits, lang.code)
        }

    private fun synthesizeWithGemini(
        context: Context,
        question: String,
        hits: List<BookHit>,
        lang: SpeechLang
    ): String? {
        val apiKey = com.lexora.app.calendar.GeminiCalendarVisionReader.getApiKey(context)
        if (apiKey.isBlank()) return null
        val model = com.lexora.app.calendar.GeminiCalendarVisionReader.getModelId(context)
            .ifBlank { com.lexora.app.calendar.GeminiCalendarVisionReader.DEFAULT_MODEL }
        val contextBlock = hits.take(5).joinToString("\n\n") { h ->
            "[Book: ${h.bookTitle} | Page: ${h.pageLabel}]\n${h.text.take(1200)}"
        }
        val langHint = if (lang == SpeechLang.ENGLISH) "English" else "Bangla (বাংলা)"
        val prompt = """
Answer the user's question in $langHint using ONLY the book excerpts below.
Include all relevant details and ALWAYS cite the exact book title and page number(s) (e.g., পৃষ্ঠা ৫ / Page 5) for every fact you state.
If the excerpts do not contain the answer, say so clearly.

Question: $question

Excerpts:
$contextBlock
        """.trimIndent()

        var conn: java.net.HttpURLConnection? = null
        return try {
            val url = java.net.URL("https://generativelanguage.googleapis.com/v1beta/models/$model:generateContent?key=$apiKey")
            conn = (url.openConnection() as java.net.HttpURLConnection).apply {
                requestMethod = "POST"
                connectTimeout = 12_000
                readTimeout = 25_000
                doOutput = true
                setRequestProperty("Content-Type", "application/json; charset=UTF-8")
            }
            val payload = org.json.JSONObject().apply {
                put("contents", org.json.JSONArray().put(org.json.JSONObject().apply {
                    put("parts", org.json.JSONArray().put(org.json.JSONObject().put("text", prompt)))
                }))
                put("generationConfig", org.json.JSONObject().apply {
                    put("temperature", 0.2)
                })
            }
            conn.outputStream.use { it.write(payload.toString().toByteArray(Charsets.UTF_8)) }
            if (conn.responseCode !in 200..299) return null
            val body = conn.inputStream?.bufferedReader()?.readText().orEmpty()
            val parts = org.json.JSONObject(body)
                .optJSONArray("candidates")?.optJSONObject(0)
                ?.optJSONObject("content")?.optJSONArray("parts") ?: return null
            buildString {
                for (i in 0 until parts.length()) {
                    append(parts.optJSONObject(i)?.optString("text").orEmpty())
                }
            }.trim().takeIf { it.isNotBlank() }
        } catch (_: Exception) {
            null
        } finally {
            runCatching { conn?.disconnect() }
        }
    }

    fun cleanQuestion(question: String): String {
        var q = question.trim()
        for (phrase in commandPhrases) {
            q = q.replace(phrase, " ", ignoreCase = true)
        }
        q = q.replace(leadingPromptRegex, "")
        q = q.replace(punctuationRegex, " ")
        return q.replace(multiSpaceRegex, " ").trim()
    }

    private val leadingPromptRegex = Regex("^(বলুন|বল|বলো|please|tell me|what does|what is)\\s+", RegexOption.IGNORE_CASE)
    private val punctuationRegex = Regex("[?؟।]+")
    private val multiSpaceRegex = Regex("\\s+")
    private val sentenceSplitRegex = Regex("(?<=[।.!?])\\s+")

    /** Selects up to four sentences that best match the question, in reading order. */
    fun pickSentences(text: String, query: String, maxChars: Int = 650): String {
        val clean = text.replace(multiSpaceRegex, " ").trim()
        if (clean.length <= maxChars) return clean
        val sentences = clean.split(sentenceSplitRegex).map { it.trim() }.filter { it.length > 10 }
        if (sentences.isEmpty()) return clean.take(maxChars).trimEnd() + "…"
        val qTokens = HashingEmbedder.tokenize(query).toHashSet()
        val scored = sentences.mapIndexed { idx, s ->
            val toks = HashingEmbedder.tokenize(s)
            val overlap: Float = if (toks.isEmpty()) 0f else toks.count { it in qTokens }.toFloat() / toks.size
            Triple(idx, s, overlap)
        }
        var best = scored.first()
        for (x in scored) {
            if (x.third > best.third || (x.third == best.third && x.first < best.first)) best = x
        }
        val out = StringBuilder()
        out.append(best.second)
        for (offset in 1..3) {
            if (out.length >= maxChars - 50) break
            val next = scored.firstOrNull { it.first == best.first + offset } ?: break
            if (out.length + next.second.length + 1 <= maxChars) {
                out.append(' ').append(next.second)
            }
        }
        var result = out.toString()
        if (result.length > maxChars) {
            val cut = result.lastIndexOf(' ', maxChars).let { if (it > maxChars / 2) it else maxChars }
            result = result.substring(0, cut).trimEnd() + "…"
        }
        return result
    }
}
