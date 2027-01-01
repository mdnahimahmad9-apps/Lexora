package com.lexora.app.calendar

import android.content.ContentResolver
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.ColorMatrix
import android.graphics.ColorMatrixColorFilter
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Rect
import android.media.ExifInterface
import android.net.Uri
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.text.Text
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.latin.TextRecognizerOptions
import android.graphics.pdf.PdfRenderer
import android.os.ParcelFileDescriptor
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlin.coroutines.resume
import kotlin.math.abs

/**
 * Shared, memory-safe image + OCR helpers for calendar import screens.
 * All decoding is sampled/downscaled so large phone photos never crash the app.
 */
object CalendarOcrUtils {

    const val MAX_OCR_DIM = 1600

    fun decodeSampled(context: Context, uri: Uri, maxDim: Int = MAX_OCR_DIM): Bitmap? {
        val resolver = context.applicationContext.contentResolver
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        runCatching {
            resolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, bounds) }
        }
        val w = bounds.outWidth.coerceAtLeast(0)
        val h = bounds.outHeight.coerceAtLeast(0)
        var sample = 1
        while (w > 0 && h > 0 && maxOf(w, h) / sample > maxDim * 2) {
            sample *= 2
        }
        val opts = BitmapFactory.Options().apply {
            inSampleSize = sample.coerceAtLeast(1)
            inPreferredConfig = Bitmap.Config.ARGB_8888
        }
        val decoded = runCatching {
            resolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, opts) }
        }.getOrNull() ?: return null
        // Phone camera photos are often stored rotated. OCR fails on rotated text,
        // so rotate the bitmap back to upright before reading.
        val upright = runCatching { fixOrientation(resolver, uri, decoded) }.getOrDefault(decoded)
        return downscale(upright, maxDim)
    }

    private fun fixOrientation(resolver: ContentResolver, uri: Uri, bmp: Bitmap): Bitmap {
        val orientation = runCatching {
            resolver.openInputStream(uri)?.use { input ->
                ExifInterface(input).getAttributeInt(
                    ExifInterface.TAG_ORIENTATION,
                    ExifInterface.ORIENTATION_NORMAL
                )
            } ?: ExifInterface.ORIENTATION_NORMAL
        }.getOrDefault(ExifInterface.ORIENTATION_NORMAL)
        val degrees = when (orientation) {
            ExifInterface.ORIENTATION_ROTATE_90 -> 90f
            ExifInterface.ORIENTATION_ROTATE_180 -> 180f
            ExifInterface.ORIENTATION_ROTATE_270 -> 270f
            else -> 0f
        }
        if (degrees == 0f) return bmp
        val matrix = Matrix().apply { postRotate(degrees) }
        val out = Bitmap.createBitmap(bmp, 0, 0, bmp.width, bmp.height, matrix, true)
        if (out !== bmp) runCatching { bmp.recycle() }
        return out
    }

    fun downscale(source: Bitmap, maxDim: Int = MAX_OCR_DIM): Bitmap {
        val w = source.width
        val h = source.height
        if (w <= 0 || h <= 0) return source
        if (maxOf(w, h) <= maxDim) return source
        val scale = maxDim.toFloat() / maxOf(w, h)
        val nw = (w * scale).toInt().coerceAtLeast(1)
        val nh = (h * scale).toInt().coerceAtLeast(1)
        return runCatching { Bitmap.createScaledBitmap(source, nw, nh, true) }.getOrDefault(source)
    }

    /**
     * Prepares a bitmap for Bangla/Arabic Tesseract OCR: enlarges small text,
     * converts to grayscale and raises contrast so thin numerals are readable.
     */
    fun prepareForScriptOcr(source: Bitmap): Bitmap {
        val w = source.width
        val h = source.height
        if (w <= 0 || h <= 0) return source
        val maxDim = maxOf(w, h)
        val scaled = when {
            maxDim > 1800 -> {
                val s = 1800f / maxDim
                runCatching { Bitmap.createScaledBitmap(source, (w * s).toInt().coerceAtLeast(1), (h * s).toInt().coerceAtLeast(1), true) }.getOrDefault(source)
            }
            maxDim < 1200 -> {
                val s = (1200f / maxDim).coerceAtMost(3f)
                runCatching { Bitmap.createScaledBitmap(source, (w * s).toInt().coerceAtLeast(1), (h * s).toInt().coerceAtLeast(1), true) }.getOrDefault(source)
            }
            else -> source
        }
        val gray = ColorMatrix().apply {
            setSaturation(0f)
            postConcat(
                ColorMatrix(
                    floatArrayOf(
                        1.35f, 0f, 0f, 0f, -38f,
                        0f, 1.35f, 0f, 0f, -38f,
                        0f, 0f, 1.35f, 0f, -38f,
                        0f, 0f, 0f, 1f, 0f
                    )
                )
            )
        }
        val out = runCatching {
            val bmp = Bitmap.createBitmap(scaled.width, scaled.height, Bitmap.Config.ARGB_8888)
            val canvas = Canvas(bmp)
            canvas.drawBitmap(scaled, 0f, 0f, Paint().apply { colorFilter = ColorMatrixColorFilter(gray) })
            bmp
        }.getOrNull()
        if (scaled !== source) runCatching { scaled.recycle() }
        return out ?: source
    }

    /** Groups OCR lines by their vertical position so each calendar grid row stays one line. */
    fun rowAwareText(visionText: Text): String {
        val items = mutableListOf<Pair<Rect, String>>()
        for (block in visionText.textBlocks) {
            for (line in block.lines) {
                val box = line.boundingBox ?: continue
                val t = line.text.trim()
                if (t.isNotEmpty()) items.add(box to t)
            }
        }
        if (items.isEmpty()) return visionText.text
        val avgH = items.map { it.first.height() }.average().toInt().coerceAtLeast(8)
        val tol = (avgH * 0.6f).toInt().coerceAtLeast(6)
        val sorted = items.sortedBy { it.first.centerY() }
        val rows = mutableListOf<MutableList<Pair<Rect, String>>>()
        for (item in sorted) {
            val last = rows.lastOrNull()
            if (last != null && abs(last.first().first.centerY() - item.first.centerY()) <= tol) {
                last.add(item)
            } else {
                rows.add(mutableListOf(item))
            }
        }
        return rows.joinToString("\n") { row ->
            row.sortedBy { it.first.left }.joinToString(" ") { it.second }
        }
    }

    /** What one picked file gave us: OCR text and, for images/PDF, the upright bitmap. */
    data class ScanInput(val text: String, val bitmap: Bitmap?)

    /** Renders the first page of a PDF at a readable size. */
    fun renderPdfFirstPage(context: Context, uri: Uri, maxDim: Int = MAX_OCR_DIM): Bitmap? =
        runCatching {
            val resolver = context.applicationContext.contentResolver
            val pfd = resolver.openFileDescriptor(uri, "r") ?: return@runCatching null
            PdfRenderer(pfd).use { renderer ->
                if (renderer.pageCount <= 0) return@runCatching null
                renderer.openPage(0).use { page ->
                    val scale = maxDim.toFloat() / maxOf(page.width, page.height).coerceAtLeast(1)
                    val w = (page.width * scale).toInt().coerceAtLeast(1)
                    val h = (page.height * scale).toInt().coerceAtLeast(1)
                    val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
                    bmp.eraseColor(android.graphics.Color.WHITE)
                    page.render(bmp, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
                    bmp
                }
            }
        }.getOrNull()

    fun renderPdfAllPages(
        context: Context,
        uri: Uri,
        maxDim: Int = MAX_OCR_DIM,
        maxPages: Int = 24
    ): List<Bitmap> = runCatching {
        val resolver = context.applicationContext.contentResolver
        val pfd = resolver.openFileDescriptor(uri, "r") ?: return@runCatching emptyList()
        PdfRenderer(pfd).use { renderer ->
            val count = renderer.pageCount.coerceAtMost(maxPages)
            if (count <= 0) return@runCatching emptyList()
            val out = ArrayList<Bitmap>(count)
            for (i in 0 until count) {
                renderer.openPage(i).use { page ->
                    val scale = maxDim.toFloat() / maxOf(page.width, page.height).coerceAtLeast(1)
                    val w = (page.width * scale).toInt().coerceAtLeast(1)
                    val h = (page.height * scale).toInt().coerceAtLeast(1)
                    val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
                    bmp.eraseColor(android.graphics.Color.WHITE)
                    page.render(bmp, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
                    out.add(bmp)
                }
            }
            out
        }
    }.getOrDefault(emptyList())

    private fun mimeOf(context: Context, uri: Uri): String =
        runCatching {
            context.applicationContext.contentResolver.getType(uri).orEmpty()
        }.getOrDefault("")

    /**
     * Reads any calendar file the user picks: an image, a PDF page or a text/JSON
     * file. Images and PDFs go through OCR; text files are read as they are.
     */
    suspend fun readForScan(context: Context, uri: Uri): ScanInput {
        val mime = mimeOf(context, uri)
        if (mime.startsWith("text/") || mime.contains("json") || mime.contains("xml")) {
            val raw = runCatching {
                context.applicationContext.contentResolver.openInputStream(uri)
                    ?.bufferedReader()?.use { it.readText() }
            }.getOrNull().orEmpty()
            if (raw.isNotBlank()) return ScanInput(raw.take(200_000), null)
        }
        val bitmap = when {
            mime.contains("pdf") -> renderPdfFirstPage(context, uri)
            else -> decodeSampled(context, uri)
        }
        if (bitmap == null) {
            // Unknown type: still try it as a plain text file before giving up.
            val raw = runCatching {
                context.applicationContext.contentResolver.openInputStream(uri)
                    ?.bufferedReader()?.use { it.readText() }
            }.getOrNull().orEmpty()
            return ScanInput(raw.take(200_000), null)
        }
        val prepared = prepareForScriptOcr(bitmap)
        val text = recognizeLatinAwait(context, prepared)
        return ScanInput(text, prepared)
    }

    /** Suspending wrapper around [recognizeLatin]. */
    suspend fun recognizeLatinAwait(context: Context, bitmap: Bitmap): String =
        suspendCancellableCoroutine { cont ->
            recognizeLatin(context, bitmap) { text ->
                if (cont.isActive) cont.resume(text)
            }
        }

    /** Runs ML Kit Latin OCR (safe, no native code) and returns text + row-aware text. */
    fun recognizeLatin(context: Context, bitmap: Bitmap, onDone: (String) -> Unit) {
        runCatching {
            val recognizer = TextRecognition.getClient(TextRecognizerOptions.DEFAULT_OPTIONS)
            val image = InputImage.fromBitmap(bitmap, 0)
            recognizer.process(image)
                .addOnSuccessListener { vt ->
                    val merged = runCatching {
                        val rows = rowAwareText(vt)
                        if (rows.isNotBlank() && !vt.text.contains(rows)) vt.text + "\n" + rows else vt.text
                    }.getOrDefault(vt.text)
                    runCatching { recognizer.close() }
                    onDone(merged)
                }
                .addOnFailureListener {
                    runCatching { recognizer.close() }
                    onDone("")
                }
        }.onFailure { onDone("") }
    }
}
