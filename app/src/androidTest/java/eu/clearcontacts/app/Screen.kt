package eu.clearcontacts.app

import android.os.Bundle
import android.view.accessibility.AccessibilityNodeInfo
import androidx.test.platform.app.InstrumentationRegistry

/** What is on the screen of the phone right now, as TalkBack would find it. Names no texts it finds: they can belong to a person. */
object Screen {
    private val automation get() = InstrumentationRegistry.getInstrumentation().uiAutomation

    /** Waits until [text] is visible, also as the content of a field. */
    fun find(text: String) {
        val end = System.currentTimeMillis() + 10_000
        while (System.currentTimeMillis() < end) {
            if (nodes(automation.rootInActiveWindow).any { it.isVisibleToUser && it.text?.toString() == text }) return
            Thread.sleep(50)
        }
        throw AssertionError("Not on the screen: $text")
    }

    /** Puts [text] into the only field on the screen. */
    fun type(text: String) = act("a field", AccessibilityNodeInfo.ACTION_SET_TEXT, Bundle().apply { putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, text) }) {
        it.isEditable
    }

    /** Taps on the row or button with [text]. */
    fun tap(text: String) = act(text, AccessibilityNodeInfo.ACTION_CLICK) { node -> node.isClickable && !node.isEditable && nodes(node).any { it.text?.toString() == text } }

    private fun act(what: String, action: Int, arguments: Bundle? = null, accepts: (AccessibilityNodeInfo) -> Boolean) {
        val end = System.currentTimeMillis() + 10_000
        while (System.currentTimeMillis() < end) {
            if (nodes(automation.rootInActiveWindow).firstOrNull { it.isVisibleToUser && accepts(it) }?.performAction(action, arguments) == true) return
            Thread.sleep(50)
        }
        throw AssertionError("Not on the screen: $what")
    }

    private fun nodes(node: AccessibilityNodeInfo?): Sequence<AccessibilityNodeInfo> = sequence {
        if (node == null) return@sequence
        yield(node)
        for (index in 0 until node.childCount) yieldAll(nodes(node.getChild(index)))
    }
}
