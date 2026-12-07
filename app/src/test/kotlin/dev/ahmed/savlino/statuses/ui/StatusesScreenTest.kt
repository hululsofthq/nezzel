package dev.ahmed.savlino.statuses.ui

import android.content.Intent
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.saveable.LocalSaveableStateRegistry
import androidx.compose.runtime.saveable.SaveableStateRegistry
import androidx.compose.ui.unit.dp
import dev.ahmed.savlino.R
import dev.ahmed.savlino.locale.ThemePref
import dev.ahmed.savlino.statuses.FakeStatusLibrary
import dev.ahmed.savlino.statuses.FakeStatusLibrary.Companion.APP
import dev.ahmed.savlino.statuses.FakeStatusLibrary.Companion.BUSINESS
import dev.ahmed.savlino.statuses.FakeStatusLibrary.Companion.MAIN
import dev.ahmed.savlino.statuses.FakeStatusLibrary.Companion.SECOND
import dev.ahmed.savlino.statuses.FakeStatusLibrary.Companion.item
import dev.ahmed.savlino.statuses.FakeStatusLibrary.Companion.mixed
import dev.ahmed.savlino.statuses.FakeStatusLibrary.Companion.ready
import dev.ahmed.savlino.statuses.StatusAccess
import dev.ahmed.savlino.statuses.StatusLibrary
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
class StatusesScreenTest {
    @get:Rule val compose = createEmptyComposeRule()
    private val controller = Robolectric.buildActivity(ComponentActivity::class.java).create().start().resume().visible()
    private val activity get() = controller.get()
    private fun s(id: Int) = activity.getString(id)
    @After fun close() { controller.pause().stop().destroy(); dev.ahmed.savlino.statuses.resetFileProviderCache() }

    private val media = FakeStatusMedia()
    private fun show(library: StatusLibrary?, duplicates: StatusDuplicateFinder = fixedDuplicates(emptyList()), kept: KeptStatuses? = null) {
        activity.setContent {
            NezzelTheme(ThemePref.Light, false) {
                dev.ahmed.savlino.viewer.ViewerHost { CompositionLocalProvider(LocalStatusMedia provides media, LocalStatusFacts provides FakeStatusFacts(),
                    LocalStatusDuplicates provides duplicates, LocalKeptStatuses provides kept,
                    // Collection covers: synthetic too, never a real decode.
                    dev.ahmed.savlino.viewer.LocalMediaPictures provides dev.ahmed.savlino.viewer.MediaPictures { _, _, _ -> null }) { StatusesScreen(library, "en") } }
            }
        }
        compose.waitForIdle()
    }

    private fun viewerSave() = hasText(s(R.string.statuses_save)) and hasClickAction() and hasAnyAncestor(viewer())
    /** The corner Save buttons: silent for TalkBack (the tile carries Save as an action), so found by tag. */
    private fun gridSaves() = hasTestTag("status-save") and !hasAnyAncestor(viewer())
    private fun viewer() = hasTestTag(dev.ahmed.savlino.viewer.VIEWER_TAG)
    /** The New chip with its count (the count is its own bidi-isolated text). */
    private fun newChip(count: Int) = hasText(s(R.string.statuses_new)) and hasText("\u2066$count\u2069") and hasClickAction()
    private fun tiles(kind: Int) = compose.onAllNodes(hasContentDescription(s(kind), substring = true) and hasClickAction())

    @Test fun grantScreenShowsFoundAppsOneButtonAndOpensThePicker() {
        show(FakeStatusLibrary(StatusAccess.NeedsGrant(listOf(APP, BUSINESS))))
        compose.onNodeWithText(s(R.string.statuses_intro_title)).assertIsDisplayed()
        compose.onNodeWithText(APP.label).assertExists()
        compose.onNodeWithText(BUSINESS.label).assertExists()
        compose.onNodeWithText(s(R.string.statuses_intro_body)).assertExists()
        compose.onNodeWithText(s(R.string.statuses_grant_hint)).assertExists()
        compose.onAllNodes(hasText(s(R.string.statuses_grant)) and hasClickAction()).assertCountEquals(1)
        compose.onNodeWithText(s(R.string.statuses_grant)).performScrollTo().assertHeightIsAtLeast(48.dp).performClick()
        assertEquals(Intent.ACTION_OPEN_DOCUMENT_TREE, shadowOf(activity).nextStartedActivityForResult.intent.action)
    }

    @Test fun accessLostSaysSoAndOffersTheGrantAgain() {
        show(FakeStatusLibrary(StatusAccess.AccessLost(listOf(APP))))
        compose.onNodeWithText(s(R.string.statuses_access_lost)).assertExists()
        compose.onNodeWithText(s(R.string.statuses_grant)).assertExists()
    }

    @Test fun notInstalledHasNoGrantButton() {
        show(FakeStatusLibrary(StatusAccess.NotInstalled))
        compose.onNodeWithText(s(R.string.statuses_not_installed)).assertIsDisplayed()
        compose.onNodeWithText(s(R.string.statuses_grant)).assertDoesNotExist()
    }

    @Test fun unwiredLibraryShowsOnlyTheExplainer() {
        show(null)
        compose.onNodeWithText(s(R.string.statuses_intro_title)).assertIsDisplayed()
        compose.onNodeWithText(s(R.string.statuses_grant)).assertDoesNotExist()
    }

