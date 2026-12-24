package app.moonrake.core

import app.moonrake.core.level.Direction
import app.moonrake.core.level.KnobReading
import app.moonrake.core.level.Knobs
import app.moonrake.core.level.LevelFailures
import app.moonrake.core.level.LevelState
import app.moonrake.core.level.LevelText
import app.moonrake.core.level.Measurement
import app.moonrake.core.level.Meshes
import app.moonrake.core.level.Thread
import app.moonrake.core.level.Trend
import app.moonrake.core.level.Trends
import app.moonrake.core.level.TurnText
import app.moonrake.core.level.Turns
import app.moonrake.core.model.MeshStatus
import app.moonrake.core.model.Point
import app.moonrake.core.model.PrinterInfo
import app.moonrake.core.model.ScrewConfig
import app.moonrake.core.model.ScrewReading
import app.moonrake.core.model.ScrewsConfig
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs

class TurnsTest {
    @Test fun `the dial is turns and minutes, not a decimal`() {
        assertEquals("one and a quarter turns, not 1.15", 1.25, Turns.parse("01:15")!!.turns, 0.0)
        assertEquals(0.25, Turns.parse("00:15")!!.turns, 0.0)
        assertEquals(1.0 + 20.0 / 60, Turns.parse("01:20")!!.turns, 1e-12)
        assertEquals("Klipper may round up to this", 1.0, Turns.parse("00:60")!!.turns, 0.0)
        assertEquals(12.5, Turns.parse("12:30")!!.turns, 0.0)
        assertEquals("01:00", Turns.parse("00:60")!!.clock)
    }

    @Test fun `anything else is refused`() {
        for (bad in listOf("", "1.15", "01:75", "CW 00:10", "-01:10", "01:15:00", ":15", "01:")) assertNull(bad, Turns.parse(bad))
    }

    @Test fun `turns in words`() {
        val expected = mapOf(
            "00:00" to "no turn", "00:01" to "a tiny nudge", "00:03" to "a tiny nudge", "00:04" to "just under an eighth of a turn", "00:08" to "an eighth of a turn", "00:11" to "just over an eighth of a turn", "00:12" to "just under a quarter turn", "00:15" to "a quarter turn",
            "00:17" to "just over a quarter turn", "00:30" to "half a turn", "00:33" to "just over half a turn", "00:45" to "three quarters of a turn", "00:59" to "1 full turn",
            "00:60" to "1 full turn", "01:00" to "1 full turn", "01:15" to "1 full turn and a quarter", "01:30" to "1 full turn and a half",
            "02:45" to "2 full turns and three quarters", "01:58" to "just under 2 full turns",
        )
        val wrong = expected.filter { (k, v) -> Turns.parse(k)!!.words != v }.map { (k, v) -> "$k: wanted '$v', got '${Turns.parse(k)!!.words}'" }
        assertTrue(wrong.joinToString("\n"), wrong.isEmpty())
    }

    @Test fun `the words are never far from the exact value`() {
        val part = mapOf("an eighth" to .125, "a quarter" to .25, "three eighths" to .375, "half" to .5, "a half" to .5, "five eighths" to .625, "three quarters" to .75, "seven eighths" to .875)
        for (min in 5..240) {
            val w = Turns(min).words
            val full = Regex("(\\d+) full turn").find(w)?.groupValues?.get(1)?.toDouble() ?: 0.0
            val rest = part.entries.filter { it.key in w }.maxByOrNull { it.key.length }?.value ?: 0.0
            assertTrue("$min: $w", abs(full + rest - min / 60.0) <= 4.0 / 60)
        }
    }

    @Test fun `short amounts for the map, rounded like the words`() {
        assertEquals(
            listOf("<\u215B", "\u215B", "\u00BC", "\u215C", "\u00BD", "\u215D", "\u00BE", "\u215E", "1", "1\u00BC", "3\u00BD"),
            listOf(3, 4, 15, 22, 31, 37, 45, 53, 57, 75, 210).map { Turns(it).short },
        )
    }

    @Test fun `one line per knob`() {
        fun knob(raise: Double, minutes: Int, base: Boolean = false) =
            KnobReading("screw2", "Back left", null, 0.0, raise, if (raise > 0) Direction.Clockwise else Direction.Counterclockwise, Turns(minutes), base)
        assertEquals("Back left: turn clockwise, a quarter turn", TurnText.line(knob(0.18, 15)))
        assertEquals("Back left: turn counterclockwise, half a turn", TurnText.line(knob(-0.35, 30)))
        assertEquals("Back left: leave it", TurnText.line(knob(0.04, 3)))
        assertEquals("Back left: don\u2019t turn", TurnText.line(knob(0.0, 0, base = true)))
    }

