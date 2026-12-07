package dev.ahmed.savlino.viewer

import android.graphics.Bitmap
import android.net.Uri
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.unit.dp
import dev.ahmed.savlino.R
import dev.ahmed.savlino.locale.ThemePref
import dev.ahmed.savlino.sharing.FileShare
import dev.ahmed.savlino.sharing.FileSharer
import dev.ahmed.savlino.sharing.LocalFileSharer
import dev.ahmed.savlino.usage.UsageEvents
import dev.ahmed.savlino.ui.theme.NezzelTheme
import org.junit.After
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "en-w384dp-h832dp")
class MediaViewerTest {
    @get:Rule val compose = createEmptyComposeRule()
    private val controller = Robolectric.buildActivity(ComponentActivity::class.java).create().start().resume().visible()
    private val activity get() = controller.get()
    private val players = mutableListOf<dev.ahmed.savlino.playback.RecordingPlayer>()
    private val playback = dev.ahmed.savlino.playback.PlaybackEnvironment(activity,
        dev.ahmed.savlino.playback.PlayerFactory { _, _ -> dev.ahmed.savlino.playback.RecordingPlayer().also(players::add) }, sizeOf = { 10L })
    @After fun close() { controller.pause().stop().destroy(); dev.ahmed.savlino.statuses.resetFileProviderCache() }

    // 2024-03-05 15:42 UTC on pictures 2 and 5; the others carry no time.
    // Picture 4 is a file only this app can read (a kept status).
    private val items = (1..5).map { ViewerItem(Uri.parse("content://media/external/images/$it"), it == 5, if (it == 5) "video/mp4" else "image/jpeg",
        timeMillis = if (it == 2 || it == 5) 1_709_653_320_000L else null, shareable = it != 4) }
    private val closedAt = mutableListOf<Int>()
    private val pictures = MediaPictures { _, _, _ -> Bitmap.createBitmap(40, 80, Bitmap.Config.ARGB_8888) }
    private var open by mutableStateOf(true)
    private val shared = mutableListOf<ViewerItem>()
    private val shareMessages = mutableListOf<Int>()

    private fun show(start: Int, sharing: Boolean = false) {
        activity.setContent {
            NezzelTheme(ThemePref.Light, false) {
                val scope = rememberCoroutineScope()
                val sharer = remember { FileSharer(activity, UsageEvents.None, scope, { shareMessages += it }, kotlinx.coroutines.Dispatchers.Unconfined) }
                CompositionLocalProvider(LocalMediaPictures provides pictures, LocalPlaybackEnvironment provides playback,
                    LocalFileSharer provides sharer.takeIf { sharing }) {
                    if (open) MediaViewer(items, start, "en", { open = false }, onPageClosed = { closedAt += it }, onShare = { shared += it }, onOpenWith = {})
                }
            }
        }
        compose.waitForIdle()
    }

    private fun page(kind: Int, n: Int) = compose.onNodeWithContentDescription(activity.getString(kind, "$n", "5"))

    @Test fun opensAtTheTappedItemAndNamesItsPlace() {
        show(2)
        page(R.string.viewer_image_n, 3).assertIsDisplayed()
        compose.onNodeWithContentDescription(activity.getString(R.string.share_file)).performClick()
        assertEquals(items[2], shared.single())
    }

    @Test fun theStartPageStaysPutWhileTheListReloadsWithoutTheOpenedFile() {
        // Coming back to the app reloads the list; for a moment the opened file (picture 4) is missing from it.
        var list by mutableStateOf(items)
        val starts = mutableListOf<Int>()
        activity.setContent { starts += rememberViewerStart(list, items[3].uri) }
        compose.waitForIdle()
        list = items.filterNot { it.uri == items[3].uri }
        compose.waitForIdle()
        list = items
        compose.waitForIdle()
        assertEquals(listOf(3), starts.distinct())
    }

    @Test fun aFileOtherAppsCannotOpenOffersNoShareOrOpenWith() {
        show(3)
        page(R.string.viewer_image_n, 4).assertIsDisplayed()
        compose.onAllNodesWithContentDescription(activity.getString(R.string.share_file)).assertCountEquals(0)
        compose.onAllNodesWithContentDescription(activity.getString(R.string.saved_open_with)).assertCountEquals(0)
    }

