package app.moonrake.core.gcode

import app.moonrake.mock.Slicer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.InputStream
import java.util.Random
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.sin

/** A path takes only so much room and time, whatever is in the file. */
class PathBudgetTest {
    @Test fun `curves need far fewer corners than the file has`() {
        val r = 20.0
        val text = StringBuilder("G90\nM83\nG1 X$r Y0 Z.2\n")
        for (i in 1..2_000) text.append("G1 X%.3f Y%.3f E.002\n".format(java.util.Locale.ROOT, r * cos(i * Math.PI / 1_000), r * sin(i * Math.PI / 1_000)))
        val path = read(text.toString())
        assertEquals(0.02, path.tolerance, 0.0)
        // One piece may stand off by the tolerance in its middle.
        val least = Math.PI / kotlin.math.acos(1 - 0.02 / r)
        assertTrue("${path.corners}, at best $least", path.corners < least * 1.3)
        for (i in 1 until path.corners) {
            assertEquals(r, hypot(path.x[i], path.y[i]).toDouble(), 0.002)
            assertTrue(hypot(path.x[i] + path.x[i - 1], path.y[i] + path.y[i - 1]) / 2 > r - 0.021)
        }
    }

    @Test fun `with too little room the path gets coarser, and says so`() {
        val made = Slicer().slice(Slicer.bracket(4.0))
        val fine = read(made)
        val coarse = read(made, most = fine.corners / 2)
        assertTrue("${coarse.corners}", coarse.corners <= fine.corners / 2)
        assertTrue("${coarse.tolerance}", coarse.tolerance > 0.02)
        assertFalse(coarse.cut)
        assertEquals(fine.layers.size, coarse.layers.size)
        assertEquals(fine.names, coarse.names)
        // Still the same thing, layer by layer, and in the same order.
        for (l in fine.layers.indices) {
            assertEquals(fine.layers[l].z, coarse.layers[l].z)
            val a = printed(fine, l); val b = printed(coarse, l)
            // At the coarsest, the ends of the infill get rounded.
            assertEquals("layer $l, tolerance ${coarse.tolerance}", a, b, a * 0.06)
        }
        var i = 0
        for (k in 1 until fine.corners) {
            if (!fine.prints(k)) continue
            while (i < coarse.corners - 1 && !near(coarse, i, fine, k)) i++
            assertTrue("corner $k of the fine path is on the coarse one", i < coarse.corners - 1)
        }
        for (k in 1 until coarse.corners) if (coarse.prints(k)) assertTrue(coarse.part(k) in 0..4)
    }

    private fun near(c: Toolpath, i: Int, f: Toolpath, k: Int): Boolean {
        if (i < 1 || !c.prints(i) || kotlin.math.abs(c.z[i] - f.z[k]) > 0.05) return false
        val dx = c.x[i] - c.x[i - 1]; val dy = c.y[i] - c.y[i - 1]
        val t = (((f.x[k] - c.x[i - 1]) * dx + (f.y[k] - c.y[i - 1]) * dy) / (dx * dx + dy * dy).coerceAtLeast(1e-9f)).coerceIn(0f, 1f)
        // Every time it got coarser, what was left was already a little off.
        return hypot(c.x[i - 1] + t * dx - f.x[k], c.y[i - 1] + t * dy - f.y[k]) <= 2 * c.tolerance
    }

    private fun printed(p: Toolpath, layer: Int) = (p.layers[layer].first..p.lastOf(layer)).filter { p.prints(it) }.sumOf { p.length(it) }

    @Test fun `what does not fit at all is cut off, and says so`() {
        val random = Random(1)
        val text = StringBuilder("G90\nM83\nG1 X0 Y0 Z.2\n")
        for (i in 1..20_000) text.append("G1 X${random.nextInt(200)} Y${random.nextInt(200)} E1\n")
        val path = read(text.toString(), most = 5_000)
        assertTrue(path.cut)
        assertTrue("${path.corners}", path.corners <= 5_000)
        assertEquals(1, path.layers.size)
        assertTrue(path.readUpTo(Long.MAX_VALUE) == path.corners - 1)
    }

    @Test fun `every limit holds`() {
        val made = Slicer().slice(Slicer.bracket(2.0))
        for (most in listOf(256, 257, 300, 1_000, 3_333, 10_000, 10_001)) {
            val path = read(made, most)
            assertTrue("$most: ${path.corners}", path.corners <= most)
            assertTrue("$most", path.layers.isNotEmpty())
            for ((a, b) in path.layers.zipWithNext()) assertTrue("$most", a.first < b.first)
            assertTrue("$most", path.layers.last().first < path.corners)
        }
    }

    /** As large as the largest files of the user: 25 MB, with short lines all over. */
    @Test fun `a file of 25 MB, in time and in memory`() {
        val size = 25_000_000L
        val file = Curves(size)
        val runtime = Runtime.getRuntime()
        System.gc()
        val before = runtime.totalMemory() - runtime.freeMemory()
        val start = System.nanoTime()
        val path = GcodeReader(700_000, expected = size).read(file)
        val seconds = (System.nanoTime() - start) / 1e9
        System.gc()
        val used = runtime.totalMemory() - runtime.freeMemory() - before
        println("25 MB: ${path.corners} corners, tolerance ${path.tolerance}, %.2f s, %.1f MB, ${path.layers.size} layers".format(seconds, used / 1e6))
        assertTrue("${path.corners}", path.corners in 350_000..700_000)
        assertFalse(path.cut)
        assertTrue("$used bytes", used < 25_000_000)
        assertTrue("$seconds s", seconds < 20)
        assertEquals(file.layers, path.layers.size)
        assertEquals(size, file.sent)
    }

    /** Wavy circles without end, made while they are read. */
    private class Curves(private val size: Long) : InputStream() {
        var sent = 0L
        var layers = 0
        private var chunk = ByteArray(0)
        private var at = 0
        private var angle = 0.0
        private var turns = 0

        override fun read(): Int = throw UnsupportedOperationException()

        override fun read(b: ByteArray, off: Int, len: Int): Int {
            if (sent == size) return -1
            if (at == chunk.size) { chunk = more(); at = 0 }
            val n = minOf(len.toLong(), (chunk.size - at).toLong(), size - sent).toInt()
            chunk.copyInto(b, off, at, at + n)
            at += n; sent += n
            return n
        }

        private fun more(): ByteArray {
            val s = StringBuilder()
            if (sent == 0L) s.append("G90\nM83\n")
            if (turns % 20 == 0) { layers++; s.append(";LAYER_CHANGE\n;Z:${layers * 2 / 10.0}\n;HEIGHT:0.2\n;WIDTH:0.45\nG1 Z${layers * 2 / 10.0} F9000\n") }
            val r = 20 + turns % 20 * 0.45
            turns++
            repeat(400) { i ->
                angle += 2 * Math.PI / 400
                val w = r + 0.8 * sin(angle * 40)
                val x = Math.round((110 + w * cos(angle)) * 1000); val y = Math.round((110 + w * sin(angle)) * 1000)
                s.append("G1 X").append(x / 1000).append('.').append((x % 1000).toString().padStart(3, '0')).append(" Y").append(y / 1000).append('.').append((y % 1000).toString().padStart(3, '0'))
                s.append(if (i == 0) " F9000\n" else " E.01234\n")
            }
            return s.toString().toByteArray()
        }
    }
}