    @Test fun `instruction and effect`() {
        assertEquals("Turn clockwise, a quarter turn", TurnText.instruction(Direction.Clockwise, Turns(15)))
        assertEquals("00:16 on Klipper\u2019s dial, 0.27 turns", TurnText.exact(Turns(16)))
        assertEquals("Raises this corner by 0.18 mm", TurnText.effect(0.18))
        assertEquals("Lowers this corner by 0.18 mm", TurnText.effect(-0.18))
        assertEquals("Level with the reference", TurnText.effect(0.0))
    }

    @Test fun `threads`() {
        assertEquals(Thread(true, "M4", 0.7), Thread.of("CW-M4"))
        assertEquals(Thread(false, "M3", 0.5), Thread.of("ccw-m3"))
        assertNull(Thread.of("CW-M8"))
        assertNull(Thread.of("M4"))
    }
}

class KnobsTest {
    private val config = ScrewsConfig(
        listOf(
            ScrewConfig("screw1", "front left", Point(73.0, 38.5)), ScrewConfig("screw2", "front right", Point(235.0, 38.5)),
            ScrewConfig("screw3", "back right", Point(235.0, 208.5)), ScrewConfig("screw4", "back left", Point(73.0, 208.5)),
        ),
        "CW-M4",
    )
    private val info = PrinterInfo(probeOffset = Point(-41.5, -7.0), screws = config)

    /** Klipper's own arithmetic, see screws_tilt_adjust.py. */
    private fun klipper(z: List<Double>, clockwiseThread: Boolean = true, pitch: Double = 0.7) = z.mapIndexed { i, v ->
        val diff = z[0] - v
        val adjust = if (abs(diff) < 0.001) 0.0 else diff / pitch
        val sign = if ((adjust >= 0) == clockwiseThread) "CW" else "CCW"
        val full = abs(adjust).toInt()
        val minutes = Math.rint((abs(adjust) - full) * 60).toInt()
        "screw${i + 1}" to ScrewReading(v, if (i == 0) (if (clockwiseThread) "CW" else "CCW") else sign, if (i == 0) "00:00" else "%02d:%02d".format(full, minutes), i == 0)
    }.toMap()

    private fun measure(vararg z: Double) = Knobs.read(klipper(z.toList()), config, info, 0)!!

    @Test fun `knobs sit where the probe goes, not where the nozzle goes`() {
        val at = measure(0.0, 0.0, 0.0, 0.0).knobs.associate { it.name to it.at }
        assertEquals(Point(31.5, 31.5), at["Front left"])
        assertEquals(Point(193.5, 31.5), at["Front right"])
        assertEquals(Point(193.5, 201.5), at["Back right"])
        assertEquals(Point(31.5, 201.5), at["Back left"])
        assertNull("without a probe offset no position is claimed", Knobs.physical(config.screws[0], null))
    }

    @Test fun `a low corner has to come up, which is clockwise from above on a CW thread`() {
        val m = measure(2.5, 2.3, 2.7, 2.5)
        val low = m.knobs.first { it.name == "Front right" }
        assertEquals(0.2, low.raise, 1e-9)
        assertEquals(Direction.Clockwise, low.direction)
        assertEquals("0.2 mm at 0.7 mm per turn", 17, low.turns.minutes)
        val high = m.knobs.first { it.name == "Back right" }
        assertEquals(-0.2, high.raise, 1e-9)
        assertEquals(Direction.Counterclockwise, high.direction)
        assertTrue(Knobs.consistent(m, "CW-M4"))
        assertFalse("the same directions would be wrong on a CCW thread", Knobs.consistent(m, "CCW-M4"))
    }

    @Test fun `largest correction first, reference last`() {
        val m = measure(2.5, 2.45, 2.9, 2.2)
        assertEquals(listOf("Back right", "Back left", "Front right", "Front left"), m.ordered.map { it.name })
        assertTrue(m.ordered.last().isBase)
        assertEquals(0.7, m.spread, 1e-9)
        assertFalse(m.levelEnough)
    }

    @Test fun `level enough within five hundredths`() {
        assertTrue(measure(2.5, 2.45, 2.55, 2.5).levelEnough)
        assertFalse(measure(2.5, 2.449, 2.5, 2.5).levelEnough)
        // The limit stays below the 6 minutes that Klipper's guide suggests, on every thread.
        for (pitch in listOf(0.5, 0.7, 0.8, 1.0)) assertTrue(Knobs.TOLERANCE_MM / pitch * 60 <= 6.0 + 1e-9)
    }

