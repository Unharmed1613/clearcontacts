package eu.clearcontacts.app.ui.edit

import android.Manifest
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.net.Uri
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.rule.GrantPermissionRule
import eu.clearcontacts.app.ClearContactsApp
import eu.clearcontacts.app.R
import eu.clearcontacts.app.TestContacts
import eu.clearcontacts.app.contact
import eu.clearcontacts.app.core.AccountRef
import eu.clearcontacts.app.core.EditForm
import eu.clearcontacts.app.core.FormField
import eu.clearcontacts.app.core.MimeTypes
import eu.clearcontacts.app.core.Overlap
import eu.clearcontacts.app.core.RawContact
import eu.clearcontacts.app.core.photoWrite
import eu.clearcontacts.app.core.shownPhoto
import eu.clearcontacts.app.data.WriteResult
import eu.clearcontacts.app.ui.photo.PhotoInput
import eu.clearcontacts.app.ui.photo.PhotoNote
import eu.clearcontacts.app.ui.photo.Rect4
import eu.clearcontacts.app.ui.photo.Zoom
import java.io.ByteArrayOutputStream
import java.io.File
import kotlin.math.abs
import kotlin.random.Random
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** What Android passes to another process at once, in bytes; a letter of a text takes two. */
private const val TRANSACTION = 1024 * 1024

/** The photo in the form against Android's real contacts. Works on "ZZ Test" contacts in the Device account only. */
@RunWith(AndroidJUnit4::class)
class EditPhotoTest {
    @get:Rule
    val permissions: GrantPermissionRule =
        GrantPermissionRule.grant(Manifest.permission.READ_CONTACTS, Manifest.permission.WRITE_CONTACTS)

    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val app = instrumentation.targetContext.applicationContext as ClearContactsApp
    private val device = AccountRef(null, null)
    private val image = File(app.cacheDir, "zz-test-image")
    private var chosenBefore: AccountRef? = null

    @Before
    fun prepare() {
        TestContacts.deleteAll()
        chosenBefore = runBlocking { app.settings.newContactAccount.first() }
    }

    @After
    fun tearDown() {
        image.delete()
        TestContacts.deleteAll()
        runBlocking { app.settings.setNewContactAccount(chosenBefore) }
    }

    // --- Saving and undo ---

    @Test
    fun aNewContactGetsItsPhoto() {
        val form = main { EditViewModel(app, null) }.also { waitFor { it.state.form != null } }
        main { form.chooseAccount(device) }
        form.choose(Color.RED)
        main { form.save() }
        assertEquals("a photo alone is no contact", SaveProblem.EMPTY, form.state.problem)

        form.edit { it.copy(firstName = "ZZ Test Foto") }
        val contact = (form.saved() as SaveOutcome.Created).contact!!

        assertColor(Color.RED, contact.raws.single())
        assertEquals(1, TestContacts.count())
    }

    @Test
    fun aFirstPhotoAndItsUndo() {
        val before = create("ZZ Test Erstes")
        val form = open(before.id)
        assertFalse(form.photo.isShown)
        form.choose(Color.RED)
        assertEquals(Leaving.ASK, main { form.leaving() })

        val undo = (form.saved() as SaveOutcome.Changed).undo!!
        assertColor(Color.RED, raw(before.id))
        assertEquals(720, fullPhoto(raw(before.id)).width)

        undo.runs()
        assertEquals(before.rows, raw(before.id).rows)
    }

    @Test
    fun aReplacedPhotoComesBackInFullSizeTogetherWithTheText() {
        val before = withPhoto("ZZ Test Ersetzt", Color.RED)
        val form = open(before.id)
        form.choose(Color.BLUE)
        form.edit { it.copy(company = "Messe") }

        val undo = (form.saved() as SaveOutcome.Changed).undo!!
        assertColor(Color.BLUE, raw(before.id))
        assertEquals("Messe", raw(before.id).company)

        undo.runs()
        assertColor(Color.RED, raw(before.id))
        assertEquals("not only the thumbnail", 720, fullPhoto(raw(before.id)).width)
        assertNull(raw(before.id).company)
    }

    @Test
    fun aRemovedPhotoComesBackInFullSize() {
        val before = withPhoto("ZZ Test Entfernt", Color.RED)
        val form = open(before.id)
        main { form.photo.remove() }

        val undo = (form.saved() as SaveOutcome.Changed).undo!!
        assertNull(raw(before.id).shownPhoto)

        undo.runs()
        assertColor(Color.RED, raw(before.id))
        assertEquals(720, fullPhoto(raw(before.id)).width)
    }

