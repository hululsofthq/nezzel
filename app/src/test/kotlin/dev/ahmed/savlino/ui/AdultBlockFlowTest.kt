package dev.ahmed.savlino.ui

import android.os.Looper
import androidx.lifecycle.SavedStateHandle
import dev.ahmed.savlino.domain.*
import dev.ahmed.savlino.engine.*
import dev.ahmed.savlino.engine.mediahttp.ShortLinkOutcome
import dev.ahmed.savlino.usage.UsageEvents
import dev.ahmed.savlino.usage.UsageKeys
import kotlinx.coroutines.*
import org.junit.After
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/** An adult site is refused before any network (list) or after the read (yt-dlp 18+ outside known platforms); one tapped report per sheet. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [29])
class AdultBlockFlowTest {
    private class Engine : EngineAdapter by FakeEngine() {
        val inspected = java.util.Collections.synchronizedList(mutableListOf<String>())
        var extractor: String? = "Generic"
        var age: Int? = 18
        override suspend fun installedVersion() = "2026.08.19"
        override suspend fun inspect(source: LinkRevision, operationId: String): InspectResult {
            inspected += source.link.rawUrl
            return InspectResult.Success(Inspection(source, "2026.08.19", listOf(Format("http", "mp4", true, true)),
                listOf(PresetChoice(Preset.BEST, "http")), title = "Clip", ageLimit = age, extractorKey = extractor))
        }
    }
    private class Usage : UsageEvents {
        val counts = mutableListOf<String>()
        val sites = mutableListOf<String?>()
        val failed = mutableListOf<String>()
        val tapped = mutableListOf<Triple<String, String, String?>>()
        override fun count(key: String) { counts += key }
        override fun site(link: String?) { sites += link }
        override fun failed(stage: String, code: String, link: String?, engineVersion: String?) { failed += code }
        override fun consentedFailure(stage: String, code: String, link: String?, engineVersion: String?) { tapped += Triple(stage, code, link) }
    }
    private val engine = Engine()
    private val images = FakeImages()
    private val usage = Usage()
    private val asked = mutableListOf<String>()
    private var nextId = 0
    private val vm = LinkViewModel(SavedStateHandle(), engine = engine, images = images, usage = usage,
        adultSites = { AdultSites.parse(sequenceOf("blocked-example.com")) },
        newOperationId = { "op-${++nextId}" }, previewDispatcher = Dispatchers.Unconfined, previewImage = ::testBitmap,
        currentEngineVersion = { "2026.08.19" },
        resolveShortLink = { link -> asked += link.rawUrl; ShortLinkOutcome.Unresolved })
    @After fun tearDown() { vm.dismissOptions(); pump() }

    private fun pump() = shadowOf(Looper.getMainLooper()).idle()
    private fun settle(done: () -> Boolean) = runBlocking { withTimeout(5000) { while (!done()) { pump(); delay(5) } }; pump() }
    private fun check(link: String) { vm.edit(link); vm.checkLink(); pump() }

    @Test fun aListedSiteIsRefusedBeforeAnyNetworkAndTheTapReportsOnceEvenWithTheSwitchOff() {
        check("https://www.blocked-example.com/v/1")
        val state = vm.optionsState as OptionsState.Error
        assertEquals(DownloadError.AdultBlocked, state.error)
        assertTrue(engine.inspected.isEmpty()); assertTrue(images.routes.isEmpty()); assertTrue(asked.isEmpty())
        assertEquals(1, usage.counts.count { it == UsageKeys.BLOCKED_ADULT })
        assertEquals(1, usage.sites.size)
        assertTrue(usage.failed.isEmpty()) // never counted as a failure
        vm.reportWrongAdult(); vm.reportWrongAdult()
        assertEquals(listOf(Triple("options", "AdultWrongList", "https://www.blocked-example.com/v/1")), usage.tapped)
        assertTrue(vm.adultReported)
    }

    @Test fun anAgeFlaggedGenericSiteIsRefusedAfterTheReadAndReportsAsYtdlp() {
        check("https://unlisted-example.org/v/1")
        settle { vm.optionsState is OptionsState.Error }
        assertEquals(OptionsState.Error(DownloadError.AdultBlocked, byAge = true), vm.optionsState)
        assertEquals(1, usage.counts.count { it == UsageKeys.BLOCKED_ADULT })
        assertTrue(usage.failed.isEmpty())
        vm.reportWrongAdult()
        assertEquals("AdultWrongYtdlp", usage.tapped.single().second)
    }

    @Test fun aKnownPlatformOrMissingFlagIsNotRefused() {
        engine.extractor = "Vimeo"
        check("https://vimeo.com/123456")
        settle { vm.optionsState is OptionsState.Ready }
        vm.dismissOptions(); pump()
        engine.extractor = "Generic"; engine.age = null
        check("https://unlisted-example.org/v/2")
        settle { vm.optionsState is OptionsState.Ready }
        assertTrue(usage.counts.none { it == UsageKeys.BLOCKED_ADULT })
    }
}