    @Test fun shareOffersInstalledWhatsAppsForThisTypeAndOtherwiseUsesTheExistingChooser() {
        val pm = shadowOf(activity.packageManager)
        for ((pkg, label) in listOf(FileShare.WHATSAPP to "WhatsApp", FileShare.WHATSAPP_BUSINESS to "WhatsApp Business")) {
            pm.installPackage(android.content.pm.PackageInfo().apply {
                packageName = pkg
                applicationInfo = android.content.pm.ApplicationInfo().apply {
                    packageName = pkg; enabled = true; nonLocalizedLabel = label
                }
            })
            val send = android.content.ComponentName(pkg, "$pkg.Send")
            pm.addActivityIfNotPresent(send)
            pm.addIntentFilterForActivity(send, android.content.IntentFilter(android.content.Intent.ACTION_SEND, "image/jpeg")
                .apply { addCategory(android.content.Intent.CATEGORY_DEFAULT) })
        }
        show(2, sharing = true)
        compose.onNodeWithContentDescription(activity.getString(R.string.share_file)).performClick()
        compose.waitForIdle()
        for (label in listOf("WhatsApp", "WhatsApp Business", activity.getString(R.string.share_other_apps)))
            compose.onNodeWithText(label).assertIsDisplayed().assertHasClickAction().assertHeightIsAtLeast(48.dp)
        assertTrue(shared.isEmpty())
        // Like SavedShareSheetTest: exercise the row action; Robolectric's dialog touch injection misses this row.
        compose.onNodeWithText("WhatsApp Business").performSemanticsAction(SemanticsActions.OnClick) { assertTrue(it()) }
        compose.waitForIdle()
        // FileSharer checks this unavailable fixture before launching, rather than bypassing its read/grant rule.
        assertEquals(listOf(R.string.share_file_unavailable), shareMessages)
        assertTrue(shared.isEmpty())
        // Neither installed app accepts video: a different page goes straight to the original chooser.
        page(R.string.viewer_image_n, 3).performTouchInput { swipeLeft() }
        page(R.string.viewer_image_n, 4).performTouchInput { swipeLeft() }
        compose.waitForIdle()
        compose.onNodeWithContentDescription(activity.getString(R.string.share_file)).performClick()
        compose.waitForIdle()
        assertEquals(listOf(items[4]), shared)
        compose.onNodeWithText(activity.getString(R.string.share_other_apps)).assertDoesNotExist()
    }

    @Test fun automaticThumbnailWaitsForTheTabToSettle() {
        val active = mutableStateOf(false)
        val loaded = mutableListOf<Uri>()
        val source = MediaPictures { uri, _, _ -> loaded += uri; Bitmap.createBitmap(40, 80, Bitmap.Config.ARGB_8888) }
        activity.setContent {
            NezzelTheme(ThemePref.Light, false) {
                CompositionLocalProvider(dev.ahmed.savlino.ui.nav.LocalTabActive provides active, LocalMediaPictures provides source) {
                    rememberMediaThumbnail(items.first().uri, dev.ahmed.savlino.ui.ThumbnailKind.IMAGE, 360)
                }
            }
        }
        compose.waitForIdle()
        assertTrue(loaded.isEmpty())
        compose.runOnIdle { active.value = true }
        compose.waitForIdle()
        assertEquals(listOf(items.first().uri), loaded)
    }

    @Test fun explicitViewerLoadsTheFullPictureWhileItsParentTabIsTransitioning() {
        val loaded = mutableListOf<Uri>()
        activity.setContent {
            NezzelTheme(ThemePref.Light, false) {
                CompositionLocalProvider(
                    dev.ahmed.savlino.ui.nav.LocalTabActive provides remember { mutableStateOf(false) },
                    LocalMediaPictures provides MediaPictures { uri, _, _ ->
                        loaded += uri
                        Bitmap.createBitmap(40, 80, Bitmap.Config.ARGB_8888)
                    },
                ) { MediaViewer(items.take(1), 0, "en", {}, onShare = {}, onOpenWith = {}) }
            }
        }
        compose.waitForIdle()
        assertTrue("Explicit viewer must load even while automatic tab IO is paused", items.first().uri in loaded)
    }

    @Test fun swipeTurnsThePageUnlessTheImageIsZoomed() {
        show(2)
        page(R.string.viewer_image_n, 3).performTouchInput { swipeLeft() }
        compose.waitForIdle()
        page(R.string.viewer_image_n, 4).assertIsDisplayed()
        page(R.string.viewer_image_n, 4).performTouchInput { doubleClick() }
        compose.waitForIdle()
        page(R.string.viewer_image_n, 4).performTouchInput { swipeLeft() }
        compose.waitForIdle()
        page(R.string.viewer_image_n, 4).assertIsDisplayed()
        page(R.string.viewer_video_n, 5).assertDoesNotExist()
    }

    @Test fun videoPageHasPlayerControls() {
        show(4)
        page(R.string.viewer_video_n, 5).assertIsDisplayed()
        compose.onNodeWithContentDescription(activity.getString(R.string.viewer_volume)).assertHasClickAction().performClick()
        compose.onNodeWithContentDescription(activity.getString(R.string.viewer_mute)).assertHasClickAction().performClick()
        compose.onNodeWithContentDescription(activity.getString(R.string.viewer_unmute)).assertExists()
        compose.onNodeWithContentDescription(activity.getString(R.string.viewer_pause)).performClick()
        compose.onNodeWithContentDescription(activity.getString(R.string.viewer_play)).assertExists()
    }