    @Test
    fun anUntouchedPhotoIsNotWrittenAgain() {
        val before = withPhoto("ZZ Test Unberührt", Color.RED)
        val photo = before.shownPhoto
        val bytes = runBlocking { app.reader.fullPhoto(before) }
        val form = open(before.id)
        form.edit { it.copy(company = "Messe") }

        val undo = (form.saved() as SaveOutcome.Changed).undo!!
        assertEquals(photo, raw(before.id).shownPhoto)
        undo.runs()

        assertEquals("the same file as before", photo, raw(before.id).shownPhoto)
        assertArrayEquals(bytes, runBlocking { app.reader.fullPhoto(raw(before.id)) })
    }

    // --- Changes elsewhere ---

    @Test
    fun aPhotoChangedElsewhereIsNotReplacedUnseen() {
        val before = withPhoto("ZZ Test Konflikt", Color.RED)
        val form = open(before.id)
        form.choose(Color.BLUE)
        store(before.id, Color.GREEN)

        main { form.save() }
        waitFor { form.state.conflict }
        assertColor(Color.GREEN, raw(before.id))

        main { form.keepEditing() }
        waitFor { !form.state.saving }
        assertEquals(listOf(Overlap(FormField.PHOTO, app.getString(R.string.photo_replaced))), form.state.overlaps)
        assertTrue("the input stays", form.photo.input is PhotoInput.New)

        val undo = (form.saved() as SaveOutcome.Changed).undo!!
        assertColor(Color.BLUE, raw(before.id))
        undo.runs()
        assertColor(Color.GREEN, raw(before.id))
    }

    @Test
    fun removingAPhotoThatWasReplacedElsewhereAsksFirst() {
        val before = withPhoto("ZZ Test Konflikt", Color.RED)
        val form = open(before.id)
        main { form.photo.remove() }
        store(before.id, Color.GREEN)

        main { form.save() }
        waitFor { form.state.conflict }
        assertColor(Color.GREEN, raw(before.id))

        main { form.reload() }
        waitFor { !form.state.saving }
        assertEquals(PhotoInput.Unchanged, form.photo.input)
        assertTrue(form.photo.isShown)
    }

    @Test
    fun anUntouchedPhotoChangedElsewhereStaysAsItIsThere() {
        val before = withPhoto("ZZ Test Fremd", Color.RED)
        val form = open(before.id)
        form.edit { it.copy(company = "Messe") }
        store(before.id, Color.GREEN)

        assertTrue(form.saved() is SaveOutcome.Changed)

        assertColor(Color.GREEN, raw(before.id))
        assertEquals("Messe", raw(before.id).company)
    }

    // --- All or nothing ---

    @Test
    fun aDetailedPhotoIsSavedTogetherWithALongNote() {
        val before = create("ZZ Test Detail")
        val form = open(before.id)
        form.chooseNoise()
        // Together a little more than one transaction can hold.
        val note = longNote((TRANSACTION - (form.photo.input as PhotoInput.New).jpeg.size) / 2 + 20_000)
        form.edit { it.copy(note = note) }

        val undo = (form.saved() as SaveOutcome.Changed).undo!!

        assertTrue(note == raw(before.id).note)
        assertEquals(720, fullPhoto(raw(before.id)).width)
        undo.runs()
        assertEquals(before.rows, raw(before.id).rows)
    }

    @Test
    fun aNoteThatLeavesNoRoomForThePhotoSavesNeither() {
        val before = withPhoto("ZZ Test Zu Viel", Color.RED)
        val form = open(before.id)
        form.chooseNoise()
        val photo = form.photo.input
        // Android would take this note alone.
        val note = longNote(490_000)
        form.edit { it.copy(note = note, company = "Messe") }

        main { form.save() }
        waitFor { form.state.problem != null || form.state.outcome != null }

        assertEquals(SaveProblem.FAILED, form.state.problem)
        assertFalse(form.state.saving)
        assertTrue(before == raw(before.id))
        assertTrue("the input is still there", form.state.form!!.note == note && form.state.form!!.company == "Messe")
        assertTrue(form.photo.input === photo)
    }

    // --- Choosing ---

    @Test
    fun aNewPhotoCanBeDroppedForThePreviousOne() {
        val before = withPhoto("ZZ Test Bisheriges", Color.RED)
        val form = open(before.id)
        assertFalse(form.photo.canKeepStored)
        form.choose(Color.BLUE)
        assertTrue(form.photo.canKeepStored)

        main { form.photo.keepStored() }

        assertEquals(PhotoInput.Unchanged, form.photo.input)
        assertTrue(form.photo.isShown)
        assertEquals(Leaving.GO, main { form.leaving() })
        assertEquals(SaveOutcome.Unchanged, form.saved())
        assertEquals(before, raw(before.id))
    }

