package eu.clearcontacts.app.ui.photo

import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Rect
import android.os.SystemClock
import android.view.InputDevice
import android.view.MotionEvent
import android.view.accessibility.AccessibilityNodeInfo
import androidx.activity.compose.setContent
import androidx.annotation.StringRes
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import eu.clearcontacts.app.MainActivity
import eu.clearcontacts.app.R
import eu.clearcontacts.app.ui.theme.ClearContactsTheme
import kotlin.math.abs
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/** Real fingers on the crop screen. It is shown in place of the app's own screens and touches no contacts. */
@RunWith(AndroidJUnit4::class)
class CropScreenTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private lateinit var activity: MainActivity
    private var cropped: Rect4? = null
    private var zoom by mutableStateOf(Zoom())

    @Before
    fun show() {
        activity = instrumentation.startActivitySync(
            Intent(instrumentation.targetContext, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
        ) as MainActivity
        val image = Bitmap.createBitmap(1200, 1600, Bitmap.Config.ARGB_8888)
        instrumentation.runOnMainSync {
            activity.setContent { ClearContactsTheme { CropScreen(image, zoom, { zoom = it(zoom) }, enabled = true, onCancel = {}, onCrop = { cropped = it }) } }
        }
    }

    @After
    fun close() = instrumentation.runOnMainSync { activity.finish() }

    @Test
    fun withoutAnyGestureTheMiddleIsTaken() {
        assertEquals(Rect4(0, 200, 1200, 1400), apply())
    }

    @Test
    fun twoFingersZoomAndOneMoves() {
        val view = find(R.string.crop_image)
        val quarter = view.width() / 4f
        fingers(listOf(-quarter / 2 to 0f, quarter / 2 to 0f), listOf(-quarter to 0f, quarter to 0f))

        val zoomed = apply()
        val side = zoomed.right - zoomed.left
        // Not exactly half of it, because the first pixels only decide that it is a gesture.
        assertTrue("$zoomed", side in 580..760)
        assertEquals("still the middle", 600.0, (zoomed.left + zoomed.right) / 2.0, 20.0)
        assertEquals("still the middle", 800.0, (zoomed.top + zoomed.bottom) / 2.0, 20.0)

        fingers(listOf(0f to 0f), listOf(quarter to 0f))
        val moved = apply()
        assertEquals("the size stays", side, moved.right - moved.left)
        assertTrue("to the right shows more of the left: $moved", moved.left < zoomed.left - side / 8)
        assertTrue("$moved", abs(moved.top - zoomed.top) < 5)
    }

    private fun apply(): Rect4 {
        cropped = null
        val button = find(R.string.crop_apply)
        fingersAt(listOf(button.exactCenterX() to button.exactCenterY()), listOf(button.exactCenterX() to button.exactCenterY()), steps = 1)
        val end = SystemClock.uptimeMillis() + 5_000
        while (cropped == null) check(SystemClock.uptimeMillis() < end) { "Timed out" }.also { Thread.sleep(20) }
        return cropped!!
    }

    /** Fingers that go from one place to another, both from the middle of the image. */
    private fun fingers(from: List<Pair<Float, Float>>, to: List<Pair<Float, Float>>) {
        val view = find(R.string.crop_image)
        fun places(all: List<Pair<Float, Float>>) = all.map { (x, y) -> view.exactCenterX() + x to view.exactCenterY() + y }
        fingersAt(places(from), places(to), steps = 20)
    }

    private fun fingersAt(from: List<Pair<Float, Float>>, to: List<Pair<Float, Float>>, steps: Int) {
        val down = SystemClock.uptimeMillis()
        fun send(action: Int, places: List<Pair<Float, Float>>) {
            val ids = Array(places.size) { MotionEvent.PointerProperties().apply { id = it; toolType = MotionEvent.TOOL_TYPE_FINGER } }
            val coords = Array(places.size) { index -> MotionEvent.PointerCoords().apply { x = places[index].first; y = places[index].second; pressure = 1f; size = 1f } }
            val event = MotionEvent.obtain(down, SystemClock.uptimeMillis(), action, places.size, ids, coords, 0, 0, 1f, 1f, 0, 0, InputDevice.SOURCE_TOUCHSCREEN, 0)
            check(instrumentation.uiAutomation.injectInputEvent(event, true))
        }
        val second = 1 shl MotionEvent.ACTION_POINTER_INDEX_SHIFT
        send(MotionEvent.ACTION_DOWN, from.take(1))
        if (from.size > 1) send(MotionEvent.ACTION_POINTER_DOWN or second, from)
        for (step in 1..steps) {
            send(MotionEvent.ACTION_MOVE, from.zip(to) { a, b -> a.first + (b.first - a.first) * step / steps to a.second + (b.second - a.second) * step / steps })
            Thread.sleep(16)
        }
        if (to.size > 1) send(MotionEvent.ACTION_POINTER_UP or second, to)
        send(MotionEvent.ACTION_UP, to.take(1))
        Thread.sleep(300)
    }

    /** Where on the screen the text or description [label] is. */
    private fun find(@StringRes label: Int): Rect {
        val text = instrumentation.targetContext.getString(label)
        val end = SystemClock.uptimeMillis() + 5_000
        while (SystemClock.uptimeMillis() < end) {
            nodes(instrumentation.uiAutomation.rootInActiveWindow).firstOrNull { it.text?.toString() == text || it.contentDescription?.toString() == text }
                ?.let { return Rect().also(it::getBoundsInScreen) }
            Thread.sleep(50)
        }
        throw AssertionError("Not on the screen: $text")
    }

    private fun nodes(node: AccessibilityNodeInfo?): Sequence<AccessibilityNodeInfo> = sequence {
        if (node == null) return@sequence
        yield(node)
        for (index in 0 until node.childCount) yieldAll(nodes(node.getChild(index)))
    }
}