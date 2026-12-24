package app.moonrake

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.test.click
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.onLast
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTouchInput
import app.moonrake.core.bed.BedArea
import app.moonrake.core.model.Point
import app.moonrake.mock.MockPrinter
import app.moonrake.ui.Page
import app.moonrake.ui.Tab
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.robolectric.annotation.Config

class SkipTest : UiTest() {
    private fun box(name: String, x: Double, y: Double, w: Double, d: Double = w) =
        Triple(name, x to y, listOf(x - w / 2 to y - d / 2, x + w / 2 to y - d / 2, x + w / 2 to y + d / 2, x - w / 2 to y + d / 2))

    private fun open(fontScale: Float = 1f, objects: List<Triple<String, Pair<Double, Double>, List<Pair<Double, Double>>>>? = null, more: MockPrinter.() -> Unit = {}) {
        printer.printing("bracket_v4.gcode", 0.3)
        if (objects != null) printer.objects = objects
        printer.more()
        start(page = Page.Skip, fontScale = fontScale)
    }

    /** A finger on the bed at this spot, in the printer's millimetres. */
    private fun touch(x: Double, y: Double) {
        compose.onNode(hasContentDescription("Map of the bed", substring = true)).performScrollTo().performTouchInput { click(Offset((x / 235 * width).toFloat(), ((1 - y / 235) * height).toFloat())) }
        compose.waitForIdle()
    }

    private fun canTap(label: String) = compose.onAllNodes(hasClickAction() and hasText(label)).fetchSemanticsNodes().isNotEmpty()

    @Test fun `a failed object is left out after a question`() {
        open()
        see("Tap an object that has failed")
        see("Printing now")
        shoot("skip_map")
        touch(82.0, 117.5)
        see("Skip number 2?")
        see("Peg 1, at the center.")
        nothingSent()
        shoot("skip_confirm")
        tap("Keep")
        nothingSent()
        touch(85.0, 121.0)
        tap("Skip it")
        untilSent("EXCLUDE_OBJECT NAME=PEG_1")
        see("Skipped")
        assertTrue("a skipped object cannot be picked again", !canTap("Peg 1") && canTap("Peg 2"))
        see("Number 2 is left out from now on.")
        touch(82.0, 117.5)
        assertEquals("nor on the map", null, asking())
        shoot("skip_skipped")
        assertEquals(listOf("EXCLUDE_OBJECT NAME=PEG_1"), sent)
    }

    private fun asking() = if (shows("Keep")) "a question" else null

    @Test fun `small ones close together are told apart in a list`() {
        val tiny = (0 until 12).map { box("PIN.STL_ID_0_COPY_$it", 100.0 + it % 4 * 7, 96.0 + it / 4 * 7, 4.0) }
        open(objects = tiny + box("LID.STL_ID_1_COPY_0", 60.0, 180.0, 60.0, 40.0) + box("INLAY.STL_ID_2_COPY_0", 60.0, 180.0, 14.0) + box("STRIP", 185.0, 117.0, 6.0, 170.0))
        see("Inlay")
        shoot("skip_small")
        touch(103.0, 100.0)
        see("Which one?")
        shoot("skip_which")
        nothingSent()
        // Enlarged, one tap is enough. Copy 6 is the third one in the middle row, right in the center of the close-up's right half.
        val close = compose.onNode(hasContentDescription("The same spot, enlarged."))
        val area = BedArea.around(tiny.flatMap { it.third }.map { Point(it.first, it.second) })
        val at = area.place(Point(114.0, 103.0))
        close.performTouchInput { click(Offset((at.x * width).toFloat(), (at.y * height).toFloat())) }
        see("Skip number 9?")
        see("Pin, at the center.")
        tap("Keep")
        // The list in the sheet does the same.
        touch(103.0, 100.0)
        see("Which one?")
        compose.onAllNodes(hasClickAction() and hasText("4") and hasText("Pin")).onLast().performClick()
        see("Skip number 4?")
        nothingSent()
        tap("Skip it")
        untilSent("EXCLUDE_OBJECT NAME=PIN.STL_ID_0_COPY_1")
    }

    @Test fun `one inside the other asks which, and the edge of the large one is clear`() {
        open(objects = listOf(box("LID", 100.0, 120.0, 90.0), box("INLAY", 100.0, 120.0, 14.0)))
        see("Inlay")
        touch(100.0, 120.0)
        see("Which one?")
        shoot("skip_inside")
        compose.runOnIdle { nav.back() }
        gone("Which one?")
        compose.runOnIdle { nav.open(Page.Skip) }
        see("Inlay")
        touch(62.0, 85.0)
        see("Skip number 2?")
        see("Lid, at the center.")
        nothingSent()
    }

    @Test fun `the last one is a cancelled print`() {
        open { excluded = listOf("PEG_1", "PEG_3", "CLIP_4") }
        see("Skipped")
        tap("Peg 2")
        see("Only number 3 is left")
        nothingSent()
        shoot("skip_last")
        tap("Cancel print")
        until("the print is cancelled") { printer.state == "cancelled" }
        see("Stopped early")
        assertEquals(Tab.Print, nav.tab)
        assertEquals(null, nav.page)
        assertTrue(sent.none { it.startsWith("EXCLUDE_OBJECT") })
    }

    @Test fun `a file without labels, and one that has only names, also during a pause`() {
        open {
            objects = emptyList()
            pauseNow()
        }
        see("No objects to choose from")
        see("Label objects")
        shoot("skip_no_labels")
        val nowhere = Double.NaN to Double.NaN
        printer.objects = listOf(Triple("HOOK", nowhere, emptyList()), Triple("RING", nowhere, emptyList()))
        see("did not say where the objects are")
        assertTrue("no map without places", !shows("Map of the bed"))
        shoot("skip_names")
        tap("Hook")
        see("Skip number 1?")
        see("Hook. The printer leaves it out")
        tap("Skip it")
        untilSent("EXCLUDE_OBJECT NAME=HOOK")
    }

    @Test fun `when there is nothing to skip it says why`() {
        printer.hasExclude = false
        start(page = Page.Skip)
        see("Skipping is not set up")
        see("[exclude_object]")
    }

    @Test fun `the page empties when the print ends`() {
        open()
        see("Peg 1")
        printer.finishNow()
        see("Nothing is printing")
        gone("Peg 1")
        shoot("skip_idle")
    }

    @Test fun `large text`() {
        open(fontScale = 1.6f) { excluded = listOf("PEG_3") }
        see("Skipped")
        shoot("skip_large_text")
        tap("Peg 1")
        see("Skip number 2?")
        shoot("skip_large_text_confirm")
    }

    @Config(qualifiers = ON_ITS_SIDE)
    @Test fun `on its side`() {
        open()
        see("Printing now")
        shoot("skip_landscape")
        touch(82.0, 117.5)
        see("Skip number 2?")
        shoot("skip_landscape_confirm")
        nothingSent()
    }
}
