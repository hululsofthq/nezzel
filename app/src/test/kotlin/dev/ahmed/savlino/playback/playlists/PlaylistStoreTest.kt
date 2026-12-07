package dev.ahmed.savlino.playback.playlists

import dev.ahmed.savlino.downloads.SavedMedia
import dev.ahmed.savlino.playback.savedAudio
import java.io.File
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class PlaylistStoreTest {
    @get:Rule val temp = TemporaryFolder()

    private val file get() = File(temp.root, "playlists.json")
    private val library = MutableStateFlow(emptyList<SavedMedia>())
    private var now = 100L
    private fun openStore() = PlaylistStore(file, { library }, { library.value }, { now })

    @Test fun playlistsAndEntryIdsSurviveReopenInLastEditedOrder() = runBlocking {
        val store = openStore()
        val audio = savedAudio(1)
        library.value = listOf(audio)
        val first = store.create("  مفضلة  ")
        val second = store.create("مفضلة")
        assertNotEquals(first, second)
        assertEquals(listOf(second, first), store.observeAll().first().map { it.id })

        assertEquals(1, store.add(first, listOf(audio)))
        now = 200
        assertTrue(store.rename(first, "  Morning  "))
        val beforeRestart = store.observeAll().first()
        val reopened = openStore()
        assertEquals(beforeRestart, reopened.observeAll().first())
        val edited = beforeRestart.first()
        assertEquals(first, edited.id)
        assertEquals("Morning", edited.name)
        assertEquals(100L, edited.createdAt)
        assertEquals(200L, edited.updatedAt)
        assertEquals(audio.uri, edited.entries.single().uri)
        assertEquals("مفضلة", beforeRestart.last().name)

        assertTrue(reopened.delete(second))
        assertEquals(listOf(first), openStore().observeAll().first().map { it.id })
    }

    @Test fun corruptFileStartsEmptyAndCanBeReplaced() = runBlocking {
        file.writeText("{\"version\":1,\"playlists\":[")
        val recovered = openStore()
        assertEquals(emptyList<Playlist>(), recovered.observeAll().first())
        val id = recovered.create("Recovered")
        assertEquals(id, openStore().observeAll().first().single().id)
    }

    @Test fun validatesTrimmedNamesForCreateAndRename() = runBlocking {
        for (invalid in listOf("  ", "x".repeat(61))) {
            assertThrows(IllegalArgumentException::class.java) { runBlocking { openStore().create(invalid) } }
        }
        val store = openStore()
        val name = "x".repeat(60)
        val id = store.create(" $name ")
        assertThrows(IllegalArgumentException::class.java) { runBlocking { store.rename(id, " ") } }
        assertEquals(name, store.observeAll().first().single().name)
    }

    @Test fun movingAndUndoUseVisiblePositionsWhenAFileIsMissing() = runBlocking {
        val store = openStore()
        val id = store.create("Ordered")
        val (first, missing, middle, last) = (1..4).map(::savedAudio)
        library.value = listOf(first, missing, middle, last)
        store.add(id, library.value)
        library.value = listOf(first, middle, last)
        val entries = store.observeAll().first().single().entries
        assertEquals(listOf(first.uri, middle.uri, last.uri), entries.map { it.uri })

        assertTrue(store.move(id, 0, 2))
        assertTrue(store.remove(id, entries[2].id))
        assertEquals(listOf(entries[1], entries[0]), store.observeAll().first().single().entries)
        assertTrue(store.restore(id, entries[2], 1))
        assertEquals(listOf(entries[1], entries[2], entries[0]), openStore().observeAll().first().single().entries)
        assertFalse(store.restore(id, entries[2], 0))
    }

    @Test fun duplicateUrisAreSkippedWithinEachPlaylist() = runBlocking {
        val store = openStore()
        val (first, second) = (1..2).map(::savedAudio)
        library.value = listOf(first, second)
        val firstList = store.create("One")
        val secondList = store.create("Two")
        store.add(firstList, listOf(first))

        assertEquals(1, store.add(firstList, listOf(first.copy(title = "New title"), second, second)))
        assertEquals(1, store.add(secondList, listOf(first)))
        assertEquals(setOf(firstList, secondList), store.membership(first))
        assertEquals(setOf(firstList), store.membership(second))
        val playlist = store.observeAll().first().single { it.id == firstList }
        assertEquals(listOf(first.uri, second.uri), playlist.entries.map { it.uri })
    }

    @Test fun deletionDisappearsFromObservationMembershipAndQueueSources() = runTest {
        val store = openStore()
        val id = store.create("Saved")
        val (deleted, audio) = (1..2).map(::savedAudio)
        val video = savedAudio(3).copy(filename = "clip.mp4", mimeType = "video/mp4")
        library.value = listOf(deleted, audio, video)
        store.add(id, listOf(video, deleted, audio))
        val observed = Channel<List<Playlist>>(Channel.UNLIMITED)
        backgroundScope.launch { store.observeAll().collect { observed.send(it) } }
        assertEquals(listOf(video.uri, deleted.uri, audio.uri), observed.receive().single().entries.map { it.uri })

        val renamed = audio.copy(filename = "Renamed.mp3", size = 1234L)
        library.value = listOf(renamed, video)
        val remaining = observed.receive().single().entries
        assertEquals(listOf(video.uri, audio.uri), remaining.map { it.uri })
        assertTrue(store.membership(deleted).isEmpty())
        val reopened = openStore()
        assertEquals(remaining, reopened.observeAll().first().single().entries)
        assertEquals(listOf(video, renamed), reopened.playAllSources(id))
    }
}
