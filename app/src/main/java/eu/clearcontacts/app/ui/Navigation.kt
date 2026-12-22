package eu.clearcontacts.app.ui

import androidx.compose.material3.Scaffold
import androidx.compose.runtime.Composable
import androidx.compose.ui.res.stringResource
import androidx.navigation.NavHostController
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController
import eu.clearcontacts.app.R
import eu.clearcontacts.app.ui.theme.clearColors
import kotlinx.serialization.Serializable

/** The screens of the app. */
sealed interface Route {
    @Serializable data object Home : Route
}

@Composable
fun ClearContactsNavHost(navController: NavHostController = rememberNavController()) {
    NavHost(navController = navController, startDestination = Route.Home) {
        composable<Route.Home> {
            // Empty until the contact list is built.
            Scaffold(
                containerColor = clearColors.page,
                topBar = { ClearTopBar(title = stringResource(R.string.app_name)) },
            ) { }
        }
    }
}
