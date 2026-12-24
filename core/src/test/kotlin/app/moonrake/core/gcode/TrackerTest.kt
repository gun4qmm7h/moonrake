package app.moonrake.core.gcode

import app.moonrake.mock.Flavor
import app.moonrake.mock.MadeFile
import app.moonrake.mock.Slicer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.hypot

/** Millimetres that [place] is ahead of the nozzle, negative if behind. Looks only at the command that the printer is busy with. */
internal fun ahead(path: Toolpath, made: MadeFile, place: Double, t: Double): Double {
    val step = made.at(t)
    val end = made.steps[step].end
    var before = step
    while (before >= 0 && made.steps[before].end == end) before--
    val first = if (before < 0) 0 else path.readUpTo(made.steps[before].end.toLong())
    // Its last corner may have been merged with the next command.
    val last = minOf(path.readUpTo(end.toLong()) + 1, path.corners - 1)
    val (x, y, _) = made.nozzle(t)
    var best = Double.MAX_VALUE
    var at = first.toDouble()
    for (i in first + 1..last) {
        val dx = path.x[i] - path.x[i - 1]; val dy = path.y[i] - path.y[i - 1]
        val f = if (dx == 0f && dy == 0f) 1.0 else (((x - path.x[i - 1]) * dx + (y - path.y[i - 1]) * dy) / (dx * dx + dy * dy)).coerceIn(0.0, 1.0)
        val d = hypot(path.x[i - 1] + f * dx - x, path.y[i - 1] + f * dy - y)
        val here = i - 1 + f
        // While it only feeds filament, several places are the same spot.
        if (d < best - 0.03 || d < best + 0.001 && kotlin.math.abs(here - place) < kotlin.math.abs(at - place)) { at = here }
        best = minOf(best, d)
    }
    return if (place >= at) path.between(at, place) else -path.between(place, at)
}

/** The printer here is the one of [MadeFile]: it reads almost two seconds ahead of its nozzle, in whole lines, as Klipper does. */
class TrackerTest {
    private val made = Slicer(arcs = true).slice(Slicer.bracket(3.0))
    private val path = read(made)

    private class Result(val worst: Double, val least: Double, val off: Int, val lost: Int, val count: Int, val end: Double) {
        override fun toString() = "%.2f mm ahead at most, %.2f mm behind, off %d times, not found %d times of %d".format(worst, -least, off, lost, count)
    }

    private fun follow(
        path: Toolpath, made: MadeFile, from: Double, to: Double, skipped: (Int) -> Boolean = { false }, every: (Int) -> Double = { 0.25 },
        settle: Int = 0, shift: (Double, Double) -> Pair<Double, Double> = { x, y -> x to y },
    ): Result {
        val tracker = Tracker(path)
        var t = from
        var worst = -1e9; var least = 1e9; var lost = 0; var off = 0; var n = 0
        while (t < to) {
            val (x, y, _) = made.nozzle(t)
            val (sx, sy) = shift(x, y)
            val place = tracker.update((t * 1000).toLong(), made.read(t).toLong(), sx, sy, skipped)
            if (n >= settle) {
                val a = ahead(path, made, place, t)
                worst = maxOf(worst, a); least = minOf(least, a)
                if (a > 1 || a < -1) off++
                if (!tracker.found) lost++
            }
            t += every(n++)
        }
        return Result(worst, least, off, lost, n, tracker.place)
    }

    private fun after(t: Double) = made.startOf(made.steps.indexOfFirst { it.x != 0.0 } + 1) + t

    @Test fun `follows a whole print`() {
        for (m in listOf(made, Slicer(Flavor.Cura).slice(Slicer.bracket(2.0)))) {
            val p = read(m)
            val r = follow(p, m, after(0.1), m.seconds - 3)
            println("whole: $r")
            assertTrue("$r", r.worst < 0.5 && r.least > -0.5 && r.lost == 0 && r.count > 1_000)
        }
    }

    @Test fun `finds the nozzle at once in the middle of a print`() {
        var wrong = 0
        for (k in 1..200) {
            val t = after(k * (made.seconds - 60) / 200)
            val place = Tracker(path).update(1_000_000, made.read(t).toLong(), made.nozzle(t).first, made.nozzle(t).second)
            val a = ahead(path, made, place, t)
            // Another line that passes the same spot may be taken for it, but only one that has been read.
            if (kotlin.math.abs(a) > 0.5) wrong++
            assertTrue("$k: $a mm", kotlin.math.abs(a) < 160)
        }
        assertTrue("$wrong of 200", wrong <= 6)
    }

    @Test fun `is right again soon after a wrong start`() {
        for (k in 1..60) {
            val t = after(k * (made.seconds - 60) / 60)
            val r = follow(path, made, t, t + 8, settle = 20)
            assertTrue("$k: $r", r.worst < 0.5 && r.least > -0.5)
        }
    }

    @Test fun `gaps between reports do no harm`() {
        val r = follow(path, made, after(0.1), made.seconds - 12, every = { if (it % 40 == 39) 11.0 else if (it % 7 == 3) 1.3 else 0.25 })
        println("gaps: $r")
        assertTrue("$r", r.worst < 0.5 && r.least > -0.5)
    }

    @Test fun `objects that are left out`() {
        val name = "PEG_2"
        val left = made.steps.filter { it.part != name }
        val printed = MadeFile(made.bytes, left, made.layers, made.height, made.objects)
        val part = path.names.indexOf(name) + 1
        val r = follow(path, printed, after(0.1), printed.seconds - 3, skipped = { it == part })
        println("skipped: $r")
        assertTrue("$r", r.worst < 0.5 && r.least > -0.5 && r.lost < r.count / 50)
    }

