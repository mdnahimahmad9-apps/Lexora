package com.lexora.knowledge.voice

import com.ibm.icu.text.Normalizer2

/**
 * Text clean-up before speaking or storing:
 *  - Unicode NFC (keeps Bangla kar/phala signs joined, e.g. ে + া -> ো)
 *  - Arabic BiDi shielding (U+2067 ... U+2069) so mixed text never flips RTL order
 *  - abbreviation, time and currency expansion into spoken words
 *  - stripping of markdown/emoji noise
 */
object TextNormalizer {

    private val nfc: Normalizer2 = Normalizer2.getNFCInstance()

    private val englishAbbreviations = mapOf(
        "Dr." to "Doctor", "Mr." to "Mister", "Mrs." to "Missus", "Ms." to "Miss",
        "Prof." to "Professor", "St." to "Saint", "Rd." to "Road", "Ave." to "Avenue",
        "No." to "number", "approx." to "approximately", "etc." to "etcetera",
        "e.g." to "for example", "i.e." to "that is", "vs." to "versus", "&" to " and ",
        "Ltd." to "Limited", "Govt." to "Government", "Rs." to "Rupees", "Tk." to "Taka"
    )

    private val banglaAbbreviations = mapOf(
        "ড." to "ডাক্তার", "শ্রী." to "শ্রী", "তা." to "তারিখ", "ইং" to "ইংরেজি",
        "বাং" to "বাংলা", "হি." to "হিজরি", "মো." to "মোহাম্মদ", "মোঃ" to "মোহাম্মদ",
        "সাং." to "সংখ্যা", "নং" to "নম্বর", "টেলি." to "টেলিফোন", "রোড." to "রোড"
    )

    private val arabicAbbreviations = mapOf(
        "ص" to "صلى الله عليه وسلم", "رح" to "رحمه الله", "د." to "دكتور"
    )

    private val markdownChars = Regex("[*_`~#>\\[\\]()|]")
    private val emoji = Regex("[\\x{1F000}-\\x{1FAFF}\\x{2600}-\\x{27BF}\\x{FE0F}\\x{200D}]")
    private val multiSpace = Regex("[\\s\\u00A0]+")

    fun nfcNormalize(text: String): String = nfc.normalize(text)

    /** Removes markdown, emoji and control characters. Keeps letters, digits, punctuation, diacritics. */
    fun clean(text: String): String {
        var s = nfcNormalize(text)
        s = s.replace("\u200C", "").replace("\u200D", "")
        s = emoji.replace(s, " ")
        s = markdownChars.replace(s, " ")
        s = s.replace(Regex("[\\u0000-\\u0008\\u000B\\u000C\\u000E-\\u001F]"), " ")
        val out = StringBuilder(s.length)
        var lastSpace = false
        for (c in s) {
            val isSpace = c == ' ' || c == '\n' || c == '\t' || c == '\r'
            if (isSpace) {
                if (!lastSpace) out.append(' ')
                lastSpace = true
            } else {
                out.append(c)
                lastSpace = false
            }
        }
        return out.toString().trim()
    }

    /**
     * Wraps every Arabic run with First-Strong-Isolate (U+2067) and Pop-Directional-Isolate (U+2069).
     * Bangla and English parts are untouched, so bidi rendering and reading stay in order.
     */
    fun shieldArabic(text: String): String {
        val out = StringBuilder()
        var inArabic = false
        var i = 0
        while (i < text.length) {
            val c = text[i]
            val isArabic = TtsScriptRouter.isArabicLetter(c) || c in '\u0660'..'\u0669'
            if (isArabic && !inArabic) {
                out.append('\u2067')
                inArabic = true
            } else if (!isArabic && inArabic) {
                // Keep a closing punctuation that belongs to the Arabic sentence inside the isolate.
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

    /** Full pipeline for display/storage. */
    fun normalizeForDisplay(text: String): String = shieldArabic(clean(text))

    /** Expands abbreviations, times and currency so TTS reads them naturally. */
    fun expandForSpeech(text: String): String {
        var s = text
        for ((k, v) in englishAbbreviations) {
            s = s.replace(k, v, ignoreCase = false)
        }
        for ((k, v) in banglaAbbreviations) s = s.replace(k, v)
        for ((k, v) in arabicAbbreviations) {
            s = Regex("(?<![\\p{L}])" + Regex.escape(k) + "(?![\\p{L}])").replace(s, v)
        }
        // Time: 10:30 -> "10 30" (engines read the digits in the surrounding language)
        s = Regex("\\b(\\d{1,2}):(\\d{2})\\b").replace(s) { m ->
            val h = m.groupValues[1]
            val min = m.groupValues[2]
            if (min == "00") "$h o'clock".replace("o'clock", "") + " " + h else "$h $min"
        }
        // Currency symbols
        s = s.replace("৳", " টাকা ").replace("$", " dollar ").replace("€", " euro ")
        return multiSpace.replace(s, " ").trim()
    }

    /** Clean + expand + NFC. Arabic chars remain intact; isolates are added by [normalizeForDisplay]. */
    fun normalizeForSpeech(text: String): String {
        val expanded = expandForSpeech(clean(text))
        return nfcNormalize(expanded)
    }
}
