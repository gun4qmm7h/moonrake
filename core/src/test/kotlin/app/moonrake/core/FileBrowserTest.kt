package app.moonrake.core

import app.moonrake.core.files.FileBrowser
import app.moonrake.core.files.FileSort
import app.moonrake.core.files.FilesState
import app.moonrake.core.session.Outcome
import app.moonrake.mock.MockFile
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.JsonArray
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class FileBrowserTest {
    private val reads = "server.files.get_directory"

    private fun Rig.browse(): FileBrowser = FileBrowser(session, scope).also { b -> scope.launch { b.follow() } }

    private suspend fun FileBrowser.wait(what: String, test: (FilesState) -> Boolean): FilesState =
        withTimeoutOrNull(5_000) { state.first(test) } ?: throw AssertionError("Timed out waiting for $what. Last: ${state.value}")

    private fun FilesState.names() = files.map { it.name }

    @Test fun `opens folders and goes back up`() = Rig().run {
        printer.folders += "brackets/old"
        val b = browse()
        val root = b.wait("the root") { it.loaded }
        assertEquals(listOf("brackets", "calibration"), root.folders.map { it.path })
        assertEquals("newest first", listOf("bracket_v4.gcode", "cable_clip.gcode", "fan_duct.gcode", "spool_holder.gcode", "old_test.gcode"), root.names())
        assertEquals(5_300_000_000, root.freeBytes)
        b.open("brackets")
        val sub = b.wait("the folder") { it.loaded && it.folder == "brackets" }
        assertEquals(listOf("brackets/old"), sub.folders.map { it.path })
        assertEquals(listOf("brackets/corner_right.gcode", "brackets/corner_left.gcode"), sub.files.map { it.path })
        b.open("brackets/old")
        assertTrue(b.wait("the empty folder") { it.loaded && it.folder == "brackets/old" }.empty)
        b.up()
        b.up()
        val asked = mock.called(reads)
        assertEquals("what is known shows at once", root.names(), b.wait("the root again") { it.folder == "" && it.loaded }.names())
        delay(300)
        assertEquals("and is not asked for again", asked, mock.called(reads))
    }

    @Test fun `asks only while somebody looks and something may have changed`() = Rig().run {
        val b = FileBrowser(session, scope)
        live()
        delay(200)
        assertEquals(0, mock.called(reads))
        val first = scope.launch { b.follow() }
        b.wait("the list") { it.loaded }
        first.cancelAndJoin()
        assertEquals(1, mock.called(reads))

        val again = scope.launch { b.follow() }
        delay(400)
        assertEquals("nothing has changed", 1, mock.called(reads))
        again.cancelAndJoin()

        assertEquals(Outcome.Done, controls.deleteFile("cable_clip.gcode"))
        delay(400)
        assertEquals("nobody looks", 1, mock.called(reads))
        scope.launch { b.follow() }
        b.wait("the shorter list") { it.loaded && "cable_clip.gcode" !in it.names() }
        assertEquals(2, mock.called(reads))
    }

    @Test fun `a burst of changes leads to a few reads`() = Rig().run {
        val b = browse()
        b.wait("the list") { it.loaded }
        repeat(50) { printer.files += MockFile("new_$it.gcode"); mock.broadcast("notify_filelist_changed", JsonArray(emptyList())); delay(5) }
        b.wait("all of them") { it.files.size == 55 }
        delay(400)
        assertTrue("${mock.called(reads)} reads", mock.called(reads) <= 6)
    }

    @Test fun `search looks into every folder and gets slicer data one by one`() = Rig().run {
        val b = browse()
        b.wait("the list") { it.loaded }
        b.sort(FileSort.Time)
        b.search("corner")
        val hits = b.wait("the matches") { it.loaded && it.searching }
        assertEquals(listOf("brackets/corner_right.gcode", "brackets/corner_left.gcode"), hits.files.map { it.path })
        assertEquals("print times are not known yet", FileSort.Newest, hits.sort)
        assertNull(hits.files[0].estimatedTime)
        assertEquals(3_420.0, b.details(hits.files[0]).estimatedTime!!, 0.0)
        assertNotNull(b.details(hits.files[0]).thumbnailPath(100))
        assertEquals("asked once", 1, mock.called("server.files.metadata"))
        b.search("bracket_v4")
        assertEquals("known from the folder", 5_520.0, b.wait("another match") { it.names() == listOf("bracket_v4.gcode") }.files[0].estimatedTime!!, 0.0)
        b.search("no such thing")
        assertTrue(b.wait("no match") { it.loaded && it.empty }.searching)
        assertEquals("one list serves every search", 1, mock.called("server.files.list"))
        b.search("")
        assertEquals(FileSort.Time, b.wait("the folder again") { !it.searching && it.loaded }.sort)
    }

    @Test fun `a file without slicer data stays usable`() = Rig().run {
        val b = browse()
        val f = b.wait("the list") { it.loaded }.files.single { it.name == "old_test.gcode" }
        repeat(2) { assertSame(f, b.details(f)) }
        assertEquals("asked once", 1, mock.called("server.files.metadata"))
    }

    @Test fun `odd names survive the way there and back`() = Rig().run {
        val odd = listOf("Tom's \"best\" part (v2).gcode", "\u65E5\u672C\u8A9E \u00FCn\u00EFc\u00F6de \uD83D\uDE80.gcode", "a".repeat(240) + ".gcode", "100% & more + #1.gcode")
        odd.forEach { printer.files += MockFile("brackets/$it") }
        val b = browse()
        b.open("brackets")
        val s = b.wait("the folder") { it.loaded && it.folder == "brackets" }
        assertTrue(s.names().containsAll(odd))
        live()
        for (n in odd) assertEquals(n, Outcome.Done, controls.deleteFile("brackets/$n"))
        b.wait("they are gone") { st -> st.names().none { it in odd } }
    }

    @Test fun `hundreds of files`() = Rig().run {
        repeat(900) { printer.files += MockFile("many_%04d.gcode".format(it), size = it.toLong(), modified = 1.0 + it) }
        val b = browse()
        assertEquals(905, b.wait("all of them") { it.loaded }.files.size)
        b.sort(FileSort.Name)
        assertEquals("bracket_v4.gcode", b.wait("the order") { it.sort == FileSort.Name }.files[0].name)
        b.search("many_08")
        assertEquals(100, b.wait("the matches") { it.loaded && it.searching }.files.size)
    }

    @Test fun `the way back works after many folders`() = Rig().run {
        val many = (1..15).map { "part %02d".format(it) }
        printer.folders += many
        val b = browse()
        val root = b.wait("the root") { it.loaded }.names()
        for (f in many) { b.open(f); b.wait(f) { it.loaded && it.folder == f } }
        b.up()
        assertEquals(root, b.wait("the root again") { it.loaded && it.folder == "" }.names())
        b.open(many[0])
        b.wait("the first one again") { it.loaded && it.folder == many[0] }
    }

    @Test fun `a folder that is gone says so, and a retry can succeed`() = Rig().run {
        val b = browse()
        b.open("missing")
        val s = b.wait("the error") { it.error != null }
        assertFalse(s.loaded)
        assertTrue(s.error!!, "does not exist" in s.error)
        printer.folders += "missing"
        b.again()
        assertNull(b.wait("the folder") { it.loaded }.error)
        printer.folders -= "missing"
        mock.broadcast("notify_filelist_changed", JsonArray(emptyList()))
        assertFalse("no old contents once it is deleted", b.wait("the error again") { it.error != null }.loaded)
    }

    @Test fun `after a lost connection the list is read again`() = Rig().run {
        val b = browse()
        b.wait("the list") { it.loaded }
        mock.down()
        until("the drop") { !it.online }
        printer.files += MockFile("meanwhile.gcode")
        mock.up()
        session.retryNow()
        b.wait("the new file") { "meanwhile.gcode" in it.names() }
        b.forget()
        assertFalse("another printer starts empty", b.wait("the reset") { !it.loaded }.loaded)
        b.wait("the list again") { it.loaded }
    }
}
