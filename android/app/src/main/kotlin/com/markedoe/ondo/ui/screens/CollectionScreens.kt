package com.markedoe.ondo.ui.screens

import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyGridScope
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.CollectionsBookmark
import androidx.compose.material.icons.rounded.MoreVert
import androidx.compose.material.icons.rounded.People
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Checkbox
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.markedoe.ondo.R
import com.markedoe.ondo.diagnostics.PageMark
import com.markedoe.ondo.diagnostics.PageState
import com.markedoe.ondo.ui.components.ChannelLogo
import com.markedoe.ondo.ui.components.PersonTile
import com.markedoe.ondo.ui.components.PosterCard
import com.markedoe.ondo.ui.components.rememberShelfMetrics
import com.markedoe.ondo.ui.model.ChannelRow
import com.markedoe.ondo.ui.model.PersonRow
import com.markedoe.ondo.ui.model.ShowcaseItem
import com.markedoe.ondo.ui.tv.focusFrame
import com.markedoe.ondo.ui.tv.TvTextInput
import com.markedoe.ondo.ui.tv.focusMemory
import com.markedoe.ondo.ui.tv.isTelevision
import com.markedoe.ondo.ui.tv.keepsToItsLine

/** A collection in My List: its name, how many items of the current playlist it holds, and whether every profile shares it. */
data class CollectionRow(val id: String, val name: String, val count: Int, val shared: Boolean = false)

/** A collection offered on a movie or series page, ticked when it holds the item. */
data class CollectionChoice(val id: String, val name: String, val contains: Boolean, val shared: Boolean = false)

data class CollectionUiState(
    val id: String,
    val name: String,
    val movies: List<ShowcaseItem> = emptyList(),
    val series: List<ShowcaseItem> = emptyList(),
    val channels: List<ChannelRow> = emptyList(),
    /** The actors and directors in it, whatever the playlist. */
    val people: List<PersonRow> = emptyList(),
    /** Shared with every profile (docs/PROFILES.md, "Shared lists"). */
    val shared: Boolean = false,
    /** The open profile may rename or delete it (a Kids profile only sees a shared one). */
    val canEdit: Boolean = true,
    /** The "Shared with all profiles" switch shows: two profiles or more (or shared), not a Kids profile. */
    val canShare: Boolean = false,
) {
    val isEmpty: Boolean get() = movies.isEmpty() && series.isEmpty() && channels.isEmpty() && people.isEmpty()
}

class CollectionActions(
    val onBack: () -> Unit = {},
    val onOpen: (ShowcaseItem) -> Unit = {},
    val onPlayChannel: (ChannelRow) -> Unit = {},
    val onPerson: (String) -> Unit = {},
    val onRename: (String) -> Unit = {},
    val onDelete: () -> Unit = {},
    /** Shares it with every profile (true), or takes it back into the open profile (false). */
    val onShare: (Boolean) -> Unit = {},
)

/** The small mark of a collection shared with every profile. */
@Composable
fun SharedMark(modifier: Modifier = Modifier) {
    Icon(
        Icons.Rounded.People,
        contentDescription = stringResource(R.string.shared_collection),
        tint = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = modifier.size(18.dp).testTag("sharedMark"),
    )
}

