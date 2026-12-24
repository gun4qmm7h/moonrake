package app.moonrake.core.gcode

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.asin
import kotlin.math.atan2
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min

/**
 * Collects the corners of a [Toolpath] and leaves out those that nobody would miss: slicers cut every curve into tiny
 * pieces. A corner goes when the straight line past it stays within the tolerance. When there are still more than [most],
 * the tolerance doubles, also for what is there already, so memory has a limit whatever the file holds.
 */
internal class PathBuilder(private val most: Int, tolerance: Double, expected: Int) {
    var size = 0; private set
    var tolerance = tolerance; private set

    /** Even the largest tolerance did not make enough room. Whatever comes now is not kept. */
    var full = false; private set

    private var x = FloatArray(expected.coerceIn(256, most + 1))
    private var y = FloatArray(x.size)
    private var z = FloatArray(x.size)
    private var ends = IntArray(x.size)
    private var kinds = ByteArray(x.size)
    private var parts = ByteArray(x.size)

    // Layers
    private var firsts = IntArray(256)
    private var tops = FloatArray(256)
    private var heights = FloatArray(256)
    var layers = 0; private set

    /** Nothing from here on may be joined with what was before. */
    private var barrier = 0

    /** Where the drawing of the first real layer starts. */
    private var real = 0

    private val base = tolerance

    // The straight line that is being made longer, from the corner before the last: which directions are still fine for it,
    // measured from the direction it started with, and how far it has reached.
    private var fresh = true
    private var ux = 0.0
    private var uy = 0.0
    private var low = 0.0
    private var high = 0.0
    private var reach = 0.0

    val lastIsPrint: Boolean get() = size > 0 && kinds[size - 1].toInt().let { it != Toolpath.TRAVEL && it != Toolpath.JUMP }
    val layerZ: Float get() = if (layers == 0) 0f else tops[layers - 1]
    val layerHeight: Float get() = if (layers == 0) 0f else heights[layers - 1]

    /** [kind] is the width of the line in hundredths of a millimetre, [Toolpath.TRAVEL] or [Toolpath.JUMP]. */
    fun add(px: Double, py: Double, pz: Double, end: Int, kind: Int, part: Int) {
        if (full) return
        if (size >= most && !squeeze()) return
        put(px.toFloat(), py.toFloat(), pz.toFloat(), end, kind, part)
    }

    /** The nozzle goes up or down on the spot. */
    fun lift(pz: Double, end: Int) {
        if (size == 0 || full) return
        val last = size - 1
        if (lastIsPrint) {
            add(x[last].toDouble(), y[last].toDouble(), pz, end, Toolpath.TRAVEL, 0)
        } else {
            // Part of the way to the next line. Only where that begins matters.
            z[last] = pz.toFloat()
            ends[last] = end
        }
    }

    /** Whatever follows belongs to another layer, if [open] says so before the next line is printed. */
    fun mark() { barrier = size }

    /** Starts a layer at the last [mark], or right here. */
    fun open(top: Double, height: Double, atMark: Boolean) {
        if (layers == firsts.size) {
            if (layers >= MOST_LAYERS) return
            firsts = firsts.copyOf(layers * 2); tops = tops.copyOf(layers * 2); heights = heights.copyOf(layers * 2)
        }
        if (!atMark) barrier = size
        firsts[layers] = if (layers == 0) 0 else barrier
        tops[layers] = top.toFloat()
        heights[layers] = height.toFloat()
        layers++
    }

    /** What was printed so far only cleaned the nozzle. The first real layer starts at the last [mark]. */
    fun beginReal(top: Double, height: Double) {
        real = barrier
        layers = 1
        tops[0] = top.toFloat()
        heights[0] = height.toFloat()
    }

    private fun put(px: Float, py: Float, pz: Float, end: Int, kind: Int, part: Int) {
        val at = if (joins(px.toDouble(), py.toDouble(), pz.toDouble(), kind, part)) size - 1 else { fresh = true; size++ }
        if (at == x.size) grow()
        x[at] = px; y[at] = py; z[at] = pz; ends[at] = end; kinds[at] = kind.toByte(); parts[at] = part.toByte()
    }

