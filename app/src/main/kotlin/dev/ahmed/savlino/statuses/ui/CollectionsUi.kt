package dev.ahmed.savlino.statuses.ui

import android.content.ActivityNotFoundException
import android.content.Intent
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import dev.ahmed.savlino.R
import dev.ahmed.savlino.locale.NezzelFormat
import dev.ahmed.savlino.statuses.CollectionEntry
import dev.ahmed.savlino.statuses.CollectionSummary
import dev.ahmed.savlino.statuses.StatusCollection
import dev.ahmed.savlino.statuses.StatusCollections
import dev.ahmed.savlino.ui.ThumbnailKind
import dev.ahmed.savlino.ui.theme.Space
import dev.ahmed.savlino.viewer.MediaViewer
import dev.ahmed.savlino.viewer.ViewerIntents
import dev.ahmed.savlino.viewer.ViewerItem
import dev.ahmed.savlino.viewer.rememberMediaThumbnail
import dev.ahmed.savlino.viewer.rememberViewerStart
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/**
 * What the collection screens show, read from [store] off the main thread. Every change writes through and reloads; a reload
 * also drops entries whose saved file was deleted.
 */
class CollectionsModel(private val store: StatusCollections, private val scope: CoroutineScope,
    private val io: CoroutineDispatcher = Dispatchers.IO) {
    var collections by mutableStateOf<List<StatusCollection>>(emptyList()); private set
    var loaded by mutableStateOf(false); private set
    // One job at a time: a slow refresh must not overwrite what a later change wrote.
    private val turn = kotlinx.coroutines.sync.Mutex()
    val summaries: List<CollectionSummary> get() = collections.map { CollectionSummary(it.id, it.name, it.entries.size, it.entries.firstOrNull()) }

    /** Prunes deleted files, then reads. Call when the screen or sheet opens. */
    fun refresh() { scope.launch { turn.withLock { reload(prune = true) } } }

    private suspend fun reload(prune: Boolean) {
        collections = withContext(io) { if (prune) store.prune(); store.collections() }
        loaded = true
    }

    /** Creates (or finds the same name) and returns its id through [done]; null for a blank name. */
    fun create(name: String, done: (String?) -> Unit = {}) {
        scope.launch { val made = turn.withLock { withContext(io) { store.create(name) }.also { reload(false) } }; done(made?.id) }
    }
    fun rename(id: String, name: String, done: (Boolean) -> Unit = {}) {
        scope.launch { val ok = turn.withLock { withContext(io) { store.rename(id, name) }.also { reload(false) } }; done(ok) }
    }
    fun delete(id: String) { scope.launch { turn.withLock { withContext(io) { store.delete(id) }; reload(false) } } }
    fun remove(id: String, entry: CollectionEntry) { scope.launch { turn.withLock { withContext(io) { store.remove(id, entry.uri) }; reload(false) } } }
}

@Composable
fun rememberCollectionsModel(store: StatusCollections): CollectionsModel {
    val scope = rememberCoroutineScope()
    return remember(store, scope) { CollectionsModel(store, scope) }.also { LaunchedEffect(it) { it.refresh() } }
}

@Composable
fun rememberCollectionsModel(): CollectionsModel {
    val context = LocalContext.current
    return rememberCollectionsModel(remember(context) { StatusCollections.create(context) })
}

