package app.moonrake.core.model

import app.moonrake.core.Faults
import app.moonrake.core.sparing
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject

data class Point(val x: Double, val y: Double)

data class Heater(val temperature: Double?, val target: Double?, val power: Double?, val canExtrude: Boolean?)

/** Klipper's print_stats.state. */
enum class PrintState {
    Standby, Printing, Paused, Complete, Cancelled, Error;

    /** A job is loaded and not over. */
    val active: Boolean get() = this == Printing || this == Paused

    companion object {
        fun of(text: String?): PrintState = when (text) {
            "printing" -> Printing
            "paused" -> Paused
            "complete" -> Complete
            "cancelled" -> Cancelled
            "error" -> Error
            else -> Standby
        }
    }
}

data class PrintStats(
    val state: PrintState = PrintState.Standby,
    val filename: String = "",
    val message: String = "",
    val totalDuration: Double = 0.0,
    /** Seconds spent printing: starts at the first extrusion and leaves out pauses. */
    val printDuration: Double = 0.0,
    val filamentUsed: Double = 0.0,
    val currentLayer: Int? = null,
    val totalLayer: Int? = null,
)

data class VirtualSd(val progress: Double = 0.0, val position: Long = 0, val size: Long = 0)

data class Toolhead(
    val homedAxes: String = "",
    val min: List<Double> = emptyList(),
    val max: List<Double> = emptyList(),
    val position: List<Double> = emptyList(),
    val extruder: String = "extruder",
) {
    fun homed(axis: Char): Boolean = homedAxes.contains(axis, ignoreCase = true)
    val allHomed: Boolean get() = homed('x') && homed('y') && homed('z')
}

data class GcodeMove(
    val speedFactor: Double? = null,
    val extrudeFactor: Double? = null,
    val zOffset: Double? = null,
    /** Where the file's zero is on the bed, usually 0, 0. */
    val origin: Point = Point(0.0, 0.0),
    val gcodePosition: List<Double> = emptyList(),
)

data class ExcludeObject(val name: String, val center: Point?, val polygon: List<Point>)

data class ExcludeObjects(
    val objects: List<ExcludeObject> = emptyList(),
    val excluded: Set<String> = emptySet(),
    val current: String? = null,
)

data class MeshStatus(
    val profile: String = "",
    val min: Point? = null,
    val max: Point? = null,
    /** Rows run from the front (lowest Y) to the back, columns from left to right. */
    val probed: List<List<Double>> = emptyList(),
    val profiles: List<String> = emptyList(),
) {
    val loaded: Boolean get() = probed.isNotEmpty() && probed.first().isNotEmpty()
}

/** One entry of `screws_tilt_adjust.results`, exactly as Klipper reports it. */
data class ScrewReading(val z: Double, val sign: String, val adjust: String, val isBase: Boolean)

data class ScrewsStatus(val error: Boolean = false, val maxDeviation: Double? = null, val results: Map<String, ScrewReading> = emptyMap())

data class FilamentSensor(val key: String, val detected: Boolean?, val enabled: Boolean) {
    val name: String get() = key.substringAfter(' ', key)
}

/** The parts of Klipper's status that the app uses. Fields are null or empty when the printer does not report them. */
data class Status(
    val print: PrintStats = PrintStats(),
    val sd: VirtualSd = VirtualSd(),
    val toolhead: Toolhead = Toolhead(),
    val move: GcodeMove = GcodeMove(),
    val livePosition: List<Double> = emptyList(),
    val heaters: Map<String, Heater> = emptyMap(),
    val fan: Double? = null,
    val idleState: String? = null,
    val exclude: ExcludeObjects = ExcludeObjects(),
    val mesh: MeshStatus = MeshStatus(),
    val screws: ScrewsStatus = ScrewsStatus(),
    val sensors: List<FilamentSensor> = emptyList(),
    val saveConfigPending: Boolean = false,
    /** Sections of the config with changes that are not saved yet, such as "bed_mesh default". Null when Klipper does not list them. */
    val unsavedSections: Set<String>? = null,
    val webhooksState: String? = null,
    val webhooksMessage: String? = null,
) {
    val nozzle: Heater? get() = heaters[toolhead.extruder] ?: heaters["extruder"]
    val bed: Heater? get() = heaters["heater_bed"]

    /** The loaded mesh is lost with the next restart unless the config is saved first. */
    val meshUnsaved: Boolean get() = saveConfigPending && mesh.loaded && (unsavedSections?.contains("bed_mesh ${mesh.profile}") ?: true)

    /** True while G-code runs outside a print, for example homing or a macro. */
    val busy: Boolean get() = idleState == "Printing" && !print.state.active
}