    @Test fun emptyGrantSaysHowToGetStatuses() {
        show(FakeStatusLibrary(ready(emptyList(), emptyList())))
        compose.onNodeWithText(s(R.string.statuses_empty)).assertIsDisplayed()
        compose.onNodeWithText(s(R.string.statuses_open_whatsapp)).assertHeightIsAtLeast(48.dp)
    }

    @Test fun gridMarksNewSavedAndDurationForTalkBack() {
        // An earlier visit showed up to the fourth status: the three above it are new to Nezzel.
        dev.ahmed.savlino.locale.AppPreferences(activity).statusVisits.markSeen(FakeStatusLibrary.MAIN, item(4, false).lastModifiedMillis!!)
        show(FakeStatusLibrary(ready()))
        compose.onNode(newChip(3)).assertExists()
        tiles(R.string.statuses_video).assertCountEquals(5)
        tiles(R.string.statuses_photo).assertCountEquals(4)
        compose.onAllNodes(hasContentDescription(s(R.string.statuses_saved), substring = true)).assertCountEquals(3)
        compose.onAllNodes(hasContentDescription("0:15", substring = true)).onFirst().assertExists()
        listOf(R.string.statuses_filter_all, R.string.statuses_filter_photos, R.string.statuses_filter_videos, R.string.statuses_hide_done)
            .forEach { val touch = compose.onNode(hasText(s(it)) and hasClickAction()).fetchSemanticsNode().touchBoundsInRoot
                assertTrue(touch.height >= 48 * activity.resources.displayMetrics.density - 1) }
        compose.onNodeWithText(s(R.string.statuses_filter_photos)).performClick()
        tiles(R.string.statuses_video).assertCountEquals(0)
    }

    @Test fun leavingNezzelForWhatsAppAndComingBackStartsANewVisit() {
        val library = FakeStatusLibrary(ready((2..5).map { item(it, false) }))
        show(library)
        compose.onAllNodes(hasText(s(R.string.statuses_new)) and hasClickAction()).assertCountEquals(0)
        // The owner switches to WhatsApp (Nezzel stops), a newer status arrives, then Nezzel comes back.
        controller.pause().stop()
        library.access = ready((1..5).map { item(it, false) })
        controller.start().resume()
        compose.waitForIdle()
        compose.onNode(newChip(1)).assertExists()
    }

    @Test fun onlyPhotosHideTheFiltersAndOneAccountHidesAccountChips() {
        show(FakeStatusLibrary(ready(listOf(item(1, false), item(2, false)))))
        compose.onNodeWithText(s(R.string.statuses_filter_all)).assertDoesNotExist()
        compose.onNodeWithText(activity.getString(R.string.statuses_account_n, "1")).assertDoesNotExist()
    }

    @Test fun twoAccountsShowCardsThatOpenTheirGridAndBackReturns() {
        show(FakeStatusLibrary(ready(listOf(item(1, false, source = MAIN), item(2, true, source = SECOND), item(3, true, source = SECOND)))))
        tiles(R.string.statuses_photo).assertCountEquals(0)
        val second = compose.onNode(hasContentDescription(activity.getString(R.string.statuses_account_n, "2"), substring = true) and hasClickAction())
        assertTrue(second.fetchSemanticsNode().touchBoundsInRoot.height >= 48 * activity.resources.displayMetrics.density - 1)
        media.thumbnails.clear()
        second.performClick()
        compose.waitForIdle()
        assertTrue("the opened account's tiles load their thumbnails", media.thumbnails.any { it.source == SECOND })
        // A loaded value lands in the lazy tiles too: the duration joins the tile's description.
        compose.onAllNodes(hasContentDescription("0:30", substring = true)).onFirst().assertExists()
        tiles(R.string.statuses_photo).assertCountEquals(0)
        tiles(R.string.statuses_video).assertCountEquals(2)
        compose.onNodeWithContentDescription(s(R.string.back)).performClick()
        tiles(R.string.statuses_video).assertCountEquals(0)
        compose.onNode(hasContentDescription(activity.getString(R.string.statuses_account_n, "1"), substring = true) and hasClickAction()).performClick()
        tiles(R.string.statuses_photo).assertCountEquals(1)
    }

    @Test fun aSecondAccountBesideAnotherAppStillSaysAccount2() {
        // Account 1 of WhatsApp has no statuses, so its folder is not listed; the card must not pass for account 1
        show(FakeStatusLibrary(ready(listOf(item(1, false, source = SECOND), item(2, true, source = FakeStatusLibrary.THIRD)), apps = listOf(APP, BUSINESS))))
        compose.onNode(hasContentDescription(activity.getString(R.string.statuses_account_n, "2"), substring = true) and hasClickAction()).assertExists()
    }

