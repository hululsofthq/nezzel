package dev.ahmed.savlino.listen

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import android.net.Uri
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import dev.ahmed.savlino.playback.QueueState
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import dev.ahmed.savlino.R
import dev.ahmed.savlino.downloads.SavedMediaKind
import dev.ahmed.savlino.locale.NezzelFormat
import dev.ahmed.savlino.playback.QueueEntry
import dev.ahmed.savlino.ui.ThumbnailKind
import dev.ahmed.savlino.ui.theme.Space
import dev.ahmed.savlino.viewer.rememberMediaThumbnail
import androidx.media3.session.R as Media3

/** The listen page, for tests. */
const val LISTEN_PAGE_TAG = "listen_page"

/**
 * Listen mode on the video page: the page stays, now the queue's player. Its own bar (Minimize, and Watch while the
 * queue plays this page's video), the picture as a 16:9 card, the name and "2 of 9", the seek bar with both times, then
 * Back 10 s · Previous · Play · Next · Forward 10 s, and at the bottom the next file: a tap or a drag up opens the queue.
 * The seek bar and transport keep their left-to-right order in Arabic, like every Android player.
 *
 * The page lies over the video page: a layer under its content takes every touch the controls don't, so nothing reaches
 * the video underneath, and the controls themselves get their taps first.
 */
@Composable
fun ListenPage(language: String, onEmpty: () -> Unit, onCollapse: () -> Unit, modifier: Modifier = Modifier,
               watch: Uri? = null, onWatch: () -> Unit = {}) {
    val listen = LocalListen.current ?: return
    val state by listen.state.collectAsState()
    val entry = state.entries.firstOrNull { it.id == state.currentId }
    if (entry == null) {
        // The queue ran out or was cleared elsewhere: nothing to listen to here any more.
        androidx.compose.runtime.LaunchedEffect(Unit) { onEmpty() }
        return
    }
    val index = state.entries.indexOf(entry)
    val title = rememberEntryTitle(entry.uri)
    val progress = rememberListenProgress(state)
    val playing = state.playWhenReady
    val upNext = state.entries.getOrNull(index + 1)
    // The viewer's own accent: light enough on black in either app theme.
    val colors = dev.ahmed.savlino.viewer.viewerColors()
    val position = stringResource(R.string.listen_position, NezzelFormat.count(index + 1, language), NezzelFormat.count(state.entries.size, language))
    Box(modifier.fillMaxSize().background(Color.Black).testTag(LISTEN_PAGE_TAG)) {
        // Under the content: takes what the controls leave, so the video page below never sees a tap or a drag.
        Spacer(Modifier.matchParentSize().pointerInput(Unit) {
            awaitEachGesture {
                do { val event = awaitPointerEvent(); event.changes.forEach { it.consume() } } while (event.changes.any { it.pressed })
            }
        })
        Column(Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.safeDrawing)) {
            ListenTopBar(onCollapse, if (watch != null && watch == entry.uri) onWatch else null) { SaveToPlaylistButton(entry.uri, Color.White) }
            Column(Modifier.weight(1f).fillMaxWidth().padding(horizontal = Space.xl),
                verticalArrangement = Arrangement.spacedBy(Space.l, Alignment.CenterVertically)) {
                // The artwork is the page's hero: a square as wide as the page, shrinking only when the screen is short.
                ListenArt(entry, Modifier.fillMaxWidth().weight(1f, fill = false).aspectRatio(1f, matchHeightConstraintsFirst = true)
                    .align(Alignment.CenterHorizontally))
                Column(verticalArrangement = Arrangement.spacedBy(Space.xs)) {
                    Text(title, Modifier.fillMaxWidth().semantics { heading() }, color = Color.White, maxLines = 3,
                        overflow = TextOverflow.Ellipsis,
                        style = MaterialTheme.typography.headlineSmall.copy(textDirection = titleDirection(title), textAlign = TextAlign.Start))
                    Text(position, style = MaterialTheme.typography.bodyLarge, color = Color.White.copy(alpha = .7f))
                }
                CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
                    Column {
                        ListenSeek(progress, state.durationMs, colors, listen::seekTo)
                        Transport(listen, state, progress, playing, colors)
                    }
                }
            }
            UpNextStrip(listen, upNext, state.entries.size - 1 - index, language,
                Modifier.padding(horizontal = Space.xl).padding(top = Space.m, bottom = Space.l))
        }
    }
}

