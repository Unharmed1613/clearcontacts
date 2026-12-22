package eu.clearcontacts.app

import android.Manifest
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import androidx.activity.compose.setContent
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.ui.Modifier
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.rule.GrantPermissionRule
import eu.clearcontacts.app.core.AccountRef
import eu.clearcontacts.app.core.Contact
import eu.clearcontacts.app.core.DataRow
import eu.clearcontacts.app.core.MimeTypes
import eu.clearcontacts.app.core.NameOrder
import eu.clearcontacts.app.core.RawContact
import eu.clearcontacts.app.core.VCards
import eu.clearcontacts.app.core.withoutAccounts
import eu.clearcontacts.app.data.AccountGoneException
import eu.clearcontacts.app.data.BulkEnd
import eu.clearcontacts.app.data.BulkResult
import eu.clearcontacts.app.data.ContactReader
import eu.clearcontacts.app.data.ContactsState
import eu.clearcontacts.app.data.Failure
import eu.clearcontacts.app.data.Reason
import eu.clearcontacts.app.data.RestoreState
import eu.clearcontacts.app.data.SafetyCopy
import eu.clearcontacts.app.data.Settings
import eu.clearcontacts.app.data.WriteResult
import eu.clearcontacts.app.ui.safety.finished
import eu.clearcontacts.app.ui.theme.ClearContactsTheme
import eu.clearcontacts.app.ui.theme.clearColors
import java.io.ByteArrayOutputStream
import java.io.File
import java.time.Instant
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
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
 * `am instrument -w -e class eu.clearcontacts.app.ListFixture -e fixture show|contact|hideAll|copies|restore|result|remove …`.
 */
@RunWith(AndroidJUnit4::class)
class ListFixture {
    @get:Rule
    val permissions: GrantPermissionRule =
        GrantPermissionRule.grant(Manifest.permission.READ_CONTACTS, Manifest.permission.WRITE_CONTACTS)

    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val app = context.applicationContext as ClearContactsApp
    private val settings = Settings(context)
    private val device = AccountRef(null, null)
    private val kept = File(context.filesDir, "zz-test-ids")

    @Test
    fun prepare() = runBlocking {
        val fixture = InstrumentationRegistry.getArguments().getString("fixture")
        assumeTrue(fixture != null)
        // Those of the last time, which was another run.
        TestContacts.deleteKept(kept)
        TestContacts.deleteAll()
        try {
            prepare(checkNotNull(fixture))
        } finally {
            if (fixture != "remove") TestContacts.keep(kept)
        }
    }