/**
 * One collection: its movies, series and channels, with Rename and Delete in the menu, and the "Shared with all profiles"
 * switch. A Kids profile sees a shared collection without either.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun CollectionScreen(state: CollectionUiState, actions: CollectionActions) {
    val metrics = rememberShelfMetrics()
    var menu by remember { mutableStateOf(false) }
    var renaming by rememberSaveable { mutableStateOf(false) }
    var deleting by rememberSaveable { mutableStateOf(false) }
    var unsharing by rememberSaveable { mutableStateOf(false) }
    // Taking it back asks first: the other profiles lose it.
    fun share(on: Boolean) {
        if (on) actions.onShare(true) else unsharing = true
    }
    val grid = rememberLazyGridState()
    LazyVerticalGrid(
        state = grid,
        columns = GridCells.Adaptive(if (metrics.compact) 108.dp else 150.dp),
        contentPadding = PaddingValues(start = metrics.gutter, end = metrics.gutter, bottom = 32.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp),
        modifier = Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.statusBars).testTag("collection"),
    ) {
        fullWidth {
            TopAppBar(
                title = {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text(state.name, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f, fill = false))
                        if (state.shared) SharedMark()
                    }
                },
                navigationIcon = {
                    IconButton(onClick = actions.onBack, modifier = Modifier.focusFrame(CircleShape)) { Icon(Icons.AutoMirrored.Rounded.ArrowBack, contentDescription = stringResource(R.string.back)) }
                },
                actions = {
                    if (state.canEdit) Box {
                        IconButton(onClick = { menu = true }, modifier = Modifier.testTag("collectionMenu").focusFrame(CircleShape)) {
                            Icon(Icons.Rounded.MoreVert, contentDescription = stringResource(R.string.more))
                        }
                        DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                            DropdownMenuItem(text = { Text(stringResource(R.string.rename_collection)) }, onClick = { menu = false; renaming = true })
                            if (state.canShare) {
                                DropdownMenuItem(
                                    text = { Text(stringResource(R.string.shared_with_all_profiles)) },
                                    trailingIcon = { Checkbox(checked = state.shared, onCheckedChange = null) },
                                    onClick = { menu = false; share(!state.shared) },
                                    modifier = Modifier.testTag("sharedMenuItem"),
                                )
                            }
                            DropdownMenuItem(
                                text = { Text(stringResource(R.string.delete_collection), color = MaterialTheme.colorScheme.error) },
                                onClick = { menu = false; deleting = true },
                            )
                        }
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(containerColor = Color.Transparent),
                windowInsets = WindowInsets(0),
                modifier = Modifier.keepsToItsLine(),
            )
        }
        if (state.canShare) {
            fullWidth {
                ListItem(
                    headlineContent = { Text(stringResource(R.string.shared_with_all_profiles)) },
                    leadingContent = { Icon(Icons.Rounded.People, contentDescription = null) },
                    trailingContent = { Switch(checked = state.shared, onCheckedChange = null) },
                    modifier = Modifier.focusFrame(RoundedCornerShape(10.dp), grow = 1.02f).clip(RoundedCornerShape(10.dp))
                        .toggleable(value = state.shared, role = Role.Switch, onValueChange = ::share).testTag("sharedSwitch"),
                )
            }
        }
        posters(R.string.movies, state.movies, actions.onOpen, grid)
        posters(R.string.series, state.series, actions.onOpen, grid)
        if (state.channels.isNotEmpty()) {
            fullWidth { Text(stringResource(R.string.channels), style = MaterialTheme.typography.titleLarge) }
            items(state.channels, key = { it.channel.id }, span = { GridItemSpan(maxLineSpan) }) { row -> ChannelLine(row, actions.onPlayChannel) }
        }
        if (state.people.isNotEmpty()) {
            fullWidth { Text(stringResource(R.string.people), style = MaterialTheme.typography.titleLarge) }
            items(state.people, key = { "person:${it.name}" }) { person -> PersonTile(person, onClick = { actions.onPerson(person.name) }, modifier = Modifier.keepsToItsLine(grid, "person:${person.name}")) }
        }
        if (state.isEmpty) {
            fullWidth {
                Column(Modifier.padding(vertical = 24.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    PageMark(PageState.EMPTY)
                    Text(stringResource(R.string.empty_collection), style = MaterialTheme.typography.titleMedium)
                    Text(stringResource(R.string.empty_collection_hint), color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
        }
    }
    if (renaming) {
        CollectionNameDialog(
            title = stringResource(R.string.rename_collection),
            initial = state.name,
            confirm = stringResource(R.string.rename),
            onConfirm = { renaming = false; actions.onRename(it) },
            onDismiss = { renaming = false },
        )
    }
    if (deleting) {
        AlertDialog(
            onDismissRequest = { deleting = false },
            title = { Text(stringResource(if (state.shared) R.string.delete_shared_collection_confirm else R.string.delete_collection_confirm)) },
            text = { Text(state.name) },
            confirmButton = {
                TextButton(onClick = { deleting = false; actions.onDelete() }, modifier = Modifier.focusFrame(CircleShape)) {
                    Text(stringResource(R.string.delete), color = MaterialTheme.colorScheme.error)
                }
            },
            dismissButton = { TextButton(onClick = { deleting = false }, modifier = Modifier.focusFrame(CircleShape)) { Text(stringResource(R.string.cancel)) } },
        )
    }
    if (unsharing) {
        AlertDialog(
            onDismissRequest = { unsharing = false },
            title = { Text(stringResource(R.string.unshare_collection_confirm)) },
            text = { Text(stringResource(R.string.unshare_collection_explanation, state.name)) },
            confirmButton = {
                TextButton(onClick = { unsharing = false; actions.onShare(false) }, modifier = Modifier.testTag("confirmUnshare").focusFrame(CircleShape)) {
                    Text(stringResource(R.string.stop_sharing))
                }
            },
            dismissButton = { TextButton(onClick = { unsharing = false }, modifier = Modifier.focusFrame(CircleShape)) { Text(stringResource(R.string.cancel)) } },
        )
    }
}

/** The Collections part of My List: a button to make one, then each collection. */
fun LazyGridScope.collectionRows(rows: List<CollectionRow>, onOpen: (String) -> Unit, onNew: () -> Unit) {
    fullWidth {
        ListItem(
            headlineContent = { Text(stringResource(R.string.new_collection), color = MaterialTheme.colorScheme.primary) },
            leadingContent = { Icon(Icons.Rounded.Add, contentDescription = null, tint = MaterialTheme.colorScheme.primary) },
            modifier = Modifier.focusMemory("collection:new").focusFrame(RoundedCornerShape(10.dp), grow = 1.02f).clip(RoundedCornerShape(10.dp)).clickable(onClick = onNew).testTag("newCollection"),
        )
    }
    items(rows, key = { it.id }, span = { GridItemSpan(maxLineSpan) }) { row ->
        ListItem(
            headlineContent = { Text(row.name, maxLines = 1, overflow = TextOverflow.Ellipsis) },
            leadingContent = { Icon(Icons.Rounded.CollectionsBookmark, contentDescription = null) },
            trailingContent = {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (row.shared) SharedMark()
                    Text(row.count.toString(), color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            },
            modifier = Modifier.focusMemory("collection:${row.id}").focusFrame(RoundedCornerShape(10.dp), grow = 1.02f).clip(RoundedCornerShape(10.dp)).clickable { onOpen(row.id) }.testTag("collection-${row.name}"),
        )
    }
    if (rows.isEmpty()) {
        fullWidth {
            Column(Modifier.padding(vertical = 24.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                PageMark(PageState.EMPTY)
                Text(stringResource(R.string.no_collections), style = MaterialTheme.typography.titleMedium)
                Text(stringResource(R.string.no_collections_hint), color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
    }
}

/** On a movie or series page: tick the collections that hold it, or make a new one with it. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun CollectionPicker(
    choices: List<CollectionChoice>,
    onToggle: (String) -> Unit,
    onNew: (String) -> Unit,
    onDismiss: () -> Unit,
    /** The name a new collection is offered (the person's, on a person's page); else "Collection N". */
    suggestedName: String? = null,
) {
    var naming by rememberSaveable { mutableStateOf(false) }
    ModalBottomSheet(onDismissRequest = onDismiss) {
        Column(Modifier.fillMaxWidth().navigationBarsPadding().padding(bottom = 16.dp).testTag("collectionPicker")) {
            Text(
                stringResource(R.string.add_to_collection),
                style = MaterialTheme.typography.titleLarge,
                modifier = Modifier.padding(horizontal = 24.dp, vertical = 8.dp),
            )
            choices.forEach { choice ->
                ListItem(
                    headlineContent = { Text(choice.name, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                    trailingContent = { Checkbox(checked = choice.contains, onCheckedChange = null) },
                    modifier = Modifier
                        .focusFrame(RoundedCornerShape(12.dp), grow = 1f).toggleable(value = choice.contains, role = Role.Checkbox, onValueChange = { onToggle(choice.id) })
                        .testTag("pick-${choice.name}"),
                )
            }
            ListItem(
                headlineContent = { Text(stringResource(R.string.new_collection), color = MaterialTheme.colorScheme.primary) },
                leadingContent = { Icon(Icons.Rounded.Add, contentDescription = null, tint = MaterialTheme.colorScheme.primary) },
                modifier = Modifier.focusFrame(RoundedCornerShape(12.dp), grow = 1f).clickable { naming = true }.testTag("pickNewCollection"),
            )
        }
    }
    if (naming) {
        CollectionNameDialog(
            title = stringResource(R.string.new_collection),
            initial = suggestedName ?: stringResource(R.string.collection_default_name, choices.size + 1),
            confirm = stringResource(R.string.create),
            onConfirm = { naming = false; onNew(it) },
            onDismiss = { naming = false },
        )
    }
}

/** Asks for a collection's name. */
@Composable
fun CollectionNameDialog(title: String, initial: String, confirm: String, onConfirm: (String) -> Unit, onDismiss: () -> Unit) {
    var name by rememberSaveable { mutableStateOf(initial) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = { CollectionNameField(name, { name = it }, onConfirm) },
        confirmButton = { TextButton(onClick = { onConfirm(name.trim()) }, enabled = name.isNotBlank(), modifier = Modifier.focusFrame(CircleShape)) { Text(confirm) } },
        dismissButton = { TextButton(onClick = onDismiss, modifier = Modifier.focusFrame(CircleShape)) { Text(stringResource(R.string.cancel)) } },
    )
}

/** The name's field of [CollectionNameDialog]: the keyboard's Done makes the collection ([onConfirm]). */
@Composable
internal fun CollectionNameField(name: String, onName: (String) -> Unit, onConfirm: (String) -> Unit) {
    if (isTelevision()) {
        // With no name, Done closes the keyboard on the field.
        TvTextInput(
            value = name,
            onValueChange = onName,
            label = stringResource(R.string.name),
            onImeAction = { if (name.isNotBlank()) onConfirm(name.trim()) },
            moveOn = false,
            modifier = Modifier.testTag("collectionName"),
        )
    } else {
        OutlinedTextField(
            value = name,
            onValueChange = onName,
            singleLine = true,
            label = { Text(stringResource(R.string.name)) },
            // The keyboard's Done makes the collection.
            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
            keyboardActions = KeyboardActions(onDone = { if (name.isNotBlank()) onConfirm(name.trim()) }),
            modifier = Modifier.testTag("collectionName"),
        )
    }
}

private fun LazyGridScope.fullWidth(content: @Composable () -> Unit) = item(span = { GridItemSpan(maxLineSpan) }) { content() }

private fun LazyGridScope.posters(title: Int, posters: List<ShowcaseItem>, onOpen: (ShowcaseItem) -> Unit, grid: LazyGridState) {
    if (posters.isEmpty()) return
    fullWidth { Text(stringResource(title), style = MaterialTheme.typography.titleLarge) }
    items(posters, key = { it.key }) { item -> PosterCard(item, width = null, onClick = { onOpen(item) }, modifier = Modifier.keepsToItsLine(grid, item.key), showsTitle = true) }
}

@Composable
private fun ChannelLine(row: ChannelRow, onPlay: (ChannelRow) -> Unit) {
    Row(
        Modifier.fillMaxWidth().focusMemory("channel:${row.channel.id}").focusFrame(RoundedCornerShape(10.dp), grow = 1.02f).clip(RoundedCornerShape(10.dp)).clickable { onPlay(row) }.padding(vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            Modifier.size(width = 72.dp, height = 48.dp).clip(RoundedCornerShape(8.dp)).background(MaterialTheme.colorScheme.surfaceVariant).padding(6.dp),
            contentAlignment = Alignment.Center,
        ) { ChannelLogo(url = row.channel.logoUrl, name = row.channel.name, ground = 6.dp, corner = 8.dp) }
        Column(Modifier.weight(1f).padding(start = 12.dp)) {
            Text(row.channel.name, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
            row.nowTitle?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis) }
        }
    }
}
