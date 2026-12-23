package com.lexora.knowledge.books

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import com.artifex.mupdf.fitz.Document
import com.artifex.mupdf.fitz.Page
import com.artifex.mupdf.fitz.StructuredText
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.zip.ZipInputStream

/**
 * Imports PDF, EPUB, TXT and JSON books from the phone storage (SAF), cleans
 * the text with [BookSanitizer], splits it into page/paragraph chunks and
 * writes them to [BookStore]. 100% offline.
 */
object BookImporter {

    private const val MAX_CHUNK = 1100

    private data class Spec(val chapter: String, val pageLabel: String, val text: String)

    private data class Parsed(
        val title: String,
        val author: String?,
        val format: String,
        val pageCount: Int,
        val specs: List<Spec>
    )

    suspend fun import(context: Context, uri: Uri): BookImportResult = withContext(Dispatchers.IO) {
        runCatching {
            val appCtx = context.applicationContext
            val displayName = queryDisplayName(appCtx, uri) ?: "book"
            val bytes = appCtx.contentResolver.openInputStream(uri)?.use { it.readBytes() }
                ?: return@runCatching BookImportResult(null, "The file could not be opened")
            if (bytes.isEmpty()) return@runCatching BookImportResult(null, "The file is empty")

            val baseName = displayName.substringBeforeLast('.', displayName).ifBlank { "Untitled" }
            val lowerName = displayName.lowercase()
            val isZip = bytes.size > 4 && bytes[0] == 'P'.code.toByte() && bytes[1] == 'K'.code.toByte()
            val head = String(bytes, 0, minOf(bytes.size, 2048), Charsets.ISO_8859_1).trimStart()

            val parsed: Parsed = when {
                lowerName.endsWith(".pdf") || head.startsWith("%PDF") -> parsePdf(appCtx, bytes, baseName)
                lowerName.endsWith(".epub") || isZip -> parseEpub(bytes, baseName) ?: run {
                    if (lowerName.endsWith(".epub")) throw IllegalStateException("This EPUB could not be read")
                    parseTxt(decodeText(bytes), baseName, "TXT")
                }
                lowerName.endsWith(".json") || head.startsWith("{") || head.startsWith("[") ->
                    parseJson(decodeText(bytes), baseName) ?: parseTxt(decodeText(bytes), baseName, "JSON")
                else -> parseTxt(decodeText(bytes), baseName, "TXT")
            }

            if (parsed.specs.isEmpty()) {
                return@runCatching BookImportResult(null, "No readable text was found in this file")
            }

            val chunks = parsed.specs.mapIndexed { i, spec ->
                BookChunk(ord = i, chapter = spec.chapter, pageLabel = spec.pageLabel, text = spec.text)
            }
            val totalChars = chunks.sumOf { it.text.length }
            val store = BookStore.get(appCtx)
            val saved = store.addBook(
                Book(
                    title = parsed.title.ifBlank { baseName },
                    author = parsed.author,
                    format = parsed.format,
                    pageCount = parsed.pageCount,
                    charCount = totalChars,
                    addedAt = System.currentTimeMillis()
                ),
                chunks
            )
            HybridSearch.rebuildNativeIndex(appCtx)
            BookImportResult(saved, null)
        }.getOrElse { e ->
            BookImportResult(null, "Import failed: ${e.message ?: "unknown error"}")
        }
    }

