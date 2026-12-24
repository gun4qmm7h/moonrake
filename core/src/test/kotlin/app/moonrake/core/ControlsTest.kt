package app.moonrake.core

import app.moonrake.core.alerts.KlippyState
import app.moonrake.core.control.Controls
import app.moonrake.core.control.Gcode
import app.moonrake.core.macros.Macro
import app.moonrake.core.macros.FilamentMacros
import app.moonrake.core.model.PrintState
import app.moonrake.core.session.Outcome
import app.moonrake.mock.MockFile
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.ConcurrentLinkedQueue
import kotlin.coroutines.CoroutineContext

class ControlsTest {
    private fun refused(o: Outcome, text: String) = assertTrue("$o", o is Outcome.Refused && text in o.message)

    @Test fun `a print from start to finish`() = Rig(pace = 60.0).run {
        live()
        printer.warmUpFirst = false
        assertEquals(Outcome.Done, controls.startPrint("brackets/corner_left.gcode"))
        until("printing") { it.status?.print?.state == PrintState.Printing }
        assertEquals("brackets/corner_left.gcode", state.status!!.print.filename)
        refused(controls.startPrint("bracket_v4.gcode"), "already running")
        assertEquals(Outcome.Done, controls.pause())
        until("paused") { it.status?.print?.state == PrintState.Paused }
        refused(controls.pause(), "Nothing is printing")
        assertEquals(Outcome.Done, controls.resume())
        until("resumed") { it.status?.print?.state == PrintState.Printing }
        assertEquals(Outcome.Done, controls.cancel())
        until("cancelled") { it.status?.print?.state == PrintState.Cancelled }
        assertEquals(listOf("SDCARD_PRINT_FILE FILENAME=\"brackets/corner_left.gcode\"", "PAUSE", "RESUME", "CANCEL_PRINT"), printer.lines.toList())
    }

    @Test fun `temperatures are limited by the config`() = Rig().run {
        live()
        assertEquals(Outcome.Done, controls.setHeater("extruder", 400.0))
        assertEquals(260.0, printer.nozzleTarget, 0.0)
        assertEquals(Outcome.Done, controls.setHeater("heater_bed", 200.0))
        assertEquals(110.0, printer.bedTarget, 0.0)
        assertEquals(Outcome.Done, controls.setHeater("extruder", 0.0))
        assertEquals(0.0, printer.nozzleTarget, 0.0)
        refused(controls.setHeater("chamber X=1", 50.0), "Unknown heater")
    }

    @Test fun `fan, speed, flow and Z offset reach the printer`() = Rig(pace = 5.0).run {
        live()
        printer.printing("bracket_v4.gcode", 0.3)
        until("printing") { it.status?.print?.state == PrintState.Printing }
        assertTrue(listOf(controls.setFan(0.5), controls.setSpeed(120), controls.setFlow(95), controls.adjustZ(-0.025), controls.adjustZ(-0.025)).all { it.ok })
        val s = until("the values") { it.status?.move?.let { m -> m.zOffset == -0.05 && m.speedFactor == 1.2 } == true }
        assertEquals(0.5, s.status!!.fan!!, 0.01)
        assertEquals(0.95, s.status.move.extrudeFactor!!, 1e-9)
        assertTrue(controls.resetZ().ok)
        until("the reset") { it.status?.move?.zOffset == 0.0 }
    }

    @Test fun `movement needs the unlock, homed axes and an idle printer`() = Rig(pace = 100.0).run {
        live()
        refused(controls.jog('X', 10.0), "locked")
        controls.unlockMovement()
        refused(controls.jog('X', 10.0), "Home X first")
        assertEquals(Outcome.Done, controls.home())
        until("homed and at rest") { it.status?.let { s -> s.toolhead.allHomed && !s.busy } == true }
        assertEquals(Outcome.Done, controls.jog('X', 10.0))
        assertEquals(169.0, printer.pos[0], 1e-9)
        assertEquals("SAVE_GCODE_STATE NAME=_moonrake|G91|G1 X10 F6000|RESTORE_GCODE_STATE NAME=_moonrake", printer.lines.takeLast(4).joinToString("|"))
        controls.lockMovement()
        refused(controls.jog('X', 10.0), "locked")
        assertEquals(169.0, printer.pos[0], 1e-9)
    }

    @Test fun `quick taps add up but never go below the bed`() = Rig(pace = 100.0).run {
        live()
        controls.home()
        until("homed and at rest") { it.status?.let { s -> s.toolhead.allHomed && !s.busy } == true }
        controls.unlockMovement()
        // Z is at 10. Four fast taps of -4 would end at -6, and the config would allow -3.
        val all = coroutineScope { (1..4).map { async { controls.jog('Z', -4.0) } }.awaitAll() }
        assertEquals("${all.map { it.text }}", 0.0, printer.pos[2], 1e-9)
        assertEquals(3, all.count { it.ok })
        refused(all.single { !it.ok }, "limit")
        assertTrue("never below zero on the way", printer.lines.none { "Z-1" in it })
    }

