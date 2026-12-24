package app.moonrake.core

import app.moonrake.core.control.Caution
import app.moonrake.core.control.Commands
import app.moonrake.core.level.LevelFailures
import app.moonrake.core.level.LevelGuide
import app.moonrake.core.level.LevelStep
import app.moonrake.core.macros.Macro
import app.moonrake.core.macros.MacroParam
import app.moonrake.core.model.ExcludeObjects
import app.moonrake.core.model.GcodeMove
import app.moonrake.core.model.PrintState
import app.moonrake.core.model.PrinterInfo
import app.moonrake.core.model.StatusTree
import app.moonrake.core.rpc.Connector
import app.moonrake.core.rpc.LinkError
import app.moonrake.core.rpc.LiveSocket
import app.moonrake.core.rpc.RpcException
import app.moonrake.core.session.Backoff
import app.moonrake.core.session.Link
import app.moonrake.core.session.PrinterSession
import app.moonrake.core.session.SessionState
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import okhttp3.HttpUrl
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.regex.PatternSyntaxException

/** Mistakes in the app itself. Each may cost the detail it concerns, but neither the connection for good nor the app. */
class FaultsTest {
    private val noted = CopyOnWriteArrayList<String>()
    private val faults = Faults { what, cause -> noted += "$what: ${cause.root}" }

    /** What Android raised over a pattern it did not take. */
    private fun refused() = ExceptionInInitializerError(PatternSyntaxException("Syntax error", """\{%.*?%}""", 8))

    @Test fun `errors are taken in like exceptions, cancelling is neither`() {
        assertEquals("instead", faults.sparing("try", { "instead" }) { throw refused() })
        assertEquals("instead", faults.sparing("try", { "instead" }) { error("no") })
        assertEquals(listOf("try: PatternSyntaxException", "try: IllegalStateException"), noted)
        assertThrows(CancellationException::class.java) { faults.sparing("try", { }) { throw CancellationException("stop") } }
        assertThrows(CancellationException::class.java) { faults.reading("try") { throw CancellationException("stop") } }
        assertThrows(RpcException.NotUnderstood::class.java) { faults.reading("read") { throw refused() } }
        assertEquals("read: PatternSyntaxException", noted.last())
        assertThrows("an ordinary failure stays one", RpcException.NotSent::class.java) { faults.reading("read") { throw RpcException.NotSent() } }
        assertEquals(3, noted.size)
    }

    /** Too long for the pattern engine of this machine, which runs out of stack over it. That is an error too. */
    private val odd = "{params.A" + "|int".repeat(50_000) + "}"

    @Test fun `a macro that cannot be read is listed all the same, and trusted less`() {
        fun gcode(s: String) = JsonObject(mapOf("gcode" to JsonPrimitive(s)))
        val settings = JsonObject(mapOf("gcode_macro odd" to gcode(odd), "gcode_macro load" to gcode("M109 S{params.TEMP|default(200)}")))
        val info = PrinterInfo.read(listOf("gcode_macro ODD", "gcode_macro LOAD", "extruder"), settings, mapOf("ODD" to "Something odd"), faults)
        assertEquals(Macro("ODD", "Something odd", emptyList(), unread = true), info.macro("ODD"))
        assertEquals(listOf(MacroParam("TEMP", "200")), info.macro("LOAD")!!.params)
        assertFalse(info.macro("LOAD")!!.unread)
        assertEquals("it might move", Caution.Moves, Commands.caution("ODD", PrintState.Standby, info))
        assertEquals(Caution.None, Commands.caution("LOAD", PrintState.Standby, info))
        assertEquals(listOf("read the macro ODD: StackOverflowError"), noted)
    }

    /** A list that cannot be looked at. */
    private val broken = JsonArray(object : AbstractList<JsonElement>() {
        override val size = 1
        override fun get(index: Int): JsonElement = throw NoClassDefFoundError("test")
    })

    private fun part(name: String, field: String) = JsonObject(mapOf(name to JsonObject(mapOf(field to broken))))

