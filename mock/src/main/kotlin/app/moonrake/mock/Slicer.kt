package app.moonrake.mock

import java.io.ByteArrayOutputStream
import java.math.BigDecimal
import java.math.RoundingMode
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin
import kotlin.math.sqrt
import kotlin.math.tan

/** One move of a [MadeFile]: where it ends, and where the line that asked for it ends in the file. */
class MadeStep(val x: Double, val y: Double, val z: Double, val e: Double, val seconds: Double, val end: Int, val layer: Int, val part: String?)

/** G-code that was made up here, together with what a printer does with it. */
class MadeFile(val bytes: ByteArray, val steps: List<MadeStep>, val layers: Int, val height: Double, val objects: List<Triple<String, Pair<Double, Double>, List<Pair<Double, Double>>>>) {
    private val times = DoubleArray(steps.size + 1).also { t -> steps.forEachIndexed { i, s -> t[i + 1] = t[i] + s.seconds } }
    val seconds: Double get() = times.last()

    /** The step that is being done after so many seconds. */
    fun at(seconds: Double): Int {
        val i = times.binarySearch(seconds)
        return (if (i >= 0) i else -i - 2).coerceIn(0, steps.size - 1)
    }

    fun startOf(step: Int): Double = times[step]

    /** Where the nozzle is after so many seconds. */
    fun nozzle(seconds: Double): Triple<Double, Double, Double> {
        val i = at(seconds)
        val b = steps[i]
        val a = if (i > 0) steps[i - 1] else b
        val f = if (b.seconds <= 0) 1.0 else ((seconds - times[i]) / b.seconds).coerceIn(0.0, 1.0)
        return Triple(a.x + (b.x - a.x) * f, a.y + (b.y - a.y) * f, a.z + (b.z - a.z) * f)
    }

    /** How far Klipper has read by then: it plans ahead. */
    fun read(seconds: Double, ahead: Double = 1.8): Int = steps[at(min(seconds + ahead, this.seconds))].end
}

/** Which program the file should look like. */
enum class Flavor { Prusa, Bambu, Cura, Simplify, Plain }

/** A part to slice: its outline at a given height, and holes in it. All of them bulge outwards everywhere. */
class Part(val name: String, val x: Double, val y: Double, val height: Double, val shape: (Double) -> List<List<Pair<Double, Double>>>)

/**
 * A small slicer. It writes files in the manner of the real ones, with outlines, solid and sparse infill, travel moves,
 * retraction and the comments of each program, so that there is something real to read, to draw and to pretend to print.
 */
