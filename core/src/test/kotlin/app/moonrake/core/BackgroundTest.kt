package app.moonrake.core

import app.moonrake.core.alerts.AlertKind
import app.moonrake.core.alerts.AlertMemory
import app.moonrake.core.alerts.Follower
import app.moonrake.core.alerts.KlippyState
import app.moonrake.core.alerts.MemoryStore
import app.moonrake.core.rpc.LinkError
import app.moonrake.core.session.HttpRefused
import app.moonrake.core.session.MoonHttp
import app.moonrake.core.session.QuietWatch
import app.moonrake.core.session.Target
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.IOException
import java.util.concurrent.atomic.AtomicInteger

/** The background side: single requests and the silent line, without the app's main connection. */
class BackgroundTest {
    private class Store : MemoryStore {
        var memory = AlertMemory()
        override suspend fun load() = memory
        override suspend fun save(memory: AlertMemory) { this.memory = memory }
    }

    private val store = Store()
    private fun Rig.target(key: String? = null) = Target(endpoint, key)
    private fun Rig.follower() = Follower(MoonHttp(target(), client), store, { own.toMap() })

    @Test fun `one look tells state, progress and time left`() = Rig(start = false, pace = 5.0).run {
        val f = follower()
        val idle = f.look()
        assertEquals(KlippyState.Ready, idle.klippy)
        assertNull(idle.watching)
        printer.printing("bracket_v4.gcode", 0.4)
        val l = f.look()
        assertEquals(0.4, l.progress!!.fraction, 0.01)
        assertTrue(l.progress!!.remaining!! > 0)
        assertEquals("bracket_v4.gcode", l.watching!!.file)
        assertEquals("the history id is known from the start", "000060", l.watching.id)
        assertTrue(l.alerts.isEmpty())
        assertEquals("read only", emptyList<String>(), changes)
        assertEquals("no lasting connection", 0, mock.sockets + mock.bridges)
    }

    @Test fun `finished, seen by two watchers, raises one alert`() = Rig(start = false, pace = 5.0).run {
        printer.printing("bracket_v4.gcode", 0.4)
        val service = follower()
        val worker = follower()
        service.look()
        printer.finishNow()
        val alerts = service.look().alerts + worker.look(discover = true).alerts + service.look().alerts
        assertEquals(listOf(AlertKind.Finished), alerts.map { it.kind })
    }

    @Test fun `an unreachable printer raises nothing and loses nothing`() = Rig(start = false, pace = 5.0).run {
        printer.printing("bracket_v4.gcode", 0.4)
        val f = follower()
        f.look()
        val before = store.memory
        mock.down()
        repeat(3) { try { f.look(); fail() } catch (_: IOException) { } }
        assertEquals(before, store.memory)
        printer.finishNow()
        mock.up()
        assertEquals("caught up after the outage", listOf(AlertKind.Finished), f.look().alerts.map { it.kind })
    }

    @Test fun `the outcome is found in the history after a Klipper restart`() = Rig(start = false, pace = 50.0).run {
        printer.printing("bracket_v4.gcode", 0.4)
        val f = follower()
        f.look()
        printer.finishNow()
        printer.restart(0.5)
        val away = f.look()
        assertTrue(away.alerts.isEmpty())
        eventually("Klipper is back") { printer.klippy == "ready" }
        assertEquals(listOf(AlertKind.Finished), f.look().alerts.map { it.kind })
    }

    @Test fun `shutdown during a print`() = Rig(start = false, pace = 5.0).run {
        printer.printing("bracket_v4.gcode", 0.4)
        val f = follower()
        f.look()
        printer.shutdown("Heater extruder not heating at expected rate")
        val l = f.look()
        assertEquals(KlippyState.Shutdown, l.klippy)
        assertEquals(listOf(AlertKind.Failed), l.alerts.map { it.kind })
        assertTrue(l.alerts[0].text, "Heater extruder not heating" in l.alerts[0].text)
        assertTrue(f.look().alerts.isEmpty())
    }

    @Test fun `a runout, then the printer pausing itself`() = Rig(start = false, pace = 5.0).run {
        printer.printing("bracket_v4.gcode", 0.4)
        val f = follower()
        f.look()
        printer.filamentDetected = false
        assertEquals(listOf(AlertKind.Runout), f.look().alerts.map { it.kind })
        printer.pauseNow()
        assertEquals(listOf(AlertKind.Paused), f.look().alerts.map { it.kind })
    }

    @Test fun `the silent line rings on changes only`() = Rig(start = false, pace = 5.0).run {
        printer.printing("bracket_v4.gcode", 0.2)
        val rings = AtomicInteger()
        val job = scope.launch { QuietWatch(connector, target()).run({ rings.incrementAndGet() }) }
        eventually("the first ring") { rings.get() == 1 }
        delay(1_500)
        assertEquals("a print in progress makes no noise", 1, rings.get())
        assertEquals(0, mock.pushesToBridges.get())
        printer.pauseNow()
        eventually("the pause rings") { rings.get() == 2 }
        printer.filamentDetected = false
        eventually("the sensor rings") { rings.get() == 3 }
        job.cancelAndJoin()
        eventually("the line is closed") { mock.bridges == 0 }
        assertEquals("only reads", setOf("bridge:objects/list", "bridge:objects/subscribe"), mock.calls.map { it.method }.toSet())
    }

    @Test fun `the silent line ends with Klipper, with the network and with a wrong key`() = Rig(start = false, pace = 5.0).run {
        suspend fun ended(drop: () -> Unit): LinkError {
            val r = scope.async { QuietWatch(connector, target()).run({}) }
            eventually("a line") { mock.bridges == 1 }
            delay(100)
            drop()
            return withTimeout(5_000) { r.await() }
        }
        assertEquals(LinkError.Closed, ended { mock.drop() })
        assertEquals(LinkError.Closed, ended { printer.restart(0.2) })
        eventually("Klipper is back") { printer.klippy == "ready" }
        mock.apiKey = "secret"
        assertEquals(LinkError.Unauthorized, QuietWatch(connector, target()).run({}))
        mock.apiKey = null
        mock.down()
        assertEquals(LinkError.Refused, QuietWatch(connector, target()).run({}))
    }

    @Test fun `the silent line can tell whether it is still alive`() = Rig(start = false).run {
        var alive: (suspend () -> Boolean)? = null
        val job = scope.launch { QuietWatch(connector, target()).run({}, { alive = it }) }
        eventually("ready") { alive != null }
        assertTrue(alive!!())
        mock.muted = true
        val r = scope.async { alive() }
        assertFalse(withTimeout(8_000) { r.await() })
        job.cancelAndJoin()
    }

    @Test fun `HTTP errors carry their meaning`() = Rig(start = false, apiKey = "k").run {
        try { MoonHttp(target(), client).look(); fail() } catch (e: HttpRefused) { assertEquals(401, e.code) }
        assertEquals(KlippyState.Ready, MoonHttp(target("k"), client).look().klippy)
        assertNull(MoonHttp(target("k"), client).metadata("old_test.gcode"))
    }
}
