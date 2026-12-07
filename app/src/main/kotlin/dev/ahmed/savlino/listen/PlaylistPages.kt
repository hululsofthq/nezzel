package dev.ahmed.savlino.listen

import androidx.activity.compose.BackHandler
import androidx.compose.animation.core.VisibilityThreshold
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.Add
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.zIndex
import dev.ahmed.savlino.R
import dev.ahmed.savlino.locale.NezzelFormat
import dev.ahmed.savlino.playback.QueueEntry
import dev.ahmed.savlino.playback.playlists.Playlist
import dev.ahmed.savlino.ui.theme.Space
import androidx.media3.session.R as Media3

/** The playlist page's list, for tests. */
const val PLAYLIST_PAGE_TAG = "playlist_page"

/** Which playlist page shows: every playlist, or one. */
internal sealed interface PlaylistsPage {
    data object All : PlaylistsPage
    data class One(val id: String) : PlaylistsPage
}

/**
 * Downloads › Audio › Playlists: every playlist, and one playlist's page. Back goes from a playlist to the list, then out.
 * [onClose] leaves the pages (Back from the list, Go to Downloads from an empty playlist).
 */
@Composable
internal fun PlaylistsPages(page: PlaylistsPage, language: String, onPage: (PlaylistsPage) -> Unit, onClose: () -> Unit,
                            modifier: Modifier = Modifier) {
    val playlists = LocalPlaylists.current ?: return
    val all by playlists.all.collectAsState()
    // Only while the Downloads tab shows: a hidden tab keeps its pages but never takes Back.
    BackHandler(dev.ahmed.savlino.ui.nav.LocalTabShown.current.value) { if (page is PlaylistsPage.One) onPage(PlaylistsPage.All) else onClose() }
    Surface(modifier.fillMaxSize(), color = MaterialTheme.colorScheme.surface) {
        when (page) {
            PlaylistsPage.All -> PlaylistList(all, language, { onPage(PlaylistsPage.One(it)) }, onClose)
            is PlaylistsPage.One -> {
                val playlist = all?.firstOrNull { it.id == page.id }
                // Deleted (here or by a restore): back to the list.
                if (all != null && playlist == null) LaunchedEffect(page) { onPage(PlaylistsPage.All) }
                if (playlist != null) PlaylistDetail(playlists, playlist, language, { onPage(PlaylistsPage.All) }, onClose)
            }
        }
    }
}

@Composable
private fun PageBar(title: String?, onBack: () -> Unit, actions: @Composable RowScope.() -> Unit = {}) {
    Row(Modifier.fillMaxWidth().heightIn(min = 64.dp).padding(horizontal = Space.xs), verticalAlignment = Alignment.CenterVertically) {
        IconButton(onBack, Modifier.size(48.dp)) { Icon(Icons.AutoMirrored.Filled.ArrowBack, stringResource(R.string.back)) }
        Text(title.orEmpty(), Modifier.weight(1f).padding(horizontal = Space.s).semantics { heading() }, maxLines = 1,
            overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.titleLarge)
        actions()
    }
}

/** "12 files · 48 min": the length only when every file's is known. */
@Composable
private fun playlistMeta(playlist: Playlist, language: String): String {
    val library = LocalListenLibrary.current
    val total = remember(playlist.entries, library) { knownLength(playlist.entries, library)?.takeIf { it > 0 } }
    val count = pluralStringResource(R.plurals.listen_count, playlist.entries.size, NezzelFormat.count(playlist.entries.size, language))
    return listOfNotNull(count, total?.let { queueLength(it, language) }).joinToString(stringResource(R.string.separator))
}

