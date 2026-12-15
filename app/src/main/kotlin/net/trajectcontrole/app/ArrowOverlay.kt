package net.trajectcontrole.app

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PixelFormat
import android.graphics.Typeface
import android.os.Build
import android.provider.Settings
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import kotlin.math.abs

/**
 * A large arrow floating over OsmAnd while you drive through a zone: pointing up when the zone
 * average is above the limit and down when it is below, with the difference in km/h written
 * inside. It is red while you drive faster than the limit right now, green otherwise. It can be dragged anywhere; the position is remembered.
 *
 * Needs Android's "Display over other apps" permission; without it nothing is shown.
 */
class ArrowOverlay(private val context: Context) {
    private val wm = context.getSystemService(Context.WINDOW_SERVICE) as WindowManager
    private val prefs = context.getSharedPreferences("overlay", Context.MODE_PRIVATE)
    private val density = context.resources.displayMetrics.density
    private var view: ArrowView? = null
    private var params: WindowManager.LayoutParams? = null

    /** Shows the arrow, or updates it. [over]: average above the limit; [red]: driving above it now. */
    fun show(over: Boolean, red: Boolean, label: String) {
        if (!canShow(context)) return
        val v = view ?: create() ?: return
        v.over = over
        v.red = red
        v.label = label
        v.invalidate()
    }

    fun hide() {
        view?.let {
            try {
                wm.removeView(it)
            } catch (_: Exception) {
                // Already gone.
            }
        }
        view = null
    }

    private fun create(): ArrowView? {
        val type = if (Build.VERSION.SDK_INT >= 26) {
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
        } else {
            @Suppress("DEPRECATION")
            WindowManager.LayoutParams.TYPE_PHONE
        }
        val p = WindowManager.LayoutParams(
            (WIDTH_DP * density).toInt(),
            (HEIGHT_DP * density).toInt(),
            type,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
            PixelFormat.TRANSLUCENT,
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = prefs.getInt("x", (16 * density).toInt())
            y = prefs.getInt("y", (160 * density).toInt())
        }
        val v = ArrowView(context)
        attachDrag(v, p)
        return try {
            wm.addView(v, p)
            view = v
            params = p
            v
        } catch (_: Exception) {
            null // permission withdrawn meanwhile
        }
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun attachDrag(v: View, p: WindowManager.LayoutParams) {
        var downX = 0f
        var downY = 0f
        var startX = 0
        var startY = 0
        v.setOnTouchListener { _, e ->
            when (e.action) {
                MotionEvent.ACTION_DOWN -> {
                    downX = e.rawX; downY = e.rawY; startX = p.x; startY = p.y
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    p.x = startX + (e.rawX - downX).toInt()
                    p.y = startY + (e.rawY - downY).toInt()
                    wm.updateViewLayout(v, p)
                    true
                }
                MotionEvent.ACTION_UP -> {
                    if (abs(e.rawX - downX) > 5 || abs(e.rawY - downY) > 5) {
                        prefs.edit().putInt("x", p.x).putInt("y", p.y).apply()
                    }
                    true
                }
                else -> false
            }
        }
    }

    private class ArrowView(context: Context) : View(context) {
        var over = false
        var red = false
        var label = ""
        private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
        private val outline = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            color = Color.WHITE
            strokeJoin = Paint.Join.ROUND
        }
        private val text = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.WHITE
            typeface = Typeface.DEFAULT_BOLD
            textAlign = Paint.Align.CENTER
        }
        private val unit = Paint(text).apply { typeface = Typeface.DEFAULT }

        override fun onDraw(c: Canvas) {
            val w = width.toFloat()
            val h = height.toFloat()
            val headH = h * 0.42f
            val shaftL = w * 0.2f
            val shaftR = w * 0.8f
            val path = Path()
            if (over) {
                // Arrow up: head at the top, shaft below.
                path.moveTo(w / 2, 2f)
                path.lineTo(w - 2f, headH)
                path.lineTo(shaftR, headH)
                path.lineTo(shaftR, h - 2f)
                path.lineTo(shaftL, h - 2f)
                path.lineTo(shaftL, headH)
                path.lineTo(2f, headH)
            } else {
                // Arrow down: shaft at the top, head below.
                path.moveTo(shaftL, 2f)
                path.lineTo(shaftR, 2f)
                path.lineTo(shaftR, h - headH)
                path.lineTo(w - 2f, h - headH)
                path.lineTo(w / 2, h - 2f)
                path.lineTo(2f, h - headH)
                path.lineTo(shaftL, h - headH)
            }
            path.close()
            fill.color = if (red) Color.rgb(211, 47, 47) else Color.rgb(46, 125, 50)
            outline.strokeWidth = w * 0.03f
            c.drawPath(path, fill)
            c.drawPath(path, outline)

            // The number sits in the widest part of the arrow, around the base of the head.
            val centerY = if (over) h * 0.55f else h * 0.45f
            text.textSize = if (label.length <= 2) w * 0.36f else w * 0.3f
            c.drawText(label, w / 2, centerY + text.textSize * 0.35f, text)
            unit.textSize = w * 0.12f
            c.drawText("km/h", w / 2, centerY + text.textSize * 0.35f + unit.textSize * 1.2f, unit)
        }
    }

    companion object {
        /** About three times the size of an OsmAnd widget icon. */
        private const val WIDTH_DP = 110f
        private const val HEIGHT_DP = 140f

        fun canShow(context: Context) = Build.VERSION.SDK_INT < 23 || Settings.canDrawOverlays(context)
    }
}
