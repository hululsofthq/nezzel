package dev.ahmed.savlino.listen

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectDragGesturesAfterLongPress
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.LazyItemScope
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedback
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.layout.layout
import androidx.compose.ui.zIndex
import androidx.compose.animation.core.VisibilityThreshold
import androidx.compose.ui.unit.dp
import dev.ahmed.savlino.R
import dev.ahmed.savlino.locale.NezzelFormat
import dev.ahmed.savlino.playback.QueueEntry
import dev.ahmed.savlino.playback.QueueEntryId
import dev.ahmed.savlino.playback.QueueState
import dev.ahmed.savlino.ui.theme.LocalReducedMotion
import dev.ahmed.savlino.ui.theme.Space
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlin.math.roundToInt
import androidx.media3.session.R as Media3

/** The queue sheet's list, for tests. */
const val LISTEN_QUEUE_TAG = "listen_queue"

/** Opens over everything while [ListenState.sheetOpen]; closing it (drag down, Back, scrim) only closes the sheet. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ListenSheetHost(language: String) {
    val listen = LocalListen.current ?: return
    if (!listen.sheetOpen) return
    val sheet = rememberModalBottomSheetState(skipPartiallyExpanded = false)
    val state by listen.state.collectAsState()
    // The queue ran out (last file removed and not undone): nothing left to show.
    LaunchedEffect(state.entries.isEmpty()) { if (state.entries.isEmpty()) { sheet.hide(); listen.sheetOpen = false } }
    ModalBottomSheet({ listen.sheetOpen = false }, sheetState = sheet) {
        ListenSheetContent(listen, state, language, expanded = sheet.targetValue == SheetValue.Expanded, sheetTop = { sheet.requireOffset() })
    }
}

/** The sheet's body: the player (full controls at the middle stop, a pinned bar at the top one), then the queue. */
@Composable
internal fun ListenSheetContent(listen: ListenState, state: QueueState, language: String, expanded: Boolean, sheetTop: () -> Float) {
    val reduced = LocalReducedMotion.current
    val window = LocalWindowInfo.current
    Box(Modifier.fillMaxWidth().fillMaxHeight()) {
        Column(Modifier.fillMaxSize()) {
            AnimatedContent(expanded, transitionSpec = { fadeIn(tween(if (reduced) 0 else 150)) togetherWith fadeOut(tween(if (reduced) 0 else 100)) },
                label = "listen-player") { pinned ->
                if (pinned) NowPlayingHeader(listen, state, language)
                else PlayerControls(listen, state, language)
            }
            QueueHeader(listen, state, language)
            QueueList(listen, state, language, compact = expanded, Modifier.weight(1f))
        }
        // Undo shows at the sheet's visible bottom, whatever stop it rests at.
        SnackbarHost(listen.snackbar, Modifier.align(Alignment.TopCenter).navigationBarsPadding().layoutAtVisibleBottom(window.containerSize.height, sheetTop))
    }
}

private fun Modifier.layoutAtVisibleBottom(windowHeight: Int, sheetTop: () -> Float) = layout { measurable, constraints ->
    val placeable = measurable.measure(constraints.copy(minHeight = 0))
    layout(placeable.width, placeable.height) {
        val top = runCatching { sheetTop() }.getOrDefault(0f)
        placeable.place(0, (windowHeight - top - placeable.height).roundToInt().coerceAtLeast(0))
    }
}

