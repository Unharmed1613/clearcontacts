package eu.clearcontacts.app

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import eu.clearcontacts.app.ui.ClearContactsNavHost
import eu.clearcontacts.app.ui.theme.ClearContactsTheme

class MainActivity : ComponentActivity() {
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
