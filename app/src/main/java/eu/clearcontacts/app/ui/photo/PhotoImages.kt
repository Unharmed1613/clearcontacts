package eu.clearcontacts.app.ui.photo

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ColorSpace
import android.graphics.Matrix
import androidx.exifinterface.media.ExifInterface
import eu.clearcontacts.app.data.logProblem
import java.io.ByteArrayOutputStream
import java.io.InputStream

private const val JPEG_QUALITY = 90

/**
 * The image that [open] gives, upright, on white if it is transparent, and small enough to work with;
 * null if it cannot be read. [open] is called several times.
 */
fun readImage(open: () -> InputStream?): Bitmap? = try {
    val options = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    open()?.use { BitmapFactory.decodeStream(it, null, options) }
    if (options.outWidth <= 0 || options.outHeight <= 0) {
        null
    } else {
        options.inSampleSize = sampleSize(options.outWidth, options.outHeight)
        options.inJustDecodeBounds = false
        // The finished JPEG is shown by other apps that may not know wide colors.
        options.inPreferredColorSpace = ColorSpace.get(ColorSpace.Named.SRGB)
        open()?.use { BitmapFactory.decodeStream(it, null, options) }?.let { onWhite(upright(it, open)) }
    }
} catch (e: Exception) {
    // The image comes from another app, which can fail in any way.
    logProblem("Reading an image failed", e)
    null
} catch (_: OutOfMemoryError) {
    null
}

/** [image] turned and mirrored as its file says. */
private fun upright(image: Bitmap, open: () -> InputStream?): Bitmap {
    val exif = open()?.use { ExifInterface(it) } ?: return image
    if (!exif.isFlipped && exif.rotationDegrees == 0) return image
    val matrix = Matrix().apply {
        // Mirrored first, that is how ExifInterface means its degrees.
        if (exif.isFlipped) postScale(-1f, 1f)
        postRotate(exif.rotationDegrees.toFloat())
    }
    return Bitmap.createBitmap(image, 0, 0, image.width, image.height, matrix, true)
}

private fun onWhite(image: Bitmap): Bitmap {
    if (!image.hasAlpha()) return image
    return Bitmap.createBitmap(image.width, image.height, Bitmap.Config.ARGB_8888).also {
        Canvas(it).apply {
            drawColor(Color.WHITE)
            drawBitmap(image, 0f, 0f, null)
        }
    }
}

/** The part [rect] of [image] as a contact photo; null if that does not work. */
fun cropToJpeg(image: Bitmap, rect: Rect4): ByteArray? = try {
    val target = outputSize(rect.right - rect.left)
    var photo = Bitmap.createBitmap(image, rect.left, rect.top, rect.right - rect.left, rect.bottom - rect.top)
    // In steps, because scaling skips pixels if it makes an image smaller than half.
    while (photo.width > target) {
        val side = maxOf(target, (photo.width + 1) / 2)
        photo = Bitmap.createScaledBitmap(photo, side, side, true)
    }
    val jpeg = ByteArrayOutputStream()
    if (photo.compress(Bitmap.CompressFormat.JPEG, JPEG_QUALITY, jpeg)) jpeg.toByteArray() else null
} catch (e: Exception) {
    logProblem("Cropping an image failed", e)
    null
} catch (_: OutOfMemoryError) {
    null
}
