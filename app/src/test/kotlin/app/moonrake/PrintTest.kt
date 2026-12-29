package app.moonrake

import app.moonrake.core.session.Link
import app.moonrake.core.session.LastSeen
import app.moonrake.core.session.SessionState
import app.moonrake.data.CameraTint
import app.moonrake.data.SettingsStore
import app.moonrake.mock.MockCamera
import app.moonrake.ui.Page
import app.moonrake.ui.Tab
import app.moonrake.ui.camera.sideways
import app.moonrake.ui.parts.LinkText
import app.moonrake.ui.print.PrintText
import androidx.compose.ui.test.performClick
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

class PrintTest : UiTest() {
    private fun hot() { printer.nozzleTemp = 210.0; printer.nozzleTarget = 210.0; printer.bedTemp = 60.0; printer.bedTarget = 60.0; printer.fan = 0.89; printer.zOffset = -0.05 }

    @Test fun printing() {
        hot(); printer.printing("bracket_v4.gcode", 0.45)
        start(); see("left")
        shoot("print_printing")
        text("45 percent").performClick()
        see("Done around")
        shoot("print_details")
    }

    @Test fun `the camera is part of the status`() {
        mock.camera = MockCamera.Working
        hot(); printer.printing("bracket_v4.gcode", 0.45)
        start(); see("45 percent"); see("Live picture from printer")
        shoot("print_camera")
        text("Live picture from printer").performClick()
        see("full screen")
        assertEquals(Page.Camera, nav.page)
        shoot("camera_full")
        tap("Hue")
        for (t in CameraTint.entries) {
            tap(t.label)
            assertEquals(t, graph.settings.now.cameraTint)
            shoot("camera_${t.name.lowercase()}")
        }
        assertEquals("kept for the next start", CameraTint.Blue, SettingsStore(RuntimeEnvironment.getApplication().getSharedPreferences("settings", 0)).now.cameraTint)
        tap("Original colors")
        assertNull(graph.settings.now.cameraTint)
        compose.runOnIdle { nav.back() }
        gone("full screen"); see("45 percent")
    }

    @Test fun `the full screen picture follows the side the phone is held on`() {
        assertEquals(90f, sideways(270)); assertEquals(-90f, sideways(90))
        for (upright in listOf(-1, 0, 30, 180, 350)) assertNull(sideways(upright))
    }

    @Config(qualifiers = "w914dp-h411dp-land-420dpi")
    @Test fun `the camera on its side`() {
        mock.camera = MockCamera.Working
        start(page = Page.Camera); see("full screen")
        shoot("camera_full_landscape")
    }

    @Test fun `almost done`() {
        hot(); printer.printing("bracket_v4.gcode", 0.92)
        start(); see("92 percent")
        shoot("print_almost_done")
    }

    @Test fun finished() {
        hot(); printer.printing("bracket_v4.gcode", 0.99)
        start(); see("99 percent")
        printer.finishNow()
        see("Finished"); see("100 percent")
        shoot("print_finished")
        tap("Print again")
        see("Start printing?"); nothingSent()
        tap("Start")
        until("the print starts again") { graph.session.state.value.status?.print?.state?.active == true }
    }

    @Test fun `idle and preheating`() {
        start(); see("Ready")
        shoot("print_idle")
        tap("Preheat")
        shoot("print_preheat")
        tap("PLA")
        untilSent("SET_HEATER_TEMPERATURE HEATER=extruder TARGET=210")
        untilSent("SET_HEATER_TEMPERATURE HEATER=heater_bed TARGET=60")
        see("of 210°"); see("of 60°")
        tap("Choose a file")
        assertEquals(Tab.Files, nav.tab)
    }

    @Test fun `Cancel on Obico's warning asks first`() {
        printer.printing("bracket_v4.gcode", 0.45)
        start()
        graph.model.cancelAsked.value = "bracket_v4.gcode"
        see("Cancel this print?")
        assertEquals("printing", printer.state)
    }

    @Test fun `pausing, resuming and cancelling`() {
        hot(); printer.printing("bracket_v4.gcode", 0.45)
        start(); see("Pause")
        tap("Pause")
        see("Resume"); see("Paused")
        shoot("print_paused")
        tap("Resume")
        see("Pause")
        tap("Cancel")
        see("Cancel this print?")
        shoot("print_confirm_cancel")
        tap("Keep")
        gone("Cancel this print?")
        assertEquals(listOf("PAUSE", "RESUME"), sent)
        tap("Cancel"); tap("Cancel print")
        untilSent("CANCEL_PRINT")
        see("Cancelled")
        shoot("print_cancelled")
    }

