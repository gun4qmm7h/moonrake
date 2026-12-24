package app.moonrake

import android.view.ViewGroup
import androidx.activity.ComponentActivity
import androidx.activity.ComponentDialog
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasScrollToNodeAction
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.onLast
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTextReplacement
import androidx.core.graphics.Insets
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.test.runner.lifecycle.ActivityLifecycleMonitorRegistry
import androidx.test.runner.lifecycle.Stage
import app.moonrake.ui.Ui
import app.moonrake.ui.parts.Asks
import org.junit.Assert.assertEquals
import org.robolectric.shadows.ShadowDialog

/** What the tests for files, macros, the console and the history have in common. */
abstract class LibraryTest : UiTest() {
    /** The last button of that name, which is the one in the sheet or dialog on top and not the tab or row below. */
    fun top(name: String): SemanticsNodeInteraction {
        val match = hasClickAction() and (hasText(name) or hasContentDescription(name))
        until("there is a \"$name\" button") { compose.onAllNodes(match).fetchSemanticsNodes().isNotEmpty() }
        return compose.onAllNodes(match).onLast()
    }

    fun tapTop(name: String) { top(name).performClick(); compose.waitForIdle() }

    /** Scrolls the list to a row. Rows further down do not exist until then. */
    fun scrollTo(name: String) {
        until("the list is here") { compose.onAllNodes(hasScrollToNodeAction()).fetchSemanticsNodes().isNotEmpty() }
        compose.onNode(hasScrollToNodeAction()).performScrollToNode(hasText(name))
        compose.waitForIdle()
    }

    fun tapRow(name: String) {
        scrollTo(name)
        compose.onNode(hasClickAction() and hasText(name) and hasAnyAncestor(hasScrollToNodeAction())).performClick()
        compose.waitForIdle()
    }

    /** Fills in the field with that label. */
    fun type(label: String, text: String) {
        compose.onAllNodes(hasSetTextAction() and hasContentDescription(label)).onLast().performTextReplacement(text)
        compose.waitForIdle()
    }

    /** The system's back gesture. It goes to the sheet or dialog on top, if there is one. */
    fun back() {
        compose.runOnUiThread {
            val top = ShadowDialog.getLatestDialog()?.takeIf { it.isShowing } as? ComponentDialog
            val activity = ActivityLifecycleMonitorRegistry.getInstance().getActivitiesInStage(Stage.RESUMED).first() as ComponentActivity
            (top?.onBackPressedDispatcher ?: activity.onBackPressedDispatcher).onBackPressed()
        }
        compose.waitForIdle()
    }

    /** Opens the on-screen keyboard as far as the layout is concerned: Android reports how much of the screen it covers. */
    fun keyboard(height: Int) {
        val density = activity.resources.displayMetrics.density
        val open = Insets.of(0, 0, 0, (height * density).toInt())
        val bar = Insets.of(0, 0, 0, (24 * density).toInt())
        compose.runOnUiThread {
            val content = (activity.findViewById<ViewGroup>(android.R.id.content)).getChildAt(0)
            val insets = WindowInsetsCompat.Builder().setInsets(WindowInsetsCompat.Type.ime(), open).setVisible(WindowInsetsCompat.Type.ime(), height > 0)
                .setInsets(WindowInsetsCompat.Type.navigationBars(), bar).setVisible(WindowInsetsCompat.Type.navigationBars(), true).build()
            ViewCompat.dispatchApplyWindowInsets(content, insets)
        }
        compose.waitForIdle()
    }

    /** Lets real time pass, to be sure that something does not happen. */
    fun rest(ms: Long = 300) { Thread.sleep(ms); compose.waitForIdle() }

    /** Presses a button without touching it, like a screen reader. No highlight is left in the next picture then. */
    fun press(name: String) { top(name).performSemanticsAction(SemanticsActions.OnClick); compose.waitForIdle() }

    /** The button that starts a print in the confirmation. */
    val start: String get() = Asks.startPrint(Ui(graph.model, nav), "x.gcode").yes

    /** Requests to the mock that change something. */
    val changes: List<String>
        get() = mock.calls.map { it.method }.filter { it.startsWith("printer.print") || it == "printer.gcode.script" || it == "printer.emergency_stop" || it.endsWith("restart") || it.endsWith("delete_file") }

    fun nothingChanged() = assertEquals(emptyList<String>(), changes)

    fun reconnected() = until("the connection is back") { graph.session.state.value.live }
}
