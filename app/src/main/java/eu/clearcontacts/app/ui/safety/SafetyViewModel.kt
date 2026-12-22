package eu.clearcontacts.app.ui.safety

import android.app.Application
import android.net.Uri
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import eu.clearcontacts.app.ClearContactsApp
import eu.clearcontacts.app.data.RestoreState
import eu.clearcontacts.app.data.SafetyCopy
import eu.clearcontacts.app.data.logProblem
import eu.clearcontacts.app.data.shareUri
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** What came of preparing a copy for another app. */
sealed interface ShareOutcome {
    data class Ready(val uri: Uri) : ShareOutcome
    data object Failed : ShareOutcome
}

/** [copies] is null until they are known; [sharing] is the one that is being prepared for another app. */
data class SafetyState(val copies: List<SafetyCopy>? = null, val sharing: SafetyCopy? = null, val outcome: ShareOutcome? = null)

class SafetyViewModel(application: Application) : AndroidViewModel(application) {
    private val app = application as ClearContactsApp
    private val mutableState = MutableStateFlow(SafetyState())
    val state: StateFlow<SafetyState> = mutableState.asStateFlow()

    /** A restore that is running or has ended while the user was elsewhere can be looked at from here. */
    val restore: StateFlow<RestoreState> = app.restores.state

    init {
        // Before the screen has come in completely, or it would be empty until then.
        refresh()
    }

    fun refresh() {
        viewModelScope.launch {
            val copies = withContext(Dispatchers.IO) { app.safetyCopies.list() }
            mutableState.update { it.copy(copies = copies) }
        }
    }

    /** Makes a file of [copy] that other apps can read; only one at a time. */
    fun share(copy: SafetyCopy) {
        if (state.value.sharing != null) return
        mutableState.update { it.copy(sharing = copy) }
        viewModelScope.launch {
            val outcome = try {
                val file = app.shareFiles.create("contacts-${FILE_TIME.format(copy.createdAt)}.vcf") { app.safetyCopies.export(copy, it) }
                ShareOutcome.Ready(shareUri(app, file))
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                logProblem("Sharing a safety copy failed", e)
                ShareOutcome.Failed
            }
            mutableState.update { it.copy(sharing = null, outcome = outcome) }
        }
    }

    fun outcomeSeen() = mutableState.update { it.copy(outcome = null) }
}

private val FILE_TIME get() = DateTimeFormatter.ofPattern("yyyy-MM-dd-HHmmss", Locale.ROOT).withZone(ZoneId.systemDefault())
