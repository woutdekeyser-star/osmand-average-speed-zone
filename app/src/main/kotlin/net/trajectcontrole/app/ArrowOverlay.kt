package net.trajectcontrole.app

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.PixelFormat
import android.os.Build
import android.provider.Settings
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import kotlin.math.abs

/**
 * A large arrow floating over OsmAnd on the phone while you drive through a zone (see [ArrowArt]:
 * red and pointing down when the zone average is above the limit, green and pointing up otherwise),
 * with the difference in km/h written inside. It can be dragged anywhere; the position is
 * remembered. Android Auto does not show it; there the map marker takes over.
 *
 * Needs Android's "Display over other apps" permission; without it nothing is shown.
 */
class ArrowOverlay(private val context: Context) {
    private val wm = context.getSystemService(Context.WINDOW_SERVICE) as WindowManager
    private val prefs = context.getSharedPreferences("overlay", Context.MODE_PRIVATE)
    private val density = context.resources.displayMetrics.density
    private var view: ArrowView? = null
    private var params: WindowManager.LayoutParams? = null

    /** Shows the arrow, or updates it. [over]: zone average above the limit. */
    fun show(over: Boolean, label: String) {
        if (!canShow(context)) return
        val v = view ?: create() ?: return
        v.over = over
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
        var label = ""

        override fun onDraw(c: Canvas) = ArrowArt.draw(c, width.toFloat(), height.toFloat(), over, label, showUnit = true)
    }

    companion object {
        /** About three times the size of an OsmAnd widget icon. */
        private const val WIDTH_DP = 110f
        private const val HEIGHT_DP = 140f

        fun canShow(context: Context): Boolean {
            if (Build.VERSION.SDK_INT < 23 || Settings.canDrawOverlays(context)) return true
            // Android 8 can keep answering false until the app restarts; the app-ops entry is up to date.
            return try {
                val ops = context.getSystemService(Context.APP_OPS_SERVICE) as android.app.AppOpsManager
                @Suppress("DEPRECATION")
                ops.checkOpNoThrow(
                    android.app.AppOpsManager.OPSTR_SYSTEM_ALERT_WINDOW, android.os.Process.myUid(), context.packageName,
                ) == android.app.AppOpsManager.MODE_ALLOWED
            } catch (e: RuntimeException) {
                false
            }
        }
    }
}
