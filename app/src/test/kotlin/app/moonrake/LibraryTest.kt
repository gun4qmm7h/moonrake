package app.moonrake

import androidx.activity.ComponentActivity
import androidx.activity.ComponentDialog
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
import androidx.compose.ui.test.performTextReplacement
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

    /** Scrolls a long list to a row and taps it. Rows further down do not exist until then. */
    fun tapRow(name: String) {
        until("the list is here") { compose.onAllNodes(hasScrollToNodeAction()).fetchSemanticsNodes().isNotEmpty() }
        compose.onNode(hasScrollToNodeAction()).performScrollToNode(hasText(name))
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

    /** The button that starts a print in the confirmation. */
    val start: String get() = Asks.startPrint(Ui(graph.model, nav), "x.gcode").yes

    /** Requests to the mock that change something. */
    val changes: List<String>
        get() = mock.calls.map { it.method }.filter { it.startsWith("printer.print") || it == "printer.gcode.script" || it == "printer.emergency_stop" || it.endsWith("restart") || it.endsWith("delete_file") }

    fun nothingChanged() = assertEquals(emptyList<String>(), changes)

    fun reconnected() = until("the connection is back") { graph.session.state.value.live }
}
