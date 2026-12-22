package eu.clearcontacts.app.ui.list

import androidx.activity.compose.BackHandler
import androidx.annotation.StringRes
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FloatingActionButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TextField
import androidx.compose.material3.TextFieldDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import eu.clearcontacts.app.R
import eu.clearcontacts.app.core.Contact
import eu.clearcontacts.app.core.NameOrder
import eu.clearcontacts.app.core.title
import eu.clearcontacts.app.ui.Avatar
import eu.clearcontacts.app.ui.groupShape
import eu.clearcontacts.app.ui.theme.clearColors
import kotlinx.coroutines.launch

/** An entry of the ⋮ menu. */
class MenuEntry(@param:StringRes val label: Int, val onClick: () -> Unit)

/**
 * All visible Contacts with a search field. What leads to another screen only appears once it is
 * given: the ⋮ menu with [menu] entries, (+) with [onAdd], tappable rows with [onOpenContact].
 */
@Composable
fun ListScreen(
    menu: List<MenuEntry> = emptyList(),
    onAdd: (() -> Unit)? = null,
    onOpenContact: ((Contact) -> Unit)? = null,
    snackbar: SnackbarHostState,
    viewModel: ListViewModel = viewModel(),
) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    // Kept here, so that the list stands where it was after a search.
    val listState = rememberLazyListState()
    BackHandler(enabled = viewModel.query.isNotEmpty()) { viewModel.query = "" }
    val c = clearColors
    Scaffold(
        containerColor = c.page,
        contentWindowInsets = WindowInsets.safeDrawing,
        snackbarHost = { SnackbarHost(snackbar) },
        topBar = { SearchBar(viewModel.query, onQueryChange = { viewModel.query = it }, menu) },
        floatingActionButton = {
            if (onAdd != null) {
                FloatingActionButton(onClick = onAdd, containerColor = c.action, contentColor = c.onAction) {
                    Icon(Icons.Filled.Add, contentDescription = stringResource(R.string.add_contact))
                }
            }
        },
    ) { padding ->
        val content = state.content
        val search = state.search
        Box(Modifier.fillMaxSize().padding(padding)) {
            when {
                content == null -> Unit
                state.allHidden -> Message(stringResource(R.string.empty_hidden))
                content.jumps.isEmpty() -> Message(stringResource(R.string.empty_contacts))
                search == null -> Groups(content, listState, state.displayOrder, onOpenContact)
                search.hits.isEmpty() -> Message(stringResource(R.string.empty_search))
                else -> Hits(search, state.displayOrder, onOpenContact)
            }
        }
    }
}

@Composable
private fun SearchBar(query: String, onQueryChange: (String) -> Unit, menu: List<MenuEntry>) {
    val c = clearColors
    val keyboard = LocalSoftwareKeyboardController.current
    Row(
        Modifier
            .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Top + WindowInsetsSides.Horizontal))
            .padding(start = 16.dp, end = if (menu.isEmpty()) 16.dp else 4.dp, top = 8.dp, bottom = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        TextField(
            value = query,
            onValueChange = onQueryChange,
            modifier = Modifier.weight(1f),
            placeholder = { Text(stringResource(R.string.search)) },
            leadingIcon = { Icon(Icons.Filled.Search, contentDescription = null) },
            trailingIcon = {
                if (query.isNotEmpty()) {
                    IconButton(onClick = { onQueryChange("") }) {
                        Icon(Icons.Filled.Close, contentDescription = stringResource(R.string.search_clear))
                    }
                }
            },
            singleLine = true,
            shape = CircleShape,
            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
            keyboardActions = KeyboardActions(onSearch = { keyboard?.hide() }),
            colors = TextFieldDefaults.colors(
                focusedContainerColor = c.raised, unfocusedContainerColor = c.raised,
                focusedIndicatorColor = Color.Transparent, unfocusedIndicatorColor = Color.Transparent,
                focusedLeadingIconColor = c.mark, unfocusedLeadingIconColor = c.mark,
                focusedPlaceholderColor = c.body, unfocusedPlaceholderColor = c.body,
            ),
        )
        if (menu.isNotEmpty()) Menu(menu)
    }
}

