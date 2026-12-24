package app.moonrake.core

import app.moonrake.core.alerts.KlippyState
import app.moonrake.core.mock.Safe
import app.moonrake.core.model.PrintState
import app.moonrake.core.net.Endpoint
import app.moonrake.core.rpc.Connector
import app.moonrake.core.rpc.LinkError
import app.moonrake.core.rpc.LiveSocket
import app.moonrake.core.session.Backoff
import app.moonrake.core.session.Link
import app.moonrake.core.session.Outcome
import app.moonrake.core.session.PrinterSession
import app.moonrake.core.session.SessionState
import app.moonrake.core.text.Format
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import okhttp3.HttpUrl
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger

class SessionTest {
    @Test fun `connects, reads the printer and follows it`() = Rig().run {
        val s = live()
        val info = s.info!!
        assertEquals(260.0, info.nozzleMax!!, 0.0)
        assertTrue(info.hasScrews && info.hasMesh && info.hasExclude)
        assertTrue("helpers stay hidden", info.macros.none { it.name.startsWith("_") } && info.macros.any { it.name == "LOAD_FILAMENT" })
        assertEquals(PrintState.Standby, s.status!!.print.state)
        printer.nozzleTarget = 200.0
        val hot = until("a warm nozzle") { (it.status?.nozzle?.temperature ?: 0.0) >= 199 }
        assertEquals(200.0, hot.status!!.nozzle!!.target!!, 0.0)
        assertTrue("reading only", changes.isEmpty())
    }

    @Test fun `slicer metadata arrives with a new print`() = Rig(pace = 5.0).run {
        live()
        printer.printing("bracket_v4.gcode", 0.4)
        val s = until("metadata") { it.job != null }
        assertEquals("bracket_v4.gcode", s.job!!.path)
        assertEquals(0.4, s.progress!!.fraction, 0.01)
        assertNotNull(s.progress!!.remaining)
        assertEquals(100, s.progress!!.layers)
    }

    /** The share printed counts from the first real move, and only the metadata tells where that is. */
    @Test fun `what is remembered agrees with what was shown, also right after the metadata came`() = Rig(start = false, tickMs = 60_000).run {
        printer.printing("bracket_v4.gcode", 0.45)
        val hold = session.hold()
        session.connectTo(endpoint, null)
        val s = until("metadata") { it.job != null }
        assertEquals(45, Format.progress(s.progress!!.fraction, false))
        assertEquals(45, s.lastSeen!!.percent)
        hold.close()
    }

    /** Moonraker can lose its line to Klipper while Klipper goes on printing. */
    @Test fun `the metadata is read again when Klipper was out of reach in the middle of a print`() = Rig(pace = 1.0).run {
        printer.printing("bracket_v4.gcode", 0.45)
        until("metadata") { it.job != null }
        assertEquals(1, mock.called("server.files.metadata"))
        mock.broadcast("notify_klippy_disconnected", null)
        eventually("it was asked for again") { mock.called("server.files.metadata") == 2 }
        until("the same print with its metadata") { it.live && it.job?.path == "bracket_v4.gcode" && it.progress?.layers == 100 }
    }

    @Test fun `after a drop nothing old is shown as live, and it comes back by itself`() = Rig(pace = 1.0).run {
        live()
        printer.printing("bracket_v4.gcode", 0.4)
        until("printing") { it.status?.print?.state == PrintState.Printing && it.lastSeen != null }
        val seen = CopyOnWriteArrayList<SessionState>()
        val watcher = scope.launch { session.state.collect { seen += it } }
        mock.drop()
        val lost = until("the drop") { !it.online }
        assertNull(lost.status)
        assertFalse(lost.live)
        assertEquals("only remembered, marked as such", "bracket_v4.gcode", lost.lastSeen!!.file)
        live()
        watcher.cancel()
        assertTrue("no state may be offline and still carry values", seen.none { !it.online && it.status != null })
    }

    @Test fun `a print is remembered from the first look at it, before anything has changed`() = Rig(start = false, tickMs = 60_000).run {
        printer.printing("bracket_v4.gcode", 0.4)
        val hold = session.hold()
        session.connectTo(endpoint, null)
        live()
        mock.down()
        val lost = until("the drop") { !it.online }
        assertEquals("bracket_v4.gcode", lost.lastSeen?.file)
        assertTrue("about 40, it depends on whether the slicer's metadata was there yet: ${lost.lastSeen}", lost.lastSeen!!.percent in 39..40)
        hold.close()
    }

