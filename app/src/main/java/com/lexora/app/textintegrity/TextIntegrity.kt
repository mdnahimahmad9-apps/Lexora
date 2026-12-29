package com.lexora.app.textintegrity

import com.ibm.icu.text.BreakIterator
import com.ibm.icu.text.Normalizer2
import com.lexora.app.books.BookSanitizer
import java.util.Locale

/**
 * Layer 1: Zero-Corruption Text, Harakat & BiDi Integrity Core.
 *
 * Enforced across ingestion, indexing, UI display and TTS routing:
 *  - NFC normalisation (keeps Bangla kar/phala signs and Arabic harakat order).
 *  - Legacy ANSI Bangla (SutonnyMJ / Bijoy) detection + conversion to UTF-8.
 *  - Harakat preserved in [contentDisplay]; stripped only in [contentSearch].
 *  - Arabic segments inside Bangla/English text wrapped with RLI/PDI.
 *  - Grapheme-cluster and sentence splitting via ICU4J (never raw substring).
 */
object TextIntegrity {

    private val nfc: Normalizer2 = Normalizer2.getNFCInstance()

    fun nfcNormalize(text: String): String = nfc.normalize(text)

    fun isLegacyBangla(text: String): Boolean = BookSanitizer.looksLikeLegacyBijoy(text)

    fun legacyBanglaToUtf8(text: String): String = BookSanitizer.convertLegacyBijoyIfNeeded(text)

    /** Script of a single code point. */
    fun scriptOf(c: Char): Script = when {
        c in '\u0980'..'\u09FF' -> Script.BENGALI
        c in '\u0600'..'\u06FF' || c in '\u0750'..'\u077F' ||
            c in '\u08A0'..'\u08FF' || c in '\uFB50'..'\uFDFF' || c in '\uFE70'..'\uFEFF' -> Script.ARABIC
        (c in 'A'..'Z' || c in 'a'..'z' || c in '\u00C0'..'\u024F') -> Script.LATIN
        else -> Script.OTHER
    }

    /** True when the text contains letters from more than one script. */
    fun isMixed(text: String): Boolean {
        val found = HashSet<Script>()
        for (c in text) {
            val s = scriptOf(c)
            if (s != Script.OTHER) found.add(s)
        }
        return found.size > 1
    }

    /**
     * Canonical display text: NFC + legacy conversion + BiDi isolation.
     * Harakat (Mn marks) are preserved.
     */
    fun contentDisplay(text: String): String {
        var s = legacyBanglaToUtf8(text)
        s = s.replace("\r\n", "\n").replace('\r', '\n')
        s = nfcNormalize(s)
        return isolateArabic(s)
    }

    /**
     * Search shadow string: NFC + legacy conversion + diacritic (Mn) stripping.
     * Used only for lexical indexing, never displayed or spoken.
     */
    fun contentSearch(text: String): String {
        var s = legacyBanglaToUtf8(text)
        s = nfcNormalize(s)
        // Strip Arabic/other combining marks for lexical matching, but keep Bangla
        // vowel signs, hasanta (\u09CD), chandrabindu, and nukta intact.
        val sb = StringBuilder(s.length)
        for (c in s) {
            val isMn = Character.getType(c.code) == Character.NON_SPACING_MARK.toInt()
            if (!isMn || c in '\u0980'..'\u09FF') {
                sb.append(c)
            }
        }
        return sb.toString().lowercase(Locale.ROOT)
    }

    /** Wraps Arabic runs with RLI (U+2067) ... PDI (U+2069). */
    fun isolateArabic(text: String): String {
        val out = StringBuilder()
        var inArabic = false
        var i = 0
        while (i < text.length) {
            val c = text[i]
            val isArabic = scriptOf(c) == Script.ARABIC || c in '\u0660'..'\u0669'
            if (isArabic && !inArabic) {
                out.append('\u2067')
                inArabic = true
            } else if (!isArabic && inArabic) {
                if (c in "،؛؟.,!?" && (i + 1 >= text.length || text[i + 1] == ' ')) {
                    out.append(c)
                    out.append('\u2069')
                    inArabic = false
                    i++
                    continue
                }
                out.append('\u2069')
                inArabic = false
            }
            out.append(c)
            i++
        }
        if (inArabic) out.append('\u2069')
        return out.toString()
    }

    /** Grapheme-cluster safe split into characters via ICU4J. */
    fun splitGraphemes(text: String, locale: Locale = Locale.getDefault()): List<String> {
        if (text.isEmpty()) return emptyList()
        val it = BreakIterator.getCharacterInstance(locale)
        it.setText(text)
        val out = ArrayList<String>()
        var start = it.first()
        var end = it.next()
        while (end != BreakIterator.DONE) {
            out.add(text.substring(start, end))
            start = end
            end = it.next()
        }
        return out
    }

    /** Sentence split via ICU4J sentence BreakIterator (never raw substring indices). */
    fun splitSentences(text: String, locale: Locale = Locale.getDefault()): List<String> {
        if (text.isBlank()) return emptyList()
        val it = BreakIterator.getSentenceInstance(locale)
        it.setText(text)
        val out = ArrayList<String>()
        var start = it.first()
        var end = it.next()
        while (end != BreakIterator.DONE) {
            val s = text.substring(start, end).trim()
            if (s.isNotEmpty()) out.add(s)
            start = end
            end = it.next()
        }
        return out
    }

    /** Preserve pre-base vowels / reph: ensure NFC so consonant clusters stay intact. */
    fun protectClusters(text: String): String = nfcNormalize(text)
}