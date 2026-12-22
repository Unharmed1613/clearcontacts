package eu.clearcontacts.app.ui.move

import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import eu.clearcontacts.app.R
import eu.clearcontacts.app.data.FoundTwice

/** Tells of a Contact that is there twice, or may be, since a move was interrupted, and how to delete only one of the [found] two. Waits for an answer, because nothing else ever tells it. */
@Composable
fun InterruptedMoveDialog(found: FoundTwice, onClose: () -> Unit, onShow: () -> Unit) = AlertDialog(
    onDismissRequest = onClose,
    title = { Text(stringResource(R.string.move_interrupted_title)) },
    text = {
        val what = stringResource(if (found.isSure) R.string.move_interrupted else R.string.move_interrupted_maybe)
        val advice = when {
            found.areLinked -> stringResource(R.string.move_interrupted_linked, stringResource(R.string.unlink))
            found.isLinkedElsewhere -> stringResource(R.string.move_interrupted_linked_elsewhere, stringResource(R.string.unlink))
            else -> stringResource(R.string.move_interrupted_apart)
        }
        Text("$what $advice", Modifier.verticalScroll(rememberScrollState()))
    },
    confirmButton = { TextButton(onClick = onShow) { Text(stringResource(R.string.move_interrupted_show)) } },
    dismissButton = { TextButton(onClick = onClose) { Text(stringResource(R.string.move_interrupted_close)) } },
)