    @Test fun `a part of the status that cannot be read is left out, the rest stays`() {
        val t = StatusTree(faults)
        t.reset(
            json(
                """{"print_stats":{"state":"printing"},"fan":{"speed":0.5},"bed_mesh":{"profile_name":"default","probed_matrix":[[1,2],[3,4]]},"motion_report":{"live_position":[1,2,3,4]},
                "gcode_move":{"speed_factor":1,"gcode_position":[1,2,3,4]},"exclude_object":{"objects":[{"name":"A"}]}}""",
            ),
        )
        for ((name, field) in listOf("bed_mesh" to "probed_matrix", "motion_report" to "live_position", "gcode_move" to "gcode_position", "exclude_object" to "objects")) t.merge(part(name, field))
        val s = t.status
        assertFalse("an old mesh does not pass for the current one", s.mesh.loaded)
        assertTrue(s.livePosition.isEmpty())
        assertEquals(GcodeMove(), s.move)
        assertEquals(ExcludeObjects(), s.exclude)
        assertEquals(0.5, s.fan!!, 0.0)
        assertEquals(PrintState.Printing, s.print.state)
        assertEquals("read the printer's bed_mesh: NoClassDefFoundError", noted.first())
        assertEquals(4, noted.size)
        assertTrue("it comes back once it can be read", t.merge(json("""{"bed_mesh":{"probed_matrix":[[1,2],[3,4]]}}""")).mesh.loaded)
    }

    @Test fun `without a part that the rules rest on there is no status, rather than a guess`() {
        assertThrows(NoClassDefFoundError::class.java) { StatusTree(faults).reset(part("toolhead", "position")) }
    }

    private suspend fun PrinterSession.until(test: (SessionState) -> Boolean) = withTimeout(8_000) { state.first(test) }

    @Test fun `an error while connecting is shown, and it keeps trying`() = Rig(start = false).run {
        val left = AtomicInteger(2)
        val real = connector
        val sometimes = object : Connector by real {
            override suspend fun open(url: HttpUrl, apiKey: String?, onText: (String) -> Unit, onClosed: (LinkError) -> Unit): LiveSocket =
                if (left.getAndDecrement() > 0) throw refused() else real.open(url, apiKey, onText, onClosed)
        }
        val s = PrinterSession(sometimes, scope, Rig.FAST, Backoff { 0.0 }, now = now, faults = faults)
        val hold = s.hold()
        s.connectTo(endpoint, null)
        val waiting = s.until { it.link is Link.Waiting }.link as Link.Waiting
        assertEquals(LinkError.Other, waiting.error)
        assertEquals("PatternSyntaxException", waiting.fault)
        s.retryNow()
        s.until { it.live }
        assertEquals("use the connection: PatternSyntaxException", noted.first())
        hold.close()
    }

    /** The session looks at its clock on the network's thread as well as on its own, so a clock that fails now and then reaches both. */
    @Test fun `an error in the middle takes the values off the screen, and it connects again`() = Rig(start = false).run {
        val fail = AtomicBoolean()
        val clock = { if (fail.compareAndSet(true, false)) throw NoClassDefFoundError("test") else now() }
        val s = PrinterSession(connector, scope, Rig.FAST, Backoff { 0.0 }, now = clock, faults = faults)
        val hold = s.hold()
        s.connectTo(endpoint, null)
        repeat(6) {
            s.until { it.live }
            fail.set(true)
            val after = s.until { it.link is Link.Waiting }
            assertEquals("NoClassDefFoundError", (after.link as Link.Waiting).fault)
            assertNull(after.status)
            s.retryNow()
        }
        s.until { it.live }
        hold.close()
    }

    @Test fun `a printer with a macro like that connects as usual`() = Rig(start = false).run {
        mock.canned["printer.objects.list"] = mapOf("objects" to printer.objectNames() + "gcode_macro ODD")
        mock.canned["printer.objects.query"] = mapOf("status" to mapOf("configfile" to mapOf("settings" to mapOf("extruder" to mapOf("max_temp" to 260), "gcode_macro odd" to mapOf("gcode" to odd)))))
        val s = PrinterSession(connector, scope, Rig.FAST, Backoff { 0.0 }, now = now, faults = faults)
        val hold = s.hold()
        s.connectTo(endpoint, null)
        val info = s.until { it.live }.info!!
        assertTrue(info.macro("ODD")!!.unread)
        assertTrue(info.macros.size > 10)
        assertEquals(260.0, info.nozzleMax!!, 0.0)
        assertEquals(listOf("read the macro ODD: StackOverflowError"), noted)
        hold.close()
    }

    @Test fun `an error while measuring is said, and the next measurement works`() = Rig().run {
        live()
        val fail = AtomicBoolean(true)
        val guide = LevelGuide(session, controls, scope) { if (fail.getAndSet(false)) throw NoClassDefFoundError("test") else now() }
        guide.measure()
        assertEquals(LevelStep.Failed(LevelFailures.mistake), withTimeout(20_000) { guide.state.first { it.step is LevelStep.Failed || it.step == LevelStep.Results } }.step)
        until("an idle printer") { it.live && it.status?.busy == false }
        guide.measure()
        withTimeout(20_000) { guide.state.first { it.step == LevelStep.Results } }
    }
}
