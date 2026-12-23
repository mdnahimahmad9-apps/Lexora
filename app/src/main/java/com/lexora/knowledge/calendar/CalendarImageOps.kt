package com.lexora.knowledge.calendar

import android.graphics.Bitmap
import org.opencv.android.OpenCVLoader
import org.opencv.android.Utils
import org.opencv.core.Core
import org.opencv.core.CvType
import org.opencv.core.Mat
import org.opencv.core.Point
import org.opencv.core.Rect
import org.opencv.core.Scalar
import org.opencv.core.Size
import org.opencv.imgproc.Imgproc
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min

/**
 * Red-ink mask produced by OpenCV HSV thresholding. Coordinates are in pixels
 * of the deskewed page. [isRed] looks at a small window around a point because
 * OCR boxes are never perfectly on the ink.
 */
class RedMask(val width: Int, val height: Int, private val red: BooleanArray) {

    fun isRed(x: Float, y: Float): Boolean {
        val cx = x.toInt().coerceIn(0, width - 1)
        val cy = y.toInt().coerceIn(0, height - 1)
        var hits = 0
        var total = 0
        for (dy in -3..3 step 2) {
            for (dx in -3..3 step 2) {
                val px = cx + dx
                val py = cy + dy
                if (px in 0 until width && py in 0 until height) {
                    total++
                    if (red[py * width + px]) hits++
                }
            }
        }
        return total > 0 && hits * 3 >= total
    }

    /** Fraction of red pixels inside a box (used for grid-cell holiday checks). */
    fun redRatio(left: Float, top: Float, right: Float, bottom: Float): Float {
        val x0 = left.toInt().coerceIn(0, width - 1)
        val y0 = top.toInt().coerceIn(0, height - 1)
        val x1 = right.toInt().coerceIn(0, width)
        val y1 = bottom.toInt().coerceIn(0, height)
        if (x1 <= x0 || y1 <= y0) return 0f
        val stepX = max(1, (x1 - x0) / 40)
        val stepY = max(1, (y1 - y0) / 40)
        var total = 0
        var hits = 0
        var y = y0
        while (y < y1) {
            var x = x0
            while (x < x1) {
                total++
                if (red[y * width + x]) hits++
                x += stepX
            }
            y += stepY
        }
        return if (total == 0) 0f else hits.toFloat() / total
    }
}

/**
 * OpenCV (official Android build, org.opencv:opencv) image operations for the
 * calendar pipeline:
 *   - deskew: adaptive threshold + Hough line angle, then warpAffine
 *   - HSV colour detection for red-ink holidays (two red hue bands)
 *   - grid layout engine: long horizontal / vertical line kernels, contour
 *     extraction of every date cell (bounding boxes)
 *   - OCR page preparation (grayscale + contrast)
 */
object CalendarImageOps {

    @Volatile
    private var loaded = false

    fun ensureLoaded(): Boolean {
        if (loaded) return true
        synchronized(this) {
            if (!loaded) {
                loaded = runCatching { OpenCVLoader.initLocal() }.getOrDefault(false)
            }
        }
        return loaded
    }

    private fun requireOpenCv() {
        if (!ensureLoaded()) throw IllegalStateException("OpenCV native library could not be loaded")
    }

    private fun rgbaOf(src: Bitmap): Mat {
        val m = Mat(src.height, src.width, CvType.CV_8UC4)
        Utils.bitmapToMat(src, m)
        return m
    }

    private fun toBitmap(mat: Mat): Bitmap {
        val bmp = Bitmap.createBitmap(mat.cols(), mat.rows(), Bitmap.Config.ARGB_8888)
        Utils.matToBitmap(mat, bmp)
        return bmp
    }

