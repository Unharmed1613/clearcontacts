package eu.clearcontacts.app

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import eu.clearcontacts.app.ui.ClearContactsNavHost
import eu.clearcontacts.app.ui.theme.ClearContactsTheme

class MainActivity : ComponentActivity() {
    override fun onStart() {
        super.onStart()
        // Picks up changed permissions and whatever happened while the app was away.
        (application as ClearContactsApp).reader.refresh()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        setContent {
            ClearContactsTheme {
                ClearContactsNavHost()
            }
        }
    }
}
