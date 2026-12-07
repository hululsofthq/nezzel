package dev.ahmed.savlino.ui

import androidx.activity.ComponentActivity
import androidx.compose.ui.semantics.*
import androidx.compose.ui.state.ToggleableState
import dev.ahmed.savlino.*
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [29], qualifiers = "en-w360dp-h2400dp-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class IdeaSheetTest {
    private val context get() = RuntimeEnvironment.getApplication()
    private fun nodes(a: ComponentActivity) = semanticsNodes(a)
    private fun send(a: ComponentActivity) = nodes(a).single { it.config.getOrNull(SemanticsProperties.TestTag) == "idea_send" }
    private fun card(a: ComponentActivity, id: Int) = nodes(a).last { node ->
        node.config.getOrNull(SemanticsProperties.Role) == Role.Checkbox && context.getString(id) in texts(descendants(node))
    }

    @Test fun sendStaysOffUntilACardIsPickedAndThePickIsAnnounced() {
        var sent: String? = null
        renderThemed({ nodes(it) }, {
            IdeaSheetContent(null, IdeaContext("0.7.0", "en", "15", 35, "samsung")) { sent = it }
        }) { a ->
            assertTrue(SemanticsProperties.Disabled in send(a).config)
            val other = card(a, R.string.idea_other)
            assertEquals(ToggleableState.Off, other.config[SemanticsProperties.ToggleableState])
            assertTrue(other.layoutInfo.height / context.resources.displayMetrics.density >= 48f)
            assertEquals(true, other.config[SemanticsActions.OnClick].action?.invoke())
            assertEquals(ToggleableState.On, card(a, R.string.idea_other).config[SemanticsProperties.ToggleableState])
            val button = send(a)
            assertFalse(SemanticsProperties.Disabled in button.config)
            assertNull(sent) // Nothing leaves before Send.
            assertEquals(true, button.config[SemanticsActions.OnClick].action?.invoke())
            nodes(a)
            assertEquals("other", JSONObject(sent!!).getJSONArray("kinds").getString(0))
        }
    }
}
