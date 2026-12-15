package net.trajectcontrole.app

import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Typeface

/**
 * The one arrow used everywhere (OsmAnd widget icon, map marker for Android Auto and the floating
 * pop-up), so they can never disagree.
 *
 * Colour and direction come from the same comparison:
 * - [over] true: zone average above the limit, red arrow pointing DOWN (slow down).
 * - [over] false: zone average at or below the limit, green arrow pointing UP (room to spare).
 *
 * The deviation in km/h is written inside the arrow.
 */
object ArrowArt {
    val RED = Color.rgb(211, 47, 47)
    val GREEN = Color.rgb(46, 125, 50)

    fun draw(c: Canvas, w: Float, h: Float, over: Boolean, label: String, showUnit: Boolean) {
        val inset = w * 0.03f
        val headH = h * 0.42f
        val shaftL = w * 0.2f
        val shaftR = w * 0.8f
        val path = Path()
        if (over) {
            // Down: shaft at the top, head below.
            path.moveTo(shaftL, inset)
            path.lineTo(shaftR, inset)
            path.lineTo(shaftR, h - headH)
            path.lineTo(w - inset, h - headH)
            path.lineTo(w / 2, h - inset)
            path.lineTo(inset, h - headH)
            path.lineTo(shaftL, h - headH)
        } else {
            // Up: head at the top, shaft below.
            path.moveTo(w / 2, inset)
            path.lineTo(w - inset, headH)
            path.lineTo(shaftR, headH)
            path.lineTo(shaftR, h - inset)
            path.lineTo(shaftL, h - inset)
            path.lineTo(shaftL, headH)
            path.lineTo(inset, headH)
        }
        path.close()
        val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = if (over) RED else GREEN }
        val outline = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            color = Color.WHITE
            strokeJoin = Paint.Join.ROUND
            strokeWidth = w * 0.04f
        }
        c.drawPath(path, fill)
        c.drawPath(path, outline)

        // The number sits where the arrow is widest: around the base of the head.
        val text = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.WHITE
            typeface = Typeface.DEFAULT_BOLD
            textAlign = Paint.Align.CENTER
            textSize = when {
                label.length <= 1 -> w * 0.46f
                label.length == 2 -> w * 0.40f
                else -> w * 0.31f
            }
            setShadowLayer(w * 0.02f, 0f, 0f, Color.argb(160, 0, 0, 0))
        }
        val centerY = if (over) h * 0.45f else h * 0.57f
        val baseline = centerY + text.textSize * 0.35f
        c.drawText(label, w / 2, baseline, text)
        if (showUnit) {
            val unit = Paint(text).apply {
                typeface = Typeface.DEFAULT
                textSize = w * 0.12f
            }
            val unitY = if (over) baseline - text.textSize * 1.05f else baseline + unit.textSize * 1.3f
            c.drawText("km/h", w / 2, unitY, unit)
        }
    }
}
