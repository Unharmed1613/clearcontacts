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
import kotlin.math.abs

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

/** The part [rect] of [image] as a contact photo. */
fun cropToJpeg(image: Bitmap, rect: Rect4): ByteArray {
    val target = outputSize(rect.right - rect.left)
    var photo = Bitmap.createBitmap(image, rect.left, rect.top, rect.right - rect.left, rect.bottom - rect.top)
    // In steps, because scaling skips pixels if it makes an image smaller than half.
    while (photo.width > target) {
        val side = maxOf(target, (photo.width + 1) / 2)
        photo = Bitmap.createScaledBitmap(photo, side, side, true)
    }
    return ByteArrayOutputStream().also { photo.compress(Bitmap.CompressFormat.JPEG, JPEG_QUALITY, it) }.toByteArray()
}

/** Whether both files show the same picture, no matter how large or how often compressed. */
fun isSameImage(first: ByteArray, second: ByteArray): Boolean {
    val a = pixels(first) ?: return false
    val b = pixels(second) ?: return false
    val difference = a.indices.sumOf { index ->
        listOf<(Int) -> Int>(Color::red, Color::green, Color::blue).sumOf { abs(it(a[index]) - it(b[index])) }
    }
    return difference < a.size * 3 * MAX_DIFFERENCE
}

/** On average per color, of 255. */
private const val MAX_DIFFERENCE = 6
private const val COMPARED_SIDE = 16

/** The picture reduced to a few pixels. */
private fun pixels(file: ByteArray): IntArray? {
    var image = BitmapFactory.decodeByteArray(file, 0, file.size) ?: return null
    while (image.width > COMPARED_SIDE || image.height > COMPARED_SIDE) {
        image = Bitmap.createScaledBitmap(image, maxOf(COMPARED_SIDE, image.width / 2), maxOf(COMPARED_SIDE, image.height / 2), true)
    }
    if (image.width != COMPARED_SIDE || image.height != COMPARED_SIDE) image = Bitmap.createScaledBitmap(image, COMPARED_SIDE, COMPARED_SIDE, true)
    return IntArray(COMPARED_SIDE * COMPARED_SIDE).also { image.getPixels(it, 0, COMPARED_SIDE, 0, 0, COMPARED_SIDE, COMPARED_SIDE) }
}
