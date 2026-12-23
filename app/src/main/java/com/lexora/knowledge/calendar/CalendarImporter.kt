package com.lexora.knowledge.calendar

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import com.artifex.mupdf.fitz.ColorSpace
import com.artifex.mupdf.fitz.Document
import com.artifex.mupdf.fitz.Matrix
import com.googlecode.tesseract.android.ResultIterator
import com.googlecode.tesseract.android.TessBaseAPI
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File

/**
 * 100% offline calendar ingest pipeline:
 *   image / PDF -> MuPDF (PDF pages, high resolution) -> OpenCV deskew ->
 *   OpenCV HSV red-ink mask + grid cell boxes -> Tesseract (ben+ara+eng) ->
 *   spatial grid parser -> self-healing -> SQLite store.
 *
 * OCR language data is bundled in the APK (assets/tessdata) and copied once to
 * app storage, so no internet is ever needed.
 */
object CalendarImporter {

    private const val MAX_DIM = 2000
    private const val MIN_DIM = 1400
    private const val MAX_PDF_PAGES = 12

    suspend fun importImage(
        context: Context,
        uri: Uri,
        hijriOffsetDays: Int
    ): CalendarImportReport = withContext(Dispatchers.IO) {
        runCatching {
            if (!CalendarImageOps.ensureLoaded()) {
                return@runCatching CalendarImportReport(1, 0, 0, 0, null, null, null, emptyList(), "OpenCV could not be loaded")
            }
            val appCtx = context.applicationContext
            val decoded = decodeBitmap(appCtx, uri)
                ?: return@runCatching CalendarImportReport(1, 0, 0, 0, null, null, null, emptyList(), "The image could not be opened")
            val normalized = normalizeSize(decoded)
            val report = processPage(appCtx, normalized, hijriOffsetDays)
            if (normalized !== decoded) runCatching { decoded.recycle() }
            report
        }.getOrElse { e ->
            CalendarImportReport(1, 0, 0, 0, null, null, null, emptyList(), "Import failed: ${e.message ?: "unknown error"}")
        }
    }

    suspend fun importPdf(
        context: Context,
        uri: Uri,
        hijriOffsetDays: Int
    ): CalendarImportReport = withContext(Dispatchers.IO) {
        var tmp: File? = null
        runCatching {
            if (!CalendarImageOps.ensureLoaded()) {
                return@runCatching CalendarImportReport(0, 0, 0, 0, null, null, null, emptyList(), "OpenCV could not be loaded")
            }
            val appCtx = context.applicationContext
            tmp = File(appCtx.cacheDir, "lexora_cal_${System.currentTimeMillis()}.pdf")
            appCtx.contentResolver.openInputStream(uri)?.use { input ->
                tmp!!.outputStream().use { out -> input.copyTo(out) }
            } ?: return@runCatching CalendarImportReport(0, 0, 0, 0, null, null, null, emptyList(), "The PDF could not be opened")

            var pages = 0
            var parsedTotal = 0
            var filledTotal = 0
            var holidayTotal = 0
            var enLabel: String? = null
            var bnLabel: String? = null
            var hiLabel: String? = null
            val warnings = ArrayList<String>()
            val firstError = arrayOfNulls<String>(1)

            // MuPDF renders each PDF page to a high-resolution bitmap (100% offline).
            val doc = Document.openDocument(tmp!!.absolutePath, "application/pdf")
            try {
                val count = minOf(doc.countPages(), MAX_PDF_PAGES)
                for (i in 0 until count) {
                    val page = doc.loadPage(i)
                    try {
                        val bounds = page.bounds
                        val scale = (1800f / (bounds.x1 - bounds.x0).coerceAtLeast(1f)).coerceIn(1.5f, 4f)
                        val pix = page.toPixmap(Matrix(scale), ColorSpace.DeviceRGB, false, true)
                        val bmp = try {
                            Bitmap.createBitmap(pix.pixels, pix.width, pix.height, Bitmap.Config.ARGB_8888)
                        } finally {
                            runCatching { pix.destroy() }
                        }
                        val report = processPage(appCtx, bmp, hijriOffsetDays)
                        runCatching { bmp.recycle() }
                        pages++
                        if (report.error != null) {
                            if (firstError[0] == null) firstError[0] = report.error
                        } else if (report.parsedDays > 0) {
                            parsedTotal += report.parsedDays
                            filledTotal += report.filledDays
                            holidayTotal += report.holidayCount
                            if (enLabel == null) {
                                enLabel = report.englishMonthLabel
                                bnLabel = report.banglaMonthLabel
                                hiLabel = report.hijriMonthLabel
                            }
                            warnings.addAll(report.warnings)
                        }
                    } finally {
                        runCatching { page.destroy() }
                    }
                }
            } finally {
                runCatching { doc.destroy() }
            }

            if (parsedTotal == 0) {
                CalendarImportReport(
                    pages = pages,
                    parsedDays = 0,
                    filledDays = 0,
                    holidayCount = 0,
                    englishMonthLabel = null,
                    banglaMonthLabel = null,
                    hijriMonthLabel = null,
                    warnings = warnings.distinct(),
                    error = firstError[0] ?: "No calendar grid was found in this PDF"
                )
            } else {
                CalendarImportReport(
                    pages = pages,
                    parsedDays = parsedTotal,
                    filledDays = filledTotal,
                    holidayCount = holidayTotal,
                    englishMonthLabel = enLabel,
                    banglaMonthLabel = bnLabel,
                    hijriMonthLabel = hiLabel,
                    warnings = warnings.distinct()
                )
            }
        }.getOrElse { e ->
            CalendarImportReport(0, 0, 0, 0, null, null, null, emptyList(), "PDF import failed: ${e.message ?: "unknown error"}")
        }.also {
            runCatching { tmp?.delete() }
        }
    }

