package app.moonrake

import androidx.activity.ComponentActivity
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.AndroidComposeTestRule
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.lifecycle.Lifecycle
import androidx.test.ext.junit.rules.ActivityScenarioRule
import app.moonrake.ui.Page
import app.moonrake.ui.Tab
import app.moonrake.ui.move.down
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowSystemClock
import java.time.Duration

class MoveTest : UiTest() {
    private val open get() = graph.controls.lock.value.isOpen(graph.model.now())
    private val moves get() = sent.filter { it.startsWith("G1 ") }

    /** The printer stands at a known place with all axes homed. */
    private fun homed(x: Double = 105.0, y: Double = 117.5, z: Double = 20.0) { printer.homed = "xyz"; printer.pos = doubleArrayOf(x, y, z, 0.0) }
    private fun hot() { printer.nozzleTemp = 205.0; printer.nozzleTarget = 205.0 }
    private fun show(fontScale: Float = 1f) { start(Tab.Move, fontScale = fontScale); see("Home all") }
    private fun idle() = until("the printer is idle") { graph.session.state.value.status?.busy == false }

    private fun unlock() {
        tap("Unlock"); tap("Unlock now")
        until("movement is unlocked") { open }
        see("Movement is unlocked")
    }

    /** The app's clock stands still in tests unless it is moved. */
    private fun later(seconds: Long) = ShadowSystemClock.advanceBy(Duration.ofSeconds(seconds))

    /** The display goes dark or another app comes to the front, and then back. */
    @Suppress("UNCHECKED_CAST")
    private fun away(meanwhile: () -> Unit) {
        val app = (compose as AndroidComposeTestRule<ActivityScenarioRule<ComponentActivity>, ComponentActivity>).activityRule.scenario
        app.moveToState(Lifecycle.State.CREATED)
        meanwhile()
        app.moveToState(Lifecycle.State.RESUMED)
    }

    private fun quick(name: String) = compose.onNode(hasClickAction() and hasContentDescription(name)).performClick()
    private fun has(name: String) = compose.onAllNodes(hasClickAction() and (hasText(name) or hasContentDescription(name))).fetchSemanticsNodes().isNotEmpty()

    @Test fun `homing asks first, and nothing can move before it`() {
        show()
        see("X, not homed")
        see("Home the printer first")
        button("Nozzle 10 mm to the right").assertIsNotEnabled()
        button("Nozzle 10 mm up").assertIsNotEnabled()
        shoot("move_not_homed")
        tap("Home all")
        see("Home all axes?")
        nothingSent()
        shoot("move_home_confirm")
        tap("Home")
        untilSent("G28")
        see("Homing")
        button("Nozzle 10 mm to the right").assertIsNotEnabled()
        shoot("move_homing")
        see("159.0")
        gone("not homed")
        idle(); see("Movement is locked")
        until("the arrows can be used") { runCatching { button("Nozzle 10 mm to the right").assertIsEnabled() }.isSuccess }
        assertFalse("homing does not unlock the arrows", open)
        assertEquals(listOf("G28"), sent)
        tap("Home Z")
        see("Home Z?")
        tap("Home")
        untilSent("G28 Z")
    }

    @Test fun `one question, then every tap moves`() {
        homed()
        show()
        see("105.0")
        shoot("move_locked")
        quick("Nozzle 10 mm to the right")
        see("Unlock movement?")
        nothingSent()
        shoot("move_unlock_confirm")
        tap("Unlock now")
        until("movement is unlocked") { open }
        nothingSent() // The tap that asked does not count as a move.
        see("Movement is unlocked for 60 seconds")
        repeat(3) { quick("Nozzle 10 mm to the right") }
        until("all three taps were sent: $sent") { moves.size == 3 }
        see("135.0")
        assertEquals(List(3) { "G1 X10 F6000" }, moves)
        quick("Nozzle 10 mm to the front")
        quick("Nozzle 10 mm up")
        until("five moves were sent: $sent") { moves.size == 5 }
        assertEquals(listOf("G1 Y-10 F6000", "G1 Z10 F300"), moves.drop(3))
        see("107.5"); see("30.00")
        shoot("move_unlocked")
        tap("0.1 mm")
        quick("Nozzle 0.1 mm down")
        untilSent("G1 Z-0.1 F300")
        see("29.90")
    }

