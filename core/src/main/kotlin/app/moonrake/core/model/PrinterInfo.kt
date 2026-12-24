package app.moonrake.core.model

import app.moonrake.core.Faults
import app.moonrake.core.macros.Macro
import app.moonrake.core.macros.Macros
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/** A bed screw from `[screws_tilt_adjust]`. Coordinates are where the nozzle goes, as in the config. */
data class ScrewConfig(val key: String, val name: String, val nozzle: Point)

data class ScrewsConfig(val screws: List<ScrewConfig>, val thread: String)

data class MeshConfig(val min: Point?, val max: Point?, val countX: Int?, val countY: Int?)

/** What this printer can do and its limits, read from Klipper at connect time. Nothing here is hard-coded. */
data class PrinterInfo(
    val objects: Set<String> = emptySet(),
    val commands: Map<String, String> = emptyMap(),
    val nozzleMax: Double? = null,
    val bedMax: Double? = null,
    val minExtrudeTemp: Double = 170.0,
    val maxExtrudeDistance: Double = 50.0,
    val maxExtrudeSpeed: Double? = null,
    val maxVelocity: Double? = null,
    val maxZVelocity: Double? = null,
    val probe: String? = null,
    val probeOffset: Point? = null,
    val screws: ScrewsConfig? = null,
    val meshConfig: MeshConfig? = null,
    val idleTimeout: Double? = null,
    val macros: List<Macro> = emptyList(),
) {
    val hasBed: Boolean get() = "heater_bed" in objects
    val hasExtruder: Boolean get() = "extruder" in objects
    val hasFan: Boolean get() = "fan" in objects
    val hasMesh: Boolean get() = "bed_mesh" in objects
    val hasExclude: Boolean get() = "exclude_object" in objects
    /** Judged by the config, not by the status object, which older Klipper versions do not have. */
    val hasScrews: Boolean get() = screws != null
    val sensorKeys: List<String>
        get() = objects.filter { it.startsWith("filament_switch_sensor ") || it.startsWith("filament_motion_sensor ") }

    fun macro(name: String): Macro? = macros.firstOrNull { it.name.equals(name, ignoreCase = true) }
    fun hasCommand(name: String): Boolean = commands.keys.any { it.equals(name, ignoreCase = true) }

    companion object {
        /** Sections that act as a Z probe and carry an XY offset. */
        private val PROBES = listOf("bltouch", "probe", "smart_effector", "scanner", "cartographer", "beacon")
        private val PROBE_PREFIXES = listOf("probe_eddy_current ", "probe_eddy_ng ")

        fun read(objects: Collection<String>, settings: JsonObject, commands: Map<String, String>, faults: Faults = Faults.None): PrinterInfo {
            val extruder = settings.obj("extruder")
            val printer = settings.obj("printer")
            val probe = PROBES.firstOrNull { settings.obj(it)?.num("x_offset") != null }
                ?: settings.keys.firstOrNull { k -> PROBE_PREFIXES.any { k.startsWith(it) } && settings.obj(k)?.num("x_offset") != null }
            val offset = probe?.let { settings.obj(it) }?.let { p -> Point(p.num("x_offset") ?: 0.0, p.num("y_offset") ?: 0.0) }
            return PrinterInfo(
                objects = objects.toSet(),
                commands = commands,
                nozzleMax = extruder?.num("max_temp"),
                bedMax = settings.obj("heater_bed")?.num("max_temp"),
                minExtrudeTemp = extruder?.num("min_extrude_temp") ?: 170.0,
                maxExtrudeDistance = extruder?.num("max_extrude_only_distance") ?: 50.0,
                maxExtrudeSpeed = extruder?.num("max_extrude_only_velocity"),
                maxVelocity = printer?.num("max_velocity"),
                maxZVelocity = printer?.num("max_z_velocity"),
                probe = probe,
                probeOffset = offset,
                screws = screws(settings.obj("screws_tilt_adjust")),
                meshConfig = settings.obj("bed_mesh")?.let { mesh(it) },
                idleTimeout = settings.obj("idle_timeout")?.num("timeout"),
                macros = Macros.read(objects, settings, commands, faults),
            )
        }

        private fun screws(o: JsonObject?): ScrewsConfig? {
            if (o == null) return null
            val list = ArrayList<ScrewConfig>()
            var i = 1
            while (true) {
                val at = pair(o["screw$i"]) ?: break
                list += ScrewConfig("screw$i", o.str("screw${i}_name")?.trim().orEmpty(), at)
                i++
            }
            return if (list.size < 3) null else ScrewsConfig(list, o.str("screw_thread")?.trim()?.uppercase() ?: "CW-M3")
        }

        private fun mesh(o: JsonObject): MeshConfig {
            val count = o.arr("probe_count")?.nums() ?: o.num("probe_count")?.let { listOf(it) }
            return MeshConfig(pair(o["mesh_min"]), pair(o["mesh_max"]), count?.firstOrNull()?.toInt(), count?.lastOrNull()?.toInt())
        }

        /** Klipper reports parsed settings as lists, but older versions give "73, 38.5". */
        private fun pair(e: JsonElement?): Point? {
            val n = e.arr()?.nums()
                ?: (e as? JsonPrimitive)?.content?.split(',')?.map { it.trim().toDoubleOrNull() ?: return null }
                ?: return null
            return if (n.size >= 2) Point(n[0], n[1]) else null
        }
    }
}
