package dev.ahmed.savlino.listen

import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import dev.ahmed.savlino.downloads.SavedMedia
import dev.ahmed.savlino.playback.QueueEntry
import dev.ahmed.savlino.playback.QueueEntryId
import dev.ahmed.savlino.playback.playlists.Playlist
import dev.ahmed.savlino.playback.playlists.PlaylistStore
import java.io.IOException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock


/** What a playlist message says; the app turns it into words. */
internal sealed interface PlaylistMessage {
    data class SavedTo(val name: String) : PlaylistMessage
    data class SavedToMany(val count: Int) : PlaylistMessage
    data class RemovedFrom(val name: String) : PlaylistMessage
    data class RemovedFromMany(val count: Int) : PlaylistMessage
    /** Saved to [saved] (names), but [full] already holds the most files it can. */
    data class SavedButFull(val saved: List<String>, val full: String) : PlaylistMessage
    /** The playlist already holds the most files it can. */
    data object Full : PlaylistMessage
    data object Failed : PlaylistMessage
}

/**
 * The Save to playlist sheet for one file: the playlists it was in when the sheet opened, the ticks now, and the new
 * playlists named here ([fresh], all ticked). Nothing is written before Done.
 */
@Stable
internal class PlaylistPick(val item: SavedMedia, val before: Set<String>) {
    var chosen by mutableStateOf(before); private set
    var fresh by mutableStateOf(emptyList<String>()); private set
    fun toggle(id: String) { chosen = if (id in chosen) chosen - id else chosen + id }
    /** A new playlist, ticked; made on Done. */
    fun name(name: String) { fresh = listOf(name.trim()) + fresh }
    /** Unticking a new playlist drops it: it was never made. */
    fun drop(name: String) { fresh = fresh - name }
}

/**
 * The screens' side of the playlists: the Save to playlist sheet, Save queue as playlist and the playlist pages' edits,
 * each with its message on the queue's snackbar. The store stays the only owner of the lists.
 */