    @Test fun aQuickReturnToTheTabNeitherRescansNorReloadsThumbnails() {
        // Numbers no other test uses: the app's thumbnail cache outlives one test, and a cached tile is never decoded again.
        val library = FakeStatusLibrary(ready(listOf(item(201, false), item(202, true))))
        var route by mutableStateOf("Statuses")
        activity.setContent {
            NezzelTheme(ThemePref.Light, false) {
                CompositionLocalProvider(LocalStatusMedia provides media, LocalStatusFacts provides FakeStatusFacts()) {
                    dev.ahmed.savlino.ui.nav.TabContent(route) { if (it == "Statuses") StatusesScreen(library, "en") else androidx.compose.material3.Text(it) }
                }
            }
        }
        compose.waitForIdle()
        compose.waitUntil(5000) { library.loads == 1 && media.thumbnails.size == 2 }
        for (away in listOf("Home", "Downloads", "Settings")) {
            compose.runOnIdle { route = away }
            compose.waitForIdle()
            compose.runOnIdle { route = "Statuses" }
            compose.waitForIdle()
            tiles(R.string.statuses_photo).assertCountEquals(1)
        }
        assertEquals("no rescan on a quick return", 1, library.loads)
        assertEquals("no thumbnail decoded again", 2, media.thumbnails.size)
    }

    @Test fun anOpenedAccountSurvivesRecreation() {
        val library = FakeStatusLibrary(ready(listOf(item(1, false, source = MAIN), item(2, true, source = SECOND), item(3, true, source = SECOND))))
        // A hand-made saved-state round trip: drop the screen, keep only what it saved, then compose it again
        var registry by mutableStateOf(SaveableStateRegistry(null) { true })
        var shown by mutableStateOf(true)
        activity.setContent {
            if (shown) CompositionLocalProvider(LocalSaveableStateRegistry provides registry) {
                NezzelTheme(ThemePref.Light, false) {
                    dev.ahmed.savlino.viewer.ViewerHost { CompositionLocalProvider(LocalStatusMedia provides media, LocalStatusFacts provides FakeStatusFacts()) { StatusesScreen(library, "en") } }
                }
            }
        }
        compose.waitForIdle()
        compose.onNode(hasContentDescription(activity.getString(R.string.statuses_account_n, "2"), substring = true) and hasClickAction()).performClick()
        tiles(R.string.statuses_video).assertCountEquals(2)
        val saved = registry.performSave()
        shown = false; compose.waitForIdle()
        registry = SaveableStateRegistry(saved) { true }
        shown = true; compose.waitForIdle()
        tiles(R.string.statuses_video).assertCountEquals(2)
        tiles(R.string.statuses_photo).assertCountEquals(0)
    }

    @Test fun twoAppsNameTheCardsByTheAppLabel() {
        show(FakeStatusLibrary(ready(listOf(item(1, false, source = MAIN), item(2, true, source = FakeStatusLibrary.THIRD)), apps = listOf(APP, BUSINESS))))
        compose.onNode(hasContentDescription(BUSINESS.label, substring = true) and hasClickAction()).assertExists()
        compose.onNode(hasContentDescription(activity.getString(R.string.statuses_account_n, "1"), substring = true)).assertDoesNotExist()
    }

    @Test fun selectedSizeIsExactAndDisappearsWhenAnySizeIsUnknown() {
        val library = FakeStatusLibrary(ready(listOf(item(1, false).copy(sizeBytes = 2_000_000),
            item(2, false).copy(sizeBytes = 3_000_000), item(3, false).copy(sizeBytes = null),
            item(4, false).copy(sizeBytes = 0))))
        show(library)
        tiles(R.string.statuses_photo).onFirst().performTouchInput { longClick() }
        tiles(R.string.statuses_photo)[1].performClick()
        compose.onNodeWithText("Save 2 · \u20665\u00a0MB\u2069").assertIsEnabled().assertHeightIsAtLeast(48.dp)
        tiles(R.string.statuses_photo)[2].performClick()
        compose.onNodeWithText("Save 3").assertIsEnabled()
        tiles(R.string.statuses_photo)[2].performClick()
        tiles(R.string.statuses_photo)[3].performClick()
        compose.onNodeWithText("Save 3").assertIsEnabled().performClick()
        compose.waitForIdle()
        assertEquals(listOf(1, 2, 4).map { "status-$it" }, library.saved.map { it.uri.lastPathSegment })
    }

    @Test fun longPressSelectsAndSaveNSavesTheSelection() {
        val library = FakeStatusLibrary(ready())
        show(library)
        tiles(R.string.statuses_video).onFirst().performTouchInput { longClick() }
        compose.onNodeWithText(activity.resources.getQuantityString(R.plurals.statuses_selected, 1, "1")).assertExists()
        tiles(R.string.statuses_photo).onFirst().performClick()
        compose.onNodeWithText(activity.resources.getQuantityString(R.plurals.statuses_save_n, 2, "2"), substring = true)
            .assertHeightIsAtLeast(48.dp).performClick()
        compose.waitForIdle()
        assertEquals(2, library.saved.size)
        compose.onNodeWithText(activity.resources.getQuantityString(R.plurals.statuses_saved_n, 2, "2")).assertExists()
        compose.onNodeWithText(s(R.string.saved_selection_close)).assertDoesNotExist()
    }