    @Test fun `a second tap right after the first is not refused as busy`() = Rig(pace = 1.0).run {
        live()
        printer.homed = "xyz"; printer.pos = doubleArrayOf(100.0, 100.0, 50.0, 0.0)
        until("homed") { it.status?.toolhead?.let { t -> t.allHomed && t.position[0] == 100.0 } == true }
        controls.unlockMovement()
        assertEquals(Outcome.Done, controls.jog('Z', 10.0)) // Takes two seconds at 5 mm/s.
        until("busy") { it.status?.busy == true }
        delay(1_200)
        assertTrue("the printer still moves", state.status!!.busy)
        assertEquals(Outcome.Done, controls.jog('Z', 10.0))
        assertEquals(70.0, printer.pos[2], 1e-9)
    }

    @Test fun `somebody else's G-code does block jogging`() = Rig(pace = 2.0).run {
        live()
        printer.homed = "xyz"
        printer.script("G28") { }
        until("busy") { it.status?.busy == true }
        controls.unlockMovement()
        refused(controls.jog('X', 1.0), "locked") // The unlock itself was not granted.
        refused(controls.home(), "busy")
    }

    /** Saving restarts Klipper, which would end a print. */
    @Test fun `saving asks Klipper itself whether something is printing`() = Rig(tickMs = 60_000).run {
        live()
        printer.printing("bracket_v4.gcode", 0.2)
        assertEquals("not reported yet", PrintState.Standby, state.status!!.print.state)
        refused(controls.saveConfig(), "print is running")
        assertTrue(changes.isEmpty())
    }

    @Test fun `a starting print locks movement at once`() = Rig(pace = 5.0).run {
        live()
        printer.homed = "xyz"
        until("homed") { it.status?.toolhead?.allHomed == true }
        controls.unlockMovement()
        assertTrue(controls.lock.value.isOpen(now()))
        printer.printing("bracket_v4.gcode", 0.2)
        until("printing") { it.status?.print?.state == PrintState.Printing }
        eventually("the lock closes") { !controls.lock.value.isOpen(now()) }
        refused(controls.jog('X', 1.0), "locked")
        controls.unlockMovement()
        assertFalse("and it cannot be opened now", controls.lock.value.isOpen(now()))
        refused(controls.home(), "print is running")
        refused(controls.motorsOff(), "print is running")
        refused(controls.extrude(5.0, 3.0), "locked")
        refused(controls.calibrateMesh(), "print is running")
        refused(controls.saveConfig(), "print is running")
        refused(controls.restart(false), "print is running")
        assertEquals(emptyList<String>(), printer.lines.toList())
    }

    @Test fun `an unlock made during a pause does not survive the resume`() = Rig(pace = 5.0).run {
        live()
        printer.printing("bracket_v4.gcode", 0.2, paused = true)
        until("paused") { it.status?.print?.state == PrintState.Paused }
        controls.unlockForFilament()
        assertTrue(controls.lock.value.isOpen(now()))
        assertEquals(Outcome.Done, controls.extrude(5.0, 3.0))
        refused(controls.jog('X', 1.0), "print is running")
        assertTrue(controls.resume().ok)
        until("printing") { it.status?.print?.state == PrintState.Printing }
        eventually("the lock closes") { !controls.lock.value.isOpen(now()) }
        refused(controls.extrude(5.0, 3.0), "locked")
    }

    /** Runs what is given to it only when told to, as a busy phone might. */
    private class Late : CoroutineDispatcher() {
        private val waiting = ConcurrentLinkedQueue<Runnable>()
        override fun dispatch(context: CoroutineContext, block: Runnable) { waiting += block }
        fun catchUp() { while (true) (waiting.poll() ?: return).run() }
    }

    @Test fun `news of the pause that comes after the unlock does not take it away`() = Rig(pace = 5.0).run {
        live()
        val late = Late()
        val controls = Controls(session, CoroutineScope(late), now)
        late.catchUp()
        printer.printing("bracket_v4.gcode", 0.2, paused = true)
        until("paused") { it.status?.print?.state == PrintState.Paused }
        controls.unlockForFilament()
        late.catchUp()
        assertTrue("the pause was there before the unlock", controls.lock.value.isOpen(now()))
        assertEquals(Outcome.Done, controls.extrude(5.0, 3.0))
    }

