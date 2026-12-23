package com.lexora.knowledge.voice

import java.util.Locale

enum class SpeechLang(val code: String, val bcp47: String) {
    BANGLA("bn", "bn-BD"),
    ARABIC("ar", "ar-SA"),
    ENGLISH("en", "en-US");

    fun locale(): Locale = Locale.forLanguageTag(bcp47)
}

data class ScriptChunk(val text: String, val lang: SpeechLang)

/**
 * Splits a mixed sentence into language chunks by Unicode script.
 *
 * Bangla  : U+0980..U+09FF
 * Arabic  : U+0600..U+06FF, U+0750..U+077F, U+08A0..U+08FF, U+FB50..U+FDFF, U+FE70..U+FEFF
 * English : Latin letters (plus everything that is not Bangla/Arabic script)
 *
 * Digits, spaces and punctuation stay with the text around them so numbers keep
 * their language context ("১০ই পৌষ" stays Bangla, "25 December" stays English).
 */
object TtsScriptRouter {

    fun isBanglaLetter(c: Char): Boolean =
        c in '\u0980'..'\u09FF' && (c.isLetter() || c in '\u0981'..'\u0983' || c in '\u09BC'..'\u09CD')

    fun isArabicLetter(c: Char): Boolean {
        val inRanges = c in '\u0600'..'\u06FF' || c in '\u0750'..'\u077F' ||
            c in '\u08A0'..'\u08FF' || c in '\uFB50'..'\uFDFF' || c in '\uFE70'..'\uFEFF'
        return inRanges && (c.isLetter() || c in '\u064B'..'\u065F' || c == '\u0670' || c == '\u06D6')
    }

    fun scriptLang(c: Char): SpeechLang? = when {
        isBanglaLetter(c) -> SpeechLang.BANGLA
        isArabicLetter(c) -> SpeechLang.ARABIC
        c in 'A'..'Z' || c in 'a'..'z' || c in '\u00C0'..'\u024F' -> SpeechLang.ENGLISH
        else -> null
    }

    /** Returns the language of the first script character found, or ENGLISH. */
    fun detectPrimary(text: String): SpeechLang {
        for (c in text) {
            scriptLang(c)?.let { return it }
        }
        return SpeechLang.ENGLISH
    }

    /** True when the text contains letters from more than one script. */
    fun isMixed(text: String): Boolean {
        val found = HashSet<SpeechLang>()
        for (c in text) scriptLang(c)?.let { found.add(it) }
        return found.size > 1
    }

    fun split(text: String): List<ScriptChunk> {
        if (text.isBlank()) return emptyList()
        val chunks = ArrayList<ScriptChunk>()
        val buf = StringBuilder()
        var current: SpeechLang? = null
        // Neutral chars (spaces, digits, punctuation) are held back. They join the
        // same-script letters after them, or the next script chunk when the language
        // changes. So ". 25 December" after an Arabic sentence goes to the English
        // chunk, never to the Arabic one.
        val neutral = StringBuilder()

        fun flush() {
            if (buf.isNotBlank()) {
                chunks.add(ScriptChunk(buf.toString().trim(), current ?: SpeechLang.ENGLISH))
            }
            buf.setLength(0)
        }

        for (c in text) {
            val lang = scriptLang(c)
            if (lang == null) {
                neutral.append(c)
                continue
            }
            if (current == null) {
                current = lang
                buf.append(neutral)
                neutral.setLength(0)
                buf.append(c)
            } else if (lang == current) {
                buf.append(neutral)
                neutral.setLength(0)
                buf.append(c)
            } else {
                flush()
                current = lang
                buf.append(neutral)
                neutral.setLength(0)
                buf.append(c)
            }
        }
        flush()
        // Trailing neutral text (if any) goes to the last chunk.
        val tail = neutral.toString().trim()
        if (tail.isNotEmpty()) {
            if (chunks.isEmpty()) chunks.add(ScriptChunk(tail, SpeechLang.ENGLISH))
            else chunks[chunks.size - 1] = chunks.last().copy(text = chunks.last().text + " " + tail)
        }
        return chunks
    }
}