    /** Without this, one mistake while hanging up would leave the last values on the screen for good. */
    @Test fun `trouble while hanging up does not end the reconnecting`() = runBlocking {
        val opened = AtomicInteger()
        val connector = object : Connector {
            override suspend fun open(url: HttpUrl, apiKey: String?, onText: (String) -> Unit, onClosed: (LinkError) -> Unit): LiveSocket {
                opened.incrementAndGet()
                onClosed(LinkError.Closed)
                return object : LiveSocket {
                    override fun send(text: String) = false
                    override fun close() = error("unexpected")
                    override fun abort() = error("unexpected")
                }
            }
            override suspend fun post(url: HttpUrl, apiKey: String?) = false
        }
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            val session = PrinterSession(connector, scope, Rig.FAST, Backoff { 0.0 })
            session.hold()
            session.connectTo(Endpoint("127.0.0.1", 1), null)
            withTimeout(5_000) { session.state.first { it.link is Link.Waiting } }
            assertNull(session.state.value.status)
            withTimeout(5_000) { while (opened.get() < 3) { session.retryNow(); delay(10) } }
        } finally {
            scope.cancel()
        }
    }

    @Test fun `a link that is dead on paper only is noticed`() = Rig().run {
        live()
        mock.muted = true
        val s = until("the silent link") { it.link is Link.Waiting }
        assertNull(s.status)
        assertEquals(LinkError.Quiet, (s.link as Link.Waiting).error)
        mock.muted = false
        live()
    }

    @Test fun `waits longer after each failed attempt, and retry cuts the wait short`() = Rig(start = false).run {
        mock.down()
        val hold = session.hold()
        session.connectTo(endpoint, null)
        val first = until("the first failure") { (it.link as? Link.Waiting)?.attempt == 1 }.link as Link.Waiting
        assertEquals(LinkError.Refused, first.error)
        val second = until("the second failure") { (it.link as? Link.Waiting)?.attempt == 2 }.link as Link.Waiting
        assertTrue("it waited before trying again", second.retryAt - first.retryAt >= 1_900)
        val began = now()
        session.retryNow()
        until("the third failure") { (it.link as? Link.Waiting)?.attempt == 3 }
        assertTrue("the two second wait was cut short", now() - began < 1_500)
        mock.up()
        session.retryNow()
        live()
        hold.close()
    }

    @Test fun `backoff grows to half a minute and no further`() {
        val b = Backoff { 0.5 }
        assertEquals(listOf(1_000L, 2_000L, 4_000L, 8_000L, 15_000L, 30_000L, 30_000L, 30_000L), (0..7).map { b.delay(it) })
        assertEquals(800L, Backoff { 0.0 }.delay(0))
        assertEquals(1_200L, Backoff { 1.0 }.delay(0))
    }

    @Test fun `Klipper shutting down and coming back`() = Rig(pace = 20.0).run {
        live()
        printer.shutdown("MCU 'mcu' shutdown: Timer too close")
        val s = until("the shutdown") { it.klippy == KlippyState.Shutdown && it.klippyMessage.isNotEmpty() }
        assertTrue("Moonraker itself is fine", s.online)
        assertNull(s.status)
        assertTrue(s.klippyMessage.startsWith("MCU 'mcu' shutdown: Timer too close"))
        assertTrue(controls.restart(firmware = true).ok)
        until("the restart") { it.klippy == KlippyState.Disconnected || it.live }
        val back = live()
        assertEquals("", back.klippyMessage)
        assertEquals(PrintState.Standby, back.status!!.print.state)
    }

    @Test fun `a config error is shown and cleared by a restart`() = Rig(pace = 50.0).run {
        live()
        printer.startupError = "Option 'pin' in section 'fan' must be specified"
        printer.restart()
        val s = until("the config error") { it.klippy == KlippyState.Error && it.klippyMessage.isNotEmpty() }
        assertEquals("Option 'pin' in section 'fan' must be specified", s.klippyMessage)
        printer.startupError = null
        printer.restart()
        live()
    }

    @Test fun `the API key is sent when there is one`() {
        Rig(apiKey = "secret", key = "secret").run { live() }
        Rig(apiKey = "secret", key = null).run {
            val s = until("the refusal") { it.link is Link.Waiting }
            assertEquals(LinkError.Unauthorized, (s.link as Link.Waiting).error)
        }
    }

    @Test fun `no connection is kept when nobody needs one`() = Rig(start = false).run {
        session.connectTo(endpoint, null)
        delay(300)
        assertEquals(0, mock.sockets)
        val hold = session.hold()
        live()
        assertEquals(1, mock.sockets)
        hold.close()
        until("the link to close") { it.link == Link.Off }
        eventually("the server sees it closed") { mock.sockets == 0 }
        assertNull(state.status)
    }

    @Test fun `a short absence keeps the connection`() = Rig(start = false).run {
        session.connectTo(endpoint, null)
        val a = session.hold()
        live()
        val before = mock.called("server.connection.identify")
        a.close()
        delay(30)
        val b = session.hold()
        delay(300)
        assertTrue(state.live)
        assertEquals("the same connection as before", before, mock.called("server.connection.identify"))
        b.close()
    }

    @Test fun `switching printers starts clean`() = Rig(pace = 1.0).run {
        live()
        printer.printing("bracket_v4.gcode", 0.4)
        until("printing") { it.lastSeen != null }
        Rig(start = false).use { other ->
            session.connectTo(Safe.endpoint(other.mock.port), null)
            assertNull(state.status)
            assertNull(state.lastSeen)
            assertEquals(PrintState.Standby, live().status!!.print.state)
        }
    }

    @Test fun `nothing is sent while offline, nor kept for later`() = Rig().run {
        live()
        mock.down()
        until("the drop") { !it.online }
        val outcomes = listOf(controls.pause(), controls.setHeater("extruder", 200.0), controls.home(), controls.startPrint("bracket_v4.gcode"), controls.console("G28"), session.gcode("G28"))
        assertTrue("$outcomes", outcomes.all { it is Outcome.NotSent })
        mock.up()
        session.retryNow()
        live()
        delay(300)
        assertEquals(emptyList<String>(), changes)
    }

    @Test fun `a command on a silently dead link is never delivered later`() = Rig().run {
        live()
        mock.muted = true
        delay(250)
        // The app still believes it is connected here. It has to find out before sending.
        val o = controls.setHeater("extruder", 200.0)
        assertTrue("$o", o is Outcome.NotSent)
        mock.muted = false
        live()
        delay(300)
        assertEquals(emptyList<String>(), changes)
    }

    @Test fun `a link that drops before the answer leaves the outcome open`() = Rig(pace = 10.0).run {
        live()
        coroutineScope {
            val o = async { controls.home() }
            eventually("G28 arrives") { printer.lines.contains("G28") }
            mock.drop()
            val r = withTimeout(5_000) { o.await() }
            assertTrue("$r", r is Outcome.Unsure)
        }
    }

    @Test fun `long G-code may take as long as it takes`() = Rig(pace = 4.0).run {
        live()
        val began = now()
        assertEquals(Outcome.Done, controls.home())
        assertTrue("homing took ${now() - began} ms", now() - began > 1_500)
        assertTrue(until("homed") { it.status!!.toolhead.allHomed }.live)
    }

    @Test fun `emergency stop works over the socket, over HTTP and says so when it cannot`() = Rig().run {
        live()
        assertEquals(Outcome.Done, controls.emergencyStop())
        assertEquals("shutdown", printer.klippy)
        controls.restart(true)
        live()

        // No websocket: plain HTTP still gets through.
        session.connectTo(null, null)
        until("off") { !it.online }
        val before = mock.called("printer.emergency_stop")
        val silent = app.moonrake.core.session.PrinterSession(connector, scope, Rig.FAST, now = now)
        silent.connectTo(endpoint, null)
        assertEquals(Outcome.Done, silent.emergencyStop())
        assertEquals(before + 1, mock.called("printer.emergency_stop"))
        assertTrue(mock.calls.last { it.method == "printer.emergency_stop" }.overHttp)

        mock.down()
        val o = silent.emergencyStop()
        assertTrue("$o", o is Outcome.NotSent && "Switch off its power" in o.message)
    }
}
