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

/** What a playlist message says; the app turns it into words. */
internal sealed interface PlaylistMessage {
    data class SavedTo(val name: String) : PlaylistMessage
    data class SavedToMany(val count: Int) : PlaylistMessage
    data class RemovedFrom(val name: String) : PlaylistMessage
    data class RemovedFromMany(val count: Int) : PlaylistMessage
    /** The playlist already holds the most files it can. */
    data object Full : PlaylistMessage
    data object Failed : PlaylistMessage
}

/** The Save to playlist sheet for one file: the playlists it was in when the sheet opened, and the ticks now. */
@Stable
internal class PlaylistPick(val item: SavedMedia, val before: Set<String>) {
    var chosen by mutableStateOf(before); private set
    fun toggle(id: String) { chosen = if (id in chosen) chosen - id else chosen + id }
    internal fun tick(id: String) { chosen = chosen + id }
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

    /** Opens the sheet with a tick on every playlist the file is in. */
    fun pick(item: SavedMedia) = scope.launch {
        val before = store.membership(item)
        picking = PlaylistPick(item, before)
    }

    fun dismiss() { picking = null }

    /** New playlist from the sheet: made at once, at the top, with a tick (saved on Done like the others). */
    fun create(pick: PlaylistPick, name: String) = scope.launch {
        val id = guarded { store.create(name) } ?: return@launch
        pick.tick(id)
    }

    /** Done: the file goes into every ticked playlist and out of every unticked one, then one message with Change. */
    fun done(pick: PlaylistPick) = scope.launch {
        if (picking === pick) picking = null
        val added = pick.chosen - pick.before
        val removed = pick.before - pick.chosen
        if (added.isEmpty() && removed.isEmpty()) return@launch
        val byId = store.observeAll().first().associateBy { it.id }
        var full: Playlist? = null
        var failed = false
        val savedTo = added.mapNotNull { id ->
            val playlist = byId[id] ?: return@mapNotNull null
            try { store.add(id, listOf(pick.item)); playlist }
            catch (_: IllegalArgumentException) { full = playlist; null }
            catch (_: IOException) { failed = true; null }
        }
        val removedFrom = removed.mapNotNull { id ->
            val playlist = byId[id] ?: return@mapNotNull null
            val entry = playlist.entries.firstOrNull { it.uri == pick.item.uri } ?: return@mapNotNull null
            try { playlist.takeIf { store.remove(id, entry.id) } } catch (_: IOException) { failed = true; null }
        }
        val change: suspend () -> Unit = { pick(pick.item).join() }
        val message = when {
            full != null -> PlaylistMessage.Full
            failed -> PlaylistMessage.Failed
            savedTo.size == 1 -> PlaylistMessage.SavedTo(savedTo.single().name)
            savedTo.size > 1 -> PlaylistMessage.SavedToMany(savedTo.size)
            removedFrom.size == 1 -> PlaylistMessage.RemovedFrom(removedFrom.single().name)
            removedFrom.size > 1 -> PlaylistMessage.RemovedFromMany(removedFrom.size)
            else -> return@launch
        }
        say(message, if (message == PlaylistMessage.Full || message == PlaylistMessage.Failed) null else changeLabel(), change)
    }

    /** Save as playlist from the queue: a new playlist with [items] in the queue's order. */
    fun saveQueue(name: String, items: List<SavedMedia>) = scope.launch {
        val id = guarded { store.create(name) } ?: return@launch
        try { store.add(id, items); say(PlaylistMessage.SavedTo(name.trim()), null, null) }
        catch (_: IllegalArgumentException) { say(PlaylistMessage.Full, null, null) }
        catch (_: IOException) { say(PlaylistMessage.Failed, null, null) }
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

    /** A reorder drop or a TalkBack step: [id] goes before [before] (null = the end) in [order], the list as shown. */
    fun move(playlistId: String, order: List<QueueEntryId>, id: QueueEntryId, before: QueueEntryId?) = scope.launch {
        val (from, to) = playlistMove(order, id, before) ?: return@launch
        guarded { store.move(playlistId, from, to) }
    }

    /** Play all, Shuffle, or a tap on a file ([start]); a tap opens the player like a tap in Downloads. */
    fun play(playlistId: String, shuffle: Boolean, start: Int = 0, open: Boolean = false) = scope.launch {
        val items = guarded { store.playAllSources(playlistId) }.orEmpty()
        if (items.isNotEmpty()) listen.playAll(items, shuffle, start.coerceIn(0, items.lastIndex), open)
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
