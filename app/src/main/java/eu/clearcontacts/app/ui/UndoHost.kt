package eu.clearcontacts.app.ui

import android.app.Application
import androidx.annotation.StringRes
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import eu.clearcontacts.app.R
import kotlinx.coroutines.launch

/**
 * Messages that outlive the screen they come from, with "Undo" if there is something to take back.
 * Belongs to the activity; every screen that shows [snackbar] can be the next one.
 */
class UndoHost(application: Application) : AndroidViewModel(application) {
    val snackbar = SnackbarHostState()

    /** Shows [message] and runs [undo] if the user asks for it; [undo] returns the message that tells how it went. */
    fun offer(@StringRes message: Int, undo: suspend () -> Int) = replace {
        val result = snackbar.showSnackbar(text(message), actionLabel = text(R.string.undo), duration = SnackbarDuration.Long)
        if (result == SnackbarResult.ActionPerformed) snackbar.showSnackbar(text(undo()))
    }

    fun tell(@StringRes message: Int) = replace { snackbar.showSnackbar(text(message)) }

    /** The latest message counts; an older one would only be in the way. */
    private fun replace(show: suspend () -> Unit) {
        snackbar.currentSnackbarData?.dismiss()
        viewModelScope.launch { show() }
    }

    private fun text(@StringRes id: Int): String = getApplication<Application>().getString(id)
}
