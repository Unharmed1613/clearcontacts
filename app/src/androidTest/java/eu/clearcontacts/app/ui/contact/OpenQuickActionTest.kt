package eu.clearcontacts.app.ui.contact

import android.content.ActivityNotFoundException
import android.content.ContextWrapper
import android.content.Intent
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/** No other app is opened here: the Intents end in the test. */
@RunWith(AndroidJUnit4::class)
class OpenQuickActionTest {
    private val started = mutableListOf<Intent>()

    private fun context(onStart: (Intent) -> Unit) =
        object : ContextWrapper(InstrumentationRegistry.getInstrumentation().targetContext) {
            override fun startActivity(intent: Intent) = onStart(intent)
        }

    @Test
    fun every_action_only_opens_the_other_app_with_the_target() {
        val context = context { started += it }

        QuickAction.entries.forEach { assertTrue(openQuickAction(context, it, "1 2")) }

        assertEquals(
            listOf(
                Intent.ACTION_DIAL to "tel:1%202",
                Intent.ACTION_SENDTO to "smsto:1%202",
                Intent.ACTION_SENDTO to "mailto:1%202",
                Intent.ACTION_VIEW to "geo:0,0?q=1%202",
            ),
            started.map { it.action to it.dataString },
        )
    }

    @Test
    fun a_missing_or_closed_app_is_reported() {
        assertFalse(openQuickAction(context { throw ActivityNotFoundException() }, QuickAction.ROUTE, "Bremen"))
        assertFalse(openQuickAction(context { throw SecurityException() }, QuickAction.ROUTE, "Bremen"))
    }
}