    @Test
    fun withoutAStoredPhotoThereIsNoneToKeep() {
        val form = open(create("ZZ Test Keines").id)
        form.choose(Color.BLUE)
        assertFalse(form.photo.canKeepStored)
    }

    @Test
    fun everyImageStartsWithoutZoom() {
        val form = open(create("ZZ Test Zoom").id)
        image.writeBytes(jpeg(Color.RED))
        repeat(2) {
            main { form.photo.onChosen(Uri.fromFile(image)) }
            waitFor { form.photo.cropping != null }
            assertEquals(Zoom(), form.photo.zoom)
            main { form.photo.changeZoom { Zoom(3f, 0.5f, 0.5f) } }
            assertEquals(Zoom(3f, 0.5f, 0.5f), form.photo.zoom)
            main { form.photo.cancelCrop() }
        }
    }

    @Test
    fun aCropThatFailsLeavesTheFormAsItIs() {
        val before = withPhoto("ZZ Test Zuschnitt", Color.RED)
        val form = open(before.id)
        form.edit { it.copy(company = "Messe") }
        image.writeBytes(jpeg(Color.BLUE))
        main { form.photo.onChosen(Uri.fromFile(image)) }
        waitFor { form.photo.cropping != null }

        // More than there is, so Android throws.
        main { form.photo.crop(Rect4(0, 0, 9_000, 9_000)) }
        waitFor { !form.photo.isBusy }

        assertEquals(PhotoNote.UNREADABLE, form.photo.note)
        assertEquals(PhotoInput.Unchanged, form.photo.input)
        assertEquals("Messe", form.state.form!!.company)
        assertTrue(form.saved() is SaveOutcome.Changed)
        assertColor(Color.RED, raw(before.id))
    }


    @Test
    fun whatGivesNoPhotoLeavesTheFormAsItIs() {
        val before = withPhoto("ZZ Test Kein Bild", Color.RED)
        val form = open(before.id)
        fun expect(note: PhotoNote) {
            waitFor { !form.photo.isWorking }
            assertEquals(note, form.photo.note)
            assertNull(form.photo.cropping)
            assertEquals(PhotoInput.Unchanged, form.photo.input)
        }

        main { form.photo.onChosen(null) }
        expect(PhotoNote.NOTHING_CHOSEN)
        image.writeText("no image")
        main { form.photo.onChosen(Uri.fromFile(image)) }
        expect(PhotoNote.UNREADABLE)
        main { form.photo.onChosen(Uri.parse("content://eu.clearcontacts.none/1")) }
        expect(PhotoNote.UNREADABLE)

        main { form.photo.fileForCamera() }
        assertEquals(1, cameraFiles())
        main { form.photo.onTaken(false) }
        expect(PhotoNote.NOTHING_CHOSEN)
        main { form.photo.fileForCamera() }
        // The camera app says it is done, but has written nothing.
        main { form.photo.onTaken(true) }
        expect(PhotoNote.CAMERA_FAILED)
        main { form.photo.fileForCamera() }
        main { form.photo.onNoApp(PhotoNote.NO_CAMERA) }
        expect(PhotoNote.NO_CAMERA)
        waitFor { cameraFiles() == 0 }

        assertEquals(SaveOutcome.Unchanged, form.saved())
        assertEquals(before, raw(before.id))
    }

    @Test
    fun aPhotoFromTheCameraIsTakenOverAndItsFileDeleted() {
        val form = open(create("ZZ Test Kamera").id)
        val uri = main { form.photo.fileForCamera() }!!
        app.contentResolver.openOutputStream(uri, "w")!!.use { it.write(jpeg(Color.RED)) }

        main { form.photo.onTaken(true) }
        waitFor { form.photo.cropping != null }

        waitFor { cameraFiles() == 0 }
        main { form.photo.cancelCrop() }
        assertEquals(PhotoInput.Unchanged, form.photo.input)
    }

    /** As after Android has ended the app behind the camera. */
    @Test
    fun aPhotoForAFormThatIsGoneGoesNowhere() {
        val file = app.photoFiles.create()!!
        file.writeBytes(jpeg(Color.RED))
        val form = open(create("ZZ Test Andere").id)

        main { form.photo.onTaken(true) }

        assertEquals(PhotoNote.CAMERA_FAILED, form.photo.note)
        assertNull(form.photo.cropping)
        assertEquals(0, cameraFiles())
    }

