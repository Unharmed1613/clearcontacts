package eu.clearcontacts.app.ui.permission

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts.RequestMultiplePermissions
import androidx.compose.runtime.Composable
import androidx.compose.ui.platform.LocalContext
import androidx.core.content.ContextCompat

private val PERMISSIONS = arrayOf(Manifest.permission.READ_CONTACTS, Manifest.permission.WRITE_CONTACTS)

/** Whether contacts can be changed, for which they have to be read as well. */
fun Context.canWriteContacts(): Boolean =
    PERMISSIONS.all { ContextCompat.checkSelfPermission(this, it) == PackageManager.PERMISSION_GRANTED }

/**
 * Something that needs the right to change contacts, which is only asked for once there is something to
 * change. Calling the result runs [action] with whether it is granted, after asking if necessary.
 */
@Composable
fun rememberWriteAccess(action: (granted: Boolean) -> Unit): () -> Unit {
    val context = LocalContext.current
    // Both, because a file from another app can be opened before the contacts were ever read.
    val permission = rememberLauncherForActivityResult(RequestMultiplePermissions()) { action(context.canWriteContacts()) }
    return { if (context.canWriteContacts()) action(true) else permission.launch(PERMISSIONS) }
}
