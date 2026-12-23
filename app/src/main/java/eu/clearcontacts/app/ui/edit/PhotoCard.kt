package eu.clearcontacts.app.ui.edit

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.Undo
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.outlined.PhotoCamera
import androidx.compose.material.icons.outlined.PhotoLibrary
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import eu.clearcontacts.app.R
import eu.clearcontacts.app.core.EditForm
import eu.clearcontacts.app.ui.ContactPhoto
import eu.clearcontacts.app.ui.photo.PhotoForm
import eu.clearcontacts.app.ui.photo.PhotoNote
import eu.clearcontacts.app.ui.photo.PhotoSources
import eu.clearcontacts.app.ui.theme.clearColors

/** The photo with what can be done to it. */
@Composable
fun PhotoCard(photo: PhotoForm, form: EditForm, enabled: Boolean, sources: PhotoSources) {
    val c = clearColors
    FormCard {
        ContactPhoto(
            photo.preview,
            title = listOf(form.firstName, form.lastName, form.company).firstOrNull { it.isNotBlank() },
            size = 112.dp,
            modifier = Modifier.align(Alignment.CenterHorizontally),
            description = stringResource(if (photo.isShown) R.string.field_photo else R.string.photo_none),
        )
        val note = if (photo.isWorking) R.string.photo_loading else photo.note?.let(::noteText)
        if (note != null) {
            Text(
                stringResource(note),
                // Choosing nothing is no mistake.
                color = if (photo.isWorking || photo.note == PhotoNote.NOTHING_CHOSEN) c.body else c.error,
                textAlign = TextAlign.Center,
                modifier = Modifier.fillMaxWidth().semantics { liveRegion = LiveRegionMode.Polite },
            )
        }
        FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.Center) {
            val canChange = enabled && !photo.isBusy
            PhotoButton(Icons.Outlined.PhotoCamera, R.string.photo_take, canChange, sources.take)
            PhotoButton(Icons.Outlined.PhotoLibrary, R.string.photo_choose, canChange, sources.choose)
            if (photo.canKeepStored) PhotoButton(Icons.AutoMirrored.Outlined.Undo, R.string.photo_keep, canChange, photo::keepStored)
            if (photo.isShown) PhotoButton(Icons.Outlined.Delete, R.string.photo_remove, canChange, photo::remove)
        }
    }
}

@Composable
private fun PhotoButton(icon: ImageVector, text: Int, enabled: Boolean, onClick: () -> Unit) {
    TextButton(
        onClick = onClick,
        enabled = enabled,
        colors = ButtonDefaults.textButtonColors(contentColor = clearColors.mark),
        modifier = Modifier.heightIn(min = 48.dp),
    ) {
        Icon(icon, contentDescription = null, tint = LocalContentColor.current)
        Text(stringResource(text), modifier = Modifier.padding(start = 8.dp))
    }
}

private fun noteText(note: PhotoNote): Int = when (note) {
    PhotoNote.NOTHING_CHOSEN -> R.string.photo_nothing_chosen
    PhotoNote.UNREADABLE -> R.string.photo_unreadable
    PhotoNote.CAMERA_FAILED -> R.string.photo_camera_failed
    PhotoNote.NO_FILE_FOR_CAMERA -> R.string.photo_no_file
    PhotoNote.NO_CAMERA -> R.string.photo_no_camera
    PhotoNote.NO_GALLERY -> R.string.photo_no_gallery
}