    private fun processPage(context: Context, source: Bitmap, hijriOffsetDays: Int): CalendarImportReport {
        val upright = runCatching { CalendarImageOps.deskew(source) }.getOrElse { e ->
            return CalendarImportReport(1, 0, 0, 0, null, null, null, emptyList(), "OpenCV deskew failed: ${e.message ?: "unknown error"}")
        }
        val redMask = CalendarImageOps.redMask(upright)
        val gridCells = CalendarImageOps.detectGridCells(upright)
        val prepared = CalendarImageOps.prepareForOcr(upright)
        val tokens = runCatching { runTesseract(context, prepared, redMask, gridCells) }.getOrElse { e ->
            if (prepared !== upright) runCatching { prepared.recycle() }
            if (upright !== source) runCatching { upright.recycle() }
            return CalendarImportReport(1, 0, 0, 0, null, null, null, emptyList(), "OCR failed: ${e.message ?: "Tesseract could not start"}")
        }
        val pageWidth = prepared.width.toFloat()
        val pageHeight = prepared.height.toFloat()
        if (prepared !== upright) runCatching { prepared.recycle() }
        if (upright !== source) runCatching { upright.recycle() }

        if (tokens.isEmpty()) {
            return CalendarImportReport(1, 0, 0, 0, null, null, null, emptyList(), "No readable text was found on this page")
        }

        val result = CalendarGridParser.parse(
            tokens = tokens,
            imageWidth = pageWidth,
            imageHeight = pageHeight,
            hijriOffsetDays = hijriOffsetDays
        )
        val parsed = result.days.count { it.source == "ocr" }
        val filled = result.days.count { it.source == "auto" }
        val holidays = result.days.count { it.isHoliday }
        val enLabel = result.englishMonthLabel
        val bnLabel = result.banglaMonthsFound.firstOrNull()?.let { TripleDateEngine.banglaMonthsBn[it] }
        val hiLabel = result.hijriMonthsFound.firstOrNull()?.let { TripleDateEngine.hijriMonthsBn[it] }
        val gridNote = if (gridCells.isEmpty()) {
            "OpenCV found no clear grid lines; cells were grouped from OCR boxes."
        } else {
            "OpenCV grid: ${gridCells.size} date cells detected."
        }

        if (result.year == null || result.month == null || result.days.isEmpty()) {
            return CalendarImportReport(
                1, parsed, filled, holidays, enLabel, bnLabel, hiLabel,
                result.warnings + gridNote, "No calendar month could be recognised on this page"
            )
        }
        CalendarStore.get(context).replaceMonth(result.year, result.month, result.days)
        return CalendarImportReport(
            pages = 1,
            parsedDays = parsed,
            filledDays = filled,
            holidayCount = holidays,
            englishMonthLabel = enLabel,
            banglaMonthLabel = bnLabel,
            hijriMonthLabel = hiLabel,
            warnings = (result.warnings + gridNote).distinct(),
            error = if (parsed < 8) "Only $parsed day cells were recognised. Use a sharper, straight photo." else null
        )
    }

