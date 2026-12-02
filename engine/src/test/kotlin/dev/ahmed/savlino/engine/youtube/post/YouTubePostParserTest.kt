package dev.ahmed.savlino.engine.youtube.post

import dev.ahmed.savlino.engine.mediahttp.MediaHttpBody
import dev.ahmed.savlino.engine.mediaimage.ImageFailure
import dev.ahmed.savlino.engine.mediaimage.ImagePhase
import dev.ahmed.savlino.engine.mediaimage.ImageReadPlan
import org.junit.Test
import kotlin.test.*

internal const val POST_ID = "SynthPost01"
internal fun youtubePostPage(name: String): ByteArray =
    YouTubePostParserTest::class.java.getResourceAsStream("/youtubepost/$name.html")!!.use { it.readBytes() }

class YouTubePostParserTest {
    private val parser = YouTubePostParser()

    @Test fun imageAttachmentsReturnOriginalsAndPreviewsInPostOrder() {
        val expected = mapOf(
            "image" to listOf("synthetic-a=s288-rw-nd-v1"),
            "multi" to listOf("synthetic-z=s288-rw-nd-v1", "synthetic-a=s400-rw-nd-v1"),
        )
        for ((fixture, previews) in expected) {
            val plan = assertIs<ImageReadPlan.Photos>(parse(fixture), fixture)
            assertEquals(previews.map { "https://yt3.ggpht.com/$it" }, plan.previewCandidates)
            assertEquals(previews.map { "https://yt3.ggpht.com/${it.substringBeforeLast('=')}=s0" }, plan.candidates)
            if (fixture == "image") {
                assertEquals("Synthetic caption", plan.metadata.title)
                assertEquals("Synthetic Author", plan.metadata.uploader)
            }
        }
    }

    @Test fun videoAttachmentReturnsItsCanonicalWatchLink() {
        val plan = assertIs<ImageReadPlan.Video>(parse("video"))
        assertEquals("https://www.youtube.com/watch?v=SynthVid001", plan.target.rawUrl)
        assertFalse(plan.photosUnavailable)
    }

    @Test fun onlyOneMatchingRendererCanSupplyAttachments() {
        for (fixture in listOf("text", "mismatch")) noMedia(parse(fixture))
        val duplicate = youtubePostPage("image").toString(Charsets.UTF_8).replace("OtherPost01", POST_ID)
        noMedia(parse(duplicate.toByteArray()))
    }

    @Test fun aLookalikeHostCannotSupplyAThumbnail() {
        val html = youtubePostPage("image").toString(Charsets.UTF_8).replace("yt3.ggpht.com", "yt3.ggpht.com.example.org")
        val failure = assertIs<ImageReadPlan.Failure>(parse(html.toByteArray()))
        assertEquals(ImageFailure.SOURCE_REFUSED, failure.reason)
        assertEquals(ImagePhase.IMAGE, failure.phase)
    }

    private fun noMedia(plan: ImageReadPlan) {
        val failure = assertIs<ImageReadPlan.Failure>(plan)
        assertEquals(ImageFailure.NO_MEDIA, failure.reason)
        assertEquals(ImagePhase.PAGE, failure.phase)
    }

    private fun parse(fixture: String) = parse(youtubePostPage(fixture))
    private fun parse(bytes: ByteArray) = parser.parse(MediaHttpBody(bytes, bytes.size), POST_ID)
}