    @Test fun `a resume that was over before anybody looked still locks movement`() = Rig(pace = 5.0).run {
        live()
        val late = Late()
        val controls = Controls(session, CoroutineScope(late), now)
        printer.printing("bracket_v4.gcode", 0.2, paused = true)
        until("paused") { it.status?.print?.state == PrintState.Paused }
        late.catchUp()
        controls.unlockForFilament()
        assertTrue(controls.resume().ok)
        until("printing") { it.status?.print?.state == PrintState.Printing }
        assertTrue(controls.pause().ok)
        until("paused again") { it.status?.print?.state == PrintState.Paused }
        refused(controls.extrude(5.0, 3.0), "locked")
        late.catchUp()
        assertFalse(controls.lock.value.isOpen(now()))
    }

    @Test fun `a connection that was back before anybody looked still locks movement`() = Rig().run {
        live()
        printer.homed = "xyz"
        until("homed") { it.status?.toolhead?.allHomed == true }
        val late = Late()
        val controls = Controls(session, CoroutineScope(late), now)
        late.catchUp()
        controls.unlockMovement()
        mock.drop()
        until("the drop") { !it.online }
        live()
        refused(controls.jog('X', 1.0), "locked")
        late.catchUp()
        assertFalse(controls.lock.value.isOpen(now()))
        assertEquals(emptyList<String>(), printer.lines.toList())
    }

    @Test fun `an unlock for filament does not outlast the print`() = Rig(pace = 5.0).run {
        live()
        printer.homed = "xyz"
        printer.printing("bracket_v4.gcode", 0.2, paused = true)
        until("paused") { it.status?.let { s -> s.print.state == PrintState.Paused && s.toolhead.allHomed } == true }
        controls.unlockForFilament()
        assertTrue(controls.cancel().ok)
        until("cancelled and at rest") { it.status?.let { s -> s.print.state == PrintState.Cancelled && !s.busy } == true }
        refused(controls.jog('X', 1.0), "locked")
    }

    @Test fun `a lost connection locks movement`() = Rig().run {
        live()
        controls.unlockMovement()
        mock.drop()
        until("the drop") { !it.online }
        eventually("the lock closes") { !controls.lock.value.isOpen(now()) }
        live()
        assertFalse(controls.lock.value.isOpen(now()))
    }

    @Test fun `extruding cold is refused`() = Rig().run {
        live()
        controls.unlockForFilament()
        controls.unlockMovement()
        refused(controls.extrude(10.0, 3.0), "below 170")
        assertEquals(emptyList<String>(), printer.lines.toList())
    }

    @Test fun `skipping an object`() = Rig(pace = 5.0).run {
        live()
        refused(controls.exclude("PEG_1"), "Nothing is printing")
        printer.printing("bracket_v4.gcode", 0.2)
        until("objects") { it.status?.let { s -> s.exclude.objects.isNotEmpty() && s.print.state == PrintState.Printing } == true }
        assertEquals(Outcome.Done, controls.exclude("PEG_1"))
        until("the skip") { "PEG_1" in it.status!!.exclude.excluded }
        refused(controls.exclude("PEG_1"), "Already skipped")
        refused(controls.exclude("SOMETHING_ELSE"), "not part of this print")
        assertEquals(listOf("EXCLUDE_OBJECT NAME=PEG_1"), printer.lines.toList())
    }

    @Test fun `files are deleted only when safe`() = Rig(pace = 5.0).run {
        live()
        assertEquals(Outcome.Done, controls.deleteFile("brackets/corner_left.gcode"))
        assertTrue(printer.files.none { it.path == "brackets/corner_left.gcode" })
        refused(controls.deleteFile("../config/printer.cfg"), "Not a valid")
        printer.printing("bracket_v4.gcode", 0.2)
        until("printing") { it.status?.print?.state == PrintState.Printing }
        refused(controls.deleteFile("bracket_v4.gcode"), "being printed")
        assertTrue(printer.files.any { it.path == "bracket_v4.gcode" })
    }

    @Test fun `a hostile file name never becomes a command`() = Rig().run {
        printer.files += MockFile("x\"\nM112.gcode")
        live()
        refused(controls.startPrint("x\"\nM112.gcode"), "line break")
        refused(controls.startPrint("x\\\" M112=\".gcode"), "Rename the file")
        assertEquals(emptyList<String>(), printer.lines.toList())
        refused(controls.startPrint("x\" M112=\".gcode"), "Unable to open file")
        assertEquals("one command with one name", listOf("SDCARD_PRINT_FILE FILENAME=\"x\\\" M112=\\\".gcode\""), printer.lines.toList())
        assertEquals("ready", printer.klippy)
    }