/** "Add to collection" from select mode. [onPick] gets the collection id, new or existing; the caller saves and adds, then dismisses. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AddToCollectionSheet(model: CollectionsModel, onPick: (String) -> Unit, onDismiss: () -> Unit) {
    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        containerColor = MaterialTheme.colorScheme.surfaceContainerLow, tonalElevation = 0.dp) {
        AddToCollectionContent(model, onPick)
    }
}

@Composable
fun AddToCollectionContent(model: CollectionsModel, onPick: (String) -> Unit) {
    val summaries = model.summaries
    var name by rememberSaveable { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    fun createAndPick() {
        if (busy || name.isBlank()) return
        busy = true
        // A name that exists is not a second collection: the store hands back the one already there and the status goes into it.
        model.create(name) { id -> if (id != null) onPick(id) else busy = false }
    }
    LazyColumn(Modifier.fillMaxWidth().navigationBarsPadding().imePadding().testTag("collections_sheet"),
        contentPadding = PaddingValues(horizontal = Space.l, vertical = Space.s), verticalArrangement = Arrangement.spacedBy(Space.xs)) {
        item(key = "title") {
            Column(verticalArrangement = Arrangement.spacedBy(Space.xs)) {
                Text(stringResource(R.string.collections_add_title), style = MaterialTheme.typography.titleLarge, modifier = Modifier.semantics { heading() })
                Text(stringResource(R.string.collections_add_note), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                Spacer(Modifier.height(Space.s))
            }
        }
        items(summaries, key = { it.id }) { c ->
            val count = pluralStringResource(R.plurals.collections_count, c.count, c.count)
            val rowLabel = stringResource(R.string.collections_card_description, c.name, count)
            Row(Modifier.fillMaxWidth().heightIn(min = 56.dp).clip(RoundedCornerShape(12.dp)).clickable(role = Role.Button) { onPick(c.id) }
                .testTag("collection-row").clearAndSetSemantics { contentDescription = rowLabel; role = Role.Button; onClick { onPick(c.id); true } }.padding(horizontal = Space.s),
                verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(Space.inline)) {
                CollectionCover(c.cover, c.name, Modifier.size(40.dp))
                Column(Modifier.weight(1f)) {
                    Text(NezzelFormat.firstStrong(c.name), style = MaterialTheme.typography.bodyLarge.copy(textDirection = TextDirection.Content), maxLines = 2, overflow = TextOverflow.Ellipsis)
                    Text(count, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
        }
        item(key = "new") {
            Column(Modifier.padding(top = Space.s), verticalArrangement = Arrangement.spacedBy(Space.xs)) {
                Text(stringResource(R.string.collections_new), style = MaterialTheme.typography.titleMedium, modifier = Modifier.semantics { heading() })
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(Space.s)) {
                    OutlinedTextField(name, { name = it.take(StatusCollections.MAX_NAME) }, Modifier.weight(1f).heightIn(min = 56.dp).testTag("collection-name"),
                        label = { Text(stringResource(R.string.collections_name_hint)) }, singleLine = true,
                        textStyle = LocalTextStyle.current.copy(textDirection = TextDirection.Content),
                        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done), keyboardActions = KeyboardActions(onDone = { createAndPick() }))
                    Button(::createAndPick, Modifier.heightIn(min = 48.dp).testTag("collection-create"), enabled = name.isNotBlank() && !busy) {
                        Text(stringResource(R.string.collections_create_add), maxLines = 2)
                    }
                }
            }
        }
    }
}

@Composable
private fun CollectionCover(entry: CollectionEntry?, name: String, modifier: Modifier) {
    val bitmap = entry?.let { rememberMediaThumbnail(it.uri, if (it.isVideo) ThumbnailKind.VIDEO else ThumbnailKind.IMAGE, 320) }
    Box(modifier.clip(RoundedCornerShape(10.dp)).background(MaterialTheme.colorScheme.primaryContainer), contentAlignment = Alignment.Center) {
        if (bitmap != null) Image(bitmap.asImageBitmap(), null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
        else Text(name.codePoints().findFirst().let { if (it.isPresent) String(Character.toChars(it.asInt)).uppercase() else "" }, style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.onPrimaryContainer)
    }
}

/**
 * The Collections screen: a grid of collection cards, and the open collection's saved files (tap opens the shared viewer).
 * Back from a collection goes to the grid; back from the grid calls [onBack].
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun CollectionsScreen(model: CollectionsModel, language: String, onBack: () -> Unit) {
    var openId by rememberSaveable { mutableStateOf<String?>(null) }
    val open = openId?.let { id -> model.collections.firstOrNull { it.id == id } }
    // The open collection was deleted (here or elsewhere): back to the grid.
    LaunchedEffect(model.loaded, open) { if (model.loaded && openId != null && open == null) openId = null }
    BackHandler(open != null) { openId = null }
    Scaffold(topBar = {
        TopAppBar(title = { Text(open?.name?.let { NezzelFormat.firstStrong(it) } ?: stringResource(R.string.collections_title), Modifier.semantics { heading() },
                maxLines = 1, overflow = TextOverflow.Ellipsis) },
            navigationIcon = { IconButton({ if (open != null) openId = null else onBack() }, Modifier.size(48.dp)) {
                Icon(Icons.AutoMirrored.Filled.ArrowBack, stringResource(R.string.collections_back)) } })
    }) { padding ->
        Box(Modifier.padding(padding).fillMaxSize()) {
            if (open == null) CollectionsGrid(model, onOpen = { openId = it })
            else CollectionDetail(model, open, language)
        }
    }
}

@Composable
private fun CollectionsGrid(model: CollectionsModel, onOpen: (String) -> Unit) {
    val summaries = model.summaries
    if (model.loaded && summaries.isEmpty()) {
        Box(Modifier.fillMaxSize().padding(Space.xl), contentAlignment = Alignment.Center) {
            Text(stringResource(R.string.collections_empty), Modifier.testTag("collections_empty"), style = MaterialTheme.typography.bodyLarge,
                textAlign = androidx.compose.ui.text.style.TextAlign.Center)
        }
        return
    }
    LazyVerticalGrid(GridCells.Adaptive(150.dp), Modifier.fillMaxSize().testTag("collections_grid"), contentPadding = PaddingValues(Space.l),
        horizontalArrangement = Arrangement.spacedBy(Space.m), verticalArrangement = Arrangement.spacedBy(Space.m)) {
        items(summaries, key = { it.id }) { c ->
            val count = pluralStringResource(R.plurals.collections_count, c.count, c.count)
            val label = stringResource(R.string.collections_card_description, c.name, count)
            Column(Modifier.clip(RoundedCornerShape(14.dp)).clickable(role = Role.Button) { onOpen(c.id) }
                .testTag("collection-card").clearAndSetSemantics { contentDescription = label; role = Role.Button; onClick { onOpen(c.id); true } }.padding(bottom = Space.s)) {
                CollectionCover(c.cover, c.name, Modifier.fillMaxWidth().aspectRatio(1f))
                Text(NezzelFormat.firstStrong(c.name), Modifier.padding(top = Space.s, start = Space.xs, end = Space.xs),
                    style = MaterialTheme.typography.titleSmall.copy(textDirection = TextDirection.Content), maxLines = 2, overflow = TextOverflow.Ellipsis)
                Text(count, Modifier.padding(horizontal = Space.xs), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
    }
}

private enum class Editing { None, Rename, Delete }

@Composable
private fun CollectionDetail(model: CollectionsModel, collection: StatusCollection, language: String) {
    val context = LocalContext.current
    var editing by rememberSaveable(collection.id) { mutableStateOf(Editing.None) }
    var viewing by rememberSaveable(collection.id) { mutableStateOf<String?>(null) }
    val entries = collection.entries
    val pages = remember(entries) { entries.map { ViewerItem(it.uri, it.isVideo, it.mimeType) } }
    fun launch(intent: Intent) = try { context.startActivity(intent) } catch (_: ActivityNotFoundException) { } catch (_: SecurityException) { }
    // Back while renaming or confirming a delete cancels that first.
    BackHandler(editing != Editing.None) { editing = Editing.None }
    // The last file was removed from the open viewer: nothing left to show.
    LaunchedEffect(entries.isEmpty()) { if (entries.isEmpty()) viewing = null }
    Column(Modifier.fillMaxSize()) {
        when (editing) {
            Editing.None -> Row(Modifier.fillMaxWidth().padding(horizontal = Space.l), horizontalArrangement = Arrangement.spacedBy(Space.s), verticalAlignment = Alignment.CenterVertically) {
                TextButton({ editing = Editing.Rename }, Modifier.heightIn(min = 48.dp).testTag("collection-rename")) {
                    Icon(Icons.Default.Edit, null, Modifier.size(ButtonDefaults.IconSize)); Spacer(Modifier.width(Space.s)); Text(stringResource(R.string.collections_rename))
                }
                TextButton({ editing = Editing.Delete }, Modifier.heightIn(min = 48.dp).testTag("collection-delete"),
                    colors = ButtonDefaults.textButtonColors(contentColor = MaterialTheme.colorScheme.error)) {
                    Icon(Icons.Default.Delete, null, Modifier.size(ButtonDefaults.IconSize)); Spacer(Modifier.width(Space.s)); Text(stringResource(R.string.collections_delete))
                }
            }
            Editing.Rename -> RenameRow(model, collection) { editing = Editing.None }
            Editing.Delete -> Column(Modifier.fillMaxWidth().padding(horizontal = Space.l, vertical = Space.s).testTag("collection-delete-confirm"), verticalArrangement = Arrangement.spacedBy(Space.s)) {
                Text(stringResource(R.string.collections_delete_confirm, NezzelFormat.firstStrong(collection.name)), style = MaterialTheme.typography.bodyMedium)
                Row(horizontalArrangement = Arrangement.spacedBy(Space.s)) {
                    Button({ model.delete(collection.id) }, Modifier.heightIn(min = 48.dp).testTag("collection-delete-yes"),
                        colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error, contentColor = MaterialTheme.colorScheme.onError)) {
                        Text(stringResource(R.string.collections_delete_yes))
                    }
                    TextButton({ editing = Editing.None }, Modifier.heightIn(min = 48.dp)) { Text(stringResource(R.string.collections_cancel)) }
                }
            }
        }
        if (entries.isEmpty()) {
            Box(Modifier.fillMaxSize().padding(Space.xl), contentAlignment = Alignment.Center) {
                Text(stringResource(R.string.collections_empty_detail), Modifier.testTag("collection_empty"), style = MaterialTheme.typography.bodyLarge,
                    textAlign = androidx.compose.ui.text.style.TextAlign.Center)
            }
        } else LazyVerticalGrid(GridCells.Adaptive(110.dp), Modifier.fillMaxSize().testTag("collection_grid"), contentPadding = PaddingValues(Space.s),
            horizontalArrangement = Arrangement.spacedBy(Space.xs), verticalArrangement = Arrangement.spacedBy(Space.xs)) {
            items(entries, key = { it.uri.toString() }) { entry ->
                val bitmap = rememberMediaThumbnail(entry.uri, if (entry.isVideo) ThumbnailKind.VIDEO else ThumbnailKind.IMAGE, 320)
                val label = stringResource(R.string.statuses_preview)
                Box(Modifier.aspectRatio(1f).clip(RoundedCornerShape(6.dp)).background(MaterialTheme.colorScheme.surfaceContainerHighest)
                    .clickable(role = Role.Button, onClickLabel = label) { viewing = entry.uri.toString() }.testTag("collection-item")
                    .semantics { contentDescription = label }) {
                    if (bitmap != null) Image(bitmap.asImageBitmap(), null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
                    if (entry.isVideo) Icon(Icons.Default.PlayArrow, null, Modifier.align(Alignment.BottomStart).padding(Space.xs).size(20.dp), tint = Color.White)
                }
            }
        }
    }
    val shown = viewing
    val start = if (shown != null) rememberViewerStart(pages, android.net.Uri.parse(shown)) else 0
    if (shown != null && pages.isNotEmpty()) MediaViewer(pages, start, language, onClose = { viewing = null },
        onShare = { launch(ViewerIntents.share(it)) }, onOpenWith = { launch(ViewerIntents.openWith(it)) }) { page ->
        val entry = entries.firstOrNull { it.uri == page.uri } ?: return@MediaViewer
        TextButton({ model.remove(collection.id, entry) }, Modifier.heightIn(min = 48.dp).testTag("collection-remove"),
            colors = ButtonDefaults.textButtonColors(contentColor = Color.White)) { Text(stringResource(R.string.collections_remove)) }
    }
}

@Composable
private fun RenameRow(model: CollectionsModel, collection: StatusCollection, done: () -> Unit) {
    var name by rememberSaveable(collection.id) { mutableStateOf(collection.name) }
    var taken by remember { mutableStateOf(false) }
    fun save() = model.rename(collection.id, name) { ok -> if (ok) done() else taken = name.isNotBlank() }
    Row(Modifier.fillMaxWidth().padding(horizontal = Space.l, vertical = Space.s).testTag("collection-rename-row"), verticalAlignment = Alignment.Top, horizontalArrangement = Arrangement.spacedBy(Space.s)) {
        OutlinedTextField(name, { name = it.take(StatusCollections.MAX_NAME); taken = false }, Modifier.weight(1f).heightIn(min = 56.dp).testTag("collection-rename-field"),
            label = { Text(stringResource(R.string.collections_name_hint)) }, singleLine = true, isError = taken,
            supportingText = if (taken) ({ Text(stringResource(R.string.collections_name_taken)) }) else null,
            textStyle = LocalTextStyle.current.copy(textDirection = TextDirection.Content),
            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done), keyboardActions = KeyboardActions(onDone = { save() }))
        Column {
            Button(::save, Modifier.heightIn(min = 48.dp).testTag("collection-rename-save"), enabled = name.isNotBlank()) { Text(stringResource(R.string.collections_rename_save)) }
            TextButton(done, Modifier.heightIn(min = 48.dp)) { Text(stringResource(R.string.collections_cancel)) }
        }
    }
}