    @Test
    fun nothingIsSavedWhileAPhotoIsBeingCropped() {
        val before = create("ZZ Test Mitten")
        val form = open(before.id)
        form.edit { it.copy(company = "Messe") }
        image.writeBytes(jpeg(Color.RED))
        main { form.photo.onChosen(Uri.fromFile(image)) }
        waitFor { form.photo.cropping != null }

        main { form.save() }

        assertFalse(form.state.saving)
        assertEquals(before, raw(before.id))
    }

    // --- Helpers ---

    private fun cameraFiles(): Int = File(app.cacheDir, "photos").listFiles().orEmpty().size

    private fun open(rawId: Long): EditViewModel =
        main { EditViewModel(app, rawId) }.also { waitFor { it.state.form != null } }

    /** Chooses an image of one [color] and keeps its middle. */
    private fun EditViewModel.choose(color: Int) {
        image.writeBytes(jpeg(color))
        main { photo.onChosen(Uri.fromFile(image)) }
        waitFor { photo.cropping != null }
        main { photo.crop(Rect4(100, 0, 900, 800)) }
        waitFor { photo.input is PhotoInput.New && !photo.isBusy }
    }

    /** Chooses an image that JPEG cannot make small. */
    private fun EditViewModel.chooseNoise() {
        val random = Random(1)
        val noise = Bitmap.createBitmap(IntArray(720 * 720) { random.nextInt() or 0xFF000000.toInt() }, 720, 720, Bitmap.Config.ARGB_8888)
        image.outputStream().use { noise.compress(Bitmap.CompressFormat.PNG, 100, it) }
        main { photo.onChosen(Uri.fromFile(image)) }
        waitFor { photo.cropping != null }
        main { photo.crop(Rect4(0, 0, 720, 720)) }
        waitFor { photo.input is PhotoInput.New && !photo.isBusy }
    }

    private fun longNote(length: Int) = "Zeile ".repeat(length / 6 + 1).take(length - 1) + "."

    private fun EditViewModel.edit(change: (EditForm) -> EditForm) = main { update(change) }

    private fun EditViewModel.saved(): SaveOutcome {
        main { save() }
        waitFor { state.outcome != null }
        return state.outcome!!
    }

    private fun EditUndo.runs() = assertEquals(R.string.undone, runBlocking { run(app.writer) })

    private fun <T> main(block: () -> T): T {
        var result: Result<T>? = null
        instrumentation.runOnMainSync { result = runCatching(block) }
        return result!!.getOrThrow()
    }

    private fun waitFor(condition: () -> Boolean) {
        val end = System.currentTimeMillis() + 15_000
        while (!main(condition)) {
            check(System.currentTimeMillis() < end) { "Timed out" }
            Thread.sleep(20)
        }
    }

    private fun create(name: String): RawContact = runBlocking { app.reader.load(TestContacts.create(name)).contact }!!.raws.single()

    private fun withPhoto(name: String, color: Int): RawContact = create(name).also { store(it.id, color) }.let { raw(it.id) }

    private fun store(rawId: Long, color: Int) {
        val square = Bitmap.createScaledBitmap(bitmap(color), 720, 720, true)
        val raw = raw(rawId)
        assertTrue(runBlocking { app.writer.update(raw, listOf(raw.photoWrite(encoded(square)))) } is WriteResult.Done)
    }

    private fun raw(rawId: Long): RawContact = runBlocking { app.reader.loadByRaw(rawId).contact!!.raws.single { it.id == rawId } }

    private val RawContact.company get() = rows.firstOrNull { it.mimeType == MimeTypes.ORGANIZATION }?.values?.get(1)
    private val RawContact.note get() = rows.single { it.mimeType == MimeTypes.NOTE }.values[1]

    private fun fullPhoto(raw: RawContact): Bitmap = runBlocking { app.reader.fullPhoto(raw) }!!.let { BitmapFactory.decodeByteArray(it, 0, it.size) }

    private fun assertColor(expected: Int, raw: RawContact) {
        val pixel = fullPhoto(raw).let { it.getPixel(it.width / 2, it.height / 2) }
        val close = listOf<(Int) -> Int>(Color::red, Color::green, Color::blue).all { abs(it(expected) - it(pixel)) < 24 }
        assertTrue("Color ${Integer.toHexString(pixel)}", close)
    }

    private fun bitmap(color: Int) = Bitmap.createBitmap(1000, 800, Bitmap.Config.ARGB_8888).apply { eraseColor(color) }
    private fun encoded(image: Bitmap) = ByteArrayOutputStream().also { image.compress(Bitmap.CompressFormat.JPEG, 90, it) }.toByteArray()
    private fun jpeg(color: Int) = encoded(bitmap(color))
}