/** "Queue", how many files and how long they run together (only when every length is known), and Clear. */
@Composable
private fun QueueHeader(listen: ListenState, state: QueueState, language: String) {
    val library = LocalListenLibrary.current
    val total = remember(state.entries, library) { knownLength(state.entries, library) }
    val count = pluralStringResource(R.plurals.listen_count, state.entries.size, NezzelFormat.count(state.entries.size, language))
    val summary = listOfNotNull(count, total?.let { queueLength(it, language) }).joinToString(stringResource(R.string.separator))
    val after = state.entries.size - 1 - state.entries.indexOfFirst { it.id == state.currentId }
    val playlists = LocalPlaylists.current
    var naming by remember { mutableStateOf(false) }
    Row(Modifier.fillMaxWidth().padding(start = Space.xl, end = Space.m, top = Space.s, bottom = Space.xs),
        verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f).semantics(mergeDescendants = true) { heading() }, verticalArrangement = Arrangement.spacedBy(Space.xxs)) {
            Text(stringResource(R.string.listen_queue), style = MaterialTheme.typography.titleLarge)
            Text(summary, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        // Save as playlist: the whole queue, in its order, under a new name.
        if (playlists != null && state.entries.isNotEmpty()) AssistChip({ naming = true }, { Text(stringResource(R.string.pls_save_queue), maxLines = 1) },
            leadingIcon = { Icon(painterResource(Media3.drawable.media3_icon_playlist_add), null, Modifier.size(AssistChipDefaults.IconSize)) })
        // Clear empties what comes after the current file; Undo puts it all back.
        if (state.currentId != null && after > 0) TextButton(listen::clearUpNext, Modifier.heightIn(min = 48.dp)) {
            Text(stringResource(R.string.listen_clear))
        }
    }
    if (naming && playlists != null) PlaylistNameDialog(R.string.pls_new, R.string.pls_create, "", { naming = false }) { name ->
        naming = false
        playlists.saveQueue(name, state.entries.mapNotNull { library.find(it.uri) })
    }
}

/** How long [entries] run together; null unless every length is known. */
internal fun knownLength(entries: List<QueueEntry>, library: ListenLibrary): Long? =
    entries.sumOf { entry -> library.find(entry.uri)?.durationMillis?.takeIf { it > 0 } ?: return null }

/** "5 h 42 min", "42 min": a length to read, not a timer. */
@Composable
internal fun queueLength(millis: Long, language: String): String {
    val minutes = (millis / 60_000).coerceAtLeast(1)
    val hours = minutes / 60
    return if (hours > 0) stringResource(R.string.listen_hours_minutes, NezzelFormat.count(hours.toInt(), language), NezzelFormat.count((minutes % 60).toInt(), language))
    else stringResource(R.string.listen_minutes, NezzelFormat.count(minutes.toInt(), language))
}

/**
 * The full sheet's top: the playing file once, flat (cover, name, "2 of 9", Play/Pause and Next), over a divider. The list
 * below then starts at what plays next, so the file never shows twice.
 */
@Composable
private fun NowPlayingHeader(listen: ListenState, state: QueueState, language: String) {
    val entry = state.entries.firstOrNull { it.id == state.currentId } ?: return
    val index = state.entries.indexOf(entry)
    val title = rememberEntryTitle(entry.uri)
    val playing = state.playWhenReady
    val position = stringResource(R.string.listen_position, NezzelFormat.count(index + 1, language), NezzelFormat.count(state.entries.size, language))
    Column(Modifier.fillMaxWidth()) {
        Row(Modifier.fillMaxWidth().padding(start = Space.l, end = Space.s, top = Space.xs, bottom = Space.m),
            verticalAlignment = Alignment.CenterVertically) {
            EntryCover(entry.uri, 48.dp, 12.dp)
            Column(Modifier.weight(1f).padding(horizontal = Space.m).semantics(mergeDescendants = true) {},
                verticalArrangement = Arrangement.spacedBy(Space.xxs)) {
                Text(title, Modifier.fillMaxWidth(), maxLines = 1, overflow = TextOverflow.Ellipsis,
                    style = MaterialTheme.typography.titleSmall.copy(textDirection = titleDirection(title), textAlign = TextAlign.Start))
                Text(position, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1)
            }
            // Transport reads left to right in Arabic too.
            CompositionLocalProvider(androidx.compose.ui.platform.LocalLayoutDirection provides androidx.compose.ui.unit.LayoutDirection.Ltr) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    IconButton(listen::toggle, Modifier.size(48.dp)) {
                        Icon(painterResource(if (playing) Media3.drawable.media3_icon_pause else Media3.drawable.media3_icon_play),
                            stringResource(if (playing) R.string.viewer_pause else R.string.viewer_play), Modifier.size(24.dp))
                    }
                    IconButton({ listen.step(MiniStep.NEXT) }, Modifier.size(48.dp), enabled = listen.canStep(state, MiniStep.NEXT)) {
                        Icon(painterResource(Media3.drawable.media3_icon_next), stringResource(R.string.playback_next), Modifier.size(24.dp))
                    }
                }
            }
        }
        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
    }
}

