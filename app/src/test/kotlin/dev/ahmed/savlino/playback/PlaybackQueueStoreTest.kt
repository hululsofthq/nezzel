package dev.ahmed.savlino.playback

import java.io.File
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class PlaybackQueueStoreTest {
    @get:Rule val temp = TemporaryFolder()

    @Test fun exactCheckpointSurvivesAReopenUntilClearWinsOverAStaleWrite() = runBlocking {
        val file = File(temp.root, "queue.json")
        val store = PlaybackQueueStore(file)
        val saved = QueueSnapshot(listOf(QueueEntry("first", savedAudio(4).uri)), "first", 38_127)
        assertTrue(store.write(1, saved))
        assertEquals(saved, PlaybackQueueStore(file).read())
        assertTrue(store.write(3, QueueSnapshot()))
        assertTrue(store.write(2, saved))
        assertEquals(QueueSnapshot(), PlaybackQueueStore(file).read())
    }

    @Test fun invalidOrCorruptSnapshotsRestoreEmpty() = runBlocking {
        val file = File(temp.root, "queue.json")
        for (data in listOf("{", """{"version":1,"entries":[{"id":"a","uri":"file:///private/archive"}]}""")) {
            file.writeText(data)
            assertEquals(QueueSnapshot(), PlaybackQueueStore(file).read())
        }
    }
}
