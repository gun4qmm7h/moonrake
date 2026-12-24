package app.moonrake.mock

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import mockwebserver3.Dispatcher
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import mockwebserver3.RecordedRequest
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okio.Buffer
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.TimeUnit
import javax.net.ServerSocketFactory

/** One request the server received, over the websocket or HTTP. */
data class MockCall(val method: String, val params: JsonObject, val overHttp: Boolean = false)

enum class MockCamera { Broken, Working }

/**
 * Speaks enough of Moonraker's API for the app: JSON-RPC over /websocket, Klipper's own API over /klippysocket, and
 * plain HTTP. It listens on this machine only unless [lan] is set.
 */
class MockMoonraker(
    val printer: MockPrinter = MockPrinter(),
    private val lan: Boolean = false,
    /** When set, requests without this X-Api-Key are refused with 401. */
    @Volatile var apiKey: String? = null,
) : AutoCloseable {
    private val json = Json
    val calls = CopyOnWriteArrayList<MockCall>()
    private val clients = CopyOnWriteArrayList<Client>()
    private val log = ArrayDeque<Map<String, Any?>>()
    private var server: MockWebServer? = null
    var port = 0; private set

    /** Keeps connections open but neither reads nor answers, like Wi-Fi that has silently gone. */
    @Volatile var muted = false
    @Volatile var camera = MockCamera.Broken

    /** Methods this Moonraker does not know, for example because a section is missing in its config. */
    @Volatile var missing: Set<String> = emptySet()

    /** Answers by method that replace the usual ones, for printers that are set up differently. */
    val canned = java.util.concurrent.ConcurrentHashMap<String, Any>()
    @Volatile private var ticks = 0

    val sockets: Int get() = clients.count { !it.bridge && !it.frozen }
    val bridges: Int get() = clients.count { it.bridge && !it.frozen }

    /** Frames pushed without being asked for, by kind of connection. */
    val pushesToBridges = java.util.concurrent.atomic.AtomicInteger()

    init {
        // In one piece, like the single-threaded original: a line is either in the store that a client reads or sent to it after that.
        printer.onResponse = { text -> synchronized(log) { log.addLast(entry(text, "response")); trim(); broadcast("notify_gcode_response", js(listOf(text))) } }
        printer.onKlippy = { k ->
            broadcast("notify_klippy_$k", null)
            // Klipper's socket closes with Klipper.
            if (k == "disconnected") clients.filter { it.bridge }.forEach { it.ws.close(1001, "Klippy Disconnected") }
            clients.filter { !it.bridge && k != "shutdown" }.forEach { it.wanted = null }
        }
        printer.onNotify = { m, p -> broadcast(m, p) }
        printer.onTick = ::push
    }

    private val accepted = CopyOnWriteArrayList<Socket>()

    /** Remembers accepted sockets, so that a lost network can be played by cutting them. */
    private val tracking = object : ServerSocketFactory() {
        override fun createServerSocket(): ServerSocket = object : ServerSocket() {
            override fun accept(): Socket = super.accept().also { s -> accepted.removeIf { it.isClosed }; accepted += s }
        }
        override fun createServerSocket(port: Int) = createServerSocket().apply { bind(InetSocketAddress(port)) }
        override fun createServerSocket(port: Int, backlog: Int) = createServerSocket().apply { bind(InetSocketAddress(port), backlog) }
        override fun createServerSocket(port: Int, backlog: Int, address: InetAddress?) = createServerSocket().apply { bind(InetSocketAddress(address, port), backlog) }
    }

    fun start(port: Int = 0): MockMoonraker {
        val s = MockWebServer()
        s.serverSocketFactory = tracking
        s.dispatcher = object : Dispatcher() { override fun dispatch(request: RecordedRequest): MockResponse = answer(request) }
        s.start(if (lan) InetAddress.getByName("0.0.0.0") else InetAddress.getLoopbackAddress(), port)
        server = s
        this.port = s.port
        return this
    }

    /** Cuts every connection without a goodbye. */
    fun drop() {
        clients.clear()
        accepted.forEach { s -> try { s.setSoLinger(true, 0); s.close() } catch (_: java.io.IOException) { } }
        accepted.clear()
    }

    /**
     * The phone has moved to another network: whatever was open stays open and silent, while new connections work.
     */
    fun freeze() = clients.forEach { it.frozen = true }

    /** The host is gone: nothing accepts connections until [up]. */
    fun down() { drop(); server?.close(); server = null }
    fun up() {
        muted = false
        val end = System.nanoTime() + 10_000_000_000
        while (true) try {
            start(port)
            return
        } catch (e: java.net.BindException) {
            // While nobody listened, some connection on this machine was given the port as its own end. It is soon free again.
            if (System.nanoTime() > end) throw e
            Thread.sleep(50)
        }
    }

    override fun close() { down(); printer.close() }

    fun called(method: String): Int = calls.count { it.method == method }

    // Websockets

    private inner class Client(val ws: WebSocket, val bridge: Boolean) {
        @Volatile var frozen = false
        @Volatile var wanted: JsonObject? = null
        var template: JsonObject = JsonObject(emptyMap())
        var last: Map<String, Map<String, JsonElement>> = emptyMap()
    }

    private fun select(tree: Map<String, Map<String, JsonElement>>, wanted: JsonObject): Map<String, Map<String, JsonElement>> =
        wanted.mapNotNull { (name, fields) ->
            val o = tree[name] ?: return@mapNotNull null
            name to if (fields is JsonArray) fields.map { (it as JsonPrimitive).content }.filter { it in o }.associateWith { o.getValue(it) } else o
        }.toMap()

    private fun push() {
        if (muted) return
        ticks++
        if (printer.klippy == "ready" || printer.klippy == "shutdown") {
            val tree = printer.tree()
            for (c in clients) if (!c.frozen) synchronized(c) {
                val wanted = c.wanted ?: return@synchronized
                val now = select(tree, wanted)
                val diff = now.mapValues { (o, f) -> f.filter { (k, v) -> c.last[o]?.get(k) != v } }.filter { it.value.isNotEmpty() }
                if (diff.isEmpty()) return@synchronized
                c.last = now
                val time = System.nanoTime() / 1e9
                if (c.bridge) {
                    pushesToBridges.incrementAndGet()
                    c.ws.send(JsonObject(c.template + mapOf("params" to js(mapOf("eventtime" to time, "status" to diff)))).toString())
                } else {
                    c.ws.send(note("notify_status_update", js(listOf(diff, time))))
                }
            }
        }
        // Moonraker sends these every second to every ordinary websocket, asked for or not.
        if (ticks % maxOf(1, (1000 / printer.tickMs).toInt()) == 0) {
            broadcast("notify_proc_stat_update", js(listOf(mapOf("moonraker_stats" to mapOf("cpu_usage" to 2.5, "memory" to 45_000), "cpu_temp" to 51.0))))
        }
    }

    private fun note(method: String, params: JsonElement?) =
        JsonObject(listOfNotNull("jsonrpc" to js("2.0"), "method" to js(method), params?.let { "params" to it }).toMap()).toString()

    fun broadcast(method: String, params: JsonElement?) {
        if (muted) return
        val text = note(method, params)
        clients.filter { !it.bridge && !it.frozen }.forEach { it.ws.send(text) }
    }

    private inner class Listener(private val bridge: Boolean) : WebSocketListener() {
        private var client: Client? = null
        override fun onOpen(webSocket: WebSocket, response: Response) { client = Client(webSocket, bridge).also { clients += it } }
        override fun onClosing(webSocket: WebSocket, code: Int, reason: String) { webSocket.close(1000, null); clients.remove(client) }
        override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) { clients.remove(client) }

        override fun onMessage(webSocket: WebSocket, text: String) {
            val c = client ?: return
            if (muted || c.frozen) return
            val o = json.parseToJsonElement(text) as? JsonObject ?: return
            val id = o["id"]
            val method = (o["method"] as? JsonPrimitive)?.contentOrNull ?: return
            val params = o["params"] as? JsonObject ?: JsonObject(emptyMap())
            calls += MockCall(if (bridge) "bridge:$method" else method, params)
            fun reply(r: Result<JsonElement>) {
                if (muted || c.frozen) return
                val body = r.fold(
                    { mapOf("result" to it) },
                    { e -> mapOf("error" to js(mapOf("code" to (if (e is KlippyGone) 503 else if (e is NotFound) 404 else 400), "message" to (if (e is GcodeError) "{'error': 'WebRequestError', 'message': ${python(e.message.orEmpty())}}" else e.message)))) },
                )
                webSocket.send(JsonObject((if (bridge) emptyMap() else mapOf("jsonrpc" to js("2.0"))) + body + mapOf("id" to (id ?: JsonNull))).toString())
            }
            if (bridge) native(c, method, params, ::reply) else handle(method, params, c, ::reply)
        }
    }

    /** Moonraker relays Klipper's errors as the text of a Python dict. */
    private fun python(s: String) = if ('\'' in s) "\"" + s.replace("\n", "\\n") + "\"" else "'" + s.replace("\n", "\\n") + "'"

    private class NotFound(message: String) : Exception(message)

    private fun native(c: Client, method: String, p: JsonObject, reply: (Result<JsonElement>) -> Unit) = when (method) {
        "info" -> reply(ok(mapOf("state" to printer.klippy, "state_message" to printer.klippyMessage)))
        "objects/list" -> reply(ok(mapOf("objects" to printer.objectNames())))
        "objects/query" -> reply(ok(mapOf("status" to select(printer.tree(), p["objects"] as JsonObject), "eventtime" to 1.0)))
        "objects/subscribe" -> synchronized(c) {
            c.template = p["response_template"] as? JsonObject ?: JsonObject(emptyMap())
            reply(ok(subscribe(c, p)))
        }
        else -> reply(Result.failure(GcodeError("webhooks: No registered callback for path '$method'")))
    }

    private fun subscribe(c: Client, p: JsonObject): Map<String, Any?> {
        val wanted = p["objects"] as JsonObject
        val now = select(printer.tree(), wanted)
        c.last = now
        c.wanted = wanted
        return mapOf("status" to now, "eventtime" to 1.0)
    }

    private fun ok(v: Any?): Result<JsonElement> = Result.success(js(v))

    // Requests

    private fun handle(method: String, p: JsonObject, c: Client?, reply: (Result<JsonElement>) -> Unit) {
        fun text(k: String) = (p[k] as? JsonPrimitive)?.contentOrNull
        fun run(script: String) = printer.script(script) { e -> reply(if (e == null) ok("ok") else Result.failure(e)) }
        if (method in missing) return reply(Result.failure(NotFound("Method not found")))
        canned[method]?.let { return reply(ok(it)) }
        val klipper = method.startsWith("printer.") && method != "printer.info" && !method.endsWith("restart")
        if (klipper && printer.klippy == "disconnected") return reply(Result.failure(KlippyGone()))
        if (klipper && printer.klippy == "error" && method.startsWith("printer.objects")) return reply(Result.failure(GcodeError(printer.klippyMessage)))
        when (method) {
            "server.info" -> reply(ok(mapOf("klippy_connected" to (printer.klippy != "disconnected"), "klippy_state" to printer.klippy, "moonraker_version" to "v0.11.0-mock", "api_version" to listOf(1, 5, 0))))
            "server.connection.identify" -> reply(ok(mapOf("connection_id" to 1730367696)))
            "printer.info" -> if (printer.klippy == "disconnected") reply(Result.failure(KlippyGone()))
            else reply(ok(mapOf("state" to printer.klippy, "state_message" to printer.klippyMessage, "hostname" to "mock", "software_version" to "v0.13.0-mock")))
            "printer.objects.list" -> reply(ok(mapOf("objects" to printer.objectNames())))
            "printer.objects.query" -> reply(ok(mapOf("eventtime" to 1.0, "status" to select(printer.tree(), p["objects"] as JsonObject))))
            "printer.objects.subscribe" -> if (c == null) reply(Result.failure(NotFound("No connection"))) else synchronized(c) { reply(ok(subscribe(c, p))) }
            "printer.gcode.help" -> reply(ok(MockData.help - (if (printer.hasScrews) emptySet() else setOf("SCREWS_TILT_CALCULATE"))))
            "printer.gcode.script" -> {
                synchronized(log) { log.addLast(entry(text("script").orEmpty(), "command")); trim() }
                run(text("script").orEmpty())
            }
            // Moonraker escapes double quotes, and nothing else.
            "printer.print.start" -> run("SDCARD_PRINT_FILE FILENAME=\"${text("filename").orEmpty().replace("\"", "\\\"")}\"")
            "printer.print.pause" -> run("PAUSE")
            "printer.print.resume" -> run("RESUME")
            "printer.print.cancel" -> run("CANCEL_PRINT")
            "printer.emergency_stop" -> { printer.shutdown("Shutdown due to webhooks request"); reply(ok("ok")) }
            "printer.restart", "printer.firmware_restart" -> { printer.restart(); reply(ok("ok")) }
            "machine.services.restart" -> { if (text("service") == "klipper") printer.restart(); reply(ok("ok")) }
            "server.gcode_store" -> synchronized(log) { reply(ok(mapOf("gcode_store" to log.takeLast(text("count")?.toIntOrNull() ?: 1000)))) }
            "server.webcams.list" -> reply(ok(mapOf("webcams" to listOf(webcam()))))
            "server.history.list" -> {
                val limit = text("limit")?.toIntOrNull() ?: 50
                val from = text("start")?.toIntOrNull() ?: 0
                reply(ok(mapOf("count" to printer.history.size, "jobs" to printer.history.drop(from).take(limit).map { printer.jobJson(it) })))
            }
            "server.history.totals" -> reply(ok(mapOf("job_totals" to mapOf("total_jobs" to 81.0, "total_time" to 325_724.7, "total_print_time" to 304_288.7, "total_filament_used" to 279_282.4, "longest_job" to 46_734.1, "longest_print" to 46_662.7))))
            "server.files.list" -> reply(ok(printer.files.map { mapOf("path" to it.path, "modified" to it.modified, "size" to it.size, "permissions" to "rw") }))
            "server.files.metadata" -> {
                val f = printer.files.firstOrNull { it.path == text("filename") }
                if (f?.meta == null) reply(Result.failure(NotFound("Metadata not available for <${text("filename")}>"))) else reply(ok(printer.metaJson(f) + mapOf("filename" to f.path)))
            }
            "server.files.get_directory" -> {
                val dir = text("path").orEmpty().removePrefix("gcodes").trim('/')
                if (dir.isNotEmpty() && dir !in printer.folders) return reply(Result.failure(GcodeError("Directory does not exist (gcodes/$dir)")))
                val extended = (p["extended"] as? JsonPrimitive)?.let { it.booleanOrNull ?: (it.contentOrNull == "true") } ?: false
                reply(
                    ok(
                        mapOf(
                            "dirs" to printer.folders.filter { it.substringBeforeLast('/', "") == dir }.map { mapOf("dirname" to it.substringAfterLast('/'), "modified" to 1_797_000_000.0, "size" to 4096) } +
                                mapOf("dirname" to ".thumbs", "modified" to 1.0, "size" to 4096),
                            "files" to printer.files.filter { it.path.substringBeforeLast('/', "") == dir }.map { f ->
                                mapOf("filename" to f.path.substringAfterLast('/'), "modified" to f.modified, "size" to f.size, "permissions" to "rw") + if (extended) printer.metaJson(f) else emptyMap()
                            },
                            "disk_usage" to mapOf("total" to 15_000_000_000, "used" to 9_000_000_000, "free" to 5_300_000_000), "root_info" to mapOf("name" to "gcodes", "permissions" to "rw"),
                        ),
                    ),
                )
            }
            "server.files.delete_file" -> {
                val path = text("path").orEmpty().removePrefix("gcodes/")
                if (printer.files.removeIf { it.path == path }) {
                    reply(ok(mapOf("item" to mapOf("path" to path, "root" to "gcodes"), "action" to "delete_file")))
                    broadcast("notify_filelist_changed", js(listOf(mapOf("action" to "delete_file", "item" to mapOf("path" to path, "root" to "gcodes")))))
                } else reply(Result.failure(NotFound("File does not exist")))
            }
            else -> reply(Result.failure(NotFound("Method not found: $method")))
        }
    }

    /** Another client, such as Mainsail, sends a line. Returns once Klipper is through with it. */
    fun sendElsewhere(line: String) {
        synchronized(log) { log.addLast(entry(line, "command")); trim() }
        val done = java.util.concurrent.CountDownLatch(1)
        printer.script(line) { done.countDown() }
        done.await(10, TimeUnit.SECONDS)
    }

    private fun entry(text: String, type: String) = mapOf("message" to text, "time" to System.currentTimeMillis() / 1000.0, "type" to type)
    private fun trim() { while (log.size > 1000) log.removeFirst() }

    private fun webcam() = mapOf(
        "name" to "printer", "enabled" to true, "service" to "mjpegstreamer", "target_fps" to 15,
        "stream_url" to "http://$HOST:$port/webcam/?action=stream", "snapshot_url" to "http://$HOST:$port/webcam/?action=snapshot",
        "flip_horizontal" to false, "flip_vertical" to false, "rotation" to 0,
    )

    // HTTP

    private fun answer(r: RecordedRequest): MockResponse {
        if (muted) return MockResponse.Builder().headersDelay(60, TimeUnit.SECONDS).build()
        val path = r.url.encodedPath
        if (path == "/webcam/") return camera(r.url.queryParameter("action") == "stream")
        val key = apiKey
        if (key != null && r.headers["X-Api-Key"] != key) return body(401, """{"error": {"code": 401, "message": "Unauthorized"}}""")
        if (path == "/websocket") return MockResponse.Builder().webSocketUpgrade(Listener(false)).build()
        if (path == "/klippysocket") {
            return if (printer.klippy == "disconnected") body(503, "Klippy Unix Connection Not Available") else MockResponse.Builder().webSocketUpgrade(Listener(true)).build()
        }
        if (path.startsWith("/server/files/gcodes/") && r.method == "GET") return file(r.url.pathSegments.drop(3).joinToString("/"))
        val method = path.trim('/').split('/').let { if (it.size > 2) it[0] + "." + it[1] + "." + it.drop(2).joinToString("_") else it.joinToString(".") }
        val params = if (method == "printer.objects.query") {
            JsonObject(mapOf("objects" to JsonObject(r.url.queryParameterNames.associateWith { n -> r.url.queryParameter(n)?.takeIf { it.isNotEmpty() }?.let { js(it.split(',')) } ?: JsonNull })))
        } else {
            JsonObject(r.url.queryParameterNames.associateWith { js(r.url.queryParameter(it)) })
        }
        calls += MockCall(method, params, overHttp = true)
        val done = java.util.concurrent.SynchronousQueue<Result<JsonElement>>()
        Thread { handle(method, params, null) { done.offer(it, 30, TimeUnit.SECONDS) } }.start()
        val result = done.poll(30, TimeUnit.SECONDS) ?: return body(504, "{}")
        return result.fold(
            { body(200, JsonObject(mapOf("result" to it)).toString()) },
            { e -> val code = if (e is KlippyGone) 503 else if (e is NotFound) 404 else 400; body(code, js(mapOf("error" to mapOf("code" to code, "message" to e.message))).toString()) },
        )
    }

    private fun body(code: Int, text: String) = MockResponse.Builder().code(code).addHeader("Content-Type", "application/json").body(text).build()

    private fun file(path: String): MockResponse =
        printer.bytes(path)?.let { MockResponse.Builder().body(Buffer().write(it)).build() } ?: thumbnail(path)

    private fun thumbnail(path: String): MockResponse {
        val name = path.substringAfterLast('/').replace(Regex("-[0-9]+x[0-9]+\\.png$"), "")
        val size = Regex("-([0-9]+)x[0-9]+\\.png$").find(path)?.groupValues?.get(1)?.toInt() ?: return body(404, "{}")
        val f = printer.files.firstOrNull { it.path.substringAfterLast('/').removeSuffix(".gcode") == name && it.picture != null } ?: return body(404, "{}")
        return MockResponse.Builder().addHeader("Content-Type", "image/png").body(Buffer().write(Pictures.part(f.picture!!, size))).build()
    }

    private fun camera(stream: Boolean): MockResponse {
        if (camera == MockCamera.Broken) return body(502, "<html><body>502 Bad Gateway</body></html>")
        if (!stream) return MockResponse.Builder().addHeader("Content-Type", "image/jpeg").body(Buffer().write(Pictures.camera(0))).build()
        val b = Buffer()
        repeat(40) { i ->
            val f = Pictures.camera(i)
            b.writeUtf8("--boundarydonotcross\r\nContent-Type: image/jpeg\r\nContent-Length: ${f.size}\r\n\r\n").write(f).writeUtf8("\r\n")
        }
        val perFrame = b.size / 40
        return MockResponse.Builder().addHeader("Content-Type", "multipart/x-mixed-replace;boundary=boundarydonotcross").body(b).throttleBody(perFrame, 100, TimeUnit.MILLISECONDS).build()
    }

    companion object {
        /** Name the pretend webcam uses for its host. The standalone server sets it to the address it prints. */
        @Volatile var HOST = "127.0.0.1"
    }
}
