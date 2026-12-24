package app.moonrake.core.gcode

import app.moonrake.mock.Flavor
import app.moonrake.mock.MadeFile
import app.moonrake.mock.Slicer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.InputStream
import java.util.Locale
import kotlin.math.abs
import kotlin.math.hypot

internal fun read(text: String, most: Int = 100_000, arcStep: Double = 1.0): Toolpath = GcodeReader(most, arcStep = arcStep).read(text.byteInputStream())

internal fun read(file: MadeFile, most: Int = 1_000_000): Toolpath = GcodeReader(most, expected = file.bytes.size.toLong()).read(ByteArrayInputStream(file.bytes))

/** Corners as "x y z", with "-" before a jump and "~" before a travel move. */
internal fun Toolpath.words(): String = (0 until corners).joinToString(", ") { i ->
    (if (jumps(i)) "-" else if (!prints(i)) "~" else "") + listOf(x[i], y[i], z[i]).joinToString(" ") { "%.3f".format(Locale.ROOT, it).trimEnd('0').trimEnd('.') }
}

class GcodeReaderTest {
    private val start = "G90\nM83\nG1 X10 Y10 Z0.2\n"

    // Whole files, as slicers write them

    @Test fun `reads the files of every slicer`() {
        for (flavor in Flavor.entries) for (arcs in listOf(false, true)) {
            val made = Slicer(flavor, arcs = arcs).slice(Slicer.bracket(6.0))
            val path = read(made)
            val what = "$flavor, arcs $arcs"
            assertEquals(what, made.layers, path.layers.size)
            path.layers.forEachIndexed { i, l ->
                assertEquals("$what, layer $i", (i + 1) * 0.2, l.z.toDouble(), 1e-3)
                assertEquals("$what, layer $i", 0.2, l.height.toDouble(), 1e-3)
            }
            assertEquals(what, made.objects.map { it.first }, path.names.sorted().sortedBy { it != "PEG_1" }.let { n -> made.objects.map { it.first }.filter { it in n } })
            assertEquals(what, if (flavor == Flavor.Prusa || flavor == Flavor.Bambu) 0xD9774B else null, path.color)
            assertFalse(what, path.cut)
            follows(what, path, made)
            val widths = (0 until path.corners).filter { path.prints(it) }.map { path.width(it) }
            assertTrue("$what: ${widths.min()}..${widths.max()}", widths.min() >= 44 && widths.max() <= 46)
        }
    }

    /** Every move of the printer lies on the path, at the place that its line in the file stands for. */
    private fun follows(what: String, path: Toolpath, made: MadeFile) {
        var checked = 0
        // Before that the file does not say where the nozzle is.
        val first = made.steps.indexOfFirst { it.x != 0.0 }
        for ((i, s) in made.steps.withIndex()) {
            if (s.seconds == 0.0 || i <= first) continue
            // The corners of its command, or of the longer stretch that it is part of
            val last = path.readUpTo(s.end.toLong())
            var to = path.readUpTo(s.end - 1L) + 1
            if (to > last && hypot(path.x[last] - s.x, path.y[last] - s.y) < 1e-3) to = last
            if (to >= path.corners || to == 0 || path.jumps(to)) continue
            val off = (to..maxOf(to, last)).minOf { distance(path, it, s.x, s.y) }
            assertTrue("$what: move $i ends $off mm off the path at ${s.x}, ${s.y}", off <= path.tolerance + 0.002)
            if (s.e > 0 && hypot(s.x - made.steps[i - 1].x, s.y - made.steps[i - 1].y) > 0.01) {
                val moves = path.lastOfCommand(to)
                assertTrue("$what: move $i prints", path.prints(moves))
                assertEquals("$what: move $i belongs to a layer", s.layer, path.layerOf(moves))
                assertEquals("$what: move $i belongs to an object", s.part.orEmpty(), path.part(moves).let { if (it == 0) "" else path.names[it - 1] })
                checked++
            }
        }
        assertTrue("$what: $checked", checked > 5_000)
    }

