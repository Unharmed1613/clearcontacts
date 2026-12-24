package eu.clearcontacts.app.ui

import android.net.Uri
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.activity.compose.LocalActivity
import androidx.annotation.StringRes
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.repeatOnLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.navigation.NavBackStackEntry
import androidx.navigation.NavDestination.Companion.hasRoute
import androidx.navigation.NavHostController
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController
import androidx.navigation.toRoute
import eu.clearcontacts.app.ClearContactsApp
import eu.clearcontacts.app.R
import eu.clearcontacts.app.data.ContactRead
import eu.clearcontacts.app.data.ContactsState
import eu.clearcontacts.app.data.ImportState
import eu.clearcontacts.app.data.LinkUndo
import eu.clearcontacts.app.data.MoveState
import eu.clearcontacts.app.data.RestoreState
import eu.clearcontacts.app.data.WriteResult
import eu.clearcontacts.app.data.finishedRequest
import eu.clearcontacts.app.request.Resolved
import eu.clearcontacts.app.request.Shown
import eu.clearcontacts.app.request.resolve
import eu.clearcontacts.app.ui.accounts.AccountsScreen
import eu.clearcontacts.app.ui.birthdays.BirthdaysScreen
import eu.clearcontacts.app.ui.contact.ContactScreen
import eu.clearcontacts.app.ui.duplicates.DuplicatesScreen
import eu.clearcontacts.app.ui.duplicates.PairScreen
import eu.clearcontacts.app.ui.duplicates.duplicatesViewModel
import eu.clearcontacts.app.ui.edit.EditScreen
import eu.clearcontacts.app.ui.edit.EditUndo
import eu.clearcontacts.app.ui.edit.SaveOutcome
import eu.clearcontacts.app.ui.history.HistoryScreen
import eu.clearcontacts.app.ui.info.InfoScreen
import eu.clearcontacts.app.ui.info.License
import eu.clearcontacts.app.ui.info.LicenseScreen
import eu.clearcontacts.app.ui.list.ListScreen
import eu.clearcontacts.app.ui.move.InterruptedMoveDialog
import eu.clearcontacts.app.ui.move.MoveScreen
import eu.clearcontacts.app.ui.permission.PermissionScreen
import eu.clearcontacts.app.ui.safety.RestoreScreen
import eu.clearcontacts.app.ui.safety.SafetyScreen
import eu.clearcontacts.app.ui.settings.SettingsScreen
import eu.clearcontacts.app.ui.transfer.ExportScreen
import eu.clearcontacts.app.ui.transfer.ImportScreen
import eu.clearcontacts.app.ui.trash.TrashEntryScreen
import eu.clearcontacts.app.ui.trash.TrashScreen
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.serialization.Serializable

/** The screens of the app. */
sealed interface Route {
    @Serializable data object Home : Route

    /** The Contact that the Raw contact [rawId] belongs to, even if it does not remain one with its other parts. */
    @Serializable data class Contact(val rawId: Long) : Route

    /** The form for one Raw contact, or for a new one with [NEW]. */
    @Serializable data class Edit(val rawId: Long = NEW) : Route

    @Serializable data object Import : Route

    /** All visible Contacts, or only the one that the Raw contact [rawId] belongs to. */
    @Serializable data class Export(val rawId: Long = ALL) : Route

    @Serializable data object Duplicates : Route

    /** Two of the [Duplicates], each by one of its Raw contacts. Only opened from there. */
    @Serializable data class Pair(val rawA: Long, val rawB: Long) : Route

    @Serializable data object SafetyCopies : Route

    /** Restoring from the Safety copy in the file [fileName]. */
    @Serializable data class Restore(val fileName: String) : Route

    /** The Contacts that clearcontacts has deleted. */
    @Serializable data object Trash : Route

    /** One of the [Trash], in the file [fileName]. */
    @Serializable data class TrashEntry(val fileName: String) : Route

    /** The [eu.clearcontacts.app.data.Version]s of all parts of the Contact that the Raw contact [rawId] belongs to. */
    @Serializable data class History(val rawId: Long) : Route

