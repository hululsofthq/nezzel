package dev.ahmed.savlino.update

import dev.ahmed.savlino.BuildConfig
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.CancellationException
import okhttp3.*
import okhttp3.HttpUrl.Companion.toHttpUrl
import java.io.ByteArrayOutputStream
import java.io.Closeable
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.net.Proxy
import java.util.concurrent.TimeUnit

internal open class UpdateHttp(private val version: String, private val calls: Call.Factory? = null,
                                private val versionCode: Int = BuildConfig.VERSION_CODE, private val count: Boolean = true) : Closeable {
    private val clientState = lazy { OkHttpClient.Builder().cookieJar(CookieJar.NO_COOKIES).cache(null)
        .authenticator(Authenticator.NONE).proxyAuthenticator(Authenticator.NONE).proxy(Proxy.NO_PROXY)
        .followRedirects(false).followSslRedirects(false).retryOnConnectionFailure(false)
        .connectTimeout(15, TimeUnit.SECONDS).readTimeout(15, TimeUnit.SECONDS).writeTimeout(15, TimeUnit.SECONDS)
        .addNetworkInterceptor { chain ->
            val response = chain.proceed(chain.request())
            // OkHttp can retry 503/Retry-After:0 even with connection retries off.
            if (response.code == 503) response.newBuilder().removeHeader("Retry-After").build() else response
        }.build() }
    private val client get() = clientState.value
    @Volatile private var active: Call? = null
    @Volatile private var closed = false
    private fun response(initial: String, json: Boolean, metadata: Boolean = false, offset: Long = 0): Response {
        var url = initial
        repeat(6) { hop ->
            if (closed || !UpdatePolicy.allowed(url)) throw IOException()
            val request = Request.Builder().url(url.toHttpUrl()).header("User-Agent", "Nezzel/$version")
                .header("Accept", if (json) "application/vnd.github+json" else "application/octet-stream")
                .header("Accept-Encoding", "identity").apply { if (offset > 0) header("Range", "bytes=$offset-") }.build()
            val call = (calls ?: client).newCall(request)
            if (metadata) call.timeout().timeout(15, TimeUnit.SECONDS)
            active = call
            if (closed) call.cancel()
            val response = call.execute()
            if (response.code in setOf(301, 302, 303, 307, 308)) {
                val next = response.header("Location")?.let { UpdatePolicy.redirect(url, it) }
                call.cancel(); response.close()
                url = next?.takeIf { hop < 5 } ?: throw IOException()
            } else {
                // The site's version path only counts and redirects: a body from it is never the manifest. Only its APK path serves a body.
                if (response.request.url.host == Release.SITE && (json || url != Release.SITE_APK) || (response.code != 200 &&!(offset > 0 && response.code == 206)) || response.header("Content-Encoding")?.let { it != "identity" } == true) {
                    call.cancel(); response.close(); throw IOException()
                }
                return response
            }
        }
        throw IOException()
    }
    // Only one release check a day takes the counting path; debug builds and JVM tests never do.
    open suspend fun manifest(): ByteArray =
        metadata(if (!count || calls == null && BuildConfig.DEBUG) Release.MANIFEST_ASSET else Release.manifest(versionCode), false, Release.MANIFEST_CAP)
    open suspend fun latest(): ByteArray = metadata(Release.API, true, Release.BODY_CAP)
    /** One preferred asset attempt, then one API fallback; cancellation never starts another request. */
    suspend fun latestRelease(): Triple<Release, ByteArray, String> {
        try {
            val bytes = manifest()
            val release = Release.parseManifest(bytes) ?: throw IOException()
            return Triple(release, bytes, "manifest")
        } catch (cancelled: CancellationException) { throw cancelled }
        catch (_: Exception) { /* An older release may not have the asset; try the API once. */ }
        currentCoroutineContext().ensureActive()
        val bytes = latest()
        return Triple(Release.parse(bytes) ?: throw IOException(), bytes, "api")
    }
    private suspend fun metadata(url: String, json: Boolean, cap: Int): ByteArray = response(url, json, metadata = true).use { response ->
        val length = response.body.contentLength()
        if (length > cap) { active?.cancel(); throw IOException() }
        val out = ByteArrayOutputStream()
        read(response, cap.toLong()) { bytes, count -> out.write(bytes, 0, count) }
        out.toByteArray()
    }
    /**
     * A fresh download tries our site first, into its own file that replaces [file] only once its name and sha256 match the
     * release; then the GitHub asset once. A partial [file] resumes on GitHub only, so site bytes never mix with it.
     * The caller still verifies digest and signers whatever the source.
     */
    open suspend fun download(release: Release, file: File, progress: (Long) -> Unit) {
        if (file.length() !in 1 until release.size) {
            val site = File(file.path + ".site")
            try {
                site.delete()
                fetch(Release.SITE_APK, release, site, progress)
                if (sha256(site).equals(release.digest, ignoreCase = true) && (!file.exists() || file.delete()) && site.renameTo(file)) return
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (failure: IOException) { if (noSpace(failure)) throw failure }
            finally { site.delete() }
            currentCoroutineContext().ensureActive()
        }
        fetch(release.url, release, file, progress)
    }
    private fun noSpace(failure: Throwable) = generateSequence(failure) { it.cause }.take(10).any {
        it is android.system.ErrnoException && it.errno == android.system.OsConstants.ENOSPC || it.message?.contains("ENOSPC") == true
    }
    internal suspend fun fetch(url: String, release: Release, file: File, progress: (Long) -> Unit) {
        val offset = file.length().takeIf { it in 1 until release.size } ?: 0L
        response(url, false, offset = offset).use { response ->
            // The site serves whatever release is newest: a different file name means a different APK, so nothing is written.
            if (url == Release.SITE_APK && response.header("Content-Disposition") != "attachment; filename=\"${release.name}\"") {
                active?.cancel(); throw IOException()
            }
            val append = response.code == 206
            if (append) {
                val range = Regex("bytes ([0-9]+)-([0-9]+)/([0-9]+)").matchEntire(response.header("Content-Range").orEmpty())
                val values = range?.groupValues?.drop(1)?.map { it.toLongOrNull() }
                if (values != listOf(offset, release.size - 1, release.size)) { active?.cancel(); throw IOException() }
            }
            val start = if (append) offset else 0L
            val remaining = release.size - start
            val length = response.body.contentLength()
            if (length >= 0 && length != remaining) { active?.cancel(); throw IOException() }
            FileOutputStream(file, append).use { out ->
                var copied = start
                progress(copied)
                read(response, remaining) { bytes, count -> out.write(bytes, 0, count); copied += count; progress(copied) }
                if (copied != release.size) throw IOException()
                out.fd.sync()
            }
        }
    }
    private fun sha256(file: File): String {
        val digest = java.security.MessageDigest.getInstance("SHA-256")
        file.inputStream().use { input -> val buffer = ByteArray(65536); while (true) { val n = input.read(buffer); if (n < 0) break; digest.update(buffer, 0, n) } }
        return digest.digest().joinToString("") { "%02x".format(it.toInt() and 255) }
    }

    private suspend fun read(response: Response, limit: Long, consume: (ByteArray, Int) -> Unit) {
        var total = 0L
        val buffer = ByteArray(8192)
        try {
            response.body.byteStream().use { stream ->
                while (true) {
                    currentCoroutineContext().ensureActive()
                    val count = stream.read(buffer, 0, minOf(buffer.size.toLong(), limit - total + 1).toInt())
                    if (count < 0) break
                    if (count.toLong() > limit - total) throw IOException()
                    total += count; consume(buffer, count)
                }
            }
        } catch (failure: Exception) { active?.cancel(); throw failure }
    }
    open override fun close() {
        closed = true; active?.cancel()
        if (clientState.isInitialized()) {
            client.dispatcher.cancelAll(); client.connectionPool.evictAll(); client.dispatcher.executorService.shutdown()
        }
    }
}
