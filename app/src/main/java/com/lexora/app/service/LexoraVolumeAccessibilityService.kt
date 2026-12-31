package com.lexora.app.service

import android.accessibilityservice.AccessibilityService
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.res.Configuration
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PixelFormat
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Typeface
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.text.TextUtils
import android.util.TypedValue
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.view.accessibility.AccessibilityEvent
import com.lexora.app.data.LexoraPrefs
import kotlin.math.hypot
import kotlin.math.roundToInt

/**
 * Lexora App Volume Orb.
 *
 * A small Lexora logo floats on top of the home screen and the lock screen.
 * Tapping the logo opens one vertical, colored slider that changes ONLY the
 * Lexora app volume (independent from the phone's media / ring / alarm volume).
 * The phone's own volume keys and sound panel are never intercepted.
 */
class LexoraVolumeAccessibilityService : AccessibilityService() {

    companion object {
        private const val PREFS_NAME = "lexora_volume_hud_prefs"
        private const val KEY_ORB_ENABLED = "volume_hud_enabled"
        private const val MIN_PCT = 10
        private const val MAX_PCT = 300

        @Volatile
        private var activeService: LexoraVolumeAccessibilityService? = null

        fun isServiceEnabled(context: Context): Boolean {
            val flat = Settings.Secure.getString(
                context.contentResolver,
                Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES
            ) ?: return false
            val cn = ComponentName(context, LexoraVolumeAccessibilityService::class.java).flattenToString()
            return flat.split(":").any { TextUtils.equals(it, cn) }
        }

        /** Floating logo + slider is disabled (in-app volume control only). */
        @Suppress("UNUSED_PARAMETER")
        fun isVolumeHudEnabled(context: Context): Boolean = false

        @Suppress("UNUSED_PARAMETER")
        fun setVolumeHudEnabled(context: Context, enabled: Boolean) {
            activeService?.mainHandler?.post { activeService?.syncOrbVisibility() }
        }

        /** Opens the vertical app-volume slider (or returns false if service is off). */
        fun showHudPreview(context: Context): Boolean {
            val svc = activeService ?: return false
            svc.mainHandler.post { svc.showVolumePanel() }
            return true
        }

        /** Hides the floating logo immediately after the user turns it off. */
        fun hideOrbPreview(context: Context) {
            val svc = activeService ?: return
            svc.mainHandler.post { svc.syncOrbVisibility() }
        }
    }

    private lateinit var prefs: LexoraPrefs
    private lateinit var windowManager: WindowManager
    private val mainHandler = Handler(Looper.getMainLooper())

    private var orbView: OrbView? = null
    private var panelView: VolumePanelView? = null
    private val hidePanelRunnable = Runnable { removePanel() }

    override fun onServiceConnected() {
        super.onServiceConnected()
        activeService = this
        prefs = LexoraPrefs(applicationContext)
        windowManager = getSystemService(Context.WINDOW_SERVICE) as WindowManager
        syncOrbVisibility()
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        // Zero screen-content observation for 100% privacy.
    }

    override fun onInterrupt() {
        removePanel()
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        removePanel()
        removeOrb()
        if (isVolumeHudEnabled(applicationContext)) addOrb()
    }

    private fun syncOrbVisibility() {
        if (isVolumeHudEnabled(applicationContext)) {
            if (orbView == null) addOrb()
        } else {
            removePanel()
            removeOrb()
        }
    }