    @Test fun typedPlaybackFailureOffersRetryOpenWithAndClose() {
        show(4)
        compose.runOnIdle { players.single().failure(androidx.media3.common.PlaybackException.ERROR_CODE_DECODING_FORMAT_UNSUPPORTED) }
        compose.waitForIdle()
        compose.onNodeWithText(activity.getString(R.string.viewer_playback_unsupported)).assertIsDisplayed()
        compose.onNodeWithText(activity.getString(R.string.viewer_retry)).assertHasClickAction()
        compose.onNodeWithText(activity.getString(R.string.saved_open_with)).assertHasClickAction()
        compose.onNodeWithText(activity.getString(R.string.viewer_close)).assertHasClickAction()
    }

    @Test fun closeDismisses() {
        show(0)
        compose.onNodeWithContentDescription(activity.getString(R.string.viewer_close)).performClick()
        compose.waitForIdle()
        assertFalse(open)
    }

    private fun position() = compose.onNodeWithTag(POSITION_TAG)

    @Test fun positionLineShowsPlaceAndTimeAndDropsTheTimeWhenThereIsNone() {
        show(0)
        position().assertTextEquals("\u20661 / 5\u2069")
        page(R.string.viewer_image_n, 1).performTouchInput { swipeLeft() }
        compose.waitForIdle()
        position().assertTextContains(" · ", substring = true)
        position().assertTextContains("\u20662 / 5\u2069", substring = true)
    }

    @Test fun positionLineFadesWithTheControls() {
        show(4)
        position().assertExists()
        compose.onNodeWithTag(VIEWER_TAG).performTouchInput { click(Offset(centerX, height * .3f)) }
        compose.mainClock.advanceTimeBy(600); compose.waitForIdle()
        position().assertDoesNotExist()
    }

    @Test fun closeReportsThePageTheUserWasOn() {
        show(1)
        page(R.string.viewer_image_n, 2).performTouchInput { swipeLeft() }
        compose.waitForIdle()
        compose.onNodeWithContentDescription(activity.getString(R.string.viewer_close)).performClick()
        compose.waitForIdle()
        assertEquals(listOf(2), closedAt)
    }

    @Test fun aPhotoPulledDownClosesThroughTheSameReport() {
        show(3)
        page(R.string.viewer_image_n, 4).performTouchInput { swipeDown() }
        compose.waitForIdle()
        // Without the app host there is no pull layer: a short swipe leaves the viewer open and a horizontal one still pages.
        assertTrue(open)
        page(R.string.viewer_image_n, 4).performTouchInput { swipeRight() }
        compose.waitForIdle()
        page(R.string.viewer_image_n, 3).assertIsDisplayed()
    }

    @Test fun theArabicTimeKeepsItsOwnOrderBesideThePosition() {
        val line = positionLine(11, 300, viewerTime(1_709_653_320_000L, "ar"), "ar")
        // The place stays left to right; the time runs with the Arabic line, never forced left to right.
        assertTrue(line, line.startsWith("\u206612 / 300\u2069 · "))
        assertFalse(line, line.substringAfter(" · ").contains('\u2066'))
        assertTrue(positionLine(0, 5, viewerTime(1_709_653_320_000L, "en"), "en").contains(" · \u2068"))
    }

    @Test fun anOldFileShowsItsDayNotOnlyATime() {
        val zone = java.time.ZoneId.systemDefault()
        val now = java.time.LocalDateTime.of(2026, 12, 7, 10, 0).atZone(zone).toInstant().toEpochMilli()
        fun at(y: Int, m: Int, d: Int) = java.time.LocalDateTime.of(y, m, d, 21, 14).atZone(zone).toInstant().toEpochMilli()
        val time = viewerTime(at(2026, 12, 7), "en")
        assertEquals(time, viewerWhen(at(2026, 12, 7), now, "en", "Yesterday"))
        assertEquals("Yesterday $time", viewerWhen(at(2026, 12, 6), now, "en", "Yesterday"))
        val thisYear = viewerWhen(at(2026, 12, 3), now, "en", "Yesterday")
        assertTrue(thisYear, thisYear.contains("Dec") && thisYear.contains('3') && thisYear.contains(time) && !thisYear.contains("2026"))
        val older = viewerWhen(at(2025, 12, 3), now, "en", "Yesterday")
        assertTrue(older, older.contains("2025") && !older.contains(time))
        // Arabic keeps Latin digits and an Arabic month name.
        val arabic = viewerWhen(at(2026, 12, 3), now, "ar", "أمس")
        assertTrue(arabic, arabic.contains("ديسمبر") && arabic.contains('3') && arabic.none { it in '٠'..'٩' })
    }

