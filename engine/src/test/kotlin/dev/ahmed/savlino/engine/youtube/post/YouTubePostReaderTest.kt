package dev.ahmed.savlino.engine.youtube.post

import dev.ahmed.savlino.domain.MediaImageFormat
import dev.ahmed.savlino.engine.mediahttp.MediaPageLimits
import dev.ahmed.savlino.engine.mediahttp.reply
import dev.ahmed.savlino.engine.mediaimage.*
import java.io.ByteArrayOutputStream
import kotlinx.coroutines.runBlocking
import org.junit.Test
import kotlin.test.*

class YouTubePostReaderTest : PublicImageTestBase() {
    private val source = imageSource("https://m.youtube.com/post/SynthPost01?surface=shorts&si=fixture")

    @Test fun loggedOutReadUsesDesktopHeadersAndSaveValidatesTheOriginalFormat() {
        val preview = raster(10, 10, "jpg")
        val original = raster(32, 24, "png")
        fixture(respond = { request, socket ->
            when (request.headers["host"] to request.target) {
                "www.youtube.com" to "/post/SynthPost01" ->
                    socket.reply(body = youtubePostPage("image"), headers = mapOf("Content-Type" to "text/html"))
                "yt3.ggpht.com" to "/synthetic-a=s288-rw-nd-v1" ->
                    socket.reply(body = preview, headers = mapOf("Content-Type" to "image/jpeg"))
                "yt3.ggpht.com" to "/synthetic-a=s0" ->
                    socket.reply(body = original, headers = mapOf("Content-Type" to "image/png"))
                else -> socket.reply(404)
            }
        }) { f ->
            val operation = f.inspector.newOperation(source, IMAGE_IDENTITY)
            inspected(runBlocking { f.inspector.inspect(operation, ImageSourceType.YOUTUBE_POST) }).use { result ->
                val requests = f.server.requests
                assertEquals(listOf("/post/SynthPost01", "/synthetic-a=s288-rw-nd-v1"), requests.map { it.target })
                val page = requests.first()
                assertTrue(page.headers["user-agent"].orEmpty().contains("Chrome/"))
                assertFalse(page.headers["user-agent"].orEmpty().contains("Mobile"))
                assertEquals("en", page.headers["accept-language"])
                assertNull(page.headers["cookie"])

                val selection = assertNotNull(result.inspection.selection(firstRendition(result).ref))
                val staging = ByteArrayOutputStream()
                val saved = assertIs<ImageSaveResult.Success>(runBlocking {
                    f.saver.transfer(f.saver.newOperation(selection), staging)
                })
                assertEquals(MediaImageFormat.PNG, saved.image.format)
                assertContentEquals(original, staging.toByteArray())
                assertEquals("/synthetic-a=s0", requests.last().target)
            }
        }
    }

    @Test fun thePageReadStopsAtConsentLoginAndUnrelatedRedirects() {
        val cases = mapOf("https://consent.youtube.com/" to ImageFailure.PRIVATE,
            "https://accounts.google.com/" to ImageFailure.PRIVATE,
            "https://www.youtube.com/post/OtherPost01" to ImageFailure.SOURCE_REFUSED)
        for ((location, expected) in cases) fixture(respond = { _, socket ->
            socket.reply(status = 302, headers = mapOf("Location" to location))
        }) { f ->
            val operation = f.inspector.newOperation(source, IMAGE_IDENTITY)
            failed(runBlocking { f.inspector.inspect(operation, ImageSourceType.YOUTUBE_POST) }, expected, ImagePhase.PAGE)
            assertEquals(1, f.server.requests.size)
        }
    }

    @Test fun anOversizedPageIsRejectedBeforeParsing() {
        fixture(respond = { _, socket ->
            socket.reply(body = byteArrayOf(1), declared = MediaPageLimits.YOUTUBE_POST + 1L,
                headers = mapOf("Content-Type" to "text/html"))
        }) { f ->
            val operation = f.inspector.newOperation(source, IMAGE_IDENTITY)
            failed(runBlocking { f.inspector.inspect(operation, ImageSourceType.YOUTUBE_POST) }, ImageFailure.BUDGET, ImagePhase.PAGE)
        }
    }
}
