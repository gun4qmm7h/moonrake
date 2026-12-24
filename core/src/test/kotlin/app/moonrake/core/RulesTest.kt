package app.moonrake.core

import app.moonrake.core.control.Act
import app.moonrake.core.control.Caution
import app.moonrake.core.control.Commands
import app.moonrake.core.control.MotionLock
import app.moonrake.core.control.OwnMoves
import app.moonrake.core.control.Rules
import app.moonrake.core.macros.Effect
import app.moonrake.core.macros.Macro
import app.moonrake.core.model.PrintState
import app.moonrake.core.model.PrinterInfo
import app.moonrake.core.model.Status
import app.moonrake.core.model.StatusTree
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class RulesTest {
    private val info = PrinterInfo(objects = setOf("extruder"), minExtrudeTemp = 170.0)

    private fun status(print: String, idle: String = "Ready", nozzle: Int = 200): Status = StatusTree().reset(
        json("""{"print_stats":{"state":"$print"},"idle_timeout":{"state":"$idle"},"extruder":{"temperature":$nozzle,"target":0,"can_extrude":${nozzle >= 170}},"toolhead":{"homed_axes":"xyz"}}"""),
    )

    @Test fun `nothing that moves is allowed during a print`() {
        val printing = status("printing", "Printing")
        for (a in listOf(Act.Jog, Act.Home, Act.Extrude, Act.Filament, Act.MotorsOff, Act.StartPrint, Act.MeshCalibrate, Act.MeshLoad, Act.LevelBed, Act.HeatBedForLevel, Act.SaveConfig, Act.Restart, Act.Resume)) {
            assertNotNull("$a", Rules.block(a, printing, info))
        }
        assertNull(Rules.block(Act.Pause, printing, info))
        assertNull(Rules.block(Act.Cancel, printing, info))
    }

    @Test fun `a pause allows a filament change but no jogging or leveling`() {
        val paused = status("paused")
        assertNull(Rules.block(Act.Extrude, paused, info))
        assertNull(Rules.block(Act.Filament, paused, info))
        assertNull(Rules.block(Act.Resume, paused, info))
        assertNull(Rules.block(Act.Cancel, paused, info))
        for (a in listOf(Act.Jog, Act.Home, Act.MotorsOff, Act.StartPrint, Act.MeshCalibrate, Act.LevelBed, Act.SaveConfig, Act.Restart, Act.Pause)) {
            assertNotNull("$a", Rules.block(a, paused, info))
        }
    }

    @Test fun `an idle printer allows movement and a new print`() {
        for (s in listOf("standby", "complete", "cancelled", "error")) {
            for (a in listOf(Act.Jog, Act.Home, Act.Extrude, Act.StartPrint, Act.MeshCalibrate, Act.LevelBed, Act.SaveConfig, Act.Restart)) {
                assertNull("$a after $s", Rules.block(a, status(s), info))
            }
            assertNotNull(Rules.block(Act.Pause, status(s), info))
            assertNotNull(Rules.block(Act.Cancel, status(s), info))
        }
    }

    @Test fun `extruding needs a hot nozzle`() {
        assertEquals("Nozzle is below 170\u00B0", Rules.block(Act.Extrude, status("standby", nozzle = 169), info))
        assertNull(Rules.block(Act.Extrude, status("standby", nozzle = 170), info))
    }

    @Test fun `without current values everything is blocked`() {
        for (a in Act.entries) {
            assertNotNull("$a", Rules.block(a, null, info))
            assertNotNull("$a", Rules.block(a, status("standby"), null))
        }
    }

    @Test fun `a busy printer blocks movement unless the app caused it`() {
        val busy = status("standby", "Printing")
        assertEquals("The printer is busy", Rules.block(Act.Jog, busy, info))
        assertNull(Rules.block(Act.Jog, busy, info, ownMove = true))
        assertNull(Rules.block(Act.Extrude, busy, info, ownMove = true))
        assertNotNull("homing waits for the move to end", Rules.block(Act.Home, busy, info, ownMove = true))
        assertNotNull(Rules.block(Act.Jog, status("printing", "Printing"), info, ownMove = true))
    }

    @Test fun `commands get the right warning`() {
        assertEquals(Caution.WhilePrinting, Commands.caution("M117 hi", PrintState.Printing))
        assertEquals(Caution.WhilePrinting, Commands.caution("LOAD_FILAMENT", PrintState.Paused))
        assertEquals(Caution.None, Commands.caution("M117 hi", PrintState.Standby))
        assertEquals(Caution.None, Commands.caution("STATUS", PrintState.Complete))
        assertEquals(Caution.Moves, Commands.caution("g1 x10", PrintState.Standby))
        assertEquals(Caution.Moves, Commands.caution("G1X10", PrintState.Standby))
        assertEquals(Caution.Moves, Commands.caution("N12 G28 X", PrintState.Standby))
        assertEquals(Caution.None, Commands.caution("G10", PrintState.Standby))
        assertEquals(Caution.Stops, Commands.caution(" m112 ", PrintState.Printing))
        assertEquals(Caution.Restarts, Commands.caution("firmware_restart", PrintState.Printing))
        assertEquals(Caution.Restarts, Commands.caution("SAVE_CONFIG", null))
        assertTrue(Commands.isEmergencyStop("M112"))
        assertFalse(Commands.isEmergencyStop("M1120"))
    }

    @Test fun `a macro that moves the printer counts as a move`() {
        val info = PrinterInfo(macros = listOf(Macro("ZPROBE", null, emptyList(), setOf(Effect.Moves)), Macro("LOAD", null, emptyList(), setOf(Effect.Heats))))
        assertEquals(Caution.Moves, Commands.caution("zprobe", PrintState.Standby, info))
        assertEquals(Caution.None, Commands.caution("LOAD", PrintState.Standby, info))
        assertEquals(Caution.WhilePrinting, Commands.caution("ZPROBE", PrintState.Printing, info))
    }

    @Test fun `a stop is recognized however it is written`() {
        for (l in listOf("M112", "m112", " M112 ;now", "M112;now", "M112*33", "N5 M112", "N5M112", "n12m112*7", "M112 P1")) assertTrue(l, Commands.isEmergencyStop(l))
        for (l in listOf("M1120", "M117 M112", "; M112", "_M112", "M11", "")) assertFalse(l, Commands.isEmergencyStop(l))
    }

    @Test fun `the command word is read the way Klipper reads it`() {
        val words = mapOf(
            "g1x10y5" to "G1", "N10 G28 X" to "G28", "load_filament TEMP=200" to "LOAD_FILAMENT", "NEXT_THING" to "NEXT_THING", "RESTART;x" to "RESTART",
            "PARK_2 X=1" to "PARK_2", "G38.2 Z1" to "G38.2", "T0" to "T0", ";only a comment" to "",
        )
        for ((line, word) in words) assertEquals(line, word, Commands.word(line))
        assertEquals(Caution.Restarts, Commands.caution("RESTART;x", PrintState.Printing))
        assertEquals(Caution.Moves, Commands.caution("G28;home", PrintState.Standby))
    }
}

