package dev.ahmed.savlino.update

import java.io.File
import java.io.IOException
import kotlinx.coroutines.runBlocking
import okhttp3.*
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.*
import org.junit.Test

@org.junit.runner.RunWith(org.robolectric.RobolectricTestRunner::class)
@org.robolectric.annotation.Config(sdk = [29], application = android.app.Application::class)
class UpdateHttpTest {
    private val release = Release("0.4.5", 99999, "update.apk", 6, "https://github.com/asset", "a".repeat(64), emptyList(), emptyList())
    private fun download(code: Int, range: String?, body: String, expected: String?, seed: String = "abc") = runBlocking {
        val file = File.createTempFile("update", ".part")
        val requests = mutableListOf<Request>()
        val client = OkHttpClient.Builder().addInterceptor { chain ->
            requests += chain.request()
            Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1).code(code).message("test")
                .apply { if (range != null) header("Content-Range", range) }
                .body(body.toResponseBody()).build()
        }.build()
        try {
            file.writeText(seed)
            val progress = mutableListOf<Long>()
            UpdateHttp("test", client).use { http ->
                if (expected == null) {
                    try { http.fetch(release.url, release, file) { progress += it }; fail("Invalid response accepted") }
                    catch (_: IOException) {}
                    assertEquals(seed, file.readText())
                } else {
                    http.fetch(release.url, release, file) { progress += it }
                    assertEquals(expected, file.readText())
                    assertEquals(6L, progress.last())
                }
            }
            assertEquals("bytes=3-", requests.single().header("Range"))
        } finally { file.delete(); client.dispatcher.executorService.shutdown(); client.connectionPool.evictAll() }
    }
    @Test fun matching206AppendsAndReportsTotalProgress() = download(206, "bytes 3-5/6", "def", "abcdef")
    @Test fun server200RestartsInsteadOfAppending() = download(200, null, "uvwxyz", "uvwxyz")
    @Test fun wrongRangeStartEndOrTotalIsRejected() {
        for (range in listOf("bytes 2-5/6", "bytes 3-4/6", "bytes 3-5/7", "bytes 3-5/*", "garbage"))
            download(206, range, "def", null)
    }
    @Test fun wrongResponseLengthIsRejectedBeforeAppend() = download(206, "bytes 3-5/6", "toolong", null)
    @Test fun unexpectedStatusIsRejected() = download(416, "bytes */6", "", null)
    @Test fun rangeSurvivesAllowedRedirect() = runBlocking {
        val file = File.createTempFile("update", ".part")
        val requests = mutableListOf<Request>()
        val client = OkHttpClient.Builder().followRedirects(false).addInterceptor { chain ->
            requests += chain.request()
            val redirect = requests.size == 1
            Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1).code(if (redirect) 302 else 206).message("test")
                .apply { if (redirect) header("Location", "https://release-assets.githubusercontent.com/asset") else header("Content-Range", "bytes 3-5/6") }
                .body((if (redirect) "" else "def").toResponseBody()).build()
        }.build()
        try {
            file.writeText("abc")
            UpdateHttp("test", client).use { it.fetch(release.url, release, file) {} }
            assertEquals("abcdef", file.readText())
            assertEquals(listOf("bytes=3-", "bytes=3-"), requests.map { it.header("Range") })
        } finally { file.delete(); client.dispatcher.executorService.shutdown(); client.connectionPool.evictAll() }
    }
    @Test fun streamedBodiesMustFitAndCompleteTheRemainingSize() = runBlocking {
        for (body in listOf("d", "defg")) {
            val file = File.createTempFile("update", ".part")
            val client = OkHttpClient.Builder().addInterceptor { chain ->
                Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1).code(206).message("test")
                    .header("Content-Range", "bytes 3-5/6").body(object : ResponseBody() {
                        override fun contentType(): MediaType? = null
                        override fun contentLength() = -1L
                        override fun source(): okio.BufferedSource = okio.Buffer().writeUtf8(body)
                    }).build()
            }.build()
            try {
                file.writeText("abc")
                UpdateHttp("test", client).use { http ->
                    try { http.fetch(release.url, release, file) {}; fail("Invalid streamed length accepted") }
                    catch (_: IOException) {}
                }
                assertTrue(file.length() <= 6)
                assertTrue(file.readText().startsWith("abc"))
            } finally { file.delete(); client.dispatcher.executorService.shutdown(); client.connectionPool.evictAll() }
        }
    }
    private val digest = java.security.MessageDigest.getInstance("SHA-256").digest("abcdef".toByteArray())
        .joinToString("") { "%02x".format(it.toInt() and 255) }
    private val named = Release("0.4.5", 99999, "nezzel-0.4.5.apk", 6, "https://github.com/asset", digest, emptyList(), emptyList())
    /** Site answers [site] (code, Content-Disposition name or Location, body); GitHub answers 200 "abcdef". Returns (requests, file). */
    private fun siteRoute(code: Int, header: String?, body: String, seed: String = "") = runBlocking {
        val file = File.createTempFile("update", ".part")
        val requests = mutableListOf<String>()
        val client = OkHttpClient.Builder().followRedirects(false).addInterceptor { chain ->
            val url = chain.request().url.toString()
            requests += url + (chain.request().header("Range")?.let { " $it" } ?: "")
            val site = url == Release.SITE_APK
            Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1).code(if (site) code else 200).message("test")
                .apply { if (site && header != null) header(if (code == 302) "Location" else "Content-Disposition", header) }
                .body((if (site) body else "abcdef").toResponseBody()).build()
        }.build()
        try {
            file.writeText(seed)
            UpdateHttp("test", client).use { it.download(named, file) {} }
            requests to file.readText()
        } finally { file.delete(); client.dispatcher.executorService.shutdown(); client.connectionPool.evictAll() }
    }
    private val disposition = "attachment; filename=\"nezzel-0.4.5.apk\""
    @Test fun theApkComesFromTheSiteWhenItServesTheSameFile() =
        assertEquals(listOf(Release.SITE_APK) to "abcdef", siteRoute(200, disposition, "abcdef"))
    @Test fun aDifferentFileNameFromTheSiteWritesNothingAndFallsBackToGitHub() =
        assertEquals(listOf(Release.SITE_APK + " bytes=3-", "https://github.com/asset bytes=3-") to "abcdef",
            siteRoute(206, "attachment; filename=\"nezzel-0.4.6.apk\"", "def", seed = "abc"))
    @Test fun aWrongDigestFromTheSiteRestartsFromZeroOnGitHub() =
        assertEquals(listOf(Release.SITE_APK, "https://github.com/asset") to "abcdef", siteRoute(200, disposition, "zzzzzz"))
    @Test fun aSiteErrorFallsBackToGitHub() =
        assertEquals(listOf(Release.SITE_APK, "https://github.com/asset") to "abcdef", siteRoute(503, null, ""))
    @Test fun theSiteMayRedirectToGitHubButNotElsewhere() {
        assertEquals(listOf(Release.SITE_APK, "https://release-assets.githubusercontent.com/a") to "abcdef",
            siteRoute(302, "https://release-assets.githubusercontent.com/a", ""))
        assertEquals(listOf(Release.SITE_APK, "https://github.com/asset") to "abcdef", siteRoute(302, "https://foreign.invalid/a", ""))
    }
    private fun manifestRoute(siteLocation: String?) = runBlocking {
        val requests = mutableListOf<String>()
        val client = OkHttpClient.Builder().followRedirects(false).addInterceptor { chain ->
            val url = chain.request().url.toString()
            requests += url
            val location = when {
                url.startsWith("https://nezzel.hululsoft.mr/") -> siteLocation
                url == Release.MANIFEST_ASSET -> "https://release-assets.githubusercontent.com/manifest"
                else -> null
            }
            Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1).code(if (location != null) 302 else 200).message("test")
                .apply { if (location != null) header("Location", location) }.body("{}".toResponseBody()).build()
        }.build()
        try {
            UpdateHttp("test", client, versionCode = 412).use { http ->
                try { http.latestRelease() } catch (_: IOException) {}
            }
        } finally { client.dispatcher.executorService.shutdown(); client.connectionPool.evictAll() }
        requests
    }
    @Test fun manifestGoesThroughTheSiteVersionPathThenGitHub() {
        assertEquals(listOf("https://nezzel.hululsoft.mr/update/412", Release.MANIFEST_ASSET,
            "https://release-assets.githubusercontent.com/manifest", Release.API), manifestRoute(Release.MANIFEST_ASSET))
    }
    @Test fun siteRedirectAnywhereElseFallsBackToTheApiOnce() {
        assertEquals(listOf("https://nezzel.hululsoft.mr/update/412", Release.API),
            manifestRoute("https://release-assets.githubusercontent.com/other"))
    }
    @Test fun aBodyFromTheSiteIsNeverTakenAsTheManifest() {
        assertEquals(listOf("https://nezzel.hululsoft.mr/update/412", Release.API), manifestRoute(null))
    }
}
