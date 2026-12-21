package net.trajectcontrole.app

import android.content.ContentValues
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.Paint
import android.location.Location
import android.media.ExifInterface
import android.media.MediaScannerConnection
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.abs

/**
 * Turns a photo from the phone's camera app into report evidence:
 * - scaled down to at most [MAX_SIDE] pixels and turned upright;
 * - a band at the bottom with what it shows, the GPS position, its accuracy and the time, so the
 *   moderator still sees them after GitHub strips the file's metadata;
 * - only GPS position and time written as EXIF data: everything else the camera app stored
 *   (phone model, settings, its own location) is dropped;
 * - saved in the gallery under Pictures/Average speed zone, and a copy kept in the app's cache
 *   ([sharedFile]) to attach to the report email.
 */
object ReportPhotos {
    const val ALBUM = "Average speed zone"
    private const val MAX_SIDE = 2048

    fun fileName(camera: Int?, timeMillis: Long): String {
        val stamp = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.ROOT).format(Date(timeMillis))
        return "TC_${stamp}_" + (camera?.let { "camera${it + 1}" } ?: "sign") + ".jpg"
    }

    /**
     * Processes [raw] and saves it in the gallery as [name]. Returns false when the photo could not
     * be read or saved. Runs on a background thread.
     */
    fun process(context: Context, raw: File, name: String, subject: String, location: Location?, timeMillis: Long): Boolean {
        val bitmap = decodeUpright(raw) ?: return false
        stamp(bitmap, subject, location, timeMillis)
        val out = File(raw.parentFile, name)
        out.outputStream().use { bitmap.compress(Bitmap.CompressFormat.JPEG, 88, it) }
        bitmap.recycle()
        writeExif(out, location, timeMillis)
        val saved = saveToGallery(context, out, name)
        raw.delete()
        return saved
    }

    /** The processed photo kept for attaching to the email, or null when the cache was cleared. */
    fun sharedFile(context: Context, name: String): File? =
        File(File(context.cacheDir, "photos"), name).takeIf { it.exists() }

    private fun decodeUpright(raw: File): Bitmap? {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(raw.path, bounds)
        if (bounds.outWidth <= 0) return null
        var sample = 1
        while (maxOf(bounds.outWidth, bounds.outHeight) / (sample * 2) >= MAX_SIDE) sample *= 2
        val decoded = BitmapFactory.decodeFile(raw.path, BitmapFactory.Options().apply { inSampleSize = sample })
            ?: return null
        val rotation = when (ExifInterface(raw.path).getAttributeInt(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL)) {
            ExifInterface.ORIENTATION_ROTATE_90 -> 90f
            ExifInterface.ORIENTATION_ROTATE_180 -> 180f
            ExifInterface.ORIENTATION_ROTATE_270 -> 270f
            else -> 0f
        }
        val scale = minOf(1f, MAX_SIDE.toFloat() / maxOf(decoded.width, decoded.height))
        val m = Matrix().apply {
            postScale(scale, scale)
            postRotate(rotation)
        }
        val upright = Bitmap.createBitmap(decoded, 0, 0, decoded.width, decoded.height, m, true)
        if (upright !== decoded) decoded.recycle()
        return if (upright.isMutable) upright else upright.copy(Bitmap.Config.ARGB_8888, true).also { upright.recycle() }
    }

    private fun stamp(bitmap: Bitmap, subject: String, location: Location?, timeMillis: Long) {
        val c = Canvas(bitmap)
        val text = maxOf(bitmap.width, bitmap.height) / 48f
        val band = text * 3.4f
        c.drawRect(0f, bitmap.height - band, bitmap.width.toFloat(), bitmap.height.toFloat(), Paint().apply {
            color = Color.argb(170, 0, 0, 0)
        })
        val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.WHITE
            textSize = text
        }
        val time = SimpleDateFormat("yyyy-MM-dd HH:mm:ss Z", Locale.ROOT).format(Date(timeMillis))
        val where = location?.let {
            String.format(Locale.ROOT, "%.6f, %.6f", it.latitude, it.longitude) +
                (if (it.hasAccuracy()) " ±${it.accuracy.toInt()} m" else "")
        } ?: "no GPS position"
        val pad = text * 0.6f
        c.drawText("Average speed zone report: $subject   $time", pad, bitmap.height - band + text * 1.3f, paint)
        c.drawText(where, pad, bitmap.height - band + text * 2.7f, paint)
    }

    private fun writeExif(file: File, location: Location?, timeMillis: Long) {
        val exif = ExifInterface(file.path)
        val date = SimpleDateFormat("yyyy:MM:dd HH:mm:ss", Locale.ROOT).format(Date(timeMillis))
        exif.setAttribute(ExifInterface.TAG_DATETIME, date)
        exif.setAttribute(ExifInterface.TAG_DATETIME_ORIGINAL, date)
        if (location != null) {
            exif.setAttribute(ExifInterface.TAG_GPS_LATITUDE, dms(location.latitude))
            exif.setAttribute(ExifInterface.TAG_GPS_LATITUDE_REF, if (location.latitude >= 0) "N" else "S")
            exif.setAttribute(ExifInterface.TAG_GPS_LONGITUDE, dms(location.longitude))
            exif.setAttribute(ExifInterface.TAG_GPS_LONGITUDE_REF, if (location.longitude >= 0) "E" else "W")
        }
        exif.saveAttributes()
    }

    /** Degrees as EXIF's "d/1,m/1,s/1000" rational triple. */
    private fun dms(value: Double): String {
        val v = abs(value)
        val d = v.toInt()
        val minutes = (v - d) * 60
        val m = minutes.toInt()
        val s = ((minutes - m) * 60 * 1000).toLong()
        return "$d/1,$m/1,$s/1000"
    }

    /** True when saving needs the storage permission (Android 9 and older). */
    val needsStoragePermission: Boolean get() = Build.VERSION.SDK_INT < 29

    private fun saveToGallery(context: Context, file: File, name: String): Boolean = try {
        if (Build.VERSION.SDK_INT >= 29) {
            val resolver = context.contentResolver
            val values = ContentValues().apply {
                put(MediaStore.Images.Media.DISPLAY_NAME, name)
                put(MediaStore.Images.Media.MIME_TYPE, "image/jpeg")
                put(MediaStore.Images.Media.RELATIVE_PATH, Environment.DIRECTORY_PICTURES + "/" + ALBUM)
                put(MediaStore.Images.Media.IS_PENDING, 1)
            }
            val uri = resolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values)!!
            resolver.openOutputStream(uri)!!.use { out -> file.inputStream().use { it.copyTo(out) } }
            values.clear()
            values.put(MediaStore.Images.Media.IS_PENDING, 0)
            resolver.update(uri, values, null, null)
        } else {
            @Suppress("DEPRECATION")
            val dir = File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_PICTURES), ALBUM)
            dir.mkdirs()
            val target = File(dir, name)
            file.copyTo(target, overwrite = true)
            MediaScannerConnection.scanFile(context, arrayOf(target.path), arrayOf("image/jpeg"), null)
        }
        true
    } catch (e: Exception) {
        false
    }
}
