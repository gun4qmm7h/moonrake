package app.moonrake.mock

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import java.util.Locale
import java.util.Random
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin
import kotlin.math.sqrt
import kotlin.math.truncate

internal fun js(v: Any?): JsonElement = when (v) {
    null -> JsonNull
    is JsonElement -> v
    is String -> JsonPrimitive(v)
    is Boolean -> JsonPrimitive(v)
    is Number -> JsonPrimitive(v)
    is Map<*, *> -> JsonObject(v.entries.associate { (k, x) -> k.toString() to js(x) })
    is Iterable<*> -> JsonArray(v.map { js(it) })
    else -> error("Cannot turn ${v::class} into JSON")
}

/** What Klipper calls a command error: the script stops, the printer keeps running. */
class GcodeError(message: String) : Exception(message)

/** The script never got an answer, because Klipper went away underneath it. */
class KlippyGone : Exception("Klippy Disconnected")

data class MockScrew(val name: String, val x: Double, val y: Double)

data class MockFile(
    val path: String,
    val size: Long = 1_200_000,
    val modified: Double = 1_798_000_000.0,
    /** Slicer metadata, or null for a file that was never scanned. */
    val meta: Map<String, Any?>? = null,
    val picture: Int? = null,
)

data class MockJob(
    val id: String, val file: String, var status: String, val start: Double, var end: Double? = null,
    var printDuration: Double = 0.0, var totalDuration: Double = 0.0, var filament: Double = 0.0,
)

/**
 * A pretend Klipper with a pretend printer behind it: heaters warm up, axes home, prints run, and the bed has four knobs
 * and a slight dent. Everything Klipper would report is worked out from that state.
 */
