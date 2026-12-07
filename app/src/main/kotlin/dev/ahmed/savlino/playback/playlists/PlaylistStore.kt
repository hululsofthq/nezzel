package dev.ahmed.savlino.playback.playlists

import android.net.Uri
import dev.ahmed.savlino.downloads.SavedMedia
import dev.ahmed.savlino.downloads.SavedMediaKind
import dev.ahmed.savlino.playback.QUEUE_LIMIT
import dev.ahmed.savlino.playback.QueueEntry
import dev.ahmed.savlino.playback.QueueEntryId
import dev.ahmed.savlino.playback.validQueueUri
import java.io.File
import java.io.FileNotFoundException
import java.io.FileOutputStream
import java.io.IOException
import java.util.UUID
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject

/** One store per application. The saved library resolves URIs at read time, including after a system delete. */
internal class PlaylistStore(
    private val file: File,
    private val observeLibrary: () -> Flow<List<SavedMedia>>,
    private val readLibrary: () -> List<SavedMedia>,
    private val now: () -> Long = System::currentTimeMillis,
) {
    private val mutex = Mutex()
    private val snapshots = MutableStateFlow<List<Playlist>?>(null)

    fun observeAll(): Flow<List<Playlist>> = flow {
        mutex.withLock { load() }
        emitAll(combine(snapshots.filterNotNull(), observeLibrary()) { playlists, library ->
            val sources = library.playableByUri()
            playlists.map { playlist -> playlist.copy(entries = playlist.entries.filter { it.uri in sources }) }
        })
    }.distinctUntilChanged().flowOn(Dispatchers.IO)

    suspend fun create(name: String): String {
        require(validPlaylistName(name))
        return transact { playlists ->
            val createdAt = now()
            val playlist = Playlist(newId(), name.trim(), createdAt, updatedAt(playlists, createdAt))
            (listOf(playlist) + playlists) to playlist.id
        }
    }

    suspend fun rename(playlistId: String, name: String): Boolean {
        require(validPlaylistName(name))
        return editPlaylist(playlistId, false) { playlist ->
            val renamed = playlist.copy(name = name.trim())
            renamed to (renamed != playlist)
        }
    }

    suspend fun delete(playlistId: String): Boolean = transact { playlists ->
        val remaining = playlists.filterNot { it.id == playlistId }
        remaining to (remaining.size != playlists.size)
    }

    /** Adds playable saved files in input order. A write that would exceed the queue limit fails in full. */
    suspend fun add(playlistId: String, items: List<SavedMedia>): Int = editPlaylist(playlistId, 0) { playlist ->
        val seen = playlist.entries.mapTo(mutableSetOf()) { it.uri }
        val additions = items.filter { it.isPlayable() && seen.add(it.uri) }.map { QueueEntry(newId(), it.uri) }
        require(playlist.entries.size + additions.size <= QUEUE_LIMIT)
        playlist.copy(entries = playlist.entries + additions) to additions.size
    }

    suspend fun remove(playlistId: String, entryId: QueueEntryId): Boolean = editPlaylist(playlistId, false) { playlist ->
        val remaining = playlist.entries.filterNot { it.id == entryId }
        playlist.copy(entries = remaining) to (remaining.size != playlist.entries.size)
    }

    /** Both indices refer to the visible entries. The destination is the final index after moving. */
    suspend fun move(playlistId: String, from: Int, to: Int): Boolean = editPlaylist(playlistId, false) { playlist ->
        val visible = visibleIndices(playlist)
        if (from == to || from !in visible.indices || to !in visible.indices) return@editPlaylist playlist to false
        val reordered = playlist.entries.toMutableList()
        val entry = reordered.removeAt(visible[from])
        reordered.add(visible[to], entry)
        playlist.copy(entries = reordered) to true
    }

    /** Restores the original entry ID. If the list shrank since removal, insert at its end. */
    suspend fun restore(playlistId: String, entry: QueueEntry, index: Int): Boolean = editPlaylist(playlistId, false) { playlist ->
        if (index < 0 || playlist.entries.size >= QUEUE_LIMIT ||
            playlist.entries.any { it.id == entry.id || it.uri == entry.uri }
        ) return@editPlaylist playlist to false
        val sources = readLibrary().playableByUri()
        if (entry.id.length !in 1..36 || entry.uri !in sources) return@editPlaylist playlist to false
        val entries = playlist.entries.toMutableList()
        val insertionPoint = visibleIndices(playlist, sources).getOrElse(index) { entries.size }
        entries.add(insertionPoint, entry)
        playlist.copy(entries = entries) to true
    }

    suspend fun membership(file: SavedMedia): Set<String> = withContext(Dispatchers.IO) {
        val playlists = mutex.withLock { load() }.filter { playlist -> playlist.entries.any { it.uri == file.uri } }
        if (playlists.isEmpty() || file.uri !in readLibrary().playableByUri()) emptySet()
        else playlists.mapTo(mutableSetOf()) { it.id }
    }

    /** Pass the returned list directly to PlaybackQueue.playAll. */
    suspend fun playAllSources(playlistId: String): List<SavedMedia> = withContext(Dispatchers.IO) {
        val playlist = mutex.withLock { load().firstOrNull { it.id == playlistId } }
        if (playlist == null || playlist.entries.isEmpty()) return@withContext emptyList()
        val sources = readLibrary().playableByUri()
        playlist.entries.mapNotNull { sources[it.uri] }
    }

    private fun visibleIndices(playlist: Playlist, sources: Map<Uri, SavedMedia> = readLibrary().playableByUri()): List<Int> =
        playlist.entries.indices.filter { playlist.entries[it].uri in sources }

    private suspend fun <T> editPlaylist(playlistId: String, missing: T, edit: (Playlist) -> Pair<Playlist, T>): T =
        transact { playlists ->
            val playlist = playlists.firstOrNull { it.id == playlistId } ?: return@transact playlists to missing
            val (edited, result) = edit(playlist)
            if (edited == playlist) return@transact playlists to result
            val updated = edited.copy(updatedAt = updatedAt(playlists, now()))
            (listOf(updated) + playlists.filterNot { it.id == playlistId }) to result
        }

    private suspend fun <T> transact(edit: (List<Playlist>) -> Pair<List<Playlist>, T>): T = withContext(Dispatchers.IO) {
        mutex.withLock {
            val current = load()
            val (next, result) = edit(current)
            if (next != current) {
                write(next)
                snapshots.value = next
            }
            result
        }
    }

    // Keep last-edited order across same-millisecond updates or a backward wall-clock correction.
    private fun updatedAt(playlists: List<Playlist>, time: Long): Long = maxOf(time, playlists.firstOrNull()?.updatedAt ?: time)

    private fun load(): List<Playlist> = snapshots.value ?: read().also { snapshots.value = it }

    private fun read(): List<Playlist> {
        val text = try {
            file.inputStream().use { input ->
                if (input.channel.size() > MAX_BYTES) return emptyList()
                input.readBytes().toString(Charsets.UTF_8)
            }
        } catch (failure: FileNotFoundException) {
            if (!file.exists()) return emptyList()
            throw failure
        }
        return try {
            val root = JSONObject(text)
            require(root.getInt("version") == 1)
            val rows = root.getJSONArray("playlists")
            val ids = mutableSetOf<String>()
            List(rows.length()) { index ->
                val row = rows.getJSONObject(index)
                val id = row.getString("id")
                val name = row.getString("name")
                val createdAt = row.getLong("createdAt")
                val updatedAt = row.getLong("updatedAt")
                require(id.length in 1..36 && ids.add(id) && name == name.trim() && validPlaylistName(name) && updatedAt >= createdAt)
                val entries = row.getJSONArray("entries")
                require(entries.length() <= QUEUE_LIMIT)
                val entryIds = mutableSetOf<QueueEntryId>()
                val uris = mutableSetOf<Uri>()
                Playlist(id, name, createdAt, updatedAt, List(entries.length()) { position ->
                    val entry = entries.getJSONObject(position)
                    val entryId = entry.getString("id")
                    val uri = Uri.parse(entry.getString("uri"))
                    require(entryId.length in 1..36 && entryIds.add(entryId) && validQueueUri(uri) && uris.add(uri))
                    QueueEntry(entryId, uri)
                })
            }.sortedByDescending { it.updatedAt }
        } catch (_: JSONException) {
            emptyList()
        } catch (_: IllegalArgumentException) {
            emptyList()
        }
    }

    private fun write(playlists: List<Playlist>) {
        val rows = JSONArray()
        for (playlist in playlists) {
            val entries = JSONArray()
            for (entry in playlist.entries) entries.put(JSONObject().put("id", entry.id).put("uri", entry.uri.toString()))
            rows.put(JSONObject().put("id", playlist.id).put("name", playlist.name)
                .put("createdAt", playlist.createdAt).put("updatedAt", playlist.updatedAt).put("entries", entries))
        }
        val bytes = JSONObject().put("version", 1).put("playlists", rows).toString().toByteArray(Charsets.UTF_8)
        if (bytes.size > MAX_BYTES) throw IOException("Playlist storage limit exceeded")
        val temp = File(file.parentFile, "${file.name}.tmp")
        try {
            FileOutputStream(temp).use { output ->
                output.write(bytes)
                output.fd.sync()
            }
            if (!temp.renameTo(file)) throw IOException("Could not replace playlist storage")
        } finally {
            temp.delete()
        }
    }

    private fun List<SavedMedia>.playableByUri(): Map<Uri, SavedMedia> = filter { it.isPlayable() }.associateBy { it.uri }

    private fun SavedMedia.isPlayable(): Boolean = validQueueUri(uri) && (kind == SavedMediaKind.AUDIO || kind == SavedMediaKind.VIDEO)

    private companion object {
        const val MAX_BYTES = 16 * 1024 * 1024
        fun newId(): String = UUID.randomUUID().toString()
    }
}