    @Test fun `with the nozzle off its path, only what is surely done counts`() {
        // As if the printer corrected a skew of a millimetre: now and then the spot is on some line, but on the wrong one.
        for (by in listOf(0.7 to -0.8, 0.3 to 0.1, -2.0 to 0.0)) {
            val r = follow(path, made, after(20.0), made.seconds - 12, settle = 40, shift = { x, y -> x + by.first to y + by.second })
            println("skewed: $r")
            assertTrue("$by: $r", r.worst <= 0.0)
            assertTrue("$by: $r", r.least > -900)
        }
        val t = Tracker(path)
        // And without any position at all
        var place = 0.0
        for (i in 0..80) place = t.update(i * 250L, made.read(100 + i * 0.25).toLong(), null, null)
        assertFalse(t.found)
        assertTrue(ahead(path, made, place, 120.0) in -900.0..0.0)
    }

    @Test fun `a pause ends where the reading ended`() {
        val t = Tracker(path)
        val head = made.read(100.0).toLong()
        t.update(0, head, made.nozzle(100.0).first, made.nozzle(100.0).second)
        assertTrue(t.found)
        for (i in 1..20) t.update(i * 250L, head, 5.0, 230.0)
        assertFalse(t.found)
        assertEquals(path.readUpTo(head).toDouble(), t.place, 0.0)
        // On it goes.
        val place = t.update(60_000, made.read(103.0).toLong(), made.nozzle(103.0).first, made.nozzle(103.0).second)
        assertTrue(t.found)
        assertEquals(0.0, ahead(path, made, place, 103.0), 0.5)
    }

    @Test fun `the same file again starts at the beginning`() {
        val t = Tracker(path)
        t.update(0, made.read(200.0).toLong(), made.nozzle(200.0).first, made.nozzle(200.0).second)
        assertTrue(t.place > 1_000)
        assertEquals(0.0, t.update(250, 0, 0.0, 200.0), 0.0)
        assertEquals(0.0, t.update(500, 700, 0.0, 200.0), 0.0)
        val s = after(3.0)
        assertEquals(0.0, ahead(path, made, t.update(750, made.read(s).toLong(), made.nozzle(s).first, made.nozzle(s).second), s), 0.5)
    }

    @Test fun `a long slow move is not over before the nozzle gets there`() {
        val p = read("G1 X0 Y0 Z.2\nM83\nG1 X200 E10 F600\nG1 Y1 E.1\nG1 X0 E10\n")
        val t = Tracker(p)
        for (i in 0..70) assertEquals(i * 2.5 / 200, t.update(i * 250L, 1_000, i * 2.5, 0.0), 1e-6)
    }

    // Gliding from one report to the next

    @Test fun `glides at an even pace`() {
        val p = read("G1 X0 Y0 Z.2\nM83\nG1 X1 E1\nG1 X2 Y.1 E1\nG1 X3 Y0 E1\nG1 X103 Y0 E10\n")
        val g = Glide(p)
        g.aim(0.0, 0)
        assertFalse(g.moving)
        g.aim(3.07, 1_000)
        var last = 0.0
        for (t in 1_032..1_320 step 32) {
            val now = p.between(0.0, g.step(t.toLong()))
            assertEquals("at $t", 1.0, now - last, 0.02)
            last = now
        }
        assertEquals(3.07, g.place, 1e-9)
        assertFalse(g.moving)
        // The next report comes before it has arrived.
        g.aim(3.2, 2_000)
        g.step(2_160)
        val half = g.place
        assertTrue(half in 3.1..3.17)
        g.aim(3.3, 2_160)
        assertEquals(half, g.place, 1e-9)
        assertEquals(3.3, g.step(9_000), 0.0)
    }

    @Test fun `jumps when it has to`() {
        val g = Glide(path)
        g.aim(500.0, 0)
        assertEquals("too far to glide", 500.0, g.place, 0.0)
        g.aim(501.0, 100)
        assertTrue(g.moving)
        g.aim(20.0, 200)
        assertEquals("never backwards", 20.0, g.place, 0.0)
        g.aim(21.0, 300, smooth = false)
        assertEquals("not for people who want no movement", 21.0, g.place, 0.0)
        assertFalse(g.moving)
    }

    // Lengths along the path

    @Test fun `lengths and places`() {
        val p = read("G1 X0 Y0 Z.2\nM83\nG1 X10 E1\nG1 Y10 E1\nG28\nG1 X50 Y50\nG1 X60 E1\n")
        assertEquals("-0 0 0.2, 10 0 0.2, 10 10 0.2, -50 50 0.2, 60 50 0.2", p.words())
        assertEquals(30.0, p.between(0.0, 4.0), 1e-6)
        assertEquals(7.0, p.between(0.5, 1.2), 1e-6)
        assertEquals(2.0, p.between(0.5, 0.7), 1e-6)
        assertEquals(0.0, p.between(2.0, 3.0), 1e-6)
        assertEquals(5.0, p.between(0.0, 4.0, 5.0), 1e-6)
        assertEquals(1.2, p.onward(0.5, 7.0, 4.0), 1e-6)
        assertEquals(3.4, p.onward(0.0, 24.0, 4.0), 1e-6)
        assertEquals(4.0, p.onward(0.0, 99.0, 4.0), 0.0)
        assertEquals(Spot(55.0, 50.0, p.z[4].toDouble()), p.at(3.5))
        assertEquals(p.end, 4.0, 0.0)
        assertEquals(60.0, p.at(99.0).x, 0.0)
    }
}