class MotionLockTest {
    @Test fun `closed until confirmed, then open for a minute`() {
        assertFalse(MotionLock().isOpen(0))
        val l = MotionLock().open(1_000)
        assertTrue(l.isOpen(1_000))
        assertTrue(l.isOpen(60_999))
        assertFalse(l.isOpen(61_000))
        assertEquals(60, l.secondsLeft(1_000))
        assertEquals(1, l.secondsLeft(60_500))
        assertEquals(0, l.secondsLeft(61_000))
    }

    @Test fun `moving extends it, but not beyond five minutes`() {
        var l = MotionLock().open(0)
        for (t in 30_000L..270_000L step 30_000L) { assertTrue("$t", l.isOpen(t)); l = l.moved(t) }
        assertTrue(l.isOpen(299_999))
        assertFalse(l.isOpen(300_000))
    }

    @Test fun `an expired lock cannot be extended`() {
        val l = MotionLock().open(0).moved(60_000)
        assertFalse(l.isOpen(60_001))
        assertFalse(MotionLock().moved(5).isOpen(5))
    }

    @Test fun `a clock that jumps back does not open it`() = assertFalse(MotionLock().open(10_000).isOpen(9_000))
}

class OwnMovesTest {
    @Test fun `the second tap counts from where the first one ends`() {
        val m = OwnMoves()
        assertNull(m.expected('Z', 0))
        val t = m.begin('Z', 5.0, 0)!!
        assertEquals(5.0, m.expected('Z', 300)!!, 0.0)
        m.end(t, true, 400)
        assertEquals("the status may still be old", 5.0, m.expected('Z', 900)!!, 0.0)
        assertNull("by now the printer has reported it", m.expected('Z', 1_500))
        assertNull(m.expected('X', 300))
    }

    @Test fun `a refused move is forgotten`() {
        val m = OwnMoves()
        val t = m.begin('Z', 5.0, 0)!!
        m.end(t, false, 100)
        assertNull(m.expected('Z', 150))
    }

    @Test fun `our own move does not count as busy, somebody else's does`() {
        val m = OwnMoves()
        m.busyChanged(true, 0)
        assertFalse(m.only(true, 10))
        m.busyChanged(false, 1_000)
        val t = m.begin('X', 1.0, 2_000)!!
        m.end(t, true, 2_050)
        m.busyChanged(true, 2_250)
        assertTrue("a long move goes on after its answer", m.only(true, 9_000))
        m.busyChanged(false, 9_500)
        m.busyChanged(true, 12_000)
        assertFalse(m.only(true, 12_010))
    }

    @Test fun `moves do not pile up`() {
        val m = OwnMoves()
        repeat(5) { assertNotNull(m.begin('X', 1.0, 0)) }
        assertNull(m.begin('X', 1.0, 0))
        assertFalse("five seconds without an answer means something else is running", m.only(true, 5_000))
    }
}
