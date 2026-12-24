package app.moonrake.core.gcode

import java.io.IOException
import java.io.InputStream
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.hypot
import kotlin.math.sin
import kotlin.math.sqrt

/** A file that cannot be shown. The message says why, in words for the screen. */
class UnreadableFile(message: String) : IOException(message)

/**
 * Reads the way of the nozzle from a G-code file, the way Klipper itself would understand it: `G01` or `G1.0` are not moves
 * there, a comment ends the command, and extrusion is absolute only while coordinates are too. The file goes past in small
 * pieces and is never in memory as a whole.
 *
 * One reader reads one file.
 */
class GcodeReader(
    /** The most corners to keep. See [PathBuilder]. */
    most: Int,
    /** Thickness of the filament. Tells how wide a line is when the slicer did not write it down. */
    private val filament: Double = 1.75,
    /** Into pieces of which length Klipper cuts an arc. */
    private val arcStep: Double = 1.0,
    expected: Long = 0,
) {
    private val path = PathBuilder(most, TOLERANCE, (expected / 60).coerceAtMost(most.toLong()).toInt())

    // Klipper's own state while it runs a file, see its gcode_move.py.
    private val last = DoubleArray(4)
    private val base = DoubleArray(4)
    private var absolute = true
    private var absoluteE = true
    private var plane = 17
    private val saved = HashMap<String, Saved>()

    private class Saved(val absolute: Boolean, val absoluteE: Boolean, val base: DoubleArray, val last: DoubleArray)

    /** Whether the file has told where the nozzle is. */
    private var known = false

    private val names = LinkedHashMap<String, Int>()
    private var part = 0

    // What the slicer says about the lines that follow
    private var marked = false
    private var fresh = false
    private var tagHeight = 0.0
    private var tagWidth = 0.0
    private var filamentColor: Int? = null
    private var extruderColor: Int? = null
    private var oldWidth = 0

    // The parameters of one command, and the number read last
    private val values = DoubleArray(26)
    private var seen = 0
    private var at = 0
    private var number = 0.0

    /** [onRead] gets the number of bytes read so far. It may throw to stop. */
    fun read(input: InputStream, onRead: (Long) -> Unit = {}): Toolpath {
        val b = ByteArray(BUFFER)
        var filled = 0
        var from = 0
        var scan = 0
        var offset = 0L // of the first byte in the buffer
        var skipping = false
        while (true) {
            val n = input.read(b, filled, b.size - filled)
            if (n < 0) break
            if (offset == 0L && filled < 4 && filled + n >= 4 && BINARY.indices.all { b[it] == BINARY[it] }) {
                throw UnreadableFile("This is a binary G-code file. Only plain G-code can be shown.")
            }
            filled += n
            if (offset + filled > Int.MAX_VALUE) throw UnreadableFile("This file is too large to show.")
            while (scan < filled) {
                if (b[scan++] != NEWLINE) continue
                if (skipping) skipping = false else line(b, from, scan - 1, (offset + scan).toInt())
                from = scan
            }
            // Whatever is left is the beginning of a line. No command is longer than the buffer.
            if (from == 0 && filled == b.size) { skipping = true; from = filled }
            if (from > 0) {
                b.copyInto(b, 0, from, filled)
                offset += from; filled -= from; scan = filled; from = 0
            }
            onRead(offset + filled)
        }
        if (!skipping && filled > 0) line(b, 0, filled, (offset + filled).toInt())
        return path.build(names.keys.toList(), filamentColor ?: extruderColor)
    }

    /** One line, from [from] up to [to]. The next one starts at [end] in the file. */
    private fun line(b: ByteArray, from: Int, to: Int, end: Int) {
        var i = blank(b, from, to)
        if (i == to) return
        if (b[i] == SEMICOLON) { comment(b, blank(b, i + 1, to), to); return }
        var c = lower(b[i])
        if (c == 'n'.code && i + 1 < to && digit(b[i + 1])) {
            // A line number
            i++
            while (i < to && digit(b[i])) i++
            i = blank(b, i, to)
            if (i == to) return
            c = lower(b[i])
        }
        if ((c == 'g'.code || c == 'm'.code) && i + 1 < to && digit(b[i + 1])) {
            var code = 0
            val zero = b[i + 1] == ZERO
            i++
            val start = i
            while (i < to && digit(b[i])) { code = code * 10 + (b[i] - ZERO); if (++i - start > 4) return }
            // "G01" is not "G1" for Klipper, and G92.1 is something else than G92.
            if (zero && i - start > 1 || i < to && b[i] == POINT) return
            if (c == 'g'.code) g(code, b, i, to, end) else if (code == 82) absoluteE = true else if (code == 83) absoluteE = false
            return
        }
        word(b, i, to)
    }

    private fun g(code: Int, b: ByteArray, from: Int, to: Int, end: Int) {
        when (code) {
            0, 1 -> { params(b, from, to); move(end) }
            2, 3 -> { params(b, from, to); arc(code == 2, end) }
            17, 18, 19 -> plane = code
            28 -> {
                // Where the printer is afterwards depends on its endstops.
                params(b, from, to)
                val all = !has('x') && !has('y') && !has('z')
                for (a in 0..2) if (all || has(AXES[a])) base[a] = 0.0
                known = false
            }
            90 -> absolute = true
            91 -> absolute = false
            92 -> {
                params(b, from, to)
                var any = false
                for (a in 0..3) if (has(AXES[a])) { base[a] = last[a] - value(AXES[a]); any = true }
                if (!any) last.copyInto(base)
            }
        }
    }

    private fun target(a: Int): Double = if (!has(AXES[a])) last[a] else if (absolute) value(AXES[a]) + base[a] else last[a] + value(AXES[a])

    /** How much filament the command asks for, and the new position of it. */
    private fun feed(): Double {
        if (!has('e')) return 0.0
        val to = if (absolute && absoluteE) value('e') + base[3] else last[3] + value('e')
        val e = to - last[3]
        last[3] = to
        return e
    }

    private fun move(end: Int) {
        val x = target(0)
        val y = target(1)
        val z = target(2)
        go(x, y, z, feed(), end)
    }

    /** As in Klipper's gcode_arcs.py, piece by piece, so that the pieces are the ones that the printer drives. */
    private fun arc(clockwise: Boolean, end: Int) {
        if (!absolute || has('r')) return
        val a = if (plane == 19) 1 else 0
        val b = if (plane == 17) 1 else 2
        val along = 3 - a - b
        val i = value(if (plane == 19) 'j' else 'i')
        val j = value(if (plane == 17) 'j' else 'k')
        if (i == 0.0 && j == 0.0) return
        val start = last.copyOf()
        val goal = doubleArrayOf(target(0), target(1), target(2))
        val feed = feed()
        val ca = start[a] + i
        val cb = start[b] + j
        val ta = goal[a] - ca
        val tb = goal[b] - cb
        var turn = atan2(-i * tb + j * ta, -i * ta - j * tb)
        if (turn < 0) turn += 2 * PI
        if (clockwise) turn -= 2 * PI
        if (turn == 0.0 && start[a] == goal[a] && start[b] == goal[b]) turn = 2 * PI
        val rise = goal[along] - start[along]
        val length = hypot(hypot(i, j) * turn, rise)
        if (!length.isFinite()) return
        val pieces = floor(length / arcStep).coerceIn(1.0, 100_000.0).toInt()
        val p = DoubleArray(3)
        for (n in 1..pieces) {
            if (n == pieces) goal.copyInto(p) else {
                val c = cos(turn * n / pieces)
                val s = sin(turn * n / pieces)
                p[a] = ca - i * c + j * s
                p[b] = cb - i * s - j * c
                p[along] = start[along] + rise * n / pieces
            }
            go(p[0], p[1], p[2], feed / pieces, end)
        }
    }

    private fun go(x: Double, y: Double, z: Double, e: Double, end: Int) {
        val dx = x - last[0]
        val dy = y - last[1]
        val far = sqrt(dx * dx + dy * dy)
        val from = last[2]
        last[0] = x; last[1] = y; last[2] = z
        if (!(abs(x) < FAR && abs(y) < FAR && abs(z) < FAR)) { known = false; return }
        if (known && far < 1e-6) {
            if (z != from) path.lift(z, end)
        } else if (!known) {
            if (!has('x') && !has('y')) return
            known = true
            path.add(x, y, z, end, Toolpath.JUMP, part)
        } else if (e > 1e-9) {
            layer(from, z)
            path.add(x, y, z, end, width(e, far), part)
        } else {
            path.add(x, y, z, end, Toolpath.TRAVEL, part)
        }
    }

    /** Called before a line is printed from height [from] to [z]: does it start a new layer? */
    private fun layer(from: Double, z: Double) {
        if (marked) {
            if (!fresh) return
            // What was printed before the first mark only cleaned the nozzle.
            if (cleaned) path.beginReal(z, height(z, 0.0)) else path.open(z, height(z, path.layerZ.toDouble()), atMark = true)
            cleaned = false
            fresh = false
        } else {
            val step = z - path.layerZ
            // In a spiral the height changes all the time. There a layer is over when the nozzle is one layer higher.
            val new = path.layers == 0 || if (abs(z - from) > 1e-6) step >= path.layerHeight - 1e-3 || step < -0.01 else abs(step) > 0.01
            if (path.layers == 1 && step < -0.01) {
                // A line above the first layer, to clean the nozzle.
                path.mark()
                path.beginReal(z, height(z, 0.0))
            } else if (new) {
                path.open(z, height(z, path.layerZ.toDouble()), atMark = false)
            }
            cleaned = true
        }
    }

    /** Something was printed before the first mark. */
    private var cleaned = false

    private fun height(z: Double, below: Double): Double {
        if (tagHeight > 0) return tagHeight
        val step = z - below
        return when {
            step in 0.02..1.5 -> step
            z in 0.02..1.5 -> z
            path.layerHeight > 0 -> path.layerHeight.toDouble()
            else -> 0.2
        }
    }

    private fun width(e: Double, far: Double): Int {
        val mm = if (tagWidth > 0) tagWidth else {
            // Too short to tell: rounding in the file would show.
            if (far < 0.5 && oldWidth > 0) return oldWidth
            val h = path.layerHeight.toDouble()
            // Slicers think of a line as a rectangle with round sides.
            e * filament * filament * PI / 4 / far / h + h * (1 - PI / 4)
        }
        oldWidth = (mm * 100 + 0.5).coerceIn(5.0, 254.0).toInt()
        return oldWidth
    }

    // Comments

    private fun comment(b: ByteArray, i: Int, to: Int) {
        if (i >= to) return
        when (b[i].toInt().toChar()) {
            // PrusaSlicer, SuperSlicer, OrcaSlicer: LAYER_CHANGE. Cura, ideaMaker: LAYER:12. Simplify3D: "layer 12, Z = 2.4".
            'L' -> if (starts(b, i, to, LAYER_CHANGE) || starts(b, i, to, LAYER) && count(b, i + LAYER.size, to)) mark()
                else if (starts(b, i, to, LAYER_HEIGHT)) tagHeight = millimetres(b, i + LAYER_HEIGHT.size, to)
                else if (starts(b, i, to, LINE_WIDTH)) tagWidth = millimetres(b, i + LINE_WIDTH.size, to)
            'l' -> if (starts(b, i, to, SIMPLIFY) && count(b, i + SIMPLIFY.size, to) && at < to && b[at] == COMMA) mark()
            // Bambu Studio, KISSlicer
            'C' -> if (starts(b, i, to, CHANGE_LAYER)) mark()
            'B' -> if (starts(b, i, to, BEGIN_LAYER)) mark()
            'H' -> if (starts(b, i, to, HEIGHT)) tagHeight = millimetres(b, i + HEIGHT.size, to)
            'W' -> if (starts(b, i, to, WIDTH)) tagWidth = millimetres(b, i + WIDTH.size, to)
            'f' -> if (starts(b, i, to, FILAMENT_COLOUR)) filamentColor = filamentColor ?: color(b, i, to)
            'e' -> if (starts(b, i, to, EXTRUDER_COLOUR)) extruderColor = extruderColor ?: color(b, i, to)
        }
    }

    private fun mark() {
        marked = true
        fresh = true
        path.mark()
    }

    private fun starts(b: ByteArray, i: Int, to: Int, tag: ByteArray): Boolean {
        if (to - i < tag.size) return false
        for (k in tag.indices) if (b[i + k] != tag[k]) return false
        return true
    }

    /** A whole number, maybe with a minus: Cura counts the layers of a raft from below zero. */
    private fun count(b: ByteArray, from: Int, to: Int): Boolean {
        var i = from
        if (i < to && b[i] == MINUS) i++
        val start = i
        while (i < to && digit(b[i])) i++
        at = i
        return i > start
    }

    private fun millimetres(b: ByteArray, from: Int, to: Int): Double = if (number(b, from, to) && number in 0.01..5.0) number else 0.0

    /** The first "#RRGGBB" in the line. There is one for each extruder. */
    private fun color(b: ByteArray, from: Int, to: Int): Int? {
        for (i in from until to - 6) {
            if (b[i] != HASH) continue
            var rgb = 0
            for (k in 1..6) {
                val d = Character.digit(b[i + k].toInt(), 16)
                if (d < 0) { rgb = -1; break }
                rgb = rgb * 16 + d
            }
            if (rgb >= 0) return rgb
        }
        return null
    }

    // Commands with a name

    private fun word(b: ByteArray, from: Int, to: Int) {
        var i = from
        while (i < to && b[i] > SPACE && b[i] != SEMICOLON) i++
        when (i - from) {
            COMMANDS[0].length -> if (same(b, from, i, COMMANDS[0])) name(b, i, to)?.let { part = names[it] ?: enter(it) }
            COMMANDS[1].length -> if (same(b, from, i, COMMANDS[1])) part = 0
            COMMANDS[2].length -> if (same(b, from, i, COMMANDS[2]) && saved.size < 100) {
                saved[name(b, i, to).orEmpty()] = Saved(absolute, absoluteE, base.copyOf(), last.copyOf())
            }
            COMMANDS[3].length -> if (same(b, from, i, COMMANDS[3])) saved[name(b, i, to).orEmpty()]?.let { s ->
                absolute = s.absolute; absoluteE = s.absoluteE
                s.base.copyInto(base)
                base[3] += last[3] - s.last[3]
            }
        }
    }

    /** More objects than a byte can count belong to none. */
    private fun enter(name: String): Int {
        if (names.size >= 255) return 0
        names[name] = names.size + 1
        return names.size
    }

    private fun same(b: ByteArray, from: Int, to: Int, word: String): Boolean {
        for (k in 0 until to - from) if (lower(b[from + k]) != word[k].code) return false
        return true
    }

    /** The value of NAME=, in capitals as Klipper reports it. It may stand in quotes. */
    private fun name(b: ByteArray, from: Int, to: Int): String? {
        var i = from
        while (i + 5 < to) {
            if (b[i] <= SPACE && b[i] >= 0 && same(b, i + 1, i + 6, "name=")) {
                var start = i + 6
                if (start >= to) return null
                val quote = b[start].takeIf { it == '"'.code.toByte() || it == '\''.code.toByte() }
                if (quote != null) start++
                var stop = start
                while (stop < to && (if (quote != null) b[stop] != quote else b[stop].let { it > SPACE || it < 0 } && b[stop] != SEMICOLON)) stop++
                return String(b, start, stop - start, Charsets.UTF_8).uppercase()
            }
            i++
        }
        return null
    }

    // Numbers. Written out because there may be a million lines, and because the decimal mark is a point whatever the phone's language is.

    private fun has(axis: Char): Boolean = seen and (1 shl (axis - 'a')) != 0

    private fun value(axis: Char): Double = if (has(axis)) values[axis - 'a'] else 0.0

    private fun params(b: ByteArray, from: Int, to: Int) {
        seen = 0
        var i = from
        while (i < to) {
            if (b[i] == SEMICOLON) return
            if (!letter(b[i++])) continue
            val c = lower(b[i - 1]) - 'a'.code
            // Several letters in a row are the name of something else.
            val single = i == to || !letter(b[i])
            while (i < to && letter(b[i])) i++
            if (number(b, i, to) && single && c in 0..25) { values[c] = number; seen = seen or (1 shl c) }
            i = at
        }
    }

    private fun letter(b: Byte): Boolean = lower(b) in 'a'.code..'z'.code || b == UNDERSCORE

    /** Reads a number into [number] and leaves [at] behind it. */
    private fun number(b: ByteArray, from: Int, to: Int): Boolean {
        var i = blank(b, from, to)
        var minus = false
        if (i < to && (b[i] == MINUS || b[i] == PLUS)) minus = b[i++] == MINUS
        var whole = 0L
        var digits = 0
        var places = 0
        var any = false
        while (i < to && digit(b[i])) { any = true; if (digits < 17) { whole = whole * 10 + (b[i] - ZERO); if (whole != 0L) digits++ } else places--; i++ }
        if (i < to && b[i] == POINT) {
            i++
            while (i < to && digit(b[i])) { any = true; if (digits < 17) { whole = whole * 10 + (b[i] - ZERO); places++; if (whole != 0L) digits++ }; i++ }
        }
        at = i
        if (!any) return false
        val v = if (places > 0) whole / TENS[places.coerceAtMost(18)] else if (places < 0) whole * TENS[(-places).coerceAtMost(18)] else whole.toDouble()
        number = if (minus) -v else v
        return true
    }

    private fun blank(b: ByteArray, from: Int, to: Int): Int {
        var i = from
        while (i < to && b[i] <= SPACE) i++
        return i
    }

    private fun digit(b: Byte): Boolean = b in ZERO..NINE

    private fun lower(b: Byte): Int = if (b in A..Z) b + 32 else b.toInt()

    private companion object {
        const val BUFFER = 64 * 1024

        /** Nobody can see less than this, not even zoomed in, and it halves the number of corners. */
        const val TOLERANCE = 0.02

        /** No printer is larger than this. */
        const val FAR = 100_000.0

        const val NEWLINE = '\n'.code.toByte()
        const val SPACE = ' '.code.toByte()
        const val SEMICOLON = ';'.code.toByte()
        const val COMMA = ','.code.toByte()
        const val POINT = '.'.code.toByte()
        const val HASH = '#'.code.toByte()
        const val UNDERSCORE = '_'.code.toByte()
        const val MINUS = '-'.code.toByte()
        const val PLUS = '+'.code.toByte()
        const val ZERO = '0'.code.toByte()
        const val NINE = '9'.code.toByte()
        const val A = 'A'.code.toByte()
        const val Z = 'Z'.code.toByte()

        val AXES = charArrayOf('x', 'y', 'z', 'e')
        val TENS = DoubleArray(19).also { t -> t[0] = 1.0; for (i in 1..18) t[i] = t[i - 1] * 10 }
        val COMMANDS = arrayOf("exclude_object_start", "exclude_object_end", "save_gcode_state", "restore_gcode_state")

        private fun tag(s: String) = s.toByteArray(Charsets.US_ASCII)
        val BINARY = tag("GCDE")
        val LAYER_CHANGE = tag("LAYER_CHANGE")
        val LAYER = tag("LAYER:")
        val LAYER_HEIGHT = tag("LAYER_HEIGHT:")
        val LINE_WIDTH = tag("LINE_WIDTH:")
        val SIMPLIFY = tag("layer ")
        val CHANGE_LAYER = tag("CHANGE_LAYER")
        val BEGIN_LAYER = tag("BEGIN_LAYER_OBJECT")
        val HEIGHT = tag("HEIGHT:")
        val WIDTH = tag("WIDTH:")
        val FILAMENT_COLOUR = tag("filament_colour = ")
        val EXTRUDER_COLOUR = tag("extruder_colour = ")
    }
}