/**
 * Holds Klipper's status objects and merges updates into them. Moonraker sends only fields that changed, each with its
 * complete new value, so merging is one level deep: replace the named fields and keep the rest.
 */
class StatusTree(private val faults: Faults = Faults.None) {
    private var tree: Map<String, JsonObject> = emptyMap()
    var status: Status = Status()
        private set

    fun reset(full: JsonObject): Status {
        tree = emptyMap()
        status = Status()
        return merge(full)
    }

    fun merge(diff: JsonObject): Status {
        val next = LinkedHashMap(tree)
        val changed = ArrayList<String>(diff.size)
        for ((name, fields) in diff) {
            val f = fields as? JsonObject ?: continue
            val old = next[name]
            next[name] = if (old == null) f else JsonObject(old + f)
            changed += name
        }
        tree = next
        var s = status
        for (name in changed) {
            val fields = next.getValue(name)
            // Without a vital part there is no status at all: what it said before may be over, and a guess could allow what must not be.
            s = if (name in VITAL) read(s, name, fields) else faults.sparing("read the printer's $name", { without(s, name) }) { read(s, name, fields) }
        }
        status = s
        return s
    }

    private fun read(s: Status, name: String, o: JsonObject): Status = when {
        name == "print_stats" -> s.copy(print = printStats(o))
        name == "virtual_sdcard" -> s.copy(
            sd = VirtualSd((o.num("progress") ?: 0.0).coerceIn(0.0, 1.0), o.long("file_position") ?: 0, o.long("file_size") ?: 0),
        )
        name == "toolhead" -> s.copy(
            toolhead = Toolhead(
                homedAxes = o.str("homed_axes").orEmpty(),
                min = o.arr("axis_minimum")?.nums().orEmpty(),
                max = o.arr("axis_maximum")?.nums().orEmpty(),
                position = o.arr("position")?.nums().orEmpty(),
                extruder = o.str("extruder")?.takeIf { it.isNotEmpty() } ?: "extruder",
            ),
        )
        name == "gcode_move" -> s.copy(
            move = GcodeMove(
                speedFactor = o.num("speed_factor"),
                extrudeFactor = o.num("extrude_factor"),
                zOffset = o.arr("homing_origin")?.getOrNull(2).num(),
                origin = point(o["homing_origin"]) ?: Point(0.0, 0.0),
                gcodePosition = o.arr("gcode_position")?.nums().orEmpty(),
            ),
        )
        name == "motion_report" -> s.copy(livePosition = o.arr("live_position")?.nums().orEmpty())
        name == "fan" -> s.copy(fan = o.num("speed"))
        name == "idle_timeout" -> s.copy(idleState = o.str("state"))
        name == "exclude_object" -> s.copy(exclude = excludeObjects(o))
        name == "bed_mesh" -> s.copy(mesh = mesh(o))
        name == "screws_tilt_adjust" -> s.copy(screws = screws(o))
        name == "configfile" -> s.copy(saveConfigPending = o.bool("save_config_pending") ?: false, unsavedSections = o.obj("save_config_pending_items")?.keys)
        name == "webhooks" -> s.copy(webhooksState = o.str("state"), webhooksMessage = o.str("state_message"))
        name == "heater_bed" || name == "extruder" || EXTRUDER.matches(name) -> s.copy(
            heaters = s.heaters + (name to Heater(o.num("temperature"), o.num("target"), o.num("power"), o.bool("can_extrude"))),
        )
        name.startsWith("filament_switch_sensor ") || name.startsWith("filament_motion_sensor ") -> {
            val sensor = FilamentSensor(name, o.bool("filament_detected"), o.bool("enabled") ?: true)
            s.copy(sensors = (s.sensors.filter { it.key != name } + sensor).sortedBy { it.key })
        }
        else -> s
    }

