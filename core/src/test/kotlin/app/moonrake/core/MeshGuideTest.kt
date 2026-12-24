package app.moonrake.core

import app.moonrake.core.level.LevelFailure
import app.moonrake.core.level.MeshGuide
import app.moonrake.core.level.MeshStep
import app.moonrake.core.model.PrintState
import java.util.concurrent.CopyOnWriteArrayList
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class MeshGuideTest {
    private suspend fun MeshGuide.wait(what: String, test: (MeshStep) -> Boolean): MeshStep = try {
        withTimeout(10_000) { step.first { test(it) } }
    } catch (_: TimeoutCancellationException) {
        throw AssertionError("Timed out waiting for $what. Mesh guide: ${step.value}")
    }

    private suspend fun MeshGuide.failure(): LevelFailure = (wait("a failure") { it is MeshStep.Failed } as MeshStep.Failed).failure

    @Test fun `homes, counts the points and ends with a mesh`() = Rig(pace = 60.0).run {
        live()
        val guide = MeshGuide(session, controls, scope, now)
        val started = now()
        assertEquals("nothing has changed yet", 0L, guide.since.value)
        val steps = CopyOnWriteArrayList<MeshStep>()
        scope.launch { guide.step.collect { steps += it } }
        guide.measure()
        assertEquals("shown at once", MeshStep.Homing, guide.step.value)
        guide.measure() // A second tap changes nothing.
        guide.wait("probing") { it is MeshStep.Probing && it.done > 10 }
        guide.wait("the end") { it == MeshStep.Idle }
        assertTrue("the mesh is here when the guide says so", state.status!!.mesh.loaded)
        eventually("the time of the new mesh") { guide.since.value > started }
        assertEquals(listOf("G28", "BED_MESH_CALIBRATE"), printer.lines.toList())
        val counts = steps.filterIsInstance<MeshStep.Probing>()
        assertTrue(counts.all { it.total == 49 })
        assertEquals(49, counts.last().done)
        assertEquals("never backwards", counts.map { it.done }.sorted(), counts.map { it.done })
    }

    @Test fun `errors name the part of the config they belong to`() = Rig().run {
        live()
        val guide = MeshGuide(session, controls, scope, now)
        printer.nextError = "Move out of range: 240.000 15.000 5.000 [0.000]"
        printer.homed = "xyz"
        until("homed") { it.status?.toolhead?.allHomed == true }
        guide.measure()
        val f = guide.failure()
        assertEquals("A measuring point is out of reach", f.title)
        assertTrue(f.advice, "[bed_mesh]" in f.advice)
        guide.dismiss()
        assertEquals(MeshStep.Idle, guide.step.value)
        printer.failProbeIn = 5
        guide.measure()
        assertEquals("No trigger on probe after full movement", guide.failure().detail)
        assertFalse("the old mesh is gone and there is no new one", until("the update") { !it.status!!.mesh.loaded }.status!!.mesh.loaded)
    }

    @Test fun `not while printing`() = Rig(pace = 10.0).run {
        live()
        printer.printing("bracket_v4.gcode", 0.3)
        until("printing") { it.status?.print?.state == PrintState.Printing }
        val guide = MeshGuide(session, controls, scope, now)
        guide.measure()
        assertEquals("Not while a print is running.", guide.failure().advice)
        assertEquals(emptyList<String>(), printer.lines.toList())
    }

    @Test fun `a print that starts while the printer homes is left alone`() = Rig(pace = 2.0).run {
        live()
        val guide = MeshGuide(session, controls, scope, now)
        guide.measure()
        eventually("homing") { "G28" in printer.lines }
        printer.printing("bracket_v4.gcode", 0.0)
        val f = guide.failure()
        assertEquals("Cannot measure now", f.title)
        assertEquals("not Klipper's words", null, f.detail)
        assertEquals(listOf("G28"), printer.lines.toList())
    }

    /** See the test of the same name in [LevelGuideTest]. */
    @Test fun `a print that waited for the homing to end is not probed into`() = Rig(pace = 10.0, tickMs = 250).run {
        live()
        val guide = MeshGuide(session, controls, scope, now)
        guide.measure()
        eventually("homing") { "G28" in printer.lines }
        startElsewhere("bracket_v4.gcode")
        val f = guide.failure()
        assertEquals("Cannot measure now", f.title)
        assertEquals("not Klipper's words", null, f.detail)
        until("the print") { it.status?.print?.state == PrintState.Printing }
        assertEquals("only the homing was sent", 1, scripts)
    }

    @Test fun `a connection lost on the way is not a failed measurement`() = Rig(pace = 10.0).run {
        live()
        val guide = MeshGuide(session, controls, scope, now)
        guide.measure()
        guide.wait("probing") { it is MeshStep.Probing && it.done > 2 }
        mock.drop()
        assertEquals("Connection lost while measuring", guide.failure().title)
    }
}
