package dev.ahmed.savlino.statuses

import android.content.Context
import android.net.Uri
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class StatusCollectionsTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val prefs get() = context.getSharedPreferences("collections-test", Context.MODE_PRIVATE)
    private var gone = emptySet<Uri>()
    private var ids = 0
    private lateinit var store: StatusCollections

    private fun entry(n: Int) = CollectionEntry("doc-$n", Uri.parse("content://media/external_primary/downloads/$n"), n % 2 == 0, if (n % 2 == 0) "video/mp4" else "image/jpeg")
    private fun fresh() = StatusCollections(prefs, present = { it.filter { u -> u !in gone }.toSet() }, now = { 1_000 }, newId = { "id-${++ids}" })

    @Before fun clear() { prefs.edit().clear().commit(); store = fresh() }

    @Test fun createRenameDeleteAndNames() {
        assertNull(store.create("   "))
        val mom = store.create("  Mom  ")!!
        assertEquals("Mom", mom.name)
        assertEquals(mom.id, store.create("mom")!!.id) // same name: no twin
        val wedding = store.create("Ahmed's wedding")!!
        assertFalse(store.rename(wedding.id, "MOM"))
        assertFalse(store.rename("missing", "x"))
        assertTrue(store.rename(wedding.id, "Wedding"))
        assertEquals(listOf("Mom", "Wedding"), store.summaries().map { it.name })
        store.delete(mom.id)
        assertEquals(listOf("Wedding"), store.summaries().map { it.name })
    }

    @Test fun addingTwiceIsOnceAndCoverIsTheFirstItem() {
        val c = store.create("Mom")!!
        assertEquals(2, store.add(c.id, listOf(entry(1), entry(2), entry(1))))
        assertEquals(0, store.add(c.id, listOf(entry(1))))
        // The same status saved to a different file still counts as already there.
        assertEquals(0, store.add(c.id, listOf(entry(1).copy(uri = Uri.parse("content://media/external_primary/downloads/99")))))
        val summary = store.summaries().single()
        assertEquals(2, summary.count)
        assertEquals(entry(1).uri, summary.cover!!.uri)
        assertEquals(0, store.add("missing", listOf(entry(3))))
    }

    @Test fun removeKeepsTheRest() {
        val c = store.create("Mom")!!
        store.add(c.id, listOf(entry(1), entry(2)))
        store.remove(c.id, entry(1).uri)
        assertEquals(listOf(entry(2).uri), store.get(c.id)!!.entries.map { it.uri })
    }

    @Test fun pruneDropsDeletedFilesOnlyAndSurvivesReload() {
        val a = store.create("A")!!; val b = store.create("B")!!
        store.add(a.id, listOf(entry(1), entry(2))); store.add(b.id, listOf(entry(2), entry(3)))
        gone = setOf(entry(2).uri)
        assertEquals(2, store.prune())
        val reloaded = fresh()
        assertEquals(listOf(1, 1), reloaded.summaries().map { it.count })
        assertEquals(entry(1).uri, reloaded.get(a.id)!!.entries.single().uri)
        assertEquals(0, reloaded.prune())
    }

    @Test fun oneBadEntryOrUnreadableTextNeverWipesTheRest() {
        val a = store.create("A")!!
        store.add(a.id, listOf(entry(1)))
        val good = prefs.getString("collections", null)!!
        prefs.edit().putString("collections", good.dropLast(1) + ",{\"id\":5}]").commit() // a second, malformed collection
        assertEquals(listOf("A"), fresh().summaries().map { it.name })
        prefs.edit().putString("collections", "{not json").commit()
        assertTrue(fresh().summaries().isEmpty())
        assertEquals("{not json", prefs.getString("collections-unreadable", null)) // kept aside before any write
    }

    @Test fun twoInstancesOverTheSameFileDoNotLoseWrites() {
        val other = fresh()
        val a = store.create("A")!!
        other.add(a.id, listOf(entry(1)))
        store.add(a.id, listOf(entry(2)))
        assertEquals(2, fresh().get(a.id)!!.entries.size)
    }
}
