package eu.clearcontacts.app.ui.permission

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts.RequestPermission
import androidx.compose.runtime.Composable
import androidx.compose.ui.platform.LocalContext
import androidx.core.content.ContextCompat

fun Context.canWriteContacts(): Boolean =
    ContextCompat.checkSelfPermission(this, Manifest.permission.WRITE_CONTACTS) == PackageManager.PERMISSION_GRANTED

/**
 * Something that needs the right to change contacts, which is only asked for once there is something to
 * change. Calling the result runs [action] with whether it is granted, after asking if necessary.
 */
@Composable
fun rememberWriteAccess(action: (granted: Boolean) -> Unit): () -> Unit {
    val context = LocalContext.current
    val permission = rememberLauncherForActivityResult(RequestPermission(), action)
    return { if (context.canWriteContacts()) action(true) else permission.launch(Manifest.permission.WRITE_CONTACTS) }
}