class MockPrinter(
    /** Simulated seconds per real second. Tests turn this up. */
    @Volatile var pace: Double = 1.0,
    val tickMs: Long = 250,
) : AutoCloseable {

    // What the outside listens to.
    var onResponse: (String) -> Unit = {}
    var onKlippy: (String) -> Unit = {}
    var onNotify: (String, JsonElement) -> Unit = { _, _ -> }
    var onTick: () -> Unit = {}

    /** Every line of G-code received, in order. */
    val lines = CopyOnWriteArrayList<String>()

    // Faults to inject.
    /** Counts down with every probe. The probe that reaches zero fails. */
    @Volatile var failProbeIn: Int = -1
    @Volatile var probeError: String = "No trigger on probe after full movement"
    @Volatile var homingError: String? = null
    @Volatile var nextError: String? = null

    /** Finishes without touching the stored results, like a macro that replaces the command. */
    @Volatile var screwsDoNothing = false
    @Volatile var probeNoise = 0.0
    @Volatile var startupError: String? = null

    /** Hides the object that older Klipper versions do not have. */
    @Volatile var hideScrewStatus = false

    // Klipper
    private val lock = Any()
    var klippy = "ready"; private set
    var klippyMessage = "Printer is ready"; private set
    private var clock = 36_000.0
    private var busyUntil = 0.0
    @Volatile private var scriptDepth = 0

    // Machine
    var homed = ""
    var pos = doubleArrayOf(0.0, 0.0, 0.0, 0.0)
    val axisMin = doubleArrayOf(0.0, 0.0, -3.0)
    val axisMax = doubleArrayOf(235.0, 235.0, 250.0)
    var zOffset = 0.0
    var speed = 1.0
    var flow = 1.0
    var fan = 0.0
    var nozzleTemp = 24.0
    var nozzleTarget = 0.0
    var bedTemp = 23.0
    var bedTarget = 0.0
    var filamentDetected = true
    var filamentSensorOn = true
    private var relative = false
    private var relativeE = false
    private val saved = HashMap<String, Pair<Boolean, Boolean>>()

    // Bed
    val screws = listOf(
        MockScrew("front left", 73.0, 38.5), MockScrew("front right", 235.0, 38.5),
        MockScrew("back right", 235.0, 208.5), MockScrew("back left", 73.0, 208.5),
    )
    var screwThread = "CW-M4"
    var hasScrews = true

    /** Height of the bed at each knob. */
    val corners = doubleArrayOf(0.0, 0.0, 0.0, 0.0)
    var warp = 0.08
    private var screwResults: Map<String, Any?> = emptyMap()
    private var meshProfile = ""
    private var mesh: List<List<Double>> = listOf(emptyList())
    private var meshMin = 0.0 to 0.0
    private var meshMax = 0.0 to 0.0
    private val meshProfiles = LinkedHashMap<String, List<List<Double>>>()

    /** What is in the config file. The rest is lost with a restart. */
    private var savedProfiles: Map<String, List<List<Double>>> = emptyMap()
    var saveConfigPending = false

    /** The sections of the config that are waiting while [saveConfigPending] is set. */
    var pendingSections = listOf("bed_mesh default")
    private val random = Random(7)

    // Print
    var state = "standby"
    var file = ""
    var message = ""
    var printDuration = 0.0
    var totalDuration = 0.0
    var filamentUsed = 0.0
    var progress = 0.0
    var printSeconds = 4_600.0
    var warmUpFirst = true
    private var hot = false

    /** Name, center and outline. Slicers may leave out both places: NaN stands for no center, an empty list for no outline. */
    var objects: List<Triple<String, Pair<Double, Double>, List<Pair<Double, Double>>>> = emptyList()
    var excluded: List<String> = emptyList()
    var currentObject: String? = null

    /** Macros that this printer's config does not have. */
    var hiddenMacros: Set<String> = emptySet()

    /** Whether the config has an [exclude_object] section. */
    var hasExclude = true

    val files = CopyOnWriteArrayList(MockData.files())
    private val made = ConcurrentHashMap<String, MadeFile>()

    /** Puts real G-code on the printer. A print of it follows the file. */
    fun give(path: String, file: MadeFile) {
        val old = files.firstOrNull { it.path == path }
        val meta = old?.meta.orEmpty() + mapOf("size" to file.bytes.size, "gcode_start_byte" to 0, "gcode_end_byte" to file.bytes.size, "object_height" to file.height, "estimated_time" to file.seconds)
        made[path] = file
        files.removeIf { it.path == path }
        files.add(0, MockFile(path, file.bytes.size.toLong(), old?.modified ?: 1_798_100_000.0, meta, old?.picture))
    }

    fun bytes(path: String): ByteArray? = made[path]?.bytes

    val folders = CopyOnWriteArrayList(listOf("brackets", "calibration"))
    val history = CopyOnWriteArrayList(MockData.history())
    private var nextJob = 60

    private val ticker = Executors.newSingleThreadScheduledExecutor { r -> Thread(r, "mock-tick").apply { isDaemon = true } }
    private val gcode = Executors.newSingleThreadExecutor { r -> Thread(r, "mock-gcode").apply { isDaemon = true } }

    init { ticker.scheduleWithFixedDelay(::tick, tickMs, tickMs, TimeUnit.MILLISECONDS) }

    override fun close() { ticker.shutdownNow(); gcode.shutdownNow() }

    // Time

    private fun tick() {
        try {
            synchronized(lock) { if (klippy == "ready") advance(tickMs / 1000.0 * pace) }
            onTick()
        } catch (_: Exception) {
            // The simulation is being torn down.
        }
    }

    private fun advance(dt: Double) {
        clock += dt
        nozzleTemp = approach(nozzleTemp, if (nozzleTarget > 0) nozzleTarget else 24.0, dt * if (nozzleTarget > nozzleTemp) 3.0 else 1.0)
        bedTemp = approach(bedTemp, if (bedTarget > 0) bedTarget else 23.0, dt * if (bedTarget > bedTemp) 0.8 else 0.1)
        if (state == "printing" || state == "paused") totalDuration += dt
        if (state != "printing") return
        if (!hot) {
            if (nozzleTemp < nozzleTarget - 1 || bedTemp < bedTarget - 1) return
            hot = true
            homed = "xyz"
        }
        printDuration += dt
        val meta = files.firstOrNull { it.path == file }?.meta
        progress = min(1.0, progress + dt * speed / printSeconds)
        filamentUsed = progress * ((meta?.get("filament_total") as? Number)?.toDouble() ?: 4_000.0)
        val top = (meta?.get("object_height") as? Number)?.toDouble() ?: 20.0
        val layer = (meta?.get("layer_height") as? Number)?.toDouble() ?: 0.2
        pos[2] = max(layer, truncate(progress * top / layer) * layer + layer).coerceAtMost(top)
        val left = objects.filter { it.first !in excluded }
        if (left.isNotEmpty()) {
            val o = left[((printDuration / 14).toInt()) % left.size]
            currentObject = o.first
            val (x, y) = o.second.takeIf { !it.first.isNaN() } ?: (117.0 to 117.0)
            pos[0] = x + 9 * cos(printDuration * 0.9)
            pos[1] = y + 9 * sin(printDuration * 1.3)
        } else {
            pos[0] = 117 + 30 * cos(printDuration * 0.7); pos[1] = 117 + 30 * sin(printDuration * 0.9)
        }
        made[file]?.let { m -> m.nozzle(progress * m.seconds).let { (x, y, z) -> pos[0] = x; pos[1] = y; pos[2] = z } }
        if (progress >= 1.0) finish("complete", "completed")
    }

    private fun approach(v: Double, to: Double, by: Double) = if (abs(to - v) <= by) to else if (to > v) v + by else v - by

    private fun finish(newState: String, result: String) {
        state = newState
        currentObject = null
        nozzleTarget = 0.0; bedTarget = 0.0; fan = 0.0
        closeJob(result)
    }

    private fun closeJob(result: String) {
        history.firstOrNull { it.status == "in_progress" }?.let {
            it.status = result; it.end = it.start + totalDuration
            it.printDuration = printDuration; it.totalDuration = totalDuration; it.filament = filamentUsed
            onNotify("notify_history_changed", js(listOf(mapOf("action" to "finished", "job" to jobJson(it)))))
        }
    }

    private fun pause(seconds: Double) {
        val until = System.nanoTime() + (seconds * 1e9 / pace).toLong()
        while (true) {
            if (klippy != "ready") throw if (klippy == "shutdown") GcodeError(klippyMessage.lines().first()) else KlippyGone()
            val left = (until - System.nanoTime()) / 1_000_000
            if (left <= 0) return
            Thread.sleep(min(left, 20))
        }
    }

    // Shortcuts for tests and demos

    /** Puts a print at a given point without waiting for it. */
    fun printing(path: String, at: Double, paused: Boolean = false) = synchronized(lock) {
        begin(path)
        nozzleTarget = 215.0; nozzleTemp = 215.0; bedTarget = 60.0; bedTemp = 60.0; fan = 1.0
        hot = true; homed = "xyz"
        progress = at
        printDuration = at * printSeconds
        totalDuration = printDuration + 210
        advance(0.001)
        if (paused) state = "paused"
    }

    fun jumpTo(fraction: Double) = synchronized(lock) { progress = fraction; printDuration = fraction * printSeconds }
    fun finishNow() = synchronized(lock) { progress = 1.0; finish("complete", "completed") }
    fun pauseNow() = synchronized(lock) { state = "paused" }
    fun failNow(why: String) = synchronized(lock) { message = why; finish("error", "error") }

    /** What a hand does: a clockwise turn, seen from above, raises the corner on a CW thread. */
    fun turnKnob(name: String, minutes: Int, clockwise: Boolean) {
        val i = screws.indexOfFirst { it.name == name }
        val pitch = mapOf("M3" to 0.5, "M4" to 0.7, "M5" to 0.8, "M6" to 1.0).getValue(screwThread.substringAfter('-'))
        val up = clockwise == screwThread.startsWith("CW")
        corners[i] += (if (up) 1 else -1) * minutes / 60.0 * pitch
    }

    fun tilt(frontLeft: Double, frontRight: Double, backRight: Double, backLeft: Double) {
        corners[0] = frontLeft; corners[1] = frontRight; corners[2] = backRight; corners[3] = backLeft
    }

    fun setMesh(profile: String, rows: List<List<Double>>) = synchronized(lock) { mesh = rows; meshProfile = profile; meshMin = 15.0 to 15.0; meshMax = 190.0 to 215.0 }

    fun shutdown(why: String) {
        synchronized(lock) {
            if (klippy == "shutdown") return
            klippy = "shutdown"
            klippyMessage = "$why\nOnce the underlying issue is corrected, use the\n\"FIRMWARE_RESTART\" command to reset the firmware, reload the\nconfig, and restart the host software.\nPrinter is shutdown"
            if (state == "printing" || state == "paused") { closeJob("klippy_shutdown"); state = "error" }
            nozzleTarget = 0.0; bedTarget = 0.0
        }
        onResponse("// Klipper state: Shutdown")
        onKlippy("shutdown")
    }

    /** Stops Klipper and brings it back, as RESTART and SAVE_CONFIG do. */
    fun restart(seconds: Double = 2.0) {
        synchronized(lock) {
            klippy = "disconnected"; klippyMessage = ""
            if (state == "printing" || state == "paused") closeJob("klippy_disconnect")
        }
        onKlippy("disconnected")
        ticker.schedule({
            val bad = startupError
            synchronized(lock) {
                homed = ""; state = "standby"; file = ""; message = ""; progress = 0.0; printDuration = 0.0; totalDuration = 0.0; filamentUsed = 0.0
                zOffset = 0.0; speed = 1.0; flow = 1.0; fan = 0.0; objects = emptyList(); excluded = emptyList(); currentObject = null
                screwResults = emptyMap(); saveConfigPending = false; nozzleTarget = 0.0; bedTarget = 0.0; busyUntil = 0.0
                // Since February 2023 Klipper no longer loads the default profile by itself.
                mesh = listOf(emptyList()); meshProfile = ""
                meshProfiles.clear(); meshProfiles += savedProfiles
                klippy = if (bad == null) "ready" else "error"
                klippyMessage = bad ?: "Printer is ready"
            }
            if (bad == null) onKlippy("ready")
        }, (seconds * 1000 / pace).toLong(), TimeUnit.MILLISECONDS)
    }

    /** Klipper's service dies and stays down until somebody starts it. */
    fun vanish() {
        synchronized(lock) {
            klippy = "disconnected"; klippyMessage = ""
            if (state == "printing" || state == "paused") closeJob("klippy_disconnect")
            state = "standby"
        }
        onKlippy("disconnected")
    }

    // Requests

    /** Runs a script the way Klipper does: one after the other, answering once it is through. */
    fun script(text: String, done: (Exception?) -> Unit) {
        if (klippy == "disconnected") return done(KlippyGone())
        // Klipper takes these even when it has stopped.
        val always = text.trim().uppercase() in setOf("RESTART", "FIRMWARE_RESTART")
        if (klippy != "ready" && !always) return done(GcodeError(klippyMessage.lines().first()))
        gcode.execute {
            var error: Exception? = null
            scriptDepth++
            try {
                for (raw in text.split('\n')) {
                    val line = raw.trim()
                    if (line.isEmpty()) continue
                    lines += line
                    if (klippy != "ready" && !always) throw if (klippy == "shutdown") GcodeError(klippyMessage.lines().first()) else KlippyGone()
                    nextError?.let { nextError = null; throw GcodeError(it) }
                    command(line)
                }
            } catch (e: GcodeError) {
                onResponse("!! ${e.message}")
                error = e
            } catch (e: KlippyGone) {
                error = e
            } catch (e: InterruptedException) {
                error = KlippyGone()
            } finally {
                scriptDepth--
            }
            done(error)
        }
    }

    fun start(path: String) {
        synchronized(lock) {
            if (state == "printing" || state == "paused") throw GcodeError("SD busy")
            if (files.none { it.path == path }) throw GcodeError("Unable to open file")
            begin(path)
        }
        val meta = files.first { it.path == path }.meta
        nozzleTarget = (meta?.get("first_layer_extr_temp") as? Number)?.toDouble() ?: 210.0
        bedTarget = (meta?.get("first_layer_bed_temp") as? Number)?.toDouble() ?: 60.0
        if (warmUpFirst) {
            // PRINT_START waits for the heaters, and until then Klipper takes no other G-code.
            gcode.execute { try { while (!hot && state == "printing" && klippy == "ready") Thread.sleep(10) } catch (_: InterruptedException) { } }
        } else {
            nozzleTemp = nozzleTarget; bedTemp = bedTarget
        }
    }

    private fun begin(path: String) {
        val meta = files.firstOrNull { it.path == path }?.meta
        state = "printing"; file = path; message = ""; progress = 0.0; printDuration = 0.0; totalDuration = 0.0; filamentUsed = 0.0; hot = false
        printSeconds = ((meta?.get("estimated_time") as? Number)?.toDouble() ?: 4_000.0) * 1.05
        excluded = emptyList(); objects = made[path]?.objects ?: MockData.objects(); currentObject = null
        val job = MockJob("%06d".format(Locale.ROOT, nextJob++), path, "in_progress", System.currentTimeMillis() / 1000.0)
        history.add(0, job)
        onNotify("notify_history_changed", js(listOf(mapOf("action" to "added", "job" to jobJson(job)))))
    }

    private fun command(line: String) {
        val text = line.substringBefore(';').trim()
        val word = text.split(Regex("\\s+")).first().uppercase()
        val p = parameters(text)
        fun letter(c: Char): Double? = Regex("""(?i)(?:^|\s)$c(-?[0-9]*\.?[0-9]+)""").find(text.substring(word.length.coerceAtMost(text.length)))?.groupValues?.get(1)?.toDouble()
        when (word) {
            "G28" -> home(text.drop(3).uppercase().filter { it in "XYZ" }.ifEmpty { "XYZ" })
            "G90" -> relative = false
            "G91" -> relative = true
            "M82" -> relativeE = false
            "M83" -> relativeE = true
            "SAVE_GCODE_STATE" -> saved[p["NAME"] ?: "default"] = relative to relativeE
            "RESTORE_GCODE_STATE" -> {
                val s = saved[p["NAME"] ?: "default"] ?: throw GcodeError("Unknown g-code state: ${p["NAME"]}")
                relative = s.first; relativeE = s.second
            }
            "G0", "G1" -> move(letter('X'), letter('Y'), letter('Z'), letter('E'), letter('F'))
            "M84", "M18" -> synchronized(lock) { homed = "" }
            "M104", "M109" -> heat("extruder", letter('S') ?: 0.0, word == "M109")
            "M140", "M190" -> heat("heater_bed", letter('S') ?: 0.0, word == "M190")
            "SET_HEATER_TEMPERATURE" -> heat(p["HEATER"].orEmpty(), p["TARGET"]?.toDouble() ?: 0.0, false)
            "M106" -> fan = ((letter('S') ?: 255.0) / 255).coerceIn(0.0, 1.0)
            "M107" -> fan = 0.0
            "M220" -> speed = (letter('S') ?: 100.0) / 100
            "M221" -> flow = (letter('S') ?: 100.0) / 100
            "SET_GCODE_OFFSET" -> {
                if (p["MOVE"] == "1" && homed.length < 3) throw GcodeError("Must home axis first: 0.000 0.000 0.000 [0.000]")
                p["Z"]?.let { zOffset = it.toDouble() }
                p["Z_ADJUST"]?.let { zOffset += it.toDouble() }
            }
            "EXCLUDE_OBJECT" -> synchronized(lock) { p["NAME"]?.let { excluded = excluded + it.uppercase() } }
            "PAUSE", "M600" -> synchronized(lock) { if (state == "printing") state = "paused" }
            "RESUME" -> synchronized(lock) { if (state == "paused") state = "printing" }
            "CANCEL_PRINT" -> synchronized(lock) { if (state == "printing" || state == "paused") finish("cancelled", "cancelled") }
            "SDCARD_PRINT_FILE" -> start(p["FILENAME"].orEmpty())
            "SCREWS_TILT_CALCULATE" -> measureScrews()
            "BED_MESH_CALIBRATE" -> measureMesh()
            "BED_MESH_CLEAR" -> synchronized(lock) { mesh = listOf(emptyList()); meshProfile = "" }
            "BED_MESH_PROFILE" -> p["LOAD"]?.let { if (it !in meshProfiles) throw GcodeError("bed_mesh: Unknown profile [$it]") else synchronized(lock) { loadMesh(it) } }
            "SAVE_CONFIG" -> { synchronized(lock) { savedProfiles = LinkedHashMap(meshProfiles) }; restart(); throw KlippyGone() }
            "RESTART", "FIRMWARE_RESTART" -> { restart(); throw KlippyGone() }
            "M112" -> { shutdown("Shutdown due to M112 command"); throw GcodeError("Shutdown due to M112 command") }
            "LOAD_FILAMENT", "UNLOAD_FILAMENT" -> {
                heat("extruder", p["TEMP"]?.toDouble() ?: 200.0, true)
                onResponse("// ${if (word.startsWith("LOAD")) "Loading" else "Unloading"} filament")
                pause(4.0)
                filamentDetected = word.startsWith("LOAD")
            }
            "PRINT_START", "PRINT_END", "ZPROBE", "LINE_PURGE", "SMART_PARK", "SHUTDOWN_WHEN_COOL", "TIMELAPSE_RENDER",
            "SET_PAUSE_NEXT_LAYER", "SET_PAUSE_AT_LAYER",
            -> onResponse("echo: $word done")
            "M105" -> onResponse("B:%.1f /%.1f T0:%.1f /%.1f".format(Locale.ROOT, bedTemp, bedTarget, nozzleTemp, nozzleTarget))
            "M117", "M118" -> onResponse("echo: ${text.drop(4).trim()}")
            "STATUS" -> onResponse("// Klipper state: Ready")
            else -> onResponse("// Unknown command:\"$word\"")
        }
    }

    /** Klipper splits parameters with Python's shlex: quotes group, a backslash escapes inside double quotes. */
    private fun parameters(text: String): Map<String, String> {
        val out = LinkedHashMap<String, String>()
        val s = text.dropWhile { !it.isWhitespace() }
        var i = 0
        while (i < s.length) {
            while (i < s.length && s[i].isWhitespace()) i++
            val token = StringBuilder()
            var quote: Char? = null
            while (i < s.length && (quote != null || !s[i].isWhitespace())) {
                val c = s[i]
                when {
                    quote == null && (c == '"' || c == '\'') -> quote = c
                    c == quote -> quote = null
                    c == '\\' && quote != '\'' && i + 1 < s.length -> { i++; token.append(s[i]) }
                    else -> token.append(c)
                }
                i++
            }
            if (quote != null) throw GcodeError("Malformed command '$text'")
            val t = token.toString()
            if ('=' in t) out[t.substringBefore('=').uppercase()] = t.substringAfter('=')
        }
        return out
    }

    private fun heat(name: String, target: Double, wait: Boolean) {
        val limit = when (name) { "extruder" -> 260.0; "heater_bed" -> 110.0; else -> throw GcodeError("The value '$name' is not valid for HEATER") }
        if (target > limit) throw GcodeError("Requested temperature (%.1f) out of range (0.0:%.1f)".format(Locale.ROOT, target, limit))
        synchronized(lock) {
            if (name == "extruder") nozzleTarget = target else bedTarget = target
            // Klipper reports "Printing" for a moment after any command that touches the toolhead's clock, this one included.
            busyUntil = max(busyUntil, clock + 0.8)
        }
        while (wait && target > 0 && (if (name == "extruder") nozzleTemp else bedTemp) < target - 1) pause(0.5)
    }

    private fun home(axes: String) {
        pause(axes.length * 2.5)
        homingError?.let { homingError = null; synchronized(lock) { homed = "" }; throw GcodeError(it) }
        synchronized(lock) {
            homed = "xyz".filter { it in homed || it.uppercaseChar() in axes }
            if ('X' in axes) pos[0] = 159.0
            if ('Y' in axes) pos[1] = 124.5
            if ('Z' in axes) pos[2] = 10.0
            busyUntil = clock + 0.5
        }
    }

    private fun move(x: Double?, y: Double?, z: Double?, e: Double?, f: Double?) {
        synchronized(lock) {
            val next = pos.copyOf()
            listOf(x, y, z).forEachIndexed { i, v ->
                if (v == null) return@forEachIndexed
                next[i] = if (relative) pos[i] + v else v
                if ("xyz"[i] !in homed) throw GcodeError("Must home axis first: %.3f %.3f %.3f [%.3f]".format(Locale.ROOT, next[0], next[1], next[2], next[3]))
                if (next[i] < axisMin[i] - 1e-9 || next[i] > axisMax[i] + 1e-9) {
                    throw GcodeError("Move out of range: %.3f %.3f %.3f [%.3f]".format(Locale.ROOT, next[0], next[1], next[2], next[3]))
                }
            }
            if (e != null) {
                if (nozzleTemp < 170) throw GcodeError("Extrude below minimum temp\nSee the 'min_extrude_temp' config option for details")
                next[3] = if (relativeE || relative) pos[3] + e else e
            }
            val d = sqrt((0..2).sumOf { (next[it] - pos[it]) * (next[it] - pos[it]) }) + abs(next[3] - pos[3])
            pos = next
            busyUntil = max(clock, busyUntil) + d / ((f ?: 3000.0) / 60).coerceAtLeast(0.1) + 0.5
        }
    }

    /** Height of the bed at a spot: the plane through the knobs plus the dent in the middle. */
    private fun bedAt(x: Double, y: Double): Double {
        val u = (x - 31.5) / (193.5 - 31.5)
        val v = (y - 31.5) / (201.5 - 31.5)
        val plane = corners[0] * (1 - u) * (1 - v) + corners[1] * u * (1 - v) + corners[2] * u * v + corners[3] * (1 - u) * v
        return plane - warp * sin(PI * u.coerceIn(0.0, 1.0)) * sin(PI * v.coerceIn(0.0, 1.0))
    }

    private fun probe(x: Double, y: Double, seconds: Double): Double {
        if ("z" !in homed) throw GcodeError("Must home before probe")
        pause(seconds)
        if (failProbeIn > 0 && --failProbeIn == 0) { failProbeIn = -1; throw GcodeError(probeError) }
        val z = bedAt(x, y) + (if (probeNoise > 0) (random.nextDouble() - 0.5) * 2 * probeNoise else 0.0)
        onResponse("// probe: at %.3f,%.3f bed will contact at z=%.6f".format(Locale.ROOT, x, y, z))
        return z
    }

    private fun measureScrews() {
        if (!hasScrews) return onResponse("// Unknown command:\"SCREWS_TILT_CALCULATE\"")
        if (screwsDoNothing) return
        val z = screws.map { s ->
            val v = probe(s.x - 41.5, s.y - 7.0, 2.0)
            synchronized(lock) { pos[0] = s.x; pos[1] = s.y; pos[2] = 10.0 }
            v
        }
        val pitch = mapOf("M3" to 0.5, "M4" to 0.7, "M5" to 0.8, "M6" to 1.0).getValue(screwThread.substringAfter('-'))
        val cw = screwThread.startsWith("CW")
        val results = LinkedHashMap<String, Any?>()
        onResponse("// 01:20 means 1 full turn and 20 minutes, CW=clockwise, CCW=counter-clockwise")
        screws.forEachIndexed { i, s ->
            val at = "x=%.1f, y=%.1f, z=%.5f".format(Locale.ROOT, s.x, s.y, z[i])
            if (i == 0) {
                onResponse("// ${s.name} (base) : $at")
                results["screw1"] = mapOf("z" to z[0], "sign" to if (cw) "CW" else "CCW", "adjust" to "00:00", "is_base" to true)
            } else {
                val diff = z[0] - z[i]
                val adjust = if (abs(diff) < 0.001) 0.0 else diff / pitch
                val sign = if ((adjust >= 0) == cw) "CW" else "CCW"
                val full = truncate(abs(adjust)).toInt()
                val minutes = Math.rint((abs(adjust) - full) * 60).toInt()
                val dial = "%02d:%02d".format(Locale.ROOT, full, minutes)
                onResponse("// ${s.name} : $at : adjust $sign $dial")
                results["screw${i + 1}"] = mapOf("z" to z[i], "sign" to sign, "adjust" to dial, "is_base" to false)
            }
        }
        synchronized(lock) { screwResults = results; busyUntil = clock + 0.5 }
    }

    private fun measureMesh() {
        synchronized(lock) { mesh = listOf(emptyList()); meshProfile = "" }
        val rows = (0 until 7).map { r -> (0 until 7).map { c -> probe(15 + c * 175.0 / 6, 15 + r * 200.0 / 6, 0.4) - bedAt(117.5, 117.5) } }
        synchronized(lock) {
            mesh = rows.map { row -> row.map { Math.round(it * 1e4) / 1e4 } }
            meshProfile = "default"; meshMin = 15.0 to 15.0; meshMax = 190.0 to 215.0
            meshProfiles["default"] = mesh
            saveConfigPending = true
            busyUntil = clock + 0.5
        }
        onResponse("// Mesh Bed Leveling Complete")
        onResponse("// Bed Mesh state has been saved to profile [default]\n// for the current session.  The SAVE_CONFIG command will\n// update the printer config file and restart the printer.")
    }

    private fun loadMesh(name: String) {
        val m = meshProfiles[name] ?: return
        mesh = m; meshProfile = name; meshMin = 15.0 to 15.0; meshMax = 190.0 to 215.0
    }

    // What Klipper reports

    val idle: String get() = if (state == "printing" || scriptDepth > 0 || clock < busyUntil) "Printing" else "Ready"

    fun tree(): Map<String, Map<String, JsonElement>> = synchronized(lock) {
        val size = files.firstOrNull { it.path == file }?.size ?: 0
        val meta = files.firstOrNull { it.path == file }?.meta
        val start = (meta?.get("gcode_start_byte") as? Number)?.toLong() ?: 0
        val end = (meta?.get("gcode_end_byte") as? Number)?.toLong() ?: size
        val at = if (state == "standby") 0 else made[file]?.let { it.read(progress * it.seconds).toLong() } ?: (start + (end - start) * progress).toLong()
        val t = LinkedHashMap<String, Map<String, Any?>>()
        t["webhooks"] = mapOf("state" to klippy, "state_message" to klippyMessage)
        t["print_stats"] = mapOf(
            "filename" to file, "total_duration" to totalDuration, "print_duration" to printDuration, "filament_used" to filamentUsed,
            "state" to state, "message" to message, "info" to mapOf("total_layer" to null, "current_layer" to null),
        )
        t["virtual_sdcard"] = mapOf("progress" to if (size > 0) at.toDouble() / size else 0.0, "is_active" to (state == "printing"), "file_position" to at, "file_size" to size)
        t["toolhead"] = mapOf(
            "homed_axes" to homed, "axis_minimum" to axisMin.toList() + 0.0, "axis_maximum" to axisMax.toList() + 0.0,
            "position" to pos.toList(), "extruder" to "extruder", "max_velocity" to 200.0,
        )
        t["gcode_move"] = mapOf(
            "speed_factor" to speed, "extrude_factor" to flow, "homing_origin" to listOf(0.0, 0.0, zOffset, 0.0),
            "gcode_position" to pos.toList(), "absolute_coordinates" to !relative,
        )
        t["motion_report"] = mapOf("live_position" to pos.toList(), "live_velocity" to 0.0)
        t["extruder"] = mapOf("temperature" to round2(nozzleTemp), "target" to nozzleTarget, "power" to 0.4, "can_extrude" to (nozzleTemp >= 170))
        t["heater_bed"] = mapOf("temperature" to round2(bedTemp), "target" to bedTarget, "power" to 0.3)
        t["fan"] = mapOf("speed" to fan, "rpm" to null)
        t["idle_timeout"] = mapOf("state" to idle, "printing_time" to totalDuration)
        if (hasExclude) t["exclude_object"] = mapOf(
            "objects" to objects.sortedBy { it.first }.map { (n, c, poly) ->
                listOfNotNull("name" to n, if (c.first.isNaN()) null else "center" to listOf(c.first, c.second), if (poly.isEmpty()) null else "polygon" to poly.map { listOf(it.first, it.second) }).toMap()
            },
            "excluded_objects" to excluded, "current_object" to currentObject,
        )
        t["bed_mesh"] = mapOf(
            "profile_name" to meshProfile, "mesh_min" to listOf(meshMin.first, meshMin.second), "mesh_max" to listOf(meshMax.first, meshMax.second),
            "probed_matrix" to mesh, "mesh_matrix" to mesh, "profiles" to meshProfiles.mapValues { mapOf("points" to it.value) },
        )
        if (hasScrews && !hideScrewStatus) t["screws_tilt_adjust"] = mapOf("error" to false, "max_deviation" to null, "results" to screwResults)
        t["filament_switch_sensor runout"] = mapOf("filament_detected" to filamentDetected, "enabled" to filamentSensorOn)
        t["configfile"] = mapOf(
            "settings" to MockData.settings(if (hasScrews) screws else emptyList(), screwThread), "save_config_pending" to saveConfigPending,
            "save_config_pending_items" to if (saveConfigPending) pendingSections.associateWith { mapOf("version" to "1") } else emptyMap(),
        )
        t.mapValues { (_, f) -> f.mapValues { js(it.value) } }
    }

    fun objectNames(): List<String> = listOf("gcode", "configfile", "mcu") + (MockData.macros.keys - hiddenMacros).map { "gcode_macro $it" } + tree().keys.filter { it != "configfile" }

    fun jobJson(j: MockJob): JsonElement = js(
        mapOf(
            "job_id" to j.id, "filename" to j.file, "status" to j.status, "start_time" to j.start, "end_time" to j.end,
            "print_duration" to j.printDuration, "total_duration" to j.totalDuration, "filament_used" to j.filament,
            "exists" to files.any { it.path == j.file }, "metadata" to (files.firstOrNull { it.path == j.file }?.let { metaJson(it) } ?: emptyMap<String, Any>()),
        ),
    )

    fun metaJson(f: MockFile): Map<String, Any?> = mapOf("size" to f.size, "modified" to f.modified) + f.meta.orEmpty() +
        if (f.picture == null) emptyMap() else mapOf(
            "thumbnails" to listOf(32, 300).map { mapOf("width" to it, "height" to it, "size" to 900, "relative_path" to ".thumbs/${f.path.substringAfterLast('/').removeSuffix(".gcode")}-${it}x$it.png") },
        )

    private fun round2(v: Double) = Math.round(v * 100) / 100.0
}
