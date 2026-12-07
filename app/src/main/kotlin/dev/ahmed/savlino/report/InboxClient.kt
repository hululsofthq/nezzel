package dev.ahmed.savlino.report

import dev.ahmed.savlino.BuildConfig
import java.io.IOException
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.Call
import okhttp3.CookieJar
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody

/** Outcome of one inbox POST: accepted (204), permanently refused by the server, or transient (try later). */
enum class PostResult { SENT, REFUSED, TRY_LATER }

/**
 * The private inbox on the site: one POST per report or daily usage ping, no retries,
 * cookies or redirects. Bodies and responses are never logged.
 */
class InboxClient(private val calls: Call.Factory? = null, private val version: String = BuildConfig.VERSION_NAME) {
    private val client by lazy {
        OkHttpClient.Builder().cookieJar(CookieJar.NO_COOKIES).cache(null)
            .followRedirects(false).followSslRedirects(false).retryOnConnectionFailure(false)
            .connectTimeout(15, TimeUnit.SECONDS).readTimeout(15, TimeUnit.SECONDS).writeTimeout(15, TimeUnit.SECONDS)
            .callTimeout(15, TimeUnit.SECONDS).build()
    }

    /** Only the inbox's 204 is [PostResult.SENT]; permanent 4xx rejections are [PostResult.REFUSED] and anything else is [PostResult.TRY_LATER]. */
    suspend fun post(path: String, json: String): PostResult = withContext(Dispatchers.IO) {
        require(path in PATHS)
        // Debug builds and JVM tests never reach the live inbox; only release builds count.
        if (calls == null && BuildConfig.DEBUG) return@withContext PostResult.TRY_LATER
        try {
            val request = Request.Builder().url(BASE + path).header("User-Agent", "Nezzel/$version")
                .post(json.toRequestBody(JSON)).build()
            (calls ?: client).newCall(request).execute().use {
                when (it.code) {
                    204 -> PostResult.SENT
                    in REFUSED_CODES -> PostResult.REFUSED
                    else -> PostResult.TRY_LATER
                }
            }
        } catch (cancelled: CancellationException) { throw cancelled }
        catch (_: IOException) { PostResult.TRY_LATER }
        catch (_: RuntimeException) { PostResult.TRY_LATER }
    }

    suspend fun send(report: Report): PostResult = post(REPORT, report.json())

    companion object {
        const val BASE = "https://nezzel.hululsoft.mr"
        const val REPORT = "/api/report"
        const val USAGE = "/api/usage"
        /** "Suggest an idea" (Settings); sent on the person's tap, whatever Help improve says. */
        const val IDEA = "/api/idea"
        private val PATHS = setOf(REPORT, USAGE, IDEA)
        private val REFUSED_CODES = setOf(400, 404, 413, 415, 422)
        private val JSON = "application/json; charset=utf-8".toMediaType()
    }
}