    /** Whether the last corner can go, because the line from the one before it to the new one passes close enough. */
    private fun joins(px: Double, py: Double, pz: Double, kind: Int, part: Int): Boolean {
        val p = size - 1
        if (p < 1 || size <= barrier || kind == Toolpath.JUMP) return false
        val before = kinds[p].toInt()
        if (before == Toolpath.JUMP || (before == Toolpath.TRAVEL) != (kind == Toolpath.TRAVEL) || parts[p] != part.toByte()) return false
        val print = kind != Toolpath.TRAVEL
        if (print && abs((before and 255) - kind) > min(20.0, 2 * tolerance / base)) return false
        val ax = x[p - 1].toDouble()
        val ay = y[p - 1].toDouble()
        val ex = x[p] - ax
        val ey = y[p] - ay
        val dx = px - ax
        val dy = py - ay
        val done = hypot(ex, ey)
        val far = hypot(dx, dy)
        if (done < 1e-6 || far < 1e-6) return false
        if (print) {
            val az = z[p - 1].toDouble()
            if (abs(az + (pz - az) * min(1.0, done / far) - z[p]) > max(0.005, tolerance / 4)) return false
        }
        if (fresh) { ux = ex / done; uy = ey / done; low = -PI; high = PI; reach = 0.0 }
        val furthest = max(reach, done)
        // Not where the way turns back.
        if (far < furthest - tolerance) return false
        val slack = if (done <= tolerance) PI else asin(tolerance / done)
        val was = atan2(ux * ey - uy * ex, ux * ex + uy * ey)
        val lowest = max(low, was - slack)
        val highest = min(high, was + slack)
        val now = atan2(ux * dy - uy * dx, ux * dx + uy * dy)
        if (now < lowest || now > highest) return false
        fresh = false
        low = lowest; high = highest; reach = furthest
        return true
    }

    /** Doubles the tolerance until a quarter of the room is free. False when there is no way to make some. */
    private fun squeeze(): Boolean {
        do {
            if (tolerance >= LARGEST) { full = size >= most; return !full }
            tolerance *= 2
            val count = size
            val starts = firsts.copyOf(layers)
            val marked = barrier
            val first = real
            var l = 0
            var newMark = -1
            size = 0; fresh = true; barrier = 0
            for (i in 0 until count) {
                while (l < starts.size && starts[l] <= i) { firsts[l++] = size; barrier = size }
                if (i == first) { real = size; barrier = size }
                if (i == marked) { newMark = size; barrier = size }
                // Goes to the same arrays, but never past the corner that is being read.
                put(x[i], y[i], z[i], ends[i], kinds[i].toInt().let { if (it == Toolpath.JUMP) it else it and 255 }, parts[i].toInt() and 255)
            }
            while (l < starts.size) firsts[l++] = size
            if (first >= count) real = size
            barrier = if (newMark >= 0) newMark else size
        } while (size > most - most / 4)
        return true
    }

    private fun grow() {
        val to = min(most.toLong() + 1, x.size + x.size / 2L + 16).toInt()
        x = x.copyOf(to); y = y.copyOf(to); z = z.copyOf(to); ends = ends.copyOf(to); kinds = kinds.copyOf(to); parts = parts.copyOf(to)
    }

    fun build(names: List<String>, color: Int?): Toolpath {
        val spare = x.size - size > size / 8
        fun cut(a: FloatArray) = if (spare) a.copyOf(size) else a
        val list = (0 until layers).map { Layer(firsts[it], tops[it], heights[it]) }
        return Toolpath(
            size, cut(x), cut(y), cut(z), if (spare) ends.copyOf(size) else ends, if (spare) kinds.copyOf(size) else kinds, if (spare) parts.copyOf(size) else parts,
            // A layer without a single line is not one.
            list.filterIndexed { i, l -> (l.first until (if (i < list.lastIndex) list[i + 1].first else size)).any { print(it) } },
            names, box(), color, tolerance, full,
        )
    }

    private fun print(i: Int) = i > 0 && kinds[i].toInt().let { it != Toolpath.TRAVEL && it != Toolpath.JUMP }

    private fun box(): Box? {
        var left = Float.MAX_VALUE; var front = Float.MAX_VALUE; var right = -Float.MAX_VALUE; var back = -Float.MAX_VALUE; var top = 0f
        for (i in max(1, real) until size) if (print(i)) {
            val half = (kinds[i].toInt() and 255) / 200f
            left = min(left, min(x[i - 1], x[i]) - half); right = max(right, max(x[i - 1], x[i]) + half)
            front = min(front, min(y[i - 1], y[i]) - half); back = max(back, max(y[i - 1], y[i]) + half)
            top = max(top, max(z[i - 1], z[i]))
        }
        return if (left > right) null else Box(left, front, right, back, top)
    }

    companion object {
        /** Coarser than this, small parts would lose their shape. */
        const val LARGEST = 0.6
        const val MOST_LAYERS = 20_000
    }
}