    private fun distance(p: Toolpath, i: Int, x: Double, y: Double): Double {
        val dx = p.x[i] - p.x[i - 1]; val dy = p.y[i] - p.y[i - 1]
        val f = if (dx == 0f && dy == 0f) 0.0 else (((x - p.x[i - 1]) * dx + (y - p.y[i - 1]) * dy) / (dx * dx + dy * dy)).coerceIn(0.0, 1.0)
        return hypot(p.x[i - 1] + f * dx - x, p.y[i - 1] + f * dy - y)
    }

    @Test fun `the language of the phone does not matter`() {
        val made = Slicer().slice(Slicer.bracket(1.0))
        val here = read(made)
        val before = Locale.getDefault()
        try {
            for (tag in listOf("de-DE", "ar-EG", "tr-TR", "hi-IN-u-nu-deva")) {
                Locale.setDefault(Locale.forLanguageTag(tag))
                val there = read(made)
                assertEquals(tag, here.corners, there.corners)
                assertTrue(tag, here.x.contentEquals(there.x) && here.y.contentEquals(there.y) && here.z.contentEquals(there.z))
                assertEquals(tag, here.names, there.names)
            }
        } finally { Locale.setDefault(before) }
    }

    @Test fun `the size of the pieces in which a file arrives does not matter`() {
        val made = Slicer(Flavor.Cura).slice(Slicer.bracket(2.0))
        val whole = read(made)
        val drops = GcodeReader(1_000_000).read(object : InputStream() {
            private val inner = ByteArrayInputStream(made.bytes)
            private var n = 0
            override fun read(): Int = inner.read()
            override fun read(b: ByteArray, off: Int, len: Int): Int = inner.read(b, off, minOf(len, 1 + n++ % 37))
        })
        assertEquals(whole.words(), drops.words())
        assertTrue((0 until whole.corners).all { whole.readUpTo(it * 100L) == drops.readUpTo(it * 100L) })
    }

    // Commands, as Klipper understands them

    @Test fun `ways to write a move`() {
        val want = "-10 10 0.2, 20 10 0.2, 20 20.5 0.2"
        for (text in listOf(
            "G1 X20 Y10 E1\nG1 X20 Y20.5 E1", "g1 x20 e1\ng1 y20.5 e1", "G1X20E1\nG1Y20.5E1", "  G1\tX20  E.5 ; wall\r\n\tG0 Y+20.50 E1.0\r\n",
            "N10 G1 X20 E1 *71\nN11 G1 Y20.5 E1 *3", "G1 X 20 E 1\nG1 Y 20.5 E 1", "G1 X5 X20 E1\nG1 Y20.5000000000000000000000001 E1", "G1 E1 F1200 X20\nG1 F600\nG1 E1 Y020.5",
        )) assertEquals(text, want, read(start + text).words())
    }

    @Test fun `what Klipper does not take as a move is none`() {
        for (text in listOf("G01 X20 E1", "G1.0 X20 E1", "G10 X20 E1", "G 1 X20 E1", ";G1 X20 E1", "G1_X20 E1", "GO X20 E1", "M1 X20 E1", "G1 F100", "G1 E5", "G1", "G", "N5", "", "G1 X E1", "G1 ;X20 E1", "G4 P100", "T0", "M117 G1 X20 E1")) {
            assertEquals(text, "-10 10 0.2", read(start + text + "\n").words())
        }
    }

    @Test fun `relative and absolute`() {
        assertEquals("-10 10 0.2, ~11 10 0.2, 11 12 0.2", read(start + "G91\nG1 X1\nG1 Y2 E1\n").words())
        // While moves are relative, so is the filament.
        assertEquals("-10 10 0.2, 11 10 0.2, 11 11 0.2, ~11 11.5 0.2", read("G90\nM82\nG1 X10 Y10 Z0.2\nG92 E100\nG91\nG1 X1 E1\nG90\nG1 Y11 E102\nG1 Y11.5 E102").words())
        assertEquals("-10 10 0.2, ~20 10 0.2, 30 20 0.2", read("M82\nG1 X10 Y10 Z0.2\nG1 E-2\nG1 X20\nG1 E0\nG1 X30 Y20 E1").words())
    }

