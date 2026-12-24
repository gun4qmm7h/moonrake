package app.moonrake.core.session

import app.moonrake.core.Faults
import app.moonrake.core.alerts.KlippyState
import app.moonrake.core.files.Files
import app.moonrake.core.model.PrintState
import app.moonrake.core.model.PrinterInfo
import app.moonrake.core.model.Status
import app.moonrake.core.model.StatusTree
import app.moonrake.core.model.arr
import app.moonrake.core.model.bool
import app.moonrake.core.model.obj
import app.moonrake.core.model.str
import app.moonrake.core.net.Endpoint
import app.moonrake.core.print.Progress
import app.moonrake.core.reading
import app.moonrake.core.root
import app.moonrake.core.rpc.Connector
import app.moonrake.core.rpc.LinkError
import app.moonrake.core.rpc.Notification
import app.moonrake.core.rpc.RpcClient
import app.moonrake.core.rpc.RpcException
import app.moonrake.core.rpc.LiveSocket
import app.moonrake.core.rpc.Wire
import app.moonrake.core.text.Format
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancelChildren
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.transformLatest
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import java.io.IOException
import java.util.concurrent.atomic.AtomicLong

/** Where to connect. */
data class Target(val endpoint: Endpoint, val apiKey: String?) {
    // Keeps the key out of logs and crash reports.
    override fun toString() = "Target(${endpoint.label})"
}

