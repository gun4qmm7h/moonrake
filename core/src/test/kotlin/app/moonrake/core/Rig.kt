package app.moonrake.core

import app.moonrake.core.alerts.OwnAct
import app.moonrake.core.control.Controls
import app.moonrake.core.level.LevelGuide
import app.moonrake.core.mock.Safe
import app.moonrake.core.net.Endpoint
import app.moonrake.core.rpc.Http
import app.moonrake.core.rpc.OkHttpConnector
import app.moonrake.core.session.Backoff
import app.moonrake.core.session.PrinterSession
import app.moonrake.core.session.SessionEvent
import app.moonrake.core.session.SessionState
import app.moonrake.core.session.Timings
import app.moonrake.mock.MockMoonraker
import app.moonrake.mock.MockPrinter
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList

/** The real client code against the mock server on this machine, sped up. */
class Rig(pace: Double = 200.0, tickMs: Long = 20, apiKey: String? = null, key: String? = null, start: Boolean = true) : AutoCloseable {
    val printer = MockPrinter(pace, tickMs)
    val mock = MockMoonraker(printer, apiKey = apiKey).start()
    val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    val now = { System.nanoTime() / 1_000_000 }
    val endpoint = Safe.endpoint(mock.port)
    val client = Http.client(connectMs = 1_000, readMs = 3_000)
    val connector = OkHttpConnector(client)
    val session = PrinterSession(connector, scope, FAST, Backoff { 0.5 }, now = now)
    val own = ConcurrentHashMap<OwnAct, Long>()
    val controls = Controls(session, scope, now) { own[it] = System.currentTimeMillis() }
    val guide = LevelGuide(session, controls, scope, now)
    val console = CopyOnWriteArrayList<String>()
    val hold = if (start) session.hold() else null

    init {
        scope.launch { session.events.collect { if (it is SessionEvent.Console) console += (if (it.sent) "> " else "") + it.text } }
        if (start) session.connectTo(endpoint, key)
    }

    val state: SessionState get() = session.state.value

    fun run(block: suspend Rig.() -> Unit) = use { runBlocking { withTimeout(25_000) { block() } } }

    suspend fun until(what: String = "state", test: (SessionState) -> Boolean): SessionState = try {
        withTimeout(8_000) { session.state.first { test(it) } }
    } catch (_: kotlinx.coroutines.TimeoutCancellationException) {
        throw AssertionError("Timed out waiting for $what. Last state: ${state.copy(info = null, status = null)}, print ${state.status?.print}")
    }

    suspend fun eventually(what: String, test: () -> Boolean) {
        repeat(400) { if (test()) return; delay(20) }
        throw AssertionError("Timed out waiting until $what")
    }

    suspend fun live() = until("a live connection") { it.live }

    /** Another client, such as Mainsail, starts a print. Klipper gets to it once it is through with what it is doing. */
    fun startElsewhere(path: String) = printer.script("SDCARD_PRINT_FILE FILENAME=\"$path\"") {}

    /** How many scripts this app has sent, whether or not Klipper has got to them yet. */
    val scripts: Int get() = mock.called("printer.gcode.script")

    /** Requests that change something. A test that expects none looks here. */
    val changes: List<String>
        get() = mock.calls.map { it.method }.filter { it.startsWith("printer.print") || it.startsWith("printer.gcode.script") || it == "printer.emergency_stop" || it.endsWith("restart") || it.endsWith("delete_file") }

    override fun close() { hold?.close(); scope.cancel(); mock.close() }

    companion object {
        val FAST = Timings(quiet = 300, probe = 400, fresh = 200, controlProbe = 300, call = 3_000, klippyPoll = 100, linger = 100, stable = 400, stop = 500)
    }
}
