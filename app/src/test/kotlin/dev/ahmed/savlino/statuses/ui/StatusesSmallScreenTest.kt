package dev.ahmed.savlino.statuses.ui

import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.dp
import dev.ahmed.savlino.R
import dev.ahmed.savlino.locale.ThemePref
import dev.ahmed.savlino.statuses.FakeStatusLibrary
import dev.ahmed.savlino.statuses.FakeStatusLibrary.Companion.APP
import dev.ahmed.savlino.statuses.FakeStatusLibrary.Companion.BUSINESS
import dev.ahmed.savlino.statuses.FakeStatusLibrary.Companion.MAIN
import dev.ahmed.savlino.statuses.FakeStatusLibrary.Companion.THIRD
import dev.ahmed.savlino.statuses.FakeStatusLibrary.Companion.item
import dev.ahmed.savlino.statuses.FakeStatusLibrary.Companion.ready
import dev.ahmed.savlino.ui.theme.NezzelTheme
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** A small phone at large text (360dp, 130%): the account bar stays one row, the grid three columns, Save N alone at the bottom. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "en-w360dp-h760dp-xhdpi", fontScale = 1.3f)
class StatusesSmallScreenTest {
    @get:Rule val compose = createEmptyComposeRule()
    private val controller = Robolectric.buildActivity(ComponentActivity::class.java).create().start().resume().visible()
    private val activity get() = controller.get()
    private val density get() = activity.resources.displayMetrics.density
    @After fun close() { controller.pause().stop().destroy() }

    private val media = FakeStatusMedia()
    private val twoApps = ready((1..6).map { item(it, it % 2 == 0, source = MAIN) } + (7..9).map { item(it, false, source = THIRD) },
        apps = listOf(APP, BUSINESS))

    private fun show() {
        activity.setContent {
            NezzelTheme(ThemePref.Light, false) {
                dev.ahmed.savlino.viewer.ViewerHost {
                    CompositionLocalProvider(LocalStatusMedia provides media, LocalStatusFacts provides FakeStatusFacts()) {
                        dev.ahmed.savlino.NavigationScaffold("Statuses", { emptyList() }, "en", {}) {
                            StatusesScreen(FakeStatusLibrary(twoApps), "en")
                        }
                    }
                }
            }
        }
        compose.waitForIdle()
    }

    private fun lines(tag: String): Int {
        val node = compose.onNodeWithTag(tag, useUnmergedTree = true).fetchSemanticsNode()
        val layouts = mutableListOf<TextLayoutResult>()
        node.config[SemanticsActions.GetTextLayoutResult].action!!(layouts)
        return layouts.single().lineCount
    }

    private fun cut(tag: String): Boolean {
        val node = compose.onNodeWithTag(tag, useUnmergedTree = true).fetchSemanticsNode()
        val layouts = mutableListOf<TextLayoutResult>()
        node.config[SemanticsActions.GetTextLayoutResult].action!!(layouts)
        return layouts.single().let { it.isLineEllipsized(0) || it.hasVisualOverflow }
    }

    private fun openAccount(label: String) {
        // "WhatsApp" is also the start of "WhatsApp Business": the card whose description starts with the label.
        compose.onNode(SemanticsMatcher("card $label") { node ->
            node.config.getOrElseNullable(androidx.compose.ui.semantics.SemanticsProperties.ContentDescription) { null }?.firstOrNull()
                ?.startsWith(label + activity.getString(R.string.separator)) == true
        } and hasClickAction()).performClick()
        compose.waitForIdle()
    }

    private fun assertOneRowBar() {
        assertEquals("name on one line", 1, lines("status-account-title"))
        assertEquals("count on one line", 1, lines("status-account-count"))
        assertFalse("the app name is never cut (\"WhatsApp Busi…\")", cut("status-account-title"))
        // The row: back, name, Collections, Sort and Select all within one 64dp bar.
        val back = compose.onNodeWithContentDescription(activity.getString(R.string.back)).fetchSemanticsNode().boundsInRoot
        val select = compose.onNode(hasContentDescription(activity.getString(R.string.statuses_select)) and hasClickAction())
            .assertHeightIsAtLeast(48.dp).fetchSemanticsNode().boundsInRoot
        assertEquals("Select sits on the back arrow's row", back.center.y, select.center.y, 1f)
        val title = compose.onNodeWithTag("status-account-title", useUnmergedTree = true).fetchSemanticsNode().boundsInRoot
        val count = compose.onNodeWithTag("status-account-count", useUnmergedTree = true).fetchSemanticsNode().boundsInRoot
        assertTrue("name and count fit a 64dp bar: ${(count.bottom - title.top) / density}dp", count.bottom - title.top <= 64 * density + 1)
        val bar = compose.onNodeWithTag("status-account-bar").fetchSemanticsNode().boundsInRoot
        assertTrue("one 64dp row: ${bar.height / density}dp", bar.height <= 64 * density + 1)
    }

    @Test fun theAccountBarIsOneRowInEnglish() {
        show()
        openAccount(BUSINESS.label)
        assertOneRowBar()
    }

    @Config(qualifiers = "ar-w360dp-h760dp-xhdpi")
    @Test fun theAccountBarIsOneRowInArabic() {
        show()
        openAccount(BUSINESS.label)
        assertOneRowBar()
    }

    @Test fun threeColumnsAndTouchTargetsOfAtLeast48dp() {
        show()
        openAccount(APP.label)
        val tiles = compose.onAllNodes(hasContentDescription(activity.getString(R.string.statuses_photo), substring = true) and hasClickAction())
        val first = tiles.onFirst().fetchSemanticsNode().boundsInRoot
        assertTrue("three columns at 130% text", first.width < activity.resources.displayMetrics.widthPixels / 3f)
        compose.onAllNodes(hasTestTag("status-save"), useUnmergedTree = true).fetchSemanticsNodes().forEach {
            assertTrue("corner Save is 48dp to touch", it.touchBoundsInRoot.height >= 48 * density - 1 && it.touchBoundsInRoot.width >= 48 * density - 1)
        }
        // In select mode the whole tile picks (the ring is only its mark).
        tiles.onFirst().performTouchInput { longClick() }
        compose.waitForIdle()
        tiles.fetchSemanticsNodes().forEach { assertTrue(it.touchBoundsInRoot.height >= 48 * density - 1 && it.touchBoundsInRoot.width >= 48 * density - 1) }
    }

    @Test fun selectModeHidesTheTabsAndCloseBringsThemBack() {
        show()
        openAccount(APP.label)
        compose.onNodeWithTag("navigation_bar").assertIsDisplayed()
        compose.onNode(hasContentDescription(activity.getString(R.string.statuses_select)) and hasClickAction()).performClick()
        compose.waitForIdle()
        assertTrue("the tabs step aside while selecting", compose.onAllNodesWithTag("navigation_bar").fetchSemanticsNodes()
            .none { it.layoutInfo.isPlaced && it.boundsInRoot.height > 0f })
        compose.onNode(hasText(activity.getString(R.string.statuses_save)) and hasClickAction()).assertIsDisplayed()
        compose.onNodeWithContentDescription(activity.getString(R.string.saved_selection_close)).performClick()
        compose.waitForIdle()
        compose.onNodeWithTag("navigation_bar").assertIsDisplayed()
    }
}
