package dev.ahmed.savlino.playback

import android.net.Uri
import android.os.Looper
import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.PlaybackException
import androidx.media3.common.TrackGroup
import androidx.media3.common.Tracks
import dev.ahmed.savlino.downloads.SavedMedia
import java.io.File
import kotlinx.coroutines.async
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class PlaybackQueueTest {
    @get:Rule val temp = TemporaryFolder()

    @Test fun playAllUsesTheLivePositionWhenTheFirstFileIsAlreadyPlaying() = queueTest {
        val (queue, player) = startQueue(size = 10)
        val first = savedAudio(1).copy(size = 10)
        val second = savedAudio(2)
        assertEquals(QueueResult.OK, queue.playAll(listOf(first, second)))
        shadowOf(Looper.getMainLooper()).idle()
        player.at(42_500)

        assertEquals(QueueResult.OK, queue.playAll(listOf(first, second)))
        assertEquals(42_500L, player.currentPosition)
    }

    @Test fun detachWaitsForOneRetryOfTheFinalCheckpoint() = queueTest {
        val file = File(temp.root, "retry.json")
        var attempts = 0
        val store = object : PlaybackQueueStore(file) {
            override suspend fun write(revision: Long, snapshot: QueueSnapshot): Boolean {
                if (snapshot.positionMs == 17_500L && ++attempts == 1) return false
                return super.write(revision, snapshot)
            }
        }
        val (queue, player) = startQueue(file, store = store)
        assertEquals(QueueResult.OK, queue.playAll(listOf(savedAudio(1), savedAudio(2))))
        shadowOf(Looper.getMainLooper()).idle()
        val entries = queue.state.value.entries
        player.at(17_500)

        checkNotNull(queue.detach()).join()

        assertEquals(2, attempts)
        assertEquals(QueueSnapshot(entries, entries.first().id, 17_500), PlaybackQueueStore(file).read())
        assertNull(queue.state.value.lastIssue)
    }

    @Test fun editsUseOccurrencesAndKeepTheActivePosition() = queueTest {
        val (queue, player) = startQueue()
        assertEquals(QueueResult.OK, queue.playAll(listOf(savedAudio(1), savedAudio(2))))
        val first = queue.state.value.currentId
        assertEquals(QueueResult.OK, queue.playNext(savedAudio(2)).result)
        assertEquals(QueueResult.OK, queue.addToQueue(savedAudio(3)).result)
        val entries = queue.state.value.entries
        assertEquals(listOf(1, 2, 2, 3).map { savedAudio(it).uri }, entries.map { it.uri })
        assertEquals(4, entries.map { it.id }.toSet().size)

        player.at(13_500)
        val inserted = entries[1].id
        assertEquals(QueueResult.OK, queue.move(inserted, null))
        assertEquals(first, queue.state.value.currentId)
        assertEquals(13_500L, player.currentPosition)
        assertEquals(listOf(entries[0], entries[2], entries[3], entries[1]), queue.state.value.entries)
        assertEquals(QueueResult.OK, queue.next())
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(entries[2].id, queue.state.value.currentId)
        assertEquals(QueueResult.OK, queue.previous())
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(first, queue.state.value.currentId)
        assertEquals(QueueResult.OK, queue.remove(first!!).result)
        assertEquals(entries[2].id, queue.state.value.currentId)
        assertTrue(player.isPlaying)
        assertEquals(QueueResult.OK, queue.clear())
        assertTrue(queue.state.value.entries.isEmpty())
        assertFalse(player.isPlaying)
    }

    @Test fun undoPutsTheSameEntryBackInItsSlotLiveAndDormant() = queueTest {
        val (queue, player) = startQueue()
        assertEquals(QueueResult.OK, queue.playAll((1..3).map(::savedAudio)))
        val entries = queue.state.value.entries
        player.at(9_000)
        val removed = queue.remove(entries[1].id)
        assertEquals(QueueEdit(QueueResult.OK, listOf(entries[1]), 1), removed)
        assertEquals(QueueResult.OK, queue.restore(removed))
        assertEquals(entries, queue.state.value.entries)
        assertEquals(entries[0].id, queue.state.value.currentId)
        assertEquals(9_000L, player.currentPosition)
        assertEquals(3, player.mediaItemCount)
        // Twice is a stale undo, not a duplicate.
        assertEquals(QueueResult.STALE_ENTRY, queue.restore(removed))
        // A tap on a queue row plays that entry from its start.
        assertEquals(QueueResult.OK, queue.skipTo(entries[2].id))
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(entries[2].id, queue.state.value.currentId)
        assertEquals(0L, player.currentPosition)

        // The last file removed stops the player; Undo brings it back as the paused current file.
        val (single) = startQueue(File(temp.root, "single.json"))
        assertEquals(QueueResult.OK, single.playAll(listOf(savedAudio(4))))
        val only = single.state.value.entries.single()
        val gone = single.remove(only.id)
        assertTrue(single.state.value.entries.isEmpty())
        assertEquals(QueueResult.OK, single.restore(gone.copy(index = 7)))
        assertEquals(listOf(only), single.state.value.entries)
        assertEquals(only.id, single.state.value.currentId)
        assertFalse(single.state.value.isPlaying)
    }

    @Test fun shuffledFiveHundredRestoreInTheSameOrderWithoutAutoplay() = queueTest {
        val file = File(temp.root, "queue.json")
        val (queue, player) = startQueue(file)
        val inputs = (1..500).map(::savedAudio)
        assertEquals(QueueResult.OK, queue.playAll(inputs, shuffle = true))
        assertEquals(inputs.map { it.uri }.toSet(), queue.state.value.entries.map { it.uri }.toSet())
        assertEquals(500, player.mediaItemCount)
        assertEquals(QueueResult.FULL, queue.addToQueue(savedAudio(501)).result)
        assertEquals(QueueResult.OK, queue.next())
        shadowOf(Looper.getMainLooper()).idle()
        player.at(31_250)
        assertEquals(QueueResult.OK, queue.pause())
        val snapshot = queue.state.value
        queue.detach()

        val (restored, fresh) = startQueue(file)
        assertEquals(QueueResult.OK, restored.pause()) // waits for the local snapshot load
        assertEquals(snapshot.entries, restored.state.value.entries)
        assertEquals(snapshot.currentId, restored.state.value.currentId)
        assertEquals(0, fresh.prepared)
        assertFalse(fresh.isPlaying)
        assertEquals(QueueResult.OK, restored.play())
        assertEquals(snapshot.currentId, fresh.currentMediaItem?.mediaId)
        assertEquals(31_250L, fresh.currentPosition)
        assertTrue(fresh.isPlaying)
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test fun naturalTransitionClearsTheOutgoingResumeWithoutTouchingTheIncomingFile() = queueTest {
        val (queue, player, env) = startQueue(size = 10)
        val first = savedAudio(1).copy(size = 10)
        val second = savedAudio(2).copy(size = 10)
        for (item in listOf(first, second)) {
            val source = dev.ahmed.savlino.viewer.ViewerItem(item.uri, false, item.mimeType, isAudio = true, resumePolicy = ResumePolicy.SAVED)
            env.resume.save(source, 10, 22_000, 100_000)
        }
        queue.playAll(listOf(first, second))
        assertEquals(22_000L, player.currentPosition)
        shadowOf(Looper.getMainLooper()).idle()
        player.transition()
        shadowOf(Looper.getMainLooper()).idle()
        testScheduler.runCurrent()
        assertEquals(second.uri, player.currentMediaItem?.localConfiguration?.uri)
        assertEquals(0L, player.currentPosition)
        queue.playAll(listOf(first))
        assertEquals(0L, player.currentPosition)
        queue.playAll(listOf(second))
        assertEquals(22_000L, player.currentPosition)
    }

    @Test fun unavailableAndSilentEntriesDoNotBlockTheNextPlayableFile() = queueTest {
        val scheduler = ManualPlaybackScheduler()
        val (queue, player) = startQueue(scheduler = scheduler)
        player.tracksFor = { if (it.localConfiguration?.uri == savedAudio(2).uri) Tracks.EMPTY else audioTracks() }
        queue.playAll((1..3).map(::savedAudio))
        shadowOf(Looper.getMainLooper()).idle()
        player.failure(PlaybackException.ERROR_CODE_IO_FILE_NOT_FOUND)
        shadowOf(Looper.getMainLooper()).idle()
        scheduler.advance(0)

        assertEquals(listOf(savedAudio(3).uri), queue.state.value.entries.map { it.uri })
        assertEquals(QueueResult.NO_AUDIO, queue.state.value.lastIssue?.reason)
        assertEquals(savedAudio(3).uri, player.currentMediaItem?.localConfiguration?.uri)
        assertTrue(player.isPlaying)
        player.end()
        shadowOf(Looper.getMainLooper()).idle()
        scheduler.advance(0)
        assertEquals(PlaybackState.Ended, queue.state.value.playback)
        assertFalse(player.isPlaying)
    }

    @Test fun playingNextGroupLivesInTheEngineAndSurvivesARestart() = queueTest {
        val file = File(temp.root, "next.json")
        val (queue, player) = startQueue(file)
        assertEquals(QueueResult.OK, queue.playAll((1..4).map(::savedAudio), start = 1))
        val list = queue.state.value.entries
        assertEquals(list[1].id, queue.state.value.currentId)
        assertEquals(savedAudio(2).uri, player.currentMediaItem?.localConfiguration?.uri)
        val a = queue.playNext(savedAudio(7)).entries.single()
        val b = queue.playNext(savedAudio(8)).entries.single()
        // Newest first, right after the current file; Add to queue is not part of the group.
        assertEquals(listOf(list[0], list[1], b, a), queue.state.value.entries.take(4))
        queue.addToQueue(savedAudio(9))
        assertEquals(setOf(a.id, b.id), queue.state.value.playingNext)
        // Moved by hand: out of the group. Played: out too.
        assertEquals(QueueResult.OK, queue.move(a.id, null))
        assertEquals(setOf(b.id), queue.state.value.playingNext)
        queue.pause()
        queue.detach()
        val (restored) = startQueue(file)
        restored.pause()
        assertEquals(setOf(b.id), restored.state.value.playingNext)
        assertEquals(QueueResult.OK, restored.next())
        assertEquals(b.id, restored.state.value.currentId)
        assertTrue(restored.state.value.playingNext.isEmpty())
    }

    @Test fun clearTakesWhatFollowsTheCurrentFileAndUndoPutsItAllBack() = queueTest {
        val (queue, player) = startQueue()
        assertEquals(QueueResult.OK, queue.playAll((1..5).map(::savedAudio), start = 1))
        val list = queue.state.value.entries
        val next = queue.playNext(savedAudio(6)).entries.single()
        val full = queue.state.value.entries
        val cleared = queue.clearUpNext()
        assertEquals(QueueResult.OK, cleared.result)
        assertEquals(list.take(2), queue.state.value.entries)
        assertEquals(2, player.mediaItemCount)
        assertEquals(list[1].id, queue.state.value.currentId)
        assertEquals(QueueResult.OK, queue.restore(cleared))
        assertEquals(full, queue.state.value.entries)
        assertEquals(setOf(next.id), queue.state.value.playingNext)
        // Nothing after the current file: nothing to clear.
        queue.skipTo(full.last().id)
        assertEquals(QueueResult.EMPTY, queue.clearUpNext().result)
    }

    @Test fun afterANaturalEndInsertsKeepTheQueueAndStopKeepsItPaused() = queueTest {
        val scheduler = ManualPlaybackScheduler()
        val (queue, player) = startQueue(scheduler = scheduler)
        assertEquals(QueueResult.OK, queue.playAll((1..2).map(::savedAudio)))
        val list = queue.state.value.entries
        assertEquals(QueueResult.OK, queue.next())
        shadowOf(Looper.getMainLooper()).idle()
        player.end()
        shadowOf(Looper.getMainLooper()).idle()
        scheduler.advance(0)
        assertEquals(list, queue.state.value.entries)
        assertNull(queue.state.value.currentId)
        // Play next with nothing current goes after what already played, never in front of it.
        val added = queue.playNext(savedAudio(3))
        assertEquals(2, added.index)
        assertEquals(list + added.entries, queue.state.value.entries)

        // Close: the sound stops and the service goes, the queue stays where it was for the next Play.
        val (live, livePlayer) = startQueue(File(temp.root, "stop.json"))
        assertEquals(QueueResult.OK, live.playAll((1..3).map(::savedAudio)))
        livePlayer.at(4_000)
        assertEquals(QueueResult.OK, live.stop())
        assertFalse(livePlayer.isPlaying)
        assertEquals(3, live.state.value.entries.size)
        assertEquals(4_000L, live.state.value.positionMs)
        assertNotNull(live.state.value.currentId)

        // Into an empty queue: two inserts sent together. The first starts it, the second queues after it.
        val (empty, _) = startQueue(File(temp.root, "empty.json"))
        val first = async { empty.playNext(savedAudio(5), startIfEmpty = true) }
        val second = async { empty.addToQueue(savedAudio(6), startIfEmpty = true) }
        assertTrue(first.await().started)
        assertFalse(second.await().started)
        assertEquals(listOf(5, 6).map { savedAudio(it).uri }, empty.state.value.entries.map { it.uri })
        assertEquals(empty.state.value.entries.first().id, empty.state.value.currentId)
    }

    private fun startQueue(
        file: File = File(temp.root, "queue.json"),
        scheduler: PlaybackScheduler = ManualPlaybackScheduler(),
        size: Long? = null,
        store: PlaybackQueueStore = PlaybackQueueStore(file),
    ): Triple<PlaybackQueue, RecordingPlayer, PlaybackEnvironment> {
        val player = RecordingPlayer().apply { tracksFor = { audioTracks() } }
        val environment = PlaybackEnvironment(RuntimeEnvironment.getApplication(), scheduler = scheduler, sizeOf = { size })
        environment.foreground.value = true
        val queue = PlaybackQueue(environment, store)
        queue.attach(player) { queue.detach(); player.stop() }
        return Triple(queue, player, environment)
    }
}

@OptIn(ExperimentalCoroutinesApi::class)
internal fun queueTest(block: suspend TestScope.() -> Unit) = runTest {
    Dispatchers.setMain(StandardTestDispatcher(testScheduler))
    try { block() } finally { Dispatchers.resetMain() }
}

internal fun savedAudio(id: Int) = SavedMedia(Uri.parse("content://test/audio/$id"), "audio-$id.mp3", "audio-$id",
    "audio/mpeg", null, 0, null, null, 100_000)

internal fun audioTracks() = Tracks(listOf(Tracks.Group(TrackGroup(Format.Builder().setSampleMimeType("audio/mpeg").build()),
    false, intArrayOf(C.FORMAT_HANDLED), booleanArrayOf(true))))
