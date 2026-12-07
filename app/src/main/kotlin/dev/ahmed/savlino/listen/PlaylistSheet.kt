package dev.ahmed.savlino.listen

import android.net.Uri
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.filled.Add
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import dev.ahmed.savlino.R
import dev.ahmed.savlino.locale.NezzelFormat
import dev.ahmed.savlino.playback.playlists.Playlist
import dev.ahmed.savlino.playback.playlists.validPlaylistName
import dev.ahmed.savlino.ui.theme.Space
import kotlinx.coroutines.launch
import androidx.media3.session.R as Media3

/** The Save to playlist sheet's list, for tests. */
const val PLAYLIST_PICK_TAG = "playlist_pick"

/** Save to playlist for the file at [uri] (the playing one): opens the sheet. Nothing when the file isn't a saved one. */
@Composable
internal fun SaveToPlaylistButton(uri: Uri, tint: Color = LocalContentColor.current) {
    val playlists = LocalPlaylists.current ?: return
    val library = LocalListenLibrary.current
    val item = remember(uri, library) { library.find(uri) } ?: return
    IconButton({ playlists.pick(item) }, Modifier.size(48.dp), colors = IconButtonDefaults.iconButtonColors(contentColor = tint)) {
        Icon(painterResource(Media3.drawable.media3_icon_playlist_add), stringResource(R.string.pls_save_to))
    }
}

/**
 * Save to playlist: last edited first, a tick on every playlist the file is in, New playlist always at the top and an
 * explicit Done (closing the sheet any other way changes nothing). With no playlist yet it shows only New playlist.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun PlaylistPickHost(language: String) {
    val playlists = LocalPlaylists.current ?: return
    val pick = playlists.picking ?: return
    val all by playlists.all.collectAsState()
    var naming by remember(pick) { mutableStateOf(false) }
    val sheet = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val scope = rememberCoroutineScope()
    ModalBottomSheet(playlists::dismiss, sheetState = sheet) {
        // Done slides the sheet away, then saves (and says so).
        PlaylistPickContent(pick, all, language, onNew = { naming = true }) {
            scope.launch { sheet.hide() }.invokeOnCompletion { playlists.done(pick) }
        }
    }
    // A new playlist is only named here; it is made on Done, so closing the sheet leaves nothing behind.
    if (naming) PlaylistNameDialog(R.string.pls_new, R.string.pls_create, "", { naming = false }, also = pick.fresh) { name ->
        naming = false
        pick.name(name)
    }
}

@Composable
internal fun PlaylistPickContent(pick: PlaylistPick, all: List<Playlist>?, language: String, onNew: () -> Unit, onDone: () -> Unit) {
    Column(Modifier.fillMaxWidth().navigationBarsPadding()) {
        Column(Modifier.padding(horizontal = Space.xl).padding(bottom = Space.m).semantics(mergeDescendants = true) { heading() },
            verticalArrangement = Arrangement.spacedBy(Space.xxs)) {
            Text(stringResource(R.string.pls_save_to), style = MaterialTheme.typography.titleLarge)
            Text(pick.item.displayName, Modifier.fillMaxWidth(), maxLines = 1, overflow = TextOverflow.Ellipsis,
                style = MaterialTheme.typography.bodyMedium.copy(textDirection = titleDirection(pick.item.displayName), textAlign = TextAlign.Start),
                color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        when {
            all == null -> Spacer(Modifier.height(120.dp))
            all.isEmpty() && pick.fresh.isEmpty() -> Column(Modifier.fillMaxWidth().padding(horizontal = Space.xl, vertical = Space.xl),
                horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(Space.l)) {
                Text(stringResource(R.string.pls_pick_none), style = MaterialTheme.typography.bodyLarge, textAlign = TextAlign.Center,
                    color = MaterialTheme.colorScheme.onSurfaceVariant)
                FilledTonalButton(onNew, Modifier.heightIn(min = 48.dp), contentPadding = ButtonDefaults.ButtonWithIconContentPadding) {
                    Icon(androidx.compose.material.icons.Icons.Default.Add, null, Modifier.size(ButtonDefaults.IconSize))
                    Spacer(Modifier.width(ButtonDefaults.IconSpacing))
                    Text(stringResource(R.string.pls_new))
                }
            }
            else -> {
                NewPlaylistRow(48.dp, onNew)
                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                Text(stringResource(R.string.pls_recent), Modifier.fillMaxWidth().padding(horizontal = Space.xl, vertical = Space.s).semantics { heading() },
                    style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                LazyColumn(Modifier.weight(1f, fill = false).testTag(PLAYLIST_PICK_TAG)) {
                    // Named here and not made yet: on top, ticked; unticking drops it.
                    items(pick.fresh, key = { "new-$it" }) { name ->
                        PickRow(name, 0, language, chosen = true, { PlainCover(48.dp, 10.dp, playlist = true) }) { pick.drop(name) }
                    }
                    items(all, key = { it.id }) { playlist ->
                        PickRow(playlist.name, playlist.entries.size, language, playlist.id in pick.chosen,
                            { PlaylistCover(playlist, 48.dp, 10.dp) }) { pick.toggle(playlist.id) }
                    }
                }
                Button(onDone, Modifier.fillMaxWidth().padding(horizontal = Space.xl, vertical = Space.m).heightIn(min = 48.dp)) {
                    Text(stringResource(R.string.pls_done))
                }
            }
        }
    }
}

@Composable
private fun PickRow(name: String, count: Int, language: String, chosen: Boolean, cover: @Composable () -> Unit, onToggle: () -> Unit) {
    Row(Modifier.fillMaxWidth().heightIn(min = 64.dp)
        .toggleable(chosen, role = Role.Checkbox) { onToggle() }
        .padding(horizontal = Space.xl, vertical = Space.s),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(Space.l)) {
        cover()
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(Space.xxs)) {
            Text(name, Modifier.fillMaxWidth(), maxLines = 1, overflow = TextOverflow.Ellipsis,
                style = MaterialTheme.typography.bodyLarge.copy(textDirection = titleDirection(name), textAlign = TextAlign.Start))
            Text(pluralStringResource(R.plurals.listen_count, count, NezzelFormat.count(count, language)),
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Checkbox(chosen, null, Modifier.clearAndSetSemantics {})
    }
}


/** "New playlist" as the first row of a list: a plus on a tile, in the accent color. */
@Composable
internal fun NewPlaylistRow(tile: Dp, onClick: () -> Unit) {
    Row(Modifier.fillMaxWidth().heightIn(min = 64.dp).clickable(role = Role.Button, onClick = onClick)
        .padding(horizontal = Space.xl, vertical = Space.s), verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(Space.l)) {
        Box(Modifier.size(tile).background(MaterialTheme.colorScheme.secondaryContainer, RoundedCornerShape(10.dp)), contentAlignment = Alignment.Center) {
            Icon(androidx.compose.material.icons.Icons.Default.Add, null, tint = MaterialTheme.colorScheme.onSecondaryContainer)
        }
        Text(stringResource(R.string.pls_new), style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.primary)
    }
}

