package dev.ahmed.savlino.listen

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.Crossfade
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.*
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChange
import androidx.compose.ui.input.pointer.util.VelocityTracker
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInWindow
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import dev.ahmed.savlino.R
import dev.ahmed.savlino.locale.NezzelFormat
import dev.ahmed.savlino.playback.QueueState
import dev.ahmed.savlino.ui.theme.Dock
import dev.ahmed.savlino.ui.theme.LocalReducedMotion
import dev.ahmed.savlino.ui.theme.Motion
import kotlinx.coroutines.launch
import kotlin.math.abs
import androidx.media3.session.R as Media3

/** The mini player's node, for tests. */
const val LISTEN_BAR_TAG = "listen_bar"

/**
 * The queue's mini player above the tabs: cover, name, "2 of 9", Play/Pause and Next, with a thin progress line. A tap or a
 * swipe up opens the queue; a sideways swipe steps (toward the left = next, in both languages, like the buttons); a swipe
 * down closes it with Undo.
 * Takes the slot only while nothing else (a viewer's own music bar) is there.
 */
@Composable
fun ListenMiniBar(language: String, modifier: Modifier = Modifier) {
    val listen = LocalListen.current ?: return
    val state by listen.state.collectAsState()
    val reduced = LocalReducedMotion.current
    // The queue sheet is a window of its own; hosted here so a tab switch enters nothing new. It opens over a listen
    // page too: a video's page never puts a music bar in this slot.
    ListenSheetHost(language)
    PlaylistPickHost(language)
    AnimatedVisibility(listen.shows(state), modifier,
        enter = if (reduced) fadeIn(tween(150)) else slideInVertically(tween(400, easing = Motion.EaseOut)) { it } + fadeIn(tween(150)),
        exit = if (reduced) fadeOut(tween(100)) else slideOutVertically(tween(200)) { it } + fadeOut(tween(200))) {
        // Keep the last shown file while it leaves.
        val shown = remember { arrayOf(state) }
        if (state.currentId != null) shown[0] = state
        Box(Modifier.padding(bottom = Dock.GAP)) { MiniBarContent(listen, shown[0], language) }
    }
}

