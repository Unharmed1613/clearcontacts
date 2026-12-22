package eu.clearcontacts.app

import android.app.Application
import eu.clearcontacts.app.data.Accounts
import eu.clearcontacts.app.data.ContactReader
import eu.clearcontacts.app.data.ContactWriter
import eu.clearcontacts.app.data.Settings
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob

/** Holds what lives as long as the process. */
class ClearContactsApp : Application() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    val reader by lazy { ContactReader(this, scope) }
    val accounts by lazy { Accounts(this) }
    val writer by lazy { ContactWriter(contentResolver, accounts) }
    val settings by lazy { Settings(this) }
}
