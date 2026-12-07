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
        assertEquals(QueueResult.OK, queue.playNext(savedAudio(2)))
        assertEquals(QueueResult.OK, queue.addToQueue(savedAudio(3)))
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
        assertEquals(QueueResult.OK, queue.remove(first!!))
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
        assertEquals(QueueResult.OK, queue.remove(entries[1].id))
        assertEquals(QueueResult.OK, queue.restore(entries[1], 1))
        assertEquals(entries, queue.state.value.entries)
        assertEquals(entries[0].id, queue.state.value.currentId)
        assertEquals(9_000L, player.currentPosition)
        assertEquals(3, player.mediaItemCount)
        // Twice is a stale undo, not a duplicate.
        assertEquals(QueueResult.STALE_ENTRY, queue.restore(entries[1], 1))
        // A tap on a queue row plays that entry from its start.
        assertEquals(QueueResult.OK, queue.skipTo(entries[2].id))
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(entries[2].id, queue.state.value.currentId)
        assertEquals(0L, player.currentPosition)

        // The last file removed stops the player; Undo brings it back as the paused current file.
        val (single) = startQueue(File(temp.root, "single.json"))
        assertEquals(QueueResult.OK, single.playAll(listOf(savedAudio(4))))
        val only = single.state.value.entries.single()
        assertEquals(QueueResult.OK, single.remove(only.id))
        assertTrue(single.state.value.entries.isEmpty())
        assertEquals(QueueResult.OK, single.restore(only, 7))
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
        assertEquals(QueueResult.FULL, queue.addToQueue(savedAudio(501)))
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
