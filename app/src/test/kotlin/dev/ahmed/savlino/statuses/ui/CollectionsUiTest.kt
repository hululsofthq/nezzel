package dev.ahmed.savlino.statuses.ui

import android.content.Context
import android.net.Uri
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import dev.ahmed.savlino.R
import dev.ahmed.savlino.locale.ThemePref
import dev.ahmed.savlino.statuses.CollectionEntry
import dev.ahmed.savlino.statuses.StatusCollections
import dev.ahmed.savlino.ui.theme.NezzelTheme
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.MainScope
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "en-w384dp-h832dp")
class CollectionsUiTest {
    @get:Rule val compose = createEmptyComposeRule()
    private val controller = Robolectric.buildActivity(ComponentActivity::class.java).create().start().resume().visible()
    private val activity get() = controller.get()
    private fun s(id: Int) = activity.getString(id)
    @After fun close() { controller.pause().stop().destroy() }

    private lateinit var store: StatusCollections
    private lateinit var model: CollectionsModel

    @Before fun setUp() {
        val prefs = ApplicationProvider.getApplicationContext<Context>().getSharedPreferences("collections-ui-test", Context.MODE_PRIVATE)
        prefs.edit().clear().commit()
        store = StatusCollections(prefs)
        model = CollectionsModel(store, MainScope(), Dispatchers.Main.immediate)
    }

    private fun show(content: @androidx.compose.runtime.Composable () -> Unit) {
        activity.setContent { NezzelTheme(ThemePref.Light, false) { content() } }
        compose.waitForIdle()
    }

    @Test fun sheetCreatesAndPicksANewCollection() {
        var picked: String? = null
        show { AddToCollectionContent(model) { picked = it } }
        compose.onNodeWithText(s(R.string.collections_new)).assertExists()
        compose.onNodeWithTag("collection-create").assertIsNotEnabled().assertHeightIsAtLeast(48.dp)
        compose.onNodeWithTag("collection-name").performTextInput("Mom")
        compose.onNodeWithTag("collection-create").assertIsEnabled().performClick()
        compose.waitForIdle()
        assertEquals(store.summaries().single().id, picked)
        assertEquals("Mom", store.summaries().single().name)
    }

    @Test fun sheetListsCollectionsWithCountsAndPicksOne() {
        val mom = store.create("Mom")!!
        store.add(mom.id, listOf(CollectionEntry("d1", Uri.parse("content://media/external/downloads/1"), false, "image/jpeg")))
        var picked: String? = null
        model.refresh()
        show { AddToCollectionContent(model) { picked = it } }
        compose.onNodeWithText("Mom", substring = true, useUnmergedTree = true).assertExists()
        compose.onNodeWithText("1 status", useUnmergedTree = true).assertExists()
        compose.onNodeWithTag("collection-row").assertHeightIsAtLeast(48.dp).performClick()
        assertEquals(mom.id, picked)
    }

    @Test fun emptyStatesSayWhatToDo() {
        model.refresh()
        show { CollectionsScreen(model, "en") {} }
        compose.onNodeWithTag("collections_empty").assertExists()
        compose.onNodeWithText(s(R.string.collections_empty)).assertExists()
    }

    @Test fun emptyCollectionRenamesAndDeletesAfterConfirm() {
        val c = store.create("Wedding")!!
        model.refresh()
        show { CollectionsScreen(model, "en") {} }
        compose.onNodeWithTag("collection-card").performClick()
        compose.onNodeWithTag("collection_empty").assertExists()
        compose.onNodeWithTag("collection-rename").performClick()
        compose.onNodeWithTag("collection-rename-field").performTextClearance()
        compose.onNodeWithTag("collection-rename-field").performTextInput("Eid")
        compose.onNodeWithTag("collection-rename-save").performClick()
        compose.waitForIdle()
        assertEquals("Eid", store.get(c.id)!!.name)
        compose.onNodeWithTag("collection-delete").performClick()
        compose.onNodeWithTag("collection-delete-confirm").assertExists()
        assertNotNull(store.get(c.id)) // nothing is deleted before the confirm
        compose.onNodeWithTag("collection-delete-yes").performClick()
        compose.waitForIdle()
        assertNull(store.get(c.id))
        compose.onNodeWithTag("collections_empty").assertExists()
    }
}