@Composable
private fun PlayerControls(listen: ListenState, state: QueueState, language: String) {
    val entry = state.entries.firstOrNull { it.id == state.currentId } ?: return
    val index = state.entries.indexOf(entry)
    val title = rememberEntryTitle(entry.uri)
    val progress = rememberListenProgress(state)
    val playing = state.playWhenReady
    Column(Modifier.fillMaxWidth().padding(horizontal = Space.xl), verticalArrangement = Arrangement.spacedBy(Space.m)) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(Space.l)) {
            EntryCover(entry.uri, 72.dp, 16.dp)
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(Space.xs)) {
                Text(title, Modifier.fillMaxWidth(), maxLines = 3, overflow = TextOverflow.Ellipsis,
                    style = MaterialTheme.typography.titleMedium.copy(textDirection = titleDirection(title), textAlign = TextAlign.Start))
                Text(stringResource(R.string.listen_position, NezzelFormat.count(index + 1, language), NezzelFormat.count(state.entries.size, language)),
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            SaveToPlaylistButton(entry.uri)
        }
        Box(Modifier.fillMaxWidth().height(4.dp).progressLine(progress, MaterialTheme.colorScheme.primary,
            MaterialTheme.colorScheme.surfaceContainerHighest, 4.dp))
        // Transport controls keep their order in Arabic too, like every Android player.
        CompositionLocalProvider(androidx.compose.ui.platform.LocalLayoutDirection provides androidx.compose.ui.unit.LayoutDirection.Ltr) {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(Space.xl, Alignment.CenterHorizontally),
                verticalAlignment = Alignment.CenterVertically) {
                IconButton({ listen.step(MiniStep.PREVIOUS) }, Modifier.size(56.dp), enabled = listen.canStep(state, MiniStep.PREVIOUS)) {
                    Icon(painterResource(Media3.drawable.media3_icon_previous), stringResource(R.string.playback_previous), Modifier.size(28.dp))
                }
                FilledIconButton(listen::toggle, Modifier.size(72.dp)) {
                    Icon(painterResource(if (playing) Media3.drawable.media3_icon_pause else Media3.drawable.media3_icon_play),
                        stringResource(if (playing) R.string.viewer_pause else R.string.viewer_play), Modifier.size(32.dp))
                }
                IconButton({ listen.step(MiniStep.NEXT) }, Modifier.size(56.dp), enabled = listen.canStep(state, MiniStep.NEXT)) {
                    Icon(painterResource(Media3.drawable.media3_icon_next), stringResource(R.string.playback_next), Modifier.size(28.dp))
                }
            }
        }
        Spacer(Modifier.height(Space.xs))
    }
}

/**
 * The live reorder: the list shows [order], which follows the queue except while a row is held. The held row moves by
 * [offset] in its layer only; crossing another file's middle swaps the two in [order] (one tick), and the drop sends one
 * move(). Rows are found by key, so the group headings between them never count as a slot.
 */
@Stable
internal class QueueReorder(private val list: LazyListState, private val haptics: HapticFeedback) {
    var order by mutableStateOf<List<QueueEntry>>(emptyList())
    var dragging by mutableStateOf<String?>(null); private set
    private var startIndex = -1
    private var delta by mutableFloatStateOf(0f)
    private var initialOffset = 0
    private fun held() = dragging?.let { id -> list.layoutInfo.visibleItemsInfo.firstOrNull { it.key == id } }
    /** The held row's shift from its slot; read in its graphics layer only. */
    val offset: Float get() {
        val info = held() ?: return 0f
        return initialOffset + delta - info.offset
    }