    // ---------- image helpers ----------

    private fun decodeBitmap(context: Context, uri: Uri): Bitmap? {
        val resolver = context.contentResolver
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        runCatching {
            resolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, bounds) }
        }
        val w = bounds.outWidth
        val h = bounds.outHeight
        if (w <= 0 || h <= 0) return null
        var sample = 1
        while (maxOf(w, h) / sample > MAX_DIM * 2) sample *= 2
        val opts = BitmapFactory.Options().apply {
            inSampleSize = sample
            inPreferredConfig = Bitmap.Config.ARGB_8888
        }
        val decoded = runCatching {
            resolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, opts) }
        }.getOrNull() ?: return null
        return decoded
    }

    private fun normalizeSize(src: Bitmap): Bitmap {
        val w = src.width
        val h = src.height
        if (w <= 0 || h <= 0) return src
        val maxDim = maxOf(w, h)
        val target = when {
            maxDim > MAX_DIM -> MAX_DIM.toFloat()
            maxDim < MIN_DIM -> MIN_DIM.toFloat()
            else -> return src
        }
        val scale = target / maxDim
        val nw = (w * scale).toInt().coerceAtLeast(1)
        val nh = (h * scale).toInt().coerceAtLeast(1)
        return runCatching { Bitmap.createScaledBitmap(src, nw, nh, true) }.getOrDefault(src)
    }

    // ---------- OCR ----------

    private fun tessRootDir(context: Context): File {
        val root = File(context.filesDir, "tesseract")
        val tessDir = File(root, "tessdata").apply { mkdirs() }
        val wanted = listOf("eng.traineddata", "ben.traineddata", "ara.traineddata")
        for (name in wanted) {
            val target = File(tessDir, name)
            val assetPath = "tessdata/$name"
            val assetSize = runCatching {
                context.assets.openFd(assetPath).use { it.length }
            }.getOrNull()
            if (target.exists() && target.length() > 100_000L && (assetSize == null || target.length() == assetSize)) continue
            runCatching {
                context.assets.open(assetPath).use { input ->
                    target.outputStream().use { out -> input.copyTo(out) }
                }
            }
        }
        return root
    }

    private fun runTesseract(
        context: Context,
        bitmap: Bitmap,
        redMask: RedMask,
        gridCells: List<org.opencv.core.Rect>
    ): List<OcrToken> {
        val root = tessRootDir(context)
        val tess = TessBaseAPI()
        try {
            if (!tess.init(root.absolutePath, "ben+ara+eng")) {
                throw IllegalStateException("Tesseract language data is missing")
            }
            tess.setPageSegMode(TessBaseAPI.PageSegMode.PSM_AUTO)
            tess.setImage(bitmap)
            runCatching { tess.utF8Text }
            val tokens = ArrayList<OcrToken>()
            val iterator: ResultIterator? = runCatching { tess.resultIterator }.getOrNull()
            if (iterator != null) {
                try {
                    iterator.begin()
                    do {
                        val level = TessBaseAPI.PageIteratorLevel.RIL_WORD
                        val word = runCatching { iterator.getUTF8Text(level) }.getOrNull().orEmpty().trim()
                        if (word.isNotEmpty()) {
                            val box = runCatching { iterator.getBoundingBox(level) }.getOrNull()
                            val conf = runCatching { iterator.confidence(level) }.getOrDefault(80f)
                            if (box != null && box.size >= 4 && box[2] > box[0] && box[3] > box[1]) {
                                val cx = (box[0] + box[2]) / 2f
                                val cy = (box[1] + box[3]) / 2f
                                val isRed = redMask.isRed(cx, cy) ||
                                    CalendarImageOps.isCellRed(gridCells, redMask, cx, cy)
                                tokens.add(
                                    OcrToken(
                                        text = word,
                                        left = box[0].toFloat(),
                                        top = box[1].toFloat(),
                                        right = box[2].toFloat(),
                                        bottom = box[3].toFloat(),
                                        isRed = isRed,
                                        confidence = conf
                                    )
                                )
                            }
                        }
                    } while (runCatching { iterator.next(TessBaseAPI.PageIteratorLevel.RIL_WORD) }.getOrDefault(false))
                } finally {
                    runCatching { iterator.delete() }
                }
            }
            return tokens
        } finally {
            runCatching { tess.recycle() }
        }
    }
}
