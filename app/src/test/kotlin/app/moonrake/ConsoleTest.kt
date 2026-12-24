package app.moonrake

import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.getBoundsInRoot
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasScrollToIndexAction
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performImeAction
import androidx.compose.ui.test.performScrollToIndex
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeDown
import androidx.compose.ui.unit.dp
import app.moonrake.core.alerts.KlippyState
import app.moonrake.ui.Page
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.robolectric.RuntimeEnvironment

class ConsoleTest : LibraryTest() {
    private val entry: SemanticsNodeInteraction get() = compose.onNode(hasSetTextAction() and hasContentDescription("Command"))
    private val typed: String get() = entry.fetchSemanticsNode().config.getOrNull(SemanticsProperties.EditableText)?.text.orEmpty()
    private val log: SemanticsNodeInteraction get() = compose.onAllNodes(hasScrollToIndexAction())[0]

    private fun count(text: String) = compose.onAllNodes(hasText(text, substring = true) and !hasSetTextAction()).fetchSemanticsNodes().size
    private fun marked(text: String, mark: String) = until("\"$text\" is marked with \"$mark\"") { compose.onAllNodes(hasText(text, substring = true) and hasContentDescription(mark)).fetchSemanticsNodes().isNotEmpty() }
    private fun enter(line: String) { type("Command", line); entry.performImeAction() }

    /** Something said by the printer that no command of the app caused. */
    private fun says(vararg lines: String) = lines.forEach { l -> mock.printer.onResponse(l) }

    @Test fun `what was said before is there, and new lines follow`() {
        says("// said before")
        start(page = Page.Console)
        see("said before")
        says("// said now", "B:60.2 /60.0 T0:215.4 /215.0", "// and after")
        see("said now"); see("and after")
        assertFalse("hidden unless asked for", shows("T0:215.4"))
        nothingChanged()
    }

    @Test fun `a line is sent once and answered`() {
        start(page = Page.Console)
        top("Send").assertIsNotEnabled()
        type("Command", "m117 hello")
        tapTop("Send"); tapTop("Send")
        see("echo: hello")
        marked("m117 hello", "Sent")
        assertEquals("", typed)
        enter(" status ")
        see("Klipper state: Ready")
        rest()
        assertEquals(listOf("m117 hello", "status"), sent)
    }

    @Test fun `errors are marked and shown once`() {
        start(page = Page.Console)
        enter("FOO")
        marked("Unknown command:\"FOO\"", "Error")
        printer.nextError = "Requested temperature (300.0) out of range (0.0:260.0)"
        enter("M104 S300")
        marked("Requested temperature (300.0)", "Error")
        rest()
        assertEquals("neither twice nor in the bar at the bottom", 1, count("Requested temperature"))
    }

    @Test fun `a reason that Klipper does not give itself is added`() {
        start(page = Page.Console)
        printer.vanish()
        see("Klipper is not running"); see("It cannot take commands now.")
        enter("M117 hi")
        marked("Klippy Disconnected", "Error")
        assertEquals("", typed)
        nothingSent()
    }

    @Test fun `completion from the printer's own list, which sends nothing`() {
        session()
        val before = sent
        start(page = Page.Console)
        see("Must home axis first")
        type("Command", "set")
        see("Sets a heater temperature")
        shoot("console_completion")
        type("Command", "mesh")
        tap("BED_MESH_CALIBRATE")
        assertEquals("BED_MESH_CALIBRATE ", typed)
        type("Command", "load")
        see("Heat and feed filament"); see("Heat and pull the filament out")
        tap("LOAD_FILAMENT")
        see("Default 200")
        tap("TEMP=")
        assertEquals("LOAD_FILAMENT TEMP=", typed)
        gone("Default 200")
        assertEquals(before, sent); nothingChanged()
    }

    @Test fun `earlier commands can be picked again`() {
        start(page = Page.Console)
        enter("M117 first"); see("echo: first")
        enter("M118 second"); see("echo: second")
        press("Earlier commands")
        shoot("console_earlier")
        assertEquals("in the log and in the list", 2, count("M117 first"))
        compose.onNode(hasText("M117 first") and hasClickAction()).performClick()
        assertEquals("M117 first", typed)
        assertEquals("the list is closed", 1, count("M118 second"))
        assertEquals(2, sent.size)
        tapTop("Send")
        until("it is sent again") { sent.size == 3 }
        assertEquals("M117 first", sent.last())
    }

    @Test fun `during a print it asks first`() {
        printer.printing("bracket_v4.gcode", 0.45)
        start(page = Page.Console)
        enter("M106 S0")
        see("Send it during the print?"); see("M106 S0 takes effect in the middle of the print")
        shoot("console_printing")
        tapTop("Back")
        assertEquals("the line is still there", "M106 S0", typed)
        nothingSent()
        tapTop("Send"); tapTop("Send")
        untilSent("M106 S0")
        printer.pauseNow()
        until("the pause") { graph.session.state.value.status?.print?.state?.name == "Paused" }
        enter("LOAD_FILAMENT")
        see("Send it during the pause?")
        assertEquals(listOf("M106 S0"), sent)
    }

