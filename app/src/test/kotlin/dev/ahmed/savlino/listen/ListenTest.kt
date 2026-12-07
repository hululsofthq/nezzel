package dev.ahmed.savlino.listen

import androidx.compose.foundation.layout.Box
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
import dev.ahmed.savlino.playback.QueueEntryId
import dev.ahmed.savlino.playback.QueueResult
import dev.ahmed.savlino.playback.QueueState
import dev.ahmed.savlino.playback.savedAudio
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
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

    @Test fun startAndEndFollowTheLayoutDirection() {
        // A finger moving left goes toward start in English, toward end in Arabic.
        assertEquals(SwipeSide.START, swipeSide(-10f, rtl = false))
        assertEquals(SwipeSide.END, swipeSide(10f, rtl = false))
        assertEquals(SwipeSide.END, swipeSide(-10f, rtl = true))
        assertEquals(SwipeSide.START, swipeSide(10f, rtl = true))
        assertNull(swipeSide(0f, rtl = true))
        // Mini player: toward start is Next in both languages.
        assertEquals(MiniStep.NEXT, miniStep(swipeSide(10f, rtl = true)!!))
        assertEquals(MiniStep.PREVIOUS, miniStep(swipeSide(10f, rtl = false)!!))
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

/** The engine's queue rules for one list, enough for the screen's commands and their Undo. */
private class FakeQueue : QueueCommands {
    override val state = MutableStateFlow(QueueState())
    private var next = 0
    fun uris() = state.value.entries.map { it.uri }
    private fun entry(item: SavedMedia) = QueueEntry("e${next++}", item.uri)
    private fun edit(entries: List<QueueEntry>, current: QueueEntryId? = state.value.currentId) {
        state.value = state.value.copy(entries = entries, currentId = current)
    }
    override suspend fun playAll(items: List<SavedMedia>, shuffle: Boolean): QueueResult {
        val entries = items.map(::entry)
        state.value = QueueState(entries, entries.first().id, playWhenReady = true, isPlaying = true)
        return QueueResult.OK
    }
    override suspend fun playNext(item: SavedMedia): QueueResult {
        val at = state.value.entries.indexOfFirst { it.id == state.value.currentId } + 1
        edit(state.value.entries.toMutableList().apply { add(at, entry(item)) }); return QueueResult.OK
    }
    override suspend fun addToQueue(item: SavedMedia): QueueResult { edit(state.value.entries + entry(item)); return QueueResult.OK }
    override suspend fun move(id: QueueEntryId, before: QueueEntryId?): QueueResult = QueueResult.OK
    override suspend fun remove(id: QueueEntryId): QueueResult { edit(state.value.entries.filter { it.id != id }); return QueueResult.OK }
    override suspend fun restore(entry: QueueEntry, index: Int): QueueResult {
        edit(state.value.entries.toMutableList().apply { add(index.coerceIn(0, size), entry) }); return QueueResult.OK
    }
    override suspend fun play(): QueueResult { state.value = state.value.copy(playWhenReady = true); return QueueResult.OK }
    override suspend fun pause(): QueueResult { state.value = state.value.copy(playWhenReady = false); return QueueResult.OK }
    override suspend fun next(): QueueResult = QueueResult.OK
    override suspend fun previous(): QueueResult = QueueResult.OK
    override suspend fun skipTo(id: QueueEntryId): QueueResult = QueueResult.OK
}