@Composable
private fun Menu(entries: List<MenuEntry>) {
    var open by remember { mutableStateOf(false) }
    Box {
        IconButton(onClick = { open = true }) {
            Icon(Icons.Filled.MoreVert, contentDescription = stringResource(R.string.menu_more), tint = clearColors.heading)
        }
        DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
            entries.forEach { entry ->
                DropdownMenuItem(
                    text = { Text(stringResource(entry.label)) },
                    onClick = {
                        open = false
                        entry.onClick()
                    },
                )
            }
        }
    }
}

/** The whole list, with the letter bar beside it. */
@Composable
private fun Groups(
    content: ListContent,
    listState: LazyListState,
    displayOrder: NameOrder,
    onOpenContact: ((Contact) -> Unit)?,
) {
    val scope = rememberCoroutineScope()
    val favorites = stringResource(R.string.favorites)
    LazyColumn(Modifier.fillMaxSize(), listState, contentPadding = ListPadding) {
        if (content.favorites.isNotEmpty()) group("favorites", favorites, content.favorites, displayOrder, onOpenContact)
        content.sections.forEach { group(it.label, it.label, it.contacts, displayOrder, onOpenContact) }
    }
    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.CenterEnd) {
        LetterBar(content.jumps, onJump = { scope.launch { listState.scrollToItem(it.itemIndex) } })
    }
}

/** Room for (+) below the last row. */
private val ListPadding = PaddingValues(bottom = 96.dp)

private fun LazyListScope.group(
    key: String,
    title: String,
    contacts: List<Contact>,
    displayOrder: NameOrder,
    onOpenContact: ((Contact) -> Unit)?,
) {
    stickyHeader(key = "header-$key", contentType = "header") {
        Text(
            title.uppercase(),
            style = MaterialTheme.typography.labelLarge,
            color = clearColors.body,
            modifier = Modifier
                .fillMaxWidth()
                // Rows scroll away underneath.
                .background(clearColors.page)
                .padding(start = 32.dp, end = 32.dp, top = 12.dp, bottom = 8.dp)
                .semantics { heading() },
        )
    }
    itemsIndexed(contacts, key = { _, it -> it.id }, contentType = { _, _ -> "contact" }) { index, contact ->
        ContactRow(
            contact, displayOrder, foundIn = null, groupShape(index, contacts.size), onOpenContact,
            Modifier.padding(start = 16.dp, end = TOUCH_SIZE),
        )
    }
}

@Composable
private fun Hits(search: SearchResult, displayOrder: NameOrder, onOpenContact: ((Contact) -> Unit)?) {
    // Every query starts at the top.
    key(search.query) {
        LazyColumn(Modifier.fillMaxSize(), rememberLazyListState(), contentPadding = ListPadding) {
            itemsIndexed(search.hits, key = { _, it -> it.contact.id }) { index, hit ->
                ContactRow(
                    hit.contact, displayOrder, hit.foundIn, groupShape(index, search.hits.size), onOpenContact,
                    Modifier.padding(horizontal = 16.dp),
                )
            }
        }
    }
}

@Composable
private fun ContactRow(
    contact: Contact,
    displayOrder: NameOrder,
    foundIn: String?,
    shape: Shape,
    onOpenContact: ((Contact) -> Unit)?,
    modifier: Modifier,
) {
    val c = clearColors
    val title = contact.title(displayOrder)
    Row(
        modifier
            .fillMaxWidth()
            .clip(shape)
            .background(c.raised)
            .then(if (onOpenContact != null) Modifier.clickable { onOpenContact(contact) } else Modifier.semantics(mergeDescendants = true) { })
            .heightIn(min = 56.dp)
            .padding(horizontal = 16.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Avatar(contact, title)
        Spacer(Modifier.width(16.dp))
        Column(Modifier.weight(1f)) {
            Text(
                title ?: stringResource(R.string.no_name),
                style = MaterialTheme.typography.titleMedium,
                color = c.heading,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
            foundIn?.let {
                Text(it, style = MaterialTheme.typography.bodyMedium, color = c.body, maxLines = 2, overflow = TextOverflow.Ellipsis)
            }
        }
    }
}

/** Says why there is nothing to see. */
@Composable
private fun Message(text: String) {
    Box(Modifier.fillMaxSize().padding(horizontal = 32.dp), contentAlignment = Alignment.Center) {
        Text(
            text,
            style = MaterialTheme.typography.bodyLarge,
            color = clearColors.body,
            textAlign = TextAlign.Center,
            modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
        )
    }
}
