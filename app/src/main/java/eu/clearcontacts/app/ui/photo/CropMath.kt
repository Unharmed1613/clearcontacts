package eu.clearcontacts.app.ui.photo

import kotlin.math.floor

/** A part of an image in its pixels; [right] and [bottom] are the first ones outside. */
data class Rect4(val left: Int, val top: Int, val right: Int, val bottom: Int)

/**
 * How an image lies in the square view it is cropped with. At [scale] 1 its shorter side fills the view;
 * [x] and [y] say how far its middle is from that of the view, as a share of the view's side. So it
 * stays the same when the view gets another size.
 */
data class Zoom(val scale: Float = 1f, val x: Float = 0f, val y: Float = 0f)

/** Large enough for Android, which keeps contact photos in no more than this. */
private const val MAX_OUTPUT = 720

/** What the thumbnail in lists needs; a crop of fewer pixels would show next to nothing. */
private const val MIN_CROP = 96f
private const val MAX_SCALE = 8f

/** Kept in memory uncompressed, 4 bytes each. */
private const val MAX_PIXELS = 8_000_000L

/** What every phone can draw in one piece. */
private const val MAX_SIDE = 4096

/**
 * The square of an image that a square [view] shows, if the image fills it with its shorter side, is then
 * enlarged by [scale] around its middle and moved by the offsets. All but the image's size is in pixels
 * of the view. Never leaves the image.
 */
fun cropRect(imageW: Int, imageH: Int, view: Int, scale: Float, offsetX: Float, offsetY: Float): Rect4 {
    val shorter = minOf(imageW, imageH)
    val zoom = if (scale > 1f) scale.toDouble() else 1.0
    val side = round(shorter / zoom).coerceIn(1, shorter)
    val imagePerView = shorter / (view.coerceAtLeast(1) * zoom)
    fun start(length: Int, offset: Float): Int {
        val moved = if (offset.isNaN()) 0.0 else offset * imagePerView
        return round((length - side) / 2.0 - moved).coerceIn(0, length - side)
    }
    val left = start(imageW, offsetX)
    val top = start(imageH, offsetY)
    return Rect4(left, top, left + side, top + side)
}

/** Unlike roundToInt also for what is no number. */
private fun round(value: Double): Int = floor(value + 0.5).toInt()

/** Moved and enlarged by the fingers, whose middle is [centerX] and [centerY] from that of the view. The view stays filled. */
fun Zoom.moved(imageW: Int, imageH: Int, panX: Float, panY: Float, factor: Float, centerX: Float = 0f, centerY: Float = 0f): Zoom {
    val shorter = minOf(imageW, imageH).toFloat()
    val newScale = (scale * factor).coerceIn(1f, (shorter / MIN_CROP).coerceIn(1f, MAX_SCALE))
    val grown = newScale / scale
    fun offset(old: Float, center: Float, pan: Float, length: Int): Float {
        val room = (length / shorter * newScale - 1f) / 2f
        // Adding 0 turns -0 into 0.
        return (center + (old - center) * grown + pan).coerceIn(-room, room) + 0f
    }
    return Zoom(newScale, offset(x, centerX, panX, imageW), offset(y, centerY, panY, imageH))
}

/** The side of the finished photo for a crop with the side [crop]. */
fun outputSize(crop: Int): Int = minOf(crop, MAX_OUTPUT)

/** By which power of two an image has to be read smaller to fit into memory and onto the screen. */
fun sampleSize(width: Int, height: Int): Int {
    var sample = 1
    while (maxOf(width, height) / sample > MAX_SIDE || (width / sample).toLong() * (height / sample) > MAX_PIXELS) sample *= 2
    return sample
}
