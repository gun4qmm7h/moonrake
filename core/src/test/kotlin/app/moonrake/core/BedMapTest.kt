package app.moonrake.core

import app.moonrake.core.bed.BedArea
import app.moonrake.core.bed.Parts
import app.moonrake.core.macros.FilamentMacros
import app.moonrake.core.macros.Macro
import app.moonrake.core.macros.MacroParam
import app.moonrake.core.model.ExcludeObject
import app.moonrake.core.model.ExcludeObjects
import app.moonrake.core.model.Point
import app.moonrake.core.model.Toolhead
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class BedMapTest {
    private val head = Toolhead(min = listOf(0.0, 0.0, -3.0, 0.0), max = listOf(235.0, 235.0, 250.0, 0.0))

    private fun box(name: String, x: Double, y: Double, half: Double) =
        ExcludeObject(name, Point(x, y), listOf(Point(x - half, y - half), Point(x + half, y - half), Point(x + half, y + half), Point(x - half, y + half)))

    @Test fun `front is at the bottom and left is on the left`() {
        val a = BedArea.of(head)
        assertEquals(BedArea(0.0, 0.0, 235.0, 235.0), a)
        assertEquals(Point(0.0, 1.0), a.place(Point(0.0, 0.0)))
        assertEquals(Point(1.0, 0.0), a.place(Point(235.0, 235.0)))
        assertEquals(Point(31.5, 201.5), a.at(a.place(Point(31.5, 201.5))).let { Point(Math.round(it.x * 1e6) / 1e6, Math.round(it.y * 1e6) / 1e6) })
        assertEquals("front left", a.words(Point(31.5, 31.5)))
        assertEquals("back right", a.words(Point(193.5, 201.5)))
        assertEquals("back", a.words(Point(117.0, 201.5)))
        assertEquals("right", a.words(Point(200.0, 117.0)))
        assertEquals("center", a.words(Point(117.0, 117.0)))
    }

    @Test fun `points outside the nozzle's range still fit on the map`() {
        val a = BedArea.of(head, listOf(Point(-20.0, 100.0), Point(100.0, 100.0)))
        assertTrue(a.left < -20 && a.front == 0.0 && a.right == 235.0 && a.back == 235.0)
        // Without a range the points decide, and with nothing at all there is still an area.
        val b = BedArea.of(Toolhead(), listOf(Point(10.0, 10.0), Point(110.0, 60.0)))
        assertTrue(b.left < 10 && b.front < 10 && b.right > 110 && b.back > 60)
        assertTrue(BedArea.of(Toolhead(), listOf(Point(50.0, 50.0))).width > 1)
        assertTrue(BedArea.of(Toolhead()).width > 1)
        // A delta counts from its center.
        assertEquals("center", BedArea.of(Toolhead(min = listOf(-100.0, -100.0, 0.0), max = listOf(100.0, 100.0, 300.0))).words(Point(0.0, 0.0)))
    }

    @Test fun `a close-up holds everything it is about`() {
        fun check(points: List<Point>): BedArea = BedArea.around(points).also { a ->
            assertTrue(points.all { a.place(it).let { q -> q.x in 0.05..0.95 && q.y in 0.05..0.95 } })
            assertTrue("a shape that fits the screen: $a", a.width / a.depth in 0.999..1.601)
        }
        check(listOf(Point(10.0, 10.0), Point(200.0, 12.0)))
        check(listOf(Point(10.0, 10.0), Point(12.0, 200.0)))
        assertTrue("a single spot is not blown up without end", check(listOf(Point(50.0, 50.0))).width > 1)
        assertEquals(BedArea(42.0, 42.0, 108.0, 108.0), check(listOf(Point(50.0, 50.0), Point(100.0, 100.0))))
    }

    @Test fun `names are short and numbered`() {
        assertEquals("Bracket v4", Parts.title("BRACKET_V4.STL_ID_0_COPY_0"))
        assertEquals("Peg 1", Parts.title("PEG_1"))
        assertEquals("Cube.stl left", Parts.title("CUBE.STL_LEFT"))
        assertEquals("Grid", Parts.title("GRID.3MF"))
        assertEquals("nothing left of it, so the full name stays", ".STL", Parts.title(".STL"))
        val parts = Parts.of(
            ExcludeObjects(
                listOf(box("CLIP.STL_ID_0_COPY_0", 50.0, 50.0, 5.0), box("CLIP.STL_ID_0_COPY_1", 80.0, 50.0, 5.0), box("PEG", 120.0, 50.0, 5.0), box("PEG", 120.0, 50.0, 5.0)),
                excluded = setOf("PEG"), current = "PEG",
            ),
        )
        assertEquals("copies share their name, the number tells them apart", listOf("Clip", "Clip", "Peg"), parts.map { it.label })
        assertEquals(listOf(1, 2, 3), parts.map { it.number })
        assertEquals("CLIP.STL_ID_0_COPY_1", parts[1].name)
        assertTrue(parts[2].skipped)
        assertFalse("Klipper still names the object it is passing over", parts[2].current)
    }

    @Test fun `copies are counted like people count`() {
        // The order in which Klipper reports them.
        val names = listOf("CLIP.STL_ID_0_COPY_0", "CLIP.STL_ID_0_COPY_1", "CLIP.STL_ID_0_COPY_10", "CLIP.STL_ID_0_COPY_2", "PEG_10", "PEG_9")
        val parts = Parts.of(ExcludeObjects(names.map { box(it, 50.0, 50.0, 5.0) }))
        assertEquals(listOf("CLIP.STL_ID_0_COPY_0", "CLIP.STL_ID_0_COPY_1", "CLIP.STL_ID_0_COPY_2", "CLIP.STL_ID_0_COPY_10", "PEG_9", "PEG_10"), parts.map { it.name })
        assertEquals((1..6).toList(), parts.map { it.number })
    }

    @Test fun `a tap finds the object, and asks when it could be several`() {
        val parts = Parts.of(
            ExcludeObjects(
                listOf(
                    box("BIG", 60.0, 60.0, 30.0), box("TINY_A", 150.0, 60.0, 1.0), box("TINY_B", 155.0, 60.0, 1.0),
                    box("INNER", 60.0, 150.0, 5.0), box("OUTER", 60.0, 150.0, 30.0), box("GONE", 200.0, 200.0, 10.0), ExcludeObject("NO_OUTLINE", Point(200.0, 60.0), emptyList()),
                    ExcludeObject("NOWHERE", null, emptyList()),
                ),
                excluded = setOf("GONE"),
            ),
        )
        fun at(x: Double, y: Double) = Parts.at(parts, Point(x, y), 12.0).map { it.name }
        assertEquals(listOf("BIG"), at(60.0, 60.0))
        assertEquals("just beside it", listOf("BIG"), at(95.0, 60.0))
        assertEquals(emptyList<String>(), at(110.0, 110.0))
        assertEquals("too small to be sure, nearest first", listOf("TINY_A", "TINY_B"), at(150.2, 60.0))
        assertEquals(listOf("TINY_B", "TINY_A"), at(154.0, 60.0))
        assertEquals("one inside the other, the smaller one first", listOf("INNER", "OUTER"), at(60.0, 150.0))
        assertEquals("already skipped", emptyList<String>(), at(200.0, 200.0))
        assertEquals(listOf("NO_OUTLINE"), at(205.0, 63.0))
        assertNull("only the list can reach it", Parts.distance(parts.first { it.name == "NOWHERE" }, Point(0.0, 0.0)))
    }

    @Test fun `a large object wins over a neighbor near the finger`() {
        val parts = Parts.of(ExcludeObjects(listOf(box("BIG", 60.0, 60.0, 30.0), box("NEXT", 125.0, 60.0, 30.0))))
        assertEquals("inside one, close to the other", listOf("BIG"), Parts.at(parts, Point(88.0, 60.0), 12.0).map { it.name })
        assertEquals("in the gap between them", listOf("BIG", "NEXT"), Parts.at(parts, Point(92.0, 60.0), 12.0).map { it.name })
    }

    @Test fun `the temperature of a filament macro`() {
        fun heat(vararg p: MacroParam) = FilamentMacros.heat(Macro("LOAD_FILAMENT", null, p.toList()))?.name
        assertEquals("TEMP", heat(MacroParam("SPEED", "300"), MacroParam("TEMP", "200")))
        assertEquals("TEMP", heat(MacroParam("TEMP", null)))
        assertEquals("a tool number", null, heat(MacroParam("EXTRUDER", "0")))
        assertEquals("EXTRUDER", heat(MacroParam("EXTRUDER", "230")))
        assertEquals(null, heat(MacroParam("EXTRUDER", null)))
        assertEquals(null, heat(MacroParam("LENGTH", "450")))
    }
}
