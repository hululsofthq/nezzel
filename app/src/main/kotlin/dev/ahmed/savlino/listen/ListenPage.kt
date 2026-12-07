package dev.ahmed.savlino.listen

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectVerticalDragGestures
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
 * Listen mode on the video page: the page stays, now the queue's player. The picture is a 16:9 card, then the name, the
 * position line and Previous / Play / Next (transport keeps its order in Arabic, like every Android player), and at the
 * bottom the next file: a tap or a drag up opens the queue. The viewer's own bar above it still closes the page, which
 * leaves the sound playing in the mini player.
 */
@Composable
fun ListenPage(language: String, onEmpty: () -> Unit, modifier: Modifier = Modifier) {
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
    Column(modifier.fillMaxSize().background(Color.Black).testTag(LISTEN_PAGE_TAG)
        .padding(horizontal = Space.xl).padding(top = Space.s, bottom = Space.l)) {
        ListenArt(entry, Modifier.fillMaxWidth().aspectRatio(16f / 9f))
        Spacer(Modifier.height(Space.xl))
        Text(NezzelFormat.firstStrong(title), Modifier.fillMaxWidth().semantics { heading() }, color = Color.White, maxLines = 3,
            overflow = TextOverflow.Ellipsis,
            style = MaterialTheme.typography.headlineSmall.copy(textDirection = titleDirection(title), textAlign = TextAlign.Start))
        Spacer(Modifier.height(Space.xs))
        Text(position, style = MaterialTheme.typography.bodyLarge, color = Color.White.copy(alpha = .7f))
        Spacer(Modifier.weight(1f))
        Box(Modifier.fillMaxWidth().height(4.dp).progressLine(progress, colors.accent, Color.White.copy(alpha = .24f), 4.dp))
        Spacer(Modifier.height(Space.l))
        CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(Space.xl, Alignment.CenterHorizontally),
                verticalAlignment = Alignment.CenterVertically) {
                val tint = IconButtonDefaults.iconButtonColors(contentColor = Color.White, disabledContentColor = Color.White.copy(alpha = .38f))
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
            }
        }
        Spacer(Modifier.height(Space.xl))
        UpNextStrip(listen, upNext, state.entries.size - 1 - index, language)
    }
}

/** The next file and how many follow; a tap or an upward drag opens the queue. */
@Composable
private fun UpNextStrip(listen: ListenState, next: QueueEntry?, after: Int, language: String) {
    val openLabel = stringResource(R.string.listen_open)
    val heading = if (next == null) stringResource(R.string.listen_nothing_next)
        else stringResource(R.string.listen_group_later, NezzelFormat.count(after, language))
    val title = next?.let { rememberEntryTitle(it.uri) }
    val density = LocalDensity.current
    Surface(Modifier.fillMaxWidth().heightIn(min = 72.dp)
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
                if (title != null) Text(NezzelFormat.firstStrong(title), Modifier.fillMaxWidth(), maxLines = 1, overflow = TextOverflow.Ellipsis,
                    style = MaterialTheme.typography.titleMedium.copy(textDirection = titleDirection(title), textAlign = TextAlign.Start))
            }
            Icon(painterResource(Media3.drawable.media3_icon_queue_next), null)
        }
    }
}

/** The file's picture as a rounded 16:9 card, decoded off the main thread at the card's width; a music note without one. */
@Composable
private fun ListenArt(entry: QueueEntry, modifier: Modifier) {
    val library = LocalListenLibrary.current
    val kind = remember(entry.uri, library) { if (library.find(entry.uri)?.kind == SavedMediaKind.AUDIO) ThumbnailKind.AUDIO else ThumbnailKind.VIDEO }
    val width = with(LocalDensity.current) { 360.dp.roundToPx() }
    val picture = rememberMediaThumbnail(entry.uri, kind, width)
    Surface(modifier, shape = RoundedCornerShape(24.dp), color = MaterialTheme.colorScheme.tertiaryContainer,
        contentColor = MaterialTheme.colorScheme.onTertiaryContainer) {
        picture?.let { Image(it.asImageBitmap(), null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop) }
            ?: Box(contentAlignment = Alignment.Center) { Icon(painterResource(R.drawable.ic_music), null, Modifier.size(48.dp)) }
    }
}