    @Test fun closingOrSavingInTheViewerStaysInTheOpenedAccount() {
        val library = FakeStatusLibrary(ready(listOf(item(1, false, source = MAIN), item(2, true, source = SECOND), item(3, true, source = SECOND))))
        show(library)
        compose.onNode(hasContentDescription(activity.getString(R.string.statuses_account_n, "2"), substring = true) and hasClickAction()).performClick()
        compose.waitForIdle()
        tiles(R.string.statuses_video).onFirst().performClick()
        compose.waitForIdle()
        compose.onNodeWithContentDescription(s(R.string.viewer_close)).performClick()
        compose.waitForIdle()
        tiles(R.string.statuses_video).assertCountEquals(2)
        // System Back closes only the viewer as well.
        tiles(R.string.statuses_video).onFirst().performClick()
        compose.waitForIdle()
        activity.onBackPressedDispatcher.onBackPressed()
        compose.waitForIdle()
        tiles(R.string.statuses_video).assertCountEquals(2)
        tiles(R.string.statuses_video).onFirst().performClick()
        compose.waitForIdle()
        compose.onNode(viewerSave()).performClick()
        compose.waitForIdle()
        assertEquals(1, library.saved.size)
        compose.onNodeWithContentDescription(s(R.string.viewer_close)).performClick()
        compose.waitForIdle()
        tiles(R.string.statuses_video).assertCountEquals(2)
    }

    @Test fun tapPreviewsAndSaveThereSavesOne() {
        val library = FakeStatusLibrary(ready())
        show(library)
        tiles(R.string.statuses_photo).onFirst().performClick()
        compose.onNodeWithContentDescription(s(R.string.viewer_close)).assertExists()
        compose.onNode(viewerSave()).performClick()
        compose.waitForIdle()
        assertEquals(1, library.saved.size)
        assertFalse(library.saved.single().isVideo)
        // The viewer stays on the same status and says it is saved.
        compose.onNodeWithContentDescription(s(R.string.viewer_close)).assertExists()
        compose.onNode((hasText(s(R.string.statuses_saved)) or hasContentDescription(s(R.string.statuses_saved))) and hasAnyAncestor(viewer())).assertExists()
    }

    @Test fun viewerSwipesWithinTheFilterAndSaveMarksTheStatusSaved() {
        val library = FakeStatusLibrary(ready())
        show(library)
        compose.onNodeWithText(s(R.string.statuses_filter_photos)).performClick()
        compose.waitForIdle()
        tiles(R.string.statuses_photo).onFirst().performClick()
        compose.waitForIdle()
        // Photos only: 4 of the 9 statuses, and the first photo opens first.
        compose.onNodeWithContentDescription(activity.getString(R.string.viewer_image_n, "1", "4")).assertIsDisplayed()
            .performTouchInput { swipeLeft() }
        compose.waitForIdle()
        compose.onNodeWithContentDescription(activity.getString(R.string.viewer_image_n, "2", "4")).assertIsDisplayed()
        // The second photo is already saved: no Save button there, only the mark.
        compose.onAllNodes(viewerSave()).assertCountEquals(0)
        // Next unsaved skips ahead to the next photo still to save.
        compose.onNode(hasText(s(R.string.statuses_next_unsaved)) and hasAnyAncestor(viewer())).performClick()
        compose.waitForIdle()
        compose.onNodeWithContentDescription(activity.getString(R.string.viewer_image_n, "3", "4")).assertIsDisplayed()
        compose.onNode(viewerSave()).performClick()
        compose.waitForIdle()
        assertEquals("status-7", library.saved.single().uri.lastPathSegment)
        compose.onNode((hasText(s(R.string.statuses_saved)) or hasContentDescription(s(R.string.statuses_saved))) and hasAnyAncestor(viewer())).assertExists()
        // The screen's Open file message waits under the viewer, out of reach as it was under the Dialog.
        compose.onNodeWithContentDescription(s(R.string.viewer_close)).performClick()
        compose.waitForIdle()
        compose.onNodeWithText(s(R.string.open_file)).assertExists()
    }

    @Test fun saveOnATileSavesWithoutAPreviewAndTheTileSaysSaved() {
        val library = FakeStatusLibrary(ready())
        show(library)
        compose.onAllNodes(hasTestTag("status-saved"), useUnmergedTree = true).assertCountEquals(3)
        compose.onAllNodes(gridSaves(), useUnmergedTree = true).onFirst().assertHeightIsAtLeast(48.dp).performClick()
        compose.waitForIdle()
        assertEquals("status-1", library.saved.single().uri.lastPathSegment)
        compose.onNodeWithContentDescription(s(R.string.viewer_close)).assertDoesNotExist()
        compose.onAllNodes(hasTestTag("status-saved"), useUnmergedTree = true).assertCountEquals(4)
    }

    @Test fun talkBackHasOneStopPerTileWithSaveAsItsAction() {
        show(FakeStatusLibrary(ready()))
        val picture = tiles(R.string.statuses_video).onFirst().fetchSemanticsNode()
        assertEquals(s(R.string.statuses_preview), picture.config[androidx.compose.ui.semantics.SemanticsActions.OnClick].label)
        assertEquals(s(R.string.statuses_select), picture.config[androidx.compose.ui.semantics.SemanticsActions.OnLongClick].label)
        assertEquals(listOf(s(R.string.statuses_save)),
            picture.config[androidx.compose.ui.semantics.SemanticsActions.CustomActions].map { it.label })
        compose.onAllNodes(gridSaves(), useUnmergedTree = true).assertCountEquals(6)
        compose.onAllNodes(hasContentDescription(s(R.string.statuses_save)) and hasClickAction()).assertCountEquals(0)
    }