    /** Moving the Contact that the Raw contact [rawId] belongs to. */
    @Serializable data class Move(val rawId: Long) : Route

    @Serializable data object Accounts : Route

    @Serializable data object Birthdays : Route

    @Serializable data object Settings : Route

    /** About the app, opened from the [Settings]. */
    @Serializable data object Info : Route

    /** The text of one license, by the name of its [License]. */
    @Serializable data class LicenseText(val license: String) : Route

    companion object {
        const val NEW = 0L
        const val ALL = 0L
    }
}

/**
 * [received] is a vCard file from another app that is to be opened, [reminded] the screen that a tapped reminder leads to;
 * [onReceived] and [onReminded] are called as soon as that is done, and so is [onShown] for [shown], a Contact that another app
 * wants to have shown.
 */
@Composable
fun ClearContactsNavHost(
    received: Uri?,
    onReceived: () -> Unit,
    reminded: Route?,
    onReminded: () -> Unit,
    shown: Shown?,
    onShown: () -> Unit,
    navController: NavHostController = rememberNavController(),
) {
    val app = LocalContext.current.applicationContext as ClearContactsApp
    // Outside of the screens, so it belongs to the activity.
    val undoHost: UndoHost = viewModel()
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    LaunchedEffect(undoHost, lifecycle) { lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) { undoHost.whileVisible() } }
    LaunchedEffect(undoHost, lifecycle) {
        lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            // Whoever has left the screen meanwhile would not notice that something went wrong.
            // This starts anew with every return and rotation, so each run is remembered once the user knows of it, also one
            // whose result is on screen.
            fun tell(run: Any?, isShown: Boolean, @StringRes message: Int) = when {
                run == null || app.toldRuns.knows(run) -> Unit
                isShown -> app.toldRuns.onTold(run)
                else -> undoHost.tellInTurn(message, about = run) { app.toldRuns.onTold(run) }
            }
            launch { app.imports.state.collect { tell(it as? ImportState.Finished, navController.shows<Route.Import>(), R.string.import_over) } }
            launch { app.restores.state.collect { tell(it as? RestoreState.Finished, navController.shows<Route.Restore>(), R.string.restore_over) } }
            launch { app.moves.state.collect { tell(it as? MoveState.Finished, navController.shows<Route.Move>(), R.string.move_over) } }
            launch { app.exports.state.collect { tell(it.finishedRequest, navController.shows<Route.Export>(), R.string.export_over) } }
            launch {
                app.imports.wasCutOff.first { it }
                undoHost.tellInTurn(R.string.import_cut_off, about = app.imports, isLong = true) { app.imports.onCutOffTold() }
            }
            launch {
                app.restores.wasCutOff.first { it }
                undoHost.tellInTurn(R.string.restore_cut_off, about = app.restores, isLong = true) { app.restores.onCutOffTold() }
            }
        }
    }
    val open: (Uri) -> Unit = { uri ->
        if (!app.imports.open { app.contentResolver.openInputStream(uri) }) {
            undoHost.tell(if (app.imports.state.value is ImportState.Running) R.string.import_running else R.string.import_result_first)
        }
    }
    LaunchedEffect(received) {
        if (received == null) return@LaunchedEffect
        open(received)
        navController.navigate(Route.Import) { launchSingleTop = true }
        onReceived()
    }
    LaunchedEffect(reminded) {
        if (reminded == null) return@LaunchedEffect
        // A Contact on top may be another one, whose screen must not be taken over.
        navController.navigate(reminded) { launchSingleTop = reminded !is Route.Contact }
        onReminded()
    }
    val context = LocalContext.current
    val activity = checkNotNull(LocalActivity.current)
    // The screen from which Back leads to the other app instead of to the list.
    var shownAlone by rememberSaveable { mutableStateOf<String?>(null) }
    LaunchedEffect(shown) {
        if (shown == null) return@LaunchedEffect
        // Until then the user may still have to allow it.
        app.reader.state.first { it is ContactsState.Ready }
        when (val resolved = app.resolve(shown.uri)) {
            is Resolved.Found -> {
                navController.navigate(Route.Contact(resolved.rawId ?: resolved.contact.namedAfter.id))
                if (shown.isOnly) shownAlone = navController.currentBackStackEntry?.id
            }
            Resolved.Unknown -> {
                // A toast, because it has to outlive this app being closed.
                Toast.makeText(context, R.string.contact_not_shown, Toast.LENGTH_LONG).show()
                if (shown.isOnly) activity.finish()
            }
        }
        onShown()
    }
    val interrupted by app.interruptedMove.collectAsStateWithLifecycle()
    val scope = rememberCoroutineScope()
    interrupted?.let { found ->
        InterruptedMoveDialog(
            found = found,
            onClose = { app.hasSeen(found.move) },
            onShow = {
                app.hasSeen(found.move)
                scope.launch {
                    val contact = (app.reader.loadByRaw(found.move.from) as? ContactRead.Found)?.contact
                    if (contact == null) undoHost.tell(R.string.contact_gone) else navController.navigate(Route.Contact(found.move.from)) { launchSingleTop = true }
                }
            },
        )
    }
    MessageArea(undoHost.snackbar) {
        NavHost(navController = navController, startDestination = Route.Home) {
            composable<Route.Home> {
                val state by app.reader.state.collectAsStateWithLifecycle()
                if (state == ContactsState.NoPermission) {
                    PermissionScreen(app.settings, onGranted = app.reader::refresh)
                } else {
                    // Access is there again, so a later refusal starts counting anew.
                    if (state is ContactsState.Ready) LaunchedEffect(Unit) { app.settings.setContactsDenied(false) }
                    ListScreen(
                        menu = listOf(
                            MenuEntry(R.string.birthdays) { navController.navigate(Route.Birthdays) { launchSingleTop = true } },
                            MenuEntry(R.string.duplicates) { navController.navigate(Route.Duplicates) { launchSingleTop = true } },
                            MenuEntry(R.string.import_contacts) { navController.navigate(Route.Import) { launchSingleTop = true } },
                            MenuEntry(R.string.export) { navController.navigate(Route.Export()) { launchSingleTop = true } },
                            MenuEntry(R.string.safety_copies) { navController.navigate(Route.SafetyCopies) { launchSingleTop = true } },
                            MenuEntry(R.string.trash) { navController.navigate(Route.Trash) { launchSingleTop = true } },
                            MenuEntry(R.string.accounts) { navController.navigate(Route.Accounts) { launchSingleTop = true } },
                            MenuEntry(R.string.settings) { navController.navigate(Route.Settings) { launchSingleTop = true } },
                        ),
                        onAdd = { navController.navigate(Route.Edit()) { launchSingleTop = true } },
                        onOpenContact = {
                            // A second tap during the transition must not open a second screen.
                            navController.navigate(Route.Contact(it.namedAfter.id)) { launchSingleTop = true }
                        },
                    )
                }
            }
            composable<Route.Contact> { entry ->
                val route = entry.toRoute<Route.Contact>()
                val isShownAlone = entry.id == shownAlone
                BackHandler(enabled = isShownAlone) { activity.finish() }
                ContactScreen(
                    rawId = route.rawId,
                    snackbar = undoHost.snackbar,
                    // By name, so that leaving twice does not close the list as well.
                    onBack = { if (isShownAlone) activity.finish() else navController.popBackStack<Route.Contact>(inclusive = true) },
                    // While it fades out a screen can still be tapped. A contact being deleted must not be edited
                    // any more, and one being edited not be deleted.
                    onEdit = { rawId -> if (navController.shows(entry)) navController.navigate(Route.Edit(rawId)) { launchSingleTop = true } },
                    onExport = { rawId -> if (navController.shows(entry)) navController.navigate(Route.Export(rawId)) { launchSingleTop = true } },
                    onHistory = { rawId -> if (navController.shows(entry)) navController.navigate(Route.History(rawId)) { launchSingleTop = true } },
                    onMove = { rawId -> if (navController.shows(entry)) navController.navigate(Route.Move(rawId)) { launchSingleTop = true } },
                    onDelete = { rawIds ->
                        if (navController.shows(entry) && navController.popBackStack<Route.Contact>(inclusive = true)) undoHost.delete(rawIds)
                    },
                    onUnlinked = { result, rawIds ->
                        if (result is WriteResult.Done) undoHost.offer(R.string.unlinked) { undoText(app.writer.setLinked(rawIds, linked = true)) }
                        else undoHost.tell(R.string.unlink_failed)
                    },
                )
            }
            composable<Route.Edit> { entry ->
                val rawId = entry.toRoute<Route.Edit>().rawId.takeIf { it != Route.NEW }
                EditScreen(
                    rawId = rawId,
                    onBack = { navController.popBackStack<Route.Edit>(inclusive = true) },
                    onSaved = { outcome ->
                        // Only once, even if the form is drawn again while it is on its way out.
                        if (navController.popBackStack<Route.Edit>(inclusive = true)) when (outcome) {
                            is SaveOutcome.Created -> {
                                val contact = outcome.contact
                                if (outcome.hasLighterPhoto) undoHost.tell(R.string.saved_lighter_photo, isLong = true) else if (contact == null) undoHost.tell(R.string.saved)
                                if (contact != null) navController.navigate(Route.Contact(outcome.rawId))
                            }
                            SaveOutcome.Unchanged -> Unit
                            is SaveOutcome.Changed -> {
                                val undo = outcome.undo
                                when {
                                    !outcome.isKept && undo != null -> undoHost.offer(R.string.saved_not_kept) { undo.run(app.writer) }
                                    !outcome.isKept -> undoHost.tell(R.string.saved_not_kept, isLong = true)
                                    undo != null -> undoHost.offer(if (outcome.hasLighterPhoto) R.string.saved_lighter_photo else R.string.saved) { undo.run(app.writer) }
                                    outcome.hasLighterPhoto -> undoHost.tell(R.string.saved_in_history_lighter_photo, isLong = true)
                                    else -> undoHost.tell(R.string.saved_in_history, isLong = true)
                                }
                            }
                        }
                    },
                )
            }
            composable<Route.Import> {
                ImportScreen(onBack = { navController.popBackStack<Route.Import>(inclusive = true) }, onMessage = { undoHost.tell(it) }, onOpenFile = open)
            }
            composable<Route.Export> { entry ->
                val route = entry.toRoute<Route.Export>()
                ExportScreen(
                    rawId = route.rawId.takeIf { it != Route.ALL },
                    onBack = { navController.popBackStack<Route.Export>(inclusive = true) },
                    onMessage = { undoHost.tell(it) },
                )
            }
            composable<Route.Duplicates> { entry ->
                DuplicatesScreen(
                    viewModel = duplicatesViewModel(entry),
                    onBack = { navController.popBackStack<Route.Duplicates>(inclusive = true) },
                    onOpenPair = { pair ->
                        if (navController.shows(entry)) navController.navigate(Route.Pair(pair.a.raws.first().id, pair.b.raws.first().id)) { launchSingleTop = true }
                    },
                )
            }
            composable<Route.Pair> { entry ->
                val route = entry.toRoute<Route.Pair>()
                // The visit with its Safety copy lasts until the list of the Duplicates is left.
                val visit = remember(entry) { navController.getBackStackEntry<Route.Duplicates>() }
                val leave = { navController.shows(entry) && navController.popBackStack<Route.Pair>(inclusive = true) }
                PairScreen(
                    rawA = route.rawA,
                    rawB = route.rawB,
                    duplicates = duplicatesViewModel(visit),
                    onBack = { leave() },
                    onGone = { isOwnDoing -> if (leave() && !isOwnDoing) undoHost.tell(R.string.pair_gone) },
                    onLinked = { a, b ->
                        leave()
                        val undo = LinkUndo(a, b)
                        undoHost.offer(R.string.linked) { undoText(undo.run(app.restoring, app.writer::separate)) }
                    },
                    onMerged = {
                        leave()
                        undoHost.tell(R.string.merged, isLong = true)
                    },
                    onProblem = { undoHost.tell(it, isLong = true) },
                    onDismiss = { keys ->
                        if (leave()) {
                            app.scope.launch { app.settings.dismissPairs(keys) }
                            undoHost.offer(R.string.pair_dismissed) {
                                app.settings.restorePairs(keys)
                                R.string.pair_back
                            }
                        }
                    },
                )
            }
            composable<Route.SafetyCopies> {
                SafetyScreen(
                    onBack = { navController.popBackStack<Route.SafetyCopies>(inclusive = true) },
                    onMessage = { undoHost.tell(it) },
                    onRestore = { navController.navigate(Route.Restore(it.file.name)) { launchSingleTop = true } },
                )
            }
            composable<Route.Restore> { entry ->
                RestoreScreen(entry.toRoute<Route.Restore>().fileName, onBack = { navController.popBackStack<Route.Restore>(inclusive = true) })
            }
            composable<Route.Trash> {
                TrashScreen(
                    onBack = { navController.popBackStack<Route.Trash>(inclusive = true) },
                    onOpen = { navController.navigate(Route.TrashEntry(it.kept.file.name)) { launchSingleTop = true } },
                )
            }
            composable<Route.TrashEntry> { entry ->
                TrashEntryScreen(
                    entry.toRoute<Route.TrashEntry>().fileName,
                    onBack = { navController.popBackStack<Route.TrashEntry>(inclusive = true) },
                    onRestored = { rawId ->
                        if (navController.shows(entry) && navController.popBackStack<Route.TrashEntry>(inclusive = true)) {
                            undoHost.tell(R.string.trash_restored)
                            navController.navigate(Route.Contact(rawId))
                        }
                    },
                )
            }
            composable<Route.History> { entry ->
                HistoryScreen(
                    entry.toRoute<Route.History>().rawId,
                    onBack = { navController.popBackStack<Route.History>(inclusive = true) },
                    onDone = { result ->
                        if (navController.shows(entry) && navController.popBackStack<Route.History>(inclusive = true)) {
                            val text = when {
                                !result.isKept -> if (result.hasLostPhoto) R.string.history_not_kept_photo_lost else R.string.history_not_kept
                                result.hasLostPhoto -> R.string.history_photo_lost
                                else -> R.string.history_done
                            }
                            val before = result.before
                            val after = result.after
                            if (before != null && after != null) undoHost.offer(text) { EditUndo(before, after).run(app.writer) } else undoHost.tell(text, isLong = true)
                        }
                    },
                )
            }
            composable<Route.Move> { entry ->
                MoveScreen(entry.toRoute<Route.Move>().rawId, onBack = { navController.popBackStack<Route.Move>(inclusive = true) })
            }
            composable<Route.Accounts> {
                AccountsScreen(onBack = { navController.popBackStack<Route.Accounts>(inclusive = true) })
            }
            composable<Route.Birthdays> {
                BirthdaysScreen(
                    onBack = { navController.popBackStack<Route.Birthdays>(inclusive = true) },
                    onOpenContact = { navController.navigate(Route.Contact(it.namedAfter.id)) { launchSingleTop = true } },
                )
            }
            composable<Route.Settings> {
                SettingsScreen(
                    onBack = { navController.popBackStack<Route.Settings>(inclusive = true) },
                    onOpenInfo = { navController.navigate(Route.Info) { launchSingleTop = true } },
                )
            }
            composable<Route.Info> {
                InfoScreen(
                    onBack = { navController.popBackStack<Route.Info>(inclusive = true) },
                    onOpenLicense = { navController.navigate(Route.LicenseText(it.name)) { launchSingleTop = true } },
                    onMessage = { undoHost.tell(it) },
                )
            }
            composable<Route.LicenseText> { entry ->
                LicenseScreen(
                    License.valueOf(entry.toRoute<Route.LicenseText>().license),
                    onBack = { navController.popBackStack<Route.LicenseText>(inclusive = true) },
                )
            }
        }
    }
}

/** Whether a screen of the kind [T] is the current one. */
private inline fun <reified T : Route> NavHostController.shows(): Boolean = currentDestination?.hasRoute<T>() == true

/** Whether [entry] is the current screen and not one on its way out. */
internal fun NavHostController.shows(entry: NavBackStackEntry): Boolean = currentBackStackEntry?.id == entry.id
