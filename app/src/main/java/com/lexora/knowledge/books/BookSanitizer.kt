package com.lexora.knowledge.books

import com.ibm.icu.text.Normalizer2

/**
 * Cleans book text before it is indexed:
 *  - Unicode NFC (joins broken Bangla vowel signs: ে + া -> ো, keeps যুক্তবর্ণ)
 *  - Arabic presentation forms -> standard letters (NFKC for Arabic runs only),
 *    diacritics kept intact
 *  - legacy ANSI / Bijoy detection with a small curated fallback table
 *  - control characters and zero-width characters removed
 */
object BookSanitizer {

    private val nfc: Normalizer2 = Normalizer2.getNFCInstance()
    private val nfkc: Normalizer2 = Normalizer2.getNFKCInstance()

    /** Popular Bijoy (ANSI) words/signatures -> Unicode. Extendable table. */
    private val legacyMap: List<Pair<String, String>> = listOf(
        "Avwg" to "আমি", "Avg" to "আম", "Avpvi" to "আমার", "AvcQ" to "আসসালামু",
        "Bmj" to "ইন", "Bmjvg" to "ইসলাম", "KvR" to "কাজ", "Kvj" to "কাল",
        "gvby" to "মানুষ", "ej" to "বল", "ejv" to "বলা", "bes" to "বাংলা",
        "evsjv" to "বাংলা", "evsjv‡`k" to "বাংলাদেশ", "Abyev`" to "অনুবাদ",
        "cq" to "চল", "cyi" to "পুর", "cwo" to "পড়ি", "cyw_i" to "পৃথিবী",
        "AvMvgx" to "আগামী", "AvR" to "আজ", "KvjK" to "কাল", "mv¤cÖwZ" to "সম্প্রতি",
        "gvR" to "মাজ", "m¥ó" to "সৃষ্ট", "Dci" to "উপর", "bxP" to "নিচ",
        "Avgvi" to "আমার", "Zzwg" to "তুমি", "Zviv" to "তারা", "Avcwb" to "আপনি",
        "bvq" to "নয়", "Kib" to "কিন্তু", "ke" to "শব", "kã" to "শব্দ",
        "BwZgvj" to "ইতিমাল", "nvj" to "হাল", "fve" to "ভাব", "fvlv" to "ভাষা",
        "cvV" to "পাঠ", "eB" to "বই", "Mí" to "গল্প", "Dcb¨vm" to "উপন্যাস",
        "c„w_ex" to "পৃথিবী", "wek¦" to "বিশ্ব", "wek¦mvn‡Z¨" to "বিশ্বসাহিত্য"
    )

    /** True when the text looks like legacy ANSI/Bijoy text instead of Unicode Bangla. */
    fun looksLikeLegacyBijoy(text: String): Boolean {
        if (text.isEmpty()) return false
        // Real Unicode Bangla text has Bangla letters. Bijoy text has none but many
        // high ANSI characters and Bijoy-style letter clusters.
        var bangla = 0
        var highAnsi = 0
        var latin = 0
        for (c in text) {
            when {
                c in '\u0980'..'\u09FF' -> bangla++
                c in '\u0080'..'\u00FF' -> highAnsi++
                c in 'A'..'Z' || c in 'a'..'z' -> latin++
            }
        }
        if (bangla > latin * 0.15f) return false
        val hasSignature = listOf("Avwg", "Avgvi", "Bmjvg", "evsjv", "Avcwb", "Zzwg", "‡`k", "KvR").any { text.contains(it) }
        val highAnsiSignal = highAnsi >= 6 && highAnsi > latin * 0.03f && bangla == 0
        return hasSignature || (highAnsiSignal && latin > 10)
    }