    @Test fun theCornerVariantSavesWithoutAPreviewToo() {
        val library = FakeStatusLibrary(ready())
        activity.setContent {
            NezzelTheme(ThemePref.Light, false) {
                CompositionLocalProvider(LocalStatusMedia provides media, LocalStatusFacts provides FakeStatusFacts()) {
                    StatusesScreen(library, "en")
                }
            }
        }
        compose.waitForIdle()
        compose.onAllNodes(gridSaves(), useUnmergedTree = true).onFirst()
            .assertHeightIsAtLeast(48.dp).performClick()
        compose.waitForIdle()
        assertEquals(1, library.saved.size)
        compose.onNodeWithContentDescription(s(R.string.viewer_close)).assertDoesNotExist()
    }

    @Test fun visibleSelectThenSelectAllSavesEveryUnsavedStatusShown() {
        val library = FakeStatusLibrary(ready())
        show(library)
        // Collections are off for 0.6.0: no folder in the bar, no Add to collection in select mode.
        compose.onNodeWithContentDescription(s(R.string.collections_open)).assertDoesNotExist()
        compose.onNode(hasContentDescription(s(R.string.statuses_select)) and hasClickAction()).assertHeightIsAtLeast(48.dp).performClick()
        compose.onNodeWithContentDescription(s(R.string.collections_add_title)).assertDoesNotExist()
        // The bar's Select all; each section header has its own, named after the section.
        compose.onNode(hasText(s(R.string.statuses_select_all)) and !hasContentDescription(s(R.string.statuses_select_all), substring = true))
            .performClick()
        compose.onNode(hasText(s(R.string.statuses_clear_selection)) and !hasContentDescription(s(R.string.statuses_clear_selection), substring = true))
            .assertExists()
        compose.onNodeWithText(activity.resources.getQuantityString(R.plurals.statuses_save_n, 6, "6"), substring = true).performClick()
        compose.waitForIdle()
        assertEquals(6, library.saved.size)
        assertTrue(library.saved.none { it.saved })
    }

    @Test fun aRotationDoesNotStopTheCopy() {
        val library = FakeStatusLibrary(ready()).apply { hold = kotlinx.coroutines.CompletableDeferred() }
        show(library)
        compose.onAllNodes(gridSaves(), useUnmergedTree = true).onFirst().performClick()
        compose.waitForIdle()
        compose.onNode(hasContentDescription(s(R.string.statuses_saving), substring = true)).assertExists()
        controller.recreate()
        show(library)
        library.hold!!.complete(Unit)
        compose.waitUntil(5000) { library.saved.size == 1 }
        compose.waitForIdle()
        compose.onAllNodes(hasTestTag("status-saved"), useUnmergedTree = true).assertCountEquals(4)
    }

    @Test fun switchingTabsExitsSelectionAndKeepsConfirmedCopiesRunning() {
        val library = FakeStatusLibrary(ready()).apply { hold = kotlinx.coroutines.CompletableDeferred() }
        var route by mutableStateOf("Statuses")
        lateinit var state: StatusesState
        activity.setContent {
            state = rememberStatusesState(library)
            NezzelTheme(ThemePref.Light, false) {
                CompositionLocalProvider(LocalStatusMedia provides media, LocalStatusFacts provides FakeStatusFacts()) {
                    dev.ahmed.savlino.ui.nav.TabContent(route) { if (it == "Statuses") StatusesScreen(library, "en", state) else androidx.compose.material3.Text(it) }
                }
            }
        }
        compose.waitForIdle()
        tiles(R.string.statuses_video).onFirst().performTouchInput { longClick() }
        compose.onNodeWithText(activity.resources.getQuantityString(R.plurals.statuses_save_n, 1, "1"), substring = true).performClick()
        compose.waitForIdle()
        assertTrue(state.selecting)
        assertTrue(state.saving)
        compose.runOnIdle { route = "Home" }
        compose.waitForIdle()
        assertFalse(state.selecting)
        assertTrue(state.selection.isEmpty())
        assertTrue(state.saving)
        assertTrue(dev.ahmed.savlino.statuses.StatusSaver.busy)
        library.hold!!.complete(Unit)
        compose.waitUntil(5000) { library.saved.size == 1 && !state.saving }
        compose.runOnIdle { route = "Statuses" }
        compose.waitForIdle()
        assertEquals(1, library.saved.size)
        assertFalse(state.selecting)
        compose.onNodeWithContentDescription(s(R.string.saved_selection_close)).assertDoesNotExist()
        compose.onNodeWithContentDescription(s(R.string.statuses_saving)).assertDoesNotExist()
        compose.onAllNodes(hasTestTag("status-saved"), useUnmergedTree = true).assertCountEquals(4)
    }

    @Config(fontScale = 2f)
    @Test fun twiceTheTextSizeKeepsThreeColumns() {
        show(FakeStatusLibrary(ready()))
        val first = tiles(R.string.statuses_video).onFirst().fetchSemanticsNode().boundsInRoot
        val width = activity.resources.displayMetrics.widthPixels
        assertTrue("three columns: columns follow the width, not the text size", first.width < width / 3f)
        compose.onAllNodes(gridSaves(), useUnmergedTree = true).onFirst().assertHeightIsAtLeast(48.dp)
    }