    @Test fun `M112 is the emergency stop, and a restart brings Klipper back`() {
        start(page = Page.Console)
        enter(" m112 ;now")
        see("Emergency stop?")
        nothingChanged()
        tapTop("Stop now")
        see("Klipper has stopped"); see("FIRMWARE_RESTART starts it again.")
        assertEquals(listOf("printer.emergency_stop"), changes)
        marked("m112 ;now", "Sent")
        type("Command", "firm")
        shoot("console_stopped")
        tap("FIRMWARE_RESTART"); tapTop("Send")
        see("Restart Klipper?")
        assertEquals(1, changes.size)
        tapTop("Restart")
        reconnected()
        gone("Klipper has stopped"); gone("Klipper is not running")
        rest()
        assertEquals("the answer that was cut off is no error", 0, count("Klippy Disconnected"))
        assertEquals("ready", printer.klippy)
    }

    @Test fun `a restart during a print says what it costs`() {
        printer.printing("bracket_v4.gcode", 0.45)
        start(page = Page.Console)
        enter("RESTART;now")
        see("The running print is lost.")
        tapTop("Back")
        nothingSent()
    }

    @Test fun `movement asks first, also when it hides in a macro`() {
        start(page = Page.Console)
        enter("g28 x")
        see("Send g28 x?"); see("Keep your hands clear")
        tapTop("Back")
        enter("ZPROBE")
        see("Send ZPROBE?")
        nothingSent()
        tapTop("Back")
        enter("M84")
        untilSent("M84")
        assertEquals(listOf("M84"), sent)
    }

    @Test fun `a print that starts while the question is open is not overlooked`() {
        start(page = Page.Console)
        enter("G28")
        see("Send G28?")
        printer.printing("bracket_v4.gcode", 0.1)
        until("the print is known") { graph.session.state.value.status?.print?.state?.active == true }
        tapTop("Send")
        see("Send it during the print?")
        nothingSent()
        tapTop("Send")
        untilSent("G28")
    }

    @Test fun `it shows what the printer is still busy with`() {
        printer.pace = 4.0
        start(page = Page.Console)
        enter("G28"); tapTop("Send")
        marked("G28", "Running")
        marked("G28", "Sent")
    }

    @Test fun `a refusal is not missed on another tab`() {
        printer.pace = 4.0
        start(page = Page.Console)
        enter("G28"); tapTop("Send")
        untilSent("G28")
        printer.nextError = "Extruder not hot enough" // For the line that waits until homing is done.
        enter("M117 x")
        tap("Back")
        see("Extruder not hot enough")
        tap("More, new errors in the console"); tap("Console")
        marked("Extruder not hot enough", "Error")
    }

    @Test fun `without a connection the log stays readable and nothing is kept to be sent`() {
        says("// probe: at 117.000,117.000 bed will contact at z=0.012500", "!! Must home axis first: 10.000 10.000 5.000 [0.000]")
        start(page = Page.Console)
        see("Must home axis first")
        type("Command", "M117 later")
        mock.down()
        see("Offline"); see("Try now")
        see("Must home axis first")
        top("Send").assertIsNotEnabled()
        entry.performImeAction()
        assertEquals("M117 later", typed)
        shoot("console_offline")
        mock.up()
        tap("Try now")
        reconnected()
        gone("Offline")
        rest()
        nothingSent(); nothingChanged()
        assertEquals("M117 later", typed)
        top("Send").assertIsEnabled()
    }

    @Test fun `the connection is lost while a question is open`() {
        start(page = Page.Console)
        see("Nothing here yet")
        enter("G28")
        see("Send G28?")
        mock.down()
        until("it is noticed") { !graph.session.state.value.online }
        tapTop("Send")
        marked("Nothing was sent", "Error")
        assertEquals("back in the field", "G28", typed)
        mock.up()
        reconnected()
        rest()
        nothingSent(); nothingChanged()
    }

    @Test fun `the connection is lost before the answer`() {
        printer.pace = 0.2
        start(page = Page.Console)
        enter("G28"); tapTop("Send")
        untilSent("G28")
        mock.down()
        marked("The connection dropped before the printer answered.", "Error")
        assertEquals("it may have arrived, so it is not offered again", "", typed)
        mock.up()
        reconnected()
        rest()
        assertEquals(listOf("G28"), sent)
    }