/** A playlist's picture: its first file's cover, or a teal tile with a list-and-note glyph while it is empty. */
@Composable
internal fun PlaylistCover(playlist: Playlist, size: Dp, corner: Dp) {
    val first = playlist.entries.firstOrNull()
    if (first != null) EntryCover(first.uri, size, corner, playlist = true) else PlainCover(size, corner, playlist = true)
}

/**
 * A playlist name: 1 to 60 letters, not one already used (any case). [confirm] gets the name as typed; the store trims it.
 */
@Composable
internal fun PlaylistNameDialog(title: Int, confirm: Int, initial: String, onDismiss: () -> Unit, also: List<String> = emptyList(),
                                onConfirm: (String) -> Unit) {
    val playlists = LocalPlaylists.current
    val all by (playlists?.all ?: remember { kotlinx.coroutines.flow.MutableStateFlow(emptyList<Playlist>()) }).collectAsState()
    var name by remember { mutableStateOf(TextFieldValue(initial, TextRange(0, initial.length))) }
    val trimmed = name.text.trim()
    val taken = trimmed.isNotEmpty() && trimmed != initial.trim() && (all.orEmpty().map { it.name } + also).any { it.equals(trimmed, ignoreCase = true) }
    val valid = validPlaylistName(name.text) && !taken && trimmed != initial.trim()
    val focus = remember { FocusRequester() }
    LaunchedEffect(Unit) { focus.requestFocus() }
    AlertDialog(onDismiss, title = { Text(stringResource(title)) },
        text = {
            OutlinedTextField(name, { next ->
                // Typing stops at 60 letters rather than turning the name red.
                if (next.text.codePointCount(0, next.text.length) <= 60) name = next
            }, Modifier.fillMaxWidth().focusRequester(focus), label = { Text(stringResource(R.string.pls_name)) }, singleLine = true,
                isError = taken, supportingText = if (taken) { { Text(stringResource(R.string.pls_name_taken)) } } else null,
                keyboardOptions = KeyboardOptions(KeyboardCapitalization.Sentences, imeAction = ImeAction.Done),
                keyboardActions = KeyboardActions(onDone = { if (valid) onConfirm(name.text) }))
        },
        confirmButton = { TextButton({ onConfirm(name.text) }, enabled = valid) { Text(stringResource(confirm)) } },
        dismissButton = { TextButton(onDismiss) { Text(stringResource(R.string.cancel)) } })
}
