package com.lexora.app.engine

import java.text.Normalizer

object BanglaPronunciationNormalizer {

    private val bn0To99 = arrayOf(
        "শূন্য", "এক", "দুই", "তিন", "চার", "পাঁচ", "ছয়", "সাত", "আট", "নয়",
        "দশ", "এগারো", "বারো", "তেরো", "চৌদ্দ", "পনেরো", "ষোলো", "সতেরো", "আঠারো", "উনিশ",
        "বিশ", "একুশ", "বাইশ", "তেইশ", "চব্বিশ", "পঁচিশ", "ছাব্বিশ", "সাতাশ", "আটাশ", "ঊনত্রিশ",
        "ত্রিশ", "একত্রিশ", "বত্রিশ", "তেত্রিশ", "চৌত্রিশ", "পঁয়ত্রিশ", "ছত্রিশ", "সাঁইত্রিশ", "আটত্রিশ", "ঊনচল্লিশ",
        "চল্লিশ", "একচল্লিশ", "বিয়াল্লিশ", "তেতাল্লিশ", "চুয়াল্লিশ", "পঁয়তাল্লিশ", "ছেচল্লিশ", "সাতচল্লিশ", "আটচল্লিশ", "ঊনপঞ্চাশ",
        "পঞ্চাশ", "একান্ন", "বাহান্ন", "তিপ্পান্ন", "চুয়ান্ন", "পঞ্চান্ন", "ছাপ্পান্ন", "সাতান্ন", "আটান্ন", "ঊনষাট",
        "ষাট", "একষট্টি", "বাষট্টি", "তেষট্টি", "চৌষট্টি", "পঁয়ষট্টি", "ছেষট্টি", "সাতষট্টি", "আটষট্টি", "ঊনসত্তর",
        "সত্তর", "একাত্তর", "বাহাত্তর", "তিয়াত্তর", "চুয়াত্তর", "পঁচাত্তর", "ছিয়াত্তর", "সাতাত্তর", "আটাত্তর", "ঊনআশি",
        "আশি", "একাশি", "বিরাশি", "তিরাশি", "চুরাশি", "পঁচাশি", "ছিয়াশি", "সাতাশি", "আটাশি", "ঊননব্বই",
        "নব্বই", "একানব্বই", "বিরানব্বই", "তিরানব্বই", "চুরানব্বই", "পঁচানব্বই", "ছিয়ানব্বই", "সাতানব্বই", "আটানব্বই", "নিরানব্বই"
    )

    private val banglaCharRegex = Regex("[\\u0980-\\u09FF]")
    private val invisibleJunkRegex = Regex("[\\u200B\\u200E\\u200F\\uFEFF\\u00AD]")
    private val hyphenBreakRegex = Regex("([\\u0980-\\u09FFA-Za-z])-[\\r\\n]+([\\u0980-\\u09FFA-Za-z])")
    private val splitVowelSignRegex = Regex("([\\u0995-\\u09B9\\u09DC-\\u09DF])\\s+([\\u09BE-\\u09CC\\u09CD\\u0981-\\u0983])")
    private val orphanViramaRegex = Regex("\\u09CD(?=$|[.,!?।;:])")
    private val percentRegex = Regex("([\\d,\\u09E6-\\u09EF]+)\\s*%")
    private val numberTokenRegex = Regex("\\b([\\d\\u09E6-\\u09EF]+(?:,[\\d\\u09E6-\\u09EF]+)*(?:\\.[\\d\\u09E6-\\u09EF]+)?)\\b")
    private val multiSpaceRegex = Regex("\\s+")

    fun normalizeUnicode(raw: String): String {
        if (raw.isEmpty()) return ""
        var text = Normalizer.normalize(raw, Normalizer.Form.NFC)

        // Fix split Bengali composite characters commonly emitted by PDFs / keyboards
        text = text
            .replace("\u09C7\u09BE", "\u09CB") // ে + া -> ো
            .replace("\u09C7\u09D7", "\u09CC") // ে + ৗ -> ৌ
            .replace("\u09AF\u09BC", "\u09DF") // য + ় -> য়
            .replace("\u09A1\u09BC", "\u09DC") // ড + ় -> ড়
            .replace("\u09A2\u09BC", "\u09DD") // ঢ + ় -> ঢ়
            .replace("৷", "।")

        // Keep ZWNJ/ZWJ: they are part of correct Bengali conjuncts and words.
        text = text.replace(hyphenBreakRegex, "$1$2")
        text = text.replace(invisibleJunkRegex, "")
        text = text.replace(splitVowelSignRegex, "$1$2")
        text = text.replace(orphanViramaRegex, "")
        return text.replace(multiSpaceRegex, " ").trim()
    }