    private suspend fun prepare(fixture: String) {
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
            // A few Device contacts for the contact screen, every other Account hidden.
            "contact" -> {
                createDetailedContacts()
                settings.setHiddenAccounts((accounts() - device).map { it.key }.toSet())
                val shown = contacts().withoutAccounts(settings.hiddenAccounts.first())
                assertTrue("Only test contacts may be visible", shown.size == 5 && shown.all { it.displayName!!.startsWith("ZZ Test") })
            }
            "hideAll" -> settings.setHiddenAccounts((accounts() + device).map { it.key }.toSet())
            // One Safety copy for each reason, of which the oldest goes. They hold all contacts: "remove" them afterwards.
            "copies" -> Reason.entries.forEach { app.safetyCopies.create(it).getOrThrow() }
            // A Safety copy with one of each kind of difference. It holds test contacts only.
            "restore" -> {
                createDifferences()
                settings.setHiddenAccounts((accounts() - device).map { it.key }.toSet())
            }
            // Shows what the end of a restore looks like, for as long as it takes to look at it. Nothing is restored.
            "result" -> showResult()
            "remove" -> {
                File(context.filesDir, "safety").deleteRecursively()
                File(context.cacheDir, "shared").deleteRecursively()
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

    private fun createDetailedContacts() {
        TestContacts.create(
            "ZZ Test Alles",
            DataRow(0, MimeTypes.PHONE, mapOf(1 to "0151 23456", 2 to "2")),
            DataRow(0, MimeTypes.PHONE, mapOf(1 to "0151/23456", 2 to "3")),
            DataRow(0, MimeTypes.PHONE, mapOf(1 to "0421 98765", 2 to "0", 3 to "Werkstatt"), isPrimary = true),
            DataRow(0, MimeTypes.EMAIL, mapOf(1 to "zz.test@example.org", 2 to "1")),
            DataRow(0, MimeTypes.EMAIL, mapOf(1 to "zz.test+arbeit@example.com", 2 to "2")),
            DataRow(0, MimeTypes.ADDRESS, mapOf(1 to "Hauptstr. 1\n28195 Bremen", 2 to "1")),
            DataRow(0, MimeTypes.ORGANIZATION, mapOf(1 to "Messe Bremen", 4 to "Leitung")),
            DataRow(0, MimeTypes.WEBSITE, mapOf(1 to "https://example.org")),
            DataRow(0, MimeTypes.EVENT, mapOf(1 to "1985-05-03", 2 to "3")),
            DataRow(0, MimeTypes.EVENT, mapOf(1 to "--02-29", 2 to "1")),
            DataRow(0, MimeTypes.RELATION, mapOf(1 to "ZZ Test Kind", 2 to "3")),
            DataRow(0, MimeTypes.NOTE, mapOf(1 to "Erste Zeile\nZweite Zeile\n\n[clearcontacts]\nKundennummer: 12345\nKennengelernt: Messe Bremen")),
            DataRow(0, MimeTypes.PHOTO, emptyMap(), blob = photo()),
        )
        TestContacts.create(
            "ZZ Test Einzeln",
            DataRow(0, MimeTypes.PHONE, mapOf(1 to "+49 (421) 555-01", 2 to "2")),
            DataRow(0, MimeTypes.EMAIL, mapOf(1 to "zz.einzeln@example.org", 2 to "1")),
            DataRow(0, MimeTypes.ADDRESS, mapOf(1 to "Am Markt 21\n28195 Bremen", 2 to "2")),
        )
        TestContacts.create(
            "ZZ Test " + "Donaudampfschifffahrtsgesellschaftskapitänswitwe-Oberhausen ".repeat(4).trim(),
            // The longest note that was tested with Android.
            DataRow(0, MimeTypes.NOTE, mapOf(1 to "Anfang " + "lang ".repeat(79_997) + "Ende")),
        )
        TestContacts.create("ZZ Test Link A", DataRow(0, MimeTypes.PHONE, mapOf(1 to "0421 111", 2 to "2")))
        TestContacts.create("ZZ Test Link B", DataRow(0, MimeTypes.EMAIL, mapOf(1 to "zz.link@example.org", 2 to "2")))
    }

    private suspend fun createDifferences() {
        fun number(value: String, type: String = "2") = DataRow(0, MimeTypes.PHONE, mapOf(1 to value, 2 to type))
        fun note(text: String) = DataRow(0, MimeTypes.NOTE, mapOf(1 to text))
        suspend fun create(name: String, vararg rows: DataRow) = app.reader.load(TestContacts.create("ZZ Test $name", *rows)).contact!!.raws.single()
        fun RawContact.then(vararg rows: DataRow, name: String? = null, id: Long = this.id, account: AccountRef = this.account, starred: Boolean = this.starred) = copy(
            id = id, account = account, starred = starred,
            rows = listOf(if (name == null) this.rows.first { it.mimeType == MimeTypes.NAME } else DataRow(0, MimeTypes.NAME, mapOf(1 to "ZZ Test $name"))) + rows,
        )
        val long = "Treffpunkt am Leuchtturm, danach zum Hafen. ".repeat(12)
        val changed = create("Änne", number("0151 99999"), number("0421 777", "3"), note(long + "Neu"), DataRow(0, MimeTypes.PHOTO, emptyMap(), blob = photo()))
        val linked = listOf(create("Link A", number("0421 111")), create("Link B", number("0421 222")))
        val double = create("Doppelt", number("0421 333"))
        val cards = listOf(
            changed.then(number("0151 23456"), note(long + "Alt"), DataRow(0, MimeTypes.EMAIL, mapOf(1 to "zz.aenne@example.org", 2 to "1")), starred = true) to null,
            create("Carla", number("0421 444")).then(number("0421 444"), name = "Anna") to null,
            linked[0] to "1",
            linked[1] to "1",
            double.then(number("0421 333"), id = 900_001, account = AccountRef("zz@example.org", "com.example.zz")) to null,
            create("Unklar", note("Notiz heute")).then(note("Notiz damals"), id = 900_002) to null,
            changed.then(number("0421 555"), name = "Weg", id = 900_003) to null,
            changed.then(number("0421 666"), name = "Donaudampfschifffahrtsgesellschaftskapitänswitwe-Oberhausen", id = 900_004) to null,
        )
        val folder = File(context.filesDir, "safety").apply { mkdirs() }
        File(folder, "1-${System.currentTimeMillis()}-${Reason.MERGE}-${cards.size}.vcf").outputStream().use { out ->
            cards.forEach { (raw, link) -> VCards.write(listOf(raw), out, withMeta = true, linkGroup = { link }) }
        }
    }

    private suspend fun showResult() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val activity = instrumentation.startActivitySync(Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) as MainActivity
        val result = BulkResult(
            done = 12,
            failed = listOf(
                Failure("ZZ Test Änne", WriteResult.Conflict), Failure("ZZ Test Alt", WriteResult.Failed(AccountGoneException())),
                Failure("ZZ Test Gesperrt", WriteResult.DeviceLocked),
            ),
            withoutPhoto = listOf("ZZ Test Foto"), end = BulkEnd.Stopped, withoutLink = listOf("ZZ Test Link A"),
            linkedToo = listOf("ZZ Test Hans"), maybeLinked = listOf("ZZ Test Emma", "ZZ Test Emil"),
        )
        val state = RestoreState.Finished(SafetyCopy(File("none"), Instant.now(), Reason.MERGE, 1), total = 20, Result.success(result))
        instrumentation.runOnMainSync {
            activity.setContent {
                ClearContactsTheme { LazyColumn(Modifier.fillMaxSize().background(clearColors.page).safeDrawingPadding()) { finished(state, onDone = {}) } }
            }
        }
        delay(InstrumentationRegistry.getArguments().getString("millis")?.toLong() ?: 15_000)
        instrumentation.runOnMainSync { activity.finish() }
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
