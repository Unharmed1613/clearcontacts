package eu.clearcontacts.app.ui.photo

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class CropMathTest {
    @Test
    fun `portrait without zoom gives the middle`() {
        assertEquals(Rect4(0, 500, 3000, 3500), cropRect(3000, 4000, view = 1000, scale = 1f, offsetX = 0f, offsetY = 0f))
    }

    @Test
    fun `landscape without zoom gives the middle`() {
        assertEquals(Rect4(500, 0, 3500, 3000), cropRect(4000, 3000, view = 1000, scale = 1f, offsetX = 0f, offsetY = 0f))
    }

    @Test
    fun `zoom makes the crop smaller around the middle`() {
        assertEquals(Rect4(250, 750, 750, 1250), cropRect(1000, 2000, view = 500, scale = 2f, offsetX = 0f, offsetY = 0f))
    }

    @Test
    fun `an image moved to the right shows more of its left`() {
        // One view pixel is one image pixel here.
        assertEquals(Rect4(150, 750, 650, 1250), cropRect(1000, 2000, view = 1000, scale = 2f, offsetX = 200f, offsetY = 0f))
    }

    @Test
    fun `the crop stays square and inside, however far it is moved`() {
        val offsets = listOf(0f, 1f, -333.3f, 1e6f, -1e6f, Float.MAX_VALUE, -Float.MAX_VALUE, Float.POSITIVE_INFINITY, Float.NEGATIVE_INFINITY, Float.NaN)
        val sizes = listOf(3000 to 4000, 4000 to 3000, 717 to 719, 1 to 1, 1 to 5000, 5000 to 3)
        for ((w, h) in sizes) for (scale in listOf(0f, 0.5f, 1f, 1.37f, 8f, 1e6f, Float.NaN)) for (x in offsets) for (y in offsets) for (view in listOf(0, 1, 1081)) {
            val rect = cropRect(w, h, view, scale, x, y)
            val case = "$w x $h, view $view, scale $scale, $x, $y: $rect"
            assertEquals(case, rect.right - rect.left, rect.bottom - rect.top)
            assertTrue(case, rect.right > rect.left && rect.left >= 0 && rect.top >= 0 && rect.right <= w && rect.bottom <= h)
        }
    }

    @Test
    fun `moving stops at the edge and does not have to be taken back`() {
        val moved = Zoom().moved(1000, 2000, panX = 5f, panY = 5f, factor = 1f)
        // The image is twice as high as the view, so half a view is left on each side.
        assertEquals(Zoom(1f, 0f, 0.5f), moved)
        assertEquals(Zoom(1f, 0f, 0.4f), moved.moved(1000, 2000, panX = 0f, panY = -0.1f, factor = 1f))
    }

    @Test
    fun `zooming keeps the point between the fingers`() {
        val zoomed = Zoom().moved(2000, 2000, panX = 0f, panY = 0f, factor = 2f, centerX = 0.25f, centerY = -0.25f)
        assertEquals(Zoom(2f, -0.25f, 0.25f), zoomed)
    }

    @Test
    fun `zoom stays between the whole width and a crop that still shows something`() {
        assertEquals(Zoom(), Zoom(2f, 0.5f, 0.5f).moved(2000, 2000, 0f, 0f, factor = 0.01f))
        assertEquals(8f, Zoom().moved(2000, 2000, 0f, 0f, factor = 100f).scale)
        assertEquals("a tiny image is not zoomed", Zoom(), Zoom().moved(50, 50, 0f, 0f, factor = 3f))
    }

    @Test
    fun `the photo has at most 720 pixels and is never enlarged`() {
        assertEquals(720, outputSize(3000))
        assertEquals(720, outputSize(720))
        assertEquals(719, outputSize(719))
        assertEquals(1, outputSize(1))
    }

    @Test
    fun `large images are read smaller`() {
        assertEquals("50 MP", 4, sampleSize(8160, 6120))
        assertEquals("200 MP", 8, sampleSize(16320, 12240))
        assertEquals("12 MP", 2, sampleSize(4032, 3024))
        assertEquals("no more detail than needed", 1, sampleSize(2000, 1500))
        assertEquals("a panorama is too long for the screen before it has too many pixels", 4, sampleSize(12000, 600))
    }
}
