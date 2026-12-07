package dev.ahmed.savlino.listen

import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.test.click
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.performClick
import dev.ahmed.savlino.R
import dev.ahmed.savlino.viewer.ViewerListenLayer
import kotlinx.coroutines.cancel
import org.robolectric.RuntimeEnvironment
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import org.robolectric.Robolectric
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeLeft
import androidx.compose.ui.test.swipeRight
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import dev.ahmed.savlino.downloads.SavedMedia
import dev.ahmed.savlino.playback.QueueCommands
import dev.ahmed.savlino.playback.QueueEntry
import dev.ahmed.savlino.playback.QueueEdit
import dev.ahmed.savlino.playback.QueueEntryId
import dev.ahmed.savlino.playback.QueueResult
import dev.ahmed.savlino.playback.QueueState
import dev.ahmed.savlino.playback.savedAudio
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.yield
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class ListenTest {
    @get:Rule val compose = createEmptyComposeRule()
    @get:Rule val temp = org.junit.rules.TemporaryFolder()

    /** A real playlist store over [library], with the screens' side on top of a fake queue; messages read as their names. */
    private fun TestScope.playlists(library: MutableStateFlow<List<SavedMedia>>, queue: FakeQueue = FakeQueue()):
        Triple<dev.ahmed.savlino.playback.playlists.PlaylistStore, PlaylistsState, ListenState> {
        val store = dev.ahmed.savlino.playback.playlists.PlaylistStore(java.io.File(temp.root, "playlists.json"), { library }, { library.value })
        val listen = listenState(queue)
        return Triple(store, PlaylistsState(store, listen, backgroundScope, words = { it.toString() }, changeLabel = { "Change" },
            undoLabel = { "Undo" }), listen)
    }

    /** Waits (polling, no fixed sleep) for work the store runs on its own threads. */
    private suspend fun until(done: suspend () -> Boolean) = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Default) {
        kotlinx.coroutines.withTimeout(10_000) { while (!done()) kotlinx.coroutines.delay(5) }
    }

    private fun ListenState.message() = snackbar.currentSnackbarData?.visuals?.message

    @Test fun saveToPlaylistTicksAddAndRemoveThroughMembershipAndChangeReopens() = runTest {
        val audio = savedAudio(1)
        val (store, playlists, listen) = playlists(MutableStateFlow(listOf(audio)))
        val inIt = store.create("Morning")
        val other = store.create("Bedtime")
        store.add(inIt, listOf(audio))
        playlists.pick(audio).join()
        val pick = playlists.picking!!
        // The sheet opens with a tick on the playlist the file is already in.
        assertEquals(setOf(inIt), pick.chosen)
        pick.toggle(inIt); pick.toggle(other)
        playlists.done(pick).join(); runCurrent()
        assertNull(playlists.picking)
        assertEquals(setOf(other), store.membership(audio))
        assertEquals("SavedTo(name=Bedtime)", listen.message())
        // Change opens the sheet again, ticked as it was left.
        listen.undoForTest(); runCurrent()
        until { playlists.picking != null }
        assertEquals(setOf(other), playlists.picking!!.chosen)
        // Closing without Done changes nothing.
        playlists.picking!!.toggle(other); playlists.dismiss()
        assertEquals(setOf(other), store.membership(audio))
    }

    @Test fun aFullPlaylistSaysSoInsteadOfCrashing() = runTest {
        val files = (1..501).map(::savedAudio)
        val (store, playlists, listen) = playlists(MutableStateFlow(files))
        val id = store.create("Everything")
        store.add(id, files.take(500))
        playlists.pick(files.last()).join()
        val pick = playlists.picking!!
        pick.toggle(id)
        playlists.done(pick).join(); runCurrent()
        assertEquals("Full", listen.message())
        // Change stays, so another playlist can be picked.
        assertEquals("Change", listen.snackbar.currentSnackbarData?.visuals?.actionLabel)
        assertTrue(store.membership(files.last()).isEmpty())
        assertEquals(500, store.observeAll().first().single().entries.size)

        // One full and one not: the file goes where it fits, and the message names both.
        val road = store.create("Road")
        playlists.pick(files.last()).join()
        playlists.picking!!.run { toggle(id); toggle(road) }
        playlists.done(playlists.picking!!).join(); runCurrent()
        assertEquals(setOf(road), store.membership(files.last()))
        assertEquals("SavedButFull(saved=[Road], full=Everything)", listen.message())
        assertEquals("Change", listen.snackbar.currentSnackbarData?.visuals?.actionLabel)
    }

    @Test fun aNewPlaylistIsMadeOnlyOnDone() = runTest {
        val audio = savedAudio(1)
        val (store, playlists, listen) = playlists(MutableStateFlow(listOf(audio)))
        playlists.pick(audio).join()
        playlists.picking!!.name(" Car ")
        // Closed without Done: no empty playlist left behind.
        playlists.dismiss()
        assertTrue(store.observeAll().first().isEmpty())

        playlists.pick(audio).join()
        val pick = playlists.picking!!
        pick.name("Car"); pick.name("Gym"); pick.drop("Gym")
        playlists.done(pick).join(); runCurrent()
        val made = store.observeAll().first()
        assertEquals(listOf("Car"), made.map { it.name })
        assertEquals(setOf(made.single().id), store.membership(audio))
        assertEquals("SavedTo(name=Car)", listen.message())
    }

    @Test fun quickDropsMoveByTheOrderOnScreenAndAFailedMoveAnswersFalse() = runTest {
        val files = (1..4).map(::savedAudio)
        val (store, playlists, _) = playlists(MutableStateFlow(files))
        val id = store.create("Road")
        store.add(id, files)
        val e = store.observeAll().first().single().entries
        // Two drops before the first is saved: first to before the last, then the last to the top of what the screen shows.
        val first = playlists.move(id, e[0].id, e[3].id)
        val second = playlists.move(id, e[3].id, e[1].id)
        first.join(); second.join()
        assertEquals(listOf(e[3], e[1], e[2], e[0]), store.observeAll().first().single().entries)
        var answer: Boolean? = null
        playlists.move(id, "gone", e[1].id) { answer = it }.join()
        assertEquals(false, answer)
    }

    @Test fun aTapOnAPlaylistRowPlaysThatFileById() = runTest {
        val files = (1..4).map(::savedAudio)
        val queue = FakeQueue()
        val (store, playlists, _) = playlists(MutableStateFlow(files), queue)
        val id = store.create("Road")
        store.add(id, files)
        val e = store.observeAll().first().single().entries
        store.move(id, 0, 3)
        playlists.play(id, shuffle = false, from = e[0].id).join(); runCurrent()
        val state = queue.state.value
        assertEquals(e[0].uri, state.entries.first { it.id == state.currentId }.uri)
        assertEquals(listOf(2, 3, 4, 1).map { savedAudio(it).uri }, queue.uris())
    }

    @Test fun removingFromAPlaylistUndoesBackIntoTheSameSlot() = runTest {
        val files = (1..4).map(::savedAudio)
        val (store, playlists, listen) = playlists(MutableStateFlow(files))
        val id = store.create("Road")
        store.add(id, files)
        val before = store.observeAll().first().single()
        playlists.remove(before, before.entries[2]).join(); runCurrent()
        assertEquals(listOf(0, 1, 3).map { before.entries[it] }, store.observeAll().first().single().entries)
        assertEquals("RemovedFrom(name=Road)", listen.message())
        listen.undoForTest(); runCurrent()
        until { store.observeAll().first().single().entries.size == 4 }
        assertEquals(before.entries, store.observeAll().first().single().entries)
        // A drop moves by the list as shown: the first file put before the last one.
        playlists.move(id, before.entries[0].id, before.entries[3].id).join()
        assertEquals(listOf(1, 2, 0, 3).map { before.entries[it] }, store.observeAll().first().single().entries)
    }

    @Test fun saveQueueAsPlaylistKeepsTheQueueOrder() = runTest {
        val files = (1..4).map(::savedAudio)
        val queue = FakeQueue()
        val (store, playlists, listen) = playlists(MutableStateFlow(files), queue)
        listen.playAll(listOf(files[2], files[0], files[3], files[1]), shuffle = false); runCurrent()
        val byUri = files.associateBy { it.uri }
        playlists.saveQueue(" Car ", queue.state.value.entries.mapNotNull { byUri[it.uri] }).join(); runCurrent()
        val saved = store.observeAll().first().single()
        assertEquals("Car", saved.name)
        assertEquals(listOf(2, 0, 3, 1).map { files[it] }, store.playAllSources(saved.id))
        assertEquals("SavedTo(name=Car)", listen.message())
    }

    @Test fun startAndEndFollowTheLayoutDirection() {
        // A finger moving left goes toward start in English, toward end in Arabic.
        assertEquals(SwipeSide.START, swipeSide(-10f, rtl = false))
        assertEquals(SwipeSide.END, swipeSide(10f, rtl = false))
        assertEquals(SwipeSide.END, swipeSide(-10f, rtl = true))
        assertEquals(SwipeSide.START, swipeSide(10f, rtl = true))
        assertNull(swipeSide(0f, rtl = true))
        // Mini player: like its buttons (Next on the right), a swipe toward the left is Next in both languages.
        assertEquals(MiniStep.NEXT, miniStep(-10f))
        assertEquals(MiniStep.PREVIOUS, miniStep(10f))
        assertNull(miniStep(0f))
        // A step commits past 35% of the width or on a fling the same way, never on a fling back.
        assertTrue(stepCommits(-36f, 0f, 100f, 600f))
        assertFalse(stepCommits(-20f, 0f, 100f, 600f))
        assertTrue(stepCommits(-20f, -700f, 100f, 600f))
        assertFalse(stepCommits(-20f, 700f, 100f, 600f))
    }

    @Test fun reorderAnchorsAndTalkBackSteps() {
        val ids = listOf("a", "b", "c", "d")
        // Dropped at slot 1: it goes before what follows it there; dropped last: the end (null).
        assertEquals("c", dropAnchor(listOf("a", "x", "c"), 1) { it })
        assertNull(dropAnchor(listOf("a", "c", "x"), 2) { it })
        assertEquals(StepMove.Before("a"), stepMove(ids, "b", up = true))
        assertEquals(StepMove.Before("d"), stepMove(ids, "b", up = false))
        assertEquals(StepMove.Before(null), stepMove(ids, "c", up = false))
        assertEquals(StepMove.None, stepMove(ids, "a", up = true))
        assertEquals(StepMove.None, stepMove(ids, "d", up = false))
        // Playlists move by start and final index: before "d" lands at 2 once "a" is out; the end is the last slot.
        assertEquals(0 to 2, playlistMove(ids, "a", "d"))
        assertEquals(3 to 0, playlistMove(ids, "d", "a"))
        assertEquals(1 to 3, playlistMove(ids, "b", null))
        assertNull(playlistMove(ids, "b", "c"))
        assertNull(playlistMove(ids, "x", "a"))
        // Downloads row: 1:1 up to the resistance point, then a quarter.
        assertEquals(50f, rowFollow(50f, 100f))
        assertEquals(125f, rowFollow(200f, 100f))
    }

    @Test fun playNextStartsAnEmptyQueueAndUndoRemovesWhatWasAdded() = runTest {
        val queue = FakeQueue()
        val listen = listenState(queue)
        listen.playNext(savedAudio(1)); runCurrent()
        assertEquals(listOf(savedAudio(1).uri), queue.uris())
        assertTrue(queue.state.value.playWhenReady)
        assertNull(listen.snackbar.currentSnackbarData)

        listen.addToQueue(savedAudio(2)); runCurrent()
        listen.playNext(savedAudio(3)); runCurrent()
        assertEquals(listOf(1, 3, 2).map { savedAudio(it).uri }, queue.uris())
        assertEquals("PLAYS_NEXT", listen.snackbar.currentSnackbarData?.visuals?.message)
        listen.undoForTest(); runCurrent()
        assertEquals(listOf(1, 2).map { savedAudio(it).uri }, queue.uris())
    }

    @Test fun removeUndoGoesBackToTheSameSlotAndCloseUndoResumes() = runTest {
        val queue = FakeQueue()
        val listen = listenState(queue)
        listen.playAll((1..4).map(::savedAudio), shuffle = false); runCurrent()
        val third = queue.state.value.entries[2]
        listen.remove(third); runCurrent()
        assertEquals(3, queue.state.value.entries.size)
        // A newer message replaces it: only the latest Undo is offered.
        assertEquals("REMOVED", listen.snackbar.currentSnackbarData?.visuals?.message)
        listen.undoForTest(); runCurrent()
        assertEquals(third, queue.state.value.entries[2])

        assertTrue(listen.shows(queue.state.value))
        listen.close(); runCurrent()
        assertFalse(queue.state.value.playWhenReady)
        assertFalse(listen.shows(queue.state.value))
        assertEquals(4, queue.state.value.entries.size) // closing never clears
        listen.undoForTest(); runCurrent()
        assertTrue(listen.shows(queue.state.value))
        assertTrue(queue.state.value.playWhenReady)
    }

    @Test fun concurrentInsertsAndRemovesUndoExactlyTheirOwnEdit() = runTest {
        val queue = FakeQueue()
        val listen = listenState(queue)
        listen.playAll((1..3).map(::savedAudio), shuffle = false); runCurrent()
        // Both commands start from the same queue before either lands: Undo of the second must not take the first's file.
        listen.playNext(savedAudio(9)); listen.addToQueue(savedAudio(8)); runCurrent()
        assertEquals(listOf(1, 9, 2, 3, 8).map { savedAudio(it).uri }, queue.uris())
        listen.undoForTest(); runCurrent()
        assertEquals(listOf(1, 9, 2, 3).map { savedAudio(it).uri }, queue.uris())

        // Remove: the slot is the one the engine took it from, even with a move landing between the tap and the remove.
        val second = queue.state.value.entries[2]
        queue.beforeRemove = { queue.state.value = queue.state.value.copy(entries = queue.state.value.entries.let { listOf(it[3]) + it.dropLast(1) }) }
        listen.remove(second); runCurrent()
        queue.beforeRemove = {}
        listen.undoForTest(); runCurrent()
        // Rotated to the last slot before the remove landed: Undo puts it back there, not where it was at the tap.
        assertEquals(3, queue.state.value.entries.indexOf(second))
    }

    @Test fun afterTheQueueRanOutPlayNextKeepsItAndPlaysTheNewFile() = runTest {
        val queue = FakeQueue()
        val listen = listenState(queue)
        listen.playAll((1..2).map(::savedAudio), shuffle = false); runCurrent()
        // Natural end: the engine keeps the files and clears the current one.
        queue.state.value = queue.state.value.copy(currentId = null, playWhenReady = false, isPlaying = false)
        listen.playNext(savedAudio(5)); runCurrent()
        assertEquals(listOf(1, 2, 5).map { savedAudio(it).uri }, queue.uris())
        assertEquals(queue.state.value.entries.last().id, queue.state.value.currentId)
        assertTrue(queue.state.value.playWhenReady)
    }

    @Test fun aClosedPlayerStaysClosedAcrossLaunchesUntilSomethingPlays() = runTest {
        val queue = FakeQueue()
        val flag = ListenClosedFlag.Memory()
        val listen = ListenState(queue, backgroundScope, closedFlag = flag)
        listen.playAll((1..3).map(::savedAudio), shuffle = false); runCurrent()
        listen.close(); runCurrent()
        assertTrue(queue.stopped)
        assertTrue(flag.read())
        // The process is gone; the saved queue comes back paused, the bar does not.
        val relaunched = ListenState(queue, backgroundScope, closedFlag = flag)
        assertEquals(3, queue.state.value.entries.size)
        assertFalse(relaunched.shows(queue.state.value))
        relaunched.toggle(); runCurrent()
        assertTrue(relaunched.shows(queue.state.value))
        assertFalse(flag.read())
    }

    @Test fun twoQuickInsertsIntoAnEmptyQueueKeepBoth() = runTest {
        val queue = FakeQueue()
        val listen = listenState(queue)
        // Both start from an empty queue before either lands: the engine starts it with the first and queues the second.
        listen.playNext(savedAudio(1)); listen.addToQueue(savedAudio(2)); runCurrent()
        assertEquals(listOf(1, 2).map { savedAudio(it).uri }, queue.uris())
        assertEquals(queue.state.value.entries.first().id, queue.state.value.currentId)
    }

    @Test fun aClosedPlayerComesBackOnlyWhenPlaybackReallyStarts() = runTest {
        val queue = FakeQueue()
        val listen = listenState(queue)
        listen.playAll((1..3).map(::savedAudio), shuffle = false); runCurrent()
        listen.close(); runCurrent()
        queue.startFails = true
        listen.toggle(); runCurrent()
        assertTrue(listen.closed)
        listen.playAll((1..2).map(::savedAudio), shuffle = false); runCurrent()
        assertTrue(listen.closed)
        listen.jumpTo(queue.state.value.entries[2].id); runCurrent()
        assertTrue(listen.closed)
        listen.playNext(savedAudio(7)); runCurrent()
        assertTrue(listen.closed)
        assertEquals("FAILED", listen.snackbar.currentSnackbarData?.visuals?.message)
        queue.startFails = false
        listen.toggle(); runCurrent()
        assertFalse(listen.closed)
    }

    @Test fun clearTakesWhatComesAfterTheCurrentFileWithUndo() = runTest {
        val queue = FakeQueue()
        val listen = listenState(queue)
        listen.playAll((1..4).map(::savedAudio), shuffle = false, start = 1); runCurrent()
        val before = queue.state.value.entries
        assertEquals(before[1].id, queue.state.value.currentId)
        listen.clearUpNext(); runCurrent()
        assertEquals(before.take(2), queue.state.value.entries)
        assertEquals("CLEARED", listen.snackbar.currentSnackbarData?.visuals?.message)
        listen.undoForTest(); runCurrent()
        assertEquals(before, queue.state.value.entries)
    }

    @Test fun listenPageButtonsTakeTheirTapsInsideTheViewer() {
        val queue = FakeQueue()
        val scope = kotlinx.coroutines.MainScope()
        val listen = ListenState(queue, scope)
        val entries = (1..3).map { QueueEntry("e$it", savedAudio(it).uri) }
        queue.state.value = QueueState(entries, "e2", playWhenReady = false)
        var canvasTaps = 0
        val app = RuntimeEnvironment.getApplication()
        Robolectric.buildActivity(ComponentActivity::class.java).create().start().resume().visible().get().setContent {
            CompositionLocalProvider(LocalListen provides listen) {
                // The viewer's canvas: a tap there toggles its controls.
                Box(Modifier.fillMaxSize().pointerInput(Unit) { detectTapGestures { canvasTaps++ } }) {
                    ViewerListenLayer(true, false, "en", onEmpty = {}, onCollapse = {})
                }
            }
        }
        compose.onNodeWithContentDescription(app.getString(R.string.viewer_play)).performClick()
        compose.runOnIdle { assertTrue(queue.state.value.playWhenReady) }
        compose.onNodeWithContentDescription(app.getString(R.string.playback_next)).performClick()
        compose.runOnIdle { assertEquals(1, queue.steps) }
        // A tap on the page's own background stays on the page: the viewer under it never toggles.
        compose.onNodeWithTag(LISTEN_PAGE_TAG).performTouchInput { click(center) }
        compose.runOnIdle { assertEquals(0, canvasTaps) }
        scope.cancel()
    }

    @Test fun downloadsRowPlaysNextOnlyTowardStartInEitherLanguage() {
        var plays = 0
        var direction by androidx.compose.runtime.mutableStateOf(LayoutDirection.Ltr)
        Robolectric.buildActivity(ComponentActivity::class.java).create().start().resume().visible().get().setContent {
            CompositionLocalProvider(LocalLayoutDirection provides direction) {
                PlayNextSwipe(true, { plays++ }, Modifier.fillMaxWidth().testTag("row")) { Box(Modifier.fillMaxWidth().height(72.dp)) }
            }
        }
        compose.onNodeWithTag("row").performTouchInput { swipeRight() }
        compose.runOnIdle { assertEquals(0, plays) }
        compose.onNodeWithTag("row").performTouchInput { swipeLeft() }
        compose.runOnIdle { assertEquals(1, plays); direction = LayoutDirection.Rtl }
        compose.onNodeWithTag("row").performTouchInput { swipeLeft() }
        compose.runOnIdle { assertEquals(1, plays) }
        compose.onNodeWithTag("row").performTouchInput { swipeRight() }
        compose.runOnIdle { assertEquals(2, plays) }
    }

    private fun TestScope.listenState(queue: FakeQueue) =
        ListenState(queue, backgroundScope, words = { it.name }, undoLabel = { "Undo" })
}