    private fun addOrb() {
        if (orbView != null) return
        val view = OrbView(this)
        val metrics = resources.displayMetrics
        val yDefault = (metrics.heightPixels * 0.34f).roundToInt()
        val lp = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.END
            x = 0
            y = yDefault.coerceIn(dp(70), metrics.heightPixels - dp(140))
        }
        runCatching {
            windowManager.addView(view, lp)
            orbView = view
        }
    }

    private fun removeOrb() {
        orbView?.let { v -> runCatching { windowManager.removeViewImmediate(v) } }
        orbView = null
    }

    private fun togglePanel() {
        if (panelView != null) removePanel() else showVolumePanel()
    }

    private fun showVolumePanel() {
        if (panelView == null) addPanel()
        orbView?.visibility = View.GONE
        panelView?.invalidate()
        scheduleHidePanel()
    }

    private fun addPanel() {
        val panel = VolumePanelView(this)
        val lp = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_WATCH_OUTSIDE_TOUCH or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.END or Gravity.CENTER_VERTICAL
            x = dp(8)
            y = 0
        }
        runCatching {
            windowManager.addView(panel, lp)
            panelView = panel
        }
    }

    private fun removePanel() {
        mainHandler.removeCallbacks(hidePanelRunnable)
        panelView?.let { v -> runCatching { windowManager.removeViewImmediate(v) } }
        panelView = null
        if (orbView != null) orbView?.visibility = View.VISIBLE
    }

    private fun scheduleHidePanel() {
        mainHandler.removeCallbacks(hidePanelRunnable)
        mainHandler.postDelayed(hidePanelRunnable, 3200L)
    }

    private fun dp(value: Int): Int =
        TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, value.toFloat(), resources.displayMetrics).toInt()

    private fun dpf(value: Float): Float =
        TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, value, resources.displayMetrics)

    private fun currentPct(): Int = prefs.independentVolumePct.coerceIn(MIN_PCT, MAX_PCT)

    private fun applyPct(pct: Int) {
        prefs.independentVolumePct = pct.coerceIn(MIN_PCT, MAX_PCT)
    }

    /** Small edge arrow. Tap = open the slider. Drag up/down = move along the edge. */
    private inner class OrbView(context: Context) : View(context) {

        private val wPx = dpf(26f)
        private val hPx = dpf(46f)
        private val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
        private val stroke = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeCap = Paint.Cap.ROUND
            strokeJoin = Paint.Join.ROUND
        }
        private val rect = RectF()
        private var downRawX = 0f
        private var downRawY = 0f
        private var downLpY = 0
        private var dragging = false

        init {
            setLayerType(LAYER_TYPE_HARDWARE, null)
        }

        override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
            setMeasuredDimension(wPx.roundToInt(), hPx.roundToInt())
        }

        override fun onDraw(canvas: Canvas) {
            super.onDraw(canvas)
            val w = wPx
            val h = hPx
            // Small pill attached to the right screen edge
            rect.set(-w * 0.6f, 0f, w, h)
            fill.shader = LinearGradient(
                0f, 0f, w, h,
                0xF2201613.toInt(), 0xF20B0908.toInt(),
                Shader.TileMode.CLAMP
            )
            canvas.drawRoundRect(rect, h / 2f, h / 2f, fill)
            fill.shader = null

            stroke.shader = LinearGradient(
                0f, 0f, 0f, h,
                intArrayOf(0xFFFF8A2B.toInt(), 0xFFFF3D6E.toInt(), 0xFFFFC53D.toInt()),
                null, Shader.TileMode.CLAMP
            )
            stroke.strokeWidth = dpf(1.4f)
            canvas.drawRoundRect(RectF(rect.left, 1f, w - 1f, h - 1f), h / 2f, h / 2f, stroke)
            stroke.shader = null

            // Chevron arrow pointing left: tap to reveal the volume slider
            stroke.color = Color.WHITE
            stroke.strokeWidth = dpf(2.2f)
            val cx = w * 0.58f
            val cy = h / 2f
            val d = dpf(4.5f)
            val arrow = Path().apply {
                moveTo(cx + d, cy - d)
                lineTo(cx - d, cy)
                lineTo(cx + d, cy + d)
            }
            canvas.drawPath(arrow, stroke)
        }

        override fun onTouchEvent(event: MotionEvent): Boolean {
            val lp = orbView?.layoutParams as? WindowManager.LayoutParams
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    downRawX = event.rawX
                    downRawY = event.rawY
                    downLpY = lp?.y ?: 0
                    dragging = false
                    return true
                }
                MotionEvent.ACTION_MOVE -> {
                    val dx = event.rawX - downRawX
                    val dy = event.rawY - downRawY
                    if (!dragging && hypot(dx, dy) > dpf(9f)) {
                        dragging = true
                        removePanel()
                    }
                    if (dragging && lp != null) {
                        val metrics = resources.displayMetrics
                        lp.x = 0
                        lp.y = (downLpY + dy.toInt()).coerceIn(dp(40), metrics.heightPixels - dp(110))
                        runCatching { windowManager.updateViewLayout(this, lp) }
                    }
                    return true
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    if (!dragging && event.actionMasked == MotionEvent.ACTION_UP) {
                        performClick()
                        showVolumePanel()
                    }
                    dragging = false
                    return true
                }
            }
            return super.onTouchEvent(event)
        }

        override fun performClick(): Boolean {
            super.performClick()
            return true
        }
    }

    /** One vertical, colored capsule slider for the Lexora app volume. */
    private inner class VolumePanelView(context: Context) : View(context) {

        private val panelW = dpf(96f)
        private val panelH = dpf(318f)
        private val trackW = dpf(38f)
        private val trackTop = dpf(86f)
        private val trackBottom = panelH - dpf(86f)
        private val trackLeft = (panelW - trackW) / 2f
        private val trackRight = trackLeft + trackW

        private val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
        private val stroke = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeCap = Paint.Cap.ROUND
            strokeJoin = Paint.Join.ROUND
        }
        private val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            textAlign = Paint.Align.CENTER
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
        }
        private val tinyPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            textAlign = Paint.Align.CENTER
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
            letterSpacing = 0.12f
        }
        private val panelRect = RectF()
        private val trackRect = RectF()
        private val tmpRect = RectF()

        init {
            setLayerType(LAYER_TYPE_HARDWARE, null)
        }

        override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
            setMeasuredDimension(panelW.roundToInt(), panelH.roundToInt())
        }

        private fun currentRatio(): Float =
            (currentPct() - MIN_PCT).toFloat() / (MAX_PCT - MIN_PCT).toFloat()

        private fun pctFromY(y: Float): Int {
            val ratio = ((trackBottom - y) / (trackBottom - trackTop)).coerceIn(0f, 1f)
            return (MIN_PCT + ratio * (MAX_PCT - MIN_PCT)).roundToInt()
        }

        override fun onDraw(canvas: Canvas) {
            super.onDraw(canvas)
            val w = panelW
            val h = panelH
            panelRect.set(0f, 0f, w, h)

            // Glass body
            fill.shader = LinearGradient(
                0f, 0f, 0f, h,
                0xF2181210.toInt(), 0xF20B0908.toInt(),
                Shader.TileMode.CLAMP
            )
            canvas.drawRoundRect(panelRect, dpf(42f), dpf(42f), fill)
            fill.shader = null

            // Colored gradient border
            stroke.shader = LinearGradient(
                0f, 0f, 0f, h,
                intArrayOf(0xFFFF8A2B.toInt(), 0xFFFF3D6E.toInt(), 0xFFFFC53D.toInt()),
                floatArrayOf(0f, 0.5f, 1f),
                Shader.TileMode.CLAMP
            )
            stroke.strokeWidth = dpf(1.8f)
            canvas.drawRoundRect(RectF(dpf(1f), dpf(1f), w - dpf(1f), h - dpf(1f)), dpf(41f), dpf(41f), stroke)
            stroke.shader = null

            // Mini Lexora hexagon L logo on top
            val cx = w / 2f
            val logoCy = dpf(44f)
            val logoR = dpf(17f)
            val hex = Path().apply {
                moveTo(cx, logoCy - logoR)
                lineTo(cx + logoR * 0.88f, logoCy - logoR * 0.5f)
                lineTo(cx + logoR * 0.88f, logoCy + logoR * 0.5f)
                lineTo(cx, logoCy + logoR)
                lineTo(cx - logoR * 0.88f, logoCy + logoR * 0.5f)
                lineTo(cx - logoR * 0.88f, logoCy - logoR * 0.5f)
                close()
            }
            fill.shader = LinearGradient(
                cx - logoR, logoCy - logoR, cx + logoR, logoCy + logoR,
                intArrayOf(0xFFFFC53D.toInt(), 0xFFFF8A2B.toInt(), 0xFFFF3D8B.toInt()),
                floatArrayOf(0f, 0.55f, 1f), Shader.TileMode.CLAMP
            )
            canvas.drawPath(hex, fill)
            fill.shader = null
            val lGlyph = Path().apply {
                moveTo(cx - dpf(4.8f), logoCy - dpf(6.5f))
                lineTo(cx - dpf(4.8f), logoCy + dpf(6.2f))
                lineTo(cx + dpf(5.8f), logoCy + dpf(6.2f))
            }
            stroke.color = Color.WHITE
            stroke.strokeWidth = dpf(2.8f)
            canvas.drawPath(lGlyph, stroke)
            val spark = Path().apply {
                val sx = cx + dpf(4.6f)
                val sy = logoCy - dpf(4.2f)
                val sr = dpf(3.2f)
                val si = dpf(1.0f)
                moveTo(sx, sy - sr)
                lineTo(sx + si, sy - si)
                lineTo(sx + sr, sy)
                lineTo(sx + si, sy + si)
                lineTo(sx, sy + sr)
                lineTo(sx - si, sy + si)
                lineTo(sx - sr, sy)
                lineTo(sx - si, sy - si)
                close()
            }
            fill.color = 0xFFFFE7C2.toInt()
            canvas.drawPath(spark, fill)

            tinyPaint.color = 0xFFFFC53D.toInt()
            tinyPaint.textSize = dpf(9f)
            canvas.drawText("APP VOLUME", cx, dpf(74f), tinyPaint)

            // Slider track
            trackRect.set(trackLeft, trackTop, trackRight, trackBottom)
            fill.color = 0x33FFFFFF
            canvas.drawRoundRect(trackRect, trackW / 2f, trackW / 2f, fill)

            // Colored fill from bottom
            val ratio = currentRatio()
            val fillTop = trackBottom - (trackBottom - trackTop) * ratio
            if (trackBottom - fillTop > dpf(2f)) {
                tmpRect.set(trackLeft, fillTop, trackRight, trackBottom)
                fill.shader = LinearGradient(
                    0f, trackBottom, 0f, trackTop,
                    intArrayOf(0xFFFF8A2B.toInt(), 0xFFFF3D6E.toInt(), 0xFFFFC53D.toInt()),
                    floatArrayOf(0f, 0.55f, 1f),
                    Shader.TileMode.CLAMP
                )
                canvas.drawRoundRect(tmpRect, trackW / 2f, trackW / 2f, fill)
                fill.shader = null
            }

            // Glowing knob
            val knobY = fillTop.coerceIn(trackTop, trackBottom)
            fill.color = 0x55FFFFFF
            canvas.drawCircle(cx, knobY, dpf(15f), fill)
            fill.color = Color.WHITE
            canvas.drawCircle(cx, knobY, dpf(9.5f), fill)
            stroke.color = 0xFFFF8A2B.toInt()
            stroke.strokeWidth = dpf(2f)
            canvas.drawCircle(cx, knobY, dpf(9.5f), stroke)

            // Percent value
            textPaint.color = Color.WHITE
            textPaint.textSize = dpf(19f)
            canvas.drawText("${currentPct()}%", cx, h - dpf(34f), textPaint)

            tinyPaint.color = 0xFFC7B3A3.toInt()
            tinyPaint.textSize = dpf(8f)
            canvas.drawText("LEXORA ONLY", cx, h - dpf(18f), tinyPaint)
        }

        override fun onTouchEvent(event: MotionEvent): Boolean {
            when (event.actionMasked) {
                MotionEvent.ACTION_OUTSIDE -> {
                    removePanel()
                    return true
                }
                MotionEvent.ACTION_DOWN, MotionEvent.ACTION_MOVE -> {
                    scheduleHidePanel()
                    if (event.y >= trackTop - dpf(18f) && event.y <= trackBottom + dpf(18f) && event.x in (trackLeft - dpf(20f))..(trackRight + dpf(20f))) {
                        applyPct(pctFromY(event.y))
                        invalidate()
                    }
                    return true
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    scheduleHidePanel()
                    return true
                }
            }
            return super.onTouchEvent(event)
        }
    }

    override fun onUnbind(intent: Intent?): Boolean {
        if (activeService === this) activeService = null
        removePanel()
        removeOrb()
        return super.onUnbind(intent)
    }

    override fun onDestroy() {
        if (activeService === this) activeService = null
        removePanel()
        removeOrb()
        super.onDestroy()
    }
}