    private var synced: List<QueueEntry> = emptyList()
    /** Drops still being saved: the list keeps the order on screen until they all answer. */
    private var pending = 0
    /** The saved list from before the last drop: kept out until the move comes back, so no row jumps back for a frame. */
    private var stale: List<QueueEntry>? = null

    fun sync(entries: List<QueueEntry>) {
        synced = entries
        if (dragging != null || pending > 0 || entries == stale) return
        stale = null; order = entries
    }

    /** A drop's move answered: on failure the list goes back to what is saved; on success it waits for the saved order. */
    fun settled(moved: Boolean) {
        pending = (pending - 1).coerceAtLeast(0)
        if (pending > 0 || dragging != null) return
        if (!moved || synced.map { it.id } == order.map { it.id }) { stale = null; order = synced } else stale = synced
    }

    fun start(id: String) {
        val info = list.layoutInfo.visibleItemsInfo.firstOrNull { it.key == id } ?: return
        dragging = id; startIndex = order.indexOfFirst { it.id == id }; delta = 0f; initialOffset = info.offset
        haptics.performHapticFeedback(HapticFeedbackType.LongPress)
    }

    fun drag(dy: Float) {
        val id = dragging ?: return
        delta += dy
        val held = held() ?: return
        val middle = (held.offset + offset + held.size / 2f).toInt()
        val target = list.layoutInfo.visibleItemsInfo.firstOrNull {
            it.key != id && it.contentType == ENTRY && middle in it.offset..(it.offset + it.size)
        } ?: return
        val from = order.indexOfFirst { it.id == id }
        val to = order.indexOfFirst { it.id == target.key }
        if (from < 0 || to < 0) return
        order = order.toMutableList().apply { add(to, removeAt(from)) }
        haptics.performHapticFeedback(HapticFeedbackType.SegmentTick)
    }

    /** Pixels per frame to scroll while the held row sits in an edge band; 0 elsewhere. */
    fun edgeSpeed(band: Float, maxPerFrame: Float): Float {
        val info = list.layoutInfo
        val held = held() ?: return 0f
        val top = held.offset + offset
        val bottom = top + held.size
        return when {
            top < info.viewportStartOffset + band -> -maxPerFrame * ((info.viewportStartOffset + band - top) / band).coerceIn(0f, 1f)
            bottom > info.viewportEndOffset - band -> maxPerFrame * ((bottom - info.viewportEndOffset + band) / band).coerceIn(0f, 1f)
            else -> 0f
        }
    }

    /** Drop: the held id and the id it now sits before, or null when nothing moved. */
    fun drop(): Pair<String, String?>? {
        val id = dragging ?: return null
        val now = order.indexOfFirst { it.id == id }
        val result = if (now != startIndex && now >= 0) id to dropAnchor(order, now) { it.id } else null
        haptics.performHapticFeedback(HapticFeedbackType.GestureEnd)
        if (result != null) pending++
        dragging = null; delta = 0f
        return result
    }

    fun cancel(entries: List<QueueEntry>) { dragging = null; delta = 0f; stale = null; order = entries }
}

internal const val ENTRY = "entry"

/** Auto-scroll near the list's edges while a row is held, up to 1500 dp/s. */
@Composable
internal fun ReorderAutoScroll(reorder: QueueReorder, list: LazyListState) {
    val density = LocalDensity.current
    val dragging = reorder.dragging != null
    LaunchedEffect(dragging) {
        if (!dragging) return@LaunchedEffect
        val band = with(density) { ListenMotion.EDGE_BAND.dp.toPx() }
        val perFrame = with(density) { ListenMotion.SCROLL_MAX.dp.toPx() } / 60f
        while (isActive) {
            withFrameMillis { }
            val speed = reorder.edgeSpeed(band, perFrame)
            if (speed != 0f) { list.scrollBy(speed); reorder.drag(0f) }
        }
    }
}

