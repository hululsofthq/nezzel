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
enum class ListenMessage { PLAYS_NEXT, ADDED, REMOVED, CLOSED, FULL, FAILED }

/**
 * The app's side of the queue: the commands the screens send, each edit's Undo, and whether the mini player was closed.
 * One per app window; every edit is a single engine command, so the engine stays the only owner of the queue.
 */
@Stable
class ListenState(
    private val queue: QueueCommands,
    private val scope: CoroutineScope,
    /** Words for a message and for Undo; null keeps the message silent (tests). */
    private val words: (ListenMessage) -> String? = { null },
    private val undoLabel: () -> String? = { null },
) {
    val state get() = queue.state
    val snackbar = SnackbarHostState()
    /** Closed by a swipe down: the queue stays, paused, and comes back with the next thing played. */
    var closed by mutableStateOf(false); private set
    /** The queue sheet is open: Undo shows on the sheet instead of over the tabs. */
    var sheetOpen by mutableStateOf(false)
    private var message: Job? = null

    /** Something to show in the mini player. */
    fun shows(state: QueueState) = !closed && state.currentId != null && state.entries.isNotEmpty()

    fun playAll(items: List<SavedMedia>, shuffle: Boolean) = scope.launch {
        closed = false
        report(queue.playAll(items, shuffle))
    }

    /** Swipe or menu: right after the current file. With nothing queued it starts playing at once. */
    fun playNext(item: SavedMedia) = insert(item, next = true)
    fun addToQueue(item: SavedMedia) = insert(item, next = false)

    private fun insert(item: SavedMedia, next: Boolean) = scope.launch {
        val before = queue.state.value
        if (before.currentId == null || before.entries.isEmpty()) {
            closed = false
            report(queue.playAll(listOf(item), false))
            return@launch
        }
        val known = before.entries.mapTo(HashSet()) { it.id }
        val result = queue.addOrNext(item, next)
        if (result != QueueResult.OK) return@launch report(result)
        closed = false
        val added = queue.state.value.entries.firstOrNull { it.id !in known } ?: return@launch
        show(if (next) ListenMessage.PLAYS_NEXT else ListenMessage.ADDED) { queue.remove(added.id) }
    }

    private suspend fun QueueCommands.addOrNext(item: SavedMedia, next: Boolean) = if (next) playNext(item) else addToQueue(item)

    /** Swipe toward end in the queue: gone at once, with Undo back into the same slot. */
    fun remove(entry: QueueEntry) = scope.launch {
        val index = queue.state.value.entries.indexOfFirst { it.id == entry.id }
        if (index < 0) return@launch
        if (queue.remove(entry.id) != QueueResult.OK) return@launch
        show(ListenMessage.REMOVED) { queue.restore(entry, index) }
    }

    fun move(id: QueueEntryId, before: QueueEntryId?) = scope.launch { queue.move(id, before) }

    fun toggle() = scope.launch {
        if (queue.state.value.playWhenReady) queue.pause() else report(queue.play())
    }

    fun step(step: MiniStep) = scope.launch { if (step == MiniStep.NEXT) queue.next() else queue.previous() }

    /** Whether a step that way has a file to go to. */
    fun canStep(state: QueueState, step: MiniStep): Boolean {
        val index = state.entries.indexOfFirst { it.id == state.currentId }
        if (index < 0) return false
        return if (step == MiniStep.NEXT) index < state.entries.lastIndex else index > 0
    }

    /** Swipe down on the mini player: the sound stops and the bar goes, with Undo. Nothing is cleared. */
    fun close() = scope.launch {
        val wasPlaying = queue.state.value.playWhenReady
        queue.pause()
        closed = true
        show(ListenMessage.CLOSED) {
            closed = false
            if (wasPlaying) queue.play()
        }
    }

    /** A tap on a queue row: that file plays from its start. */
    fun jumpTo(id: QueueEntryId) = scope.launch {
        if (queue.state.value.currentId == id) return@launch
        if (queue.skipTo(id) == QueueResult.OK && !queue.state.value.playWhenReady) report(queue.play())
    }

    /** A video handed over by Listen: the bar shows again even if it was closed before. */
    fun listened() { closed = false }

    private fun report(result: QueueResult) {
        when (result) {
            QueueResult.OK, QueueResult.STALE_ENTRY -> Unit
            QueueResult.FULL -> show(ListenMessage.FULL, null)
            else -> show(ListenMessage.FAILED, null)
        }
    }

    /** One message at a time: a new one replaces the old, whose Undo is then gone (the edit stays). */
    private fun show(kind: ListenMessage, undo: (suspend () -> Unit)?) {
        val text = words(kind) ?: return
        message?.cancel()
        message = scope.launch {
            val action = undo?.let { undoLabel() }
            val result = snackbar.showSnackbar(text, action, withDismissAction = false,
                duration = if (action != null) SnackbarDuration.Long else SnackbarDuration.Short)
            if (result == SnackbarResult.ActionPerformed) undo?.invoke()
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
