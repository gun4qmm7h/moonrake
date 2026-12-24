package app.moonrake.core

import app.moonrake.core.console.Completion
import app.moonrake.core.console.ConsoleFeed
import app.moonrake.core.console.ConsoleLine
import app.moonrake.core.console.ConsoleState
import app.moonrake.core.macros.Macro
import app.moonrake.core.macros.MacroParam
import app.moonrake.core.model.PrinterInfo
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ConsoleFeedTest {
    private suspend fun ConsoleFeed.wait(what: String, test: (ConsoleState) -> Boolean): ConsoleState =
        withTimeoutOrNull(5_000) { state.first(test) } ?: throw AssertionError("Timed out waiting for $what. Last lines: ${state.value.lines.takeLast(5).map { it.text }}")

    private fun ConsoleState.texts() = lines.map { it.text }

    @Test fun `earlier lines come from the store, later ones live`() = Rig().run {
        live()
        controls.console("M118 before")
        val feed = ConsoleFeed(session, scope)
        delay(100)
        assertEquals("not read until somebody looks", 0, mock.called("server.gcode_store"))
        scope.launch { feed.follow() }
        assertEquals(listOf("M118 before", "echo: before"), feed.wait("the store") { it.loaded }.texts())
        controls.console("M118 after")
        controls.console("G1 X10")
        val s = feed.wait("the error") { st -> st.lines.any { it.kind == ConsoleLine.Kind.Error } }
        assertEquals(listOf("M118 before", "echo: before", "M118 after", "echo: after", "G1 X10"), s.texts().take(5))
        assertEquals(listOf(ConsoleLine.Kind.Sent, ConsoleLine.Kind.Output, ConsoleLine.Kind.Sent, ConsoleLine.Kind.Output, ConsoleLine.Kind.Sent, ConsoleLine.Kind.Error), s.lines.map { it.kind })
        assertEquals(listOf("G1 X10", "M118 after", "M118 before"), s.recent)
    }

    @Test fun `reading the store in the middle of a flood neither repeats nor loses a line`() = Rig().run {
        val feed = ConsoleFeed(session, scope)
        live()
        val follow = scope.launch { feed.follow() }
        feed.wait("the store") { it.loaded }
        val flood = scope.launch { repeat(400) { printer.script("M118 $it") { }; if (it % 8 == 0) delay(1) } }
        repeat(12) { feed.again(); session.readConsole(1_000); delay(4) }
        flood.join()
        val s = feed.wait("the last line") { it.texts().lastOrNull() == "echo: 399" }
        val echoes = s.texts().filter { it.startsWith("echo: ") }
        assertEquals((400 - echoes.size until 400).map { "echo: $it" }, echoes)
        assertEquals("the same line never shows twice", s.lines.size, s.lines.map { it.id }.toSet().size)
        follow.cancel()
    }

    @Test fun `lines missed during a dropped connection are filled in`() = Rig().run {
        val feed = ConsoleFeed(session, scope)
        scope.launch { feed.follow() }
        live()
        feed.wait("the store") { it.loaded }
        mock.down()
        until("the drop") { !it.online }
        printer.script("M118 meanwhile") { }
        delay(50)
        mock.up()
        session.retryNow()
        feed.wait("the missed line") { "echo: meanwhile" in it.texts() }
    }

    @Test fun `temperatures can be hidden and shown again`() = Rig().run {
        live()
        val feed = ConsoleFeed(session, scope)
        feed.skipTemperatures(true)
        scope.launch { feed.follow() }
        repeat(3) { printer.script("M105") { } }
        controls.console("M118 done")
        val s = feed.wait("the lines") { st -> "echo: done" in st.texts() && st.loaded }
        assertTrue("${s.texts()}", s.lines.none { it.kind == ConsoleLine.Kind.Output && it.text.startsWith("B:") })
        feed.skipTemperatures(false)
        feed.wait("the temperatures") { st -> st.texts().count { it.startsWith("B:") } == 3 }
    }

    @Test fun `whoever is reading keeps their place when the store is read again`() = Rig().run {
        val feed = ConsoleFeed(session, scope)
        live()
        repeat(20) { controls.console("M118 $it") }
        val before = feed.wait("the lines") { it.lines.size == 40 }.lines
        printer.script("M118 from elsewhere") { }
        feed.wait("one more") { it.lines.size == 41 }
        scope.launch { feed.follow() }
        val s = feed.wait("the store") { it.loaded }
        // The command from elsewhere is only in the store.
        assertEquals(before.map { it.id to it.text }, s.lines.take(40).map { it.id to it.text })
        mock.down()
        until("the drop") { !it.online }
        printer.script("M118 meanwhile") { }
        delay(50)
        mock.up()
        session.retryNow()
        val after = feed.wait("the missed line") { "echo: meanwhile" in it.texts() }.lines
        assertEquals(before.map { it.id to it.text }, after.take(40).map { it.id to it.text })
        assertEquals("newer lines have higher numbers", after.map { it.id }.sorted().distinct(), after.map { it.id })
    }

    @Test fun `an M105 gets its answer although temperatures are hidden`() = Rig().run {
        val feed = ConsoleFeed(session, scope)
        feed.skipTemperatures(true)
        live()
        printer.script("M105") { }
        controls.console("M105")
        printer.script("M105\nM118 end") { }
        val s = feed.wait("the end") { "echo: end" in it.texts() }
        assertEquals(1, s.texts().count { it.startsWith("B:") })
        assertEquals("M105", s.texts()[0])
    }

    @Test fun `the app can add an error of its own, and another printer starts empty`() = Rig().run {
        val feed = ConsoleFeed(session, scope)
        live()
        session.echo("G28")
        feed.wait("the command") { it.lines.isNotEmpty() }
        feed.note("Nothing was sent.")
        assertEquals(ConsoleLine(2, "Nothing was sent.", ConsoleLine.Kind.Error, null), feed.state.value.lines.last())
        feed.forget()
        assertEquals(ConsoleState(), feed.state.value)
    }

    @Test fun `a long print does not fill the memory`() = Rig().run {
        val feed = ConsoleFeed(session, scope)
        live()
        scope.launch { feed.follow() }
        feed.wait("the store") { it.loaded }
        repeat(1_500) { session.echo("line $it"); if (it % 100 == 0) delay(5) }
        val s = feed.wait("the last line") { it.texts().lastOrNull() == "line 1499" }
        assertEquals(500, s.lines.size)
        assertTrue(s.recent.size <= 40)
    }
}

