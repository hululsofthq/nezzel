package dev.ahmed.savlino.statuses

import android.net.Uri
import dev.ahmed.savlino.locale.AppPreferences
import java.io.File
import java.io.FileInputStream
import java.nio.file.Files
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [29], manifest = Config.NONE)
class StatusArchiveTest {
    private val day = StatusArchive.DAY_MILLIS
    private val mb = 1024L * 1024
    private val clock = 100 * day
    private lateinit var live: File
    private lateinit var root: File
    private var settings = ArchiveSettings(true, 3, 500 * mb)
    private var free = 10_000 * mb
    private lateinit var archive: StatusArchive

    @Before fun setUp() {
        live = Files.createTempDirectory("live").toFile()
        root = File(Files.createTempDirectory("arch").toFile(), "status-archive")
        archive = StatusArchive(root, { uri -> uri.path?.let { File(it).takeIf(File::exists)?.let(::FileInputStream) } },
            { settings }, { free }, { clock })
    }

    private fun status(name: String, bytes: Int, modified: Long = clock - 1000, account: Int = 1, video: Boolean = name.endsWith("mp4")): StatusItem {
        val file = File(live, name).apply { writeBytes(ByteArray(bytes) { 7 }) }
        return StatusItem(Uri.fromFile(file), StatusSource("com.whatsapp", account), video, if (video) "video/mp4" else "image/jpeg",
            bytes.toLong(), modified, saved = false, isNew = false)
    }

    @Test fun offByDefaultAndNeverEnabledByUpdates() {
        val prefs = AppPreferences(RuntimeEnvironment.getApplication())
        assertFalse(prefs.statusArchive); assertEquals(3, prefs.statusArchiveDays); assertEquals(500, prefs.statusArchiveCapMb)
        prefs.statusArchiveDays = 5; prefs.statusArchiveCapMb = 1024
        assertEquals(3, prefs.statusArchiveDays); assertEquals(500, prefs.statusArchiveCapMb)
        prefs.statusArchiveCapMb = 1000
        assertEquals(1000, prefs.statusArchiveCapMb)  // caps are decimal MB, the same unit the screen shows
        settings = settings.copy(enabled = false)
        assertEquals(0, runBlocking { archive.copy(listOf(status("a.jpg", 10))) })
        assertEquals(0L, archive.usedBytes()); assertFalse(root.exists())
    }

    @Test fun copiesOnceKeyedByAccountNameSizeAndTime() = runBlocking {
        val a = status("a.jpg", 100)
        assertEquals(1, archive.copy(listOf(a)))
        assertEquals(0, archive.copy(listOf(a)))
        assertEquals(100L, archive.usedBytes())
        assertTrue(archive.isArchived(a))
        // Same file, other account / changed time / changed size = different copies.
        assertEquals(1, archive.copy(listOf(a.copy(source = StatusSource("com.whatsapp", 2)))))
        assertEquals(1, archive.copy(listOf(a.copy(lastModifiedMillis = clock - 2000))))
        val bigger = status("a.jpg", 150)
        assertEquals(1, archive.copy(listOf(bigger)))
        assertEquals(100L * 3 + 150, archive.usedBytes()); assertEquals(4, archive.usage().files)
        assertFalse(root.walkTopDown().any { it.name.endsWith(".tmp") })
    }

    @Test fun listsArchivedItemsAndTheOnesWhoseLiveTwinIsGone() = runBlocking {
        val photo = status("p.jpg", 10, clock - 5000); val clip = status("v.mp4", 20, clock - 1000)
        archive.copy(listOf(photo, clip))
        val items = archive.list()
        assertEquals(listOf(true, false), items.map { it.isVideo })
        assertTrue(items.all { it.archived && !it.saved && !it.isNew && it.source == StatusSource("com.whatsapp", 1) })
        assertEquals(listOf(20L, 10L), items.map { it.sizeBytes })
        assertEquals(listOf(clock - 1000, clock - 5000), items.map { it.lastModifiedMillis })
        assertEquals(listOf(true), archive.gone(listOf(photo)).map { it.isVideo })
        assertTrue(archive.gone(listOf(photo, clip)).isEmpty())
    }

    @Test fun trimsByAge() = runBlocking {
        archive.copy(listOf(status("old.jpg", 10, clock - 2 * day), status("new.jpg", 10, clock - day)))
        settings = settings.copy(days = 1)
        archive.trim()
        assertEquals(10L, archive.usedBytes())
        assertEquals(listOf(clock - day), archive.list().map { it.lastModifiedMillis })
        // Exactly on the edge stays; one millisecond past goes.
        settings = settings.copy(days = 1)
        assertEquals(1, archive.usage().files)
        val edge = status("edge.jpg", 10, clock - day - 1)
        assertEquals(0, archive.copy(listOf(edge)))  // already past the window: never copied
    }

