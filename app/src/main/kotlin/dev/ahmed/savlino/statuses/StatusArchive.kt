package dev.ahmed.savlino.statuses

import android.content.Context
import android.net.Uri
import androidx.core.content.FileProvider
import java.io.File
import java.io.InputStream
import java.security.MessageDigest
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/** What the person chose; read fresh on every call so a Settings change applies at once. */
data class ArchiveSettings(val enabled: Boolean, val days: Int, val capBytes: Long)

/** The archive's current size and count, for Settings. */
data class ArchiveUsage(val bytes: Long, val files: Int)

/**
 * Opt-in private copies of statuses, kept in app storage (never Gallery/MediaStore) so a status outlives WhatsApp deleting it.
 *
 * Layout: `root/<package>/<account>/<mtime>-<size>-<hash of file name>.<ext>`. That name is the dedupe key (account + name + size +
 * lastModified); a copy is written to `.tmp` and renamed, and leftovers `.tmp` are swept. A file's own lastModified is its status
 * time (copy time when the status time is unknown), and it drives both age and "oldest first".
 *
 * The tab merges later: `list()` returns [StatusItem]s with `archived = true` (uri = app-private file, source = package + account);
 * call `gone(liveItems)` for the archived items whose live twin has disappeared; `isArchived(item)` tells a live item has a copy.
 * Never logs names, uris or counts; no function throws except cancellation.
 */
