package net.trajectcontrole.app

import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import androidx.core.content.FileProvider
import java.io.File
import java.io.FileOutputStream
import net.trajectcontrole.engine.AdviceIcon

/**
 * Draws the widget icons (advice arrows and a speed-limit ring) as PNG files and shares them with
 * OsmAnd through a FileProvider, since OsmAnd cannot load drawables from another app directly.
 */
class IconFactory(private val context: Context) {
    private val uris = mutableMapOf<String, String>()

    fun adviceIconUri(icon: AdviceIcon): String = uri("advice_${icon.name.lowercase()}") { c, s -> drawAdvice(c, s, icon) }

    fun limitIconUri(): String = uri("limit") { c, s -> drawLimit(c, s) }

    private fun uri(name: String, draw: (Canvas, Float) -> Unit): String = uris.getOrPut(name) {
        val size = 96
        val bitmap = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
        draw(Canvas(bitmap), size.toFloat())
        val dir = File(context.cacheDir, "icons").apply { mkdirs() }
        val file = File(dir, "$name.png")
        FileOutputStream(file).use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
        val uri = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", file)
        for (pkg in OsmAndBridge.OSMAND_PACKAGES) {
            try {
                context.grantUriPermission(pkg, uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
            } catch (_: Exception) {
                // That OsmAnd variant is not installed.
            }
        }
        uri.toString()
    }

    private fun drawAdvice(c: Canvas, s: Float, icon: AdviceIcon) {
        val p = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
        when (icon) {
            AdviceIcon.UP -> {
                p.color = Color.rgb(46, 125, 50)
                c.drawPath(triangle(s, up = true), p)
            }
            AdviceIcon.DOWN -> {
                p.color = Color.rgb(198, 40, 40)
                c.drawPath(triangle(s, up = false), p)
            }
            AdviceIcon.HOLD -> {
                p.color = Color.rgb(249, 168, 37)
                c.drawCircle(s / 2, s / 2, s * 0.3f, p)
            }
            AdviceIcon.NONE -> {
                p.color = Color.GRAY
                p.style = Paint.Style.STROKE
                p.strokeWidth = s * 0.08f
                c.drawLine(s * 0.25f, s / 2, s * 0.75f, s / 2, p)
            }
        }
    }

    private fun triangle(s: Float, up: Boolean) = Path().apply {
        val top = s * 0.15f
        val bottom = s * 0.85f
        if (up) {
            moveTo(s / 2, top); lineTo(s * 0.9f, bottom); lineTo(s * 0.1f, bottom)
        } else {
            moveTo(s / 2, bottom); lineTo(s * 0.9f, top); lineTo(s * 0.1f, top)
        }
        close()
    }

    private fun drawLimit(c: Canvas, s: Float) {
        val p = Paint(Paint.ANTI_ALIAS_FLAG)
        p.color = Color.WHITE
        c.drawCircle(s / 2, s / 2, s * 0.45f, p)
        p.color = Color.rgb(211, 47, 47)
        p.style = Paint.Style.STROKE
        p.strokeWidth = s * 0.12f
        c.drawCircle(s / 2, s / 2, s * 0.39f, p)
    }
}