    @Test fun `half a result is no result`() {
        val r = klipper(listOf(1.0, 1.1, 1.2, 1.3))
        assertNull(Knobs.read(emptyMap(), config, info, 0))
        assertNull(Knobs.read(r - "screw3", config, info, 0))
        assertNull(Knobs.read(r + ("screw5" to r.getValue("screw2")), config, info, 0))
        assertNull("no reference", Knobs.read(r + ("screw1" to r.getValue("screw1").copy(isBase = false)), config, info, 0))
        assertNull("two references", Knobs.read(r + ("screw2" to r.getValue("screw2").copy(isBase = true)), config, info, 0))
        assertNull(Knobs.read(r + ("screw2" to r.getValue("screw2").copy(adjust = "1.15")), config, info, 0))
        assertNull(Knobs.read(r + ("screw2" to r.getValue("screw2").copy(sign = "LEFT")), config, info, 0))
    }

    @Test fun `the console says the same as the structured result`() {
        val lines = listOf(
            "// probe: at 31.500,31.500 bed will contact at z=2.487500",
            "// 01:20 means 1 full turn and 20 minutes, CW=clockwise, CCW=counter-clockwise",
            "// front left (base) : x=73.0, y=38.5, z=2.48750",
            "// front right : x=235.0, y=38.5, z=2.36000 : adjust CW 00:11",
            "// back right : x=235.0, y=208.5, z=2.71500 : adjust CCW 00:20",
            "// back left : x=73.0, y=208.5, z=2.47250 : adjust CW 00:01",
        )
        val m = Knobs.read(Knobs.fromConsole(lines, config), config, info, 0, fromConsole = true)!!
        assertTrue(m.fromConsole)
        assertEquals(listOf("Back right", "Front right", "Back left", "Front left"), m.ordered.map { it.name })
        assertEquals(20, m.ordered[0].turns.minutes)
        assertTrue(Knobs.consistent(m, "CW-M4"))
        assertNull("one line is missing", Knobs.read(Knobs.fromConsole(lines.dropLast(1), config), config, info, 0))
        assertEquals(0, Knobs.fromConsole(listOf("// back left : x=10.0, y=20.5, z=2.47250 : adjust CW 00:01"), config).size)
    }

    @Test fun `probe reports are counted by spot`() {
        assertEquals("31.500,31.500", Knobs.probedAt("// probe: at 31.500,31.500 bed will contact at z=2.487500"))
        assertEquals("31.500,31.500", Knobs.probedAt("// probe at 31.500,31.500 is z=2.487500"))
        assertNull(Knobs.probedAt("// front left (base) : x=73.0, y=38.5, z=2.48750"))
    }

    @Test fun `corner names when the config has none`() {
        assertEquals("Front left", Knobs.title(config.screws.first().copy(name = "front left screw"), config.screws))
        assertEquals("a name that is only that word stays", "Knob", Knobs.title(config.screws.first().copy(name = "knob"), config.screws))
        val plain = config.screws.map { it.copy(name = "screw at 73.000,38.500") }
        assertEquals(listOf("Front left", "Front right", "Back right", "Back left"), plain.map { Knobs.title(it, plain) })
    }

    @Test fun `trend after re-measuring`() {
        val tilted = measure(2.5, 2.2, 2.5, 2.8)
        val turned = setOf("screw2", "screw4")
        assertEquals(Trend.First, Trends.of(null, tilted, emptySet()))
        assertEquals(Trend.LevelEnough, Trends.of(null, measure(2.5, 2.5, 2.51, 2.5), emptySet()))
        assertEquals(Trend.Better, Trends.of(tilted, measure(2.5, 2.35, 2.5, 2.65), turned))
        assertEquals(Trend.NoChange, Trends.of(tilted, measure(2.5, 2.21, 2.5, 2.805), turned))
        assertEquals(Trend.WrongWay, Trends.of(tilted, measure(2.5, 1.9, 2.5, 3.1), turned))
        assertEquals("nothing was ticked, so no blame on the direction", Trend.Worse, Trends.of(tilted, measure(2.5, 1.9, 2.5, 3.1), emptySet()))
        assertEquals("one the right way, one the wrong way", Trend.Worse, Trends.of(tilted, measure(2.5, 2.4, 2.5, 3.2), turned))
    }

    @Test fun `what the user reads after re-measuring`() {
        val a = measure(2.5, 2.2, 2.5, 2.8)
        fun text(m: Measurement, prev: Measurement?, t: Set<String>) = LevelText.verdict(LevelState(current = m, previous = prev, trend = Trends.of(prev, m, t)))!!
        assertEquals("the map shows the spread", "2 knobs to turn", text(a, null, emptySet()).title)
        assertEquals("Getting better: 0.60 mm to 0.30 mm", text(measure(2.5, 2.35, 2.5, 2.65), a, emptySet()).title)
        val wrong = text(measure(2.5, 1.9, 2.5, 3.1), a, setOf("screw2", "screw4"))
        assertEquals("Turned the wrong way: 0.60 mm to 1.20 mm", wrong.title)
        assertTrue(wrong.text.contains("the other way round"))
        val worse = text(measure(2.5, 1.9, 2.5, 3.1), a, emptySet())
        assertTrue(worse.text.contains("loose") && worse.text.contains("other way round"))
        assertEquals("Level enough", text(measure(2.5, 2.5, 2.5, 2.5), a, emptySet()).title)
        assertNull(LevelText.verdict(LevelState()))
    }