    @Test fun videosRefineByLengthAndSortByLengthDropsTheTimeSections() {
        show(FakeStatusLibrary(ready()))
        val long = activity.getString(R.string.statuses_filter_long, "30")
        compose.onNodeWithText(long).assertDoesNotExist()
        compose.onNodeWithText(s(R.string.statuses_filter_videos)).performClick()
        compose.waitForIdle()
        listOf(activity.getString(R.string.statuses_filter_short, "30"), long, s(R.string.statuses_filter_sound)).forEach {
            val touch = compose.onNode(hasText(it) and hasClickAction()).fetchSemanticsNode().touchBoundsInRoot
            assertTrue(touch.height >= 48 * activity.resources.displayMetrics.density - 1)
        }
        compose.onNodeWithText(long).performClick()
        compose.waitForIdle()
        // Fake facts: even numbers run 30 s or longer (videos 6 and 8 of the mixed grid).
        tiles(R.string.statuses_video).assertCountEquals(2)
        compose.onNodeWithText(long).performClick()
        tiles(R.string.statuses_video).assertCountEquals(5)

        val section = activity.resources.getQuantityString(R.plurals.statuses_count, 5, "5")
        compose.onNodeWithText(section).assertExists()
        compose.onNodeWithContentDescription(activity.getString(R.string.statuses_sort_accessibility, s(R.string.saved_sort_newest))).performClick()
        compose.onNodeWithText(s(R.string.statuses_sort_longest)).performClick()
        compose.waitForIdle()
        compose.onNodeWithText(section).assertDoesNotExist()
        compose.onNodeWithContentDescription(activity.getString(R.string.statuses_sort_accessibility, s(R.string.statuses_sort_longest))).assertExists()
    }

    @Test fun aStatusOpenedInTheViewerIsDoneAndHideDoneHidesIt() {
        show(FakeStatusLibrary(ready(listOf(item(1, false), item(2, false)))))
        compose.onNodeWithText(s(R.string.statuses_hide_done)).assertDoesNotExist()
        tiles(R.string.statuses_photo).onFirst().performClick()
        compose.onNodeWithContentDescription(s(R.string.viewer_close)).performClick()
        compose.waitForIdle()
        compose.onAllNodes(hasContentDescription(s(R.string.statuses_done), substring = true) and hasClickAction()).assertCountEquals(1)
        compose.onNodeWithText(s(R.string.statuses_hide_done)).performClick()
        compose.waitForIdle()
        tiles(R.string.statuses_photo).assertCountEquals(1)
    }

    @Test fun copiesOfOneStatusAreOneTileWithTheirCountAndOpenTogether() {
        val items = listOf(item(1, false), item(2, false), item(3, false))
        show(FakeStatusLibrary(ready(items)), duplicates = fixedDuplicates(listOf(listOf(items[0].uri, items[2].uri))))
        tiles(R.string.statuses_photo).assertCountEquals(2)
        compose.onAllNodes(hasTestTag("status-copies"), useUnmergedTree = true).assertCountEquals(1)
        val copies = activity.resources.getQuantityString(R.plurals.statuses_copies_n, 2, "2")
        // Headers count statuses: the stack's two copies count two.
        compose.onNodeWithText(activity.resources.getQuantityString(R.plurals.statuses_count, 3, "3")).assertExists()
        compose.onNode(hasContentDescription(copies, substring = true) and hasClickAction()).performClick()
        compose.waitForIdle()
        // The viewer opens on the newest copy; the other copy is the next page.
        compose.onNodeWithContentDescription(activity.getString(R.string.viewer_image_n, "1", "3")).assertIsDisplayed()
    }

    @Test fun theNewChipShowsOnlyNewOnesAndSelectThenPicksThemAll() {
        dev.ahmed.savlino.locale.AppPreferences(activity).statusVisits.markSeen(MAIN, item(4, false).lastModifiedMillis!!)
        show(FakeStatusLibrary(ready()))
        compose.onNode(newChip(3)).performClick()
        compose.waitForIdle()
        tiles(R.string.statuses_video).assertCountEquals(2)
        tiles(R.string.statuses_photo).assertCountEquals(1)
        compose.onNode(hasContentDescription(s(R.string.statuses_select_new)) and hasClickAction()).assertHeightIsAtLeast(48.dp).performClick()
        compose.waitForIdle()
        compose.onNodeWithText(activity.resources.getQuantityString(R.plurals.statuses_selected, 3, "3")).assertExists()
    }

    @Test fun choicesThatLeaveNothingSaySoAndShowAllPutsThemBack() {
        dev.ahmed.savlino.locale.AppPreferences(activity).statusVisits.markSeen(MAIN, item(2, false).lastModifiedMillis!!)
        show(FakeStatusLibrary(ready(listOf(item(1, true), item(2, false), item(3, false)))))
        compose.onNode(newChip(1)).performClick()
        compose.onNode(hasText(s(R.string.statuses_filter_photos)) and hasClickAction()).performClick()
        compose.waitForIdle()
        tiles(R.string.statuses_photo).assertCountEquals(0)
        compose.onNodeWithText(s(R.string.statuses_filter_empty)).assertExists()
        compose.onNode(hasText(s(R.string.statuses_show_all)) and hasClickAction()).assertHeightIsAtLeast(48.dp).performClick()
        compose.waitForIdle()
        compose.onNodeWithText(s(R.string.statuses_filter_empty)).assertDoesNotExist()
        tiles(R.string.statuses_photo).assertCountEquals(2)
        tiles(R.string.statuses_video).assertCountEquals(1)
    }

