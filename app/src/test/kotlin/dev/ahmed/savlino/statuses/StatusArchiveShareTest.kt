package dev.ahmed.savlino.statuses

import android.content.Intent
import android.net.Uri
import dev.ahmed.savlino.viewer.ViewerIntents
import java.io.File
import java.io.FileNotFoundException
import org.junit.After
import org.junit.Before
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class StatusArchiveShareTest {
    private val app get() = RuntimeEnvironment.getApplication()
    private val archiveRoot get() = File(app.filesDir, StatusArchive.DIRECTORY)
    private val siblingRoot get() = File(app.filesDir, "${StatusArchive.DIRECTORY}-other")
    private val outsideFile get() = File(app.filesDir, "outside.jpg")
    private val cacheFile get() = File(app.cacheDir, "cached.jpg")

    @Before fun freshProvider() { resetFileProviderCache() }

    @After fun cleanUp() {
        resetFileProviderCache()
        archiveRoot.deleteRecursively()
        siblingRoot.deleteRecursively()
        outsideFile.delete()
        cacheFile.delete()
    }

    @Test fun shareUriServesOnlyArchiveFilesAndRejectsOutsideTraversalAndTemp() {
        val dir = File(archiveRoot, "com.whatsapp/1").apply { mkdirs() }
        val kept = File(dir, "9000-3-0123456789abcdef.jpg").apply { writeBytes(byteArrayOf(7, 8, 9)) }
        val temp = File(dir, "9000-3-0123456789abcdef.jpg.tmp").apply { writeBytes(byteArrayOf(1)) }
        outsideFile.writeBytes(byteArrayOf(2))
        val sibling = File(siblingRoot, "s.jpg").apply { parentFile!!.mkdirs(); writeBytes(byteArrayOf(3)) }
        cacheFile.writeBytes(byteArrayOf(4))

        val uri = StatusArchive.shareUri(app, Uri.fromFile(kept))
        assertNotNull(uri)
        assertEquals("content", uri!!.scheme)
        assertEquals(StatusArchive.authority(app), uri.authority)
        assertArrayEquals(byteArrayOf(7, 8, 9), app.contentResolver.openInputStream(uri)!!.use { it.readBytes() })

        // Paths outside status-archive, sibling prefixes, cache, temp files, missing files, and any '..' are rejected.
        assertNull(StatusArchive.shareUri(app, Uri.fromFile(outsideFile)))
        assertNull(StatusArchive.shareUri(app, Uri.fromFile(sibling)))
        assertNull(StatusArchive.shareUri(app, Uri.fromFile(cacheFile)))
        assertNull(StatusArchive.shareUri(app, Uri.fromFile(temp)))
        assertNull(StatusArchive.shareUri(app, Uri.fromFile(File(dir, "missing.jpg"))))
        assertNull(StatusArchive.shareUri(app, Uri.parse("file://${archiveRoot.path}/../outside.jpg")))
        assertNull(StatusArchive.shareUri(app, Uri.parse("file://${dir.path}/../1/${kept.name}")))
        assertNull(StatusArchive.shareUri(app, Uri.parse("content://other.authority/kept/1.jpg")))

        // Once the archived file expires (is deleted), shareUri returns null and the issued URI can no longer be opened.
        assertTrue(kept.delete())
        assertNull(StatusArchive.shareUri(app, Uri.fromFile(kept)))
        try {
            app.contentResolver.openFileDescriptor(uri, "r")?.close()
            fail("deleted archive file must not open")
        } catch (_: FileNotFoundException) { }
    }

    @Test fun viewerIntentsForKeptUriGrantReadOnlyWithClipData() {
        val dir = File(archiveRoot, "com.whatsapp/1").apply { mkdirs() }
        val kept = File(dir, "9000-3-0123456789abcdef.mp4").apply { writeBytes(byteArrayOf(1, 2, 3)) }
        val uri = requireNotNull(StatusArchive.shareUri(app, Uri.fromFile(kept)))
        val grantMask = Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION or
            Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION or Intent.FLAG_GRANT_PREFIX_URI_PERMISSION

        val share = ViewerIntents.share(uri, "video/mp4")
        assertEquals(Intent.ACTION_CHOOSER, share.action)
        val send = requireNotNull(share.getParcelableExtra(Intent.EXTRA_INTENT, Intent::class.java))
        assertEquals(Intent.ACTION_SEND, send.action)
        assertEquals("video/mp4", send.type)
        assertEquals(uri, send.getParcelableExtra(Intent.EXTRA_STREAM, Uri::class.java))
        assertEquals(uri, send.clipData!!.getItemAt(0).uri)
        assertEquals(Intent.FLAG_GRANT_READ_URI_PERMISSION, send.flags and grantMask)

        val open = ViewerIntents.openWith(uri, "video/mp4")
        assertEquals(Intent.ACTION_CHOOSER, open.action)
        val view = requireNotNull(open.getParcelableExtra(Intent.EXTRA_INTENT, Intent::class.java))
        assertEquals(Intent.ACTION_VIEW, view.action)
        assertEquals(uri, view.data)
        assertEquals("video/mp4", view.type)
        assertEquals(uri, view.clipData!!.getItemAt(0).uri)
        assertEquals(Intent.FLAG_GRANT_READ_URI_PERMISSION, view.flags and grantMask)
    }
}