/** Minimize (back to the mini player, the sound goes on) and, while the queue plays this page's video, Watch. */
@Composable
private fun ListenTopBar(onCollapse: () -> Unit, onWatch: (() -> Unit)?, save: @Composable () -> Unit) {
    Row(Modifier.fillMaxWidth().height(56.dp).padding(horizontal = Space.xs), verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(Space.s)) {
        IconButton(onCollapse, Modifier.size(48.dp), colors = IconButtonDefaults.iconButtonColors(contentColor = Color.White)) {
            Icon(Icons.Default.KeyboardArrowDown, stringResource(R.string.viewer_minimize))
        }
        Spacer(Modifier.weight(1f))
        if (onWatch != null) {
            Surface(onWatch, Modifier.padding(end = Space.s).heightIn(min = 48.dp), shape = RoundedCornerShape(24.dp), color = Color.White.copy(alpha = .14f), contentColor = Color.White) {
                Row(Modifier.padding(horizontal = Space.l, vertical = Space.s), verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(Space.s)) {
                    Icon(painterResource(R.drawable.ic_watch), null, Modifier.size(24.dp))
                    Text(stringResource(R.string.listen_watch), style = MaterialTheme.typography.labelLarge)
                }
            }
        }
        save()
    }
}

/**
 * The seek bar with the time so far on the left and the length on the right. It follows the frame-driven progress at a
 * second's grain, so the page recomposes once a second at most; a drag holds the thumb until the player gets there.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun ListenSeek(progress: ListenProgress, duration: Long, colors: dev.ahmed.savlino.viewer.ViewerColors, onSeek: (Long) -> Unit) {
    val second by remember(progress, duration) { derivedStateOf { (progress.value * duration).toLong() / 1000 } }
    var dragging by remember { mutableStateOf<Float?>(null) }
    val known = duration > 0
    val shown = dragging ?: if (known) (second * 1000f / duration).coerceIn(0f, 1f) else 0f
    val label = stringResource(R.string.viewer_position)
    val time = MaterialTheme.typography.labelMedium.copy(textDirection = TextDirection.Ltr)
    val slider = SliderDefaults.colors(thumbColor = colors.accent, activeTrackColor = colors.accent, inactiveTrackColor = Color.White.copy(alpha = .24f),
        disabledThumbColor = Color.White.copy(alpha = .6f), disabledActiveTrackColor = Color.White.copy(alpha = .6f),
        disabledInactiveTrackColor = Color.White.copy(alpha = .24f))
    // A thin line and a round thumb, as on the video page; the thumb's 48dp slot keeps the bar easy to grab.
    Slider(shown, { dragging = it }, Modifier.fillMaxWidth().semantics { contentDescription = label }, enabled = known,
        onValueChangeFinished = { dragging?.let { onSeek((it * duration).toLong()) }; dragging = null }, colors = slider,
        thumb = { Box(Modifier.size(20.dp, 48.dp), contentAlignment = Alignment.Center) {
            Box(Modifier.size(20.dp).background(if (known) colors.accent else Color.White.copy(alpha = .6f), CircleShape)) } },
        track = { state -> SliderDefaults.Track(state, Modifier.height(4.dp), enabled = known, colors = slider,
            drawStopIndicator = null, thumbTrackGapSize = 0.dp) })
    Row(Modifier.fillMaxWidth().clearAndSetSemantics {}) {
        Text(NezzelFormat.durationMillis(((dragging?.times(duration))?.toLong() ?: (second * 1000))), style = time, color = Color.White.copy(alpha = .72f))
        Spacer(Modifier.weight(1f))
        if (known) Text(NezzelFormat.durationMillis(duration), style = time, color = Color.White.copy(alpha = .72f))
    }
}

/** Back 10 s · Previous · Play · Next · Forward 10 s, left to right in every language. */
@Composable
private fun Transport(listen: ListenState, state: QueueState, progress: ListenProgress, playing: Boolean, colors: dev.ahmed.savlino.viewer.ViewerColors) {
    val tint = IconButtonDefaults.iconButtonColors(contentColor = Color.White, disabledContentColor = Color.White.copy(alpha = .38f))
    val duration = state.durationMs
    fun skip(by: Long) {
        val at = (progress.value * duration).toLong() + by
        listen.seekTo(if (duration > 0) at.coerceIn(0, duration) else at.coerceAtLeast(0))
    }
    Row(Modifier.fillMaxWidth().padding(top = Space.s), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
        IconButton({ skip(-10_000) }, Modifier.size(56.dp), enabled = duration > 0, colors = tint) {
            Icon(painterResource(Media3.drawable.media3_icon_skip_back_10), stringResource(R.string.viewer_seek_back_10), Modifier.size(32.dp))
        }
        IconButton({ listen.step(MiniStep.PREVIOUS) }, Modifier.size(56.dp), enabled = listen.canStep(state, MiniStep.PREVIOUS), colors = tint) {
            Icon(painterResource(Media3.drawable.media3_icon_previous), stringResource(R.string.playback_previous), Modifier.size(32.dp))
        }
        FilledIconButton(listen::toggle, Modifier.size(80.dp), colors = IconButtonDefaults.filledIconButtonColors(
            containerColor = colors.accent, contentColor = colors.onAccent)) {
            Icon(painterResource(if (playing) Media3.drawable.media3_icon_pause else Media3.drawable.media3_icon_play),
                stringResource(if (playing) R.string.viewer_pause else R.string.viewer_play), Modifier.size(36.dp))
        }
        IconButton({ listen.step(MiniStep.NEXT) }, Modifier.size(56.dp), enabled = listen.canStep(state, MiniStep.NEXT), colors = tint) {
            Icon(painterResource(Media3.drawable.media3_icon_next), stringResource(R.string.playback_next), Modifier.size(32.dp))
        }
        IconButton({ skip(10_000) }, Modifier.size(56.dp), enabled = duration > 0, colors = tint) {
            Icon(painterResource(Media3.drawable.media3_icon_skip_forward_10), stringResource(R.string.viewer_seek_forward_10), Modifier.size(32.dp))
        }
    }
}