/** The engine's queue rules for one list, enough for the screen's commands and their Undo. Each edit yields first, like the real one. */
private class FakeQueue : QueueCommands {
    override val state = MutableStateFlow(QueueState())
    private var next = 0
    var stopped = false
    var beforeRemove: () -> Unit = {}
    fun uris() = state.value.entries.map { it.uri }
    private fun entry(item: SavedMedia) = QueueEntry("e${next++}", item.uri)
    private fun edit(entries: List<QueueEntry>, current: QueueEntryId? = state.value.currentId) {
        state.value = state.value.copy(entries = entries, currentId = current)
    }
    /** Playback can't start (no audio focus, the service is gone): every start fails. */
    var startFails = false
    private fun begin(items: List<SavedMedia>, start: Int): QueueEdit {
        if (startFails) return QueueEdit(QueueResult.START_FAILED)
        val entries = items.map(::entry)
        state.value = QueueState(entries, entries[start].id, playWhenReady = true, isPlaying = true)
        return QueueEdit(QueueResult.OK, entries, start, started = true)
    }
    override suspend fun playAll(items: List<SavedMedia>, shuffle: Boolean, start: Int): QueueResult { yield(); return begin(items, start).result }
    private suspend fun insert(item: SavedMedia, start: Boolean, at: () -> Int): QueueEdit {
        yield()
        if (start && state.value.entries.isEmpty()) return begin(listOf(item), 0)
        val index = at()
        val added = entry(item)
        edit(state.value.entries.toMutableList().apply { add(index, added) })
        return QueueEdit(QueueResult.OK, listOf(added), index)
    }
    override suspend fun playNext(item: SavedMedia, startIfEmpty: Boolean) = insert(item, startIfEmpty) {
        state.value.entries.indexOfFirst { it.id == state.value.currentId }.let { if (it < 0) state.value.entries.size else it + 1 }
    }
    override suspend fun addToQueue(item: SavedMedia, startIfEmpty: Boolean) = insert(item, startIfEmpty) { state.value.entries.size }
    override suspend fun move(id: QueueEntryId, before: QueueEntryId?): QueueResult = QueueResult.OK
    override suspend fun remove(id: QueueEntryId): QueueEdit {
        yield()
        beforeRemove()
        val index = state.value.entries.indexOfFirst { it.id == id }
        if (index < 0) return QueueEdit(QueueResult.STALE_ENTRY)
        val gone = state.value.entries[index]
        edit(state.value.entries.filter { it.id != id })
        return QueueEdit(QueueResult.OK, listOf(gone), index)
    }
    override suspend fun clearUpNext(): QueueEdit {
        val at = state.value.entries.indexOfFirst { it.id == state.value.currentId }
        val gone = state.value.entries.drop(at + 1)
        edit(state.value.entries.take(at + 1))
        return QueueEdit(QueueResult.OK, gone, at + 1)
    }
    override suspend fun restore(edit: QueueEdit): QueueResult {
        edit(state.value.entries.toMutableList().apply { addAll(edit.index.coerceIn(0, size), edit.entries) }); return QueueResult.OK
    }
    override suspend fun stop(): QueueResult { stopped = true; state.value = state.value.copy(playWhenReady = false, isPlaying = false); return QueueResult.OK }
    override suspend fun play(): QueueResult { if (startFails) return QueueResult.START_FAILED; state.value = state.value.copy(playWhenReady = true, isPlaying = true); return QueueResult.OK }
    override suspend fun pause(): QueueResult { state.value = state.value.copy(playWhenReady = false, isPlaying = false); return QueueResult.OK }
    var steps = 0
    override suspend fun next(): QueueResult { steps++; return QueueResult.OK }
    override suspend fun previous(): QueueResult = QueueResult.OK
    override suspend fun skipTo(id: QueueEntryId): QueueResult { state.value = state.value.copy(currentId = id); return QueueResult.OK }
    override suspend fun seekTo(positionMs: Long): QueueResult { state.value = state.value.copy(positionMs = positionMs); return QueueResult.OK }
}
