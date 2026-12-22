package eu.clearcontacts.app

import android.Manifest
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.rule.GrantPermissionRule
import eu.clearcontacts.app.core.AccountRef
import eu.clearcontacts.app.core.Contact
import eu.clearcontacts.app.core.DataRow
import eu.clearcontacts.app.core.MimeTypes
import eu.clearcontacts.app.core.NameOrder
import eu.clearcontacts.app.core.withoutAccounts
import eu.clearcontacts.app.data.ContactReader
import eu.clearcontacts.app.data.ContactsState
import eu.clearcontacts.app.data.Settings
import java.io.ByteArrayOutputStream
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.filterIsInstance
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

private val LAST_NAMES = listOf(
    "Adam", "Ärger", "Albers", "Berg", "Beispiel", "Çelik", "Dorn", "Engel", "Fuchs", "Gärtner",
    "Hahn", "Igel", "Jung", "Klein", "Lang", "Müller", "Donaudampfschifffahrtsgesellschaftskapitänswitwe-Oberhausen",
    "Nagel", "Öztürk", "Peters", "Quast", "Richter", "Schulz", "Schmidt", "Tausend", "Ulrich", "Vogel", "Wolf", "Ypsilon", "3000",
)

/**
 * Not a test: prepares the emulator for screenshots by hand. Skipped unless asked for with
 * `am instrument -w -e class eu.clearcontacts.app.ListFixture -e fixture show|hideAll|remove …`.
 */
@RunWith(AndroidJUnit4::class)
class ListFixture {
    @get:Rule
    val permissions: GrantPermissionRule =
        GrantPermissionRule.grant(Manifest.permission.READ_CONTACTS, Manifest.permission.WRITE_CONTACTS)

    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val settings = Settings(context)
    private val device = AccountRef(null, null)

    @Test
    fun prepare() = runBlocking {
        val fixture = InstrumentationRegistry.getArguments().getString("fixture")
        assumeTrue(fixture != null)
        TestContacts.deleteAll()
        when (fixture) {
            // 30 Device contacts, every other Account hidden.
            "show" -> {
                createContacts()
                // All names start alike, so only the last names give different letters.
                settings.setSortOrder(NameOrder.LAST_FIRST)
                val accounts = accounts()
                settings.setHiddenAccounts((accounts - device).map { it.key }.toSet())
                val shown = contacts().withoutAccounts(settings.hiddenAccounts.first())
                assertTrue("Only test contacts may be visible", shown.size == 30 && shown.all { it.displayName!!.startsWith("ZZ Test") })
            }
            "hideAll" -> settings.setHiddenAccounts((accounts() + device).map { it.key }.toSet())
            "remove" -> {
                settings.setSortOrder(NameOrder.FIRST_LAST)
                // The others stay hidden.
                settings.setHiddenAccounts((accounts() - device).map { it.key }.toSet())
            }
            else -> error("Unknown fixture")
        }
    }

    private fun createContacts() {
        LAST_NAMES.forEachIndexed { index, lastName ->
            val rows = buildList {
                add(DataRow(0, MimeTypes.PHONE, mapOf(1 to "0151 ${23_450 + index}", 2 to "2")))
                if (index % 3 == 0) add(DataRow(0, MimeTypes.ORGANIZATION, mapOf(1 to "Messe Bremen")))
                if (index == 1) add(DataRow(0, MimeTypes.NOTE, mapOf(1 to "Zeile eins\n" + "lang ".repeat(60) + "Leuchtturm " + "lang ".repeat(60))))
                if (index == 2) add(DataRow(0, MimeTypes.PHOTO, emptyMap(), blob = photo()))
            }
            val id = TestContacts.create("ZZ Test $lastName", *rows.toTypedArray())
            if (index % 10 == 2) TestContacts.star(id)
        }
    }

    private fun photo(): ByteArray {
        val bitmap = Bitmap.createBitmap(400, 400, Bitmap.Config.ARGB_8888)
        Canvas(bitmap).apply {
            drawColor(Color.rgb(230, 160, 60))
            drawCircle(200f, 200f, 120f, Paint().apply { color = Color.rgb(40, 90, 120) })
        }
        return ByteArrayOutputStream().also { bitmap.compress(Bitmap.CompressFormat.JPEG, 90, it) }.toByteArray()
    }

    private suspend fun contacts(): List<Contact> {
        val scope = CoroutineScope(Job())
        val reader = ContactReader(context, scope)
        reader.refresh()
        return reader.state.filterIsInstance<ContactsState.Ready>().first().contacts.also { scope.cancel() }
    }

    private suspend fun accounts(): Set<AccountRef> = contacts().flatMap { it.raws }.map { it.account }.toSet()
}