/** The next file and how many follow; a tap or an upward drag opens the queue. */
@Composable
private fun UpNextStrip(listen: ListenState, next: QueueEntry?, after: Int, language: String, modifier: Modifier) {
    val openLabel = stringResource(R.string.listen_open)
    val heading = if (next == null) stringResource(R.string.listen_nothing_next)
        else stringResource(R.string.listen_group_later, NezzelFormat.count(after, language))
    val title = next?.let { rememberEntryTitle(it.uri) }
    val density = LocalDensity.current
    Surface(modifier.fillMaxWidth().heightIn(min = 72.dp)
        .pointerInput(Unit) {
            val open = with(density) { ListenMotion.OPEN_DISTANCE.dp.toPx() }
            var total = 0f
            detectVerticalDragGestures(onDragStart = { total = 0f }, onDragEnd = { if (total <= -open) listen.sheetOpen = true }) { change, dy ->
                change.consume(); total += dy
            }
        }
        .clickable(onClickLabel = openLabel) { listen.sheetOpen = true }
        .semantics(mergeDescendants = true) { contentDescription = listOfNotNull(heading, title).joinToString(", ") },
        shape = RoundedCornerShape(28.dp), color = Color.White.copy(alpha = .12f), contentColor = Color.White) {
        Row(Modifier.padding(horizontal = Space.l, vertical = Space.m), verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(Space.m)) {
            if (next != null) EntryCover(next.uri, 48.dp, 12.dp)
            Column(Modifier.weight(1f).clearAndSetSemantics {}, verticalArrangement = Arrangement.spacedBy(Space.xxs)) {
                Text(heading, style = MaterialTheme.typography.bodyMedium, color = Color.White.copy(alpha = .7f), maxLines = 1)
                if (title != null) Text(title, Modifier.fillMaxWidth(), maxLines = 1, overflow = TextOverflow.Ellipsis,
                    style = MaterialTheme.typography.titleMedium.copy(textDirection = titleDirection(title), textAlign = TextAlign.Start))
            }
            Icon(painterResource(Media3.drawable.media3_icon_queue_next), null)
        }
    }
}

/**
 * The file's real picture (a video's frame, a song's embedded cover), cropped square and decoded off the main thread at
 * the size it shows; without one, Nezzel's teal tile with the music note. Nothing made up.
 */
@Composable
private fun ListenArt(entry: QueueEntry, modifier: Modifier) {
    val library = LocalListenLibrary.current
    val kind = remember(entry.uri, library) { if (library.find(entry.uri)?.kind == SavedMediaKind.VIDEO) ThumbnailKind.VIDEO else ThumbnailKind.AUDIO }
    BoxWithConstraints(modifier) {
        val side = with(LocalDensity.current) { minOf(maxWidth, maxHeight).roundToPx() }
        val picture = rememberMediaThumbnail(entry.uri, kind, side)
        Surface(Modifier.fillMaxSize(), shape = RoundedCornerShape(28.dp), color = MaterialTheme.colorScheme.primaryContainer,
            contentColor = MaterialTheme.colorScheme.onPrimaryContainer) {
            picture?.let { Image(it.asImageBitmap(), null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop) }
                ?: Box(contentAlignment = Alignment.Center) { Icon(painterResource(R.drawable.ic_music), null, Modifier.fillMaxSize(.3f)) }
        }
    }
}