    @Test fun `setting the position shifts what follows`() {
        assertEquals("-10 10 0.2, 15 10 0.2, 15 12 0.2", read(start + "G92 X0\nG1 X5 E1\nG92 X100 Y100\nG1 Y102 E1").words())
        assertEquals("-10 10 0.2, 11 12 0.2", read(start + "G92\nG1 X1 Y2 Z0 E1").words())
        assertEquals("-10 10 0.2, ~12 10 0.2", read(start + "G92.1 X0\nG1 X12").words())
        // Homing ends that.
        assertEquals("-10 10 0.2, ~15 10 0.2, -7 10 0.2, 8 10 0.2", read(start + "G92 X0\nG1 X5\nG28 X\nG1 X7\nG1 X8 E1").words())
    }

    @Test fun `saving and restoring the state`() {
        assertEquals("-10 10 0.2, ~10 11 0.2, 15 11 0.2", read(start + "SAVE_GCODE_STATE NAME=park\nG91\nG1 Y1\nG92 X70\nRESTORE_GCODE_STATE NAME=park\nG1 X15 E1").words())
        assertEquals("-10 10 0.2, ~10 11 0.2, 25 11 0.2", read(start + "SAVE_GCODE_STATE\nG91\nG1 Y1\nRESTORE_GCODE_STATE NAME=other\nG1 X15 E1").words())
    }

    @Test fun `lifting between two lines leaves no trace in what is printed`() {
        val path = read(start + "G1 X20 E1\nG1 E-.8\nG1 Z.6\nG1 X40\nG1 Z.2\nG1 E.8\nG1 X50 E1")
        assertEquals("-10 10 0.2, 20 10 0.2, ~20 10 0.6, ~40 10 0.2, 50 10 0.2", path.words())
        assertEquals(1, path.layers.size)
    }

    @Test fun `arcs go where Klipper drives them`() {
        // The numbers come from Klipper's own gcode_arcs.py with its usual pieces of 1 mm.
        for ((text, points) in KLIPPER_ARCS) {
            val path = GcodeReader(1000, arcStep = 1.0).read("G90\nM83\nG1 X10 Y10 Z1\n$text\n".byteInputStream())
            val far = points.maxOf { (x, y, z) -> (1 until path.corners).minOf { i -> distance(path, i, x, y) + if (points.first()[2] == points.last()[2]) abs(path.z[i] - z) else 0.0 } }
            assertTrue("$text: $far", far <= 0.021)
            val last = path.corners - 1
            assertEquals(text, points.last()[0], path.x[last].toDouble(), 1e-3)
            assertEquals(text, points.last()[1], path.y[last].toDouble(), 1e-3)
            assertEquals(text, points.last()[2], path.z[last].toDouble(), 1e-3)
            assertTrue(text, path.corners <= points.size + 1 && (1 until path.corners).all { path.prints(it) == ("E" in text) })
        }
    }

    @Test fun `arcs that Klipper refuses are left out`() {
        for (text in listOf("G2 X20 Y10 R5 E1", "G2 X20 Y10 E1", "G91\nG2 X20 Y10 I5 E1", "G3 X20 Y10 I0 J0 E1")) assertEquals(text, "-10 10 0.2", read(start + text).words())
    }

    // Layers

