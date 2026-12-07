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
import androidx.compose.foundation.lazy.itemsIndexed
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
                if (pinned) Box(Modifier.padding(horizontal = Space.m)) { MiniBarContent(listen, state, language) }
                else PlayerControls(listen, state, language)
            }
            Text(stringResource(R.string.listen_queue), Modifier.padding(horizontal = Space.xl, vertical = Space.s)
                .semantics { heading() }, style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            QueueList(listen, state, language, Modifier.weight(1f))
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
                Text(NezzelFormat.firstStrong(title), style = MaterialTheme.typography.titleMedium.copy(textDirection = TextDirection.Content),
                    maxLines = 3, overflow = TextOverflow.Ellipsis)
                Text(stringResource(R.string.listen_position, NezzelFormat.count(index + 1, language), NezzelFormat.count(state.entries.size, language)),
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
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
 * [offset] in its layer only; crossing a neighbour's middle swaps the two in [order] (one tick), and the drop sends one move().
 */
@Stable
internal class QueueReorder(private val list: LazyListState, private val haptics: HapticFeedback) {
    var order by mutableStateOf<List<QueueEntry>>(emptyList())
    var dragging by mutableStateOf<String?>(null); private set
    private var index = -1
    private var startIndex = -1
    private var delta by mutableFloatStateOf(0f)
    private var initialOffset = 0
    /** The held row's shift from its slot; read in its graphics layer only. */
    val offset: Float get() {
        val info = list.layoutInfo.visibleItemsInfo.firstOrNull { it.index == index } ?: return 0f
        return initialOffset + delta - info.offset
    }

    fun sync(entries: List<QueueEntry>) { if (dragging == null) order = entries }

    fun start(id: String) {
        val at = order.indexOfFirst { it.id == id }
        val info = list.layoutInfo.visibleItemsInfo.firstOrNull { it.index == at } ?: return
        dragging = id; index = at; startIndex = at; delta = 0f; initialOffset = info.offset
        haptics.performHapticFeedback(HapticFeedbackType.LongPress)
    }

    fun drag(dy: Float) {
        if (dragging == null) return
        delta += dy
        val held = list.layoutInfo.visibleItemsInfo.firstOrNull { it.index == index } ?: return
        val top = held.offset + offset
        val middle = top + held.size / 2f
        val target = list.layoutInfo.visibleItemsInfo.firstOrNull { it.index != index && middle.toInt() in it.offset..(it.offset + it.size) }
            ?: return
        if (target.index !in order.indices) return
        order = order.toMutableList().apply { add(target.index, removeAt(index)) }
        index = target.index
        haptics.performHapticFeedback(HapticFeedbackType.SegmentTick)
    }

    /** Pixels per frame to scroll while the held row sits in an edge band; 0 elsewhere. */
    fun edgeSpeed(band: Float, maxPerFrame: Float): Float {
        if (dragging == null) return 0f
        val info = list.layoutInfo
        val held = info.visibleItemsInfo.firstOrNull { it.index == index } ?: return 0f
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
        val moved = index != startIndex
        val result = if (moved) id to dropAnchor(order, index) { it.id } else null
        haptics.performHapticFeedback(HapticFeedbackType.GestureEnd)
        dragging = null; delta = 0f
        return result
    }

    fun cancel(entries: List<QueueEntry>) { dragging = null; delta = 0f; order = entries }
}

@Composable
private fun QueueList(listen: ListenState, state: QueueState, language: String, modifier: Modifier) {
    val currentIndex = state.entries.indexOfFirst { it.id == state.currentId }
    val list = rememberLazyListState(initialFirstVisibleItemIndex = currentIndex.coerceAtLeast(0))
    val haptics = LocalHapticFeedback.current
    val reorder = remember(list) { QueueReorder(list, haptics).also { it.sync(state.entries) } }
    val entries by rememberUpdatedState(state.entries)
    SideEffect { reorder.sync(state.entries) }
    // Opens with the playing file at the top; what already played sits above it.
    LaunchedEffect(list) { if (currentIndex > 0) list.scrollToItem(currentIndex) }
    val density = LocalDensity.current
    val dragging = reorder.dragging != null
    // Auto-scroll near the list's edges while a row is held, up to 1500 dp/s.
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
    val after = state.entries.size - 1 - currentIndex
    if (after <= 0 && state.entries.size <= 1) {
        Column(modifier.fillMaxWidth().padding(Space.xl), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(Space.s)) {
            Text(stringResource(R.string.listen_nothing_next), style = MaterialTheme.typography.titleMedium)
            Text(stringResource(R.string.listen_nothing_next_body), style = MaterialTheme.typography.bodyMedium, textAlign = TextAlign.Center,
                color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        return
    }
    LazyColumn(modifier.fillMaxWidth().testTag(LISTEN_QUEUE_TAG), state = list, contentPadding = PaddingValues(bottom = Space.xxl * 2)) {
        itemsIndexed(reorder.order, key = { _, entry -> entry.id }, contentType = { _, _ -> "entry" }) { index, entry ->
            val held = reorder.dragging == entry.id
            QueueRow(entry, index, current = entry.id == state.currentId, played = currentIndex >= 0 && index < currentIndex, held = held,
                reorder = reorder, listen = listen, entries = { entries }, language = language,
                modifier = if (held) Modifier.zIndex(1f) else Modifier.animateItem(fadeInSpec = null, fadeOutSpec = tween(100),
                    placementSpec = androidx.compose.animation.core.spring(1f, 1400f, IntOffset.VisibilityThreshold)))
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun QueueRow(entry: QueueEntry, index: Int, current: Boolean, played: Boolean, held: Boolean, reorder: QueueReorder, listen: ListenState,
                     entries: () -> List<QueueEntry>, language: String, modifier: Modifier) {
    val title = rememberEntryTitle(entry.uri)
    val library = LocalListenLibrary.current
    val duration = remember(entry.uri, library) { library.find(entry.uri)?.durationMillis?.takeIf { it > 0 } }
    val haptics = LocalHapticFeedback.current
    val reduced = LocalReducedMotion.current
    // Toward end removes (mirrored in Arabic: the dismiss state follows the layout direction).
    val swipe = rememberSwipeToDismissBoxState(positionalThreshold = { it * ListenMotion.REMOVE_SHARE })
    LaunchedEffect(swipe) {
        snapshotFlow { swipe.targetValue }.collect { if (it == SwipeToDismissBoxValue.StartToEnd) haptics.performHapticFeedback(HapticFeedbackType.GestureThresholdActivate) }
    }
    LaunchedEffect(swipe) {
        snapshotFlow { swipe.currentValue }.collect {
            if (it == SwipeToDismissBoxValue.StartToEnd) { haptics.performHapticFeedback(HapticFeedbackType.Confirm); listen.remove(entry) }
        }
    }
    val moveUp = stringResource(R.string.listen_move_up)
    val moveDown = stringResource(R.string.listen_move_down)
    val removeLabel = stringResource(R.string.listen_remove)
    val nowLabel = stringResource(R.string.listen_now)
    val dragLabel = stringResource(R.string.listen_drag)
    fun step(up: Boolean): Boolean {
        val move = stepMove(entries().map { it.id }, entry.id, up)
        if (move is StepMove.Before) listen.move(entry.id, move.anchor)
        return move is StepMove.Before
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
            .background(when { held -> MaterialTheme.colorScheme.surfaceContainerHighest; current -> MaterialTheme.colorScheme.secondaryContainer
                else -> MaterialTheme.colorScheme.surfaceContainerLow })
            .pointerInput(entry.id) {
                detectDragGesturesAfterLongPress(onDragStart = { reorder.start(entry.id) }, onDragEnd = {
                    reorder.drop()?.let { (id, before) -> listen.move(id, before) }
                }, onDragCancel = { reorder.cancel(entries()) }) { change, amount -> change.consume(); reorder.drag(amount.y) }
            }
            .clickable(onClickLabel = null) { listen.jumpTo(entry.id) }
            .semantics(mergeDescendants = true) {
                if (current) stateDescription = nowLabel
                customActions = listOf(CustomAccessibilityAction(moveUp) { step(true) }, CustomAccessibilityAction(moveDown) { step(false) },
                    CustomAccessibilityAction(removeLabel) { listen.remove(entry); true })
            }
            .padding(start = Space.l), verticalAlignment = Alignment.CenterVertically) {
            EntryCover(entry.uri, 48.dp, 12.dp, Modifier.alpha(if (played) .6f else 1f))
            Column(Modifier.weight(1f).padding(horizontal = Space.m, vertical = Space.s).alpha(if (played) .6f else 1f),
                verticalArrangement = Arrangement.spacedBy(Space.xxs)) {
                Text(NezzelFormat.firstStrong(title), style = MaterialTheme.typography.bodyLarge.copy(textDirection = TextDirection.Content),
                    maxLines = 2, overflow = TextOverflow.Ellipsis,
                    color = if (current) MaterialTheme.colorScheme.onSecondaryContainer else MaterialTheme.colorScheme.onSurface)
                if (current || duration != null) Text(listOfNotNull(nowLabel.takeIf { current }, duration?.let(NezzelFormat::durationMillis)).joinToString(" · "),
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1)
            }
            // The handle picks the row up at once (no long press); TalkBack uses Move up / Move down instead.
            Box(Modifier.size(48.dp).pointerInput(entry.id) {
                detectDragGestures(onDragStart = { reorder.start(entry.id) }, onDragEnd = {
                    reorder.drop()?.let { (id, before) -> listen.move(id, before) }
                }, onDragCancel = { reorder.cancel(entries()) }) { change, amount -> change.consume(); reorder.drag(amount.y) }
            }.semantics { contentDescription = dragLabel; invisibleToUser() }, contentAlignment = Alignment.Center) {
                Icon(painterResource(R.drawable.ic_drag_handle), null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
    }
}
