package com.lexora.app.voice.zonos

/**
 * Pure-Kotlin sentence chunker for seamless ZONOS3-Mini streaming synthesis.
 *
 * Splits long normalized texts (> [DEFAULT_MAX_CHUNK_CHARS] characters) at natural
 * multilingual sentence boundaries (`।`, `॥`, `.`, `؟`, `?`, `!`, `\n`), while avoiding
 * splits inside decimals or common abbreviations, and merging short adjacent sentences
 * up to [maxChunkChars] so consecutive chunks stream smoothly back-to-back.
 */
object ZonosSentenceChunker {

    const val DEFAULT_MAX_CHUNK_CHARS = 220

    private val whitespaceRegex = Regex("\\s+")

    private val commonAbbreviations = setOf(
        "mr", "mrs", "ms", "dr", "prof", "sr", "jr", "st", "rd", "ave", "blvd",
        "no", "vs", "etc", "inc", "ltd", "co", "govt", "dept", "engr", "capt",
        "gen", "col", "hon", "ref", "tel", "ext", "max", "min", "approx",
        "e.g", "i.e", "ড", "মি", "মো", "তাং", "নং", "পৃ", "অধ্যা", "ইঞ্জি", "টেলি", "দ", "أ"
    )

    private val primaryBoundaryChars = charArrayOf(
        '।',  // Bangla danda (U+0964)
        '॥',  // Bangla double danda (U+0965)
        '.',
        '؟',  // Arabic question mark (U+061F)
        '?',
        '!'
    )

    private val secondaryBoundaryChars = charArrayOf(
        '؛',  // Arabic semicolon (U+061B)
        ';',
        '،',  // Arabic comma (U+060C)
        ',',
        ':',
        '—',
        '–'
    )

    /**
     * Splits [text] into ordered non-blank chunks each preferring length `<= maxChunkChars`.
     */
    fun chunk(text: String, maxChunkChars: Int = DEFAULT_MAX_CHUNK_CHARS): List<String> {
        val limit = maxChunkChars.coerceAtLeast(16)
        val trimmed = text.trim()
        if (trimmed.isEmpty()) return emptyList()

        // Split on explicit line breaks first so separate notification lines keep natural pauses.
        val rawSegments = ArrayList<String>()
        for (line in trimmed.split('\n')) {
            val cleanLine = whitespaceRegex.replace(line.trim(), " ")
            if (cleanLine.isEmpty()) continue
            if (cleanLine.length <= limit) {
                rawSegments.add(cleanLine)
            } else {
                rawSegments.addAll(splitByPrimarySentences(cleanLine))
            }
        }

        if (rawSegments.isEmpty()) return emptyList()

        // Ensure every single segment respects `limit` via secondary punctuation / word fallback.
        val sizedSegments = ArrayList<String>(rawSegments.size)
        for (segment in rawSegments) {
            if (segment.length <= limit) {
                sizedSegments.add(segment)
            } else {
                sizedSegments.addAll(splitOversizedSegment(segment, limit))
            }
        }

        // Greedily pack short consecutive segments up to `limit` for smooth back-to-back streaming.
        val packed = ArrayList<String>()
        val current = StringBuilder()
        for (seg in sizedSegments) {
            if (current.isEmpty()) {
                current.append(seg)
            } else if (current.length + 1 + seg.length <= limit) {
                current.append(' ').append(seg)
            } else {
                packed.add(current.toString())
                current.clear()
                current.append(seg)
            }
        }
        if (current.isNotEmpty()) {
            packed.add(current.toString())
        }
        return packed
    }

    private fun splitByPrimarySentences(line: String): List<String> {
        val out = ArrayList<String>()
        var start = 0
        var i = 0
        val n = line.length

        while (i < n) {
            val ch = line[i]
            if (ch in primaryBoundaryChars && isValidSentenceBreak(line, i, ch)) {
                // Consume runs of sentence-ending punctuation (e.g., "...", "?!", "।").
                var end = i + 1
                while (end < n && line[end] in primaryBoundaryChars) {
                    end++
                }
                // Include immediate closing quotes/brackets attached to the punctuation.
                while (end < n && isClosingQuoteOrBracket(line[end])) {
                    end++
                }
                val part = line.substring(start, end).trim()
                if (part.isNotEmpty()) out.add(part)
                start = end
                while (start < n && line[start].isWhitespace()) start++
                i = start
                continue
            }
            i++
        }

        if (start < n) {
            val tail = line.substring(start).trim()
            if (tail.isNotEmpty()) out.add(tail)
        }
        return out
    }

    private fun isValidSentenceBreak(text: String, index: Int, ch: Char): Boolean {
        if (ch != '.') return true

        val prev = if (index > 0) text[index - 1] else '\u0000'
        val next = if (index + 1 < text.length) text[index + 1] else '\u0000'

        // Never split decimal numbers like 3.14 or versions like 1.5.0.
        if (prev.isDigit() && next.isDigit()) return false

        // Keep mid-word dot tokens (like URLs/emails/e.g.) intact when not followed by whitespace or EOL.
        if (next != '\u0000' && !next.isWhitespace() && next != '.' && !isClosingQuoteOrBracket(next)) {
            return false
        }

        // Handle ellipsis "..." as a single break at the end of the run.
        if (next == '.') return false

        // Avoid splitting after common abbreviations (e.g., "Dr. Karim", "Mr. Rahman").
        val tokenStart = findTokenStart(text, index)
        val rawToken = text.substring(tokenStart, index).lowercase()
        if (rawToken in commonAbbreviations) return false

        // Avoid splitting single uppercase initials like "A. K. Azad".
        if (rawToken.length == 1 && text[tokenStart].isUpperCase()) return false

        return true
    }

    private fun findTokenStart(text: String, endExclusive: Int): Int {
        var i = endExclusive - 1
        while (i >= 0 && !text[i].isWhitespace() && text[i] !in charArrayOf('(', '[', '"', '“', '\'')) {
            i--
        }
        return i + 1
    }

    private fun isClosingQuoteOrBracket(ch: Char): Boolean =
        ch == '"' || ch == '\'' || ch == '”' || ch == '’' || ch == ')' || ch == ']' || ch == '»'

    private fun splitOversizedSegment(segment: String, limit: Int): List<String> {
        val out = ArrayList<String>()
        var remaining = segment.trim()

        while (remaining.length > limit) {
            val splitAt = findBestBreakIndex(remaining, limit)
            val head = remaining.substring(0, splitAt).trim()
            if (head.isNotEmpty()) out.add(head)
            remaining = remaining.substring(splitAt).trim()
        }
        if (remaining.isNotEmpty()) {
            out.add(remaining)
        }
        return out
    }

    private fun findBestBreakIndex(text: String, limit: Int): Int {
        val minPreferred = (limit / 3).coerceAtLeast(1)

        // 1. Prefer secondary clause boundary punctuation inside [minPreferred, limit].
        for (i in limit - 1 downTo minPreferred) {
            if (text[i] in secondaryBoundaryChars) {
                return i + 1
            }
        }

        // 2. Otherwise split cleanly on the last whitespace within limit.
        for (i in limit downTo 1) {
            if (text[i - 1].isWhitespace()) {
                return i
            }
        }

        // 3. Last resort for an unbroken token longer than limit: avoid splitting a UTF-16 surrogate pair.
        var hard = limit.coerceAtMost(text.length)
        if (hard in 1 until text.length && text[hard - 1].isHighSurrogate()) {
            hard--
        }
        return hard.coerceAtLeast(1)
    }
}