    @Test fun `marks of all slicers`() {
        for ((a, b) in listOf(
            ";LAYER_CHANGE\n;Z:0.2\n;HEIGHT:0.2" to ";LAYER_CHANGE\n;Z:0.5\n;HEIGHT:0.3", "; CHANGE_LAYER\n; Z_HEIGHT: 0.2\n; LAYER_HEIGHT: 0.2" to "; CHANGE_LAYER\n; LAYER_HEIGHT: 0.3",
            ";LAYER:0" to ";LAYER:1", ";LAYER:-2" to ";LAYER:-1", "; layer 1, Z = 0.200" to "; layer 2, Z = 0.500", ";BEGIN_LAYER_OBJECT z=0.2 z_thickness=0.2" to ";BEGIN_LAYER_OBJECT z=0.5", "" to "",
        )) {
            val path = read("G1 X10 Y10 Z5\n$a\nG1 Z.2\nM83\nG1 X20 E1\nG1 Y12 E1\n$b\nG1 Z.5\nG1 X10 E1\nG1 Y10 E1\n")
            assertEquals(a, listOf(0.2f to 0.2f, 0.5f to 0.3f), path.layers.map { it.z to Math.round(it.height * 1000) / 1000f })
            assertEquals(a, listOf(0, 0, 1, 1), (0 until path.corners).filter { path.prints(it) }.map { path.layerOf(it) })
            assertEquals(a, path.corners - 1, path.lastOf(1))
            assertEquals(a, path.layers[1].first - 1, path.lastOf(0))
        }
    }

    @Test fun `settings at the end of a file are no marks`() {
        val path = read("$start;LAYER_CHANGE\nG1 X20 E1\n; layer_height = 0.2\n; layer gcode: 5\n;LAYER_COUNT:7\nG1 Y20 E1\n")
        assertEquals(1, path.layers.size)
    }

    @Test fun `a layer without a line is none`() {
        val path = read("$start;LAYER_CHANGE\nG1 X20 E1\n;LAYER_CHANGE\nG1 Z.4\n;LAYER_CHANGE\nG1 Z.6\nG1 X10 E1\n;LAYER_CHANGE\nG1 Z9")
        assertEquals(listOf(0.2f, 0.6f), path.layers.map { it.z })
    }

    @Test fun `without marks, the height tells`() {
        val square = "G1 X20 E1\nG1 Y20 E1\nG1 X10 E1\nG1 Y10 E1\n"
        val path = read(start + square + "G1 Z1\nG1 X11\nG1 Z.4\nG1 X10\n" + square + "G1 Z.6\n" + square)
        assertEquals(listOf(0.2f, 0.4f, 0.6f), path.layers.map { it.z })
        assertTrue(path.layers.all { abs(it.height - 0.2f) < 1e-4 })
        // One object after the other: it goes down again.
        val two = read(start + square + "G1 Z.4\n" + square + "G1 Z.2\nG1 X60\nG1 X70 E1\nG1 Z.4\nG1 X60 E1\n")
        assertEquals(listOf(0.2f, 0.4f, 0.2f, 0.4f), two.layers.map { it.z })
        assertEquals(listOf(0.2f, 0.2f, 0.2f, 0.2f), two.layers.map { Math.round(it.height * 100) / 100f })
    }

    @Test fun `a spiral has layers too`() {
        val b = StringBuilder("G90\nM83\nG1 X30 Y20 Z.2\n")
        for (i in 1..720) {
            val a = i * Math.PI / 36
            b.append("G1 X%.3f Y%.3f %sE.03\n".format(Locale.ROOT, 20 + 10 * Math.cos(a), 20 + 10 * Math.sin(a), if (i <= 72) "" else "Z%.4f ".format(Locale.ROOT, 0.2 + (i - 72) * 0.2 / 72)))
        }
        val path = read(b.toString())
        assertEquals("${path.layers.map { it.z }}", 10, path.layers.size)
        assertEquals(2.0, path.box!!.top.toDouble(), 1e-3)
    }

    @Test fun `a line to clean the nozzle is part of the first layer but not of the model`() {
        val purge = "G90\nM83\nG1 X0 Y0 Z.3\nG1 X200 E10\nG1 Y1\nG1 X0 E10\nG1 X50 Y50\n"
        for (mark in listOf(";LAYER_CHANGE\n;HEIGHT:0.2\n", "")) {
            val path = read("$purge${mark}G1 Z.2\nG1 X60 E1\nG1 Y60 E1\n${mark}G1 Z.4\nG1 X50 E1\nG1 Y50 E1\n")
            assertEquals(listOf(0.2f, 0.4f), path.layers.map { it.z })
            assertEquals(0, path.layers[0].first)
            val box = path.box!!
            assertTrue("$box", box.left > 49 && box.front > 49 && box.right < 61 && box.back < 61)
        }
    }

