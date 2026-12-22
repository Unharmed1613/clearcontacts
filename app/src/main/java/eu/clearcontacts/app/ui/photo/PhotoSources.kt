package eu.clearcontacts.app.ui.photo

import android.content.ActivityNotFoundException
import android.content.ClipData
import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.ActivityResultLauncher
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts.PickVisualMedia
import androidx.activity.result.contract.ActivityResultContracts.TakePicture
import androidx.compose.runtime.Composable

/** What opens the camera app and Android's image picker. */
class PhotoSources(val take: () -> Unit, val choose: () -> Unit)

/** Gives the camera app access to the file by name. Android does so by itself, but not for good. */
private class TakePhoto : TakePicture() {
    override fun createIntent(context: Context, input: Uri): Intent = super.createIntent(context, input).apply {
        clipData = ClipData.newRawUri(null, input)
        addFlags(Intent.FLAG_GRANT_WRITE_URI_PERMISSION or Intent.FLAG_GRANT_READ_URI_PERMISSION)
    }
}

/** Has to be called wherever the result may arrive, so not only while the buttons are shown. */
@Composable
fun rememberPhotoSources(photo: PhotoForm): PhotoSources {
    val camera = rememberLauncherForActivityResult(TakePhoto(), photo::onTaken)
    val picker = rememberLauncherForActivityResult(PickVisualMedia(), photo::onChosen)
    return PhotoSources(
        take = { photo.fileForCamera()?.let { if (!camera.tryLaunch(it)) photo.onNoApp(PhotoNote.NO_CAMERA) } },
        choose = { if (!picker.tryLaunch(PickVisualMediaRequest(PickVisualMedia.ImageOnly))) photo.onNoApp(PhotoNote.NO_GALLERY) },
    )
}

/** Whether an app was opened. Asking before would need a declaration for every such app in the manifest. */
private fun <T> ActivityResultLauncher<T>.tryLaunch(input: T): Boolean = try {
    launch(input)
    true
} catch (_: ActivityNotFoundException) {
    false
} catch (_: SecurityException) {
    // The app exists, but lets no other app open it.
    false
}
