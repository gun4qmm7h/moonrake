package app.moonrake.core

import app.moonrake.core.alerts.AlertEngine
import app.moonrake.core.alerts.AlertKind
import app.moonrake.core.alerts.AlertMemory
import app.moonrake.core.alerts.Decision
import app.moonrake.core.alerts.KlippyState
import app.moonrake.core.alerts.Observation
import app.moonrake.core.alerts.OwnAct
import app.moonrake.core.files.HistoryJob
import app.moonrake.core.files.JobResult
import app.moonrake.core.model.FilamentSensor
import app.moonrake.core.model.PrintState
import app.moonrake.core.model.PrintStats
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AlertEngineTest {
    private val t0 = 1_798_000_000_000L
    private var memory = AlertMemory()
    private val raised = ArrayList<AlertKind>()

    /** [second] counts from the start of the print. */
    private fun look(
        second: Int, state: PrintState?, file: String = "part.gcode", klippy: KlippyState = KlippyState.Ready, filament: Boolean? = null, enabled: Boolean = true,
        history: List<HistoryJob>? = null, own: Map<OwnAct, Long> = emptyMap(), discover: Boolean = false, duration: Int = second, message: String = "",
    ): Decision {
        val print = state?.let { PrintStats(it, if (it == PrintState.Standby) "" else file, message, totalDuration = if (it == PrintState.Standby) 0.0 else duration.toDouble()) }
        val sensors = listOfNotNull(filament?.let { FilamentSensor("filament_switch_sensor fs", it, enabled) })
        val d = AlertEngine.step(memory, Observation(t0 + second * 1000L, klippy, message, print, sensors, history), own, discover)
        if (!d.needsHistory) { memory = d.memory; raised += d.alerts.map { it.kind } }
        return d
    }

    private fun job(result: JobResult, id: String = "1", file: String = "part.gcode") = HistoryJob(id, file, result, t0 / 1000.0, null, 500.0, 600.0, 0.0, true, null)

    @Test fun `finished once and only once`() {
        look(10, PrintState.Printing)
        look(20, PrintState.Printing)
        val d = look(600, PrintState.Complete)
        assertEquals(listOf(AlertKind.Finished), raised)
        assertEquals("part is done after 10 min.", d.alerts.single().text)
        repeat(5) { look(601 + it, PrintState.Complete, duration = 600) }
        assertEquals(1, raised.size)
        assertNull(memory.job)
    }

    @Test fun `a print that was already over when first seen says nothing`() {
        look(600, PrintState.Complete)
        look(700, PrintState.Cancelled)
        look(700, PrintState.Error)
        assertTrue(raised.isEmpty())
    }

    @Test fun `paused, resumed, paused again`() {
        look(10, PrintState.Printing)
        look(20, PrintState.Paused); look(21, PrintState.Paused); look(22, PrintState.Paused)
        look(30, PrintState.Printing)
        look(40, PrintState.Paused)
        assertEquals(listOf(AlertKind.Paused, AlertKind.Paused), raised)
    }

    @Test fun `what the user just did here needs no alert`() {
        look(10, PrintState.Printing)
        look(20, PrintState.Paused, own = mapOf(OwnAct.Pause to t0 + 19_000))
        look(30, PrintState.Printing)
        look(40, PrintState.Cancelled, own = mapOf(OwnAct.Cancel to t0 + 39_000))
        assertTrue(raised.isEmpty())
        // The same act long ago does not silence a new event.
        look(1000, PrintState.Printing, duration = 5)
        look(1010, PrintState.Paused, duration = 15, own = mapOf(OwnAct.Pause to t0 + 19_000))
        assertEquals(listOf(AlertKind.Paused), raised)
    }

    @Test fun `filament runs out`() {
        look(10, PrintState.Printing, filament = true)
        look(20, PrintState.Printing, filament = false)
        look(21, PrintState.Printing, filament = false)
        assertEquals(listOf(AlertKind.Runout), raised)
        // The printer pauses a moment later: that is news too, as it now waits for the user.
        look(25, PrintState.Paused, filament = false)
        look(26, PrintState.Paused, filament = false)
        assertEquals(listOf(AlertKind.Runout, AlertKind.Paused), raised)
    }

    @Test fun `runout and pause in one step make one alert`() {
        look(10, PrintState.Printing, filament = true)
        look(20, PrintState.Paused, filament = false)
        look(21, PrintState.Paused, filament = false)
        assertEquals(listOf(AlertKind.Runout), raised)
    }

    @Test fun `new filament, then it runs out again`() {
        look(10, PrintState.Printing, filament = true)
        look(20, PrintState.Paused, filament = false)
        look(60, PrintState.Paused, filament = true)
        look(70, PrintState.Printing, filament = true)
        look(200, PrintState.Paused, filament = false)
        assertEquals(listOf(AlertKind.Runout, AlertKind.Runout), raised)
    }

    @Test fun `a sensor that never saw filament cannot run out`() {
        // This is what the user's printer reports during a normal print.
        for (t in 10..100 step 10) look(t, PrintState.Printing, filament = false)
        look(110, PrintState.Complete, filament = false)
        assertEquals(listOf(AlertKind.Finished), raised)
    }

    @Test fun `a switched off sensor is ignored`() {
        look(10, PrintState.Printing, filament = true, enabled = false)
        look(20, PrintState.Printing, filament = false, enabled = false)
        assertTrue(raised.isEmpty())
    }

    @Test fun `failed, cancelled elsewhere and Klipper shutting down`() {
        look(10, PrintState.Printing); look(20, PrintState.Error, message = "Heater extruder not heating\nmore")
        look(100, PrintState.Printing, duration = 5); look(120, PrintState.Cancelled, duration = 25)
        look(200, PrintState.Printing, duration = 5); val d = look(220, null, klippy = KlippyState.Shutdown, message = "MCU 'mcu' shutdown: Timer too close\nThis often")
        assertEquals(listOf(AlertKind.Failed, AlertKind.Cancelled, AlertKind.Failed), raised)
        assertEquals("Klipper shut down during part. MCU 'mcu' shutdown: Timer too close", d.alerts.single().text)
        look(230, null, klippy = KlippyState.Shutdown)
        assertEquals(3, raised.size)
    }

    @Test fun `an own emergency stop is no news`() {
        look(10, PrintState.Printing)
        look(20, null, klippy = KlippyState.Shutdown, own = mapOf(OwnAct.Stop to t0 + 19_500))
        assertTrue(raised.isEmpty())
        assertNull(memory.job)
    }

    @Test fun `Klipper going away is not an outcome yet`() {
        look(10, PrintState.Printing)
        look(20, null, klippy = KlippyState.Disconnected)
        look(25, null, klippy = KlippyState.Startup)
        look(26, null, klippy = KlippyState.Unknown)
        assertTrue(raised.isEmpty())
        assertNotNull("still waiting to learn how it ended", memory.job)
        // Klipper is back with an empty slate: only the history knows.
        assertTrue(look(40, PrintState.Standby).needsHistory)
        look(40, PrintState.Standby, history = listOf(job(JobResult.Interrupted)))
        assertEquals(listOf(AlertKind.Failed), raised)
    }

    @Test fun `an outcome missed while out of reach is caught up on`() {
        look(10, PrintState.Printing, history = listOf(job(JobResult.InProgress, "77")))
        assertEquals("77", memory.job!!.id)
        // Hours later the printer is already on the next file.
        assertTrue(look(9_000, PrintState.Printing, file = "next.gcode", duration = 100).needsHistory)
        look(9_000, PrintState.Printing, file = "next.gcode", duration = 100, history = listOf(job(JobResult.InProgress, "78", "next.gcode"), job(JobResult.Completed, "77")))
        assertEquals(listOf(AlertKind.Finished), raised)
        assertEquals("next.gcode", memory.job!!.file)
        assertEquals("78", memory.job!!.id)
    }

    @Test fun `the same file printed twice in a row counts as two prints`() {
        look(10, PrintState.Printing, history = listOf(job(JobResult.InProgress, "1")))
        assertTrue(look(5_000, PrintState.Printing, duration = 60).needsHistory)
        look(5_000, PrintState.Printing, duration = 60, history = listOf(job(JobResult.InProgress, "2"), job(JobResult.Completed, "1")))
        assertEquals(listOf(AlertKind.Finished), raised)
        assertEquals("2", memory.job!!.id)
        look(9_000, PrintState.Complete, duration = 4_060)
        assertEquals(listOf(AlertKind.Finished, AlertKind.Finished), raised)
    }

    @Test fun `an unknown outcome is not reported as finished`() {
        look(10, PrintState.Printing)
        look(500, PrintState.Standby, history = emptyList())
        assertTrue(raised.isEmpty())
        assertNull(memory.job)
    }

    @Test fun `small clock differences do not split one print in two`() {
        look(100, PrintState.Printing)
        assertTrue(!look(200, PrintState.Printing, duration = 170).needsHistory)
        assertTrue(raised.isEmpty())
    }

    @Test fun `background discovery announces a print once`() {
        look(100, PrintState.Printing, discover = true)
        look(1_000, PrintState.Printing, discover = true)
        assertEquals(listOf(AlertKind.Started), raised)
        look(1_900, PrintState.Complete, discover = true)
        assertEquals(listOf(AlertKind.Started, AlertKind.Finished), raised)
    }

    @Test fun `background discovery of a paused print says paused`() {
        look(100, PrintState.Paused, discover = true)
        look(1_000, PrintState.Paused, discover = true)
        assertEquals(listOf(AlertKind.Paused), raised)
    }

    @Test fun `memory survives being stored`() {
        look(10, PrintState.Printing, file = "a \"b\" \u00FC.gcode", filament = true, history = listOf(job(JobResult.InProgress, "9", "a \"b\" \u00FC.gcode")))
        assertEquals(memory, AlertMemory.decode(memory.encode()))
        assertEquals(AlertMemory(), AlertMemory.decode(AlertMemory().encode()))
        for (bad in listOf(null, "", "nonsense", "[]", """{"file":"x"}""")) assertEquals(AlertMemory(), AlertMemory.decode(bad))
    }
}
