package hu.laurel.sqlpulse.ui.flows

import android.content.Context
import androidx.activity.compose.LocalActivityResultRegistryOwner
import androidx.annotation.PluralsRes
import androidx.annotation.StringRes
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.isRoot
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.test.core.app.ApplicationProvider
import hu.laurel.sqlpulse.ui.flows.fakes.RecordingResults
import hu.laurel.sqlpulse.ui.theme.SqlPulseTheme
import hu.laurel.sqlpulse.ui.theme.ThemePreference
import org.junit.Rule
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * The base of the screens' interaction tests: a screen drawn on the JVM (Robolectric) from a fake
 * controller, tapped, and checked for what it asked the controller to do.
 *
 * The screenshot tests (ui/screenshots) prove what a screen looks like; these prove that its
 * controls are wired to the right actions and that it follows its state. The phone is the design's
 * (390 × 844 dp) in Hungarian, as in the screenshots, so a lazy list composes the same rows.
 * Texts are looked up from the app's own resources, never written into the test, so a rewording
 * does not break a test that is about wiring.
 *
 * One thing does not work here: a text field inside a dialog window. Robolectric never marks a
 * dialog's window visible, so the framework never lays it out again, and a text field asks for a
 * second pass — the test then never gets idle. Those dialogs are tested through their cards (the
 * `…Card` composables the screenshots draw too), and the screen test stops at the menu entry.
 */
@RunWith(RobolectricTestRunner::class)
@Config(qualifiers = "hu-w390dp-h844dp-xhdpi")
abstract class FlowTest {

    @get:Rule
    val compose = createComposeRule()

    protected val context: Context get() = ApplicationProvider.getApplicationContext()

    /** The activity results the screen asked for: file pickers, share sheets. */
    protected val results = RecordingResults()

    protected fun str(@StringRes id: Int, vararg args: Any): String = context.getString(id, *args)

    protected fun plural(@PluralsRes id: Int, count: Int, vararg args: Any): String =
        context.resources.getQuantityString(id, count, *args)

    /** Draws [content] the way the app does: in the theme, on its background. */
    protected fun show(dark: Boolean = true, content: @Composable () -> Unit) {
        compose.setContent {
            CompositionLocalProvider(LocalActivityResultRegistryOwner provides results) {
                SqlPulseTheme(if (dark) ThemePreference.Dark else ThemePreference.Light) {
                    Surface(modifier = Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
                        content()
                    }
                }
            }
        }
    }

    /** The one node showing [text] (the whole text, or a substring with [substring]). */
    protected fun text(text: String, substring: Boolean = false): SemanticsNodeInteraction =
        compose.onNodeWithText(text, substring = substring, useUnmergedTree = false)

    /** The one node described as [description] (an icon button, mostly). */
    protected fun described(description: String): SemanticsNodeInteraction =
        compose.onNodeWithContentDescription(description)

    /** The node showing [text] inside a dialog window, where the screen behind shows the same words. */
    protected fun inDialog(text: String): SemanticsNodeInteraction =
        compose.onNode(hasText(text) and hasAnyAncestor(isDialog()))

    protected fun tap(text: String, substring: Boolean = false) {
        text(text, substring).performClick()
    }

    /** Scrolls a node of a scrolling column into view first, then taps it. */
    protected fun scrollTap(text: String) {
        text(text).performScrollTo().performClick()
    }

    protected fun tapDescribed(description: String) {
        described(description).performClick()
    }

    /**
     * The text field labelled [label]: a Material field carries its label in its own semantics; a
     * [hu.laurel.sqlpulse.ui.components.LabeledField] draws it as a text above the box, so there
     * the field is the first one after that text in reading order.
     */
    protected fun field(label: String): SemanticsNodeInteraction {
        val own = compose.onAllNodes(hasSetTextAction() and hasText(label)).fetchSemanticsNodes()
        if (own.size == 1) return compose.onNode(hasSetTextAction() and hasText(label))
        return after(label, "text field") { SemanticsActions.SetText in it.config }
    }

    /** One option of a segmented choice (a group of radio buttons) showing [label]. */
    protected fun option(label: String): SemanticsNodeInteraction =
        compose.onNode(hasText(label) and SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.RadioButton))

    /** The switch of the settings row named [label]: the row draws its name, then the switch. */
    protected fun switchBeside(label: String): SemanticsNodeInteraction =
        after(label, "switch") { it.config.getOrNull(SemanticsProperties.Role) == Role.Switch }

    /** The slider set in under the settings row named [label]. */
    protected fun sliderBelow(label: String): SemanticsNodeInteraction =
        after(label, "slider") { SemanticsActions.SetProgress in it.config }

    /**
     * The first node after the text [caption] in reading order (depth first, as the screen reader
     * walks it) that satisfies [wanted]. Positions would not do: a node scrolled out of view has
     * empty bounds.
     */
    private fun after(caption: String, what: String, wanted: (SemanticsNode) -> Boolean): SemanticsNodeInteraction {
        val order = compose.onAllNodes(isRoot(), useUnmergedTree = true).fetchSemanticsNodes()
            .flatMap { it.depthFirst() }
        val start = order.indexOfFirst { node ->
            node.config.getOrNull(SemanticsProperties.Text)?.any { it.text == caption } == true &&
                SemanticsActions.SetText !in node.config
        }
        check(start >= 0) { "no text '$caption'" }
        val target = order.drop(start + 1).firstOrNull(wanted) ?: error("no $what after '$caption'")
        return compose.onNode(SemanticsMatcher("$what after '$caption'") { it.id == target.id }, useUnmergedTree = true)
    }

    private fun SemanticsNode.depthFirst(): List<SemanticsNode> = listOf(this) + children.flatMap { it.depthFirst() }

    companion object {
        /** A node whose click action carries [label]: keys and rows that are only icons or have no text of their own. */
        fun hasClickLabel(label: String) = SemanticsMatcher("onClick label = $label") {
            it.config.getOrNull(SemanticsActions.OnClick)?.label == label
        }
    }
}