    @Test fun `it locks again by itself, by hand, and on leaving`() {
        homed()
        show()
        unlock()
        later(51)
        see("Movement is unlocked for 9 seconds")
        shoot("move_locking_soon")
        quick("Nozzle 10 mm to the left")
        see("Movement is unlocked for 60 seconds") // A move starts the minute again.
        later(61)
        see("Movement is locked")
        assertFalse(open)
        val before = moves.size
        quick("Nozzle 10 mm to the left")
        see("Unlock movement?")
        tap("Unlock now")
        until("movement is unlocked") { open }
        assertEquals("the question itself moves nothing", before, moves.size)
        tap("Lock")
        assertFalse(open)
        see("Movement is locked")

        unlock()
        compose.runOnIdle { nav.show(Tab.Print) }
        see("Ready")
        assertFalse("another tab", open)
        compose.runOnIdle { nav.show(Tab.Move) }
        see("Movement is locked")
        unlock()
        tap("Level the bed")
        assertEquals(Page.Level, nav.page)
        assertFalse("another page", open)
        assertEquals(before, moves.size)
    }

    @Test fun `it locks when the display goes dark`() {
        homed()
        show()
        unlock()
        away { assertFalse(open) }
        see("Movement is locked")
        quick("Nozzle 10 mm to the left")
        see("Unlock movement?")
        nothingSent()
    }

    @Test fun `large steps stay small for Z, and no move goes past the limits`() {
        homed(x = 220.0, z = 4.0)
        show()
        tap("50 mm")
        unlock()
        assertTrue(has("Nozzle 10 mm up") && !has("Nozzle 50 mm up"))
        shoot("move_large_step")
        quick("Nozzle 50 mm to the right")
        untilSent("G1 X15 F6000") // 235 is the end of the axis.
        see("235.0")
        idle()
        quick("Nozzle 50 mm to the right")
        see("X is already at its limit")
        // A large step stops short of the bed. It takes a second tap to go all the way, and none goes below 0, although
        // the config allows Z down to -3.
        quick("Nozzle 3 mm down")
        untilSent("G1 Z-3 F300")
        see("1.00")
        quick("Nozzle 1 mm down")
        untilSent("G1 Z-1 F300")
        see("0.00")
        quick("Nozzle 1 mm down")
        see("Z is already at its limit")
        assertEquals(listOf("G1 X15 F6000", "G1 Z-3 F300", "G1 Z-1 F300"), moves)
    }

    @Test fun `how far one tap lowers the nozzle`() {
        assertEquals(10.0, down(10.0, 20.0), 1e-9)
        assertEquals("from where homing leaves it", 9.0, down(10.0, 10.0), 1e-9)
        assertEquals(1.0, down(10.0, 1.0), 1e-9)
        assertEquals("small steps are meant as they are", 1.0, down(1.0, 1.5), 1e-9)
        assertEquals(0.1, down(0.1, 0.4), 1e-9)
    }

    @Test fun `nothing moves during a print, and the reason is shown`() {
        printer.printing("bracket_v4.gcode", 0.45)
        show()
        see("Movement is off while a print is running.")
        for (b in listOf("Home all", "Home X", "Unlock", "Nozzle 10 mm to the left", "Nozzle 10 mm up", "Extrude", "Retract", "Load", "Unload", "Turn the motors off")) button(b).assertIsNotEnabled()
        see("Pause the print to change filament.")
        shoot("move_printing")
        nothingSent()
    }