    @Test fun trimsByCapOldestFirstToTheExactByte() = runBlocking {
        settings = settings.copy(capBytes = 250)
        val items = listOf(status("1.jpg", 100, clock - 40), status("2.jpg", 100, clock - 30), status("3.jpg", 100, clock - 20), status("4.jpg", 60, clock - 10))
        archive.copy(items)
        // Newest first: 4 and 3 fit (160); 2 would need room only older files... none older kept, so 2 and 1 are skipped.
        assertEquals(160L, archive.usedBytes())
        assertEquals(listOf(clock - 10, clock - 20), archive.list().map { it.lastModifiedMillis })
        settings = settings.copy(capBytes = 160); archive.trim()
        assertEquals(160L, archive.usedBytes())
        settings = settings.copy(capBytes = 159); archive.trim()
        assertEquals(60L, archive.usedBytes())
        settings = settings.copy(capBytes = 0); archive.trim()
        assertEquals(0L, archive.usedBytes()); assertFalse(root.walkTopDown().any { it.isDirectory && it != root })
    }

    @Test fun trimStillCleansWhenTurnedOff() = runBlocking {
        archive.copy(listOf(status("a.jpg", 10, clock - day)))
        settings = settings.copy(enabled = false, days = 1, capBytes = 5)
        archive.trim()
        assertEquals(0L, archive.usedBytes())
    }

    @Test fun clearRemovesEverything() = runBlocking {
        archive.copy(listOf(status("a.jpg", 10), status("b.mp4", 20, account = 2)))
        assertEquals(30L, archive.usedBytes())
        archive.clear()
        assertEquals(0L, archive.usedBytes()); assertTrue(archive.list().isEmpty())
        assertEquals(1, archive.copy(listOf(status("c.jpg", 5))))
    }

    @Test fun lowDeviceSpaceSkipsCopying() = runBlocking {
        free = 500 * mb - 1
        assertEquals(0, archive.copy(listOf(status("a.jpg", 10))))
        assertEquals(0L, archive.usedBytes())
        free = 500 * mb
        assertEquals(1, archive.copy(listOf(status("a.jpg", 10))))
    }

    @Test fun failuresNeverThrowAndLeaveNoPartialFile() = runBlocking {
        val missing = status("m.jpg", 10).also { File(it.uri.path!!).delete() }
        val wrongSize = status("w.jpg", 10).copy(sizeBytes = 99)
        val tooBig = status("t.jpg", 300)
        settings = settings.copy(capBytes = 200)
        assertEquals(0, archive.copy(listOf(missing, wrongSize, tooBig)))
        val thrower = StatusArchive(root, { error("provider died") }, { settings }, { free }, { clock })
        assertEquals(0, thrower.copy(listOf(status("x.jpg", 10))))
        // A provider that lies about size cannot grow a file past the cap.
        val liar = StatusArchive(root, { uri -> File(uri.path!!).inputStream() }, { settings }, { free }, { clock })
        assertEquals(0, liar.copy(listOf(tooBig.copy(sizeBytes = null))))
        assertEquals(0L, archive.usedBytes()); assertFalse(root.walkTopDown().any { it.isFile })
    }

    @Test fun leftoverTempFilesAreSweptAndNotCounted() {
        val dir = File(root, "com.whatsapp/1").apply { mkdirs() }
        File(dir, "1-2-abc.jpg.tmp").writeBytes(ByteArray(50))
        assertEquals(0L, archive.usedBytes())
        archive.trim()
        assertFalse(File(dir, "1-2-abc.jpg.tmp").exists())
    }

    @Test fun diskNeverPassesTheCapDuringACopyAndASecondPassAddsNothing() = runBlocking {
        settings = settings.copy(capBytes = 100)
        var peak = 0L
        val watching = StatusArchive(root, { uri ->
            object : FileInputStream(File(uri.path!!)) {
                override fun read(b: ByteArray): Int = super.read(b).also {
                    peak = maxOf(peak, root.walkTopDown().filter(File::isFile).sumOf(File::length))
                }
            }
        }, { settings }, { free }, { clock })
        val items = (1..5).map { status("p$it.jpg", 60, clock - 100L * (6 - it)) }
        watching.copy(items)
        assertTrue("peak $peak", peak <= 100)
        assertEquals(60L, watching.usedBytes())
        assertEquals(listOf(clock - 100), watching.list().map { it.lastModifiedMillis })  // the newest kept
        assertEquals(0, watching.copy(items))
        assertEquals(60L, watching.usedBytes())
    }

