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
internal fun EntryCover(uri: Uri, size: Dp, corner: Dp, modifier: Modifier = Modifier) {
    val library = LocalListenLibrary.current
    val kind = remember(uri, library) { if (library.find(uri)?.kind == SavedMediaKind.VIDEO) ThumbnailKind.VIDEO else ThumbnailKind.AUDIO }
    val px = with(LocalDensity.current) { size.roundToPx() }
    val cover = rememberMediaThumbnail(uri, kind, px * 2)
    Surface(modifier.size(size), shape = RoundedCornerShape(corner), color = MaterialTheme.colorScheme.tertiaryContainer,
        contentColor = MaterialTheme.colorScheme.onTertiaryContainer) {
        cover?.let { Image(it.asImageBitmap(), null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop) }
            ?: Box(contentAlignment = Alignment.Center) { Icon(painterResource(R.drawable.ic_music), null, Modifier.size(size * .45f)) }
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
 * A thin progress line on the top edge. Players keep the line left to right in either language (the timeline is not
 * mirrored), so it always grows from the left.
 */
internal fun Modifier.progressLine(progress: ListenProgress, color: Color, track: Color, height: Dp = 2.dp) = drawBehind {
    val h = height.toPx()
    drawRect(track, Offset.Zero, Size(size.width, h))
    drawRect(color, Offset.Zero, Size(size.width * progress.value, h))
}

@Composable
internal fun isRtl() = LocalLayoutDirection.current == LayoutDirection.Rtl
