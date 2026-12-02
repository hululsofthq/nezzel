package dev.ahmed.savlino.engine.youtube.post

import org.junit.Test
import kotlin.test.*

class YouTubePostIdentityTest {
    @Test fun supportedPostAddressesCanonicalizeWithoutShareParameters() {
        for (raw in listOf(
            "https://youtube.com/post/SynthPost01?surface=shorts&data=Synthetic&si=fixture",
            "https://www.youtube.com/post/SynthPost01",
            "https://m.youtube.com/post/SynthPost01/#anchor",
            "https://www.youtube.com/channel/SynthChannel/community?lb=SynthPost01",
        )) {
            val post = assertNotNull(YouTubePostIdentity.parse(raw))
            assertEquals("SynthPost01", post.postId)
            assertEquals("https://www.youtube.com/post/SynthPost01", post.fetchUrl)
        }
    }

    @Test fun nonPostsAndAmbiguousCommunityLinksAreRejected() {
        for (raw in listOf(
            "https://www.youtube.com/watch?v=SynthVid001",
            "https://www.youtube.com/shorts/SynthVid001",
            "https://youtu.be/SynthVid001",
            "https://www.youtube.com/channel/SynthChannel/community",
            "https://www.youtube.com/channel/SynthChannel/community?lb=SynthPost01&lb=OtherPost01",
            "https://www.youtube.com/post/SynthPost01/extra",
            "https://www.youtube.com.example.org/post/SynthPost01",
            "http://www.youtube.com/post/SynthPost01",
        )) assertNull(YouTubePostIdentity.parse(raw))
    }
}
