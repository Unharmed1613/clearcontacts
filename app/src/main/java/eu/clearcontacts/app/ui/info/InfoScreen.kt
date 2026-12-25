package eu.clearcontacts.app.ui.info

import android.content.Intent
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.core.net.toUri
import eu.clearcontacts.app.BuildConfig
import eu.clearcontacts.app.R
import eu.clearcontacts.app.ui.BackButton
import eu.clearcontacts.app.ui.ClearTopBar
import eu.clearcontacts.app.ui.contact.open
import eu.clearcontacts.app.ui.edit.FormCard
import eu.clearcontacts.app.ui.groupShape
import eu.clearcontacts.app.ui.theme.clearColors
import eu.clearcontacts.app.ui.transfer.SideButton

/** The public repository. */
private const val SOURCE_URL = "https://github.com/Unharmed1613/clearcontacts"

/** Privacy policy and terms of use, in English only. */
private const val PRIVACY_URL = "https://clearapps.eu/clearcontacts/privacy.html"
private const val TERMS_URL = "https://clearapps.eu/clearcontacts/terms.html"

/** What this app is, that it does not sync itself, and whose work is in it. */
@Composable
fun InfoScreen(onBack: () -> Unit, onOpenLicense: (License) -> Unit, onMessage: (Int) -> Unit) {
    val c = clearColors
    val context = LocalContext.current
    val openPage = { url: String -> if (!context.open(Intent(Intent.ACTION_VIEW, url.toUri()))) onMessage(R.string.no_app) }
    Scaffold(
        containerColor = c.page,
        contentWindowInsets = WindowInsets.safeDrawing,
        topBar = { ClearTopBar(stringResource(R.string.info), navigationIcon = { BackButton(onBack) }) },
    ) { padding ->
        Column(Modifier.fillMaxSize().padding(padding).verticalScroll(rememberScrollState()).padding(bottom = 24.dp)) {
            Section(stringResource(R.string.app_name), stringResource(R.string.info_version, BuildConfig.VERSION_NAME))
            Section(stringResource(R.string.info_sync), stringResource(R.string.info_sync_text))
            Section(stringResource(R.string.info_privacy), stringResource(R.string.info_privacy_text))
            SideButton(stringResource(R.string.info_privacy_open)) { openPage(PRIVACY_URL) }
            SideButton(stringResource(R.string.info_terms_open)) { openPage(TERMS_URL) }
            Section(stringResource(R.string.info_source), stringResource(R.string.info_source_text))
            SideButton(stringResource(R.string.info_source_open)) { openPage(SOURCE_URL) }
            Section(stringResource(R.string.info_libraries), stringResource(R.string.info_libraries_text))
            Libraries(onOpenLicense)
        }
    }
}

@Composable
private fun Section(title: String, text: String) = FormCard {
    Text(title, style = MaterialTheme.typography.titleMedium, color = clearColors.heading, modifier = Modifier.semantics { heading() })
    Text(text, style = MaterialTheme.typography.bodyLarge, color = clearColors.body)
}

@Composable
private fun Libraries(onOpen: (License) -> Unit) {
    val c = clearColors
    Column(Modifier.padding(horizontal = 16.dp, vertical = 6.dp)) {
        LIBRARIES.forEachIndexed { index, library ->
            Column(
                Modifier
                    .fillMaxWidth()
                    .clip(groupShape(index, LIBRARIES.size))
                    .background(c.raised)
                    .clickable(role = Role.Button) { onOpen(library.license) }
                    .heightIn(min = 56.dp)
                    .padding(horizontal = 16.dp, vertical = 10.dp),
                verticalArrangement = Arrangement.Center,
            ) {
                Text(library.name, style = MaterialTheme.typography.bodyLarge, color = c.heading)
                Text(library.holder, style = MaterialTheme.typography.bodyMedium, color = c.body)
                Text(library.license.title, style = MaterialTheme.typography.bodyMedium, color = c.mark)
            }
        }
    }
}