    private fun queryDisplayName(context: Context, uri: Uri): String? {
        return runCatching {
            context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
                if (c.moveToFirst()) c.getString(0) else null
            }
        }.getOrNull() ?: uri.lastPathSegment?.substringAfterLast('/')
    }

    // ---------- formats ----------

    private fun parsePdf(context: Context, bytes: ByteArray, baseName: String): Parsed {
        // MuPDF (net.timelegend.mupdf:fitz) opens the PDF offline and gives the
        // text of every page, so the book keeps page numbers and references.
        val tmp = File.createTempFile("lexora_", ".pdf", context.cacheDir)
        try {
            tmp.writeBytes(bytes)
            val doc = Document.openDocument(tmp.absolutePath, "application/pdf")
            try {
                val title = runCatching { doc.getMetaData(Document.META_INFO_TITLE) }.getOrNull()
                    ?.trim()?.takeIf { it.isNotBlank() } ?: baseName
                val author = runCatching { doc.getMetaData(Document.META_INFO_AUTHOR) }.getOrNull()
                    ?.trim()?.takeIf { it.isNotBlank() }
                val pageCount = doc.countPages()
                val specs = ArrayList<Spec>()
                for (p in 1..pageCount) {
                    val text = runCatching {
                        val page = doc.loadPage(p - 1)
                        try {
                            extractPageText(page)
                        } finally {
                            runCatching { page.destroy() }
                        }
                    }.getOrDefault("")
                    val clean = BookSanitizer.sanitize(text)
                    if (clean.length < 25) continue
                    val parts = chunkText(clean)
                    parts.forEach { part ->
                        specs.add(Spec(chapter = "পৃষ্ঠা $p", pageLabel = "পৃষ্ঠা $p", text = part))
                    }
                }
                return Parsed(title, author, "PDF", pageCount, specs)
            } finally {
                runCatching { doc.destroy() }
            }
        } finally {
            runCatching { tmp.delete() }
        }
    }

    /** Extracts Unicode text from a MuPDF page using StructuredText. */
    private fun extractPageText(page: Page): String {
        val st = page.toStructuredText("preserve-whitespace")
        try {
            val sb = StringBuilder()
            for (block in st.blocks) {
                for (line in block.lines) {
                    for (ch in line.chars) sb.appendCodePoint(ch.c)
                    sb.append('\n')
                }
                sb.append('\n')
            }
            return sb.toString()
        } finally {
            runCatching { st.destroy() }
        }
    }

    private fun parseEpub(bytes: ByteArray, baseName: String): Parsed? {
        val entries = LinkedHashMap<String, ByteArray>()
        runCatching {
            ZipInputStream(ByteArrayInputStream(bytes)).use { zis ->
                var e = zis.nextEntry
                while (e != null) {
                    if (!e.isDirectory) {
                        val out = ByteArrayOutputStream()
                        zis.copyTo(out)
                        entries[e.name] = out.toByteArray()
                    }
                    zis.closeEntry()
                    e = zis.nextEntry
                }
            }
        }
        if (entries.isEmpty()) return null
        val hasEpubMarker = entries.containsKey("mimetype") || entries.keys.any { it.endsWith(".opf") }
        if (!hasEpubMarker) return null

        val containerXml = entries["META-INF/container.xml"]?.let { String(it, Charsets.UTF_8) }
        val opfPath = containerXml?.let { Regex("full-path=\"([^\"]+)\"").find(it)?.groupValues?.get(1) }
            ?: entries.keys.firstOrNull { it.endsWith(".opf") }
        var title = baseName
        var author: String? = null
        val orderedDocs = ArrayList<ByteArray>()
        val opfBytes = opfPath?.let { entries[it] }
        if (opfBytes != null) {
            val opf = String(opfBytes, Charsets.UTF_8)
            Regex("<dc:title[^>]*>(.*?)</dc:title>", RegexOption.DOT_MATCHES_ALL).find(opf)?.groupValues?.get(1)
                ?.let { title = decodeEntities(it.replace(Regex("<[^>]+>"), "")).trim().ifBlank { baseName } }
            Regex("<dc:creator[^>]*>(.*?)</dc:creator>", RegexOption.DOT_MATCHES_ALL).find(opf)?.groupValues?.get(1)
                ?.let { author = decodeEntities(it.replace(Regex("<[^>]+>"), "")).trim().ifBlank { null } }
            val opfDir = opfPath!!.substringBeforeLast('/', "")
            val manifest = HashMap<String, String>()
            Regex("<item\\b[^>]*>").findAll(opf).forEach { m ->
                val tag = m.value
                val id = Regex("\\bid=\"([^\"]+)\"").find(tag)?.groupValues?.get(1)
                val href = Regex("\\bhref=\"([^\"]+)\"").find(tag)?.groupValues?.get(1)
                if (id != null && href != null) {
                    val path = if (opfDir.isBlank()) href else "$opfDir/$href"
                    manifest[id] = path.substringBefore('#')
                }
            }
            val spine = Regex("<spine[^>]*>(.*?)</spine>", RegexOption.DOT_MATCHES_ALL).find(opf)?.groupValues?.get(1)
            spine?.let { sp ->
                Regex("<itemref\\b[^>]*idref=\"([^\"]+)\"").findAll(sp).forEach { m ->
                    manifest[m.groupValues[1]]?.let { path ->
                        val norm = path.replace("%20", " ")
                        entries[norm]?.let { orderedDocs.add(it) } ?: entries[path]?.let { orderedDocs.add(it) }
                    }
                }
            }
        }
        if (orderedDocs.isEmpty()) {
            entries.entries
                .filter { it.key.endsWith(".xhtml", true) || it.key.endsWith(".html", true) || it.key.endsWith(".htm", true) }
                .sortedBy { it.key }
                .forEach { orderedDocs.add(it.value) }
        }
        if (orderedDocs.isEmpty()) return null

        val specs = ArrayList<Spec>()
        orderedDocs.forEachIndexed { idx, docBytes ->
            val html = String(docBytes, Charsets.UTF_8)
            val heading = Regex("<h[1-3][^>]*>(.*?)</h[1-3]>", RegexOption.DOT_MATCHES_ALL).find(html)?.groupValues?.get(1)
                ?.replace(Regex("<[^>]+>"), "")?.let { decodeEntities(it).trim() }?.takeIf { it.isNotBlank() }
                ?: Regex("<title[^>]*>(.*?)</title>", RegexOption.DOT_MATCHES_ALL).find(html)?.groupValues?.get(1)
                    ?.let { decodeEntities(it).trim() }?.takeIf { it.isNotBlank() }
                ?: "অধ্যায় ${idx + 1}"
            val text = BookSanitizer.sanitize(htmlToText(html))
            if (text.length < 25) return@forEachIndexed
            val parts = chunkText(text)
            parts.forEachIndexed { partIndex, part ->
                specs.add(
                    Spec(
                        chapter = heading,
                        pageLabel = if (parts.size > 1) "$heading • অংশ ${partIndex + 1}" else heading,
                        text = part
                    )
                )
            }
        }
        return Parsed(title, author, "EPUB", orderedDocs.size, specs)
    }

    private fun parseTxt(raw: String, baseName: String, format: String): Parsed {
        var text = raw
        var title = baseName
        val firstLine = text.lineSequence().firstOrNull { it.isNotBlank() }?.trim()
        if (firstLine != null && firstLine.startsWith("# ") && firstLine.length in 2..120) {
            title = firstLine.removePrefix("# ").trim()
            text = text.replaceFirst(firstLine, "")
        }
        val clean = BookSanitizer.sanitize(text)
        val parts = chunkText(clean)
        val specs = parts.mapIndexed { i, part ->
            Spec(chapter = "অংশ ${i + 1}", pageLabel = "অংশ ${i + 1} (অক্ষর ${i * MAX_CHUNK + 1}–)", text = part)
        }
        return Parsed(title, null, format, parts.size, specs)
    }

    private fun parseJson(raw: String, baseName: String): Parsed? {
        val trimmed = raw.trim()
        return runCatching {
            val specs = ArrayList<Spec>()
            var title = baseName
            var author: String? = null
            var pageCount = 0

            fun addItem(item: JSONObject, index: Int) {
                val text = item.optString("text").ifBlank { item.optString("content").ifBlank { item.optString("body") } }
                if (text.isBlank()) return
                val page = item.optString("page").ifBlank { item.optString("pageLabel") }.ifBlank { "${index + 1}" }
                val chapter = item.optString("title").ifBlank { item.optString("chapter") }.ifBlank { "অংশ ${index + 1}" }
                val clean = BookSanitizer.sanitize(text)
                if (clean.length < 20) return
                chunkText(clean).forEach { part ->
                    specs.add(Spec(chapter = chapter, pageLabel = "পৃষ্ঠা $page", text = part))
                }
            }

            if (trimmed.startsWith("[")) {
                val arr = JSONArray(trimmed)
                for (i in 0 until arr.length()) {
                    val o = arr.optJSONObject(i)
                    if (o != null) addItem(o, i) else {
                        val t = arr.optString(i)
                        if (t.length > 20) {
                            chunkText(BookSanitizer.sanitize(t)).forEachIndexed { k, part ->
                                specs.add(Spec("অংশ ${i + 1}", "পৃষ্ঠা ${i + 1}", part))
                            }
                        }
                    }
                }
            } else {
                val obj = JSONObject(trimmed)
                title = obj.optString("title").ifBlank { baseName }
                author = obj.optString("author").ifBlank { null }
                val pagesKey = listOf("pages", "chunks", "chapters", "sections", "items", "paragraphs")
                    .firstOrNull { obj.has(it) && obj.optJSONArray(it) != null }
                val arr = pagesKey?.let { obj.optJSONArray(it) }
                if (arr != null) {
                    pageCount = arr.length()
                    for (i in 0 until arr.length()) {
                        val o = arr.optJSONObject(i)
                        if (o != null) addItem(o, i) else {
                            val t = arr.optString(i)
                            if (t.length > 20) chunkText(BookSanitizer.sanitize(t)).forEach { part ->
                                specs.add(Spec("অংশ ${i + 1}", "পৃষ্ঠা ${i + 1}", part))
                            }
                        }
                    }
                } else {
                    val text = obj.optString("text").ifBlank { obj.optString("content") }
                    if (text.length > 20) chunkText(BookSanitizer.sanitize(text)).forEachIndexed { i, part ->
                        specs.add(Spec("অংশ ${i + 1}", "পৃষ্ঠা ${i + 1}", part))
                    }
                }
            }
            if (specs.isEmpty()) null
            else Parsed(title, author, "JSON", pageCount.coerceAtLeast(specs.size), specs)
        }.getOrNull()
    }

    // ---------- text helpers ----------

    private fun decodeText(bytes: ByteArray): String {
        val utf8 = String(bytes, Charsets.UTF_8)
        val bad = utf8.count { it == '\uFFFD' }
        return if (bad > utf8.length / 200) String(bytes, Charsets.ISO_8859_1) else utf8
    }

    private fun htmlToText(html: String): String {
        var s = html
        s = s.replace(Regex("(?is)<(script|style|head)[^>]*>.*?</\\1>"), " ")
        s = s.replace(Regex("(?i)<(br|/p|/div|/h[1-6]|/li|/tr|/section|/article)[^>]*>"), "\n")
        s = s.replace(Regex("(?s)<[^>]+>"), " ")
        s = decodeEntities(s)
        return s
    }

    private fun decodeEntities(s: String): String {
        var out = s
            .replace("&nbsp;", " ")
            .replace("&amp;", "&")
            .replace("&lt;", "<")
            .replace("&gt;", ">")
            .replace("&quot;", "\"")
            .replace("&apos;", "'")
            .replace("&#39;", "'")
            .replace("&mdash;", "—")
            .replace("&ndash;", "–")
            .replace("&hellip;", "…")
        out = Regex("&#x([0-9a-fA-F]+);").replace(out) { m ->
            val code = m.groupValues[1].toIntOrNull(16)
            if (code != null && code in 1..0x10FFFF) String(Character.toChars(code)) else m.value
        }
        out = Regex("&#(\\d{1,7});").replace(out) { m ->
            val code = m.groupValues[1].toIntOrNull()
            if (code != null && code in 1..0x10FFFF) String(Character.toChars(code)) else m.value
        }
        return out
    }

    /** Splits cleaned text into paragraph chunks of about [maxChars] characters. */
    fun chunkText(text: String, maxChars: Int = MAX_CHUNK): List<String> {
        if (text.isBlank()) return emptyList()
        val paragraphs = text.split(Regex("\\n\\s*\\n")).map { it.trim() }.filter { it.isNotEmpty() }
        val units = ArrayList<String>()
        for (p in paragraphs) {
            if (p.length <= maxChars) {
                units.add(p)
            } else {
                val sentences = p.split(Regex("(?<=[।.!?;])\\s+")).filter { it.isNotBlank() }
                val sb = StringBuilder()
                for (sent in sentences) {
                    if (sb.length + sent.length + 1 > maxChars && sb.isNotEmpty()) {
                        units.add(sb.toString().trim())
                        sb.setLength(0)
                    }
                    if (sent.length > maxChars) {
                        var rest = sent
                        while (rest.length > maxChars) {
                            var cut = rest.lastIndexOf(' ', maxChars).let { if (it > maxChars / 3) it else maxChars }
                            units.add(rest.substring(0, cut).trim())
                            rest = rest.substring(cut).trim()
                        }
                        if (rest.isNotEmpty()) sb.append(rest).append(' ')
                    } else {
                        sb.append(sent).append(' ')
                    }
                }
                if (sb.isNotBlank()) units.add(sb.toString().trim())
            }
        }
        val chunks = ArrayList<String>()
        val sb = StringBuilder()
        for (u in units) {
            if (sb.length + u.length + 2 > maxChars && sb.isNotEmpty()) {
                chunks.add(sb.toString().trim())
                sb.setLength(0)
            }
            if (sb.isNotEmpty()) sb.append("\n\n")
            sb.append(u)
        }
        if (sb.isNotBlank()) chunks.add(sb.toString().trim())
        return chunks
    }
}