    @Test fun aTimePillKeepsTheSectionOnceItsHeaderScrollsAway() {
        // Two days of photos, a screenful each.
        val items = (1..60).map { item(it, false) } + (61..120).map { item(it, false).let { s -> s.copy(lastModifiedMillis = s.lastModifiedMillis!! - 86_400_000L) } }
        show(FakeStatusLibrary(ready(items)))
        compose.onNode(hasTestTag("status-time-pill"), useUnmergedTree = true).assertDoesNotExist()
        compose.onNode(hasScrollToIndexAction()).performScrollToIndex(12)
        compose.waitForIdle()
        compose.onNode(hasTestTag("status-time-pill"), useUnmergedTree = true).assertExists()
        compose.onNode(hasScrollToIndexAction()).performScrollToIndex(0)
        compose.waitForIdle()
        compose.mainClock.advanceTimeBy(400)
        compose.onNode(hasTestTag("status-time-pill"), useUnmergedTree = true).assertDoesNotExist()
    }

    /** The archive as the tab sees it: on or off, what it copied, and the kept statuses it lists as gone. */
    private class FakeKept(override val on: Boolean, val kept: List<dev.ahmed.savlino.statuses.StatusItem>) : KeptStatuses {
        val copied = java.util.concurrent.CopyOnWriteArrayList<dev.ahmed.savlino.statuses.StatusItem>()
        override suspend fun copy(items: List<dev.ahmed.savlino.statuses.StatusItem>): Int { if (on) copied += items; return items.size }
        override fun gone(live: List<dev.ahmed.savlino.statuses.StatusItem>) = kept
    }
    private fun keptItem() = item(50, false).copy(uri = android.net.Uri.parse("file:///data/kept/status-50"), archived = true)

    @Test fun theViewerShowsTheStatusTimeAndClosingBringsItsTileBackIntoView() {
        // Numbers no other test uses: thumbnails are cached app-wide by file.
        show(FakeStatusLibrary(ready((301..340).map { item(it, false) })))
        tiles(R.string.statuses_photo).onFirst().performClick()
        compose.waitForIdle()
        compose.onNodeWithTag(dev.ahmed.savlino.viewer.POSITION_TAG).assertTextContains(" · ", substring = true)
        // The grid moved on below the viewer: closing on the first status scrolls back to it.
        compose.onNode(hasScrollToIndexAction() and !hasAnyAncestor(viewer()), useUnmergedTree = true).performScrollToIndex(40)
        compose.waitForIdle()
        // The status opened is the one marked done.
        val opened = hasContentDescription(s(R.string.statuses_done), substring = true) and hasClickAction()
        compose.onNode(opened).assertDoesNotExist()
        compose.onNodeWithContentDescription(s(R.string.viewer_close)).performClick()
        compose.waitForIdle()
        compose.onNode(opened).assertIsDisplayed()
    }

    @Test fun keptStatusesShowWithTheirMarkWhenTheArchiveIsOnAndCanBeSaved() {
        val library = FakeStatusLibrary(ready())
        val kept = FakeKept(true, listOf(keptItem()))
        show(library, kept = kept)
        compose.waitUntil(5_000) { kept.copied.isNotEmpty() }
        assertEquals(9, kept.copied.size)
        val keptTile = hasContentDescription(s(R.string.statuses_kept), substring = true) and hasClickAction()
        compose.onNode(keptTile).performScrollTo().performClick()
        compose.waitForIdle()
        compose.onNode(viewerSave()).performClick()
        compose.waitForIdle()
        assertTrue(library.saved.single().archived)
    }

