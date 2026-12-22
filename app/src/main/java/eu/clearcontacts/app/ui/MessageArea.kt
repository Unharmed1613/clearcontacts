package eu.clearcontacts.app.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.material3.Snackbar
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.onSizeChanged
import eu.clearcontacts.app.ui.theme.clearColors

/**
 * All [screens] with the messages of [snackbar] below them. A message takes its room from the screen
 * instead of lying on it, so it covers no button on any of them, and changing screens does not touch it.
 */
@Composable
fun MessageArea(snackbar: SnackbarHostState, screens: @Composable () -> Unit) {
    var showsMessage by remember { mutableStateOf(false) }
    val below = WindowInsets.safeDrawing.only(WindowInsetsSides.Bottom)
    Column(Modifier.fillMaxSize().background(clearColors.page)) {
        // While there is a message, it is the one that keeps clear of the navigation bar and the keyboard.
        Box(Modifier.weight(1f).then(if (showsMessage) Modifier.consumeWindowInsets(below) else Modifier)) { screens() }
        SnackbarHost(snackbar, Modifier.onSizeChanged { showsMessage = it.height > 0 }) { data ->
            Snackbar(data, Modifier.windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Bottom + WindowInsetsSides.Horizontal)))
        }
    }
}
