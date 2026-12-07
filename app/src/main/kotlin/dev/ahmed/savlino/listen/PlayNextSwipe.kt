package dev.ahmed.savlino.listen

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.draggable
import androidx.compose.foundation.gestures.rememberDraggableState
import androidx.compose.foundation.layout.*
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.semantics.clearAndSetSemantics
import dev.ahmed.savlino.R
import dev.ahmed.savlino.ui.theme.LocalReducedMotion
import dev.ahmed.savlino.ui.theme.Space
import kotlinx.coroutines.launch
import androidx.media3.session.R as Media3

/**
 * A Downloads row that can be swiped toward start to play next: one stop at 72dp (a tick), then resistance past 55% of the
 * width; released past the stop it plays next, and the row always springs back. Nothing is ever removed by a swipe here.
 */
@Composable
fun PlayNextSwipe(enabled: Boolean, onPlayNext: () -> Unit, modifier: Modifier = Modifier, content: @Composable () -> Unit) {
    val rtl = isRtl()
    val haptics = LocalHapticFeedback.current
    val reduced = LocalReducedMotion.current
    val density = LocalDensity.current
    val stop = with(density) { ListenMotion.NEXT_STOP.dp.toPx() }
    val scope = rememberCoroutineScope()
    // Distance toward start, in pixels (≥ 0); drawn as a layer shift only.
    val distance = remember { Animatable(0f) }
    var raw by remember { mutableFloatStateOf(0f) }
    var width by remember { mutableIntStateOf(0) }
    var armed by remember { mutableStateOf(false) }
    val towardStart = if (rtl) 1f else -1f
    val state = rememberDraggableState { delta ->
        raw = (raw + delta * towardStart).coerceAtLeast(0f)
        val past = raw >= stop
        if (past != armed) { armed = past; haptics.performHapticFeedback(HapticFeedbackType.GestureThresholdActivate) }
        val shown = rowFollow(raw, width * ListenMotion.RESIST_SHARE)
        scope.launch { distance.snapTo(if (reduced) minOf(shown, stop) else shown) }
    }
    val tint by animateColorAsState(if (armed) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.secondaryContainer,
        tween(if (reduced) 0 else 100), label = "play-next-tint")
    val onTint = if (armed) MaterialTheme.colorScheme.onPrimary else MaterialTheme.colorScheme.onSecondaryContainer
    Box(modifier.onSizeChanged { width = it.width }) {
        // Behind the row, on the side it uncovers (the end side): what letting go will do.
        if (enabled) Row(Modifier.matchParentSize().clearAndSetSemantics {}.clip(MaterialTheme.shapes.medium).graphicsLayer { alpha = if (distance.value > 0f) 1f else 0f }
            .background(tint).padding(horizontal = Space.xl), horizontalArrangement = Arrangement.spacedBy(Space.s, Alignment.End),
            verticalAlignment = Alignment.CenterVertically) {
            Icon(painterResource(Media3.drawable.media3_icon_queue_next), null, tint = onTint)
            Text(stringResource(R.string.listen_play_next), color = onTint, style = MaterialTheme.typography.labelLarge, maxLines = 1)
        }
        Box(Modifier.graphicsLayer { translationX = distance.value * towardStart }
            .draggable(state, Orientation.Horizontal, enabled = enabled, onDragStopped = {
                val play = raw >= stop
                raw = 0f; armed = false
                if (play) onPlayNext()
                scope.launch { if (reduced) distance.snapTo(0f) else distance.animateTo(0f, spring(1f, 800f)) }
            })) { content() }
    }
}