    @Test fun `a failed print says why`() {
        hot(); printer.printing("bracket_v4.gcode", 0.45)
        start(); see("45 percent")
        printer.failNow("Move out of range: 240.000 100.000 0.200 [0.000]")
        see("Failed"); see("Move out of range")
        shoot("print_failed")
    }

    @Test fun `a heater is set in a sheet and never above the limit`() {
        start()
        tap("Nozzle")
        see("heater off")
        shoot("print_nozzle")
        tap("ABS 250°")
        repeat(15) { tap("Nozzle, more") }
        see("Set to 260°")
        tap("Set to 260°")
        untilSent("SET_HEATER_TEMPERATURE HEATER=extruder TARGET=260")
    }

    @Test fun `switching the nozzle off during a print asks again`() {
        hot(); printer.printing("bracket_v4.gcode", 0.45)
        start()
        tap("Nozzle"); tap("Turn off")
        see("Turn the nozzle off during a print?")
        nothingSent()
        tap("Keep")
        nothingSent()
    }

    @Test fun `fan, speed, flow and Z offset`() {
        hot(); printer.printing("bracket_v4.gcode", 0.45)
        start()
        tap("Fan"); shoot("print_fan"); tap("50%"); tap("Set to 50%"); untilSent("M106 S128")
        tap("Speed"); tap("150%"); tap("Set to 150%"); untilSent("M220 S150")
        tap("Flow"); tap("Flow, more"); tap("Set to 101%"); untilSent("M221 S101")
        tap("Z offset"); shoot("print_z_offset"); tap("+0.01"); untilSent("SET_GCODE_OFFSET Z_ADJUST=0.01 MOVE=1")
        see("−0.040 mm")
    }

    @Test fun `disconnected, with what was last known in the past tense`() {
        hot(); printer.printing("bracket_v4.gcode", 0.45)
        start(); see("45 percent")
        mock.down()
        see("Offline"); see("Last seen moments ago: bracket_v4, printing at 45%.")
        shoot("print_offline")
        gone("210°")
        mock.up()
        see("45 percent")
    }

    @Test fun `Klipper stopped or gone`() {
        start()
        printer.shutdown("MCU 'mcu' shutdown: Timer too close")
        see("Klipper shut down"); see("MCU 'mcu' shutdown: Timer too close")
        shoot("print_shutdown")
        tap("Firmware restart"); see("Restart the firmware?"); tap("Restart")
        see("Ready")
        printer.vanish()
        see("Klipper is not running")
        shoot("print_no_klipper")
        tap("Start Klipper"); tap("Start")
        see("Ready")
    }

    @Test fun `large text still fits`() {
        hot(); printer.printing("bracket_v4.gcode", 0.45)
        printer.nozzleTemp = 150.0
        start(fontScale = 1.6f); see("45 percent")
        shoot("print_large_text")
    }

    @Config(qualifiers = "w914dp-h411dp-land-420dpi")
    @Test fun landscape() {
        hot(); printer.printing("bracket_v4.gcode", 0.45)
        start(); see("45 percent")
        shoot("print_landscape")
    }

    @Test fun `the More sheet`() {
        hot(); printer.printing("bracket_v4.gcode", 0.45)
        start(); tap("More"); see("Skip an object")
        shoot("more")
    }

    @Test fun `a camera that fails can be tried again`() {
        hot(); printer.printing("bracket_v4.gcode", 0.45)
        start(); see("45 percent")
        see("The camera service is not running (502).")
        shoot("camera_offline")
        mock.camera = MockCamera.Working
        tap("Try again")
        until("a picture shows") { compose.onAllNodes(androidx.compose.ui.test.hasContentDescription("Live picture from printer")).fetchSemanticsNodes().isNotEmpty() }
        shoot("camera")
    }

    @Test fun `words around the ring`() {
        assertEquals("of 215°", PrintText.target(150.0, 215.0))
        assertNull("close enough", PrintText.target(213.0, 215.0))
        assertNull("off, cooling down", PrintText.target(148.0, 0.0))
        assertNull(PrintText.target(null, 215.0))
        val seen = SessionState(Link.Connecting, lastSeen = LastSeen("a/part.gcode", 62, false, 0))
        assertEquals("Last seen 5 min ago: part, paused at 62%.", PrintText.lastSeen(seen, 300_000))
        assertEquals("MCU 'mcu' shutdown: Timer too close", LinkText.reason("MCU 'mcu' shutdown: Timer too close\nOnce the underlying issue is corrected, use the\n\"FIRMWARE_RESTART\" command to reset the firmware, reload the\nconfig, and restart the host software.\nPrinter is shutdown"))
        assertEquals("Option 'x' is not valid in section 'y'", LinkText.reason("Option 'x' is not valid\nin section 'y'\n\nOnce the underlying issue is corrected, use the \"RESTART\"\ncommand to reload the config and restart the host software.\nPrinter is halted"))
    }
}
