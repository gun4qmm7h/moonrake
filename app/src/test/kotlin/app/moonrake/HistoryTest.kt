package app.moonrake

import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasScrollToNodeAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.performScrollToNode
import app.moonrake.mock.MockFile
import app.moonrake.mock.MockJob
import app.moonrake.ui.Page
import app.moonrake.ui.Tab
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class HistoryTest : LibraryTest() {
    private fun offersAgain() = compose.onAllNodes(hasClickAction() and hasText("Print again")).fetchSemanticsNodes().isNotEmpty()

    /** [n] prints, one every two hours, the newest first. */
    private fun many(n: Int) {
        printer.history.clear()
        repeat(n) { i -> printer.history += MockJob("%06X".format(n - i), "part_${n - i}.gcode", "completed", 1_798_000_000.0 - i * 7200, 1_798_003_600.0 - i * 7200, 3_300.0, 3_600.0, 4_000.0) }
    }

    private fun scrollTo(row: String) {
        compose.onNode(hasScrollToNodeAction()).performScrollToNode(hasText(row))
        compose.waitForIdle()
    }

    @Test fun `outcomes, totals and details`() {
        start(page = Page.History)
        see("cable_clip")
        see("81"); see("3 d 12 h"); see("279 m"); see("12 h 58 min")
        see("Finished \u00B7 22 min \u00B7 1.4 m"); see("Cancelled \u00B7 25 min \u00B7 2.9 m"); see("Interrupted \u00B7 53 min")
        shoot("history_list")
        press("cable_clip")
        see("Started"); see("Ended"); see("Total time"); see("26 min")
        see("Slicer's estimate")
        assertTrue(offersAgain())
        see("Preview")
        shoot("history_detail")
        back()
        tap("spool_holder")
        see("went away during the print")
        nothingChanged()
    }

    @Test fun `printing again asks first and then shows the print`() {
        start(page = Page.History)
        tap("cable_clip")
        tapTop("Print again")
        see("Start printing?"); see("cable_clip starts right away.")
        nothingChanged()
        tapTop("Back")
        nothingChanged()
        tapTop("Print again"); tapTop(start)
        until("the print is shown") { nav.page == null && nav.tab == Tab.Print }
        assertEquals(listOf("printer.print.start"), changes)
        until("it prints") { graph.session.state.value.status?.print?.filename == "cable_clip.gcode" }
    }

    @Test fun `a file that is gone cannot be printed again`() {
        start(page = Page.History)
        press("deleted_part")
        see("no longer on the printer")
        assertFalse(offersAgain())
        shoot("history_deleted")
        back()
        tap("cable_clip")
        assertTrue(offersAgain())
        printer.files.removeIf { it.path == "cable_clip.gcode" }
        mock.broadcast("notify_filelist_changed", null)
        see("no longer on the printer")
        assertFalse(offersAgain())
    }

    @Test fun `during a print nothing else can be started`() {
        printer.printing("bracket_v4.gcode", 0.45)
        start(page = Page.History)
        see("Printing \u00B7")
        press("cable_clip")
        see("A print is already running"); see("Preview")
        top("Print again").assertIsNotEnabled()
        shoot("history_printing")
        back()
        val now = hasClickAction() and hasText("Printing", substring = true)
        assertEquals("the running one", 1, compose.onAllNodes(now).fetchSemanticsNodes().size)
        printer.finishNow()
        gone("Printing \u00B7")
        nothingChanged()
    }

    @Test fun `a name that Klipper cannot open says so`() {
        val name = "caf\u00E9 \"v2\" for Zo\u00EB & friends, a name that goes on and on until it no longer fits on two lines of any phone.gcode"
        printer.files += MockFile(name)
        printer.history.add(0, MockJob("00005A", name, "error", 1_798_030_000.0, 1_798_030_020.0, 12.0, 20.0, 3.0))
        start(page = Page.History)
        see("Failed \u00B7") // No "0 min" and no "0.0 m".
        assertFalse(shows("0 min \u00B7"))
        shoot("history_odd_name")
        tap(name.removeSuffix(".gcode"))
        see("Rename the file first")
        top("Print again").assertIsNotEnabled()
        see("Klipper reported an error")
    }

    @Test fun `older prints are read when they are needed`() {
        many(75)
        start(page = Page.History)
        see("part_75")
        fun pages() = mock.called("server.history.list")
        assertTrue("not all at once: ${pages()}", pages() < 3)
        for (n in listOf(55, 40, 20, 1)) scrollTo("part_$n")
        see("part_1")
        assertEquals(75, graph.model.history.state.value.jobs.size)
        assertFalse(graph.model.history.state.value.more)
        val asked = pages()
        scrollTo("part_70"); scrollTo("part_1")
        rest()
        assertEquals("the end is remembered", asked, pages())
    }

    @Test fun `a page that cannot be read can be tried again`() {
        many(75)
        start(page = Page.History)
        see("part_75")
        until("the first page is here") { graph.model.history.state.value.jobs.size >= 30 && !graph.model.history.state.value.loadingMore }
        mock.missing = setOf("server.history.list")
        val here = graph.model.history.state.value.jobs.size
        scrollTo("part_${76 - here}")
        see("Not everything could be read.")
        fun older() = mock.calls.count { it.method == "server.history.list" && it.params["start"].toString() != "0" }
        assertEquals(1, older())
        rest(600)
        assertEquals("it does not keep asking", 1, older())
        mock.missing = emptySet()
        tap("Try again")
        gone("Not everything could be read.")
        until("the next page is here") { graph.model.history.state.value.jobs.size > here }
    }

    @Test fun `without a history it says how to switch it on`() {
        mock.missing = setOf("server.history.list", "server.history.totals")
        start(page = Page.History)
        see("Add [history] to its config")
        shoot("history_off")
        mock.missing = emptySet()
        tap("Try again")
        see("cable_clip")
    }

    @Test fun `no prints yet, and then the first one`() {
        printer.history.clear()
        start(page = Page.History)
        see("No prints yet")
        shoot("history_empty")
        printer.printing("bracket_v4.gcode", 0.9)
        printer.finishNow()
        see("bracket_v4")
        see("Finished \u00B7")
    }

    @Test fun `without a connection`() {
        start(page = Page.History)
        see("cable_clip")
        tap("cable_clip")
        tapTop("Print again")
        see("Start printing?")
        mock.down()
        see("Offline")
        tapTop(start)
        see("Nothing was sent")
        gone("cable_clip")
        mock.up()
        reconnected()
        see("cable_clip")
        rest()
        nothingChanged()
        assertEquals(Page.History, nav.page)
    }

    @Test fun `a short loss of the connection keeps the place in the list`() {
        many(75)
        start(page = Page.History)
        see("part_75")
        scrollTo("part_55"); scrollTo("part_35")
        mock.down()
        see("Offline")
        mock.up()
        reconnected()
        see("part_35")
        assertFalse("the top is out of sight", shows("part_75"))
    }

    @Test fun `another printer does not show the old one's prints`() {
        start(page = Page.History)
        see("cable_clip")
        graph.settings.update { it.copy(endpoint = it.endpoint!!.copy(port = 9)) }
        until("the list is forgotten") { graph.model.history.state.value.jobs.isEmpty() }
        assertNull(graph.model.history.state.value.totals)
    }

    @Test fun `large text`() {
        start(page = Page.History, fontScale = 1.6f)
        see("cable_clip")
        shoot("history_large_text")
        tap("cable_clip")
        see("Started"); see("Preview")
        shoot("history_detail_large_text")
    }
}
