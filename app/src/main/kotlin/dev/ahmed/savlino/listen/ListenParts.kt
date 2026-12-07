package dev.ahmed.savlino.listen

import android.net.Uri
import android.os.SystemClock
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.withFrameMillis
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.unit.dp
import dev.ahmed.savlino.R
import dev.ahmed.savlino.downloads.SavedMediaKind
import dev.ahmed.savlino.playback.QueueState
import dev.ahmed.savlino.ui.ThumbnailKind
import dev.ahmed.savlino.viewer.audioTitle
import dev.ahmed.savlino.viewer.rememberMediaThumbnail

/** A queue file's name: the library's, else the provider's; "Audio" until either answers. */
@Composable
internal fun rememberEntryTitle(uri: Uri): String {
    val library = LocalListenLibrary.current
    val context = LocalContext.current
    val fallback = stringResource(R.string.playback_audio)
    val known = remember(uri, library) { library.find(uri)?.displayName }
    if (known != null) return known
    return produceState(fallback, uri) { value = audioTitle(context, uri) ?: fallback }.value
}

/** The file's cover at [size], decoded off the main thread at that size; a music note on a quiet tile without one. */
@Composable
internal fun EntryCover(uri: Uri, size: Dp, corner: Dp, modifier: Modifier = Modifier, playlist: Boolean = false) {
    val library = LocalListenLibrary.current
    val kind = remember(uri, library) { if (library.find(uri)?.kind == SavedMediaKind.VIDEO) ThumbnailKind.VIDEO else ThumbnailKind.AUDIO }
    val px = with(LocalDensity.current) { size.roundToPx() }
    val cover = rememberMediaThumbnail(uri, kind, px * 2)
    PlainCover(size, corner, modifier, playlist, cover)
}

/** A cover's tile: [picture] when there is one, else a glyph (a music note; for a [playlist], a teal tile with a list and a note). */
@Composable
internal fun PlainCover(size: Dp, corner: Dp, modifier: Modifier = Modifier, playlist: Boolean = false, picture: android.graphics.Bitmap? = null) {
    Surface(modifier.size(size), shape = RoundedCornerShape(corner),
        color = if (playlist) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.tertiaryContainer,
        contentColor = if (playlist) MaterialTheme.colorScheme.onPrimaryContainer else MaterialTheme.colorScheme.onTertiaryContainer) {
        if (picture != null) Image(picture.asImageBitmap(), null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
        else Box(contentAlignment = Alignment.Center) {
            Icon(painterResource(if (playlist) R.drawable.ic_queue_music else R.drawable.ic_music), null, Modifier.size(size * .45f))
        }
    }
}

/**
 * Where the current file is, 0..1, as a frame-driven value read only in draw: the line follows the player's last report and
 * runs on from it while playing, never past the file's end. Nothing recomposes for it.
 */
internal class ListenProgress {
    private val fraction = mutableFloatStateOf(0f)
    val value get() = fraction.floatValue
    fun set(value: Float) { fraction.floatValue = value.coerceIn(0f, 1f) }
}

@Composable
internal fun rememberListenProgress(state: QueueState): ListenProgress {
    val progress = remember { ListenProgress() }
    LaunchedEffect(state.currentId, state.positionMs, state.durationMs, state.isPlaying) {
        val duration = state.durationMs
        if (duration <= 0) { progress.set(0f); return@LaunchedEffect }
        val at = SystemClock.elapsedRealtime()
        progress.set(state.positionMs.toFloat() / duration)
        if (!state.isPlaying) return@LaunchedEffect
        while (true) withFrameMillis {
            progress.set((state.positionMs + SystemClock.elapsedRealtime() - at).toFloat() / duration)
        }
    }
    return progress
}

/**
 * A thin progress line, on the top edge or the [bottom] one, [inset] from both sides with round ends. Players keep the
 * line left to right in either language (the timeline is not mirrored), so it always grows from the left.
 */
internal fun Modifier.progressLine(progress: ListenProgress, color: Color, track: Color, height: Dp = 2.dp, inset: Dp = 0.dp,
                                   bottom: Boolean = false) = drawBehind {
    val h = height.toPx()
    val side = inset.toPx()
    val y = if (bottom) size.height - h else 0f
    val width = size.width - side * 2
    val corner = androidx.compose.ui.geometry.CornerRadius(h / 2)
    drawRoundRect(track, Offset(side, y), Size(width, h), corner)
    drawRoundRect(color, Offset(side, y), Size(width * progress.value, h), corner)
}

@Composable
internal fun isRtl() = LocalLayoutDirection.current == LayoutDirection.Rtl

/**
 * A title's own direction, from its first strong letter, for a title that stands alone on its line(s). Pass the bare title,
 * not one wrapped in [dev.ahmed.savlino.locale.NezzelFormat.firstStrong]: the isolate marks around it took a sliver at
 * the line's edges and showed as an indent. With this, an
 * Arabic title in an English row (or the reverse) is laid out in its own direction and aligned to its own start.
 */
fun titleDirection(value: String): TextDirection {
    for (char in value) when (Character.getDirectionality(char)) {
        Character.DIRECTIONALITY_LEFT_TO_RIGHT -> return TextDirection.Ltr
        Character.DIRECTIONALITY_RIGHT_TO_LEFT, Character.DIRECTIONALITY_RIGHT_TO_LEFT_ARABIC -> return TextDirection.Rtl
    }
    return TextDirection.Content
}
