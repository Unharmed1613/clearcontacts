package eu.clearcontacts.app.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.navigation.NavHostController
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController
import androidx.navigation.toRoute
import eu.clearcontacts.app.ClearContactsApp
import eu.clearcontacts.app.data.ContactsState
import eu.clearcontacts.app.ui.contact.ContactScreen
import eu.clearcontacts.app.ui.list.ListScreen
import eu.clearcontacts.app.ui.permission.PermissionScreen
import kotlinx.serialization.Serializable

/** The screens of the app. */
sealed interface Route {
    @Serializable data object Home : Route

    /** One Contact; the [lookupKey] finds it again if Android has changed its id. */
    @Serializable data class Contact(val contactId: Long, val lookupKey: String) : Route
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
                ListScreen(
                    onOpenContact = {
                        // A second tap during the transition must not open a second screen.
                        navController.navigate(Route.Contact(it.id, it.lookupKey)) { launchSingleTop = true }
                    },
                )
            }
        }
        composable<Route.Contact> { entry ->
            val route = entry.toRoute<Route.Contact>()
            ContactScreen(
                contactId = route.contactId,
                lookupKey = route.lookupKey,
                // By name, so that leaving twice does not close the list as well.
                onBack = { navController.popBackStack<Route.Contact>(inclusive = true) },
            )
        }
    }
}