    @Test fun aNewerStatusEvictsAnOlderOneButNeverTheReverse() = runBlocking {
        settings = settings.copy(capBytes = 100)
        val older = status("o.jpg", 60, clock - 20); val newer = status("n.jpg", 60, clock - 10)
        assertEquals(1, archive.copy(listOf(older)))
        assertEquals(1, archive.copy(listOf(newer)))
        assertEquals(listOf(clock - 10), archive.list().map { it.lastModifiedMillis })
        assertEquals(0, archive.copy(listOf(older)))
        assertEquals(60L, archive.usedBytes())
    }

    @Test fun clearOrTurningOffDuringABatchLeavesNothing() = runBlocking {
        var archiveRef: StatusArchive? = null
        var calls = 0
        val clearing = StatusArchive(root, { uri -> if (calls++ == 0) archiveRef!!.clear(); File(uri.path!!).inputStream() },
            { settings }, { free }, { clock })
        archiveRef = clearing
        val a = status("a.jpg", 10, clock - 1)
        // The in-flight copy (a) is refused after the clear; the next item (b) is a normal new copy.
        assertEquals(1, clearing.copy(listOf(a, status("b.jpg", 10, clock - 2))))
        assertFalse(clearing.isArchived(a)); assertEquals(10L, clearing.usedBytes())
        clearing.clear()
        var flips = 0
        val turningOff = StatusArchive(root, { uri -> if (flips++ == 0) settings = settings.copy(enabled = false); File(uri.path!!).inputStream() },
            { settings }, { free }, { clock })
        assertEquals(0, turningOff.copy(listOf(status("c.jpg", 10, clock - 1), status("d.jpg", 10, clock - 2))))
        assertEquals(0L, turningOff.usedBytes()); assertFalse(root.walkTopDown().any { it.isFile || (it.isDirectory && it != root) })
    }

    @Test fun packageFolderNamesCannotEscape() {
        assertEquals("app", StatusArchive.safe("..")); assertEquals("app", StatusArchive.safe("/")); assertEquals("com.whatsapp.w4b", StatusArchive.safe("com.whatsapp.w4b"))
    }

    @Test fun anItemThatCannotFitDeletesNothing() = runBlocking {
        settings = settings.copy(capBytes = 100)
        archive.copy(listOf(status("old.jpg", 30, clock - 30), status("new.jpg", 60, clock - 10)))
        assertEquals(90L, archive.usedBytes())
        // Bigger than the cap, then one that would need the newer file to go: both skipped, nothing evicted.
        assertEquals(0, archive.copy(listOf(status("huge.jpg", 150, clock - 1))))
        assertEquals(0, archive.copy(listOf(status("mid.jpg", 80, clock - 20))))
        assertEquals(90L, archive.usedBytes()); assertEquals(2, archive.usage().files)
    }

    private fun watched(onRead: () -> Unit) = StatusArchive(root, { uri ->
        object : FileInputStream(File(uri.path!!)) { override fun read(b: ByteArray): Int { onRead(); return super.read(b) } }
    }, { settings }, { free }, { clock })

    @Test fun aTrimDuringACopyDoesNotTakeItsTempFile() = runBlocking {
        lateinit var watching: StatusArchive
        watching = watched { watching.trim() }
        assertEquals(1, watching.copy(listOf(status("a.jpg", 10))))
        assertEquals(10L, watching.usedBytes())
    }

    @Test fun settingsLoweredDuringACopyAreHonouredAtTheCommit() = runBlocking {
        var once = true
        val capLowered = watched { if (once) { once = false; settings = settings.copy(capBytes = 5) } }
        assertEquals(0, capLowered.copy(listOf(status("a.jpg", 10))))
        assertEquals(0L, capLowered.usedBytes()); assertFalse(root.walkTopDown().any { it.isFile })
        settings = ArchiveSettings(true, 3, 500 * mb)
        once = true
        val windowShortened = watched { if (once) { once = false; settings = settings.copy(days = 1) } }
        assertEquals(0, windowShortened.copy(listOf(status("b.jpg", 10, clock - 2 * day))))
        assertEquals(0L, windowShortened.usedBytes())
    }

    @Test fun oddSuffixesNeverBecomeTempOrMislabelTheKind() = runBlocking {
        assertEquals(1, archive.copy(listOf(status("n.tmp", 10, clock - 1))))
        assertEquals(10L, archive.usedBytes())  // counted, not swept as a temp
        archive.trim(); assertEquals(10L, archive.usedBytes())
        fun ext(name: String, video: Boolean) = StatusArchive.extensionOf(status(name, 1, video = video))
        assertEquals("jpg", ext("n.TMP", false)); assertEquals("mp4", ext("v.MP4", true)); assertEquals("mp4", ext("v.jpg", true))
        assertEquals("jpg", ext("v.mp4", false)); assertEquals("png", ext("p.PNG", false)); assertEquals("jpg", ext("noext", false))
    }
}