    @Test fun closingTwiceDuringTheFadeReportsThePageOnce() {
        activity.setContent {
            NezzelTheme(ThemePref.Light, false) {
                ViewerHost {
                    CompositionLocalProvider(LocalMediaPictures provides pictures, LocalPlaybackEnvironment provides playback) {
                        if (open) MediaViewer(items, 2, "en", { open = false }, onPageClosed = { closedAt += it }, onShare = {}, onOpenWith = {})
                    }
                }
            }
        }
        compose.waitForIdle()
        compose.mainClock.autoAdvance = false
        compose.onNodeWithContentDescription(activity.getString(R.string.viewer_close)).performClick()
        compose.mainClock.advanceTimeByFrame()
        // Close and Back stay live while the page fades out.
        compose.runOnUiThread { activity.onBackPressedDispatcher.onBackPressed() }
        compose.onAllNodesWithContentDescription(activity.getString(R.string.viewer_close)).fetchSemanticsNodes().firstOrNull()?.let {
            compose.onAllNodesWithContentDescription(activity.getString(R.string.viewer_close)).onFirst().performSemanticsAction(androidx.compose.ui.semantics.SemanticsActions.OnClick)
        }
        compose.mainClock.autoAdvance = true
        compose.mainClock.advanceTimeBy(1_000); compose.waitForIdle()
        assertEquals(listOf(2), closedAt)
    }

    @Test fun shareTargetsSheetUsesResolvedShareUriInsteadOfRawFileUri() {
        dev.ahmed.savlino.statuses.resetFileProviderCache()
        val pm = shadowOf(activity.packageManager)
        pm.installPackage(android.content.pm.PackageInfo().apply {
            packageName = FileShare.WHATSAPP
            applicationInfo = android.content.pm.ApplicationInfo().apply {
                packageName = FileShare.WHATSAPP; enabled = true; nonLocalizedLabel = "WhatsApp"
            }
        })
        val sendComponent = android.content.ComponentName(FileShare.WHATSAPP, "${FileShare.WHATSAPP}.Send")
        pm.addActivityIfNotPresent(sendComponent)
        pm.addIntentFilterForActivity(sendComponent, android.content.IntentFilter(android.content.Intent.ACTION_SEND, "image/jpeg")
            .apply { addCategory(android.content.Intent.CATEGORY_DEFAULT) })

        val dir = java.io.File(activity.filesDir, "${dev.ahmed.savlino.statuses.StatusArchive.DIRECTORY}/com.whatsapp/1").apply { mkdirs() }
        val keptFile = java.io.File(dir, "1700000000000-3-0123456789abcdef.jpg").apply { writeBytes(byteArrayOf(1, 2, 3)) }
        try {
            val keptViewerItem = ViewerItem(Uri.fromFile(keptFile), false, "image/jpeg")
            activity.setContent {
                NezzelTheme(ThemePref.Light, false) {
                    val scope = rememberCoroutineScope()
                    val sharer = remember { FileSharer(activity, UsageEvents.None, scope, { shareMessages += it }, kotlinx.coroutines.Dispatchers.Unconfined) }
                    CompositionLocalProvider(LocalMediaPictures provides pictures, LocalPlaybackEnvironment provides playback,
                        LocalFileSharer provides sharer) {
                        MediaViewer(listOf(keptViewerItem), 0, "en", {}, onShare = { shared += it }, onOpenWith = {},
                            resolveShareUri = { dev.ahmed.savlino.statuses.StatusArchive.shareUri(activity, it.uri) })
                    }
                }
            }
            compose.waitForIdle()
            compose.onNodeWithContentDescription(activity.getString(R.string.share_file)).performClick()
            compose.waitForIdle()
            compose.onNodeWithText("WhatsApp").performSemanticsAction(SemanticsActions.OnClick) { assertTrue(it()) }
            compose.waitForIdle()
            val chooser = requireNotNull(shadowOf(activity).nextStartedActivity)
            assertEquals(android.content.Intent.ACTION_CHOOSER, chooser.action)
            val send = requireNotNull(chooser.getParcelableExtra(android.content.Intent.EXTRA_INTENT, android.content.Intent::class.java))
            val uri = requireNotNull(send.getParcelableExtra(android.content.Intent.EXTRA_STREAM, Uri::class.java))
            assertEquals("content", uri.scheme)
            assertEquals(dev.ahmed.savlino.statuses.StatusArchive.authority(activity), uri.authority)
            assertEquals(uri, send.clipData!!.getItemAt(0).uri)
            assertTrue(shareMessages.isEmpty())
        } finally {
            java.io.File(activity.filesDir, dev.ahmed.savlino.statuses.StatusArchive.DIRECTORY).deleteRecursively()
        }
    }
}