    // What the slicer wrote down

    @Test fun `width from the slicer, or from the filament`() {
        assertEquals(listOf(60, 42), read("$start;LAYER_CHANGE\n;HEIGHT:0.2\n;WIDTH:0.6\nG1 X20 E1\n;WIDTH:0.42\nG1 Y20 E1").let { p -> (1 until p.corners).map { p.width(it) } })
        // 10 mm of a line 0.45 mm wide and 0.2 mm high
        val e = 10 * (0.2 * (0.45 - 0.2 * (1 - Math.PI / 4))) / (Math.PI * 1.75 * 1.75 / 4)
        assertEquals(45, read("${start}G1 X20 E$e").width(1))
        // However much the file asks for, a line has a limit.
        assertEquals(254, read("${start}G1 X20 E900").width(1))
        assertEquals(5, read("${start}G1 X20 E.0001").width(1))
        assertEquals(44, GcodeReader(1000, filament = 2.85).read("${start}G1 X20 E.123".byteInputStream()).width(1))
    }

    @Test fun `color of the filament`() {
        assertEquals(0xFF8000, read("$start; extruder_colour = \"\"\n; filament_colour = #FF8000\n").color)
        assertEquals(0x00FF7f, read("$start; extruder_colour = #112233\n; filament_colour = \"\";#00ff7F;#FFFFFF\n").color)
        assertEquals(0x112233, read("$start; extruder_colour = #112233").color)
        for (odd in listOf("; filament_colour = ", "; filament_colour = #12345", "; filament_colour = red", "; filament_colour = #GG0011")) assertNull(odd, read(start + odd).color)
    }

    @Test fun `objects by name`() {
        val path = read(
            start + "EXCLUDE_OBJECT_DEFINE NAME=a CENTER=1,1\nEXCLUDE_OBJECT_START NAME=Cube_id_0\nG1 X20 E1\nEXCLUDE_OBJECT_END NAME=Cube_id_0\nG1 X30 E1\n" +
                "exclude_object_start name='my part \"x\" gr\u00FCn'\nG1 X40 E1\nEXCLUDE_OBJECT_END\nEXCLUDE_OBJECT_START OTHER=1 NAME=cube_ID_0 ; again\nG1 X50 E1\nEXCLUDE_OBJECT_STARTED NAME=no\nEXCLUDE_OBJECT_START\nG1 X50 Y20 E1",
        )
        assertEquals(listOf("CUBE_ID_0", "MY PART \"X\" GR\u00DCN"), path.names)
        assertEquals(listOf(1, 0, 2, 1, 1), (1 until path.corners).map { path.part(it) })
    }

    @Test fun `more objects than there is room for`() {
        val path = read(start + (1..400).joinToString("") { "EXCLUDE_OBJECT_START NAME=o$it\nG1 X${it % 2} Y$it E1\n" })
        assertEquals(255, path.names.size)
        assertEquals(255, path.part(255))
        assertEquals(0, path.part(256))
    }

    // Odd files

    @Test fun `files with nothing to show`() {
        for (text in listOf("", "\n", ";LAYER_CHANGE\n", "G28\nM84\n", "\u0000\u0001\u00FF\u00FE", "PK\u0003\u0004 zip", "{\"json\": true}")) {
            val path = read(text)
            assertEquals(text, 0, path.layers.size)
            assertNull(text, path.box)
            assertEquals(text, 0, path.readUpTo(1_000))
            assertEquals(Spot(0.0, 0.0, 0.0), path.at(5.0))
        }
        // It moves, but prints nothing.
        assertNull(read("G1 X1 Y1\nG1 X5\n").box)
    }