    @Test fun `a print that starts takes the permission away`() {
        homed(); hot()
        show()
        unlock()
        printer.printing("bracket_v4.gcode", 0.1)
        see("Movement is off while a print is running.")
        until("movement is locked") { !open }
        button("Nozzle 10 mm to the left").assertIsNotEnabled()
        nothingSent()
    }

    @Test fun `during a pause only filament moves`() {
        printer.printing("bracket_v4.gcode", 0.45, paused = true)
        show()
        see("only filament can be changed now")
        button("Nozzle 10 mm to the left").assertIsNotEnabled()
        button("Home all").assertIsNotEnabled()
        shoot("move_paused")
        tap("Extrude")
        see("Unlock the extruder?")
        nothingSent()
        tap("Unlock now")
        see("Unlocked for 60 s")
        tap("Extrude")
        untilSent("G1 E10 F180")
        button("Nozzle 10 mm to the left").assertIsNotEnabled()
        assertEquals(1, moves.size)
    }

    @Test fun `a cold nozzle does not extrude`() {
        homed()
        show()
        see("Nozzle 24\u00B0")
        see("Too cold. Filament moves from 170\u00B0 on.")
        button("Extrude").assertIsNotEnabled()
        button("Retract").assertIsNotEnabled()
        tap("Nozzle 24\u00B0")
        tap("Set to 210\u00B0")
        untilSent("SET_HEATER_TEMPERATURE HEATER=extruder TARGET=210")
        see("Warming up to 210\u00B0")
        button("Extrude").assertIsNotEnabled()
        printer.nozzleTemp = 209.0
        see("Set to 210\u00B0")
        until("the nozzle is hot enough") { runCatching { button("Extrude").assertIsEnabled() }.isSuccess }
        tap("25 mm")
        tap("Retract")
        see("Unlock movement?")
        assertEquals(0, moves.size)
        tap("Unlock now")
        until("movement is unlocked") { open }
        tap("Retract")
        untilSent("G1 E-25 F180")
        compose.onNode(hasClickAction() and hasText("Load")).performScrollTo()
        shoot("move_filament")
    }

    @Test fun `loading runs the printer's own macro at the chosen temperature`() {
        homed(); hot(); printer.pace = 20.0
        show()
        tap("Load")
        see("LOAD_FILAMENT macro")
        see("205\u00B0") // Not the macro's 200, because the nozzle is already set to something else.
        nothingSent()
        shoot("move_load")
        tap("Nozzle temperature, more")
        tap("Load now")
        untilSent("LOAD_FILAMENT TEMP=210")
        see("Filament is loaded.")
        assertFalse("needs no unlocking and does not do it either", open)
    }

    @Test fun `without the macros there are no buttons for them`() {
        homed(); printer.hiddenMacros = setOf("LOAD_FILAMENT", "UNLOAD_FILAMENT")
        show()
        see("Extrude")
        assertTrue(!has("Load") && !has("Unload"))
    }

    @Test fun `switching the motors off asks, and the axes are unknown afterwards`() {
        homed()
        show()
        unlock()
        tap("Turn the motors off")
        see("has to home again")
        nothingSent()
        shoot("move_motors_off")
        tap("Motors off")
        untilSent("M84")
        see("X, not homed")
        until("movement is locked") { !open }
    }

    @Test fun `the way to the bed tools`() {
        printer.hasScrews = false
        show()
        see("Not set up in Klipper yet")
        tap("Bed mesh")
        assertEquals(Page.Bed, nav.page)
    }

    @Test fun `large text`() {
        homed()
        show(fontScale = 1.6f)
        shoot("move_large_text")
        compose.onNode(hasClickAction() and hasText("Turn the motors off")).performScrollTo()
        shoot("move_large_text_end")
    }

    @Config(qualifiers = ON_ITS_SIDE)
    @Test fun `on its side`() {
        homed(); hot()
        show()
        unlock()
        shoot("move_landscape")
        compose.onNode(hasClickAction() and hasText("Turn the motors off")).performScrollTo()
        shoot("move_landscape_end")
    }
}