    /** Partial legacy conversion (word and KAR/AA sign level). Unicode text passes through untouched. */
    fun convertLegacyBijoyIfNeeded(text: String): String {
        if (!looksLikeLegacyBijoy(text)) return text
        var s = text
        for ((legacy, unicode) in legacyMap.sortedByDescending { it.first.length }) {
            s = s.replace(legacy, unicode)
        }
        // Common Bijoy vowel signs / consonants (approximate, word-level map above is safer).
        val charMap = mapOf(
            '†' to 'ে', '‡' to 'ে', '' to '্', '' to '্', '…' to '।', 'Ø' to 'ক', 'Ø' to 'ক',
            'K' to 'ক', 'M' to 'গ', 'N' to 'ঘ', 'O' to 'ঙ', 'P' to 'চ', 'R' to 'জ', 'S' to 'ঝ',
            'T' to 'ট', 'U' to 'ঠ', 'V' to 'ড', 'W' to 'ঢ', 'X' to 'ণ', 'Y' to 'ত', 'Z' to 'থ',
            'a' to 'া', 'i' to 'ি', 'u' to 'ু', 'e' to 'ে', 'o' to 'ো', 'y' to "য়", 'v' to 'ব',
            'm' to 'স', 'n' to 'ন', 'b' to 'দ', 'c' to 'চ', 'd' to 'ড', 'f' to 'ফ', 'g' to 'ম',
            'h' to 'হ', 'j' to 'র', 'k' to 'ক', 'l' to 'ল', 'r' to 'র', 't' to 'ত', 'w' to 'ি',
            '`' to '্', '¼' to "ক্ষ", 'ç' to "চ্ছ", 'ø' to "ক্ত", 'š' to "ন্ন", '•' to "ক্ত"
        )
        val sb = StringBuilder(s.length)
        for (c in s) sb.append(charMap[c] ?: c)
        return sb.toString()
    }

    private fun normalizeArabicRun(run: String): String = nfkc.normalize(run)

    /** Cleans one piece of text for storage and indexing. */
    fun sanitize(raw: String): String {
        if (raw.isEmpty()) return ""
        var s = raw.replace("\r\n", "\n").replace('\r', '\n')
        s = s.replace("\uFEFF", "").replace("\u200B", "").replace("\u200C", "").replace("\u200D", "").replace("\u200E", "").replace("\u200F", "")
        s = convertLegacyBijoyIfNeeded(s)
        s = removeControlChars(s)
        // NFC for the whole text (Bangla kar/phala + Arabic harakat order).
        s = nfc.normalize(s)
        // Normalize Arabic presentation forms without touching other scripts.
        val sb = StringBuilder(s.length)
        var arabicStart = -1
        for (i in s.indices) {
            val c = s[i]
            val isArabic = c in '\u0600'..'\u06FF' || c in '\u0750'..'\u077F' || c in '\u08A0'..'\u08FF' ||
                c in '\uFB50'..'\uFDFF' || c in '\uFE70'..'\uFEFF'
            if (isArabic && arabicStart < 0) arabicStart = i
            if (!isArabic && arabicStart >= 0) {
                sb.append(normalizeArabicRun(s.substring(arabicStart, i)))
                arabicStart = -1
            }
            if (!isArabic && arabicStart < 0) sb.append(c)
        }
        if (arabicStart >= 0) sb.append(normalizeArabicRun(s.substring(arabicStart)))
        s = sb.toString()
        // Trim lines, collapse runs of blank lines, keep paragraph breaks.
        val lines = s.lines().map { it.trimEnd() }
        val out = StringBuilder(s.length)
        var blank = 0
        for (line in lines) {
            if (line.isBlank()) {
                blank++
                if (blank <= 1) out.append('\n')
            } else {
                blank = 0
                out.append(line).append('\n')
            }
        }
        return out.toString().trim()
    }

    private fun removeControlChars(s: String): String {
        val sb = StringBuilder(s.length)
        for (c in s) {
            if (c == '\n' || c == '\t' || c == ' ') sb.append(c)
            else if (c.code >= 0x20) sb.append(c)
        }
        return sb.toString()
    }
}