    /**
     * Finds the dominant grid tilt with Hough lines and rotates the page so
     * the grid becomes horizontal / vertical. Returns the original bitmap when
     * the page is already straight.
     */
    fun deskew(src: Bitmap): Bitmap {
        requireOpenCv()
        val rgba = rgbaOf(src)
        val gray = Mat()
        val bin = Mat()
        val lines = Mat()
        var work: Mat? = null
        var rot: Mat? = null
        var dst: Mat? = null
        try {
            Imgproc.cvtColor(rgba, gray, Imgproc.COLOR_RGBA2GRAY)
            val maxDim = max(gray.cols(), gray.rows()).coerceAtLeast(1)
            val scale = min(1.0, 900.0 / maxDim)
            val workImage = Mat()
            work = workImage
            if (scale < 0.999) {
                Imgproc.resize(gray, workImage, Size(gray.cols() * scale, gray.rows() * scale), 0.0, 0.0, Imgproc.INTER_AREA)
            } else {
                gray.copyTo(workImage)
            }
            Imgproc.adaptiveThreshold(
                workImage, bin, 255.0,
                Imgproc.ADAPTIVE_THRESH_MEAN_C, Imgproc.THRESH_BINARY_INV, 15, 10.0
            )
            Imgproc.HoughLinesP(
                bin, lines, 1.0, Math.PI / 720.0,
                80, workImage.cols() / 5.0, 12.0
            )

            val horizontal = ArrayList<Float>()
            val vertical = ArrayList<Float>()
            val line = FloatArray(4)
            for (i in 0 until lines.rows()) {
                lines.get(i, 0, line)
                val dx = (line[2] - line[0]).toDouble()
                val dy = (line[3] - line[1]).toDouble()
                if (hypot(dx, dy) < 10.0) continue
                var angle = Math.toDegrees(atan2(dy, dx)).toFloat()
                if (angle > 90f) angle -= 180f
                if (angle < -90f) angle += 180f
                if (abs(angle) <= 20f) horizontal.add(angle)
                else if (abs(abs(angle) - 90f) <= 20f) {
                    vertical.add(if (angle > 0f) angle - 90f else angle + 90f)
                }
            }
            val candidates = if (horizontal.size >= 3) horizontal else vertical
            if (candidates.isEmpty()) return src
            candidates.sort()
            val angle = candidates[candidates.size / 2]
            if (angle.isNaN() || abs(angle) < 0.25f) return src

            val rotation = Imgproc.getRotationMatrix2D(Point(gray.cols() / 2.0, gray.rows() / 2.0), angle.toDouble(), 1.0)
            rot = rotation
            val rotated = Mat()
            dst = rotated
            Imgproc.warpAffine(
                rgba, rotated, rotation, Size(gray.cols().toDouble(), gray.rows().toDouble()),
                Imgproc.INTER_LINEAR, Core.BORDER_CONSTANT, Scalar(255.0, 255.0, 255.0, 255.0)
            )
            return toBitmap(rotated)
        } finally {
            rgba.release()
            gray.release()
            bin.release()
            lines.release()
            work?.release()
            rot?.release()
            dst?.release()
        }
    }

    /** HSV red-ink detection: hue band 0-12 and 160-180 with S/V thresholds. */
    fun redMask(src: Bitmap): RedMask {
        requireOpenCv()
        val rgba = rgbaOf(src)
        val rgb = Mat()
        val hsv = Mat()
        val low = Mat()
        val high = Mat()
        val mask = Mat()
        try {
            Imgproc.cvtColor(rgba, rgb, Imgproc.COLOR_RGBA2RGB)
            Imgproc.cvtColor(rgb, hsv, Imgproc.COLOR_RGB2HSV)
            Core.inRange(hsv, Scalar(0.0, 70.0, 60.0), Scalar(12.0, 255.0, 255.0), low)
            Core.inRange(hsv, Scalar(160.0, 70.0, 60.0), Scalar(180.0, 255.0, 255.0), high)
            Core.bitwise_or(low, high, mask)
            val bytes = ByteArray(mask.cols() * mask.rows())
            mask.get(0, 0, bytes)
            val flags = BooleanArray(bytes.size) { bytes[it].toInt() != 0 }
            return RedMask(mask.cols(), mask.rows(), flags)
        } finally {
            rgba.release(); rgb.release(); hsv.release(); low.release(); high.release(); mask.release()
        }
    }

