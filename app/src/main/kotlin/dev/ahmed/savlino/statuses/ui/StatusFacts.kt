package dev.ahmed.savlino.statuses.ui

import android.content.Context
import android.media.MediaMetadataRetriever
import android.net.Uri
import androidx.compose.runtime.staticCompositionLocalOf
import dev.ahmed.savlino.statuses.StatusItem
import java.io.File
import java.security.MessageDigest
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** What a video file's own header says: its length and whether it carries a sound track. Null stays unknown. */
data class VideoFacts(val durationMillis: Long?, val hasAudio: Boolean?)

/** Under Videos only: one refinement at a time, by what the file is. */
enum class VideoFilter { ANY, SHORT, LONG, SOUND }

enum class StatusSort { NEWEST, LONGEST, BIGGEST }

/** One clean split: under 30 seconds is short, 30 seconds and longer is long. */
const val SHORT_VIDEO_MS = 30_000L

/** True when [item] is a video known to fit [this]; a video whose facts aren't known yet never matches a refinement. */
fun VideoFilter.matches(item: StatusItem, facts: VideoFacts?): Boolean = when (this) {
    VideoFilter.ANY -> true
    VideoFilter.SHORT -> item.isVideo && facts?.durationMillis?.let { it < SHORT_VIDEO_MS } == true
    VideoFilter.LONG -> item.isVideo && facts?.durationMillis?.let { it >= SHORT_VIDEO_MS } == true
    VideoFilter.SOUND -> item.isVideo && facts?.hasAudio == true
}

/**
 * [items] (newest first) in [sort] order. Longest and Biggest put unknown lengths/sizes (and photos, which have no length)
 * last; ties keep the newest first.
 */
fun sortStatuses(items: List<StatusItem>, sort: StatusSort, facts: (StatusItem) -> VideoFacts?): List<StatusItem> = when (sort) {
    StatusSort.NEWEST -> items
    StatusSort.LONGEST -> items.sortedWith(compareByDescending<StatusItem, Long?>(nullsFirst()) { if (it.isVideo) facts(it)?.durationMillis else null })
    StatusSort.BIGGEST -> items.sortedWith(compareByDescending<StatusItem, Long?>(nullsFirst()) { it.sizeBytes })
}

/** Reads [VideoFacts]; captures and tests swap in synthetic ones. */
interface StatusFactsReader {
    /** What is already known without opening any file. */
    suspend fun cached(items: List<StatusItem>): Map<Uri, VideoFacts>
    /** Opens one file; null when it can't be read (stays unknown). */
    suspend fun read(item: StatusItem): VideoFacts?
    /** Writes what [read] learned, keeping only the facts of [live] (every status listed now): the cache never outgrows the folder. */
    suspend fun flush(live: List<StatusItem>) {}
}

val LocalStatusFacts = staticCompositionLocalOf<StatusFactsReader?> { null }

/**
 * MediaMetadataRetriever off the main thread, cached in the app's cache folder by a hash of (uri, size, time): no names
 * or URIs on disk, about 40 bytes per video still listed, nothing for files that are gone. A file with unknown size or time is read every visit rather than cached under a key that can't tell
 * it changed.
 */
class SystemStatusFacts(context: Context) : StatusFactsReader {
    private val context = context.applicationContext
    private val file = File(this.context.cacheDir, "status-facts")
    private var memory: LinkedHashMap<String, VideoFacts>? = null
    private var dirty = false

    @Synchronized private fun known(): LinkedHashMap<String, VideoFacts> = memory ?: LinkedHashMap<String, VideoFacts>().also { map ->
        try {
            if (file.exists()) file.forEachLine { line ->
                val parts = line.split('\t')
                if (parts.size == 3) map[parts[0]] = VideoFacts(parts[1].toLongOrNull(), when (parts[2]) { "1" -> true; "0" -> false; else -> null })
            }
        } catch (_: Exception) { map.clear() }
        memory = map
    }

    override suspend fun cached(items: List<StatusItem>): Map<Uri, VideoFacts> = withContext(Dispatchers.IO) {
        val known = known()
        synchronized(this@SystemStatusFacts) { items.mapNotNull { item -> key(item)?.let(known::get)?.let { item.uri to it } }.toMap() }
    }

    override suspend fun read(item: StatusItem): VideoFacts? = withContext(Dispatchers.IO) {
        val facts = try {
            val retriever = MediaMetadataRetriever()
            try {
                retriever.setDataSource(context, item.uri)
                VideoFacts(retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull()?.takeIf { it > 0 },
                    // The key exists only when the file has a sound track.
                    retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_HAS_AUDIO) == "yes")
            } finally { retriever.release() }
        } catch (_: Exception) { null } ?: return@withContext null
        key(item)?.let { key ->
            val known = known()
            synchronized(this@SystemStatusFacts) {
                known.remove(key)
                known[key] = facts
                while (known.size > CAP) known.remove(known.keys.first())
                dirty = true
            }
        }
        facts
    }

    override suspend fun flush(live: List<StatusItem>) = withContext(Dispatchers.IO) {
        val keys = live.mapNotNullTo(HashSet(), ::key)
        val known = known()
        val rows = synchronized(this@SystemStatusFacts) {
            if (known.keys.retainAll(keys)) dirty = true
            if (!dirty) return@withContext
            dirty = false
            memory.orEmpty().entries.joinToString("\n") { (key, facts) ->
                "$key\t${facts.durationMillis ?: "-"}\t${when (facts.hasAudio) { true -> "1"; false -> "0"; null -> "-" }}"
            }
        }
        try {
            val temp = File(file.parentFile, "${file.name}.tmp")
            temp.writeText(rows)
            if (!temp.renameTo(file)) temp.delete()
        } catch (_: Exception) { }
    }

    private fun key(item: StatusItem): String? {
        val size = item.sizeBytes ?: return null
        val time = item.lastModifiedMillis ?: return null
        return MessageDigest.getInstance("SHA-256").digest("facts\u0000${item.uri}\u0000$size\u0000$time".toByteArray())
            .take(16).joinToString("") { "%02x".format(it) }
    }

    private companion object { const val CAP = 2000 }
}