/**
 * The queue in the order it plays: what already played (dimmed), the current file, then "Playing next" (files added with
 * Play next, newest first) and "Up next". It opens with the current file at its top.
 */
@Composable
private fun QueueList(listen: ListenState, state: QueueState, language: String, compact: Boolean, modifier: Modifier) {
    val currentIndex = state.entries.indexOfFirst { it.id == state.currentId }
    val list = rememberLazyListState(initialFirstVisibleItemIndex = currentIndex.coerceAtLeast(0))
    val haptics = LocalHapticFeedback.current
    val reorder = remember(list) { QueueReorder(list, haptics).also { it.sync(state.entries) } }
    val entries by rememberUpdatedState(state.entries)
    SideEffect { reorder.sync(state.entries) }
    // Opens with the playing file at the top; what already played sits above it (no heading comes before it).
    // The full sheet shows the playing file in its header and the list starts at what comes next.
    LaunchedEffect(list, compact) { if (compact) list.scrollToItem(0) else if (currentIndex > 0) list.scrollToItem(currentIndex) }
    ReorderAutoScroll(reorder, list)
    val after = state.entries.size - 1 - currentIndex
    if (after <= 0 && (state.entries.size <= 1 || compact)) {
        Column(modifier.fillMaxWidth().padding(Space.xl), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(Space.s)) {
            Text(stringResource(R.string.listen_nothing_next), style = MaterialTheme.typography.titleMedium)
            Text(stringResource(R.string.listen_nothing_next_body), style = MaterialTheme.typography.bodyMedium, textAlign = TextAlign.Center,
                color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        return
    }
    val order = reorder.order
    val playing = order.indexOfFirst { it.id == state.currentId }
    // "Playing next" is the unbroken run of Play next files right after the current one.
    var runEnd = playing + 1
    while (runEnd < order.size && order[runEnd].id in state.playingNext) runEnd++
    val nextCount = runEnd - playing - 1
    val laterCount = order.size - runEnd
    val rowSpec = androidx.compose.animation.core.spring(1f, 1400f, IntOffset.VisibilityThreshold)
    @Composable fun LazyItemScope.EntryRow(entry: QueueEntry, index: Int) {
        val held = reorder.dragging == entry.id
        QueueRow(entry, current = entry.id == state.currentId, played = playing >= 0 && index < playing, held = held,
            playing = state.playWhenReady, reorder = reorder, listen = listen, entries = { entries },
            modifier = if (held) Modifier.zIndex(1f) else Modifier.animateItem(fadeInSpec = null, fadeOutSpec = tween(100), placementSpec = rowSpec))
    }
    BoxWithConstraints(modifier.fillMaxWidth()) {
        val viewport = maxHeight
        LazyColumn(Modifier.fillMaxSize().testTag(LISTEN_QUEUE_TAG), state = list) {
            if (!compact) for (index in 0..playing.coerceAtMost(order.lastIndex)) {
                val entry = order[index]
                item(entry.id, ENTRY) { EntryRow(entry, index) }
            }
            if (nextCount > 0) item("group-next", GROUP) { GroupHeading(stringResource(R.string.listen_group_next, NezzelFormat.count(nextCount, language))) }
            for (index in playing + 1 until runEnd) { val entry = order[index]; item(entry.id, ENTRY) { EntryRow(entry, index) } }
            if (laterCount > 0 && playing >= 0) item("group-later", GROUP) { GroupHeading(stringResource(R.string.listen_group_later, NezzelFormat.count(laterCount, language))) }
            for (index in runEnd until order.size) { val entry = order[index]; item(entry.id, ENTRY) { EntryRow(entry, index) } }
            // Room under a short queue, so the current file can sit at the top even with files played above it, plus air
            // for the Undo message. Estimated from the 64dp row; taller rows only leave a little more air.
            item("end", "end") {
                val rows = (order.size - playing.coerceAtLeast(0)) * 64 + (if (nextCount > 0) 48 else 0) + (if (laterCount > 0) 48 else 0)
                Spacer(Modifier.fillMaxWidth().height(maxOf(viewport - rows.dp, Space.xxl * 2)).navigationBarsPadding())
            }
        }
    }
}

private const val GROUP = "group"

@Composable
private fun GroupHeading(text: String) {
    Text(text, Modifier.fillMaxWidth().heightIn(min = 48.dp).wrapContentHeight(Alignment.Bottom)
        .padding(horizontal = Space.xl, vertical = Space.s).semantics { heading() },
        style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
}

@Composable
private fun QueueRow(entry: QueueEntry, current: Boolean, played: Boolean, held: Boolean, playing: Boolean, reorder: QueueReorder,
                     listen: ListenState, entries: () -> List<QueueEntry>, modifier: Modifier) {
    val library = LocalListenLibrary.current
    val duration = remember(entry.uri, library) { library.find(entry.uri)?.durationMillis?.takeIf { it > 0 } }
    val nowLabel = stringResource(R.string.listen_now)
    ReorderRow(entry, held, reorder, entries, onTap = { listen.jumpTo(entry.id) }, onRemove = { listen.remove(entry) },
        onMove = { id, before, done -> listen.move(id, before, done) }, removeLabel = stringResource(R.string.listen_remove),
        meta = listOfNotNull(nowLabel.takeIf { current }, duration?.let(NezzelFormat::durationMillis)).joinToString(" · ").ifEmpty { null },
        dim = played, highlighted = current, stateLabel = nowLabel.takeIf { current }, handle = !current, modifier = modifier) {
        // The playing row shows the equalizer where the others have their handle (it still lifts on a long press).
        if (current) Box(Modifier.size(48.dp), contentAlignment = Alignment.Center) {
            Icon(painterResource(R.drawable.ic_equalizer), null, Modifier.alpha(if (playing) 1f else .6f),
                tint = MaterialTheme.colorScheme.primary)
        }
    }
}

/**
 * A file row in a list that can be reordered and swiped away: the queue's and a playlist's. Toward end removes (40% of the
 * width, mirrored in Arabic); the end-side handle picks it up at once, a long press anywhere too; TalkBack gets Move up,
 * Move down and Remove. [trailing] sits before the handle.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun ReorderRow(entry: QueueEntry, held: Boolean, reorder: QueueReorder, entries: () -> List<QueueEntry>,
                        onTap: () -> Unit, onRemove: () -> Unit, onMove: (QueueEntryId, QueueEntryId?, (Boolean) -> Unit) -> Unit, removeLabel: String,
                        meta: String?, modifier: Modifier = Modifier, dim: Boolean = false, highlighted: Boolean = false,
                        stateLabel: String? = null, actions: List<CustomAccessibilityAction> = emptyList(), handle: Boolean = true,
                        trailing: @Composable RowScope.() -> Unit = {}) {
    val title = rememberEntryTitle(entry.uri)
    val haptics = LocalHapticFeedback.current
    val reduced = LocalReducedMotion.current
    val remove by rememberUpdatedState(onRemove)
    val send by rememberUpdatedState(onMove)
    // Every move (a drop or a TalkBack step) answers, so the list goes back to the saved order if it failed.
    fun move(id: QueueEntryId, before: QueueEntryId?) = send(id, before) { reorder.settled(it) }
    // Toward end removes (mirrored in Arabic: the dismiss state follows the layout direction).
    val swipe = rememberSwipeToDismissBoxState(positionalThreshold = { it * ListenMotion.REMOVE_SHARE })
    LaunchedEffect(swipe) {
        snapshotFlow { swipe.targetValue }.collect { if (it == SwipeToDismissBoxValue.StartToEnd) haptics.performHapticFeedback(HapticFeedbackType.GestureThresholdActivate) }
    }
    LaunchedEffect(swipe) {
        snapshotFlow { swipe.currentValue }.collect {
            if (it == SwipeToDismissBoxValue.StartToEnd) { haptics.performHapticFeedback(HapticFeedbackType.Confirm); remove() }
        }
    }
    val moveUp = stringResource(R.string.listen_move_up)
    val moveDown = stringResource(R.string.listen_move_down)
    val dragLabel = stringResource(R.string.listen_drag)
    fun step(up: Boolean): Boolean {
        val step = stepMove(entries().map { it.id }, entry.id, up)
        // A step leaves the list as saved (nothing moves on screen first), so its answer needs no reconciling.
        if (step is StepMove.Before) send(entry.id, step.anchor) {}
        return step is StepMove.Before
    }
    SwipeToDismissBox(swipe, modifier = modifier.graphicsLayer {
        if (held) {
            translationY = reorder.offset
            if (!reduced) { scaleX = 1.03f; scaleY = 1.03f }
            shadowElevation = 6.dp.toPx()
        }
    }, enableDismissFromStartToEnd = !held, enableDismissFromEndToStart = false, backgroundContent = {
        Box(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.errorContainer).padding(horizontal = Space.xl), contentAlignment = Alignment.CenterStart) {
            Icon(painterResource(Media3.drawable.media3_icon_queue_remove), null, tint = MaterialTheme.colorScheme.onErrorContainer)
        }
    }) {
        Row(Modifier.fillMaxWidth().heightIn(min = 64.dp)
            .background(when { held -> MaterialTheme.colorScheme.surfaceContainerHighest; highlighted -> MaterialTheme.colorScheme.secondaryContainer
                else -> MaterialTheme.colorScheme.surfaceContainerLow })
            .pointerInput(entry.id) {
                detectDragGesturesAfterLongPress(onDragStart = { reorder.start(entry.id) }, onDragEnd = {
                    reorder.drop()?.let { (id, before) -> move(id, before) }
                }, onDragCancel = { reorder.cancel(entries()) }) { change, amount -> change.consume(); reorder.drag(amount.y) }
            }
            .clickable(onClickLabel = null, onClick = onTap)
            .semantics(mergeDescendants = true) {
                if (stateLabel != null) stateDescription = stateLabel
                customActions = actions + listOf(CustomAccessibilityAction(moveUp) { step(true) }, CustomAccessibilityAction(moveDown) { step(false) },
                    CustomAccessibilityAction(removeLabel) { remove(); true })
            }
            .padding(start = Space.l), verticalAlignment = Alignment.CenterVertically) {
            EntryCover(entry.uri, 48.dp, 12.dp, Modifier.alpha(if (dim) .6f else 1f))
            Column(Modifier.weight(1f).padding(horizontal = Space.m, vertical = Space.s).alpha(if (dim) .6f else 1f),
                verticalArrangement = Arrangement.spacedBy(Space.xxs)) {
                Text(title, Modifier.fillMaxWidth(), maxLines = 2, overflow = TextOverflow.Ellipsis,
                    style = MaterialTheme.typography.bodyLarge.copy(textDirection = titleDirection(title), textAlign = TextAlign.Start),
                    color = if (highlighted) MaterialTheme.colorScheme.onSecondaryContainer else MaterialTheme.colorScheme.onSurface)
                if (meta != null) Text(meta, Modifier.fillMaxWidth(), style = MaterialTheme.typography.bodySmall.copy(textAlign = TextAlign.Start),
                    color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1)
            }
            trailing()
            // The handle picks the row up at once (no long press); TalkBack uses Move up / Move down instead.
            if (handle) Box(Modifier.size(48.dp).pointerInput(entry.id) {
                detectDragGestures(onDragStart = { reorder.start(entry.id) }, onDragEnd = {
                    reorder.drop()?.let { (id, before) -> move(id, before) }
                }, onDragCancel = { reorder.cancel(entries()) }) { change, amount -> change.consume(); reorder.drag(amount.y) }
            }.semantics { contentDescription = dragLabel; invisibleToUser() }, contentAlignment = Alignment.Center) {
                Icon(painterResource(R.drawable.ic_drag_handle), null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
    }
}
