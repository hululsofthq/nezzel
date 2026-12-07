package dev.ahmed.savlino.playback

import android.net.Uri
import java.io.File
import java.io.FileOutputStream
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject

internal const val QUEUE_LIMIT = 500
internal const val QUEUE_URI_LIMIT = 4_096
internal fun validQueueUri(uri: Uri): Boolean =
    uri.scheme == "content" && !uri.authority.isNullOrBlank() && uri.toString().length <= QUEUE_URI_LIMIT

internal data class QueueSnapshot(
    val entries: List<QueueEntry> = emptyList(),
    val currentId: QueueEntryId? = null,
    val positionMs: Long = 0,
    val playingNext: Set<QueueEntryId> = emptySet(),
)

/** Single application instance. Revisions also fence a delayed checkpoint after Clear. */
internal open class PlaybackQueueStore(private val file: File) {
    private val io = Dispatchers.IO.limitedParallelism(1)
    private var lastRevision = 0L

    suspend fun read(): QueueSnapshot = withContext(io) {
        try {
            file.inputStream().use { stream ->
                if (stream.channel.size() > MAX_BYTES) return@withContext QueueSnapshot()
                val bytes = stream.readBytes()
                val json = JSONObject(bytes.toString(Charsets.UTF_8))
                val rows = json.getJSONArray("entries")
                if (json.getInt("version") != 1 || rows.length() > QUEUE_LIMIT) return@withContext QueueSnapshot()
                val ids = mutableSetOf<QueueEntryId>()
                val next = mutableSetOf<QueueEntryId>()
                val entries = List(rows.length()) { i ->
                    val row = rows.getJSONObject(i)
                    val id = row.getString("id")
                    val uri = Uri.parse(row.getString("uri"))
                    require(id.length in 1..36 && ids.add(id) && validQueueUri(uri))
                    if (row.optBoolean("next")) next += id
                    QueueEntry(id, uri)
                }
                val current = json.optString("current").takeIf(ids::contains)
                QueueSnapshot(entries, current, if (current == null) 0 else json.optLong("position").coerceAtLeast(0), next)
            }
        } catch (_: Exception) {
            QueueSnapshot()
        }
    }

    open suspend fun write(revision: Long, snapshot: QueueSnapshot): Boolean = withContext(io) {
        if (revision <= lastRevision) return@withContext true
        lastRevision = revision
        val temp = File(file.parentFile, file.name + ".tmp")
        try {
            val rows = JSONArray()
            snapshot.entries.forEach { row ->
                rows.put(JSONObject().put("id", row.id).put("uri", row.uri.toString())
                    .apply { if (row.id in snapshot.playingNext) put("next", true) })
            }
            val json = JSONObject().put("version", 1).put("entries", rows)
                .put("current", snapshot.currentId).put("position", snapshot.positionMs)
            val bytes = json.toString().toByteArray(Charsets.UTF_8)
            require(bytes.size <= MAX_BYTES)
            FileOutputStream(temp).use { stream ->
                stream.write(bytes)
                stream.fd.sync()
            }
            temp.renameTo(file)
        } catch (_: Exception) {
            false
        } finally {
            runCatching { temp.delete() }
        }
    }

    private companion object {
        const val MAX_BYTES = 16 * 1024 * 1024
    }
}
