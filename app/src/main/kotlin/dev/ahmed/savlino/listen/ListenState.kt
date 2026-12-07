package dev.ahmed.savlino.listen

import android.net.Uri
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import dev.ahmed.savlino.downloads.SavedMedia
import dev.ahmed.savlino.playback.QueueCommands
import dev.ahmed.savlino.playback.QueueEntry
import dev.ahmed.savlino.playback.QueueEntryId
import dev.ahmed.savlino.playback.QueueResult
import dev.ahmed.savlino.playback.QueueState
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

/** What a snackbar says; the screen turns it into words in the app's language. */
enum class ListenMessage { PLAYS_NEXT, ADDED, REMOVED, CLEARED, CLOSED, FULL, FAILED }

/** Where the mini player's "closed" is kept, so a closed player stays closed after the app is gone; memory only by default. */
interface ListenClosedFlag {
    fun read(): Boolean
    fun write(closed: Boolean)

    class Memory(private var value: Boolean = false) : ListenClosedFlag {
        override fun read() = value
        override fun write(closed: Boolean) { value = closed }
    }
}

/**
 * The app's side of the queue: the commands the screens send, each edit's Undo, and whether the mini player was closed.
 * One per app window; every edit is a single engine command whose result carries its own Undo, so the engine stays the
 * only owner of the queue and a racing edit never changes what Undo takes back.
 */