@Composable
private fun PlaylistList(all: List<Playlist>?, language: String, onOpen: (String) -> Unit, onBack: () -> Unit) {
    val playlists = LocalPlaylists.current ?: return
    var naming by remember { mutableStateOf(false) }
    Column(Modifier.fillMaxSize()) {
        PageBar(stringResource(R.string.pls_title), onBack)
        when {
            all == null -> Unit
            all.isEmpty() -> EmptyPage(R.drawable.ic_queue_music, R.string.pls_none_title, R.string.pls_none_body) {
                Button({ naming = true }, Modifier.heightIn(min = 48.dp), contentPadding = ButtonDefaults.ButtonWithIconContentPadding) {
                    Icon(androidx.compose.material.icons.Icons.Default.Add, null, Modifier.size(ButtonDefaults.IconSize))
                    Spacer(Modifier.width(ButtonDefaults.IconSpacing))
                    Text(stringResource(R.string.pls_new))
                }
            }
            else -> LazyColumn(Modifier.fillMaxSize().widthIn(max = 720.dp).testTag(PLAYLIST_PAGE_TAG), contentPadding = PaddingValues(bottom = Space.xxl)) {
                // Typed: a scrolled-off "new" row's slot is never reused for a playlist row (or the other way).
                item("new", "new") { NewPlaylistRow(64.dp) { naming = true } }
                items(all, key = { it.id }, contentType = { "playlist" }) { playlist ->
                    val meta = playlistMeta(playlist, language)
                    val openLabel = stringResource(R.string.pls_open, playlist.name)
                    Row(Modifier.fillMaxWidth().heightIn(min = 80.dp).clickable(onClickLabel = openLabel, role = Role.Button) { onOpen(playlist.id) }
                        .padding(horizontal = Space.xl, vertical = Space.s),
                        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(Space.l)) {
                        PlaylistCover(playlist, 64.dp, 12.dp)
                        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(Space.xxs)) {
                            Text(playlist.name, Modifier.fillMaxWidth(), maxLines = 2, overflow = TextOverflow.Ellipsis,
                                style = MaterialTheme.typography.bodyLarge.copy(textDirection = titleDirection(playlist.name), textAlign = TextAlign.Start))
                            Text(meta, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                    }
                }
            }
        }
    }
    if (naming) PlaylistNameDialog(R.string.pls_new, R.string.pls_create, "", { naming = false }) { name ->
        naming = false
        playlists.createEmpty(name)
    }
}

@Composable
private fun EmptyPage(icon: Int, title: Int, body: Int, action: @Composable () -> Unit) {
    Column(Modifier.fillMaxWidth().padding(horizontal = Space.xl, vertical = Space.xxl * 2), horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(Space.s)) {
        Icon(painterResource(icon), null, Modifier.size(48.dp), tint = MaterialTheme.colorScheme.primary)
        Spacer(Modifier.height(Space.s))
        Text(stringResource(title), style = MaterialTheme.typography.titleLarge, textAlign = TextAlign.Center)
        Text(stringResource(body), Modifier.widthIn(max = 320.dp), style = MaterialTheme.typography.bodyMedium, textAlign = TextAlign.Center,
            color = MaterialTheme.colorScheme.onSurfaceVariant)
        Spacer(Modifier.height(Space.s))
        action()
    }
}

/** One playlist: its picture and name, Play all and Shuffle, then its files to reorder, swipe away or play from. */
@Composable
private fun PlaylistDetail(playlists: PlaylistsState, playlist: Playlist, language: String, onBack: () -> Unit, onClose: () -> Unit) {
    val list = rememberLazyListState()
    val haptics = LocalHapticFeedback.current
    val reorder = remember(list) { QueueReorder(list, haptics).also { it.sync(playlist.entries) } }
    val entries by rememberUpdatedState(playlist.entries)
    SideEffect { reorder.sync(playlist.entries) }
    ReorderAutoScroll(reorder, list)
    var menu by remember { mutableStateOf(false) }
    var renaming by remember { mutableStateOf(false) }
    var deleting by remember { mutableStateOf(false) }
    val listen = LocalListen.current
    val rowSpec = spring(1f, 1400f, IntOffset.VisibilityThreshold)
    Column(Modifier.fillMaxSize()) {
        PageBar(null, onBack) {
            Box {
                IconButton({ menu = true }, Modifier.size(48.dp)) { Icon(Icons.Default.MoreVert, stringResource(R.string.pls_more)) }
                DropdownMenu(menu, { menu = false }) {
                    DropdownMenuItem({ Text(stringResource(R.string.pls_rename)) }, { menu = false; renaming = true },
                        leadingIcon = { Icon(painterResource(R.drawable.ic_ms_edit), null) })
                    DropdownMenuItem({ Text(stringResource(R.string.pls_delete)) }, { menu = false; deleting = true },
                        leadingIcon = { Icon(painterResource(R.drawable.ic_ms_delete), null) })
                }
            }
        }
        LazyColumn(Modifier.fillMaxSize().widthIn(max = 720.dp).testTag(PLAYLIST_PAGE_TAG), state = list, contentPadding = PaddingValues(bottom = Space.xxl)) {
            item("head", "head") {
                Row(Modifier.fillMaxWidth().padding(horizontal = Space.xl).padding(bottom = Space.l), verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(Space.l)) {
                    PlaylistCover(playlist, 112.dp, 16.dp)
                    Column(Modifier.weight(1f).semantics(mergeDescendants = true) { heading() }, verticalArrangement = Arrangement.spacedBy(Space.xs)) {
                        Text(playlist.name, Modifier.fillMaxWidth().padding(end = Space.s), maxLines = 3, overflow = TextOverflow.Ellipsis,
                            style = MaterialTheme.typography.headlineSmall.copy(textDirection = titleDirection(playlist.name), textAlign = TextAlign.Start))
                        Text(playlistMeta(playlist, language), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
            }
            if (playlist.entries.isEmpty()) item("empty", "empty") {
                EmptyPage(Media3.drawable.media3_icon_playlist_add, R.string.pls_empty_title, R.string.pls_empty_body) {
                    FilledTonalButton(onClose, Modifier.heightIn(min = 48.dp)) { Text(stringResource(R.string.pls_go_downloads)) }
                }
            } else item("play", "play") {
                Box(Modifier.padding(horizontal = Space.xl).padding(bottom = Space.m)) {
                    PlayAllRow(playlist.entries.size, language, { playlists.play(playlist.id, shuffle = false) }) { playlists.play(playlist.id, shuffle = true) }
                }
            }
            val order = reorder.order
            items(order, key = { it.id }, contentType = { ENTRY }) { entry ->
                val held = reorder.dragging == entry.id
                PlaylistRow(playlists, playlist, entry, held, reorder, { entries }, listen,
                    if (held) Modifier.zIndex(1f) else Modifier.animateItem(fadeInSpec = null, fadeOutSpec = tween(100), placementSpec = rowSpec)) {
                    playlists.play(playlist.id, shuffle = false, from = entry.id, open = true)
                }
            }
        }
    }
    if (renaming) PlaylistNameDialog(R.string.pls_rename_title, R.string.pls_save, playlist.name, { renaming = false }) { name ->
        renaming = false
        playlists.rename(playlist.id, name)
    }
    if (deleting) AlertDialog({ deleting = false }, modifier = Modifier.widthIn(max = 312.dp),
        title = { Text(stringResource(R.string.pls_delete_title, NezzelFormat.isolate(playlist.name)), maxLines = 2, overflow = TextOverflow.Ellipsis) },
        text = { Text(stringResource(R.string.pls_delete_body)) },
        confirmButton = { TextButton({ deleting = false; playlists.delete(playlist.id); onBack() }) {
            Text(stringResource(R.string.pls_delete_confirm), color = MaterialTheme.colorScheme.error)
        } },
        dismissButton = { TextButton({ deleting = false }) { Text(stringResource(R.string.cancel)) } })
}

/** A playlist file: the queue's row, with a menu (Play next, Add to queue, Remove from playlist) before the handle. */
@Composable
private fun PlaylistRow(playlists: PlaylistsState, playlist: Playlist, entry: QueueEntry, held: Boolean, reorder: QueueReorder,
                        entries: () -> List<QueueEntry>, listen: ListenState?, modifier: Modifier, onTap: () -> Unit) {
    val library = LocalListenLibrary.current
    val item = remember(entry.uri, library) { library.find(entry.uri) }
    val duration = item?.durationMillis?.takeIf { it > 0 }
    var menu by remember { mutableStateOf(false) }
    val playNext = stringResource(R.string.listen_play_next)
    val addLabel = stringResource(R.string.listen_add_to_queue)
    val actions = if (listen == null || item == null) emptyList() else listOf(
        CustomAccessibilityAction(playNext) { listen.playNext(item); true },
        CustomAccessibilityAction(addLabel) { listen.addToQueue(item); true })
    val current by rememberUpdatedState(playlist)
    ReorderRow(entry, held, reorder, entries, onTap = onTap, onRemove = { playlists.remove(current, entry) },
        onMove = { id, before, done -> playlists.move(current.id, id, before, done) },
        removeLabel = stringResource(R.string.pls_remove), meta = duration?.let(NezzelFormat::durationMillis), modifier = modifier,
        actions = actions) {
        Box {
            IconButton({ menu = true }, Modifier.size(48.dp)) { Icon(Icons.Default.MoreVert, stringResource(R.string.pls_more)) }
            DropdownMenu(menu, { menu = false }) {
                if (listen != null && item != null) {
                    DropdownMenuItem({ Text(playNext) }, { menu = false; listen.playNext(item) },
                        leadingIcon = { Icon(painterResource(Media3.drawable.media3_icon_queue_next), null) })
                    DropdownMenuItem({ Text(addLabel) }, { menu = false; listen.addToQueue(item) },
                        leadingIcon = { Icon(painterResource(Media3.drawable.media3_icon_queue_add), null) })
                }
                DropdownMenuItem({ Text(stringResource(R.string.pls_remove)) }, { menu = false; playlists.remove(current, entry) },
                    leadingIcon = { Icon(painterResource(Media3.drawable.media3_icon_playlist_remove), null) })
            }
        }
    }
}

const val PLAYLISTS_ENTRY_TAG = "playlists_entry"

/** Downloads › Audio: the way into the playlists, under Play all, with how many there are. */
@Composable
internal fun PlaylistsEntry(language: String, onOpen: () -> Unit) {
    val playlists = LocalPlaylists.current ?: return
    val all by playlists.all.collectAsState()
    val count = all?.size ?: 0
    Surface(onOpen, Modifier.fillMaxWidth().heightIn(min = 64.dp).testTag(PLAYLISTS_ENTRY_TAG), shape = MaterialTheme.shapes.medium,
        color = MaterialTheme.colorScheme.surfaceContainerLow) {
        Row(Modifier.padding(horizontal = Space.l, vertical = Space.s), verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(Space.l)) {
            Box(Modifier.size(40.dp).background(MaterialTheme.colorScheme.primaryContainer, RoundedCornerShape(10.dp)), contentAlignment = Alignment.Center) {
                Icon(painterResource(R.drawable.ic_queue_music), null, tint = MaterialTheme.colorScheme.onPrimaryContainer)
            }
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(Space.xxs)) {
                Text(stringResource(R.string.pls_title), style = MaterialTheme.typography.titleMedium)
                if (count > 0) Text(pluralStringResource(R.plurals.pls_count, count, NezzelFormat.count(count, language)),
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}
