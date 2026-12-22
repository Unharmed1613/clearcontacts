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

/** Tells that a Contact is there twice since a move was interrupted. Waits for an answer, because nothing else ever tells it. */
@Composable
fun InterruptedMoveDialog(onClose: () -> Unit, onShow: () -> Unit) = AlertDialog(
    onDismissRequest = onClose,
    title = { Text(stringResource(R.string.move_interrupted_title)) },
    text = { Text(stringResource(R.string.move_interrupted), Modifier.verticalScroll(rememberScrollState())) },
    confirmButton = { TextButton(onClick = onShow) { Text(stringResource(R.string.move_interrupted_show)) } },
    dismissButton = { TextButton(onClick = onClose) { Text(stringResource(R.string.move_interrupted_close)) } },
)
