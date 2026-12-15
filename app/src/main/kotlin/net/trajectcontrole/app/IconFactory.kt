package net.trajectcontrole.app

import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import androidx.core.content.FileProvider
import java.io.File
import java.io.FileOutputStream

/**
 * Draws the arrow (see [ArrowArt]) with the deviation inside as PNG files and shares them with
 * OsmAnd through a FileProvider, since OsmAnd cannot load drawables from another app directly.
 * Each colour and number gets its own file, because OsmAnd caches images by their address.
 */
class IconFactory(private val context: Context) {
    private val uris = mutableMapOf<String, String>()

    /**
     * Square arrow picture, used for the left-panel widget icon and for the map marker at the
     * car's position (which Android Auto also draws).
     */
    fun arrowUri(over: Boolean, label: String): String =
        uri("${if (over) "over" else "under"}_${safe(label)}", 128, 128) { c, w, h ->
            // Leave a little air left and right so the square holds a slimmer arrow.
            c.translate(w * 0.1f, 0f)
            ArrowArt.draw(c, w * 0.8f, h, over, label, showUnit = false)
        }

    private fun safe(label: String) = label.replace(',', '_')

    private fun uri(name: String, width: Int, height: Int, draw: (Canvas, Float, Float) -> Unit): String = uris.getOrPut(name) {
        val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        draw(Canvas(bitmap), width.toFloat(), height.toFloat())
        val dir = File(context.cacheDir, "icons").apply { mkdirs() }
        val file = File(dir, "$VERSION$name.png")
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

    private companion object {
        /** Bump when the drawing changes, so OsmAnd does not keep an old picture from its cache. */
        const val VERSION = "v3_"
    }
}
