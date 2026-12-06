package dev.ahmed.savlino.ui

import android.content.Context
import android.graphics.Bitmap
import android.graphics.ImageDecoder
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.os.CancellationSignal
import android.util.Size
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** What a thumbnail is decoded from: a still image, a video frame, or audio cover art. */
enum class ThumbnailKind { IMAGE, VIDEO, AUDIO }

/** Decode size that fits inside [w]×[h] by an integer divisor (never upscaled); the original behaviour for lists and widgets. */
internal fun fitSize(srcW: Int, srcH: Int, w: Int, h: Int): Pair<Int, Int> {
    val scale = maxOf(1, srcW / maxOf(1, w), srcH / maxOf(1, h))
    return maxOf(1, srcW / scale) to maxOf(1, srcH / scale)
}

/**
 * Smallest decode size that still covers [w]×[h] (both sides ≥ the target, aspect kept), so a tile that crops to fill
 * never draws a picture decoded smaller than itself. Never upscales: a source that is already small stays as it is.
 */
internal fun coverSize(srcW: Int, srcH: Int, w: Int, h: Int): Pair<Int, Int> {
    if (srcW <= 0 || srcH <= 0) return maxOf(1, srcW) to maxOf(1, srcH)
    val tw = maxOf(1, w).toLong(); val th = maxOf(1, h).toLong()
    // The tighter side decides the scale; integer math so a side never rounds below the tile.
    val widthLimits = tw * srcH >= th * srcW
    val outW = if (widthLimits) tw else (srcW * th + srcH - 1) / srcH
    val outH = if (widthLimits) (srcH * tw + srcW - 1) / srcW else th
    val (resW, resH) = if (outW >= srcW || outH >= srcH) srcW.toLong() to srcH.toLong() else outW to outH
    // Extreme shapes (long screenshots, panoramas) would decode far past the tile: shrink by the smallest
    // integer divisor that keeps the decode within 4x the tile's area.
    val cap = 4 * tw * th
    if (resW * resH <= cap) return resW.toInt() to resH.toInt()
    var div = 2L
    while ((srcW / div) * (srcH / div) > cap) div++
    return maxOf(1L, srcW / div).toInt() to maxOf(1L, srcH / div).toInt()
}

/** A video's stored size is before rotation; frames come back rotated, so 90 and 270 swap the sides. */
internal fun orientedSize(w: Int, h: Int, rotation: Int): Pair<Int, Int> = if (rotation / 90 % 2 != 0) h to w else w to h

/**
 * Shared by Downloads and Statuses. MediaStore rows (and document providers that support it) get system thumbnails;
 * custom-folder and status documents often don't, so decode one ourselves at about [width]×[height]: fitting inside it,
 * or with [cover] at the smallest size that still covers it (grid tiles that crop). [onDuration] gets a video's duration
 * from the same retriever pass. Call off the main thread. A cancelled [signal] stops the provider's thumbnail and skips our own decode.
 */
fun loadMediaThumbnail(context: Context, uri: Uri, kind: ThumbnailKind, width: Int = 320, height: Int = 180,
                       signal: CancellationSignal? = null, cover: Boolean = false, onDuration: ((Long) -> Unit)? = null): Bitmap? {
    try { return context.contentResolver.loadThumbnail(uri, Size(width, height), signal) } catch (_: Exception) { }
    if (signal?.isCanceled == true) return null
    fun target(srcW: Int, srcH: Int) = if (cover) coverSize(srcW, srcH, width, height) else fitSize(srcW, srcH, width, height)
    fun scaled(source: ImageDecoder.Source) = ImageDecoder.decodeBitmap(source) { decoder, info, _ ->
        val (w, h) = target(info.size.width, info.size.height)
        decoder.setTargetSize(w, h)
    }
    return try {
        if (kind == ThumbnailKind.IMAGE) scaled(ImageDecoder.createSource(context.contentResolver, uri))
        else {
            val retriever = MediaMetadataRetriever()
            try {
                retriever.setDataSource(context, uri)
                if (kind == ThumbnailKind.VIDEO) {
                    fun meta(key: Int) = retriever.extractMetadata(key)?.toIntOrNull() ?: 0
                    retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull()?.takeIf { it > 0 }?.let { onDuration?.invoke(it) }
                    val (sw, sh) = orientedSize(meta(MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH), meta(MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT),
                        meta(MediaMetadataRetriever.METADATA_KEY_VIDEO_ROTATION))
                    val (w, h) = if (cover && sw > 0 && sh > 0) coverSize(sw, sh, width, height) else maxOf(width, height) to maxOf(width, height)
                    retriever.getScaledFrameAtTime(-1, MediaMetadataRetriever.OPTION_CLOSEST_SYNC, w, h)
                } else retriever.embeddedPicture?.let { scaled(ImageDecoder.createSource(java.nio.ByteBuffer.wrap(it))) }
            } finally { retriever.release() }
        }
    } catch (_: Exception) { null } catch (_: OutOfMemoryError) { null }
}

/** Container duration in milliseconds, or null when the file does not say. Call off the main thread. */
fun loadMediaDuration(context: Context, uri: Uri): Long? = try {
    val retriever = MediaMetadataRetriever()
    try {
        retriever.setDataSource(context, uri)
        retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull()?.takeIf { it > 0 }
    } finally { retriever.release() }
} catch (_: Exception) { null }

/** [loadMediaThumbnail] off main; cancelling the caller cancels the provider's work too. */
suspend fun decodeMediaThumbnail(context: Context, uri: Uri, kind: ThumbnailKind, width: Int = 320, height: Int = 180,
                                       cover: Boolean = false, onDuration: ((Long) -> Unit)? = null): Bitmap? =
    withContext(Dispatchers.IO) { withCancellationSignal { loadMediaThumbnail(context, uri, kind, width, height, it, cover, onDuration) } }

/** Runs blocking [work] with a signal that is cancelled as soon as the calling coroutine is. */
internal suspend fun <T> withCancellationSignal(work: (CancellationSignal) -> T): T = coroutineScope {
    val signal = CancellationSignal()
    val watch = launch(start = CoroutineStart.UNDISPATCHED) { try { awaitCancellation() } finally { signal.cancel() } }
    try { work(signal) } finally { watch.cancel() }
}