class StatusArchive(
    private val root: File,
    private val open: (Uri) -> InputStream?,
    private val settings: () -> ArchiveSettings,
    private val deviceFreeBytes: () -> Long = { runCatching { android.os.StatFs(root.apply { mkdirs() }.absolutePath).availableBytes }.getOrDefault(0L) },
    private val now: () -> Long = System::currentTimeMillis,
) : dev.ahmed.savlino.statuses.ui.KeptStatuses {
    override val on: Boolean get() = runCatching { settings().enabled }.getOrDefault(false)
    private val lock = Any()
    private val copyLock = Mutex()
    /** Bumped by [clear]: a copy that started before it never lands. */
    private var generation = 0
    /** Temp files being written (guarded by [lock]); sweeps and folder pruning leave them and their folders alone. */
    private val activeTemps = hashSetOf<File>()

    /**
     * Copies items not yet archived, newest status first within the cap: room is reserved before each copy (older kept files are evicted
     * only for a newer status; an item that cannot fit is skipped), so disk never passes the cap, temp file included, and an item left out
     * by the cap is not re-copied on the next scan. Skips everything when off, on low device space, or for items past the keep window.
     * Turning off or [clear] during a batch stops it. Returns files added.
     */
    override suspend fun copy(items: List<StatusItem>): Int = copyLock.withLock {
        var added = 0
        try {
            for (item in items.sortedByDescending { it.lastModifiedMillis ?: Long.MAX_VALUE }) {
                currentCoroutineContext().ensureActive()
                val config = settings()
                if (!config.enabled) break
                if (item.archived) continue
                if (item.lastModifiedMillis != null && item.lastModifiedMillis < cutoff(config)) continue
                if (deviceFreeBytes() < MIN_FREE_BYTES) break
                val target = fileFor(item)
                val reserved = synchronized(lock) {
                    if (target.exists()) null else reserve(item, config)?.let { room ->
                        // The folder and the temp are claimed under the lock, so a sweep or prune cannot take them mid-copy.
                        target.parentFile?.mkdirs()
                        activeTemps += tempFor(target)
                        generation to room
                    }
                } ?: continue
                if (copyOne(item, target, reserved.second, reserved.first)) added++
            }
        } catch (cancelled: CancellationException) { throw cancelled }
        catch (_: Exception) { }
        added
    }

    /** Under [lock]: the bytes the item may use, or null when it cannot fit. Older files are deleted only once the item is known to fit. */
    private fun reserve(item: StatusItem, config: ArchiveSettings): Long? {
        val size = item.sizeBytes ?: 0L
        if (size < 0 || size > config.capBytes) return null
        val time = item.lastModifiedMillis ?: now()
        val kept = files().sortedWith(compareBy({ it.lastModified() }, { it.name }))
        var total = kept.sumOf { it.length() }
        var victims = 0
        var freed = 0L
        while (total - freed + size > config.capBytes) {
            val oldest = kept.getOrNull(victims) ?: return null
            if (oldest.lastModified() >= time) return null
            freed += oldest.length(); victims++
        }
        val deleted = kept.take(victims).sumOf { file -> file.length().also { if (!file.delete()) return null } }
        return config.capBytes - (total - deleted)
    }

    /** Deletes files older than the keep window, then the oldest until the cap holds. Runs even when the archive is off (cleanup of what is left). */
    fun trim() {
        try {
            val config = settings()
            synchronized(lock) {
                sweepTemp()
                val cutoff = cutoff(config)
                var files = files().sortedWith(compareBy({ it.lastModified() }, { it.name }))
                files.filter { it.lastModified() < cutoff }.forEach { it.delete() }
                files = files.filter { it.exists() }
                var total = files.sumOf { it.length() }
                for (file in files) {
                    if (total <= config.capBytes) break
                    val size = file.length()
                    if (file.delete()) total -= size
                }
                pruneEmptyDirs()
            }
        } catch (_: Exception) { }
    }

    /** Exact bytes on disk used by the archive. */
    fun usedBytes(): Long = usage().bytes

    fun usage(): ArchiveUsage = runCatching { synchronized(lock) { files().let { ArchiveUsage(it.sumOf(File::length), it.size) } } }
        .getOrDefault(ArchiveUsage(0, 0))

    /** Deletes everything archived. */
    fun clear() {
        runCatching { synchronized(lock) { generation++; root.deleteRecursively() } }
    }

    /** Archived items, newest first. */
    fun list(): List<StatusItem> = runCatching {
        synchronized(lock) {
            files().mapNotNull { file ->
                val account = file.parentFile ?: return@mapNotNull null
                val pkg = account.parentFile?.name ?: return@mapNotNull null
                val index = account.name.toIntOrNull() ?: return@mapNotNull null
                val video = file.extension.lowercase() in VIDEO_EXTENSIONS
                StatusItem(Uri.fromFile(file), StatusSource(pkg, index), video, mimeFor(file.extension.lowercase()),
                    file.length(), file.lastModified(), saved = false, isNew = false, archived = true)
            }.sortedByDescending { it.lastModifiedMillis }
        }
    }.getOrDefault(emptyList())

    /** What the tab appends under the live items: archived items whose live twin is gone (WhatsApp deleted it), newest first. */
    override fun gone(live: List<StatusItem>): List<StatusItem> {
        val twins = runCatching { live.mapTo(hashSetOf()) { fileFor(it).toURI() } }.getOrDefault(hashSetOf())
        return list().filter { File(it.uri.path.orEmpty()).toURI() !in twins }
    }

    /** True when this live item already has an archived copy: the tab drops that archived twin and shows only archived items that are no longer live. */
    override fun isArchived(live: StatusItem): Boolean = runCatching { fileFor(live).exists() }.getOrDefault(false)

    private fun copyOne(item: StatusItem, target: File, room: Long, started: Int): Boolean {
        val temp = tempFor(target)
        try {
            if ((item.sizeBytes ?: 0L) > room) return false
            var written = 0L
            val input = open(item.uri) ?: return false
            input.use { source ->
                temp.outputStream().use { out ->
                    val buffer = ByteArray(64 * 1024)
                    while (true) {
                        val n = source.read(buffer)
                        if (n < 0) break
                        written += n
                        // A provider that lies about the size cannot push the archive past its cap.
                        if (written > room) { temp.delete(); return false }
                        out.write(buffer, 0, n)
                    }
                }
            }
            if (written == 0L || (item.sizeBytes != null && item.sizeBytes != written)) { temp.delete(); return false }
            temp.setLastModified(item.lastModifiedMillis ?: now())
            // Off, cleared, or a lower cap / shorter window meanwhile: judged again with the current settings, so nothing lands that no longer fits.
            return synchronized(lock) {
                val config = settings()
                val fits = files().sumOf(File::length) + written <= config.capBytes &&
                    (item.lastModifiedMillis == null || item.lastModifiedMillis >= cutoff(config))
                if (generation != started || !config.enabled || !fits || !temp.renameTo(target)) { temp.delete(); false } else true
            }
        } catch (cancelled: CancellationException) { temp.delete(); throw cancelled }
        catch (_: Exception) { temp.delete(); return false }
        finally { synchronized(lock) { activeTemps -= temp; pruneEmptyDirs() } }
    }

    private fun cutoff(config: ArchiveSettings) = now() - config.days * DAY_MILLIS

    private fun fileFor(item: StatusItem): File {
        val name = nameOf(item)
        return File(File(File(root, safe(item.source.packageName)), item.source.accountIndex.toString()), name)
    }

    private fun files(): List<File> = root.walkTopDown().filter { it.isFile && !it.name.endsWith(TEMP) }.toList()

    private fun sweepTemp() { root.walkTopDown().filter { it.isFile && it.name.endsWith(TEMP) && it !in activeTemps }.forEach { it.delete() } }

    private fun tempFor(target: File) = File(target.parentFile, target.name + TEMP)

    private fun pruneEmptyDirs() {
        val busy = activeTemps.flatMap { generateSequence(it.parentFile) { dir -> dir.parentFile } }.toSet()
        root.walkBottomUp().filter { it.isDirectory && it != root && it !in busy && it.list().isNullOrEmpty() }.forEach { it.delete() }
    }

    companion object {
        const val DIRECTORY = "status-archive"
        const val MIN_FREE_BYTES = 500L * 1024 * 1024
        const val DAY_MILLIS = 24L * 60 * 60 * 1000
        private const val TEMP = ".tmp"
        private val VIDEO_EXTENSIONS = setOf("mp4", "3gp", "mkv", "webm")

        fun authority(context: Context): String = "${context.packageName}.$DIRECTORY"

        /** Temporary read-only FileProvider URI for a file inside [DIRECTORY]; null for anything outside, missing, temp, or traversal. */
        fun shareUri(context: Context, uri: Uri): Uri? {
            if (uri.scheme != "file") return null
            val path = uri.path ?: return null
            if (path.split('/', '\\').any { it == ".." } || uri.pathSegments.any { it == ".." }) return null
            return try {
                val dir = File(context.filesDir, DIRECTORY).canonicalFile
                val target = File(path).canonicalFile
                val prefix = dir.path.let { if (it.endsWith(File.separator)) it else it + File.separator }
                if (!target.path.startsWith(prefix) || !target.isFile || target.name.endsWith(TEMP)) null
                else FileProvider.getUriForFile(context, authority(context), target)
            } catch (_: Exception) {
                null
            }
        }

        internal fun nameOf(item: StatusItem): String =
            "${item.lastModifiedMillis ?: 0}-${item.sizeBytes ?: 0}-${hash(item.uri)}.${extensionOf(item)}"

        /** Stable identity for an archived status (or the archived twin of a live one); always hashed before storage. */
        internal fun markId(item: StatusItem): String? {
            val fileName = if (item.archived) {
                item.uri.path?.let { File(it).name }?.takeIf { it.isNotEmpty() } ?: return null
            } else {
                nameOf(item)
            }
            return "kept\u0000${safe(item.source.packageName)}\u0000${item.source.accountIndex}\u0000$fileName"
        }

        internal fun safe(name: String) = name.filter { it.isLetterOrDigit() || it == '.' || it == '_' }.takeIf { it.any { c -> c != '.' } } ?: "app"

        private fun hash(uri: Uri): String {
            // The key is the status's file name; the uri's last segment carries it for document and file uris alike.
            val name = uri.lastPathSegment?.substringAfterLast('/')?.substringAfterLast(':') ?: uri.toString()
            return MessageDigest.getInstance("SHA-256").digest(name.toByteArray()).take(8).joinToString("") { "%02x".format(it) }
        }

        private val IMAGE_EXTENSIONS = setOf("jpg", "jpeg", "png", "webp", "gif")

        /** The file name's suffix when it is a known type that agrees with the item's kind; otherwise mp4 / jpg. Never ".tmp" or an odd suffix. */
        internal fun extensionOf(item: StatusItem): String {
            val name = item.uri.lastPathSegment?.substringAfterLast('/').orEmpty()
            val suffix = name.substringAfterLast('.', "").lowercase(java.util.Locale.ROOT)
            val allowed = if (item.isVideo) VIDEO_EXTENSIONS else IMAGE_EXTENSIONS
            return suffix.takeIf { it in allowed } ?: if (item.isVideo) "mp4" else "jpg"
        }

        private fun mimeFor(extension: String) = when (extension) {
            "mp4", "3gp", "mkv", "webm" -> "video/$extension".replace("video/3gp", "video/3gpp").replace("video/mkv", "video/x-matroska")
            "png" -> "image/png"
            "webp" -> "image/webp"
            "gif" -> "image/gif"
            else -> "image/jpeg"
        }
    }
}
