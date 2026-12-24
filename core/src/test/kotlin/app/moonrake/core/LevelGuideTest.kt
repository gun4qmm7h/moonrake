package app.moonrake.core

import app.moonrake.core.level.Direction
import app.moonrake.core.level.LevelGuide
import app.moonrake.core.level.LevelState
import app.moonrake.core.level.LevelStep
import app.moonrake.core.level.LevelText
import app.moonrake.core.level.Trend
import app.moonrake.core.model.PrintState
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.coroutines.CoroutineContext
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class LevelGuideTest {
    private suspend fun Rig.level(what: String, test: (LevelState) -> Boolean): LevelState = try {
        withTimeout(10_000) { guide.state.first { test(it) } }
    } catch (_: TimeoutCancellationException) {
        throw AssertionError("Timed out waiting for $what. Guide: ${guide.state.value}")
    }

    private suspend fun Rig.measure(): LevelState {
        until("an idle printer") { it.live && it.status?.busy == false }
        guide.measure()
        return level("a result") { !it.running && it.step != LevelStep.Prepare }
    }

    private fun failure(s: LevelState) = (s.step as LevelStep.Failed).failure

    @Test fun `a level bed needs no turning`() = Rig().run {
        live()
        printer.warp = 0.0
        printer.tilt(0.0, 0.02, -0.03, 0.01)
        val s = measure()
        assertEquals(LevelStep.Results, s.step)
        assertEquals(Trend.LevelEnough, s.trend)
        assertTrue(s.open.isEmpty())
        assertEquals("homes first because nothing was homed", listOf("G28", "SCREWS_TILT_CALCULATE"), printer.lines.toList())
    }

    @Test fun `a tilted bed is leveled by following the instructions`() = Rig().run {
        live()
        printer.tilt(0.0, -0.42, 0.26, 0.61)
        val steps = CopyOnWriteArrayList<LevelStep>()
        scope.launch { guide.state.collect { steps += it.step } }
        var s = measure()
        assertEquals(Trend.First, s.trend)
        assertEquals(listOf("Back left", "Front right", "Back right", "Front left"), s.current!!.ordered.map { it.name })
        assertEquals(1.03, s.current.spread, 1e-3)
        val low = s.current.knobs.first { it.name == "Front right" }
        assertEquals("low corner: has to come up", 0.42, low.raise, 1e-3)
        assertEquals(Direction.Clockwise, low.direction)
        assertTrue("homing and every probe were shown", LevelStep.Homing in steps && steps.filterIsInstance<LevelStep.Probing>().map { it.done }.containsAll(listOf(0, 4)))

        var rounds = 0
        while (s.trend != Trend.LevelEnough) {
            assertTrue("should not take this many rounds", ++rounds <= 3)
            for (k in s.open) {
                // Turn exactly as told.
                printer.turnKnob(k.name.lowercase(), k.turns.minutes, k.direction == Direction.Clockwise)
                guide.toggle(k.key)
            }
            assertTrue(guide.state.value.open.isEmpty())
            val before = s.current!!
            s = measure()
            assertEquals(before, s.previous)
            assertTrue(s.current!!.spread < before.spread)
            assertTrue("ticks start over", s.turned.isEmpty())
        }
        assertEquals("one round is enough when the turns are exact", 1, rounds)
        assertEquals("homed once, the position was kept", 1, printer.lines.count { it == "G28" })
    }

    @Test fun `knobs that work the other way round are noticed`() = Rig().run {
        live()
        printer.tilt(0.0, -0.4, 0.0, 0.3)
        val first = measure()
        for (k in first.open) { printer.turnKnob(k.name.lowercase(), k.turns.minutes, k.direction != Direction.Clockwise); guide.toggle(k.key) }
        val s = measure()
        assertEquals(Trend.WrongWay, s.trend)
        assertTrue(LevelText.verdict(s)!!.title.startsWith("Turned the wrong way: 0.70 mm to 1.4"))
    }

    @Test fun `a bed that gets worse on its own`() = Rig().run {
        live()
        printer.tilt(0.0, -0.2, 0.0, 0.0)
        measure()
        printer.tilt(0.0, -0.2, 0.5, 0.0)
        assertEquals(Trend.Worse, measure().trend)
    }

    @Test fun `a failing probe is explained and shows no numbers`() = Rig().run {
        live()
        printer.tilt(0.0, -0.4, 0.0, 0.3)
        assertEquals(LevelStep.Results, measure().step)
        printer.failProbeIn = 3
        val s = measure()
        assertEquals("The probe did not touch the bed", failure(s).title)
        assertEquals("No trigger on probe after full movement", failure(s).detail)
        assertNull("the earlier results are not passed off as new", s.current)
        // The next good run is compared with the last good one.
        val again = measure()
        assertEquals(LevelStep.Results, again.step)
        assertEquals(Trend.NoChange, again.trend)
    }

    @Test fun `other probe and homing errors`() = Rig().run {
        live()
        printer.homingError = "No trigger on x after full movement"
        assertEquals("Homing failed", failure(measure()).title)
        assertFalse("no probing after failed homing", printer.lines.contains("SCREWS_TILT_CALCULATE"))
        printer.probeError = "BLTouch failed to verify sensor state"; printer.failProbeIn = 1
        assertEquals("The BLTouch pin did not respond", failure(measure()).title)
    }

    @Test fun `results of an earlier run are never shown as new`() = Rig().run {
        live()
        printer.tilt(0.0, -0.4, 0.0, 0.3)
        // Somebody ran this from the console before.
        assertTrue(session.gcode("G28").ok && session.gcode("SCREWS_TILT_CALCULATE").ok)
        until("old results in the printer") { it.status!!.screws.results.isNotEmpty() }
        assertEquals("the guide has not measured anything yet", LevelStep.Prepare, guide.state.value.step)
        assertNull(guide.state.value.current)
        printer.screwsDoNothing = true
        val s = measure()
        assertEquals("No new results", failure(s).title)
        assertNull(s.current)
    }

    @Test fun `identical results count when this run printed them`() = Rig().run {
        live()
        printer.warp = 0.0
        printer.tilt(0.0, -0.4, 0.0, 0.3)
        assertTrue(session.gcode("G28").ok && session.gcode("SCREWS_TILT_CALCULATE").ok)
        val s = measure()
        assertEquals("the bed has not moved, so the numbers are the same", LevelStep.Results, s.step)
        assertFalse(s.current!!.fromConsole)
    }

    @Test fun `an older Klipper without the status object still works`() = Rig().run {
        printer.hideScrewStatus = true
        printer.tilt(0.0, -0.4, 0.0, 0.3)
        live()
        assertTrue(state.info!!.hasScrews)
        val s = measure()
        assertEquals(LevelStep.Results, s.step)
        assertTrue(s.current!!.fromConsole)
        assertEquals("Front right", s.current.ordered.first().name)
    }

    @Test fun `warming the bed first, and stopping that`() = Rig(pace = 100.0).run {
        live()
        guide.measure(heatTo = 60.0)
        level("heating") { it.step == LevelStep.Heating(60.0) }
        guide.stopHeating()
        assertEquals(LevelStep.Prepare, guide.state.value.step)
        delay(300)
        assertFalse("nothing moved", printer.lines.any { it == "G28" })

        guide.measure(heatTo = 60.0)
        val s = level("a result") { it.step == LevelStep.Results }
        assertTrue("it waited for the heat", printer.bedTemp >= 58.0)
        assertTrue(s.current != null)
    }

    @Test fun `a bed still warm from the last print is measured straight away`() = Rig(pace = 5.0).run {
        live()
        printer.homed = "xyz"
        printer.bedTemp = 66.0
        until("a warm bed") { (it.status?.bed?.temperature ?: 0.0) > 62 && it.status?.toolhead?.allHomed == true }
        // Klipper reports "Printing" for a moment after the command that sets the heater, together with the new target. That
        // is the app itself, not somebody else.
        guide.measure(heatTo = 60.0)
        val s = level("a result") { !it.running && it.step != LevelStep.Prepare }
        assertEquals(LevelStep.Results, s.step)
        assertEquals(listOf("SET_HEATER_TEMPERATURE HEATER=heater_bed TARGET=60", "SCREWS_TILT_CALCULATE"), printer.lines.toList())
    }

    @Test fun `numbers are withdrawn when somebody else measures`() = Rig().run {
        live()
        printer.tilt(0.0, -0.4, 0.0, 0.3)
        measure()
        delay(300)
        assertEquals("the status update that follows is our own", LevelStep.Results, guide.state.value.step)
        // The connection comes back and reports the same results in full.
        mock.drop()
        until("the link is lost") { !it.live }
        live()
        delay(200)
        assertEquals(LevelStep.Results, guide.state.value.step)
        printer.turnKnob("front right", 20, true)
        assertTrue(session.gcode("SCREWS_TILT_CALCULATE").ok)
        val s = level("the withdrawal") { it.step is LevelStep.Failed }
        assertEquals("The bed was measured again", failure(s).title)
        assertNull(s.current)
        assertEquals("and measuring here starts afresh", Trend.First, measure().trend)
    }

    @Test fun `old numbers are forgotten when the guide is opened again`() = Rig().run {
        live()
        printer.tilt(0.0, -0.4, 0.0, 0.3)
        var later = 0L
        val guide = LevelGuide(session, controls, scope) { now() + later }
        guide.measure()
        withTimeout(10_000) { guide.state.first { it.step == LevelStep.Results } }
        later = LevelGuide.KEEP_MS - 60_000
        guide.forgetOld()
        assertEquals(LevelStep.Results, guide.state.value.step)
        later = LevelGuide.KEEP_MS + 1_000
        guide.forgetOld()
        assertEquals(LevelState(), guide.state.value)
    }

    @Test fun `heating switched off by someone else`() = Rig(pace = 20.0).run {
        live()
        guide.measure(heatTo = 90.0)
        level("heating") { it.step is LevelStep.Heating }
        until("the target") { it.status?.bed?.target == 90.0 }
        printer.bedTarget = 0.0
        assertEquals("Heating was stopped", failure(level("the stop") { it.step is LevelStep.Failed }).title)
        assertFalse(printer.lines.any { it == "G28" })
    }

    @Test fun `not while printing, and a print resets the guide`() = Rig(pace = 10.0).run {
        live()
        printer.printing("bracket_v4.gcode", 0.3)
        until("printing") { it.status?.print?.state == PrintState.Printing }
        guide.measure()
        val s = level("the refusal") { it.step is LevelStep.Failed }
        assertEquals("Not while a print is running.", failure(s).advice)
        assertEquals(emptyList<String>(), printer.lines.toList())
        printer.pauseNow()
        until("paused") { it.status?.print?.state == PrintState.Paused }
        guide.reset()
        guide.measure()
        level("the refusal while paused") { it.step is LevelStep.Failed }
        assertEquals(emptyList<String>(), printer.lines.toList())
    }

    /** Runs coroutines only when told to, so that the order of events is fixed. */
    private class ByHand : CoroutineDispatcher() {
        private val waiting = ConcurrentLinkedQueue<Runnable>()
        override fun dispatch(context: CoroutineContext, block: Runnable) { waiting += block }
        fun run() { while (true) (waiting.poll() ?: return).run() }
    }

    @Test fun `a tap in the very moment a print starts is still answered with the refusal`() = Rig(pace = 10.0).run {
        live()
        val hand = ByHand()
        val slow = LevelGuide(session, controls, CoroutineScope(hand), now)
        hand.run()
        printer.printing("bracket_v4.gcode", 0.3)
        until("printing") { it.status?.print?.state == PrintState.Printing }
        // The connection knows about the print, but the guide has not been told yet.
        slow.measure()
        hand.run()
        assertEquals("Not while a print is running.", failure(slow.state.value).advice)
        assertEquals(emptyList<String>(), printer.lines.toList())
    }

    /**
     * Klipper lets a start from another client wait until homing is over and then runs it at once. It reports four times a
     * second, so at that moment the latest report still says that nothing is printing.
     */
    @Test fun `a print that waited for the homing to end is not probed into`() = Rig(pace = 10.0, tickMs = 250).run {
        live()
        guide.measure()
        eventually("homing") { "G28" in printer.lines }
        startElsewhere("bracket_v4.gcode")
        until("the print") { it.status?.print?.state == PrintState.Printing }
        level("the end of the measuring") { !it.running }
        delay(300)
        assertEquals("only the homing was sent", 1, scripts)
    }

    @Test fun `results disappear once a print starts`() = Rig(pace = 100.0).run {
        live()
        printer.tilt(0.0, -0.4, 0.0, 0.3)
        measure()
        printer.printing("bracket_v4.gcode", 0.01)
        level("the reset") { it.step == LevelStep.Prepare && it.current == null }
    }

    @Test fun `a connection lost while probing shows nothing`() = Rig(pace = 8.0).run {
        live()
        printer.homed = "xyz"
        until("homed") { it.status?.toolhead?.allHomed == true }
        guide.measure()
        level("probing") { (it.step as? LevelStep.Probing)?.done == 1 }
        mock.drop()
        val s = level("the failure") { it.step is LevelStep.Failed }
        assertEquals("Connection lost while measuring", failure(s).title)
        live()
        delay(1_500)
        assertNull("results that arrive later are not picked up", guide.state.value.current)
    }

    @Test fun `the reference knob cannot be ticked`() = Rig().run {
        live()
        printer.tilt(0.0, -0.4, 0.0, 0.3)
        measure()
        guide.toggle("screw1")
        guide.toggle("nonsense")
        assertTrue(guide.state.value.turned.isEmpty())
        guide.toggle("screw2"); guide.toggle("screw3"); guide.toggle("screw2")
        assertEquals(setOf("screw3"), guide.state.value.turned)
    }

    @Test fun `without the config section the guide is not offered`() = Rig().run {
        printer.hasScrews = false
        live()
        assertFalse(state.info!!.hasScrews)
        guide.measure()
        assertEquals("No knob positions configured", failure(level("the failure") { it.step is LevelStep.Failed }).title)
        assertEquals(emptyList<String>(), printer.lines.toList())
    }
}