    /**
     * Grid layout engine: extracts long horizontal and vertical lines with
     * morphological open, joins them and returns the bounding box of every
     * enclosed cell (date box) sorted top-to-bottom, left-to-right.
     */
    fun detectGridCells(src: Bitmap): List<Rect> {
        requireOpenCv()
        val rgba = rgbaOf(src)
        val gray = Mat()
        val bin = Mat()
        val hKernel = Imgproc.getStructuringElement(Imgproc.MORPH_RECT, Size(max(25, rgba.cols() / 22).toDouble(), 1.0))
        val vKernel = Imgproc.getStructuringElement(Imgproc.MORPH_RECT, Size(1.0, max(25, rgba.rows() / 30).toDouble()))
        val hTmp = Mat()
        val hLines = Mat()
        val vTmp = Mat()
        val vLines = Mat()
        val grid = Mat()
        val closeKernel = Imgproc.getStructuringElement(Imgproc.MORPH_RECT, Size(3.0, 3.0))
        try {
            Imgproc.cvtColor(rgba, gray, Imgproc.COLOR_RGBA2GRAY)
            Imgproc.adaptiveThreshold(
                gray, bin, 255.0,
                Imgproc.ADAPTIVE_THRESH_MEAN_C, Imgproc.THRESH_BINARY_INV, 25, 10.0
            )
            Imgproc.erode(bin, hTmp, hKernel)
            Imgproc.dilate(hTmp, hLines, hKernel)
            Imgproc.erode(bin, vTmp, vKernel)
            Imgproc.dilate(vTmp, vLines, vKernel)
            Core.bitwise_or(hLines, vLines, grid)
            Imgproc.dilate(grid, grid, closeKernel)

            val contours = ArrayList<org.opencv.core.MatOfPoint>()
            val hierarchy = Mat()
            try {
                Imgproc.findContours(grid, contours, hierarchy, Imgproc.RETR_CCOMP, Imgproc.CHAIN_APPROX_SIMPLE)
                val pageArea = rgba.cols().toDouble() * rgba.rows().toDouble()
                val cells = ArrayList<Rect>()
                for (c in contours) {
                    val r = Imgproc.boundingRect(c)
                    val area = r.width.toDouble() * r.height.toDouble()
                    if (r.width < rgba.cols() / 22 || r.height < rgba.rows() / 45) continue
                    if (area > pageArea * 0.25) continue
                    if (r.width > rgba.cols() * 0.9 || r.height > rgba.rows() * 0.9) continue
                    if (r.width < r.height * 0.55) continue
                    cells.add(r)
                }
                // Keep the biggest non-overlapping cells (duplicates come from thick lines).
                cells.sortWith(compareByDescending<Rect> { it.width.toLong() * it.height }.thenBy { it.y }.thenBy { it.x })
                val picked = ArrayList<Rect>()
                for (r in cells) {
                    val dup = picked.any { p ->
                        abs(p.x - r.x) < r.width / 3 && abs(p.y - r.y) < r.height / 3
                    }
                    if (!dup) picked.add(r)
                    if (picked.size >= 70) break
                }
                picked.sortWith(compareBy<Rect> { it.y / 12 }.thenBy { it.x })
                return picked
            } finally {
                hierarchy.release()
                contours.forEach { it.release() }
            }
        } finally {
            rgba.release(); gray.release(); bin.release()
            hKernel.release(); vKernel.release(); closeKernel.release()
            hTmp.release(); hLines.release(); vTmp.release(); vLines.release(); grid.release()
        }
    }

    /** True when a token centre falls in a detected grid cell that carries red ink. */
    fun isCellRed(cells: List<Rect>, mask: RedMask, cx: Float, cy: Float): Boolean {
        for (r in cells) {
            if (cx >= r.x && cx <= r.x + r.width && cy >= r.y && cy <= r.y + r.height) {
                return mask.redRatio(r.x.toFloat(), r.y.toFloat(), (r.x + r.width).toFloat(), (r.y + r.height).toFloat()) >= 0.006f
            }
        }
        return false
    }

    /** Grayscale + contrast boost through OpenCV, same pixel size as the source. */
    fun prepareForOcr(src: Bitmap): Bitmap {
        requireOpenCv()
        val rgba = rgbaOf(src)
        val gray = Mat()
        val enhanced = Mat()
        val out = Mat()
        try {
            Imgproc.cvtColor(rgba, gray, Imgproc.COLOR_RGBA2GRAY)
            gray.convertTo(enhanced, -1, 1.35, -38.0)
            Imgproc.cvtColor(enhanced, out, Imgproc.COLOR_GRAY2RGBA)
            return toBitmap(out)
        } finally {
            rgba.release(); gray.release(); enhanced.release(); out.release()
        }
    }
}