class CompletionTest {
    private val info = PrinterInfo(
        commands = mapOf(
            "BED_MESH_CALIBRATE" to "Perform Mesh Bed Leveling", "BED_MESH_CLEAR" to "Clear the Mesh", "LOAD_FILAMENT" to "Heat and feed", "RESTART" to "Reload config file",
            "FIRMWARE_RESTART" to "Restart firmware", "ZPROBE" to "G-Code macro", "_HELPER" to "Internal",
        ),
        macros = listOf(Macro("LOAD_FILAMENT", "Heat and feed", listOf(MacroParam("TEMP", "200"), MacroParam("SPEED", null)))),
    )

    private fun lines(typed: String, recent: List<String> = emptyList()) = Completion.of(typed, info, recent).map { it.line }

    @Test fun `names that start the same come before names that contain it`() {
        assertEquals(listOf("RESTART ", "FIRMWARE_RESTART "), lines("rest"))
        assertEquals(listOf("BED_MESH_CALIBRATE ", "BED_MESH_CLEAR "), lines("bed"))
        assertEquals(listOf("BED_MESH_CALIBRATE ", "BED_MESH_CLEAR "), lines("mesh"))
        assertEquals("one letter is too little to look inside", listOf("LOAD_FILAMENT "), lines("l"))
        assertEquals("Perform Mesh Bed Leveling", Completion.of("bed", info, emptyList())[0].help)
        assertEquals("the placeholder says nothing", null, Completion.of("zp", info, emptyList())[0].help)
        assertEquals("nothing to add", emptyList<String>(), lines("ZPROBE"))
    }

    @Test fun `helpers appear only when asked for`() {
        assertEquals(emptyList<String>(), lines("help"))
        assertEquals(listOf("_HELPER "), lines("_"))
    }

    @Test fun `a macro's parameters follow its name`() {
        assertEquals(listOf("LOAD_FILAMENT TEMP=", "LOAD_FILAMENT SPEED="), lines("LOAD_FILAMENT "))
        assertEquals("Default 200", Completion.of("LOAD_FILAMENT ", info, emptyList())[0].help)
        assertEquals(listOf("load_filament SPEED="), lines("load_filament sp"))
        assertEquals("a value is being typed", emptyList<String>(), lines("LOAD_FILAMENT TEMP=2"))
        assertEquals("each only once", listOf("LOAD_FILAMENT TEMP=205 SPEED="), lines("LOAD_FILAMENT TEMP=205 "))
        assertEquals(emptyList<String>(), lines("UNKNOWN "))
    }

    @Test fun `earlier commands come first`() {
        val recent = listOf("G28", "LOAD_FILAMENT TEMP=205", "RESTART")
        assertEquals("an empty line offers the last ones", recent, lines("", recent))
        assertEquals(listOf("LOAD_FILAMENT TEMP=205", "LOAD_FILAMENT "), lines("lo", recent))
        assertEquals("not what is already typed", emptyList<String>(), lines("G28", recent))
        assertEquals("no double entries", listOf("RESTART", "FIRMWARE_RESTART "), lines("res", recent))
        assertTrue(Completion.of("lo", info, recent)[0].recent)
    }

    @Test fun `works without a connection`() = assertEquals(listOf("G28"), Completion.of("g", null, listOf("G28")).map { it.line })
}