    @Test fun keptStatusInViewerSharesAndOpensWithScopedFileProviderUri() {
        dev.ahmed.savlino.statuses.resetFileProviderCache()
        val dir = java.io.File(activity.filesDir, "${dev.ahmed.savlino.statuses.StatusArchive.DIRECTORY}/com.whatsapp/1").apply { mkdirs() }
        val file = java.io.File(dir, "1700000000000-4-4.jpg").apply { writeBytes(byteArrayOf(1, 2, 3, 4)) }
        try {
            val keptStatus = item(51, false).copy(uri = android.net.Uri.fromFile(file), sizeBytes = 4L, archived = true)
            val kept = FakeKept(true, listOf(keptStatus))
            show(FakeStatusLibrary(ready()), kept = kept)
            compose.waitUntil(5_000) { kept.copied.isNotEmpty() }
            val keptTile = hasContentDescription(s(R.string.statuses_kept), substring = true) and hasClickAction()
            compose.waitUntil(5_000) { compose.onAllNodes(keptTile).fetchSemanticsNodes().isNotEmpty() }
            compose.onNode(keptTile).performScrollTo().performClick()
            compose.waitForIdle()

            val expectedAuthority = dev.ahmed.savlino.statuses.StatusArchive.authority(activity)
            val grantMask = Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION or
                Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION or Intent.FLAG_GRANT_PREFIX_URI_PERMISSION

            compose.onNode(hasContentDescription(s(R.string.share_file)) and hasAnyAncestor(viewer())).performClick()
            var shareChooser: Intent? = null
            compose.waitUntil(5_000) { shareChooser = shadowOf(activity).nextStartedActivity; shareChooser != null }
            assertEquals(Intent.ACTION_CHOOSER, shareChooser!!.action)
            val send = requireNotNull(shareChooser!!.getParcelableExtra(Intent.EXTRA_INTENT, Intent::class.java))
            val sendUri = requireNotNull(send.getParcelableExtra(Intent.EXTRA_STREAM, android.net.Uri::class.java))
            assertEquals(Intent.ACTION_SEND, send.action)
            assertEquals("content", sendUri.scheme)
            assertEquals(expectedAuthority, sendUri.authority)
            assertEquals(sendUri, send.clipData!!.getItemAt(0).uri)
            assertEquals(Intent.FLAG_GRANT_READ_URI_PERMISSION, send.flags and grantMask)

            compose.onNode(hasContentDescription(s(R.string.saved_open_with)) and hasAnyAncestor(viewer())).performClick()
            var openChooser: Intent? = null
            compose.waitUntil(5_000) { openChooser = shadowOf(activity).nextStartedActivity; openChooser != null }
            assertEquals(Intent.ACTION_CHOOSER, openChooser!!.action)
            val view = requireNotNull(openChooser!!.getParcelableExtra(Intent.EXTRA_INTENT, Intent::class.java))
            val viewUri = requireNotNull(view.data)
            assertEquals(Intent.ACTION_VIEW, view.action)
            assertEquals("content", viewUri.scheme)
            assertEquals(expectedAuthority, viewUri.authority)
            assertEquals(viewUri, view.clipData!!.getItemAt(0).uri)
            assertEquals(Intent.FLAG_GRANT_READ_URI_PERMISSION, view.flags and grantMask)
        } finally {
            java.io.File(activity.filesDir, dev.ahmed.savlino.statuses.StatusArchive.DIRECTORY).deleteRecursively()
        }
    }

    @Test fun anArchiveTurnedOffChangesNothing() {
        val kept = FakeKept(false, listOf(keptItem()))
        show(FakeStatusLibrary(ready()), kept = kept)
        compose.onAllNodes(hasContentDescription(s(R.string.statuses_kept), substring = true)).assertCountEquals(0)
        tiles(R.string.statuses_photo).assertCountEquals(4)
        assertTrue(kept.copied.isEmpty())
    }

    @org.junit.Ignore("Collections are off for 0.6.0 (COLLECTIONS_ENABLED in StatusesScreen.kt)")
    @Test fun collectionsOpenFromTheBarAndSelectModeAddsToOne() {
        val library = FakeStatusLibrary(ready())
        // App storage outlives one test here: a collection of its own, the only one on screen.
        val store = dev.ahmed.savlino.statuses.StatusCollections.create(activity)
        store.collections().forEach { store.delete(it.id) }
        val trip = store.create("Trip")!!
        show(library)
        compose.onNodeWithContentDescription(s(R.string.collections_open)).assertHeightIsAtLeast(48.dp).performClick()
        compose.waitForIdle()
        compose.onNodeWithText(s(R.string.collections_title)).assertExists()
        compose.onNodeWithContentDescription(s(R.string.collections_back)).performClick()
        compose.waitForIdle()
        compose.onNodeWithText(s(R.string.collections_title)).assertDoesNotExist()
        assertFalse(activity.isFinishing)
        tiles(R.string.statuses_photo).onFirst().performTouchInput { longClick() }
        compose.waitForIdle()
        compose.onNodeWithText(activity.resources.getQuantityString(R.plurals.statuses_selected, 1, "1")).assertExists()
        compose.onNodeWithContentDescription(s(R.string.collections_add_title)).performClick()
        compose.waitForIdle()
        compose.onNodeWithTag("collections_sheet").assertExists()
        compose.onAllNodesWithTag("collection-row").assertCountEquals(1)
        compose.onNodeWithTag("collection-row").performSemanticsAction(androidx.compose.ui.semantics.SemanticsActions.OnClick)
        compose.waitForIdle()
        compose.waitUntil(10_000) { library.saved.isNotEmpty() && store.get(trip.id)?.entries?.isNotEmpty() == true }
        compose.waitForIdle()
        // Saved first by the normal path: the entry points at the saved copy, never the status file.
        assertEquals(1, library.saved.size)
        val entry = store.get(trip.id)!!.entries.single()
        assertEquals(item(2, false).uri.toString(), entry.statusKey)
        assertEquals("content", entry.uri.scheme)
        assertNotEquals(item(2, false).uri, entry.uri)
        compose.onNodeWithText(activity.resources.getQuantityString(R.plurals.collections_added, 1, "1", "\u2068Trip\u2069")).assertExists()
        compose.onAllNodesWithText(activity.resources.getQuantityString(R.plurals.statuses_selected, 1, "1")).assertCountEquals(0)
    }
}
