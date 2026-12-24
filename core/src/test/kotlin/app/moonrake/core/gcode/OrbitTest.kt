package app.moonrake.core.gcode

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs
import kotlin.math.hypot

class OrbitTest {
    private val w = 1080
    private val h = 1500
    private val room = Box(0f, 0f, 235f, 235f, 250f)
    private val box = Box(60f, 80f, 170f, 175f, 20f)

    private fun corners(b: Box) = listOf(b.left, b.right).flatMap { x -> listOf(b.front, b.back).flatMap { y -> listOf(0f, b.top).map { Spot(x.toDouble(), y.toDouble(), it.toDouble()) } } }

    @Test fun `shows all of the model and not much more`() {
        for (above in listOf(false, true)) for ((w, h) in listOf(1080 to 1500, 2400 to 700, 500 to 500)) for (b in listOf(box, Box(0f, 0f, 235f, 235f, 250f), Box(100f, 100f, 101f, 101f, 0.2f))) {
            val o = Orbit.around(b, w, h, above)
            val at = corners(b).map { o.pixel(it, w, h) }
            assertTrue("$b $w x $h: $at", at.all { it.x in 0.0..w.toDouble() && it.y in 0.0..h.toDouble() })
            if (b.width > 50) {
                val used = maxOf((at.maxOf { it.x } - at.minOf { it.x }) / w, (at.maxOf { it.y } - at.minOf { it.y }) / h)
                assertTrue("$b $w x $h: $used", used > 0.6)
            }
        }
    }

    @Test fun `what is where on the screen`() {
        val o = Orbit.around(box, w, h)
        val middle = o.pixel(Spot(o.x, o.y, o.z), w, h)
        assertEquals(w / 2.0, middle.x, 0.01)
        assertEquals(h / 2.0, middle.y, 0.01)
        fun at(x: Double, y: Double, z: Double) = o.pixel(Spot(x, y, z), w, h)
        assertTrue("up is up", at(o.x, o.y, 20.0).y < at(o.x, o.y, 0.0).y)
        // From the front left corner: that corner is the lowest on the screen, the one at the back right the highest.
        val low = at(60.0, 80.0, 0.0); val left = at(60.0, 175.0, 0.0); val right = at(170.0, 80.0, 0.0); val far = at(170.0, 175.0, 0.0)
        assertTrue("$low $left $right $far", low.y > left.y && low.y > right.y && far.y < left.y && far.y < right.y && left.x < low.x && right.x > low.x)
    }

    @Test fun `from above, the front of the bed is at the bottom and nothing is mirrored`() {
        val o = Orbit.around(box, w, h, above = true)
        assertTrue(o.fromAbove)
        val a = o.pixel(Spot(60.0, 80.0, 0.0), w, h); val b = o.pixel(Spot(170.0, 80.0, 0.0), w, h); val c = o.pixel(Spot(60.0, 175.0, 0.0), w, h)
        assertTrue(a.x < b.x && abs(a.y - b.y) < 0.01)
        assertTrue(c.y < a.y && abs(a.x - c.x) < 0.01)
        assertEquals((b.x - a.x) / 110, (a.y - c.y) / 95, 0.001)
    }

    @Test fun `turning follows the finger`() {
        val o = Orbit.around(box, w, h)
        val near = Spot(60.0, 80.0, 0.0)
        assertTrue("to the right", o.turn(10.0, 0.0).pixel(near, w, h).x > o.pixel(near, w, h).x)
        assertTrue("down", o.turn(0.0, 10.0).pixel(Spot(o.x, o.y, 20.0), w, h).let { it.y - o.turn(0.0, 10.0).pixel(Spot(o.x, o.y, 0.0), w, h).y } > o.pixel(Spot(o.x, o.y, 20.0), w, h).y - o.pixel(Spot(o.x, o.y, 0.0), w, h).y)
        assertEquals("not below the bed", 4.0, o.turn(0.0, -500.0).pitch, 0.0)
        assertEquals("not over the top", 90.0, o.turn(0.0, 500.0).pitch, 0.0)
        assertTrue(o.turn(0.0, -500.0).eye.z > 0)
    }

    @Test fun `what is under the finger stays there`() {
        for (start in listOf(Orbit.around(box, w, h), Orbit.around(box, w, h, true), Orbit(200.0, 15.0, 300.0, 100.0, 100.0, 5.0))) {
            // A point in the plane of the picture, through the middle
            val mm = start.scale(w, h)
            val moved = start.pan(120.0, -80.0, w, h, room)
            val p = moved.pixel(Spot(start.x, start.y, start.z), w, h)
            // Unless the middle would leave the printer
            if (moved.z > 0.0) { assertEquals(w / 2.0 + 120, p.x, 1.0); assertEquals(h / 2.0 - 80, p.y, 1.0) }
            val closer = start.zoom(2.0, 300.0, 400.0, w, h, room)
            assertEquals(start.distance / 2, closer.distance, 1e-9)
            assertEquals(mm / 2, closer.scale(w, h), 1e-9)
            val same = start.zoom(1.0, 300.0, 400.0, w, h, room)
            assertTrue(hypot(same.x - start.x, same.y - start.y) < 1e-9)
        }
        val above = Orbit.around(box, w, h, true)
        val spot = Spot(130.0, 150.0, 0.0)
        val at = above.pixel(spot, w, h)
        val after = above.zoom(1.7, at.x, at.y, w, h, room).pixel(spot, w, h)
        assertEquals(at.x, after.x, 0.5)
        assertEquals(at.y, after.y, 0.5)
    }

    @Test fun `stays with the printer`() {
        var o = Orbit.around(box, w, h)
        repeat(50) { o = o.pan(900.0, 700.0, w, h, room) }
        assertTrue("$o", o.x in 0.0..235.0 && o.y in 0.0..235.0 && o.z in 0.0..250.0)
        repeat(50) { o = o.zoom(3.0, 0.0, 0.0, w, h, room) }
        assertEquals(Orbit.NEAREST, o.distance, 0.0)
        repeat(50) { o = o.zoom(0.3, 900.0, 0.0, w, h, room) }
        assertEquals(Orbit.FURTHEST, o.distance, 0.0)
        assertTrue(o.matrix(0, 0).all { it.isFinite() })
    }

    @Test fun `depth grows with the distance, and the bed is always inside`() {
        for (d in listOf(Orbit.NEAREST, 100.0, 400.0, Orbit.FURTHEST)) for (pitch in listOf(4.0, 30.0, 90.0)) {
            val o = Orbit(38.0, pitch, d, 117.0, 117.0, 0.0)
            val m = o.matrix(w, h)
            fun depth(s: Spot): Double {
                val z = m[2] * s.x + m[6] * s.y + m[10] * s.z + m[14]; val q = m[3] * s.x + m[7] * s.y + m[11] * s.z + m[15]
                return z / q
            }
            val e = o.eye
            fun on(f: Double) = Spot(e.x + (o.x - e.x) * f, e.y + (o.y - e.y) * f, e.z + (o.z - e.z) * f)
            assertTrue(depth(on(0.5)) < depth(on(1.0)) && depth(on(1.0)) < depth(on(1.2)))
            assertTrue(depth(on(1.0)) in -1.0..1.0)
        }
    }
}
