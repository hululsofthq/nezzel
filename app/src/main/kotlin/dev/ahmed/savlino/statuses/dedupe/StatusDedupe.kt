package dev.ahmed.savlino.statuses.dedupe

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.media.MediaMetadataRetriever
import android.net.Uri
import dev.ahmed.savlino.domain.DuplicateGroup
import dev.ahmed.savlino.domain.DuplicateGrouping
import dev.ahmed.savlino.domain.FingerprintKey
import dev.ahmed.savlino.domain.MediaFingerprint
import java.io.File
import java.util.zip.CRC32
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext

/** One status file to dedupe. [id] is the stable identity (the document URI string). */
data class StatusRef(val id: String, val uri: Uri, val isVideo: Boolean, val sizeBytes: Long?, val lastModifiedMillis: Long?)

/** Line-based on-disk cache: `key \t hash \t duration \t head`; "-" hash = undecodable. Never logs names. */
class FingerprintCache(private val file: File) {
    private val map = LinkedHashMap<String, MediaFingerprint?>()
    private var loaded = false

    @Synchronized private fun load() {
        if (loaded) return
        loaded = true
        runCatching {
            if (file.exists()) file.forEachLine { line ->
                val p = line.split('\t')
                if (p.size == 5) {
                    val fp = if (p[1] == "-") null else MediaFingerprint(
                        id = p[0].substringBefore('|'), isVideo = p[4] == "v", sizeBytes = null,
                        hash = p[1].toLongOrNull(), durationMs = p[2].toLongOrNull(), headHash = p[3].toLongOrNull(),
                    )
                    map[p[0]] = fp
                }
            }
        }
    }

    @Synchronized fun get(key: FingerprintKey): Pair<Boolean, MediaFingerprint?> {
        load()
        val k = key.encode()
        return if (map.containsKey(k)) true to map[k] else false to null
    }

    @Synchronized fun put(key: FingerprintKey, fp: MediaFingerprint?) {
        load()
        map[key.encode()] = fp
    }

    /** Drops entries not in [live] (files that vanished or changed) and writes the file. */
    @Synchronized fun retainAndSave(live: Set<String>) {
        load()
        map.keys.retainAll(live)
        // Written aside and renamed over, so a kill mid-write never leaves half a cache.
        runCatching {
            val temp = File(file.parentFile, file.name + ".tmp")
            temp.writeText(map.entries.joinToString("\n") { (k, v) ->
                "$k\t${v?.hash ?: "-"}\t${v?.durationMs ?: ""}\t${v?.headHash ?: ""}\t${if (v?.isVideo == true) "v" else "i"}"
            })
            if (!temp.renameTo(file)) { temp.delete() }
        }
    }
}

/**
 * Groups duplicate statuses (same picture/video forwarded by several contacts). Returns only groups of 2+
 * members; singletons and undecodable files are omitted. Member ids keep the input order (newest first).
 */
class StatusDedupe(private val context: Context, private val cache: FingerprintCache) {

    /** [apart]: fingerprints with different keys never group (each account stacks only its own copies). */
    suspend fun group(items: List<StatusRef>, apart: (String) -> Any? = { null }): List<DuplicateGroup> {
        val fingerprints = coroutineScope {
            val gate = Semaphore(CONCURRENCY)
            items.map { ref -> async(Dispatchers.IO) { gate.withPermit { fingerprint(ref) } } }.map { it.await() }
        }
        withContext(Dispatchers.IO) { cache.retainAndSave(items.map { keyOf(it).encode() }.toSet()) }
        return fingerprints.filterNotNull().groupBy { apart(it.id) }.values.flatMap { DuplicateGrouping.group(it) }
    }

    private fun keyOf(r: StatusRef) = FingerprintKey(r.id, r.sizeBytes, r.lastModifiedMillis)

    private suspend fun fingerprint(ref: StatusRef): MediaFingerprint? {
        val key = keyOf(ref)
        val (hit, cached) = cache.get(key)
        if (hit) return cached?.copy(id = ref.id, sizeBytes = ref.sizeBytes, isVideo = ref.isVideo)
        coroutineScope { ensureActive() }
        val fp = try {
            compute(ref)
        } catch (e: CancellationException) {
            throw e
        } catch (_: Throwable) {
            null
        }
        cache.put(key, fp)
        return fp
    }

    private fun compute(ref: StatusRef): MediaFingerprint? {
        val head = headHash(ref.uri)
        return if (ref.isVideo) videoFingerprint(ref, head) else imageFingerprint(ref, head)
    }

    private fun headHash(uri: Uri): Long? = context.contentResolver.openInputStream(uri)?.use { s ->
        val buf = ByteArray(HEAD_BYTES)
        var n = 0
        while (n < buf.size) { val r = s.read(buf, n, buf.size - n); if (r <= 0) break; n += r }
        CRC32().also { it.update(buf, 0, n) }.value
    }

    private fun imageFingerprint(ref: StatusRef, head: Long?): MediaFingerprint? {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        context.contentResolver.openInputStream(ref.uri)?.use { BitmapFactory.decodeStream(it, null, bounds) }
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
        var sample = 1
        while (bounds.outWidth / (sample * 2) >= TARGET_PX && bounds.outHeight / (sample * 2) >= TARGET_PX) sample *= 2
        val opts = BitmapFactory.Options().apply { inSampleSize = sample }
        val bmp = context.contentResolver.openInputStream(ref.uri)?.use { BitmapFactory.decodeStream(it, null, opts) } ?: return null
        val h = hashOf(bmp)
        return MediaFingerprint(ref.id, false, ref.sizeBytes, h, null, head)
    }

    private fun videoFingerprint(ref: StatusRef, head: Long?): MediaFingerprint? {
        val r = MediaMetadataRetriever()
        try {
            r.setDataSource(context, ref.uri)
            val dur = r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: return null
            val frame = r.getScaledFrameAtTime(1_000_000L, MediaMetadataRetriever.OPTION_CLOSEST_SYNC, TARGET_PX, TARGET_PX)
                ?: return null
            return MediaFingerprint(ref.id, true, ref.sizeBytes, hashOf(frame), dur, head)
        } finally {
            runCatching { r.release() }
        }
    }

    private fun hashOf(src: Bitmap): Long {
        val small = Bitmap.createScaledBitmap(src, 9, 8, true)
        val px = IntArray(72)
        small.getPixels(px, 0, 9, 0, 0, 9, 8)
        val gray = IntArray(72) { i ->
            val c = px[i]
            (((c shr 16) and 0xFF) * 299 + ((c shr 8) and 0xFF) * 587 + (c and 0xFF) * 114) / 1000
        }
        return DuplicateGrouping.dHash(gray)
    }

    private companion object {
        const val CONCURRENCY = 2
        const val TARGET_PX = 64
        const val HEAD_BYTES = 64 * 1024
    }
}