    fun truncateSafeAtWordBoundary(input: String, maxChars: Int): String {
        val clean = normalizeUnicode(input)
        if (clean.length <= maxChars) return clean
        val slice = clean.substring(0, maxChars)
        val breakChars = charArrayOf(' ', '\n', '।', '.', ',', '?', '!')
        val lastBreak = slice.lastIndexOfAny(breakChars)
        if (lastBreak <= 0) {
            // No safe break inside the limit. Take the full next word so a word is never cut in half.
            var end = maxChars
            while (end < clean.length && clean[end] !in breakChars) end++
            return clean.substring(0, end).trimEnd(*breakChars)
        }
        var cutPoint = lastBreak
        // Never end on a combining mark (Bengali vowel sign / hasanta / nukta).
        while (cutPoint > 0 && isCombiningMark(clean[cutPoint - 1])) cutPoint--
        return slice.substring(0, cutPoint).trimEnd(*breakChars)
    }

    private fun isCombiningMark(ch: Char): Boolean {
        return ch in '\u09BE'..'\u09CD' || ch in '\u0981'..'\u0983' || ch == '\u09BC' ||
            ch == '\u200C' || ch == '\u200D' || ch == '\u09D7' || ch == '\u09E2' || ch == '\u09E3'
    }

    fun prepareForTts(raw: String, isBanglaContext: Boolean = banglaCharRegex.containsMatchIn(raw)): String {
        var text = normalizeUnicode(raw)
        if (text.isEmpty()) return ""

        if (isBanglaContext) {
            text = verbalizeBanglaNumbersInText(text)
            text = text
                .replace("৳", " টাকা ")
                .replace("।", ". ")
        }
        return text.replace(multiSpaceRegex, " ").trim()
    }

    fun verbalizeBanglaNumbersInText(input: String): String {
        var out = input.replace(percentRegex) { m ->
            val clean = banglaToAsciiDigits(m.groupValues[1]).replace(",", "")
            val n = clean.toLongOrNull()
            if (n != null && n in 0L..999_999_999L) "${numberToBanglaWords(n)} শতাংশ" else m.value
        }

        out = out.replace(numberTokenRegex) { m ->
            val rawNum = m.groupValues[1]
            val ascii = banglaToAsciiDigits(rawNum).replace(",", "")
            if (ascii.contains('.')) {
                val parts = ascii.split('.')
                val intPart = parts.getOrNull(0)?.toLongOrNull()
                val fracStr = parts.getOrNull(1).orEmpty()
                if (intPart != null && intPart in 0L..99_999_999L && fracStr.length <= 4) {
                    val intWords = numberToBanglaWords(intPart)
                    val fracWords = fracStr.map { ch -> bn0To99[ch - '0'] }.joinToString(" ")
                    if (fracStr.all { it == '0' }) intWords else "$intWords দশমিক $fracWords"
                } else {
                    rawNum
                }
            } else {
                // Keep long phone numbers / codes (> 8 digits or leading zero like 017...) digit-by-digit
                if (ascii.length >= 6 && ascii.startsWith("0")) {
                    ascii.map { ch -> bn0To99[ch - '0'] }.joinToString(" ")
                } else {
                    val n = ascii.toLongOrNull()
                    if (n != null && n in 0L..999_999_999L && ascii.length <= 8) {
                        numberToBanglaWords(n)
                    } else {
                        ascii.map { ch -> bn0To99[(ch - '0').coerceIn(0, 9)] }.joinToString(" ")
                    }
                }
            }
        }
        return out.replace(multiSpaceRegex, " ").trim()
    }

    fun numberToBanglaWords(num: Long): String {
        if (num < 0L) return "মাইনাস ${numberToBanglaWords(-num)}"
        if (num < 100L) return bn0To99[num.toInt()]

        val parts = mutableListOf<String>()
        var rem = num

        val crore = rem / 10_000_000L
        if (crore > 0L) {
            parts.add("${numberToBanglaWords(crore)} কোটি")
            rem %= 10_000_000L
        }
        val lakh = rem / 100_000L
        if (lakh > 0L) {
            parts.add("${bn0To99[lakh.toInt()]} লক্ষ")
            rem %= 100_000L
        }
        val thousand = rem / 1_000L
        if (thousand > 0L) {
            parts.add("${bn0To99[thousand.toInt()]} হাজার")
            rem %= 1_000L
        }
        val hundred = rem / 100L
        if (hundred > 0L) {
            parts.add("${bn0To99[hundred.toInt()]}শো")
            rem %= 100L
        }
        if (rem > 0L) {
            parts.add(bn0To99[rem.toInt()])
        }
        return parts.joinToString(" ")
    }

    fun banglaToAsciiDigits(input: String): String {
        val sb = StringBuilder(input.length)
        for (ch in input) {
            if (ch in '\u09E6'..'\u09EF') {
                sb.append(('0'.code + (ch.code - '\u09E6'.code)).toChar())
            } else {
                sb.append(ch)
            }
        }
        return sb.toString()
    }
}
