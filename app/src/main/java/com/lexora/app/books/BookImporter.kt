package com.lexora.app.books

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
import java.io.File
import java.util.zip.ZipFile

/**
 * Imports PDF, EPUB, TXT, JSON and scanned book images from the phone storage (SAF),
 * cleans the text with [BookSanitizer], splits it into page/paragraph chunks and
 * writes them to [BookStore]. 100% offline.
 */
object BookImporter {

    private const val MAX_CHUNK = 1100
    private const val MAX_TEXT_FILE_BYTES = 24L * 1024L * 1024L

    private data class Spec(val chapter: String, val pageLabel: String, val text: String)

    private data class Parsed(
        val title: String,
        val author: String?,
        val format: String,
        val pageCount: Int,
        val specs: List<Spec>
    )

    suspend fun import(context: Context, uri: Uri): BookImportResult = withContext(Dispatchers.IO) {
        val appCtx = context.applicationContext
        val tmp = File.createTempFile("lexora_book_", ".bin", appCtx.cacheDir)
        try {
            val displayName = queryDisplayName(appCtx, uri) ?: "book"
            val copied = appCtx.contentResolver.openInputStream(uri)?.use { input ->
                tmp.outputStream().use { out -> input.copyTo(out, 64 * 1024) }
            } ?: return@withContext BookImportResult(null, "The file could not be opened")
            if (copied <= 0L || tmp.length() == 0L) {
                return@withContext BookImportResult(null, "The file is empty")
            }

            val baseName = displayName.substringBeforeLast('.', displayName).ifBlank { "Untitled" }
            val lowerName = displayName.lowercase()
            val mime = runCatching { appCtx.contentResolver.getType(uri).orEmpty() }.getOrDefault("")
            val headerBytes = ByteArray(minOf(2048L, tmp.length()).toInt())
            tmp.inputStream().use { it.read(headerBytes) }
            val isZip = headerBytes.size > 4 && headerBytes[0] == 'P'.code.toByte() && headerBytes[1] == 'K'.code.toByte()
            val isImage = mime.startsWith("image/") ||
                lowerName.endsWith(".jpg") || lowerName.endsWith(".jpeg") ||
                lowerName.endsWith(".png") || lowerName.endsWith(".webp")
            val head = String(headerBytes, Charsets.ISO_8859_1).trimStart()

            val parsed: Parsed = when {
                lowerName.endsWith(".pdf") || head.startsWith("%PDF") -> parsePdf(appCtx, tmp, baseName)
                isImage -> parseImage(appCtx, tmp, baseName)
                lowerName.endsWith(".epub") || isZip -> {
                    parseEpubFile(tmp, baseName) ?: run {
                        if (lowerName.endsWith(".epub")) throw IllegalStateException("This EPUB could not be read")
                        parseTxt(readTextStreaming(tmp), baseName, "TXT")
                    }
                }
                lowerName.endsWith(".json") || head.startsWith("{") || head.startsWith("[") -> {
                    val raw = readTextStreaming(tmp)
                    parseJson(raw, baseName) ?: parseTxt(raw, baseName, "JSON")
                }
                else -> parseTxt(readTextStreaming(tmp), baseName, "TXT")
            }

            if (parsed.specs.isEmpty()) {
                return@withContext BookImportResult(null, "No readable text was found in this file")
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
        } catch (e: Exception) {
            BookImportResult(null, "Import failed: ${e.message ?: "unknown error"}")
        } finally {
            runCatching { tmp.delete() }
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

    private fun parsePdf(context: Context, pdfFile: File, baseName: String): Parsed {
        val doc = Document.openDocument(pdfFile.absolutePath, "application/pdf")
        var pdfRenderer: android.graphics.pdf.PdfRenderer? = null
        var pfd: android.os.ParcelFileDescriptor? = null
        try {
            val title = runCatching { doc.getMetaData(Document.META_INFO_TITLE) }.getOrNull()
                ?.trim()?.takeIf { it.isNotBlank() } ?: baseName
            val author = runCatching { doc.getMetaData(Document.META_INFO_AUTHOR) }.getOrNull()
                ?.trim()?.takeIf { it.isNotBlank() }
            val pageCount = doc.countPages()
            val specs = ArrayList<Spec>()
            for (p in 1..pageCount) {
                var text = runCatching {
                    val page = doc.loadPage(p - 1)
                    try {
                        extractPageText(page)
                    } finally {
                        runCatching { page.destroy() }
                    }
                }.getOrDefault("")
                var clean = BookSanitizer.sanitize(text)
                // Scanned PDF fallback: render page & run offline Tesseract OCR when text layer is empty
                if (clean.length < 25) {
                    val ocrText = runCatching {
                        if (pdfRenderer == null) {
                            pfd = android.os.ParcelFileDescriptor.open(pdfFile, android.os.ParcelFileDescriptor.MODE_READ_ONLY)
                            pdfRenderer = android.graphics.pdf.PdfRenderer(pfd!!)
                        }
                        val r = pdfRenderer!!
                        if (p - 1 < r.pageCount) {
                            val rPage = r.openPage(p - 1)
                            val w = (rPage.width * 2).coerceIn(1, 2200)
                            val h = (rPage.height * 2).coerceIn(1, 2200)
                            val bmp = android.graphics.Bitmap.createBitmap(w, h, android.graphics.Bitmap.Config.ARGB_8888)
                            try {
                                bmp.eraseColor(android.graphics.Color.WHITE)
                                rPage.render(bmp, null, null, android.graphics.pdf.PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
                                rPage.close()
                                val safe = com.lexora.app.calendar.CalendarOcrUtils.downscale(
                                    bmp, com.lexora.app.calendar.CalendarOcrUtils.MAX_OCR_DIM
                                )
                                try {
                                    com.lexora.app.calendar.TripleCalendarEngine.runTesseractBanglaArabicOcr(context, safe)
                                } finally {
                                    if (safe !== bmp) runCatching { safe.recycle() }
                                }
                            } finally {
                                runCatching { bmp.recycle() }
                            }
                        } else ""
                    }.getOrDefault("")
                    if (ocrText.isNotBlank()) {
                        clean = BookSanitizer.sanitize(ocrText)
                    }
                }
                if (clean.length < 25) continue
                val parts = chunkText(clean)
                parts.forEach { part ->
                    specs.add(Spec(chapter = "পৃষ্ঠা $p", pageLabel = "পৃষ্ঠা $p", text = part))
                }
            }
            return Parsed(title, author, "PDF", pageCount, specs)
        } finally {
            runCatching { pdfRenderer?.close() }
            runCatching { pfd?.close() }
            runCatching { doc.destroy() }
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

    private fun parseImage(context: Context, imageFile: File, baseName: String): Parsed {
        val opts = android.graphics.BitmapFactory.Options().apply { inJustDecodeBounds = true }
        android.graphics.BitmapFactory.decodeFile(imageFile.absolutePath, opts)
        val maxDim = com.lexora.app.calendar.CalendarOcrUtils.MAX_OCR_DIM
        var sample = 1
        while (opts.outWidth / sample > maxDim * 2 || opts.outHeight / sample > maxDim * 2) {
            sample *= 2
        }
        val loadOpts = android.graphics.BitmapFactory.Options().apply { inSampleSize = sample }
        val bmp = android.graphics.BitmapFactory.decodeFile(imageFile.absolutePath, loadOpts)
            ?: return Parsed(baseName, null, "IMAGE", 1, emptyList())
        val safe = com.lexora.app.calendar.CalendarOcrUtils.downscale(bmp, maxDim)
        val text = try {
            com.lexora.app.calendar.TripleCalendarEngine.runTesseractBanglaArabicOcr(context, safe)
        } finally {
            if (safe !== bmp) runCatching { safe.recycle() }
            runCatching { bmp.recycle() }
        }
        val clean = BookSanitizer.sanitize(text)
        if (clean.length < 15) return Parsed(baseName, null, "IMAGE", 1, emptyList())
        val specs = chunkText(clean).mapIndexed { i, part ->
            Spec(chapter = "পৃষ্ঠা 1", pageLabel = if (i == 0) "পৃষ্ঠা 1" else "পৃষ্ঠা 1 • অংশ ${i + 1}", text = part)
        }
        return Parsed(baseName, null, "IMAGE", 1, specs)
    }

    private fun parseEpubFile(file: File, baseName: String): Parsed? {
        val zip = runCatching { ZipFile(file) }.getOrNull() ?: return null
        zip.use { zf ->
            val entryNames = ArrayList<String>()
            val enumeration = zf.entries()
            while (enumeration.hasMoreElements()) {
                val entry = enumeration.nextElement()
                if (!entry.isDirectory) entryNames.add(entry.name)
            }
            if (entryNames.isEmpty()) return null
            val entrySet = entryNames.toHashSet()
            val hasEpubMarker = entrySet.contains("mimetype") || entryNames.any { it.endsWith(".opf") }
            if (!hasEpubMarker) return null

            fun readEntryText(path: String): String? {
                val entry = zf.getEntry(path)
                    ?: zf.getEntry(path.replace("%20", " "))
                    ?: return null
                return runCatching {
                    zf.getInputStream(entry).bufferedReader(Charsets.UTF_8).use { it.readText() }
                }.getOrNull()
            }

            val containerXml = readEntryText("META-INF/container.xml")
            val opfPath = containerXml?.let { Regex("full-path=\"([^\"]+)\"").find(it)?.groupValues?.get(1) }
                ?: entryNames.firstOrNull { it.endsWith(".opf") }
            var title = baseName
            var author: String? = null
            val orderedPaths = ArrayList<String>()
            val opf = opfPath?.let { readEntryText(it) }
            if (opf != null && opfPath != null) {
                Regex("<dc:title[^>]*>(.*?)</dc:title>", RegexOption.DOT_MATCHES_ALL).find(opf)?.groupValues?.get(1)
                    ?.let { title = decodeEntities(it.replace(Regex("<[^>]+>"), "")).trim().ifBlank { baseName } }
                Regex("<dc:creator[^>]*>(.*?)</dc:creator>", RegexOption.DOT_MATCHES_ALL).find(opf)?.groupValues?.get(1)
                    ?.let { author = decodeEntities(it.replace(Regex("<[^>]+>"), "")).trim().ifBlank { null } }
                val opfDir = opfPath.substringBeforeLast('/', "")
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
                            when {
                                norm in entrySet -> orderedPaths.add(norm)
                                path in entrySet -> orderedPaths.add(path)
                            }
                        }
                    }
                }
            }
            if (orderedPaths.isEmpty()) {
                entryNames
                    .filter { it.endsWith(".xhtml", true) || it.endsWith(".html", true) || it.endsWith(".htm", true) }
                    .sorted()
                    .forEach { orderedPaths.add(it) }
            }
            if (orderedPaths.isEmpty()) return null

            val specs = ArrayList<Spec>()
            orderedPaths.forEachIndexed { idx, path ->
                val html = readEntryText(path) ?: return@forEachIndexed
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
            return Parsed(title, author, "EPUB", orderedPaths.size, specs)
        }
    }

    private fun readTextStreaming(file: File): String {
        val maxRead = minOf(file.length(), MAX_TEXT_FILE_BYTES)
        val sb = StringBuilder(maxRead.coerceAtMost(256_000L).toInt())
        val buf = CharArray(16 * 1024)
        var totalChars = 0L
        file.bufferedReader(Charsets.UTF_8).use { reader ->
            while (totalChars < MAX_TEXT_FILE_BYTES) {
                val n = reader.read(buf)
                if (n <= 0) break
                sb.append(buf, 0, n)
                totalChars += n
            }
        }
        val text = sb.toString()
        val bad = text.count { it == '\uFFFD' }
        return if (text.isNotEmpty() && bad > text.length / 200) {
            file.bufferedReader(Charsets.ISO_8859_1).use { r ->
                val out = StringBuilder(maxRead.coerceAtMost(256_000L).toInt())
                var count = 0L
                while (count < MAX_TEXT_FILE_BYTES) {
                    val n = r.read(buf)
                    if (n <= 0) break
                    out.append(buf, 0, n)
                    count += n
                }
                out.toString()
            }
        } else text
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

    private val htmlScriptStyleRegex = Regex("(?is)<(script|style|head)[^>]*>.*?</\\1>")
    private val htmlBlockTagRegex = Regex("(?i)<(br|/p|/div|/h[1-6]|/li|/tr|/section|/article)[^>]*>")
    private val htmlAnyTagRegex = Regex("(?s)<[^>]+>")
    private val hexEntityRegex = Regex("&#x([0-9a-fA-F]+);")
    private val decEntityRegex = Regex("&#(\\d{1,7});")
    private val paragraphSplitRegex = Regex("\\n\\s*\\n")
    private val sentenceSplitRegex = Regex("(?<=[।.!?;])\\s+")

    private fun htmlToText(html: String): String {
        var s = html
        s = s.replace(htmlScriptStyleRegex, " ")
        s = s.replace(htmlBlockTagRegex, "\n")
        s = s.replace(htmlAnyTagRegex, " ")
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
        out = hexEntityRegex.replace(out) { m ->
            val code = m.groupValues[1].toIntOrNull(16)
            if (code != null && code in 1..0x10FFFF) String(Character.toChars(code)) else m.value
        }
        out = decEntityRegex.replace(out) { m ->
            val code = m.groupValues[1].toIntOrNull()
            if (code != null && code in 1..0x10FFFF) String(Character.toChars(code)) else m.value
        }
        return out
    }

    /** Splits cleaned text into paragraph chunks of about [maxChars] characters. */
    fun chunkText(text: String, maxChars: Int = MAX_CHUNK): List<String> {
        if (text.isBlank()) return emptyList()
        val paragraphs = text.split(paragraphSplitRegex).map { it.trim() }.filter { it.isNotEmpty() }
        val units = ArrayList<String>()
        for (p in paragraphs) {
            if (p.length <= maxChars) {
                units.add(p)
            } else {
                val sentences = p.split(sentenceSplitRegex).filter { it.isNotBlank() }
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
