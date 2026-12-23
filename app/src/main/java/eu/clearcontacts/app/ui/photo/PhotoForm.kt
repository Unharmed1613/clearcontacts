package eu.clearcontacts.app.ui.photo

import android.content.ContentResolver
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import eu.clearcontacts.app.core.RawContact
import eu.clearcontacts.app.core.shownPhoto
import eu.clearcontacts.app.data.ContactReader
import java.io.File
import java.io.InputStream
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** What the user wants to happen to the photo when saving. */
sealed interface PhotoInput {
    data object Unchanged : PhotoInput
    data object Removed : PhotoInput
    class New(val jpeg: ByteArray, val preview: Bitmap?) : PhotoInput
}

/** Why the photo in the form is still the one before. */
enum class PhotoNote { NOTHING_CHOSEN, UNREADABLE, CAMERA_FAILED, NO_FILE_FOR_CAMERA, NO_CAMERA, NO_GALLERY }

/**
 * The photo in the form of a contact, from choosing to the finished JPEG. Lives in the form's ViewModel,
 * so images never get into the saved instance state. [onInput] is called for every change by the user.
 */
class PhotoForm(
    private val scope: CoroutineScope,
    private val resolver: ContentResolver,
    private val reader: ContactReader,
    private val files: PhotoFiles,
    private val onInput: () -> Unit,
) {
    var input by mutableStateOf<PhotoInput>(PhotoInput.Unchanged)
        private set

    /** Whether the contact has a photo already, and that photo once it is read. */
    var isStored by mutableStateOf(false)
        private set
    private var storedPreview by mutableStateOf<Bitmap?>(null)

    /** An image is being read or cropped. */
    var isWorking by mutableStateOf(false)
        private set

    /** The image to be cropped. */
    var cropping by mutableStateOf<Bitmap?>(null)
        private set
    var note by mutableStateOf<PhotoNote?>(null)
        private set

    /** How [cropping] lies in the view; anew for each image. */
    var zoom by mutableStateOf(Zoom())
        private set

    fun changeZoom(change: (Zoom) -> Zoom) {
        zoom = change(zoom)
    }

    /** Whether a new photo is chosen that can be dropped again for the one the contact has. */
    val canKeepStored: Boolean get() = isStored && input is PhotoInput.New

    val isShown: Boolean get() = if (input == PhotoInput.Unchanged) isStored else input is PhotoInput.New
    val preview: Bitmap?
        get() = when (val input = input) {
            PhotoInput.Unchanged -> storedPreview
            PhotoInput.Removed -> null
            is PhotoInput.New -> input.preview
        }

    /** Nothing may be saved as long as it is not clear with which photo. */
    val isBusy: Boolean get() = isWorking || cropping != null

    private var contact: RawContact? = null

    /** The file that the camera app was given. */
    private var cameraFile: File? = null

    /** Shows [raw] as the contact that is stored; the input stays. */
    fun show(raw: RawContact) {
        contact = raw
        isStored = raw.shownPhoto != null
        if (input == PhotoInput.Removed && !isStored) input = PhotoInput.Unchanged
        scope.launch {
            val bytes = reader.fullPhoto(raw) ?: raw.shownPhoto?.blob
            val image = bytes?.let { withContext(Dispatchers.Default) { decode(it) } }
            if (contact === raw) storedPreview = image
        }
    }

    fun reset() {
        input = PhotoInput.Unchanged
        note = null
    }

    fun remove() = change(if (isStored) PhotoInput.Removed else PhotoInput.Unchanged)

    fun keepStored() = change(PhotoInput.Unchanged)

    /** Where the camera app shall write to; null if there is no space. */
    fun fileForCamera(): Uri? {
        note = null
        cameraFile?.delete()
        cameraFile = files.create()
        return cameraFile?.let(files::uri) ?: null.also { note = PhotoNote.NO_FILE_FOR_CAMERA }
    }

    fun onNoApp(note: PhotoNote) {
        close()
        this.note = note
    }

    fun onTaken(isTaken: Boolean) {
        val file = cameraFile
        cameraFile = null
        when {
            // Android has ended the app or its screen in the meantime. Whatever was taken belongs to a form that is gone.
            file == null -> {
                files.clear()
                note = PhotoNote.CAMERA_FAILED
            }
            isTaken -> read(PhotoNote.CAMERA_FAILED, onDone = { file.delete() }) { file.inputStream() }
            else -> {
                file.delete()
                note = PhotoNote.NOTHING_CHOSEN
            }
        }
    }

    fun onChosen(uri: Uri?) {
        if (uri == null) note = PhotoNote.NOTHING_CHOSEN else read(PhotoNote.UNREADABLE) { resolver.openInputStream(uri) }
    }

    private fun read(failure: PhotoNote, onDone: () -> Unit = {}, open: () -> InputStream?) {
        note = null
        isWorking = true
        scope.launch {
            try {
                zoom = Zoom()
                cropping = withContext(Dispatchers.IO) { readImage(open) }
                if (cropping == null) note = failure
            } finally {
                isWorking = false
                onDone()
            }
        }
    }

    fun cancelCrop() {
        if (!isWorking) cropping = null
    }

    /** Takes the part [rect] of the image as the new photo. */
    fun crop(rect: Rect4) {
        val image = cropping ?: return
        if (isWorking) return
        isWorking = true
        scope.launch {
            val photo = withContext(Dispatchers.Default) { cropToJpeg(image, rect)?.let { PhotoInput.New(it, decode(it)) } }
            isWorking = false
            cropping = null
            if (photo == null) note = PhotoNote.UNREADABLE else change(photo)
        }
    }

    private fun change(new: PhotoInput) {
        input = new
        note = null
        onInput()
    }

    /** The form is gone. */
    fun close() {
        cameraFile?.delete()
        cameraFile = null
    }

    private fun decode(jpeg: ByteArray): Bitmap? = try {
        BitmapFactory.decodeByteArray(jpeg, 0, jpeg.size)
    } catch (_: OutOfMemoryError) {
        null
    }
}