/**
 * The open app's connection to one printer. It exists only while somebody holds it, reconnects by itself, and reads
 * everything afresh after a reconnect or a Klipper restart. In the background [QuietWatch] takes over.
 *
 * Two promises the screens rely on:
 *  - [SessionState.status] is null whenever the values are not known to be current;
 *  - a control action is sent over a link that has just proved to be alive, or not at all. Nothing is kept to be sent later.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class PrinterSession(
    private val connector: Connector,
    private val scope: CoroutineScope,
    private val timings: Timings = Timings(),
    private val backoff: Backoff = Backoff(),
    private val clientName: String = "Moonrake",
    private val clientVersion: String = "1.0",
    /** Milliseconds that keep counting while the phone sleeps. On Android: SystemClock.elapsedRealtime(). */
    private val now: () -> Long = { System.nanoTime() / 1_000_000 },
    /** Told about mistakes in the code. None of them ends the session. */
    val faults: Faults = Faults.None,
) {
    private val _state = MutableStateFlow(SessionState())
    val state: StateFlow<SessionState> = _state.asStateFlow()

    private val _events = MutableSharedFlow<SessionEvent>(extraBufferCapacity = 256, onBufferOverflow = BufferOverflow.DROP_OLDEST)
    val events: SharedFlow<SessionEvent> = _events.asSharedFlow()

    private val target = MutableStateFlow<Target?>(null)
    private val holders = MutableStateFlow<Set<Hold>>(emptySet())
    private val kick = Channel<Unit>(Channel.CONFLATED)

    @Volatile private var open: Connection? = null
    private var openedAt: Long? = null

    init {
        val wanted = holders.map { it.isNotEmpty() }.distinctUntilChanged().transformLatest { needed ->
            if (!needed) delay(timings.linger)
            emit(needed)
        }
        scope.launch {
            combine(target, wanted) { t, w -> if (w) t else null }.distinctUntilChanged().collectLatest { t ->
                if (t == null) {
                    change { SessionState(lastSeen = it.lastSeen) }
                } else {
                    keepConnected(t)
                }
            }
        }
    }

    /** The only way the state changes, so that [SessionState.era] misses nothing. */
    private fun change(to: (SessionState) -> SessionState) = _state.update { to(it).after(it) }

    /** A claim on the connection. Release it with [close]. */
    inner class Hold internal constructor() : AutoCloseable {
        init { holders.update { it + this } }
        override fun close() = holders.update { it - this }
    }

    fun hold(): Hold = Hold()

    /** A different printer or key starts over with a clean state. */
    fun connectTo(endpoint: Endpoint?, apiKey: String?) {
        val t = endpoint?.let { Target(it, apiKey?.takeIf { k -> k.isNotBlank() }) }
        if (t == target.value) return
        change { SessionState(link = if (t == null) Link.Off else Link.Connecting) }
        target.value = t
    }

    val endpoint: Endpoint? get() = target.value?.endpoint
    val apiKey: String? get() = target.value?.apiKey

    /** Cuts the wait for the next attempt short, for example when Wi-Fi comes back. */
    fun retryNow() { kick.trySend(Unit) }

    /** Checks the link now instead of at the next quiet moment, for example after the phone slept. */
    fun checkNow() {
        val c = open ?: return retryNow()
        scope.launch { c.verify(timings.probe) }
    }

    private suspend fun keepConnected(t: Target) {
        var attempt = 0
        while (true) {
            change { SessionState(link = Link.Connecting, lastSeen = it.lastSeen) }
            openedAt = null
            var fault: String? = null
            val error = try {
                runConnection(t)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                // Even a mistake in this code must not end the reconnecting, or the last values would stay on the screen. Not
                // only exceptions: code that Android cannot load or set up fails with an error, which would end the app.
                faults.note("use the connection", e)
                fault = e.root
                LinkError.Other
            }
            // A link that held for a while earns a quick retry.
            if (openedAt?.let { now() - it >= timings.stable } == true) attempt = 0
            val wait = backoff.delay(attempt)
            attempt++
            while (kick.tryReceive().isSuccess) Unit
            change { SessionState(link = Link.Waiting(error, now() + wait, attempt, fault), lastSeen = it.lastSeen) }
            if (withTimeoutOrNull(wait) { kick.receive() } != null) attempt = attempt.coerceAtMost(2)
        }
    }

    private suspend fun runConnection(t: Target): LinkError {
        val c = Connection()
        try {
            val socket = connector.open(t.endpoint.websocket(), t.apiKey, c::onText) { c.ended.complete(it) }
            c.socket = socket
            open = c
            openedAt = now()
            return coroutineScope {
                launch { c.sync() }
                launch { c.watch() }
                val why = c.ended.await()
                coroutineContext.cancelChildren()
                why
            }
        } catch (e: IOException) {
            return LinkError.of(e)
        } finally {
            open = null
            c.shut()
        }
    }

    private inner class Connection : Wire {
        @Volatile var socket: LiveSocket? = null
        val rpc = RpcClient(this, ::onPush)
        val ended = CompletableDeferred<LinkError>()
        val resync = Channel<Unit>(Channel.CONFLATED)
        private val lastFrame = AtomicLong(now())
        private val tree = StatusTree(faults)
        private val since = now()
        @Volatile private var following = false
        private var metaJob: Job? = null
        /** The file whose metadata was asked for. */
        @Volatile private var metaFor: String? = null

        override fun send(text: String): Boolean = socket?.send(text) ?: false

        val quietFor: Long get() = now() - lastFrame.get()

        fun onText(text: String) = try {
            lastFrame.set(now())
            rpc.onFrame(text)
        } catch (e: Throwable) {
            // This is the network's thread, where nobody would hear of it. So the connection ends with it.
            ended.completeExceptionally(e)
            Unit
        }

        fun shut() {
            rpc.close()
            metaJob?.cancel()
            // After a clean end this says goodbye. After a failure it drops whatever was still under way.
            if (ended.isCompleted) socket?.abort() else socket?.close()
        }

        /** True when the printer answered. Otherwise the connection is given up at once. */
        suspend fun verify(timeout: Long): Boolean = try {
            rpc.call("server.info", timeoutMs = timeout)
            true
        } catch (_: RpcException.Refused) {
            true
        } catch (_: RpcException) {
            ended.complete(LinkError.Quiet)
            false
        }

        /** Notices a link that is open on paper only. */
        suspend fun watch() {
            while (true) {
                val left = timings.quiet - quietFor
                if (left <= 0) {
                    if (!verify(timings.probe)) return
                }
                delay(left.coerceIn(50, 1_000))
            }
        }

        /** Follows Klipper through starting, running, stopping and restarting. */
        suspend fun sync() {
            identify()
            while (true) {
                val ready = try {
                    refresh()
                } catch (e: RpcException.Refused) {
                    false // Klipper went away in the middle. Look again shortly.
                } catch (e: RpcException) {
                    ended.complete(LinkError.Quiet)
                    return
                }
                if (ready) resync.receive() else withTimeoutOrNull(timings.klippyPoll) { resync.receive() }
            }
        }

        private suspend fun identify() {
            try {
                rpc.call(
                    "server.connection.identify",
                    buildJsonObject {
                        put("client_name", clientName); put("version", clientVersion); put("type", "mobile"); put("url", "app.moonrake")
                    },
                    timings.call,
                )
            } catch (_: RpcException) {
                // Only a courtesy: it names this app in Moonraker's client list.
            }
        }

        private suspend fun refresh(): Boolean {
            val server = rpc.call("server.info", timeoutMs = timings.call).obj()
            val connected = server?.bool("klippy_connected") ?: false
            val k = if (connected) KlippyState.of(server?.str("klippy_state")) else KlippyState.Disconnected
            if (k != KlippyState.Ready) {
                following = false
                // printer.info fails while Klipper is not running at all.
                val message = if (connected) {
                    try { rpc.call("printer.info", timeoutMs = timings.call).obj()?.str("state_message") } catch (_: RpcException.Refused) { null }
                } else null
                change { it.copy(link = Link.Online(since), klippy = k, klippyMessage = message?.trim().orEmpty(), status = null, job = null) }
                return false
            }
            if (following) return true
            // The metadata went with the old status. The same print may still be running, so the name alone would not bring it back.
            metaFor = null
            change { it.copy(link = Link.Online(since), klippyMessage = "") }
            val objects = rpc.call("printer.objects.list", timeoutMs = timings.call).obj()?.arr("objects").orEmpty().mapNotNull { (it as? JsonPrimitive)?.content }
            val info = readInfo(objects)
            rpc.call("printer.objects.subscribe", buildJsonObject { put("objects", wanted(objects)) }, timings.call) { result ->
                // On the reader thread, before any later update.
                val status = tree.reset(result.obj()?.obj("status") ?: JsonObject(emptyMap()))
                following = true
                change { it.copy(link = Link.Online(since), klippy = KlippyState.Ready, klippyMessage = "", info = info, status = status, lastSeen = seen(it, status)) }
            }
            _events.tryEmit(SessionEvent.Synced)
            afterStatus()
            return true
        }

        private suspend fun readInfo(objects: List<String>): PrinterInfo {
            val settings = rpc.call(
                "printer.objects.query",
                buildJsonObject { put("objects", buildJsonObject { put("configfile", JsonArray(listOf(JsonPrimitive("settings")))) }) },
                timings.call,
            ).obj()?.obj("status")?.obj("configfile")?.obj("settings") ?: JsonObject(emptyMap())
            val help = try {
                rpc.call("printer.gcode.help", timeoutMs = timings.call).obj().orEmpty().mapValues { (it.value as? JsonPrimitive)?.content.orEmpty() }
            } catch (_: RpcException.Refused) {
                emptyMap()
            }
            return PrinterInfo.read(objects, settings, help, faults)
        }

        private fun onPush(n: Notification) {
            when (n.method) {
                "notify_status_update" -> {
                    val diff = n.params.firstOrNull().obj() ?: return
                    if (!following) return
                    val s = tree.merge(diff)
                    if (s.webhooksState != null && s.webhooksState != "ready") return stopped(KlippyState.of(s.webhooksState), s.webhooksMessage)
                    change { it.copy(status = s, lastSeen = seen(it, s)) }
                    afterStatus()
                }
                "notify_gcode_response" -> (n.params.firstOrNull() as? JsonPrimitive)?.content?.let { _events.tryEmit(SessionEvent.Console(it, false)) }
                "notify_klippy_ready" -> { following = false; resync.trySend(Unit) }
                "notify_klippy_shutdown" -> stopped(KlippyState.Shutdown, null)
                "notify_klippy_disconnected" -> stopped(KlippyState.Disconnected, null)
                "notify_filelist_changed" -> _events.tryEmit(SessionEvent.FilesChanged)
                "notify_history_changed" -> _events.tryEmit(SessionEvent.HistoryChanged)
                "notify_webcams_changed" -> _events.tryEmit(SessionEvent.WebcamsChanged)
            }
        }

        private fun stopped(k: KlippyState, message: String?) {
            following = false
            change { it.copy(klippy = k, klippyMessage = message?.trim().orEmpty(), status = null, job = null) }
            resync.trySend(Unit)
        }

        private fun seen(st: SessionState, s: Status): LastSeen? =
            if (!s.print.state.active) null
            else LastSeen(s.print.filename, Format.progress(Progress.fraction(s, st.job), false), s.print.state == PrintState.Printing, now())

        /** Fetches metadata when another file is loaded. */
        private fun afterStatus() {
            val file = tree.status.print.filename
            if (file == metaFor) return
            metaFor = file
            metaJob?.cancel()
            change { if (it.job != null && it.job.path != file) it.copy(job = null) else it }
            if (file.isEmpty()) return
            metaJob = scope.launch {
                val meta = try {
                    faults.reading("read the slicer's data") { rpc.call("server.files.metadata", buildJsonObject { put("filename", file) }, timings.call).obj()?.let { Files.meta(it, file) } }
                } catch (_: RpcException) {
                    null // Deleted or never scanned. Progress then falls back to the plain file position.
                }
                if (meta != null) change {
                    val s = it.status
                    // How much is printed counts from the first real move, which only the metadata tells. So what is remembered changes too.
                    if (s == null || s.print.filename != file) it else it.copy(job = meta).let { n -> n.copy(lastSeen = seen(n, s)) }
                }
            }
        }
    }

    private fun wanted(objects: List<String>): JsonObject {
        fun fields(vararg f: String) = JsonArray(f.map { JsonPrimitive(it) })
        val have = objects.toSet()
        val out = LinkedHashMap<String, JsonElement>()
        fun add(name: String, f: JsonElement) { if (name in have) out[name] = f }
        listOf("webhooks", "print_stats", "virtual_sdcard", "exclude_object", "bed_mesh", "screws_tilt_adjust").forEach { add(it, JsonNull) }
        add("toolhead", fields("homed_axes", "axis_minimum", "axis_maximum", "position", "extruder"))
        add("gcode_move", fields("speed_factor", "extrude_factor", "homing_origin", "gcode_position"))
        add("motion_report", fields("live_position"))
        add("fan", fields("speed"))
        add("idle_timeout", fields("state"))
        add("configfile", fields("save_config_pending", "save_config_pending_items"))
        for (o in objects) when {
            o == "heater_bed" || EXTRUDER.matches(o) -> add(o, fields("temperature", "target", "power", "can_extrude"))
            isFilamentSensor(o) -> add(o, fields("filament_detected", "enabled"))
        }
        return JsonObject(out)
    }

    /** For reading. Throws [RpcException]. */
    suspend fun call(method: String, params: JsonObject? = null, timeoutMs: Long = timings.call): JsonElement {
        val c = open ?: throw RpcException.NotSent()
        return c.rpc.call(method, params, timeoutMs)
    }

    /**
     * Reads the console lines that Moonraker has stored. They arrive as [SessionEvent.ConsoleStore], placed exactly
     * between the live lines they already include and those they do not. Throws [RpcException].
     */
    suspend fun readConsole(count: Int) {
        val c = open ?: throw RpcException.NotSent()
        c.rpc.call("server.gcode_store", buildJsonObject { put("count", count) }, timings.call) { _events.tryEmit(SessionEvent.ConsoleStore(it)) }
    }

    /** Reads a fresh set of status objects, whatever is currently followed. */
    suspend fun query(objects: JsonObject): JsonObject =
        call("printer.objects.query", buildJsonObject { put("objects", objects) }).obj()?.obj("status") ?: JsonObject(emptyMap())

    /**
     * For anything that changes the printer. Returns when the printer has answered, which for G-code means when it has
     * finished, or as soon as the link is lost.
     */
    suspend fun control(method: String, params: JsonObject? = null): Outcome {
        val c = open?.takeIf { state.value.online } ?: return Outcome.NotSent("Not connected. Nothing was sent.")
        if (c.quietFor > timings.fresh && !c.verify(timings.controlProbe)) return Outcome.NotSent("The printer is not answering. Nothing was sent.")
        return try {
            c.rpc.call(method, params, timeoutMs = null)
            Outcome.Done
        } catch (e: RpcException.Refused) {
            Outcome.Refused(e.message ?: "The printer refused.")
        } catch (e: RpcException.NotSent) {
            Outcome.NotSent("Not connected. Nothing was sent.")
        } catch (e: RpcException) {
            Outcome.Unsure("The connection dropped before the printer answered. Check the printer before trying again.")
        }
    }

    suspend fun gcode(script: String): Outcome = control("printer.gcode.script", buildJsonObject { put("script", script) })

    /** Shows a line in the console as typed. Moonraker does not echo commands back to the client that sent them. */
    fun echo(text: String) { _events.tryEmit(SessionEvent.Console(text, true)) }

    /**
     * Tries the open connection first and plain HTTP if that gives no answer within a few seconds. Repeating an
     * emergency stop does no harm, so unlike other actions it is worth sending twice.
     */
    suspend fun emergencyStop(): Outcome {
        val t = target.value ?: return Outcome.NotSent("No printer is set up.")
        val c = open
        var sent = false
        if (c != null) {
            try {
                c.rpc.call("printer.emergency_stop", timeoutMs = timings.stop)
                return Outcome.Done
            } catch (_: RpcException.NotSent) {
            } catch (_: RpcException) {
                sent = true
            }
        }
        val url = t.endpoint.http().newBuilder().addPathSegment("printer").addPathSegment("emergency_stop").build()
        val ok = try { connector.post(url, t.apiKey) } catch (e: CancellationException) { throw e } catch (_: Exception) { null }
        return when {
            ok == true -> Outcome.Done
            sent || ok == false -> Outcome.Unsure("The printer did not confirm the stop. If it is still moving or heating, switch off its power.")
            else -> Outcome.NotSent("The printer cannot be reached. Switch off its power.")
        }
    }

    companion object {
        private val EXTRUDER = Regex("extruder[0-9]*")
        fun isFilamentSensor(name: String) = name.startsWith("filament_switch_sensor ") || name.startsWith("filament_motion_sensor ")
    }
}
