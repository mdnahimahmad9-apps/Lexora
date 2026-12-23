package com.lexora.knowledge.books

import java.text.Normalizer

/**
 * BERT WordPiece tokenizer for the multilingual MiniLM embedder.
 *
 * The bundled model is `bert-base-multilingual-cased`, so text is NOT
 * lowercased and accents are kept. One shared vocabulary covers Bangla,
 * Arabic and English words (and 100+ other languages), with `##` pieces for
 * word fragments. Everything runs on the phone; no tokenizer file is
 * downloaded at run time.
 */
class WordPieceTokenizer(vocabLines: List<String>) {

    private val vocab = HashMap<String, Int>(vocabLines.size * 2)
    private val unk: Int
    private val cls: Int
    private val sep: Int
    private val pad: Int

    init {
        vocabLines.forEachIndexed { index, raw ->
            val token = raw.trimEnd('\r', '\n')
            if (token.isNotEmpty() && !vocab.containsKey(token)) vocab[token] = index
        }
        unk = vocab["[UNK]"] ?: 100
        cls = vocab["[CLS]"] ?: 101
        sep = vocab["[SEP]"] ?: 102
        pad = vocab["[PAD]"] ?: 0
    }

    val size: Int get() = vocab.size

    class Tokens(val ids: LongArray, val mask: LongArray, val types: LongArray)

    fun encode(text: String, maxTokens: Int = 384): Tokens {
        val ids = ArrayList<Long>(maxTokens)
        ids.add(cls.toLong())
        val limit = maxTokens - 2
        outer@ for (word in basicTokenize(text)) {
            for (piece in wordPieces(word)) {
                if (ids.size - 1 >= limit) break@outer
                ids.add(piece.toLong())
            }
        }
        ids.add(sep.toLong())
        val mask = LongArray(ids.size) { 1L }
        val types = LongArray(ids.size) { 0L }
        return Tokens(ids.toLongArray(), mask, types)
    }

    fun id(token: String): Int = vocab[token] ?: unk

    fun padId(): Int = pad

    /** Whitespace split after NFC normalisation and punctuation isolation. */
    fun basicTokenize(text: String): List<String> {
        val cleaned = StringBuilder(text.length)
        for (ch in Normalizer.normalize(text, Normalizer.Form.NFC)) {
            when {
                ch == '\u0000' || ch == '\uFFFD' -> cleaned.append(' ')
                ch.isWhitespace() -> cleaned.append(' ')
                isControl(ch) -> Unit
                isPunctuation(ch) -> {
                    cleaned.append(' ').append(ch).append(' ')
                }
                else -> cleaned.append(ch)
            }
        }
        return cleaned.toString().split(' ').filter { it.isNotEmpty() }
    }

    fun wordPieces(word: String): List<Int> {
        if (word.length > 100) return listOf(unk)
        val out = ArrayList<Int>()
        var start = 0
        while (start < word.length) {
            var end = word.length
            var matched = -1
            while (start < end) {
                val piece = if (start == 0) {
                    word.substring(start, end)
                } else {
                    "##" + word.substring(start, end)
                }
                val hit = vocab[piece]
                if (hit != null) {
                    matched = hit
                    break
                }
                end--
            }
            if (matched < 0) return listOf(unk)
            out.add(matched)
            start = end
        }
        return out
    }

    private fun isControl(ch: Char): Boolean {
        val type = Character.getType(ch)
        return type == Character.CONTROL.toInt() || type == Character.FORMAT.toInt()
    }

    private fun isPunctuation(ch: Char): Boolean {
        if (ch in '!'..'/' || ch in ':'..'@' || ch in '['..'`' || ch in '{'..'~') return true
        return when (Character.getType(ch).toInt()) {
            Character.CONNECTOR_PUNCTUATION.toInt(),
            Character.DASH_PUNCTUATION.toInt(),
            Character.START_PUNCTUATION.toInt(),
            Character.END_PUNCTUATION.toInt(),
            Character.INITIAL_QUOTE_PUNCTUATION.toInt(),
            Character.FINAL_QUOTE_PUNCTUATION.toInt(),
            Character.OTHER_PUNCTUATION.toInt() -> true
            else -> false
        }
    }

    companion object {
        /** Builds a tokenizer from the vocabulary file contents (one token per line). */
        fun fromText(vocabText: String): WordPieceTokenizer =
            WordPieceTokenizer(vocabText.split('\n'))
    }
}
