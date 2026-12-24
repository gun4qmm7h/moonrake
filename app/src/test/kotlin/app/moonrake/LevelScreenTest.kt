package app.moonrake

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import app.moonrake.core.level.LevelStep
import app.moonrake.ui.Page
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.robolectric.annotation.Config

/** The Pixel 8 on its side. */
internal const val ON_ITS_SIDE = "w914dp-h411dp-land-420dpi"

class LevelScreenTest : UiTest() {
    private val guide get() = graph.guide

    private fun open(fontScale: Float = 1f) = start(page = Page.Level, fontScale = fontScale)

    /** Everything up to the first result, quickly. */
    private fun measured(fontScale: Float = 1f) {
        printer.pace = 100.0
        open(fontScale)
        tap("The bed is clear"); tap("The nozzle is clean"); tap("Measure"); tap("Start measuring")
        result()
    }

    private fun again() {
        val before = guide.state.value.current
        tap("Measure again"); tap("Start measuring")
        until("there is a new measurement") { guide.state.value.current.let { it != null && it !== before } }
        result()
    }
    /** Back to the map, for a picture. */
    private fun top() = compose.onNode(hasContentDescription("Map of the bed", substring = true)).performScrollTo()
    private fun result() = until("there is a result") { guide.state.value.step == LevelStep.Results && graph.session.state.value.status?.busy == false }

    @Test fun `nothing moves before both ticks and the question`() {
        open()
        see("The bed is clear")
        button("Measure").assertIsNotEnabled()
        see("Tick both first")
        shoot("level_prepare")
        tap("The bed is clear")
        button("Measure").assertIsNotEnabled()
        tap("The nozzle is clean")
        button("The nozzle is clean").assertIsOn()
        button("Measure").assertIsEnabled()
        tap("60\u00B0")
        tap("Measure")
        see("Measure the bed?")
        see("The bed warms up to 60\u00B0 first and stays on.")
        shoot("level_confirm")
        nothingSent()
        // The dialog's button. The arrow at the top is called "Back" as well, but has no text.
        compose.onNode(hasClickAction() and hasText("Back")).performClick()
        nothingSent()
        tap("No"); tap("Measure"); tap("Start measuring")
        untilSent("G28")
        see("Homing")
        assertTrue(sent.none { "HEATER" in it })
    }

    @Test fun `progress while probing`() {
        printer.homed = "xyz"
        open()
        until("homed") { graph.session.state.value.status?.toolhead?.allHomed == true }
        tap("The bed is clear"); tap("The nozzle is clean"); tap("Measure")
        see("The probe touches the bed at 4 points.")
        tap("Start measuring")
        until("the second knob is being measured") { (guide.state.value.step as? LevelStep.Probing)?.done == 1 }
        see("only the emergency stop ends it early")
        shoot("level_probing")
        assertEquals(listOf("SCREWS_TILT_CALCULATE"), sent)
    }

    @Test fun `warming up can be stopped`() {
        printer.pace = 10.0
        open()
        tap("The bed is clear"); tap("The nozzle is clean"); tap("60\u00B0"); tap("Measure"); tap("Start measuring")
        see("Warming the bed")
        until("it is warmer") { (graph.session.state.value.status?.bed?.temperature ?: 0.0) > 30 }
        shoot("level_warming")
        tap("Stop heating")
        see("The bed is clear")
        untilSent("SET_HEATER_TEMPERATURE HEATER=heater_bed TARGET=0")
        assertTrue(sent.none { it == "G28" })
    }

    @Test fun `results say which knob, which way and how far, largest first`() {
        measured()
        see("3 knobs to turn")
        compose.onNode(hasContentDescription("0.55 mm between highest and lowest", substring = true)).assertExists()
        see("Back left: turn counterclockwise, just under half a turn")
        see("Lowers this corner by 0.31 mm")
        see("00:27 on Klipper\u2019s dial, 0.45 turns")
        see("Front right: turn clockwise, three eighths of a turn")
        see("Raises this corner by 0.24 mm")
        see("Back right: turn counterclockwise, ")
        see("Front left: don\u2019t turn")
        // Without scrolling: which side to look from has to be read before any knob is turned.
        compose.onNode(hasText("Seen from above, clockwise moves", substring = true)).assertIsDisplayed()
        compose.onNode(hasText("Back left: turn", substring = true)).assertIsDisplayed()
        shoot("level_results")
        // Ticking off.
        button("Back left: turn counterclockwise, just under half a turn").assertIsOff()
        tap("Back left: turn counterclockwise, just under half a turn")
        button("Back left: turn counterclockwise, just under half a turn").assertIsOn()
        shoot("level_ticked")
        tap("Measure again")
        see("Not ticked off yet: Front right, Back right.")
    }

    @Test fun `measuring again compares with before until it is level enough`() {
        measured()
        printer.turnKnob("back left", 14, false)
        tap("Back left: turn counterclockwise, just under half a turn")
        again()
        see("Getting better: 0.55 mm to 0.39 mm")
        top()
        shoot("level_better")
        printer.tilt(0.0, 0.01, -0.02, 0.0)
        again()
        see("Level enough")
        see("Front right: leave it")
        see("Measure a new mesh")
        top()
        shoot("level_enough")
        tap("Done")
        assertEquals(null, nav.page)
    }

    @Test fun `a bed that gets worse is a warning`() {
        measured()
        printer.turnKnob("back left", 27, true)
        tap("Back left: turn counterclockwise, just under half a turn")
        again()
        see("Turned the wrong way: 0.55 mm to 0.8")
        top()
        shoot("level_worse")
    }

    @Test fun `probe errors are explained and old numbers disappear`() {
        measured()
        printer.failProbeIn = 2
        tap("Measure again"); tap("Start measuring")
        see("The probe did not touch the bed")
        see("No trigger on probe after full movement")
        gone("Back left")
        shoot("level_error")
        tap("Try again"); see("Measure the bed?"); tap("Start measuring")
        result()
        see("Back left: turn counterclockwise")
    }

    @Test fun `numbers from an earlier run are not shown after somebody else measured`() {
        measured()
        printer.turnKnob("back left", 10, false)
        printer.script("SCREWS_TILT_CALCULATE") {}
        see("The bed was measured again")
        gone("Back left")
    }

    @Test fun `not during a print`() {
        printer.printing("bracket_v4.gcode", 0.45)
        open()
        see("Not during a print")
        shoot("level_printing")
        nothingSent()
    }

    @Test fun `without the config section it says what to add`() {
        printer.hasScrews = false
        open()
        see("No knob positions configured")
        see("[screws_tilt_adjust]")
        shoot("level_not_configured")
    }

    @Test fun `large text`() {
        measured(fontScale = 1.6f)
        see("Back left: turn counterclockwise")
        shoot("level_large_text")
    }

    @Config(qualifiers = ON_ITS_SIDE)
    @Test fun `on its side`() {
        measured()
        shoot("level_landscape")
        button("Measure again").performScrollTo()
        shoot("level_landscape_end")
    }
}
