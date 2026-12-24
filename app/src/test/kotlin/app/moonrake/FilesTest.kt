package app.moonrake

import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.hasScrollToIndexAction
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToIndex
import app.moonrake.mock.MockFile
import app.moonrake.ui.Tab
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class FilesTest : LibraryTest() {
    /** Waits for the previews, which come after the list. [px] is the size on screen. */
    private fun pictures(vararg names: String, px: Int = 126) = until("the pictures of ${names.toList()} are here") {
        val files = graph.model.files
        names.all { n -> files.state.value.files.firstOrNull { it.path.endsWith("$n.gcode") }?.let { files.pictureNow(runBlocking { files.details(it) }, px) } != null }
    }

    @Test fun `browse folders and look at a file`() {
        start(Tab.Files)
        see("bracket_v4"); see("1 h 32 min"); see("5.3 GB free")
        pictures("bracket_v4", "cable_clip", "fan_duct", "spool_holder")
        shoot("files_list")
        tap("brackets")
        see("corner_left"); gone("bracket_v4")
        pictures("corner_left", "corner_right")
        shoot("files_folder")
        back()
        tap("bracket_v4")
        see("PrusaSlicer 2.9.7"); see("31 g, PLA"); see("Nozzle 215\u00B0, bed 60\u00B0")
        pictures("bracket_v4", px = 525)
        shoot("files_detail")
        back()
        gone("PrusaSlicer 2.9.7")
        tap("old_test")
        see("The slicer left no details")
        top("Print").assertIsEnabled()
        nothingChanged()
    }

    @Test fun `back leaves a search, then a folder, then the tab`() {
        printer.folders += "brackets/old"
        start(Tab.Files)
        tap("brackets")
        tap("old")
        see("This folder is empty")
        type("Search files", "bracket_v4")
        see("1 h 32 min")
        back()
        see("This folder is empty")
        back()
        see("corner_left")
        back()
        see("cable_clip")
        assertEquals(Tab.Files, nav.tab)
        back()
        assertEquals(Tab.Print, nav.tab)
    }

    @Test fun `search finds files in every folder`() {
        start(Tab.Files)
        see("bracket_v4")
        type("Search files", "corner")
        see("corner_left"); gone("bracket_v4")
        see("brackets \u00B7 57 min")
        pictures("corner_left", "corner_right")
        shoot("files_search")
        tap("corner_left")
        see("12 g, PLA")
        back()
        type("Search files", "nothing like it")
        see("No match")
        tap("Clear the search")
        see("bracket_v4")
        assertEquals("one list for all searches", 1, mock.called("server.files.list"))
    }

    @Test fun `sorting`() {
        start(Tab.Files)
        see("bracket_v4")
        fun order() = graph.model.files.state.value.files.map { it.name.removeSuffix(".gcode") }
        assertEquals("bracket_v4", order().first())
        tap("Sort")
        see("Sort by")
        shoot("files_sort")
        tapTop("Size")
        gone("Sort by")
        see("14.9 MB \u00B7 Dec 17")
        assertEquals(listOf("spool_holder", "fan_duct", "bracket_v4", "cable_clip", "old_test"), order())
        type("Search files", "c")
        tap("Sort")
        see("Sort by")
        assertFalse("print times are not known for all of them", shows("Print time"))
    }

    @Test fun `a print starts only after a yes, and then it is shown`() {
        printer.warmUpFirst = false
        start(Tab.Files)
        tap("cable_clip")
        tapTop("Print")
        see("Start printing?"); see("cable_clip starts right away")
        shoot("files_confirm_print")
        tapTop("Back")
        gone("Start printing?")
        nothingChanged()
        tapTop("Print")
        tapTop(start)
        untilSent("SDCARD_PRINT_FILE FILENAME=\"cable_clip.gcode\"")
        until("the print is shown") { nav.tab == Tab.Print }
        assertEquals(listOf("printer.print.start"), changes)
    }

    @Test fun `during a print nothing else starts and its file stays`() {
        printer.printing("bracket_v4.gcode", 0.45)
        start(Tab.Files)
        see("Printing now")
        tap("bracket_v4")
        see("This file is being printed")
        top("Print").assertIsNotEnabled()
        top("Delete").assertIsNotEnabled()
        shoot("files_printing")
        back()
        tap("cable_clip")
        see("A print is already running")
        top("Print").assertIsNotEnabled()
        top("Delete").assertIsEnabled()
        printer.pauseNow()
        back()
        see("Paused")
        nothingChanged()
    }

    @Test fun `deleting asks, and closes the sheet once the file is gone`() {
        start(Tab.Files)
        tap("fan_duct")
        tapTop("Delete")
        see("Delete this file?"); see("fan_duct.gcode is removed from the printer for good.")
        shoot("files_confirm_delete")
        tapTop("Keep")
        nothingChanged()
        tapTop("Delete")
        tapTop("Delete")
        until("the file is gone") { printer.files.none { it.path == "fan_duct.gcode" } }
        gone("fan_duct")
        gone("PrusaSlicer")
        assertEquals(listOf("server.files.delete_file"), changes)
    }

    @Test fun `odd names`() {
        val long = "a_very_long_name_that_never_seems_to_end_" + "and_goes_on_".repeat(12) + "until_here"
        printer.files.clear()
        printer.files += listOf("Tom's \"best\" part (v2).gcode", "\u65E5\u672C\u8A9E \u00FCn\u00EFc\u00F6de \uD83D\uDE80.gcode", "$long.gcode", "it's 100% + fine & dandy.gcode", "no_extension_in_a_name.v2.gcode").mapIndexed { i, n -> MockFile(n, modified = 1_798_000_000.0 - i) }
        start(Tab.Files)
        see("Tom's \"best\" part (v2)"); see(long)
        shoot("files_odd_names")
        tap(long)
        top("Print").assertIsEnabled()
        back()
        tap("it's 100% + fine & dandy")
        top("Print").assertIsEnabled()
        back()
        tap("Tom's \"best\" part (v2)")
        tapTop("Print")
        see("Tom's \"best\" part (v2) starts right away")
        tapTop(start)
        untilSent("SDCARD_PRINT_FILE FILENAME=\"Tom's \\\"best\\\" part (v2).gcode\"")
        until("it prints") { graph.session.state.value.status?.print?.filename == "Tom's \"best\" part (v2).gcode" }
    }

    @Test fun `hundreds of files scroll, and each visit continues where the last one stopped`() {
        repeat(600) { printer.files += MockFile("part_%03d.gcode".format(it), modified = 1_000_000_000.0 - it) }
        start(Tab.Files)
        see("bracket_v4")
        compose.onNode(hasScrollToIndexAction()).performScrollToIndex(400)
        see("part_393")
        compose.runOnIdle { nav.show(Tab.Console); nav.show(Tab.Files) }
        see("part_393")
        compose.onNode(hasScrollToIndexAction()).performScrollToIndex(607)
        see("605 files")
        assertEquals("read once", 1, mock.called("server.files.get_directory"))
    }

    @Test fun `nothing there yet`() {
        printer.files.clear(); printer.folders.clear()
        start(Tab.Files)
        see("No files yet")
        shoot("files_empty")
        printer.files += MockFile("first.gcode")
        mock.broadcast("notify_filelist_changed", null)
        see("first")
    }

    @Test fun `an error can be retried`() {
        mock.missing = setOf("server.files.get_directory")
        start(Tab.Files)
        see("Could not read the files")
        shoot("files_error")
        mock.missing = emptySet()
        tap("Try again")
        see("bracket_v4")
        mock.missing = setOf("server.files.get_directory")
        mock.broadcast("notify_filelist_changed", null)
        see("Could not read the files")
    }

    @Test fun `without a connection the list is hidden, and nothing is sent later`() {
        start(Tab.Files)
        tap("cable_clip")
        tapTop("Print")
        see("Start printing?")
        mock.down()
        see("Offline")
        tapTop(start)
        see("Nothing was sent")
        gone("cable_clip")
        mock.up()
        reconnected()
        see("cable_clip")
        nothingChanged()
        nothingSent()
    }

    @Test fun `files work while Klipper does not`() {
        start(Tab.Files)
        see("bracket_v4")
        printer.shutdown("Lost communication with MCU")
        until("Klipper has stopped") { !graph.session.state.value.live }
        tap("cable_clip")
        see("Klipper is not ready")
        top("Print").assertIsNotEnabled()
        tapTop("Delete"); tapTop("Delete")
        until("the file is gone") { printer.files.none { it.path == "cable_clip.gcode" } }
        assertTrue(shows("bracket_v4"))
    }

    @Test fun `large text`() {
        start(Tab.Files, fontScale = 1.6f)
        see("bracket_v4")
        pictures("bracket_v4", "cable_clip", "fan_duct")
        shoot("files_large_text")
        tap("bracket_v4")
        see("Print time")
        pictures("bracket_v4", px = 525)
        shoot("files_detail_large_text")
        top("Delete").performClick()
    }
}
