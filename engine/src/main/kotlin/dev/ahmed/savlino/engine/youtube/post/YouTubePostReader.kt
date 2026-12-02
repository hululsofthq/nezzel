package dev.ahmed.savlino.engine.youtube.post

import dev.ahmed.savlino.domain.ValidatedLink
import dev.ahmed.savlino.engine.mediahttp.MediaHostRule
import dev.ahmed.savlino.engine.mediahttp.MediaHttpClient
import dev.ahmed.savlino.engine.mediahttp.MediaHttpOperation
import dev.ahmed.savlino.engine.mediahttp.MediaHttpResult
import dev.ahmed.savlino.engine.mediahttp.OperationToken
import dev.ahmed.savlino.engine.mediaimage.ImageFailure
import dev.ahmed.savlino.engine.mediaimage.ImagePageRead
import dev.ahmed.savlino.engine.mediaimage.ImagePhase
import dev.ahmed.savlino.engine.mediaimage.ImageReadPlan

internal class YouTubePostReader(private val source: ValidatedLink) {
    fun read(http: MediaHttpClient, token: OperationToken, readPage: (MediaHttpResult) -> ImagePageRead): ImageReadPlan {
        val post = YouTubePostIdentity.parse(source.rawUrl)
            ?: return ImageReadPlan.Failure(ImageFailure.SOURCE_REFUSED, ImagePhase.PAGE)
        return when (val page = readPage(http.fetchYouTubePost(token, post))) {
            is ImagePageRead.Failed -> page.failure
            is ImagePageRead.Body -> YouTubePostParser().parse(page.body, post.postId)
        }
    }

    companion object {
        val operation = MediaHttpOperation.PAGE_AND_CAROUSEL
        val imageRule = MediaHostRule.YOUTUBE_POST_CDN
    }
}
