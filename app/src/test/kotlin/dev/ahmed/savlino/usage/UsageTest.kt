package dev.ahmed.savlino.usage

import android.content.Context
import android.os.Build
import androidx.work.Configuration
import androidx.work.ListenableWorker
import androidx.work.Worker
import androidx.work.WorkerFactory
import androidx.work.WorkerParameters
import androidx.work.testing.TestListenableWorkerBuilder
import androidx.work.testing.WorkManagerTestInitHelper
import dev.ahmed.savlino.diagnostics.CrashMetadata
import dev.ahmed.savlino.diagnostics.CrashReportStore
import dev.ahmed.savlino.domain.Format
import dev.ahmed.savlino.jobs.NezzelApplication
import dev.ahmed.savlino.report.InboxClient
import dev.ahmed.savlino.report.PostResult
import dev.ahmed.savlino.report.Report
import java.io.File
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

class ConsentedWorkerApplication : NezzelApplication() {
    var reportsOverride: InboxClient? = null
    override val reports: InboxClient get() = reportsOverride ?: super.reports
    override fun onCreate() = Unit
}

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class UsageTest {
    private val context: Context = RuntimeEnvironment.getApplication()
    private var on = true
    private var answer = PostResult.SENT
    private var respond: ((path: String, json: String) -> PostResult)? = null
    /** When set, every POST waits on it: the switch can flip while a request is in flight. */
    private var gate: CompletableDeferred<PostResult>? = null
    private val posts = mutableListOf<Pair<String, String>>()
    private var clock = 1_000_000_000_000L
    private val crashDir = File(context.cacheDir, "usage-test-crash").apply { deleteRecursively() }
    private val crashStore = CrashReportStore(crashDir, CrashMetadata("0.5.0", 400, 35)) { clock }
    private val prefs = context.getSharedPreferences("usage-test", Context.MODE_PRIVATE).apply { edit().clear().commit() }
    private val usage = newUsage()
    private fun newUsage() = Usage(prefs, { on }, { path, json -> posts += path to json; gate?.await() ?: respond?.invoke(path, json) ?: answer }, CoroutineScope(Dispatchers.Unconfined),
        "0.5.0", 400, 35, { listOf("set.theme.dark", UsageKeys.brand("Samsung"), "sdk:35") }, object : Usage.Crashes {
            override fun pending() = crashStore.pending()
            override fun delete() = crashStore.deleteReports()
            override fun engineVersion() = "2026.10.01"
        }, now = { clock })
    private val link = "https://www.example.com/watch?v=abc123"

    private fun usagePosts() = posts.filter { it.first == InboxClient.USAGE }.map { JSONObject(it.second) }
    private fun counts(json: JSONObject) = json.getJSONObject("counts").let { c -> c.keys().asSequence().associateWith { c.getInt(it) } }

    @Test fun optingBackInKeepsTheSuccessfulUtcDayButClearsEverythingElse() = runBlocking {
        usage.sendDaily()
        usage.count(UsageKeys.PASTE)
        answer = PostResult.TRY_LATER
        usage.failed(Report.DOWNLOAD, "Failed", link, null)
        crashStore.record(Thread.currentThread(), IllegalStateException())
        on = false; usage.clear(); on = true
        assertEquals(setOf("usage_day"), prefs.all.keys)
        assertTrue(usage.queued().isEmpty())
        assertNull(crashStore.pending())
        answer = PostResult.SENT
        usage.sendDaily()
        assertEquals(1, usagePosts().size)
        clock = (clock / 86_400_000L + 1) * 86_400_000L
        usage.sendDaily()
        usage.sendDaily()
        assertEquals(2, usagePosts().size)
        assertFalse(counts(usagePosts().last()).containsKey(UsageKeys.PASTE))
    }

    @Test fun unsendableCrashIsDeletedAndQueuedFailuresStillFlush() = runBlocking {
        usage.sendDaily()
        answer = PostResult.TRY_LATER
        usage.failed(Report.DOWNLOAD, "Failed", link, null)
        val pending = usage.queued().single()
        crashStore.record(Thread.currentThread(), IllegalStateException())
        val crashFile = crashDir.listFiles()!!.single()
        crashFile.writeText("https://example.com/private crash message")
        assertNotNull(crashStore.pending())
        answer = PostResult.SENT; posts.clear()
        usage.sendDaily()
        assertFalse(crashFile.exists())
        assertNull(crashStore.pending())
        assertEquals(listOf(InboxClient.REPORT to pending), posts)
        assertTrue(usage.queued().isEmpty())
    }

    @Test fun countersResetOnlyAfterTheInboxAccepted() = runBlocking {
        usage.count(UsageKeys.SHARE); usage.count(UsageKeys.SHARE); usage.site(link)
        answer = PostResult.TRY_LATER
        usage.sendDaily()
        assertEquals(mapOf(UsageKeys.SHARE to 2, "site:example.com" to 1, "active" to 1, "set.theme.dark" to 1,
            "brand:samsung" to 1, "sdk:35" to 1), counts(usagePosts().single()))
        answer = PostResult.SENT
        usage.sendDaily()
        assertEquals(2, counts(usagePosts()[1])[UsageKeys.SHARE]) // Kept after the failed POST.
        posts.clear()
        clock += 86_400_000L
        usage.sendDaily()
        assertEquals(setOf("active", "set.theme.dark", "brand:samsung", "sdk:35"), counts(usagePosts().single()).keys)
    }

    @Test fun payloadCarriesNoIdNoModelAndNoLink() = runBlocking {
        usage.site(link); usage.count(UsageKeys.OPEN)
        usage.sendDaily()
        val body = posts.single { it.first == InboxClient.USAGE }.second
        val json = JSONObject(body)
        assertEquals(setOf("app_version", "counts"), json.keys().asSequence().toSet())
        assertEquals(400, json.getInt("app_version"))
        assertFalse(body.contains("watch") || body.contains("abc123"))
        assertFalse(Build.MODEL.isNotBlank() && body.contains(Build.MODEL, ignoreCase = true) && Build.MODEL.lowercase() != "robolectric")
        assertTrue(counts(json).keys.all(UsageKeys::allowed))
    }

    @Test fun switchedOffCountsNothingSendsNothingAndClearsEverything() = runBlocking {
        usage.count(UsageKeys.SHARE)
        crashStore.record(Thread.currentThread(), IllegalStateException())
        on = false
        usage.count(UsageKeys.PASTE)
        usage.failed(Report.DOWNLOAD, "Failed", link, null)
        usage.sendDaily()
        assertTrue(posts.isEmpty())
        assertTrue(prefs.all.isEmpty())
        assertNull(crashStore.pending())
    }

    @Test fun crashIsSentOnceThenItsFileIsDeleted() = runBlocking {
        crashStore.record(Thread.currentThread(), IllegalStateException())
        answer = PostResult.TRY_LATER
        usage.sendDaily()
        assertNotNull(crashStore.pending()) // Kept for the next day.
        answer = PostResult.SENT
        usage.sendDaily()
        val crash = posts.last { it.first == InboxClient.REPORT }.second.let(::JSONObject)
        assertEquals("crash", crash.getString("kind"))
        assertTrue(crash.getString("trace").contains("java.lang.IllegalStateException"))
        assertNull(crashStore.pending())
        assertTrue(crashDir.listFiles().orEmpty().isEmpty())
    }

    @Test fun failureIsPostedAtOnceAndQueuedForTheDailySendWhenThatFails() = runBlocking {
        usage.failed(Report.DOWNLOAD, "Failed", link, "2026.10.01")
        val sent = JSONObject(posts.single().second)
        assertEquals(InboxClient.REPORT, posts.single().first)
        assertEquals(link, sent.getString("link"))
        assertEquals("download", sent.getString("stage"))
        assertEquals("example.com", sent.getString("site"))
        assertTrue(usage.queued().isEmpty())
        answer = PostResult.TRY_LATER
        usage.failed(Report.OPTIONS, "Unsupported", link, null)
        assertEquals(1, usage.queued().size)
        answer = PostResult.SENT; posts.clear()
        usage.sendDaily()
        assertEquals("Unsupported", posts.filter { it.first == InboxClient.REPORT }.single().second.let(::JSONObject).getString("code"))
        assertTrue(usage.queued().isEmpty())
    }

    @Test fun aTappedReportIsSentOnceWhileTheSwitchIsOffAndWaitsOfflineForTheDailySend() = runBlocking {
        on = false
        usage.failed(Report.OPTIONS, "Failed", link, null)
        assertTrue(posts.isEmpty())
        usage.consentedFailure(Report.OPTIONS, "AdultWrongList", link, "2026.10.01")
        val sent = JSONObject(posts.single().second)
        assertEquals("AdultWrongList", sent.getString("code")); assertEquals("options", sent.getString("stage"))
        assertEquals(link, sent.getString("link")); assertEquals("failure", sent.getString("kind"))
        answer = PostResult.TRY_LATER; posts.clear()
        usage.consentedFailure(Report.OPTIONS, "AdultWrongYtdlp", link, null)
        usage.clear()
        answer = PostResult.SENT; posts.clear()
        usage.sendDaily()
        assertEquals(listOf("AdultWrongYtdlp"), posts.map { JSONObject(it.second).getString("code") })
        posts.clear()
        usage.sendDaily()
        assertTrue(posts.isEmpty())
    }

    @Test fun aQueuedTappedReportAsksForItsOwnSendAndTheOneShotSendsOnlyThat() = runBlocking {
        var asked = 0
        val tapped = Usage(prefs, { on }, { path, json -> posts += path to json; answer }, CoroutineScope(Dispatchers.Unconfined),
            "0.5.0", 400, 35, { emptyList() }, object : Usage.Crashes {
                override fun pending() = null; override fun delete() {}; override fun engineVersion() = null
            }, now = { clock }, onConsentedQueued = { asked++ })
        on = false; answer = PostResult.TRY_LATER
        tapped.consentedFailure(Report.OPTIONS, "AdultWrongList", link, null)
        assertEquals(1, asked)
        answer = PostResult.SENT; posts.clear()
        tapped.count(UsageKeys.PASTE)
        tapped.sendConsentedOnly()
        assertEquals(listOf(InboxClient.REPORT), posts.map { it.first })
        assertFalse(tapped.hasConsented())
    }

    @Test fun tappedReportsCountTowardTheDailyRunLimit() = runBlocking {
        repeat(5) { answer = PostResult.TRY_LATER; usage.consentedFailure(Report.OPTIONS, "AdultWrongList", "$link$it", null) }
        repeat(8) { usage.failed(Report.DOWNLOAD, "Failed", "$link$it", null) }
        answer = PostResult.SENT; posts.clear()
        usage.sendDaily()
        assertTrue("posts ${posts.size}", posts.size <= Usage.MAX_POSTS)
    }

    @Test fun atMostTwentyFailureReportsADay() = runBlocking {
        repeat(25) { usage.failed(Report.DOWNLOAD, "Failed", link, null) }
        assertEquals(Usage.MAX_REPORTS, posts.size)
        assertEquals(5, usage.queued().size) // The rest wait for tomorrow's send.
        clock += 86_400_000L; posts.clear()
        usage.sendDaily()
        assertEquals(5, posts.count { it.first == InboxClient.REPORT })
    }

    @Test fun optingBackInKeepsTheFailureReportCapUntilTheNextUtcDay() = runBlocking {
        usage.sendDaily()
        repeat(Usage.MAX_REPORTS) { usage.failed(Report.DOWNLOAD, "Failed", link, null) }
        assertEquals(20, posts.count { it.first == InboxClient.REPORT })
        usage.count(UsageKeys.PASTE)
        usage.failed(Report.DOWNLOAD, "Unsupported", link, null)
        crashStore.record(Thread.currentThread(), IllegalStateException())
        on = false; usage.clear()
        assertEquals(setOf("usage_day", "slot_day", "slots"), prefs.all.keys)
        assertTrue(usage.queued().isEmpty())
        assertNull(crashStore.pending())
        on = true
        val restarted = newUsage()
        posts.clear()
        restarted.failed(Report.DOWNLOAD, "Failed", link, null)
        restarted.sendDaily()
        assertTrue(posts.isEmpty())
        assertEquals(1, restarted.queued().size)
        clock = (clock / 86_400_000L + 1) * 86_400_000L
        restarted.sendDaily()
        assertEquals(1, posts.count { it.first == InboxClient.REPORT })
        assertTrue(restarted.queued().isEmpty())
        assertFalse(counts(usagePosts().single()).containsKey(UsageKeys.PASTE))
    }

    @Test fun simultaneousFailuresShareTheDailyReportBudget() = runBlocking {
        gate = CompletableDeferred()
        repeat(25) { usage.failed(Report.DOWNLOAD, "Failed", link, null) }
        gate!!.complete(PostResult.SENT)
        assertEquals(20, posts.count { it.first == InboxClient.REPORT })
        assertEquals(5, usage.queued().size)
    }

    @Test fun repeatedDailyWorkersSendOneSnapshotAndKeepLaterCountsForTomorrow() = runBlocking {
        usage.count(UsageKeys.SHARE)
        usage.sendDaily()
        usage.count(UsageKeys.PASTE)
        usage.sendDaily()
        assertEquals(1, usagePosts().size)
        clock += 86_400_000L
        usage.sendDaily()
        assertEquals(2, usagePosts().size)
        assertEquals(1, counts(usagePosts().last())[UsageKeys.PASTE])
        assertFalse(counts(usagePosts().last()).containsKey(UsageKeys.SHARE))
    }

    @Test fun concurrentDailyWorkersDoNotDuplicateTheSnapshot() = runBlocking {
        gate = CompletableDeferred()
        val first = CoroutineScope(Dispatchers.Unconfined).launch { usage.sendDaily() }
        val second = CoroutineScope(Dispatchers.Unconfined).launch { usage.sendDaily() }
        gate!!.complete(PostResult.SENT)
        first.join(); second.join()
        assertEquals(1, usagePosts().size)
    }

    @Test fun restartingTheCollectorKeepsTheSuccessfulDailySnapshot() = runBlocking {
        usage.sendDaily()
        val restarted = newUsage()
        restarted.count(UsageKeys.PASTE)
        restarted.sendDaily()
        assertEquals(1, usagePosts().size)
        clock += 86_400_000L
        restarted.sendDaily()
        assertEquals(1, counts(usagePosts().last())[UsageKeys.PASTE])
    }

    @Test fun anOldCrashResponseCannotDeleteACrashAfterOptingBackIn() = runBlocking {
        usage.sendDaily()
        crashStore.record(Thread.currentThread(), IllegalStateException())
        gate = CompletableDeferred()
        val sending = CoroutineScope(Dispatchers.Unconfined).launch { usage.sendDaily() }
        on = false; usage.clear(); on = true
        crashStore.record(Thread.currentThread(), IllegalArgumentException())
        gate!!.complete(PostResult.SENT); sending.join()
        assertTrue(crashStore.pending()!!.contains("IllegalArgumentException"))
    }

    @Test fun laterSameDayRunFlushesOfflineReportsWithoutAnotherSnapshot() = runBlocking {
        usage.sendDaily()
        answer = PostResult.TRY_LATER
        usage.failed(Report.DOWNLOAD, "Failed", link, null)
        answer = PostResult.SENT; posts.clear()
        usage.sendDaily()
        assertTrue(usagePosts().isEmpty())
        assertEquals(1, posts.count { it.first == InboxClient.REPORT })
        assertTrue(usage.queued().isEmpty())
    }

    @Test fun optingBackInDoesNotLetAnOldSuccessfulReportRestoreItsSlot() = runBlocking {
        gate = CompletableDeferred()
        usage.failed(Report.DOWNLOAD, "Failed", link, null)
        on = false; usage.clear(); on = true
        gate!!.complete(PostResult.SENT)
        assertTrue(prefs.all.isEmpty())
    }

    @Test fun unsentCountsAndReportsAreDroppedAfterSevenDays() = runBlocking {
        answer = PostResult.TRY_LATER
        usage.count(UsageKeys.SHARE)
        usage.failed(Report.DOWNLOAD, "Failed", link, null)
        clock += Usage.MAX_AGE_MS + 1; posts.clear(); answer = PostResult.SENT
        usage.sendDaily()
        assertNull(counts(usagePosts().single())[UsageKeys.SHARE])
        assertTrue(posts.none { it.first == InboxClient.REPORT })
    }

    @Test fun allowlistAcceptsOnlyItsKeysAndPatterns() {
        assertTrue(UsageKeys.allowed("dl.finished.video.fhd"))
        assertTrue(UsageKeys.allowed("site:bbc.co.uk"))
        assertFalse(UsageKeys.allowed("site:https://example.com/x"))
        assertFalse(UsageKeys.allowed("site:" + "a".repeat(61) + ".com"))
        assertFalse(UsageKeys.allowed("sdk:035"))
        assertFalse(UsageKeys.allowed("brand:Samsung Galaxy"))
        assertFalse(UsageKeys.allowed("country:MR")) // Only the inbox adds the country.
        assertEquals("brand:samsung", UsageKeys.brand("Samsung"))
        assertEquals("brand:other", UsageKeys.brand(""))
        assertEquals("site:bbc.co.uk", UsageKeys.site("https://www.bbc.co.uk/news/1"))
        assertNull(UsageKeys.site("content://media/1"))
        usage.count("title:secret") // Dropped, never thrown on a download path.
        assertFalse(prefs.all.keys.any { it.contains("title") })
        val p1080 = Format("1", "mp4", hasVideo = true, hasAudio = true, width = 1920, height = 1080)
        assertEquals("dl.started.video.fhd", UsageKeys.download(UsageKeys.Download.STARTED, p1080))
        assertEquals("dl.failed.audio.mp3", UsageKeys.download(UsageKeys.Download.FAILED, Format("2", "mp3", false, true)))
        assertEquals("options.npe.t0-2", UsageKeys.options(UsageKeys.Path.NPE, 1_999))
        assertEquals("speed.s1m-5m", UsageKeys.speed(2_000_000.0))
        assertEquals("age.day0", UsageKeys.age(0)); assertEquals("age.d31up", UsageKeys.age(31))
        assertEquals("engine.fresh.bundled", UsageKeys.engineFresh(null)); assertEquals("engine.fresh.d8-30", UsageKeys.engineFresh(8))
        // Time until options per site: the domain only, never a path, query or whole link.
        assertEquals("opt:t2-5:example.com", UsageKeys.optionsSite("https://www.example.com/watch/v1?id=secret&t=9", 3_000))
        assertNull(UsageKeys.optionsSite(null, 3_000))
        assertNull(UsageKeys.optionsSite("content://media/1", 3_000))
        assertFalse(UsageKeys.allowed("opt:t2-5:example.com/watch"))
        assertFalse(UsageKeys.allowed("opt:t2-5:example.com?id=1"))
        assertFalse(UsageKeys.allowed("opt:t9:example.com"))
        assertTrue(UsageKeys.allowed(UsageKeys.FUNNEL_BATCH))
    }

    @Test fun pickComparesTheConfirmedRowWithNezzelsPick() {
        fun video(id: String, height: Int) = Format(id, "mp4", hasVideo = true, hasAudio = true, width = height * 16 / 9, height = height)
        val hd = video("hd", 720)
        assertEquals(UsageKeys.PICK_KEPT, UsageKeys.pick(hd, hd))
        assertEquals(UsageKeys.PICK_KEPT, UsageKeys.pick(hd, video("hd-other", 720)))
        assertEquals(UsageKeys.PICK_UP, UsageKeys.pick(hd, video("fhd", 1080)))
        assertEquals(UsageKeys.PICK_DOWN, UsageKeys.pick(hd, video("low", 360)))
        assertEquals(UsageKeys.PICK_AUDIO, UsageKeys.pick(hd, Format("a", "m4a", false, true)))
        assertNull(UsageKeys.pick(null, hd))
        assertNull(UsageKeys.pick(Format("a", "m4a", false, true), hd))
        listOf(UsageKeys.PICK_KEPT, UsageKeys.PICK_UP, UsageKeys.PICK_DOWN, UsageKeys.PICK_AUDIO).forEach { assertTrue(it, UsageKeys.allowed(it)) }
    }

    @Test fun phoneSnapshotUsesOnlyAllowedKeys() {
        val app = context as NezzelApplication
        val keys = PhoneSnapshot(app, app.preferences).keys()
        assertTrue(keys.toString(), keys.all(UsageKeys::allowed))
        assertTrue(keys.any { it.startsWith(UsageKeys.BRAND) } && keys.any { it.startsWith("age.") })
        assertTrue(keys.toString(), "engine.fresh.bundled" in keys)
    }

    @Test fun switchingOffInSettingsClearsCountersAndTheCrashFile() {
        val app = context as NezzelApplication
        app.usage.count(UsageKeys.SHARE)
        val crashes = dev.ahmed.savlino.diagnostics.CrashReports.store(app)
        crashes.record(Thread.currentThread(), IllegalStateException())
        app.chooseHelpImprove(false); settle(app)
        assertFalse(app.preferences.helpImprove)
        assertTrue(app.getSharedPreferences("usage", Context.MODE_PRIVATE).all.isEmpty())
        assertNull(crashes.pending())
        app.usage.count(UsageKeys.SHARE)
        assertTrue(app.getSharedPreferences("usage", Context.MODE_PRIVATE).all.isEmpty())
        app.chooseHelpImprove(true); settle(app)
    }

    private fun settle(app: NezzelApplication) = runBlocking { app.scope.coroutineContext[Job]!!.children.toList().forEach { it.join() } }

    @Test fun crashRecordedWhileOffIsNeverSentAfterSwitchingBackOn() {
        val app = context as NezzelApplication
        app.chooseHelpImprove(false); settle(app)
        val crashes = dev.ahmed.savlino.diagnostics.CrashReports.store(app)
        crashes.record(Thread.currentThread(), IllegalStateException())
        app.chooseHelpImprove(true); settle(app)
        assertNull(crashes.pending())
    }

    @Test fun switchingOffWhileAFailurePostIsInFlightKeepsNothing() = runBlocking {
        gate = CompletableDeferred()
        usage.failed(Report.DOWNLOAD, "Failed", link, null)
        on = false; usage.clear()
        gate!!.complete(PostResult.TRY_LATER)
        assertTrue(usage.queued().isEmpty())
        assertTrue(prefs.all.isEmpty())
    }

    @Test fun switchingOffDuringTheDailySendStopsItAndKeepsNothing() = runBlocking {
        usage.count(UsageKeys.SHARE)
        answer = PostResult.TRY_LATER; usage.failed(Report.DOWNLOAD, "Failed", link, null); answer = PostResult.SENT
        crashStore.record(Thread.currentThread(), IllegalStateException())
        gate = CompletableDeferred(); posts.clear()
        val run = CoroutineScope(Dispatchers.Unconfined).launch { usage.sendDaily() }
        assertEquals(listOf(InboxClient.USAGE), posts.map { it.first })
        on = false; usage.clear()
        gate!!.complete(PostResult.SENT); run.join()
        assertEquals(1, posts.size) // Neither the crash nor the queued report went out.
        assertTrue(prefs.all.isEmpty())
        assertNull(crashStore.pending())
    }

    @Test fun refusedPostsUseNoDailySlotAndADailyRunStaysUnderTheInboxLimit() = runBlocking {
        answer = PostResult.TRY_LATER
        repeat(Usage.MAX_REPORTS) { usage.failed(Report.DOWNLOAD, "Failed", link, null) }
        assertEquals(Usage.MAX_REPORTS, usage.queued().size)
        answer = PostResult.SENT; posts.clear()
        usage.failed(Report.DOWNLOAD, "Unsupported", link, null)
        assertEquals(1, posts.size) // The refused posts burned no slot.
        posts.clear()
        usage.sendDaily()
        assertEquals(Usage.MAX_POSTS, posts.size)
        assertEquals(Usage.MAX_REPORTS - (Usage.MAX_POSTS - 1), usage.queued().size)
        answer = PostResult.TRY_LATER; posts.clear()
        usage.sendDaily()
        assertEquals(1, posts.size) // Same-day usage is skipped; the first refused queued report ends the run.
    }

    @Test fun distinctSitesAreCappedBetweenSends() = runBlocking {
        repeat(Usage.MAX_SITES + 5) { usage.site("https://www.site$it.com/x") }
        usage.site("https://site0.com/y")
        usage.sendDaily()
        val sent = counts(usagePosts().single())
        assertEquals(Usage.MAX_SITES, sent.keys.count { it.startsWith(UsageKeys.SITE) })
        assertEquals(5, sent[UsageKeys.SITE_OTHER])
        assertEquals(2, sent["site:site0.com"])
    }

    @Test @Config(application = ConsentedWorkerApplication::class)
    fun consentedWorkerDrops400AndRetries503() = runBlocking {
        val app = context as ConsentedWorkerApplication
        WorkManagerTestInitHelper.initializeTestWorkManager(app, Configuration.Builder()
            .setWorkerFactory(object : WorkerFactory() {
                override fun createWorker(context: Context, name: String, params: WorkerParameters) =
                    object : Worker(context, params) { override fun doWork() = Result.success() }
            }).build())
        val code = AtomicInteger(503)
        val client = OkHttpClient.Builder().followRedirects(false).addInterceptor { chain ->
            Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1).code(code.get()).message("test")
                .body("".toResponseBody()).build()
        }.build()
        try {
            app.reportsOverride = InboxClient(client, "test")
            app.usageStore.consentedFailure(Report.OPTIONS, "AdultWrongList", link, null)
            withTimeout(5000) { app.scope.coroutineContext[Job]!!.children.toList().forEach { it.join() } }
            assertTrue(app.usageStore.hasConsented())
            val retryResult = withTimeout(5000) { TestListenableWorkerBuilder<ConsentedReportWorker>(app).build().doWork() }
            assertEquals(ListenableWorker.Result.retry(), retryResult)
            assertTrue(app.usageStore.hasConsented())
            code.set(400)
            val successResult = withTimeout(5000) { TestListenableWorkerBuilder<ConsentedReportWorker>(app).build().doWork() }
            // Refused: no more quick retries, but the tapped report waits for a fixed server.
            assertEquals(ListenableWorker.Result.success(), successResult)
            assertTrue(app.usageStore.hasConsented())
            code.set(204)
            assertEquals(ListenableWorker.Result.success(), withTimeout(5000) { TestListenableWorkerBuilder<ConsentedReportWorker>(app).build().doWork() })
            assertFalse(app.usageStore.hasConsented())
        } finally {
            app.scope.cancel()
            client.dispatcher.executorService.shutdown()
            client.connectionPool.evictAll()
            WorkManagerTestInitHelper.closeWorkDatabase()
        }
    }

    @Test fun refusedConsentedReportWaitsAndLaterOnesStillSend() = runBlocking {
        var asked = 0
        val tapped = Usage(prefs, { on }, { path, json -> posts += path to json; respond?.invoke(path, json) ?: answer },
            CoroutineScope(Dispatchers.Unconfined), "0.5.0", 400, 35, { emptyList() }, object : Usage.Crashes {
                override fun pending() = null; override fun delete() {}; override fun engineVersion() = null
            }, now = { clock }, onConsentedQueued = { asked++ })
        on = false
        answer = PostResult.REFUSED
        tapped.consentedFailure(Report.OPTIONS, "AdultWrongList", link, null)
        assertTrue(tapped.hasConsented())
        answer = PostResult.TRY_LATER
        tapped.consentedFailure(Report.OPTIONS, "AdultWrongYtdlp", "$link/2", null)
        posts.clear()
        respond = { _, json -> if (JSONObject(json).getString("code") == "AdultWrongList") PostResult.REFUSED else PostResult.SENT }
        // The refused one neither blocks the next nor asks for a quick retry, and it stays.
        assertFalse(tapped.sendConsentedOnly())
        assertEquals(listOf("AdultWrongList", "AdultWrongYtdlp"), posts.map { JSONObject(it.second).getString("code") })
        assertTrue(tapped.hasConsented())
        respond = { _, _ -> PostResult.SENT }
        assertFalse(tapped.sendConsentedOnly())
        assertFalse(tapped.hasConsented())
    }

    @Test fun queuedAutomaticFailureDropsOnRefusedAndKeepsOnTryLater() = runBlocking {
        usage.sendDaily()
        answer = PostResult.REFUSED
        usage.failed(Report.DOWNLOAD, "Failed", link, null)
        assertTrue(usage.queued().isEmpty())
        answer = PostResult.TRY_LATER
        usage.failed(Report.DOWNLOAD, "Failed", "$link/1", null)
        usage.failed(Report.OPTIONS, "Unsupported", "$link/2", null)
        assertEquals(2, usage.queued().size)
        posts.clear()
        usage.sendDaily()
        assertEquals(1, posts.size)
        assertEquals(2, usage.queued().size) // 503 / try-later keeps both queued.
        posts.clear()
        respond = { _, json -> if (JSONObject(json).getString("code") == "Failed") PostResult.REFUSED else PostResult.SENT }
        usage.sendDaily()
        assertEquals(listOf("Failed", "Unsupported"), posts.map { JSONObject(it.second).getString("code") })
        assertTrue(usage.queued().isEmpty())
        assertEquals(1, prefs.getInt("slots", 0)) // The refused report burned no daily slot.
    }

    @Test fun refusedCrashReportIsDeletedAndQueuedFailuresStillFlush() = runBlocking {
        usage.sendDaily()
        answer = PostResult.TRY_LATER
        usage.failed(Report.OPTIONS, "Unsupported", link, null)
        crashStore.record(Thread.currentThread(), IllegalStateException())
        posts.clear()
        respond = { _, json -> if (JSONObject(json).getString("kind") == "crash") PostResult.REFUSED else PostResult.SENT }
        usage.sendDaily()
        assertNull(crashStore.pending())
        assertEquals(listOf("crash", "failure"), posts.map { JSONObject(it.second).getString("kind") })
        assertTrue(usage.queued().isEmpty())
    }

    @Test fun anIdeaGoesOnTapWithTheSwitchOffWaitsOfflineIsSentOnceAndStopsAtFiveADay() = runBlocking {
        on = false; answer = PostResult.TRY_LATER
        assertTrue(usage.idea("{\"n\":0}"))
        assertEquals(listOf(InboxClient.IDEA), posts.map { it.first })
        assertTrue(usage.hasConsented())
        usage.clear()
        answer = PostResult.SENT; posts.clear()
        assertFalse(usage.sendConsentedOnly())
        assertEquals(listOf(InboxClient.IDEA to "{\"n\":0}"), posts)
        assertFalse(usage.hasConsented())
        posts.clear(); usage.sendConsentedOnly(); usage.sendDaily()
        assertTrue(posts.isEmpty())
        repeat(Usage.MAX_IDEAS - 1) { assertTrue(usage.idea("{\"n\":${it + 1}}")) }
        assertFalse(usage.idea("{}"))
        assertEquals(Usage.MAX_IDEAS - 1, posts.size)
        clock += 86_400_000L
        assertTrue(usage.idea("{}"))
    }

    @Test fun aRefusedIdeaWaitsSevenDaysAndIsTriedAtMostOnceADay() = runBlocking {
        on = false; answer = PostResult.REFUSED
        assertTrue(usage.idea("{\"n\":0}"))
        assertTrue(usage.hasConsented())
        posts.clear()
        repeat(3) { usage.sendConsentedOnly(); usage.sendDaily() }
        assertTrue(posts.isEmpty())
        clock += 86_400_000L
        repeat(3) { usage.sendConsentedOnly(); usage.sendDaily() }
        assertEquals(listOf(InboxClient.IDEA), posts.map { it.first })
        assertTrue(usage.hasConsented())
        clock += 7 * 86_400_000L; posts.clear()
        usage.sendConsentedOnly()
        assertTrue(posts.isEmpty())
        assertFalse(usage.hasConsented())
    }

    @Test fun theLastFailedSiteIsKeptAsItsNameOnlyEvenWithTheSwitchOff() {
        on = false
        assertNull(usage.lastFailedSite())
        usage.failed(Report.DOWNLOAD, "Failed", link, null)
        assertEquals("example.com", usage.lastFailedSite())
        assertTrue(posts.isEmpty())
    }
}