    @Test fun `ticked and finished knobs are no longer open`() {
        val m = measure(2.5, 2.2, 2.52, 2.8)
        fun open(turned: Set<String>) = LevelState(current = m, turned = turned).open.map(KnobReading::name)
        assertEquals(setOf("Front right", "Back left"), open(emptySet()).toSet())
        assertEquals(listOf("Back left"), open(setOf("screw2")))
    }

    @Test fun `failures say what to look at`() {
        val cases = mapOf(
            "No trigger on probe after full movement" to "The probe did not touch the bed",
            "Probe triggered prior to movement" to "The probe was already pressed",
            "BLTouch failed to raise probe" to "The BLTouch pin did not respond",
            "BLTouch failed to verify sensor state" to "The BLTouch pin did not respond",
            "Probe samples exceed samples_tolerance" to "The readings did not agree",
            "Must home before probe" to "The printer lost its position",
            "Must home axis first: 73.000 38.500 10.000 [0.000]" to "The printer lost its position",
            "Move out of range: 276.500 38.500 10.000 [0.000]" to "A measuring point is out of reach",
            "No trigger on x after full movement" to "Homing failed",
            "Endstop y still triggered after retract" to "Homing failed",
            "Homing failed due to printer shutdown" to "Homing failed",
            "Klippy Disconnected" to "Klipper stopped",
            "Something new" to "Measuring failed",
        )
        val wrong = cases.filter { (m, t) -> LevelFailures.of(m).title != t }.map { (m, t) -> "$m: wanted '$t', got '${LevelFailures.of(m).title}'" }
        assertTrue(wrong.joinToString("\n"), wrong.isEmpty())
        assertEquals("Klipper's own words are kept", "Something new", LevelFailures.of("Something new").detail)
    }
}

class MeshTest {
    private fun mesh(f: (Int, Int) -> Double) = MeshStatus("default", Point(15.0, 15.0), Point(190.0, 215.0), (0 until 7).map { r -> (0 until 7).map { c -> f(r, c) } })

    @Test fun `pure tilt can be fixed with knobs`() {
        val r = Meshes.report(mesh { row, col -> 0.03 * col + 0.02 * row })!!
        assertEquals(0.30, r.range, 1e-9)
        assertEquals(0.30, r.tilt, 1e-9)
        assertEquals(0.0, r.warp, 1e-9)
        assertEquals(0 to 0, r.minAt)
        assertEquals(6 to 6, r.maxAt)
        assertEquals("Mostly tilt: 0.30 mm from one side to the other. Level the bed to fix that.", Meshes.meaning(r, true))
        assertEquals("Mostly tilt: 0.30 mm from one side to the other. The bed screws can fix that.", Meshes.meaning(r, false))
    }

    @Test fun `a dent is warp, which knobs cannot fix`() {
        val r = Meshes.report(mesh { row, col -> -0.02 * (18 - (row - 3) * (row - 3) - (col - 3) * (col - 3)) })!!
        assertEquals(0.0, r.tilt, 1e-9)
        assertEquals(r.range, r.warp, 1e-9)
        assertEquals(3 to 3, r.minAt)
        assertTrue(Meshes.meaning(r, true), Meshes.meaning(r, true).contains("knobs cannot fix") || Meshes.meaning(r, true).contains("Knobs cannot fix"))
    }

    @Test fun `mixed, flat and missing`() {
        val both = Meshes.report(mesh { row, col -> 0.025 * col + if (row == 3 && col == 3) 0.4 else 0.0 })!!
        assertTrue(Meshes.meaning(both, true).startsWith("Mostly warp"))
        assertEquals("The bed is flat to within 0.06 mm. Nothing to fix.", Meshes.meaning(Meshes.report(mesh { row, _ -> 0.01 * row })!!, true))
        assertNull(Meshes.report(MeshStatus()))
        assertNotNull(Meshes.report(MeshStatus(probed = listOf(listOf(0.1)))))
    }

    @Test fun `an adaptive mesh covers only part of the bed`() {
        assertTrue(Meshes.isPartial(MeshStatus(profile = "adaptive-1A2B3C4D")))
        assertFalse(Meshes.isPartial(MeshStatus(profile = "default")))
    }
}
