package eu.clearcontacts.app.ui

import androidx.compose.material3.Scaffold
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.navigation.NavHostController
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController
import eu.clearcontacts.app.ClearContactsApp
import eu.clearcontacts.app.R
import eu.clearcontacts.app.data.ContactsState
import eu.clearcontacts.app.ui.permission.PermissionScreen
import eu.clearcontacts.app.ui.theme.clearColors
import kotlinx.serialization.Serializable

/** The screens of the app. */
sealed interface Route {
    @Serializable data object Home : Route
}

@Composable
fun ClearContactsNavHost(navController: NavHostController = rememberNavController()) {
    val app = LocalContext.current.applicationContext as ClearContactsApp
    NavHost(navController = navController, startDestination = Route.Home) {
        composable<Route.Home> {
            val state by app.reader.state.collectAsStateWithLifecycle()
            if (state == ContactsState.NoPermission) {
                PermissionScreen(app.settings, onGranted = app.reader::refresh)
            } else {
                // Access is there again, so a later refusal starts counting anew.
                if (state is ContactsState.Ready) LaunchedEffect(Unit) { app.settings.setContactsDenied(false) }
                // Empty until the contact list is built.
                Scaffold(
                    containerColor = clearColors.page,
                    topBar = { ClearTopBar(title = stringResource(R.string.app_name)) },
                ) { }
            }
        }
    }
}