class Slicer(
    private val flavor: Flavor = Flavor.Prusa,
    private val layer: Double = 0.2,
    private val arcs: Boolean = false,
    private val absoluteE: Boolean = flavor == Flavor.Cura || flavor == Flavor.Plain,
    private val color: String? = "#D9774B",
    private val labels: Boolean = flavor != Flavor.Plain,
    private val sparse: Double = 0.18,
    private val width: Double = 0.45,
) {
    private val out = ByteArrayOutputStream()
    private val steps = ArrayList<MadeStep>()
    private var x = 0.0
    private var y = 0.0
    private var z = 0.0
    private var e = 0.0
    private var fed = 0.0
    private var number = 0
    private var part: String? = null
    private var retracted = false

    private fun line(text: String) { out.write(text.toByteArray()); out.write('\n'.code) }

    /** PrusaSlicer leaves out the zero before the point, others do not. */
    private fun n(v: Double, places: Int): String {
        val t = BigDecimal(v).setScale(places, RoundingMode.HALF_UP).stripTrailingZeros().toPlainString()
        if (flavor != Flavor.Prusa) return t
        return if (t.startsWith("0.")) t.drop(1) else if (t.startsWith("-0.")) "-" + t.drop(2) else t
    }

    private fun mm(v: Double) = n(v, 3).toDouble()

    private fun go(command: String, nx: Double, ny: Double, nz: Double, extrude: Double, speed: Double) {
        line(command)
        step(nx, ny, nz, extrude, speed)
    }

    private fun step(nx: Double, ny: Double, nz: Double, extrude: Double, speed: Double) {
        val far = sqrt((nx - x) * (nx - x) + (ny - y) * (ny - y) + (nz - z) * (nz - z))
        x = nx; y = ny; z = nz; fed += extrude
        steps += MadeStep(x, y, z, extrude, if (far > 0) far / speed else abs(extrude) / 35, out.size(), number, part)
    }

    private fun lift(to: Double) = go(if (flavor == Flavor.Cura) "G0 F600 X${n(x, 3)} Y${n(y, 3)} Z${n(to, 3)}" else "G1 Z${n(to, 3)} F9000", x, y, mm(to), 0.0, 15.0)

    private fun feed(by: Double) {
        e += by
        go("G1 E${n(if (absoluteE) e else by, 5)} F2100", x, y, z, by, 1.0)
    }

    private fun travel(tx: Double, ty: Double) {
        if (hypot(tx - x, ty - y) < 0.01) return
        val far = hypot(tx - x, ty - y) > 4
        if (far && !retracted) { feed(-0.8); retracted = true; lift(z + 0.2) }
        go(if (flavor == Flavor.Cura) "G0 F9000 X${n(tx, 3)} Y${n(ty, 3)}" else "G1 X${n(tx, 3)} Y${n(ty, 3)} F9000", mm(tx), mm(ty), z, 0.0, 150.0)
        if (retracted) { lift(z - 0.2); feed(0.8); retracted = false }
    }

    private fun volume(far: Double) = far * (layer * (width - layer * (1 - PI / 4))) / (PI * 1.75 * 1.75 / 4)

    private fun print(tx: Double, ty: Double, speed: Double = 50.0) {
        val nx = mm(tx); val ny = mm(ty)
        val far = hypot(nx - x, ny - y)
        if (far < 1e-6) return
        val by = n(volume(far), 5).toDouble()
        e += by
        go("G1 X${n(tx, 3)} Y${n(ty, 3)} E${n(if (absoluteE) e else by, 5)}", nx, ny, z, by, speed)
    }

    /** Around the middle of a circle, counterclockwise, up to a point on it. */
    private fun arc(cx: Double, cy: Double, tx: Double, ty: Double) {
        val r = hypot(x - cx, y - cy)
        var turn = atan2(ty - cy, tx - cx) - atan2(y - cy, x - cx)
        if (turn <= 1e-9) turn += 2 * PI
        val by = n(volume(r * turn), 5).toDouble()
        e += by
        line("G3 X${n(tx, 3)} Y${n(ty, 3)} I${n(cx - x, 3)} J${n(cy - y, 3)} E${n(if (absoluteE) e else by, 5)}")
        // Klipper drives it in pieces of a millimetre.
        val pieces = max(1, floor(r * turn).toInt())
        val from = atan2(y - cy, x - cx)
        for (i in 1..pieces) {
            val a = from + turn * i / pieces
            step(if (i == pieces) mm(tx) else cx + r * cos(a), if (i == pieces) mm(ty) else cy + r * sin(a), z, by / pieces, 50.0)
        }
    }

    private fun type(prusa: String, cura: String) {
        when (flavor) {
            Flavor.Prusa -> { line(";TYPE:$prusa"); line(";WIDTH:${width}") }
            Flavor.Bambu -> { line("; FEATURE: $prusa"); line("; LINE_WIDTH: $width") }
            Flavor.Cura -> line(";TYPE:$cura")
            Flavor.Simplify -> line("; feature $prusa")
            Flavor.Plain -> {}
        }
    }

    private fun change(index: Int, count: Int, top: Double) {
        when (flavor) {
            Flavor.Prusa -> { line(";LAYER_CHANGE"); line(";Z:${n(top, 3).let { if (it.startsWith(".")) "0$it" else it }}"); line(";HEIGHT:$layer"); line(";BEFORE_LAYER_CHANGE"); line("G92 E0"); e = 0.0 }
            Flavor.Bambu -> { line("; CHANGE_LAYER"); line("; Z_HEIGHT: ${n(top, 3)}"); line("; LAYER_HEIGHT: $layer") }
            Flavor.Cura -> { if (index == 0) line(";LAYER_COUNT:$count"); line(";LAYER:$index") }
            Flavor.Simplify -> line("; layer ${index + 1}, Z = ${n(top, 3)}")
            Flavor.Plain -> {}
        }
    }

    private fun label(p: Part?) {
        if (labels && part != null) line("EXCLUDE_OBJECT_END NAME=$part")
        part = p?.name
        if (labels && p != null) line("EXCLUDE_OBJECT_START NAME=${p.name}")
        if (!labels) part = null
    }

    /** Slices [parts] into one file. With [size], comments fill it up to that many bytes, as thumbnails and settings do in real files. */
    fun slice(parts: List<Part>, size: Int = 0): MadeFile {
        val top = parts.maxOf { it.height }
        val count = Math.round(top / layer).toInt()
        val objects = parts.map { p ->
            val o = p.shape(0.0).first()
            Triple(p.name, p.x to p.y, listOf(o.minOf { it.first } to o.minOf { it.second }, o.maxOf { it.first } to o.minOf { it.second }, o.maxOf { it.first } to o.maxOf { it.second }, o.minOf { it.first } to o.maxOf { it.second }))
        }
        head(objects)
        for (i in 0 until count) {
            number = i
            val height = (i + 1) * layer
            change(i, count, height)
            lift(height)
            if (i == 0) skirt(parts)
            // The next layer begins where this one ended.
            for (p in if (i % 2 == 0) parts else parts.reversed()) {
                if (height > p.height + 1e-6) continue
                label(p)
                val solid = i < 4 || height > p.height - 4.5 * layer || p.shape(height + 4 * layer).let { it.size != p.shape(height).size || it.first().first() != p.shape(height).first().first() }
                region(p, p.shape(height), i, solid)
            }
            label(null)
        }
        tail(size)
        return MadeFile(out.toByteArray(), steps, count, count * layer, if (labels) objects else emptyList())
    }

    private fun head(objects: List<Triple<String, Pair<Double, Double>, List<Pair<Double, Double>>>>) {
        when (flavor) {
            Flavor.Prusa -> line("; generated by PrusaSlicer 2.9.7 on 2026-12-24 at 08:00:00 UTC\n;\n; external perimeters extrusion width = 0.45mm\n; first layer extrusion width = 0.50mm\n;\n;TYPE:Custom")
            Flavor.Bambu -> line("; HEADER_BLOCK_START\n; generated by OrcaSlicer 2.3.1\n; total layer number: 1\n; HEADER_BLOCK_END")
            Flavor.Cura -> line(";FLAVOR:Marlin\n;TIME:5520\n;Filament used: 4.2m\n;Layer height: $layer\n;Generated with Cura_SteamEngine 5.12.0")
            Flavor.Simplify -> line("; G-Code generated by Simplify3D(R) Version 5.1.2")
            Flavor.Plain -> {}
        }
        if (labels) objects.forEach { (n, c, o) -> line("EXCLUDE_OBJECT_DEFINE NAME=$n CENTER=${n(c.first, 3)},${n(c.second, 3)} POLYGON=[${o.joinToString(",") { "[${it.first},${it.second}]" }}]") }
        line(if (flavor == Flavor.Plain) "G28" else "PRINT_START BED=60 EXTRUDER=215 ; heats, homes, cleans")
        line("G21 ; millimeters")
        line("G90")
        line(if (absoluteE) "M82" else "M83 ; use relative distances for extrusion")
        line("G92 E0")
        line("M106 S255")
    }

    private fun tail(size: Int) {
        line("G1 E-3 F2100")
        line("G91\nG1 Z10 F900 ; lift\nG90")
        line("PRINT_END")
        if (flavor == Flavor.Prusa || flavor == Flavor.Bambu) {
            line("; filament used [mm] = ${n(fed, 2)}\n; estimated printing time (normal mode) = 1h 32m 0s")
            if (color != null) line("; extruder_colour = \"\"\n; filament_colour = $color")
            line("; filament_diameter = 1.75\n; layer_height = $layer")
        }
        while (size - out.size() > 1) line(";" + " ".repeat(min(size - out.size() - 2, 78)))
        if (size > out.size()) out.write('\n'.code)
    }

    private fun skirt(parts: List<Part>) {
        val all = parts.flatMap { it.shape(0.0).first() }
        val gap = 5.0
        val r = 3.0
        val left = all.minOf { it.first } - gap; val right = all.maxOf { it.first } + gap
        val front = all.minOf { it.second } - gap; val back = all.maxOf { it.second } + gap
        type("Skirt/Brim", "SKIRT")
        loop(rounded((left + right) / 2, (front + back) / 2, right - left, back - front, r), 20.0)
    }

    private fun loop(points: List<Pair<Double, Double>>, speed: Double = 50.0) {
        travel(points[0].first, points[0].second)
        for (p in points.drop(1)) print(p.first, p.second, speed)
        // Slicers stop a little early, so that the seam does not bulge.
        val (sx, sy) = points[0]
        val left = hypot(sx - x, sy - y)
        if (left > 0.05) print(sx - (sx - x) / left * 0.04, sy - (sy - y) / left * 0.04, speed)
    }

    private fun region(p: Part, outlines: List<List<Pair<Double, Double>>>, index: Int, solid: Boolean) {
        for (k in 1 downTo 0) {
            type(if (k == 0) "External perimeter" else "Perimeter", if (k == 0) "WALL-OUTER" else "WALL-INNER")
            outlines.forEachIndexed { i, o ->
                val by = (k + 0.5) * width
                if (arcs && i > 0) {
                    // Holes are round.
                    val cx = o.sumOf { it.first } / o.size; val cy = o.sumOf { it.second } / o.size
                    val r = hypot(o[0].first - cx, o[0].second - cy) + by
                    travel(cx + r, cy)
                    arc(cx, cy, cx - r, cy)
                    arc(cx, cy, cx + r * cos(-0.02), cy + r * sin(-0.02))
                } else {
                    loop(inset(o, if (i == 0) by else -by))
                }
            }
        }
        type(if (solid) "Solid infill" else "Internal infill", if (solid) "SKIN" else "FILL")
        val edges = outlines.mapIndexed { i, o -> inset(o, (if (i == 0) 1 else -1) * (2.25 * width)) }
        if (solid) fill(edges, width, if (index % 2 == 0) 45.0 else -45.0) else fill(edges, width / sparse, if (index % 2 == 0) 45.0 else -45.0)
    }

    /** Lines back and forth, [gap] apart, between the outlines. */
    private fun fill(edges: List<List<Pair<Double, Double>>>, gap: Double, degrees: Double) {
        val c = cos(degrees * PI / 180); val s = sin(degrees * PI / 180)
        val turned = edges.map { o -> o.map { (px, py) -> px * c + py * s to -px * s + py * c } }
        val low = turned[0].minOf { it.second }; val high = turned[0].maxOf { it.second }
        val open = ArrayList<Pair<Pair<Double, Double>, Pair<Double, Double>>>()
        var row = ceil(low / gap) * gap + gap * 0.013
        while (row < high) {
            val cuts = ArrayList<Double>()
            for (o in turned) for (i in o.indices) {
                val (ax, ay) = o[i]; val (bx, by) = o[(i + 1) % o.size]
                if ((ay > row) != (by > row)) cuts += ax + (row - ay) / (by - ay) * (bx - ax)
            }
            cuts.sort()
            for (i in 0 until cuts.size - 1 step 2) if (cuts[i + 1] - cuts[i] > 0.3) open += (cuts[i] to row) to (cuts[i + 1] to row)
            row += gap
        }
        fun back(p: Pair<Double, Double>) = p.first * c - p.second * s to p.first * s + p.second * c
        // Always on to the closest line that is left.
        while (open.isNotEmpty()) {
            val here = x * c + y * s to -x * s + y * c
            fun far(p: Pair<Double, Double>) = hypot(p.first - here.first, p.second - here.second)
            val next = open.minBy { min(far(it.first), far(it.second)) }
            open -= next
            val (a, b) = if (far(next.first) <= far(next.second)) next else next.second to next.first
            val from = back(a); val to = back(b)
            if (far(a) < gap * 1.8) print(from.first, from.second, 80.0) else travel(from.first, from.second)
            print(to.first, to.second, 80.0)
        }
    }

    companion object {
        fun circle(cx: Double, cy: Double, r: Double, pieces: Int = max(24, floor(r * 9).toInt())): List<Pair<Double, Double>> =
            (0 until pieces).map { cx + r * cos(2 * PI * it / pieces) to cy + r * sin(2 * PI * it / pieces) }

        fun rounded(cx: Double, cy: Double, w: Double, d: Double, r: Double): List<Pair<Double, Double>> {
            val per = max(3, (r * 4).toInt())
            return listOf(1 to 1, -1 to 1, -1 to -1, 1 to -1).flatMapIndexed { q, (sx, sy) ->
                (0..per).map { i -> val a = PI / 2 * (q + i.toDouble() / per); cx + sx * (w / 2 - r) + r * cos(a) to cy + sy * (d / 2 - r) + r * sin(a) }
            }
        }

        /** Moves every edge of a bulging outline inwards, or outwards if [by] is negative. */
        fun inset(o: List<Pair<Double, Double>>, by: Double): List<Pair<Double, Double>> = o.indices.map { i ->
            val (px, py) = o[(i + o.size - 1) % o.size]; val (cx, cy) = o[i]; val (nx, ny) = o[(i + 1) % o.size]
            val a = atan2(cy - py, cx - px); val b = atan2(ny - cy, nx - cx)
            var half = (b - a) / 2
            while (half > PI / 2) half -= PI
            while (half < -PI / 2) half += PI
            val m = a + half + PI / 2
            val far = by / cos(half)
            cx + far * cos(m) to cy + far * sin(m)
        }

        /** Three pegs on feet and a clip, as [MockData.objects] has them. */
        fun bracket(height: Double = 20.0): List<Part> = listOf(82.0, 117.5, 153.0).mapIndexed { i, cx ->
            Part("PEG_${i + 1}", cx, 117.5, height) { z ->
                if (z <= 4.0) listOf(rounded(cx, 117.5, 28.0, 28.0, 4.0), circle(cx, 117.5, 3.2)) else listOf(circle(cx, 117.5, if (z > height - 3) 11.0 else 8.0), circle(cx, 117.5, 3.2))
            }
        } + Part("CLIP_4", 117.5, 160.0, height * 0.6) { z ->
            val t = min(1.0, z / 12) * tan(PI / 14) * 5
            listOf(listOf(95.0 + t to 150.0, 140.0 - t to 150.0, 128.0 - t to 170.0, 107.0 + t to 170.0), circle(117.5, 159.0, 5.0))
        }
    }
}