    @Test fun `binary files are refused with a reason`() {
        val e = assertThrows(UnreadableFile::class.java) { read("GCDE\u0001\u0000\u0000\u0000") }
        assertTrue(e.message!!, "binary" in e.message!!)
    }

    @Test fun `a line of any length`() {
        val long = "; thumbnail " + "x".repeat(300_000)
        val path = read("${start}G1 X20 E1\n$long\nG1 Y20 E1\nM117 ${"y".repeat(70_000)}\nG1 X10 E1")
        assertEquals("-10 10 0.2, 20 10 0.2, 20 20 0.2, 10 20 0.2", path.words())
        val before = start.length + "G1 X20 E1\n".length + long.length + 1
        assertEquals(1, path.readUpTo(before.toLong()))
        assertEquals(2, path.readUpTo(before + "G1 Y20 E1\n".length.toLong()))
    }

    @Test fun `numbers that make no sense`() {
        for (odd in listOf("G1 X1e9 E1", "G1 X99999999999999999999999999999 E1", "G1 X-- E1", "G1 X. E1", "G1 X-99999999999 E1", "G1 XNaN E1")) {
            val path = read("$start$odd\nG1 X10 Y10\nG1 X20 E1\n")
            assertEquals(odd, 20f, path.x[path.corners - 1])
            assertTrue(odd, (0 until path.corners).all { abs(path.x[it]) < 100_000 && path.x[it].isFinite() })
        }
        assertEquals("-10 10 0.2, 12.5 10 0.2", read(start + "G1 X12.5.7 E1").words())
        assertEquals("-10 10 0.2, ~-5 10 0.2", read(start + "G1 X-5 E-3").words())
    }

    @Test fun `stops when told to`() {
        val made = Slicer().slice(Slicer.bracket(1.0))
        val stop = IllegalStateException("enough")
        var calls = 0
        assertSame(stop, assertThrows(IllegalStateException::class.java) { GcodeReader(1000).read(ByteArrayInputStream(made.bytes)) { if (++calls == 2) throw stop } })
        assertEquals(2, calls)
        var read = 0L
        GcodeReader(100_000).read(ByteArrayInputStream(made.bytes)) { read = it }
        assertEquals(made.bytes.size.toLong(), read)
    }
}