    @Test fun `prints a file with quotes in its name`() = Rig().run {
        val name = "sub/Tom's \"best\" part.gcode"
        printer.files += MockFile(name)
        live()
        assertEquals(Outcome.Done, controls.startPrint(name))
        until("the print") { it.status?.print?.filename == name }
    }

    @Test fun `console and macros`() = Rig().run {
        live()
        assertEquals(Outcome.Done, controls.console(" status "))
        eventually("the reply") { console.any { "Klipper state: Ready" in it } }
        assertEquals("> status", console.first())
        assertEquals(Outcome.Done, controls.runMacro(Macro("LOAD_FILAMENT", null, emptyList()), mapOf("TEMP" to "205")))
        assertEquals("LOAD_FILAMENT TEMP=205", printer.lines.last())
        refused(controls.console("G1 X10"), "Must home axis first")
        eventually("the error line") { console.any { it.startsWith("!! Must home axis first") } }
        refused(controls.console("G28\nG1 X1"), "One command at a time")
    }

    @Test fun `a typed restart brings Klipper back after a shutdown and counts as done`() = Rig().run {
        live()
        printer.shutdown("Lost communication with MCU 'mcu'")
        until("the shutdown") { it.klippy == KlippyState.Shutdown }
        refused(controls.console("G28"), "Lost communication")
        assertEquals(Outcome.Done, controls.console("FIRMWARE_RESTART"))
        live()
    }

    @Test fun `M112 in the console stops the printer without waiting in line`() = Rig(pace = 1.0).run {
        live()
        coroutineScope {
            val slow = async { controls.home() } // Keeps Klipper busy for seconds.
            eventually("homing") { printer.lines.contains("G28") }
            assertEquals(Outcome.Done, controls.console("m112"))
            assertEquals("shutdown", printer.klippy)
            assertFalse("not sent as G-code", printer.lines.any { it.equals("m112", true) })
            assertFalse(slow.await().ok)
        }
    }

    @Test fun `saving the config counts as done although Klipper cuts the answer off`() = Rig(pace = 50.0).run {
        live()
        assertEquals(Outcome.Done, controls.calibrateMesh())
        val s = until("the mesh") { it.status?.let { s -> s.mesh.loaded && s.saveConfigPending && !s.busy } == true }
        assertEquals(7, s.status!!.mesh.probed.size)
        assertEquals(Outcome.Done, controls.saveConfig())
        val back = until("Klipper is back") { it.live && it.status?.saveConfigPending == false }
        assertEquals("saved, but Klipper does not load it by itself", listOf("default"), back.status!!.mesh.profiles)
        assertFalse(back.status.mesh.loaded)
        assertEquals(Outcome.Done, controls.loadMesh("default"))
        assertEquals("default", until("the saved mesh") { it.status?.mesh?.loaded == true }.status!!.mesh.profile)
        assertEquals(listOf("G28", Gcode.MESH, Gcode.SAVE_CONFIG, "BED_MESH_PROFILE LOAD=default"), printer.lines.toList())
    }

    @Test fun `filament macros wait for a pause`() = Rig(pace = 50.0).run {
        live()
        val macros = FilamentMacros.of(state.info!!)
        assertEquals("TEMP", FilamentMacros.heat(macros.load!!)!!.name)
        assertEquals("UNLOAD_FILAMENT", macros.unload!!.name)
        printer.printing("bracket_v4.gcode", 0.3)
        until("printing") { it.status?.print?.state == PrintState.Printing }
        refused(controls.filament(macros.unload!!, mapOf("TEMP" to "230")), "Pause the print first")
        assertEquals(emptyList<String>(), printer.lines.toList())
        printer.pauseNow()
        until("paused") { it.status?.print?.state == PrintState.Paused }
        assertEquals(Outcome.Done, controls.filament(macros.unload!!, mapOf("TEMP" to "230")))
        assertEquals(listOf("UNLOAD_FILAMENT TEMP=230"), printer.lines.toList())
        assertEquals(230.0, printer.nozzleTarget, 0.0)
    }

    @Test fun `Klipper can be started when its service is down, and only then`() = Rig().run {
        live()
        refused(controls.startKlipper(), "already running")
        printer.vanish()
        until("Klipper is gone") { it.online && it.klippy == KlippyState.Disconnected }
        assertEquals(Outcome.Done, controls.startKlipper())
        assertEquals("klipper", (mock.calls.last { it.method == "machine.services.restart" }.params["service"] as JsonPrimitive).content)
        live()
    }

    @Test fun `Klipper's refusal reaches the user in plain text`() = Rig().run {
        live()
        printer.nextError = "Heater extruder not heating at expected rate"
        val o = controls.setFan(1.0)
        assertEquals(Outcome.Refused("Heater extruder not heating at expected rate"), o)
    }
}