    /** As if the printer did not report [name]. What it said before may not be true any more. */
    private fun without(s: Status, name: String): Status = when (name) {
        "gcode_move" -> s.copy(move = GcodeMove())
        "motion_report" -> s.copy(livePosition = emptyList())
        "fan" -> s.copy(fan = null)
        "exclude_object" -> s.copy(exclude = ExcludeObjects())
        "bed_mesh" -> s.copy(mesh = MeshStatus())
        "screws_tilt_adjust" -> s.copy(screws = ScrewsStatus())
        "configfile" -> s.copy(saveConfigPending = false, unsavedSections = null)
        else -> s.copy(heaters = s.heaters - name, sensors = s.sensors.filter { it.key != name })
    }

    companion object {
        /** The rules about what may be sent, and the progress, rest on these. */
        private val VITAL = setOf("webhooks", "print_stats", "virtual_sdcard", "toolhead", "idle_timeout")
        private val EXTRUDER = Regex("extruder[0-9]+")

        fun printStats(o: JsonObject): PrintStats {
            val info = o.obj("info")
            return PrintStats(
                state = PrintState.of(o.str("state")),
                filename = o.str("filename").orEmpty(),
                message = o.str("message").orEmpty(),
                totalDuration = o.num("total_duration") ?: 0.0,
                printDuration = o.num("print_duration") ?: 0.0,
                filamentUsed = o.num("filament_used") ?: 0.0,
                currentLayer = info?.int("current_layer"),
                totalLayer = info?.int("total_layer"),
            )
        }

        private fun point(e: JsonElement?): Point? {
            val n = (e as? JsonArray)?.nums() ?: return null
            return if (n.size >= 2) Point(n[0], n[1]) else null
        }

        private fun excludeObjects(o: JsonObject) = ExcludeObjects(
            objects = o.arr("objects").orEmpty().mapNotNull { e ->
                val x = e as? JsonObject ?: return@mapNotNull null
                val name = x.str("name") ?: return@mapNotNull null
                ExcludeObject(name, point(x["center"]), x.arr("polygon").orEmpty().mapNotNull { point(it) })
            },
            excluded = o.arr("excluded_objects").orEmpty().mapNotNull { (it as? kotlinx.serialization.json.JsonPrimitive)?.content }.toSet(),
            current = o.str("current_object"),
        )

        private fun mesh(o: JsonObject): MeshStatus {
            val rows = o.arr("probed_matrix")?.matrix().orEmpty().filter { it.isNotEmpty() }
            val even = rows.isNotEmpty() && rows.all { it.size == rows.first().size }
            return MeshStatus(
                profile = o.str("profile_name").orEmpty(),
                min = point(o["mesh_min"]),
                max = point(o["mesh_max"]),
                probed = if (even) rows else emptyList(),
                profiles = o.obj("profiles")?.keys?.sorted().orEmpty(),
            )
        }

        fun screws(o: JsonObject) = ScrewsStatus(
            error = o.bool("error") ?: false,
            maxDeviation = o.num("max_deviation"),
            results = o.obj("results").orEmpty().mapNotNull { (key, e) ->
                val r = e as? JsonObject ?: return@mapNotNull null
                val z = r.num("z") ?: return@mapNotNull null
                key to ScrewReading(z, r.str("sign").orEmpty(), r.str("adjust").orEmpty(), r.bool("is_base") ?: false)
            }.toMap(),
        )
    }
}