@Composable
internal fun MiniBarContent(listen: ListenState, state: QueueState, language: String) {
    val entry = state.entries.firstOrNull { it.id == state.currentId } ?: return
    val index = state.entries.indexOf(entry)
    val title = rememberEntryTitle(entry.uri)
    val position = stringResource(R.string.listen_position, NezzelFormat.count(index + 1, language), NezzelFormat.count(state.entries.size, language))
    val playing = state.playWhenReady
    val progress = rememberListenProgress(state)
    val reduced = LocalReducedMotion.current
    val haptics = LocalHapticFeedback.current
    val scope = rememberCoroutineScope()
    val density = LocalDensity.current
    val window = LocalWindowInfo.current
    val gestureInsets = WindowInsets.systemGestures
    val offsetX = remember { Animatable(0f) }
    val offsetY = remember { Animatable(0f) }
    var windowLeft by remember { mutableFloatStateOf(0f) }
    val canNext = listen.canStep(state, MiniStep.NEXT)
    val canPrevious = listen.canStep(state, MiniStep.PREVIOUS)
    val currentCanNext by rememberUpdatedState(canNext)
    val currentCanPrevious by rememberUpdatedState(canPrevious)
    val label = stringResource(if (playing) R.string.listen_playing else R.string.listen_paused, title, position)
    val playLabel = stringResource(if (playing) R.string.viewer_pause else R.string.viewer_play)
    val nextLabel = stringResource(R.string.playback_next)
    val previousLabel = stringResource(R.string.playback_previous)
    val openLabel = stringResource(R.string.listen_open)
    val closeLabel = stringResource(R.string.listen_close)
    val open = { listen.sheetOpen = true }
    // A swipe down (or TalkBack's Close) closes; Undo brings the bar back where it was.
    LaunchedEffect(listen.closed) { if (!listen.closed) { offsetX.snapTo(0f); offsetY.snapTo(0f) } }
    Surface(Modifier.fillMaxWidth().height(64.dp)
        .onGloballyPositioned { windowLeft = it.positionInWindow().x }
        .graphicsLayer {
            translationX = offsetX.value
            translationY = offsetY.value.coerceAtLeast(-12.dp.toPx())
            alpha = if (offsetY.value > 0f) (1f - offsetY.value / (size.height * 1.5f)).coerceIn(0f, 1f) else 1f
        }
        .pointerInput(reduced) {
            val lock = ListenMotion.AXIS_LOCK.dp.toPx()
            awaitEachGesture {
                val down = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
                // A drag from the screen's edge band is the system's Back: never a skip.
                val x = windowLeft + down.position.x
                val leftBand = gestureInsets.getLeft(this, androidx.compose.ui.unit.LayoutDirection.Ltr).toFloat()
                val rightBand = gestureInsets.getRight(this, androidx.compose.ui.unit.LayoutDirection.Ltr).toFloat()
                if (x < leftBand || x > window.containerSize.width - rightBand) return@awaitEachGesture
                val tracker = VelocityTracker().apply { addPosition(down.uptimeMillis, down.position) }
                var total = Offset.Zero
                var axis = 0 // 0 undecided, 1 sideways, 2 up/down
                var armed = false
                while (true) {
                    val event = awaitPointerEvent(PointerEventPass.Initial)
                    val change = event.changes.firstOrNull { it.id == down.id } ?: break
                    if (!change.pressed) break
                    tracker.addPosition(change.uptimeMillis, change.position)
                    total += change.positionChange()
                    if (axis == 0 && total.getDistance() > lock) axis = if (abs(total.x) > abs(total.y)) 1 else 2
                    if (axis == 0) continue
                    // Ours now: the cover, buttons and tap underneath never see this drag.
                    change.consume()
                    if (axis == 1) {
                        val step = miniStep(total.x)
                        val can = step == MiniStep.NEXT && currentCanNext || step == MiniStep.PREVIOUS && currentCanPrevious
                        val follow = if (can) total.x else total.x * ListenMotion.EDGE_RESIST
                        val past = can && abs(total.x) >= size.width * ListenMotion.STEP_SHARE
                        if (past != armed) { armed = past; if (past) haptics.performHapticFeedback(HapticFeedbackType.GestureThresholdActivate) }
                        if (!reduced) scope.launch { offsetX.snapTo(follow) }
                    } else if (!reduced) scope.launch { offsetY.snapTo(total.y) }
                }
                if (axis == 0) return@awaitEachGesture
                val velocity = tracker.calculateVelocity()
                val dp = density.density
                if (axis == 1) {
                    val step = miniStep(total.x)
                    val can = step == MiniStep.NEXT && currentCanNext || step == MiniStep.PREVIOUS && currentCanPrevious
                    if (step != null && can && stepCommits(total.x, velocity.x, size.width.toFloat(), ListenMotion.STEP_FLING * dp)) {
                        listen.step(step)
                        scope.launch {
                            if (reduced) offsetX.snapTo(0f) else {
                                // Out the way the finger went, then the new name comes in from the other side.
                                offsetX.animateTo(if (total.x > 0) size.width.toFloat() else -size.width.toFloat(), spring(1f, 1400f), velocity.x)
                                offsetX.snapTo(if (total.x > 0) -size.width * .3f else size.width * .3f)
                                offsetX.animateTo(0f, spring(1f, 800f))
                            }
                        }
                    } else {
                        if (step != null && !can) haptics.performHapticFeedback(HapticFeedbackType.Reject)
                        scope.launch { offsetX.animateTo(0f, spring(1f, 800f), velocity.x) }
                    }
                } else {
                    when {
                        total.y <= -ListenMotion.OPEN_DISTANCE * dp || velocity.y <= -ListenMotion.OPEN_FLING * dp -> {
                            scope.launch { offsetY.animateTo(0f, spring(1f, 800f)) }
                            open()
                        }
                        total.y >= ListenMotion.CLOSE_DISTANCE * dp || velocity.y >= ListenMotion.CLOSE_FLING * dp -> {
                            haptics.performHapticFeedback(HapticFeedbackType.Confirm)
                            scope.launch {
                                if (!reduced) offsetY.animateTo(size.height * 1.5f, tween(200))
                                listen.close()
                            }
                        }
                        else -> scope.launch { offsetY.animateTo(0f, spring(1f, 800f), velocity.y) }
                    }
                }
            }
        }
        .clip(Dock.SHAPE)
        .clickable(onClickLabel = openLabel) { open() }
        .semantics {
            testTag = LISTEN_BAR_TAG
            contentDescription = label
            customActions = listOfNotNull(
                CustomAccessibilityAction(playLabel) { listen.toggle(); true },
                CustomAccessibilityAction(nextLabel) { listen.step(MiniStep.NEXT); true }.takeIf { canNext },
                CustomAccessibilityAction(previousLabel) { listen.step(MiniStep.PREVIOUS); true }.takeIf { canPrevious },
                CustomAccessibilityAction(closeLabel) { listen.close(); true })
        },
        shape = Dock.SHAPE, color = Dock.color, contentColor = MaterialTheme.colorScheme.onSurface, shadowElevation = Dock.SHADOW) {
        // The line runs along the bottom edge, inset past the rounded ends so the corners never cut it.
        Box(Modifier.fillMaxSize().progressLine(progress, MaterialTheme.colorScheme.primary, MaterialTheme.colorScheme.surfaceContainerHighest,
            height = 3.dp, inset = Dock.CORNER * .75f, bottom = true)) {
            Row(Modifier.fillMaxSize().padding(start = 8.dp, end = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                EntryCover(entry.uri, 48.dp, 16.dp)
                Crossfade(title to position, Modifier.weight(1f).padding(horizontal = 12.dp), animationSpec = tween(if (reduced) 0 else 150), label = "listen-title") { (shownTitle, shownPosition) ->
                    Column(Modifier.clearAndSetSemantics {}, verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        Text(shownTitle, Modifier.fillMaxWidth(), maxLines = 1, overflow = TextOverflow.Ellipsis,
                            style = MaterialTheme.typography.titleSmall.copy(textDirection = titleDirection(shownTitle), textAlign = TextAlign.Start))
                        Text(shownPosition, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1)
                    }
                }
                // Transport reads left to right in Arabic too: Play, then Next on its right.
                CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        IconButton(listen::toggle, Modifier.size(48.dp)) {
                            Icon(painterResource(if (playing) Media3.drawable.media3_icon_pause else Media3.drawable.media3_icon_play), playLabel, Modifier.size(24.dp))
                        }
                        IconButton({ listen.step(MiniStep.NEXT) }, Modifier.size(48.dp), enabled = canNext) {
                            Icon(painterResource(Media3.drawable.media3_icon_next), nextLabel, Modifier.size(24.dp))
                        }
                    }
                }
            }
        }
    }
}