/** What Klipper's gcode_arcs.py turns these arcs into, starting at 10 10 1. Taken from a run of that file. */
private val KLIPPER_ARCS = listOf(
    "G2 X20 Y10 I5 J0 E1" to "10.109 11.04 1.0; 10.432 12.034 1.0; 10.955 12.939 1.0; 11.654 13.716 1.0; 12.5 14.33 1.0; 13.455 14.755 1.0; 14.477 14.973 1.0; 15.523 14.973 1.0; 16.545 14.755 1.0; 17.5 14.33 1.0; 18.346 13.716 1.0; 19.045 12.939 1.0; 19.568 12.034 1.0; 19.891 11.04 1.0; 20.0 10.0 1.0",
    "G3 X20 Y10 I5 J0 E1" to "10.109 8.96 1.0; 10.432 7.966 1.0; 10.955 7.061 1.0; 11.654 6.284 1.0; 12.5 5.67 1.0; 13.455 5.245 1.0; 14.477 5.027 1.0; 15.523 5.027 1.0; 16.545 5.245 1.0; 17.5 5.67 1.0; 18.346 6.284 1.0; 19.045 7.061 1.0; 19.568 7.966 1.0; 19.891 8.96 1.0; 20.0 10.0 1.0",
    "G3 X10 Y10 I5 J0 E1" to "10.102 8.994 1.0; 10.405 8.028 1.0; 10.896 7.144 1.0; 11.555 6.376 1.0; 12.355 5.757 1.0; 13.263 5.311 1.0; 14.243 5.058 1.0; 15.253 5.006 1.0; 16.253 5.16 1.0; 17.202 5.511 1.0; 18.061 6.046 1.0; 18.794 6.743 1.0; 19.372 7.573 1.0; 19.771 8.503 1.0; 19.974 9.494 1.0; 19.974 10.506 1.0; 19.771 11.497 1.0; 19.372 12.427 1.0; 18.794 13.257 1.0; 18.061 13.954 1.0; 17.202 14.489 1.0; 16.253 14.84 1.0; 15.253 14.994 1.0; 14.243 14.942 1.0; 13.263 14.689 1.0; 12.355 14.243 1.0; 11.555 13.624 1.0; 10.896 12.856 1.0; 10.405 11.972 1.0; 10.102 11.006 1.0; 10.0 10.0 1.0",
    "G2 X10 Y10 I0 J-4 E1" to "10.995 9.874 1.0; 11.927 9.505 1.0; 12.738 8.916 1.0; 13.377 8.143 1.0; 13.804 7.236 1.0; 13.992 6.251 1.0; 13.929 5.25 1.0; 13.619 4.297 1.0; 13.082 3.45 1.0; 12.351 2.764 1.0; 11.472 2.281 1.0; 10.501 2.032 1.0; 9.499 2.032 1.0; 8.528 2.281 1.0; 7.649 2.764 1.0; 6.918 3.45 1.0; 6.381 4.297 1.0; 6.071 5.25 1.0; 6.008 6.251 1.0; 6.196 7.236 1.0; 6.623 8.143 1.0; 7.262 8.916 1.0; 8.073 9.505 1.0; 9.005 9.874 1.0; 10.0 10.0 1.0",
    "G2 X13 Y14.2 I6.5 J-1.25 E.3" to "10.287 11.032 1.0; 10.736 12.004 1.0; 11.336 12.891 1.0; 12.072 13.67 1.0; 13.0 14.2 1.0",
    "G3 X13 Y14.2 Z3 I-1.5 J4.25 E2" to "10.983 10.488 1.4; 11.818 11.2 1.8; 12.457 12.092 2.2; 12.861 13.112 2.6; 13.0 14.2 3.0",
    "G2 X10.4 Y10.1 I.3 J.2 E.01" to "10.4 10.1 1.0",
    "G3 X-8.5 Y3 I-9 J-6" to "9.391 10.826 1.0; 8.706 11.591 1.0; 7.951 12.287 1.0; 7.134 12.909 1.0; 6.262 13.45 1.0; 5.343 13.907 1.0; 4.384 14.274 1.0; 3.395 14.548 1.0; 2.384 14.728 1.0; 1.361 14.811 1.0; 0.334 14.796 1.0; -0.686 14.684 1.0; -1.692 14.476 1.0; -2.673 14.174 1.0; -3.621 13.78 1.0; -4.527 13.298 1.0; -5.384 12.732 1.0; -6.183 12.087 1.0; -6.917 11.37 1.0; -7.58 10.586 1.0; -8.166 9.743 1.0; -8.669 8.848 1.0; -9.085 7.91 1.0; -9.411 6.936 1.0; -9.642 5.936 1.0; -9.778 4.918 1.0; -9.816 3.893 1.0; -8.5 3.0 1.0",
    "G18\nG2 X16 Z5 I3 K2 E1" to "9.558 10.0 1.926; 9.395 10.0 2.939; 9.524 10.0 3.958; 9.934 10.0 4.898; 10.593 10.0 5.685; 11.447 10.0 6.254; 12.427 10.0 6.56; 13.453 10.0 6.577; 14.442 10.0 6.304; 15.315 10.0 5.764; 16.0 10.0 5.0",
    "G19\nG3 Y14 Z3 J2 K1 E1" to "10.0 10.632 0.231; 10.0 11.535 -0.187; 10.0 12.53 -0.172; 10.0 13.42 0.273; 10.0 14.029 1.06; 10.0 14.236 2.033; 10.0 14.0 3.0",
).map { (text, points) -> text to points.split("; ").map { p -> p.split(" ").map { it.toDouble() } } }