    @Test fun `new lines do not disturb reading back`() {
        says(*Array(80) { "// line $it." })
        start(page = Page.Console)
        see("line 79.")
        says("// line 80.")
        see("line 80.")
        log.performTouchInput { swipeDown(startY = top + 100f, endY = bottom - 100f, durationMillis = 400) }
        see("Latest")
        assertFalse(shows("line 80."))
        /** The lines in view with their position. */
        fun view() = compose.onAllNodes(hasText("line ", substring = true) and !hasClickAction()).fetchSemanticsNodes().filter { it.boundsInRoot.height > 0 }
            .associate { it.config[SemanticsProperties.Text].single().text to it.boundsInRoot.top }
        val before = view()
        assertTrue("$before", before.size > 20)
        says("// line 81.", "// line 82.")
        see("2 new lines")
        // The list may also hold lines ready that are out of view.
        assertEquals(before, view().filterKeys { it in before })
        shoot("console_reading_back")
        tap("2 new lines")
        see("line 82."); gone("Latest")
        says("// line 83.")
        see("line 83.")
    }

    @Test fun `sending goes to the end of the log`() {
        says(*Array(80) { "// line $it." })
        start(page = Page.Console)
        see("line 79.")
        log.performScrollToIndex(60)
        see("Latest")
        enter("M117 here")
        see("echo: here"); gone("Latest")
    }

    @Test fun `only so much is kept`() {
        start(page = Page.Console)
        see("Nothing here yet")
        says(*Array(700) { "// line $it." })
        see("line 699.")
        assertEquals(500, graph.model.console.state.value.lines.size)
    }

    @Test fun `temperature reports can be shown`() {
        start(page = Page.Console)
        says("// something", "B:60.2 /60.0 T0:215.4 /215.0")
        see("something")
        tap("Console options")
        shoot("console_options")
        tapTop("Hide temperature reports")
        back()
        see("T0:215.4")
        assertFalse(graph.settings.now.hideTemperatures)
    }

    @Test fun `what has been typed survives a look at another tab`() {
        start(page = Page.Console)
        type("Command", "SET_HEATER_TEMPERATURE HEATER=")
        tap("Back"); see("Choose a file")
        tap("More"); tap("Console")
        assertEquals("SET_HEATER_TEMPERATURE HEATER=", typed)
        nothingSent()
    }

    @Test fun `nothing said yet, or no way to know`() {
        start(page = Page.Console)
        see("Nothing here yet")
        shoot("console_empty")
    }

    @Test fun `the store cannot be read`() {
        mock.missing = setOf("server.gcode_store")
        start(page = Page.Console)
        see("Could not read the console")
        shoot("console_error")
        says("// alive")
        see("alive"); see("Earlier lines are missing.")
        enter("M117 still works")
        see("echo: still works")
        mock.missing = emptySet()
        tap("Try again")
        gone("Earlier lines are missing.")
        see("alive")
    }

    @Test fun `the printer cannot be reached at all`() {
        mock.down()
        start(page = Page.Console, live = false)
        see("Offline")
        assertFalse("no field", compose.onAllNodes(hasSetTextAction()).fetchSemanticsNodes().isNotEmpty())
    }

    @Test fun `with the keyboard open there is room for the log`() {
        session()
        start(page = Page.Console)
        see("Must home axis first")
        type("Command", "bed")
        see("Perform Mesh Bed Leveling")
        keyboard(320)
        val bottom = entry.getBoundsInRoot().bottom
        assertTrue("the field sits right above the keyboard, at $bottom", bottom > 560.dp && bottom <= (914 - 320).dp)
        assertTrue("a good part of the log is visible", log.getBoundsInRoot().let { it.bottom - it.top } > 150.dp)
        shoot("console_keyboard")
        keyboard(0)
        until("the field is at the bottom again") { entry.getBoundsInRoot().bottom > 800.dp }
    }

    @Test fun `on its side, with the keyboard open, the field stays in view`() {
        RuntimeEnvironment.setQualifiers("w914dp-h411dp-land-420dpi")
        session()
        start(page = Page.Console)
        see("Must home axis first")
        keyboard(200)
        type("Command", "set")
        see("Sets a heater temperature")
        val at = entry.getBoundsInRoot()
        assertTrue("$at", at.bottom <= (411 - 200).dp && at.bottom - at.top >= 48.dp)
        shoot("console_on_its_side")
    }

    @Test fun `an ordinary session`() {
        session()
        start(page = Page.Console)
        see("Must home axis first")
        until("Klipper is known to be ready") { graph.session.state.value.klippy == KlippyState.Ready }
        shoot("console")
    }

    @Test fun `large text`() {
        session()
        start(page = Page.Console, fontScale = 1.6f)
        type("Command", "load")
        see("Heat and feed filament")
        shoot("console_large_text")
    }

    /** Leveling the bed, a typo and a refused move, from another client. */
    private fun session() {
        printer.pace = 200.0
        for (l in listOf("M118 Bed is ready", "G28", "SCREWS_TILT_CALCULATE", "SCREWS_TILT_CALCULATED")) mock.sendElsewhere(l)
        printer.nextError = "Must home axis first: 10.000 10.000 5.000 [0.000]"
        mock.sendElsewhere("G1 X10 Y10 Z5 F6000")
        printer.lines.clear()
        printer.pace = 1.0
    }
}
