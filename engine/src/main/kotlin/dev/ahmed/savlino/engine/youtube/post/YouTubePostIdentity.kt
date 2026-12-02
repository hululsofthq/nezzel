package dev.ahmed.savlino.engine.youtube.post

import dev.ahmed.savlino.engine.mediahttp.HttpsUrl
import okhttp3.HttpUrl

/** Post identity shared by routing and the canonical page fetch. */
class YouTubePostIdentity private constructor(val postId: String) {
    val fetchUrl: String get() = "https://www.youtube.com/post/$postId"
    override fun toString() = "YouTubePostIdentity(redacted)"

    companion object {
        private val hosts = setOf("youtube.com", "www.youtube.com", "m.youtube.com")
        private const val ID_PATTERN = "[A-Za-z0-9_-]{1,128}"
        private val postPath = Regex("/post/($ID_PATTERN)/?")
        private val communityPath = Regex("/channel/$ID_PATTERN/community/?")
        private val postIdPattern = Regex(ID_PATTERN)
        private val videoIdPattern = Regex("[A-Za-z0-9_-]{11}")
        private const val WATCH_PREFIX = "https://www.youtube.com/watch?v="

        fun parse(raw: String): YouTubePostIdentity? {
            val url = HttpsUrl.parse(raw) ?: return null
            if (url.host !in hosts) return null
            val id = postPath.matchEntire(url.encodedPath)?.groupValues?.get(1)
                ?: if (communityPath.matches(url.encodedPath))
                    url.queryParameterValues("lb").singleOrNull()?.takeIf(postIdPattern::matches)
                else null
            return id?.let(::YouTubePostIdentity)
        }

        internal fun isPageRequest(url: HttpUrl): Boolean = parse(url.toString())?.fetchUrl == url.toString()

        internal fun watchUrl(videoId: String): String? =
            videoId.takeIf(videoIdPattern::matches)?.let { WATCH_PREFIX + it }

        fun isWatchUrl(raw: String): Boolean =
            raw.startsWith(WATCH_PREFIX) && videoIdPattern.matches(raw.removePrefix(WATCH_PREFIX))
    }
}
