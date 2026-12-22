package eu.clearcontacts.app.ui.edit

import android.Manifest
import android.content.ContentProvider
import android.content.ContentProviderOperation
import android.content.ContentProviderResult
import android.content.ContentResolver
import android.content.ContentValues
import android.content.pm.ProviderInfo
import android.content.res.AssetFileDescriptor
import android.database.Cursor
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.net.Uri
import android.os.Build
import android.provider.ContactsContract
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.rule.GrantPermissionRule
import eu.clearcontacts.app.ClearContactsApp
import eu.clearcontacts.app.R
import eu.clearcontacts.app.TestContacts
import eu.clearcontacts.app.core.AccountRef
import eu.clearcontacts.app.core.DataRow
import eu.clearcontacts.app.core.EditForm
import eu.clearcontacts.app.core.FormField
import eu.clearcontacts.app.core.FormRow
import eu.clearcontacts.app.core.MimeTypes
import eu.clearcontacts.app.core.Overlap
import eu.clearcontacts.app.core.RawContact
import eu.clearcontacts.app.core.shownPhoto
import eu.clearcontacts.app.data.ContactWriter
import eu.clearcontacts.app.data.WriteResult
import eu.clearcontacts.app.ui.photo.PhotoInput
import eu.clearcontacts.app.ui.photo.PhotoNote
import eu.clearcontacts.app.ui.photo.Rect4
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileNotFoundException
import kotlin.math.abs
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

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

    // --- Text saved, photo not ---

    @Test
    fun whenOnlyTheTextIsSavedTheFormSaysSoAndTheNextAttemptCompletesIt() {
        val before = withPhoto("ZZ Test Halb", Color.RED)
        val form = halfSaved(before)

        // No conflict with the own first attempt, and nothing twice.
        works = true
        val undo = (form.saved() as SaveOutcome.Changed).undo!!
        val after = raw(before.id)
        assertColor(Color.BLUE, after)
        assertEquals(listOf("0421 1"), after.numbers)

        undo.runs()
        assertColor(Color.RED, raw(before.id))
        assertNull("undo takes back both attempts", raw(before.id).company)
        assertEquals(emptyList<String>(), raw(before.id).numbers)
    }

    @Test
    fun aPhotoThatArrivesLateIsNoConflict() {
        val before = withPhoto("ZZ Test Spät", Color.RED)
        val form = halfSaved(before)
        val jpeg = (form.photo.input as PhotoInput.New).jpeg
        assertTrue(runBlocking { app.writer.setPhoto(before.id, jpeg) } is WriteResult.Done)

        works = true
        val undo = (form.saved() as SaveOutcome.Changed).undo!!
        assertColor(Color.BLUE, raw(before.id))
        undo.runs()
        assertColor(Color.RED, raw(before.id))
    }

    @Test
    fun anotherPhotoAfterAHalfSavedOneIsAConflict() {
        val before = withPhoto("ZZ Test Halb Fremd", Color.RED)
        val form = halfSaved(before)
        store(before.id, Color.GREEN)

        works = true
        main { form.save() }
        waitFor { form.state.conflict }

        assertColor(Color.GREEN, raw(before.id))
    }

    @Test
    fun withoutTheNewPhotoTheSavedTextCanStillBeTakenBack() {
        val before = create("ZZ Test Ohne")
        val form = halfSaved(before)
        main { form.photo.remove() }

        (form.saved() as SaveOutcome.Changed).undo!!.runs()

        assertEquals(before.rows, raw(before.id).rows)
    }

    @Test
    fun aPhotoAloneThatIsNotStoredIsAPlainFailure() {
        val before = withPhoto("ZZ Test Nur Foto", Color.RED)
        val form = open(before.id, failingWriter())
        form.choose(Color.BLUE)

        main { form.save() }
        waitFor { form.state.problem != null }

        assertEquals(SaveProblem.FAILED, form.state.problem)
        assertTrue(form.photo.input is PhotoInput.New)
        assertEquals(before, raw(before.id))
    }

    /** A form for [before] whose text was saved and whose blue photo was not. */
    private fun halfSaved(before: RawContact): EditViewModel {
        val form = open(before.id, failingWriter())
        form.choose(Color.BLUE)
        form.edit { it.copy(company = "Messe", phones = listOf(FormRow(-1, "0421 1", 2, ""))) }

        main { form.save() }
        waitFor { form.state.problem != null }

        assertEquals(SaveProblem.PHOTO, form.state.problem)
        assertFalse(form.state.saving)
        assertNull(form.state.outcome)
        assertTrue("the photo waits for another attempt", form.photo.input is PhotoInput.New)
        assertEquals(Leaving.ASK, main { form.leaving() })
        assertEquals("Messe", raw(before.id).company)
        assertEquals("the photo is still the old one", before.shownPhoto, raw(before.id).shownPhoto)
        return form
    }

    // --- Choosing ---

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

    private fun open(rawId: Long, photoWriter: ContactWriter = app.writer): EditViewModel =
        main { EditViewModel(app, rawId, photoWriter) }.also { waitFor { it.state.form != null } }

    /** Chooses an image of one [color] and keeps its middle. */
    private fun EditViewModel.choose(color: Int) {
        image.writeBytes(jpeg(color))
        main { photo.onChosen(Uri.fromFile(image)) }
        waitFor { photo.cropping != null }
        main { photo.crop(Rect4(100, 0, 900, 800)) }
        waitFor { photo.input is PhotoInput.New && !photo.isBusy }
    }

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

    private fun create(name: String): RawContact = runBlocking { app.reader.load(TestContacts.create(name)) }!!.raws.single()

    private fun withPhoto(name: String, color: Int): RawContact = create(name).also { store(it.id, color) }.let { raw(it.id) }

    private fun store(rawId: Long, color: Int) {
        val square = Bitmap.createScaledBitmap(bitmap(color), 720, 720, true)
        assertTrue(runBlocking { app.writer.setPhoto(rawId, encoded(square)) } is WriteResult.Done)
    }

    private fun raw(rawId: Long): RawContact = runBlocking { app.reader.loadByRaw(rawId)!!.raws.single { it.id == rawId } }

    private val RawContact.company get() = rows.firstOrNull { it.mimeType == MimeTypes.ORGANIZATION }?.values?.get(1)
    private val RawContact.numbers get() = rows.filter { it.mimeType == MimeTypes.PHONE }.map { it.values[1] }

    private fun fullPhoto(raw: RawContact): Bitmap = runBlocking { app.reader.fullPhoto(raw) }!!.let { BitmapFactory.decodeByteArray(it, 0, it.size) }

    private fun assertColor(expected: Int, raw: RawContact) {
        val pixel = fullPhoto(raw).let { it.getPixel(it.width / 2, it.height / 2) }
        val close = listOf<(Int) -> Int>(Color::red, Color::green, Color::blue).all { abs(it(expected) - it(pixel)) < 24 }
        assertTrue("Color ${Integer.toHexString(pixel)}", close)
    }

    private fun bitmap(color: Int) = Bitmap.createBitmap(1000, 800, Bitmap.Config.ARGB_8888).apply { eraseColor(color) }
    private fun encoded(image: Bitmap) = ByteArrayOutputStream().also { image.compress(Bitmap.CompressFormat.JPEG, 90, it) }.toByteArray()
    private fun jpeg(color: Int) = encoded(bitmap(color))

    /** Whether [failingWriter] stores photos after all. */
    private var works = false

    /** Writes like the real one, but cannot open the file for a photo. */
    private fun failingWriter(): ContactWriter {
        assumeTrue(Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q)
        val real = app.contentResolver
        val provider = object : ContentProvider() {
            override fun onCreate() = true
            override fun query(uri: Uri, p: Array<String>?, s: String?, a: Array<String>?, o: String?): Cursor? = real.query(uri, p, s, a, o)
            override fun getType(uri: Uri): String? = real.getType(uri)
            override fun insert(uri: Uri, values: ContentValues?): Uri? = error("Not used")
            override fun delete(uri: Uri, s: String?, a: Array<String>?): Int = error("Not used")
            override fun update(uri: Uri, values: ContentValues?, s: String?, a: Array<String>?): Int = error("Not used")
            override fun applyBatch(authority: String, operations: ArrayList<ContentProviderOperation>): Array<ContentProviderResult> =
                real.applyBatch(authority, operations)
            override fun openAssetFile(uri: Uri, mode: String): AssetFileDescriptor? =
                if (works) real.openAssetFileDescriptor(uri, mode) else throw FileNotFoundException("no space")
        }
        provider.attachInfo(app, ProviderInfo().apply { authority = ContactsContract.AUTHORITY })
        return ContactWriter(ContentResolver.wrap(provider), app.accounts)
    }
}