@Stable
class ListenState(
    private val queue: QueueCommands,
    private val scope: CoroutineScope,
    /** Words for a message and for Undo; null keeps the message silent (tests). */
    private val words: (ListenMessage) -> String? = { null },
    private val undoLabel: () -> String? = { null },
    private val closedFlag: ListenClosedFlag = ListenClosedFlag.Memory(),
) {
    val state get() = queue.state
    val snackbar = SnackbarHostState()
    /** Closed by a swipe down: the sound stopped and the bar stays away until something plays again, across launches too. */
    var closed by mutableStateOf(closedFlag.read()); private set
    /** The queue sheet is open: Undo shows on the sheet instead of over the tabs. */
    var sheetOpen by mutableStateOf(false)
    private var message: Job? = null

    /** Something to show in the mini player. */
    fun shows(state: QueueState) = (!closed || state.isPlaying) && state.currentId != null && state.entries.isNotEmpty()

    private fun markClosed(value: Boolean) {
        if (closed == value) return
        closed = value
        closedFlag.write(value)
    }

    /** Sound started some other way (a headset button, the notification): the bar comes back. */
    fun playing() = markClosed(false)

    /** Play all, Shuffle, or a tap on a file ([start] in [items]); [open] shows the player once it plays. */
    fun playAll(items: List<SavedMedia>, shuffle: Boolean, start: Int = 0, open: Boolean = false) = scope.launch {
        val result = queue.playAll(items, shuffle, start)
        if (result == QueueResult.OK) markClosed(false)
        report(result)
        if (open && result == QueueResult.OK) sheetOpen = true
    }

    /** Swipe or menu: right after the current file. With nothing playing it starts playing at once. */
    fun playNext(item: SavedMedia) = insert(item, next = true)
    fun addToQueue(item: SavedMedia) = insert(item, next = false)

    private fun insert(item: SavedMedia, next: Boolean) = scope.launch {
        // An empty queue starts with this file inside the same engine step, so two quick inserts never replace each other.
        val edit = if (next) queue.playNext(item, startIfEmpty = true) else queue.addToQueue(item, startIfEmpty = true)
        if (edit.result != QueueResult.OK) return@launch report(edit.result)
        if (edit.started) return@launch markClosed(false)
        val added = edit.entries.single()
        if (closed || queue.state.value.currentId == null) {
            // Nothing was playing (the queue ran out, or the player was closed): the file plays now, and the
            // files kept in the queue stay where they are. The bar comes back only once it plays.
            val result = queue.skipTo(added.id).let { if (it == QueueResult.OK) queue.play() else it }
            if (result == QueueResult.OK) markClosed(false)
            report(result)
            return@launch
        }
        show(if (next) ListenMessage.PLAYS_NEXT else ListenMessage.ADDED) { queue.remove(added.id) }
    }

    /** Swipe toward end in the queue: gone at once, with Undo back into the slot it held. */
    fun remove(entry: QueueEntry) = scope.launch {
        val edit = queue.remove(entry.id)
        if (edit.result == QueueResult.OK) show(ListenMessage.REMOVED) { queue.restore(edit) }
    }

    /** Clear: everything after the current file, with Undo. */
    fun clearUpNext() = scope.launch {
        val edit = queue.clearUpNext()
        if (edit.result == QueueResult.OK) show(ListenMessage.CLEARED) { queue.restore(edit) }
    }

    fun move(id: QueueEntryId, before: QueueEntryId?, done: (Boolean) -> Unit = {}) = scope.launch { done(queue.move(id, before) == QueueResult.OK) }

    fun toggle() = scope.launch {
        if (queue.state.value.playWhenReady) queue.pause()
        else queue.play().also { if (it == QueueResult.OK) markClosed(false); report(it) }
    }

    /** The seek bar and ±10 s on the listen page. */
    fun seekTo(positionMs: Long) = scope.launch { queue.seekTo(positionMs) }

    fun step(step: MiniStep) = scope.launch { if (step == MiniStep.NEXT) queue.next() else queue.previous() }

    /** Whether a step that way has a file to go to. */
    fun canStep(state: QueueState, step: MiniStep): Boolean {
        val index = state.entries.indexOfFirst { it.id == state.currentId }
        if (index < 0) return false
        return if (step == MiniStep.NEXT) index < state.entries.lastIndex else index > 0
    }

    /** Swipe down on the mini player: the sound stops and the bar goes until something plays, with Undo. Nothing is cleared. */
    fun close() = scope.launch {
        val wasPlaying = queue.state.value.playWhenReady
        markClosed(true)
        queue.stop()
        show(ListenMessage.CLOSED) {
            markClosed(false)
            if (wasPlaying) queue.play()
        }
    }

    /** A tap on a queue row: that file plays from its start. */
    fun jumpTo(id: QueueEntryId) = scope.launch {
        if (queue.state.value.currentId == id) return@launch
        val skipped = queue.skipTo(id)
        if (skipped != QueueResult.OK) return@launch report(skipped)
        val result = if (queue.state.value.playWhenReady) QueueResult.OK else queue.play()
        if (result == QueueResult.OK) markClosed(false)
        report(result)
    }

    /** A video handed over by Listen: the bar shows again even if it was closed before. */
    fun listened() = markClosed(false)

    private fun report(result: QueueResult) {
        when (result) {
            QueueResult.OK, QueueResult.STALE_ENTRY -> Unit
            QueueResult.FULL -> show(ListenMessage.FULL, null)
            else -> show(ListenMessage.FAILED, null)
        }
    }

    /** One message at a time: a new one replaces the old, whose Undo is then gone (the edit stays). */
    private fun show(kind: ListenMessage, undo: (suspend () -> Unit)?) {
        say(words(kind) ?: return, undo?.let { undoLabel() }, undo)
    }

    /** Another screen's message (the playlists') on the same bar, one at a time with the queue's own. */
    internal fun say(text: String, action: String?, onAction: (suspend () -> Unit)?) {
        message?.cancel()
        message = scope.launch {
            val result = snackbar.showSnackbar(text, action, withDismissAction = false,
                duration = if (action != null) SnackbarDuration.Long else SnackbarDuration.Short)
            if (result == SnackbarResult.ActionPerformed) onAction?.invoke()
        }
    }

    /** Test hook and TalkBack path: what Undo would do for the last message, run now. */
    internal suspend fun undoForTest() { snackbar.currentSnackbarData?.performAction() }
}

/** The app's queue state; null outside the app (tests, captures that don't need it). */
val LocalListen = staticCompositionLocalOf<ListenState?> { null }

/** A file's name and kind, for a queue entry: the library row with the same uri. */
fun interface ListenLibrary { fun find(uri: Uri): SavedMedia? }

val LocalListenLibrary = staticCompositionLocalOf<ListenLibrary> { ListenLibrary { null } }
