package dev.ahmed.savlino.engine.youtube.post

import com.fasterxml.jackson.core.JsonParser
import com.fasterxml.jackson.databind.DeserializationFeature
import com.fasterxml.jackson.databind.JsonNode
import com.fasterxml.jackson.databind.ObjectMapper
import dev.ahmed.savlino.domain.LinkInput
import dev.ahmed.savlino.domain.MediaMetadata
import dev.ahmed.savlino.engine.mediahttp.HttpsUrl
import dev.ahmed.savlino.engine.mediahttp.MediaHttpBody
import dev.ahmed.savlino.engine.mediahttp.MediaHttpPolicy
import dev.ahmed.savlino.engine.mediahttp.MediaPageLimits
import dev.ahmed.savlino.engine.mediaimage.DiscoveryCompleteness
import dev.ahmed.savlino.engine.mediaimage.ImageDiscovery
import dev.ahmed.savlino.engine.mediaimage.ImageFailure
import dev.ahmed.savlino.engine.mediaimage.ImagePhase
import dev.ahmed.savlino.engine.mediaimage.ImageReadPlan
import dev.ahmed.savlino.engine.mediaimage.PostText
import java.io.IOException

internal class YouTubePostParser {
    fun parse(body: MediaHttpBody, postId: String): ImageReadPlan {
        if (body.length !in 0..minOf(body.bytes.size, MediaPageLimits.YOUTUBE_POST))
            return failure(ImageFailure.BUDGET)
        val root = readInitialData(body) ?: return failure(ImageFailure.UNAVAILABLE)
        val post = matchingPost(root, postId) ?: return failure(ImageFailure.NO_MEDIA)
        val attachment = post.path("backstageAttachment")
        val single = attachment.path("backstageImageRenderer")
        val multi = attachment.path("postMultiImageRenderer").path("images")
        val video = attachment.path("videoRenderer")
        return when {
            single.isObject -> photos(listOf(single), 1, post)
            multi.isArray -> photos(multi.take(YouTubePostReader.operation.maxImages)
                .map { it.path("backstageImageRenderer") }, multi.size(), post)
            video.isObject -> {
                val watch = text(video.path("videoId"))?.let(YouTubePostIdentity::watchUrl)?.let(LinkInput::parse)
                    ?: return failure(ImageFailure.NO_MEDIA)
                ImageReadPlan.Video(watch, photosUnavailable = false)
            }
            else -> failure(ImageFailure.NO_MEDIA)
        }
    }

    private fun matchingPost(root: JsonNode, postId: String): JsonNode? {
        val pending = ArrayDeque<JsonNode>()
        pending.addLast(root)
        var match: JsonNode? = null
        while (pending.isNotEmpty()) {
            val node = pending.removeLast()
            val post = node.path("backstagePostRenderer")
            if (text(post.path("postId")) == postId) {
                if (match != null) return null
                match = post
            }
            for (child in node) if (child.isContainerNode) pending.addLast(child)
        }
        return match
    }

    private fun photos(images: List<JsonNode>, count: Int, post: JsonNode): ImageReadPlan {
        if (images.isEmpty()) return failure(ImageFailure.NO_MEDIA)
        val originals = ArrayList<String>()
        val previews = ArrayList<String>()
        for (image in images) {
            val candidate = image.path("image").path("thumbnails").takeIf { it.isArray }
                ?.firstNotNullOfOrNull { thumbnail ->
                    text(thumbnail.path("url"))?.let(HttpsUrl::parse)?.takeIf(MediaHttpPolicy::isYouTubePostImage)
                } ?: continue
            val path = candidate.encodedPath
            val suffix = path.lastIndexOf('=')
            val original = if (suffix > path.lastIndexOf('/') + 1)
                candidate.newBuilder().encodedPath(path.substring(0, suffix) + "=s0").build() else candidate
            originals += original.toString()
            previews += candidate.toString()
        }
        if (originals.isEmpty()) return ImageReadPlan.Failure(ImageFailure.SOURCE_REFUSED, ImagePhase.IMAGE)

        val titleRuns = post.path("contentText").path("runs")
        val title = titleRuns.takeIf { it.isArray }?.joinToString("") { text(it.path("text")).orEmpty() }
        val author = text(post.path("authorText").path("runs").path(0).path("text"))
        val unavailable = images.size - originals.size
        val capped = count - images.size
        val discovery = ImageDiscovery(originals.size,
            if (unavailable + capped == 0) DiscoveryCompleteness.COMPLETE else DiscoveryCompleteness.PARTIAL,
            claimedCount = count, unavailableCount = unavailable, cappedCount = capped)
        return ImageReadPlan.Photos(originals, previews, discovery,
            MediaMetadata(PostText.firstLine(title), PostText.firstLine(author)))
    }

    private fun readInitialData(body: MediaHttpBody): JsonNode? {
        val html = String(body.bytes, 0, body.length, Charsets.UTF_8)
        val start = initialData.find(html)?.range?.last?.plus(1) ?: return null
        val end = html.indexOf("</script", start, ignoreCase = true)
        if (end < 0) return null
        val script = html.substring(start, end).trimEnd().removeSuffix(";")
        return try { json.readTree(script)?.takeIf { it.isObject } }
        catch (_: IOException) { null }
    }

    private fun text(node: JsonNode): String? = node.takeIf { it.isTextual }?.asText()
    private fun failure(reason: ImageFailure) = ImageReadPlan.Failure(reason, ImagePhase.PAGE)

    private companion object {
        val initialData = Regex("<script\\b[^<>]*>\\s*var\\s+ytInitialData\\s*=\\s*(?=\\{)")
        val json: ObjectMapper = ObjectMapper().enable(JsonParser.Feature.STRICT_DUPLICATE_DETECTION)
            .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS)
    }
}