@Stable
internal class PlaylistsState(
    private val store: PlaylistStore,
    private val listen: ListenState,
    private val scope: CoroutineScope,
    /** Words for a message; null keeps it silent. */
    private val words: (PlaylistMessage) -> String? = { null },
    private val changeLabel: () -> String? = { null },
    private val undoLabel: () -> String? = { null },
) {
    /** Every playlist, last edited first; null until the file is read. */
    val all: StateFlow<List<Playlist>?> = store.observeAll().stateIn(scope, SharingStarted.WhileSubscribed(5_000), null)

    /** The Save to playlist sheet's file, while it is open. */
    var picking by mutableStateOf<PlaylistPick?>(null); private set

    /** Reorders run one at a time, each against the order the one before it saved. */
    private val moves = Mutex()

    /** Opens the sheet with a tick on every playlist the file is in. */
    fun pick(item: SavedMedia) = scope.launch {
        val before = store.membership(item)
        picking = PlaylistPick(item, before)
    }

    /** Closing the sheet any way but Done writes nothing (new playlists named there are never made). */
    fun dismiss() { picking = null }

    /**
     * Done: new playlists are made, the file goes into every ticked playlist and out of every unticked one, then one
     * message with Change. A new playlist the file could not go into is taken back out.
     */
    fun done(pick: PlaylistPick) = scope.launch {
        if (picking === pick) picking = null
        var failed = false
        val created = mutableListOf<Playlist>()
        for (name in pick.fresh.reversed()) {
            try { created += Playlist(store.create(name), name, 0, 0) } catch (_: IOException) { failed = true } catch (_: IllegalArgumentException) {}
        }
        val byId = store.observeAll().first().associateBy { it.id }
        val added = (pick.chosen - pick.before).mapNotNull { byId[it] } + created
        val removed = (pick.before - pick.chosen).mapNotNull { byId[it] }
        if (added.isEmpty() && removed.isEmpty() && !failed) return@launch
        val full = mutableListOf<Playlist>()
        val savedTo = added.filter { playlist ->
            try { store.add(playlist.id, listOf(pick.item)); true }
            catch (_: IllegalArgumentException) { full += playlist; false }
            catch (_: IOException) { failed = true; false }
        }
        // A playlist made here that ended up without the file was only ever meant for it: no empty leftovers.
        for (playlist in created) if (playlist !in savedTo) runCatching { store.delete(playlist.id) }
        val removedFrom = removed.filter { playlist ->
            val entry = playlist.entries.firstOrNull { it.uri == pick.item.uri } ?: return@filter false
            try { store.remove(playlist.id, entry.id) } catch (_: IOException) { failed = true; false }
        }
        val message = when {
            full.isNotEmpty() && savedTo.isNotEmpty() -> PlaylistMessage.SavedButFull(savedTo.map { it.name }, full.first().name)
            full.isNotEmpty() -> PlaylistMessage.Full
            failed -> PlaylistMessage.Failed
            savedTo.size == 1 -> PlaylistMessage.SavedTo(savedTo.single().name)
            savedTo.size > 1 -> PlaylistMessage.SavedToMany(savedTo.size)
            removedFrom.size == 1 -> PlaylistMessage.RemovedFrom(removedFrom.single().name)
            removedFrom.size > 1 -> PlaylistMessage.RemovedFromMany(removedFrom.size)
            else -> return@launch
        }
        // Change reopens the sheet as it is now, so a full or failed save can be picked again.
        say(message, changeLabel()) { pick(pick.item).join() }
    }

    /** Save as playlist from the queue: a new playlist with [items] in the queue's order. */
    fun saveQueue(name: String, items: List<SavedMedia>) = scope.launch {
        val id = guarded { store.create(name) } ?: return@launch
        try { store.add(id, items); say(PlaylistMessage.SavedTo(name.trim()), null, null) }
        catch (_: IllegalArgumentException) { runCatching { store.delete(id) }; say(PlaylistMessage.Full, null, null) }
        catch (_: IOException) { runCatching { store.delete(id) }; say(PlaylistMessage.Failed, null, null) }
    }

    /** New playlist from the playlists page: empty, at the top. */
    fun createEmpty(name: String) = scope.launch { guarded { store.create(name) } }

    fun rename(id: String, name: String) = scope.launch { guarded { store.rename(id, name) } }

    fun delete(id: String) = scope.launch { guarded { store.delete(id) } }

    /** Swipe or menu on a playlist page: out of the playlist (the file stays), with Undo back into its slot. */
    fun remove(playlist: Playlist, entry: QueueEntry) = scope.launch {
        val index = playlist.entries.indexOfFirst { it.id == entry.id }.takeIf { it >= 0 } ?: return@launch
        if (guarded { store.remove(playlist.id, entry.id) } != true) return@launch
        say(PlaylistMessage.RemovedFrom(playlist.name), undoLabel()) { guarded { store.restore(playlist.id, entry, index) } }
    }

    /**
     * A reorder drop or a TalkBack step: [id] goes before [before] (null = the end). The indices are taken from the saved
     * order at the moment the move runs, after any move still being saved, so two quick drags never mix up. [done] says
     * whether it moved; on false the screen goes back to the saved order.
     */
    fun move(playlistId: String, id: QueueEntryId, before: QueueEntryId?, done: (Boolean) -> Unit = {}) = scope.launch {
        val moved = moves.withLock {
            val order = store.observeAll().first().firstOrNull { it.id == playlistId }?.entries?.map { it.id }
            val (from, to) = order?.let { playlistMove(it, id, before) } ?: return@withLock false
            guarded { store.move(playlistId, from, to) } == true
        }
        done(moved)
    }

    /** Play all or Shuffle from the start, or a tap on a file ([from], by id): a tap opens the player like a tap in Downloads. */
    fun play(playlistId: String, shuffle: Boolean, from: QueueEntryId? = null, open: Boolean = false) = scope.launch {
        val playlist = store.observeAll().first().firstOrNull { it.id == playlistId } ?: return@launch
        val items = guarded { store.playAllSources(playlistId) }.orEmpty()
        if (items.isEmpty()) return@launch
        // Both lists hold only the files still saved, in the same order: the tapped id's slot is its file's.
        val uri = playlist.entries.firstOrNull { it.id == from }?.uri
        val start = items.indexOfFirst { it.uri == uri }.coerceAtLeast(0)
        listen.playAll(items, shuffle, start, open)
    }

    private suspend fun <T> guarded(edit: suspend () -> T): T? = try { edit() } catch (_: IOException) {
        say(PlaylistMessage.Failed, null, null); null
    } catch (_: IllegalArgumentException) { null }

    private fun say(message: PlaylistMessage, action: String?, onAction: (suspend () -> Unit)?) {
        listen.say(words(message) ?: return, action, onAction.takeIf { action != null })
    }
}

/**
 * The store's move() takes the start and final index in the list as shown; the reorder code gives the id to land before.
 * Null when nothing moves.
 */
internal fun playlistMove(order: List<String>, id: String, before: String?): Pair<Int, Int>? {
    val from = order.indexOf(id)
    if (from < 0) return null
    val rest = order - id
    val to = if (before == null) rest.size else rest.indexOf(before).takeIf { it >= 0 } ?: return null
    return (from to to).takeIf { from != to }
}

internal val LocalPlaylists = staticCompositionLocalOf<PlaylistsState?> { null }
