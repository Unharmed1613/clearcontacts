package eu.clearcontacts.app.ui.photo

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import androidx.exifinterface.media.ExifInterface
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.io.ByteArrayOutputStream
import java.io.DataOutputStream
import java.io.File
import java.io.IOException
import java.util.zip.CRC32
import java.util.zip.DeflaterOutputStream
import kotlin.math.abs
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/** Reading and cropping images; touches no contacts. */
@RunWith(AndroidJUnit4::class)
class PhotoImagesTest {
    private val file = File(InstrumentationRegistry.getInstrumentation().targetContext.cacheDir, "zz-test-image")

    @After
    fun tearDown() {
        file.delete()
    }

    /** Where the stored corners A (first row, first column) and B (first row, last column) belong, by the definition of the tag. */
    private val corners = mapOf(
        1 to ("top left" to "top right"),
        2 to ("top right" to "top left"),
        3 to ("bottom right" to "bottom left"),
        4 to ("bottom left" to "bottom right"),
        5 to ("top left" to "bottom left"),
        6 to ("top right" to "bottom right"),
        7 to ("bottom right" to "top right"),
        8 to ("bottom left" to "top left"),
    )

    @Test
    fun everyExifOrientationIsTurnedUpright() {
        corners.forEach { (orientation, expected) ->
            file.writeBytes(encoded(fourColors(400, 200), Bitmap.CompressFormat.JPEG))
            ExifInterface(file).run {
                setAttribute(ExifInterface.TAG_ORIENTATION, orientation.toString())
                saveAttributes()
            }

            val image = readImage { file.inputStream() }!!

            val case = "orientation $orientation"
            assertEquals(case, if (orientation < 5) 400 to 200 else 200 to 400, image.width to image.height)
            val places = mapOf(
                "top left" to image.getPixel(20, 20),
                "top right" to image.getPixel(image.width - 20, 20),
                "bottom left" to image.getPixel(20, image.height - 20),
                "bottom right" to image.getPixel(image.width - 20, image.height - 20),
            )
            assertColor(case, Color.RED, places.getValue(expected.first))
            assertColor(case, Color.GREEN, places.getValue(expected.second))
        }
    }

    @Test
    fun aHugeImageIsReadSmaller() {
        file.writeBytes(emptyPng(8160, 6120))

        val image = readImage { file.inputStream() }!!

        assertEquals(2040 to 1530, image.width to image.height)
    }

    @Test
    fun transparencyBecomesWhite() {
        val image = Bitmap.createBitmap(100, 100, Bitmap.Config.ARGB_8888)
        Canvas(image).drawRect(0f, 0f, 50f, 100f, Paint().apply { color = Color.BLUE })
        file.writeBytes(encoded(image, Bitmap.CompressFormat.PNG))

        val photo = decode(cropToJpeg(readImage { file.inputStream() }!!, Rect4(0, 0, 100, 100)))

        assertColor("transparent", Color.WHITE, photo.getPixel(75, 50))
        assertColor("opaque", Color.BLUE, photo.getPixel(25, 50))
    }

    @Test
    fun whatIsNoImageIsRefusedWithoutACrash() {
        val jpeg = encoded(fourColors(400, 200), Bitmap.CompressFormat.JPEG)
        listOf(ByteArray(0), byteArrayOf(1, 2, 3), "Text".toByteArray(), jpeg.copyOf(20)).forEach { bytes ->
            assertNull(readImage { bytes.inputStream() })
        }
        assertNull(readImage { null })
        assertNull(readImage { throw IOException("gone") })
        assertNull(readImage { throw SecurityException("refused") })
        assertNull(readImage { throw IllegalStateException("broken app") })
    }

    @Test
    fun theFinishedPhotoIsSmallEnoughAndNeverEnlarged() {
        val image = fourColors(2000, 1500)
        assertEquals(720 to 720, decode(cropToJpeg(image, Rect4(250, 0, 1750, 1500))).run { width to height })
        assertEquals(300 to 300, decode(cropToJpeg(image, Rect4(0, 0, 300, 300))).run { width to height })
        assertEquals(1 to 1, decode(cropToJpeg(image, Rect4(1999, 1499, 2000, 1500))).run { width to height })
    }

    @Test
    fun onlyTheCropIsInThePhoto() {
        val photo = decode(cropToJpeg(fourColors(2000, 1500), Rect4(0, 0, 700, 700)))
        listOf(5 to 5, 694 to 5, 5 to 694, 694 to 694).forEach { (x, y) -> assertColor("$x, $y", Color.RED, photo.getPixel(x, y)) }
    }

    @Test
    fun theSameImageIsRecognizedInAnotherSize() {
        val large = encoded(fourColors(720, 720), Bitmap.CompressFormat.JPEG)
        val small = encoded(Bitmap.createScaledBitmap(decode(large), 96, 96, true), Bitmap.CompressFormat.JPEG)
        assertTrue(isSameImage(large, small))
        val other = Bitmap.createBitmap(720, 720, Bitmap.Config.ARGB_8888).apply { eraseColor(Color.GRAY) }
        assertFalse(isSameImage(large, encoded(other, Bitmap.CompressFormat.JPEG)))
        assertFalse(isSameImage(large, byteArrayOf(1)))
    }

    /** Red, green, yellow and blue quarters. */
    private fun fourColors(width: Int, height: Int): Bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888).also {
        val canvas = Canvas(it)
        fun quarter(x: Int, y: Int, color: Int) =
            canvas.drawRect(x * width / 2f, y * height / 2f, (x + 1) * width / 2f, (y + 1) * height / 2f, Paint().apply { this.color = color })
        quarter(0, 0, Color.RED)
        quarter(1, 0, Color.GREEN)
        quarter(0, 1, Color.YELLOW)
        quarter(1, 1, Color.BLUE)
    }

    private fun encoded(image: Bitmap, format: Bitmap.CompressFormat) = ByteArrayOutputStream().also { image.compress(format, 95, it) }.toByteArray()
    private fun decode(bytes: ByteArray): Bitmap = BitmapFactory.decodeByteArray(bytes, 0, bytes.size)

    private fun assertColor(case: String, expected: Int, actual: Int) {
        val close = listOf<(Int) -> Int>(Color::red, Color::green, Color::blue).all { abs(it(expected) - it(actual)) < 24 }
        assertTrue("$case: ${Integer.toHexString(actual)}", close)
    }

    /** A black PNG with one bit per pixel, because the test could not hold such an image in memory. */
    private fun emptyPng(width: Int, height: Int): ByteArray {
        val out = ByteArrayOutputStream().apply { write(byteArrayOf(-119, 80, 78, 71, 13, 10, 26, 10)) }
        fun chunk(type: String, data: ByteArray) = DataOutputStream(out).run {
            writeInt(data.size)
            val content = type.toByteArray() + data
            write(content)
            writeInt(CRC32().apply { update(content) }.value.toInt())
        }
        val header = ByteArrayOutputStream().also { DataOutputStream(it).run { writeInt(width); writeInt(height); write(byteArrayOf(1, 0, 0, 0, 0)) } }
        chunk("IHDR", header.toByteArray())
        val rows = ByteArrayOutputStream()
        DeflaterOutputStream(rows).use { deflater -> repeat(height) { deflater.write(ByteArray(1 + (width + 7) / 8)) } }
        chunk("IDAT", rows.toByteArray())
        chunk("IEND", ByteArray(0))
        return out.toByteArray()
    }
}
