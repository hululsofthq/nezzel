package dev.ahmed.savlino.report

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], application = android.app.Application::class)
class ReportTest {
    private val link = "https://m.video.example.com/watch/123?v=secret&t=9#part"

    @Test fun failureSendsTheRegistrableSiteAndTheExactLink() {
        val json = JSONObject(Report.failure(link, "Failed", "0.5.0", "2026.10.01", 35).json())
        assertEquals(setOf("kind", "app_version", "engine_version", "android_sdk", "site", "code", "link"), json.keys().asSequence().toSet())
        assertEquals("failure", json.getString("kind"))
        assertEquals("example.com", json.getString("site"))
        assertEquals("Failed", json.getString("code"))
        assertEquals(35, json.getInt("android_sdk"))
        assertEquals(link, json.getString("link"))
    }

    @Test fun linkIsSentVerbatimOnlyForWebLinks() {
        assertEquals(link, JSONObject(Report.failure(link, "Failed", "0.5.0", null, 35).json()).getString("link"))
        assertNull(Report.failure("content://example.com/x", "Failed", "0.5.0", null, 35).link)
        assertNull(Report.failure("https://user@example.com/x", "Failed", "0.5.0", null, 35).link)
        assertNull(Report.failure("https://example.com/" + "a".repeat(Report.LINK_CAP), "Failed", "0.5.0", null, 35).link)
    }

    @Test fun siteIsTheRegistrableNameOnly() {
        mapOf("https://www.example.com/a" to "example.com", "https://example.com" to "example.com",
            "https://news.example.co.uk/a" to "example.co.uk", "https://a.b.example.com.mr/x" to "example.com.mr",
            "https://EXAMPLE.org./x" to "example.org", "https://192.168.1.10/x" to null, "https://localhost/x" to null,
            "not a link" to null).forEach { (input, site) -> assertEquals(input, site, Report.site(input)) }
    }

    @Test fun unknownEngineAndOddVersionsAreLeftOutRatherThanSent() {
        val report = Report.failure(link, "bad code!", "1.0 https://example.com", "x/y", 35)
        assertEquals("?", report.appVersion)
        assertNull(report.engineVersion)
        assertNull(report.code)
        assertFalse(JSONObject(report.json()).has("engine_version"))
    }

    @Test fun crashTraceKeepsFramesAndDropsMessagesUrlsAndPaths() {
        val stored = """
            Timestamp: 2026-10-24
            App: 0.5.0 (500)
            Android SDK: 35
            Device model: Phone One
            Thread: main
            java.lang.IllegalStateException: https://example.com/watch?v=1
            java.lang.IllegalStateException
              at dev.ahmed.savlino.ui.Home.render:42
              at dev.ahmed.savlino.ui.Home.data:7
              at https://example.com/x.run:1
              at /storage/emulated/0/Movies/title.run:2
            Caused by: java.io.IOException
            Caused by: content://media/external/1
            Secret video title
            www.example.com/watch
        """.trimIndent()
        val trace = Report.crash(stored, "0.5.0", "2026.10.01", 35).trace!!
        assertEquals("""
            Timestamp: 2026-10-24
            App: 0.5.0 (500)
            Android SDK: 35
            Thread: main
            java.lang.IllegalStateException
              at dev.ahmed.savlino.ui.Home.render:42
              at dev.ahmed.savlino.ui.Home.data:7
            Caused by: java.io.IOException
        """.trimIndent(), trace)
        val json = JSONObject(Report.crash(stored, "0.5.0", null, 35).json())
        assertEquals("crash", json.getString("kind"))
        assertFalse(json.has("site")); assertFalse(json.has("link")); assertFalse(json.has("code"))
    }

    @Test fun traceIsCappedAndEmptyTraceIsLeftOut() {
        val long = (0 until 2000).joinToString("\n") { "  at safe.Worker.run:$it" }
        assertTrue(Report.crash(long, "0.5.0", null, 35).trace!!.length <= Report.TRACE_CAP)
        assertNull(Report.crash("only a message https://example.com", "0.5.0", null, 35).trace)
    }

    @Test fun sanitizerStripsUrlLikeAndPathLikeText() {
        assertEquals("failed at", Report.sanitize("failed at https://example.com/a?b=c"))
        assertEquals("open", Report.sanitize("open /data/user/0/app/files/x"))
        assertEquals("see", Report.sanitize("see www.example.com"))
        assertEquals("read", Report.sanitize("read content://media/1"))
        assertEquals("dev.ahmed.Foo.run:12", Report.sanitize("dev.ahmed.Foo.run:12"))
    }

    @Test fun ideaSendsOnlyItsFieldsAndTheSiteNameNeverALink() {
        val json = JSONObject(Idea.json(setOf(Idea.Kind.SITE, Idea.Kind.OWN_MUSIC), link,
            "Stops at 99% https://m.video.example.com/watch/123?v=secret and www.example.com/x", "0.7.0", "ar", 35, "Samsung"))
        assertEquals(setOf("v", "kinds", "site", "text", "app", "lang", "sdk", "brand"), json.keys().asSequence().toSet())
        assertEquals(1, json.getInt("v"))
        assertEquals(listOf("own_music", "site"), json.getJSONArray("kinds").let { k -> (0 until k.length()).map(k::getString) })
        assertEquals("example.com", json.getString("site"))
        assertEquals("Stops at 99%  and", json.getString("text"))
        assertEquals("0.7.0", json.getString("app")); assertEquals("ar", json.getString("lang"))
        assertEquals(35, json.getInt("sdk")); assertEquals("samsung", json.getString("brand"))
        assertFalse(json.toString().contains("secret"))
        assertEquals("fails on  and  and  at 12:30:45 on tiktok.com",
            Idea.text("fails on m.example.com/watch/123?v=secret and 192.168.1.10/x and [2001:db8::1]:8080/a at 12:30:45 on tiktok.com"))
        assertEquals("", Idea.text("2001:0db8:85a3:0000:0000:8a2e:0370:7334"))
        assertEquals("ip", Idea.text("ip 10.0.0.1"))
    }

    @Test fun ideaSiteGoesOnlyWithTheSiteCardAndTypedSitesKeepOnlyTheName() {
        assertTrue(JSONObject(Idea.json(setOf(Idea.Kind.PLAYER), "example.com", "", "0.7.0", "en", 35, null)).isNull("site"))
        assertTrue(JSONObject(Idea.json(setOf(Idea.Kind.SITE), "not a site!", "", "0.7.0", "xx", 35, null)).let { it.isNull("site") && it.getString("lang") == "other" })
        assertEquals("tiktok.com", Idea.site(" www.TikTok.com/@someone/video/1?x=2 "))
        assertEquals("bbc.co.uk", Idea.site("https://news.bbc.co.uk/a"))
        assertEquals("tiktok", Idea.site("TikTok"))
        assertNull(Idea.site("  "))
        assertEquals(Idea.TEXT_CAP, Idea.text("a".repeat(Idea.TEXT_CAP + 10)).length)
        assertFalse(Idea.canSend(emptySet(), "  "))
        assertTrue(Idea.canSend(setOf(Idea.Kind.OTHER), ""))
        assertTrue(Idea.canSend(emptySet(), "x"))
    }
}
