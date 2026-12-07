package dev.ahmed.savlino.viewer

import android.content.ClipData
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.net.Uri
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import dev.ahmed.savlino.ui.ThumbnailKind
import dev.ahmed.savlino.ui.loadMediaThumbnail
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** One page of the viewer: Downloads and Statuses map their own rows into this. */
data class ViewerItem(val uri: Uri, val isVideo: Boolean, val mimeType: String, val durationMillis: Long? = null,
    val isAudio: Boolean = false,
    /** When the file was made or posted (epoch millis); shown beside the position under the top bar, hidden when null. */
    val timeMillis: Long? = null,
    /** False for files only this app can read (kept statuses): no Share or Open with, which other apps couldn't open. */
    val shareable: Boolean = true,
    val resumePolicy: dev.ahmed.savlino.playback.ResumePolicy = dev.ahmed.savlino.playback.ResumePolicy.SESSION_ONLY)

/** "12 / 300 · 3:42 PM": the position line under the viewer's top bar. Numbers isolated, Latin digits; no time part without [timeMillis]. */
internal fun positionLine(page: Int, total: Int, timeMillis: Long?, language: String): String {
    val place = dev.ahmed.savlino.locale.NezzelFormat.isolate(
        "${dev.ahmed.savlino.locale.NezzelFormat.count(page + 1, language)} / ${dev.ahmed.savlino.locale.NezzelFormat.count(total, language)}")
    if (timeMillis == null) return place
    // Never LTR-isolated: in an Arabic line the time runs with the line, so "3:42 م" reads in its own order like the section
    // headers (an isolate rendered it backwards); other languages take their first letter's direction.
    val time = viewerTime(timeMillis, language)
    return "$place · ${if (language == "ar") time else dev.ahmed.savlino.locale.NezzelFormat.firstStrong(time)}"
}

private val viewerTimes = java.util.concurrent.ConcurrentHashMap<String, android.icu.text.DateFormat>()
internal fun viewerTime(millis: Long, language: String): String =
    viewerTimes.getOrPut("$language/${android.icu.util.TimeZone.getDefault().id}") {
        android.icu.text.DateFormat.getInstanceForSkeleton("jmm",
            android.icu.util.ULocale.forLanguageTag(dev.ahmed.savlino.locale.NezzelFormat.numericTag(language)))
    }.let { f -> synchronized(f) { f.format(java.util.Date(millis)) } }

/** A light confirm tick for a completed action in the viewer's bar (Statuses: Save): call the result from the click. */
@androidx.compose.runtime.Composable
fun rememberViewerConfirm(): () -> Unit {
    val haptics = androidx.compose.ui.platform.LocalHapticFeedback.current
    return androidx.compose.runtime.remember(haptics) { { haptics.performHapticFeedback(androidx.compose.ui.hapticfeedback.HapticFeedbackType.Confirm) } }
}

/** The tapped item's page; an item that is gone opens the first one. */
fun viewerStart(items: List<ViewerItem>, uri: Uri): Int = items.indexOfFirst { it.uri == uri }.coerceAtLeast(0)

/** The viewer's start page for [uri]: fixed the first time [items] lists it, unchanged by later reloads of the list. */
@androidx.compose.runtime.Composable
fun rememberViewerStart(items: List<ViewerItem>, uri: Uri): Int {
    val fixed = androidx.compose.runtime.remember(uri) { intArrayOf(-1) }
    if (fixed[0] < 0) items.indexOfFirst { it.uri == uri }.takeIf { it >= 0 }?.let { fixed[0] = it }
    return fixed[0].coerceAtLeast(0)
}

/** Pictures for the grid and the viewer; captures and tests swap in synthetic ones. */
fun interface MediaPictures {
    suspend fun load(uri: Uri, kind: ThumbnailKind, size: Int): Bitmap?
}

val LocalMediaPictures = staticCompositionLocalOf<MediaPictures?> { null }

/** Inside the viewer's top-bar actions: moves the pager to the page of a uri (Statuses: Next unsaved). Outside, does nothing. */
val LocalViewerGo = staticCompositionLocalOf<(Uri) -> Unit> { {} }

fun systemPictures(context: Context) = MediaPictures { uri, kind, size ->
    withContext(Dispatchers.IO) { loadMediaThumbnail(context.applicationContext, uri, kind, size, size) }
}

/** Share and Open with for a file the app can read; the chooser gets a read grant for just that file. */
object ViewerIntents {
    fun share(item: ViewerItem): Intent = Intent.createChooser(Intent(Intent.ACTION_SEND).setType(item.mimeType)
        .putExtra(Intent.EXTRA_STREAM, item.uri).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        .apply { clipData = ClipData.newRawUri("", item.uri) }, null)
    fun openWith(item: ViewerItem): Intent = Intent.createChooser(Intent(Intent.ACTION_VIEW).setDataAndType(item.uri, item.mimeType)
        .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION).apply { clipData = ClipData.newRawUri("", item.uri) }, null)
}

/**
 * Pinch and double-tap zoom of one image. Scale is 1–[MAX]; the offset is clamped so the image never leaves its edges.
 * The pager swipes only while [zoomed] is false, so a pan inside a zoomed image never turns the page.
 */
class ZoomState {
    var scale by mutableFloatStateOf(1f); private set
    var offset by mutableStateOf(Offset.Zero); private set
    val zoomed get() = scale > 1.01f

    /** Zoom by [change] around [centroid] (container coordinates), then move by [pan]. */
    fun transform(change: Float, pan: Offset, centroid: Offset, size: Size) {
        val next = (scale * change).coerceIn(1f, MAX)
        val center = Offset(size.width / 2, size.height / 2)
        // Keep the point under the fingers where it is: t' = q − c − (s'/s)(q − c − t).
        val moved = centroid - center - (centroid - center - offset) * (next / scale) + pan
        scale = next
        offset = clamp(moved, size)
    }

    fun toggle(at: Offset, size: Size) {
        if (zoomed) reset() else transform(DOUBLE_TAP / scale, Offset.Zero, at, size)
    }

    fun reset() { scale = 1f; offset = Offset.Zero }

    private fun clamp(value: Offset, size: Size): Offset {
        val x = (scale - 1) * size.width / 2
        val y = (scale - 1) * size.height / 2
        return Offset(value.x.coerceIn(-x, x), value.y.coerceIn(-y, y))
    }

    companion object { const val MAX = 4f; const val DOUBLE_TAP = 2.5f }
}
