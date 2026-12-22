package eu.clearcontacts.app.ui.permission

import android.Manifest
import android.app.Activity
import android.content.Intent
import android.net.Uri
import android.provider.Settings as AndroidSettings
import androidx.activity.compose.LocalActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts.RequestMultiplePermissions
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import eu.clearcontacts.app.R
import eu.clearcontacts.app.data.Settings
import eu.clearcontacts.app.ui.ClearTopBar
import eu.clearcontacts.app.ui.theme.clearColors
import kotlinx.coroutines.launch

/**
 * Says why the app needs the contacts and asks for them. Android stops asking after the second
 * refusal; from then on the button leads to the app's settings.
 */
@Composable
fun PermissionScreen(settings: Settings, onGranted: () -> Unit) {
    val activity = checkNotNull(LocalActivity.current)
    val scope = rememberCoroutineScope()
    val deniedBefore by settings.contactsDenied.collectAsStateWithLifecycle(initialValue = false)
    // True between the first and the second refusal.
    var rationale by remember { mutableStateOf(activity.showsContactsRationale()) }
    LifecycleResumeEffect(Unit) {
        rationale = activity.showsContactsRationale()
        onPauseOrDispose {}
    }
    val launcher = rememberLauncherForActivityResult(RequestMultiplePermissions()) { results ->
        if (results[Manifest.permission.READ_CONTACTS] == true) {
            // The dialog only pauses the activity, so no onStart follows that would load.
            onGranted()
        } else {
            val before = rationale
            rationale = activity.showsContactsRationale()
            // Remembered, because a dismissed dialog and the final refusal look the same otherwise.
            if (isRefusal(before, rationale)) scope.launch { settings.setContactsDenied(true) }
        }
    }
    val blocked = leadsToSettings(deniedBefore, rationale)
    val c = clearColors

    Scaffold(
        containerColor = c.page,
        topBar = { ClearTopBar(title = stringResource(R.string.app_name)) },
    ) { padding ->
        Column(
            modifier = Modifier.fillMaxSize().padding(padding).verticalScroll(rememberScrollState()).padding(24.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp, Alignment.CenterVertically),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Text(
                stringResource(R.string.permission_title),
                style = MaterialTheme.typography.headlineSmall,
                color = c.heading,
                textAlign = TextAlign.Center,
                modifier = Modifier.semantics { heading() },
            )
            Text(stringResource(R.string.permission_reason), color = c.body, textAlign = TextAlign.Center)
            if (blocked) {
                Text(stringResource(R.string.permission_settings_hint), color = c.body, textAlign = TextAlign.Center)
            }
            Button(
                onClick = {
                    if (blocked) {
                        activity.openAppSettings()
                    } else {
                        launcher.launch(arrayOf(Manifest.permission.READ_CONTACTS, Manifest.permission.WRITE_CONTACTS))
                    }
                },
                modifier = Modifier.heightIn(min = 48.dp),
            ) {
                Text(stringResource(if (blocked) R.string.permission_open_settings else R.string.permission_allow))
            }
        }
    }
}

private fun Activity.showsContactsRationale() = shouldShowRequestPermissionRationale(Manifest.permission.READ_CONTACTS)

/** The app's page in Android's settings, where a refused permission can still be granted. */
fun Activity.openAppSettings() {
    startActivity(Intent(AndroidSettings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", packageName, null)))
}
