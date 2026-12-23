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

    suspend fun answer(context: Context, question: String, forceLang: SpeechLang? = null): BookAnswer =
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
            val hits = HybridSearch.search(context, cleaned.ifBlank { planned }, 5)
            if (hits.isEmpty()) {
                return@withContext BookAnswer(
                    if (lang == SpeechLang.ENGLISH) "I could not find anything about that in your books. Try asking with different words."
                    else "আপনার বইগুলোতে এই বিষয়ে কিছু পাইনি। অন্য শব্দে জিজ্ঞাসা করে দেখুন।",
                    emptyList(),
                    lang.code
                )
            }
            val top = hits.first()
            val excerpt = pickSentences(top.text, cleaned.ifBlank { question })
            val text = if (lang == SpeechLang.ENGLISH) {
                buildString {
                    append("According to “${top.bookTitle}”, ${top.pageLabel}, ")
                    append(excerpt.trimEnd('.', '!', '?', '।'))
                    append(". ")
                    if (hits.size > 1) {
                        val second = hits[1]
                        if (second.bookId != top.bookId || second.pageLabel != top.pageLabel) {
                            append("A related passage is in “${second.bookTitle}”, ${second.pageLabel}.")
                        }
                    }
                }.trim()
            } else {
                buildString {
                    append("“${top.bookTitle}” বইয়ের ${top.pageLabel} অনুযায়ী, ")
                    append(excerpt.trimEnd('.', '!', '?', '।'))
                    append("। ")
                    if (hits.size > 1) {
                        val second = hits[1]
                        if (second.bookId != top.bookId || second.pageLabel != top.pageLabel) {
                            append("সম্পর্কিত আরেকটি অংশ আছে “${second.bookTitle}” বইয়ের ${second.pageLabel}।")
                        }
                    }
                }.trim()
            }
            BookAnswer(text, hits, lang.code)
        }

    fun cleanQuestion(question: String): String {
        var q = question.trim()
        for (phrase in commandPhrases) {
            q = q.replace(phrase, " ", ignoreCase = true)
        }
        q = q.replace(Regex("^(বলুন|বল|বলো|please|tell me|what does|what is)\\s+", RegexOption.IGNORE_CASE), "")
        q = q.replace(Regex("[?؟।]+"), " ")
        return q.replace(Regex("\\s+"), " ").trim()
    }

    /** Selects up to two sentences that best match the question, in reading order. */
    fun pickSentences(text: String, query: String, maxChars: Int = 300): String {
        val clean = text.replace(Regex("\\s+"), " ").trim()
        if (clean.length <= maxChars) return clean
        val sentences = clean.split(Regex("(?<=[।.!?])\\s+")).map { it.trim() }.filter { it.length > 12 }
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
        if (out.length < maxChars - 60) {
            val next = scored.firstOrNull { it.first == best.first + 1 }
            if (next != null && out.length + next.second.length + 1 <= maxChars) {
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
