package app.moonrake.mock

/** Files, history, macros and config of the pretend printer. */
internal object MockData {
    private fun meta(time: Int, height: Double, grams: Double, layer: Double = 0.2, type: String = "PLA", size: Long) = mapOf(
        "slicer" to "PrusaSlicer", "slicer_version" to "2.9.7", "gcode_start_byte" to 909, "gcode_end_byte" to size - 15_400,
        "object_height" to height, "estimated_time" to time, "layer_height" to layer, "first_layer_height" to 0.2,
        "first_layer_extr_temp" to if (type == "PETG") 240.0 else 215.0, "first_layer_bed_temp" to if (type == "PETG") 80.0 else 60.0,
        "filament_name" to "Generic $type", "filament_type" to type, "filament_total" to grams * 335, "filament_weight_total" to grams,
    )

    private fun file(path: String, size: Long, modified: Double, time: Int, height: Double, grams: Double, layer: Double = 0.2, type: String = "PLA", picture: Int? = 0) =
        MockFile(path, size, modified, meta(time, height, grams, layer, type, size), picture)

    fun files(): List<MockFile> = listOf(
        file("bracket_v4.gcode", 4_812_300, 1_798_060_000.0, 5_520, 20.0, 31.4, picture = 1),
        file("cable_clip.gcode", 912_400, 1_798_020_000.0, 1_260, 8.04, 4.1, 0.16, picture = 2),
        file("fan_duct.gcode", 6_204_118, 1_797_900_000.0, 9_840, 42.6, 38.0, type = "PETG", picture = 3),
        file("spool_holder.gcode", 14_880_222, 1_797_500_000.0, 21_300, 61.0, 118.2, picture = 4),
        MockFile("old_test.gcode", 88_000, 1_790_000_000.0),
        file("brackets/corner_left.gcode", 2_100_000, 1_797_300_000.0, 3_400, 15.0, 12.0, picture = 1),
        file("brackets/corner_right.gcode", 2_100_400, 1_797_300_100.0, 3_420, 15.0, 12.1, picture = 1),
        file("calibration/first_layer.gcode", 300_000, 1_796_300_000.0, 420, 0.2, 2.0, picture = null),
    )

    fun history(): List<MockJob> = listOf(
        MockJob("000059", "cable_clip.gcode", "completed", 1_798_020_100.0, 1_798_021_640.0, 1_330.0, 1_540.0, 1_373.0),
        MockJob("000058", "bracket_v4.gcode", "cancelled", 1_797_990_000.0, 1_797_991_800.0, 1_500.0, 1_800.0, 2_900.0),
        MockJob("000057", "fan_duct.gcode", "completed", 1_797_900_300.0, 1_797_911_000.0, 10_250.0, 10_700.0, 12_700.0),
        MockJob("000056", "spool_holder.gcode", "klippy_shutdown", 1_797_500_500.0, 1_797_504_000.0, 3_200.0, 3_500.0, 6_100.0),
        MockJob("000055", "deleted_part.gcode", "completed", 1_797_400_500.0, 1_797_404_000.0, 3_200.0, 3_500.0, 6_100.0),
    )

    fun objects() = listOf("PEG_1" to 82.0, "PEG_2" to 117.5, "PEG_3" to 153.0).map { (n, x) ->
        Triple(n, x to 117.5, listOf(x - 14 to 103.5, x + 14 to 103.5, x + 14 to 131.5, x - 14 to 131.5))
    } + Triple("CLIP_4", 117.5 to 160.0, listOf(95.0 to 150.0, 140.0 to 150.0, 128.0 to 170.0, 107.0 to 170.0))

    /** Name to description and body. The body matters: the app reads parameters from it. */
    val macros: Map<String, Pair<String, String>> = linkedMapOf(
        "PAUSE" to ("Pause the actual running print" to "PAUSE_BASE"),
        "RESUME" to ("Resume the actual running print" to "RESUME_BASE"),
        "CANCEL_PRINT" to ("Cancel the actual running print" to "CANCEL_PRINT_BASE"),
        "PRINT_START" to ("Heat, home, mesh, purge" to "{% set BED = params.BED|default(60)|float %}\n{% set EXTRUDER = params.EXTRUDER|default(210)|float %}\nM140 S{BED}"),
        "PRINT_END" to ("Retract, lift, heaters and motors off" to "M104 S0"),
        "LOAD_FILAMENT" to ("Heat and feed filament" to "{% set TEMP = params.TEMP|default(200)|float %}\nM109 S{TEMP}"),
        "UNLOAD_FILAMENT" to ("Heat and pull the filament out" to "{% set TEMP = params.TEMP|default(200)|float %}\nM109 S{TEMP}"),
        "M600" to ("Filament change: pause, park, unload" to "PAUSE"),
        "SHUTDOWN_WHEN_COOL" to ("Heaters off, wait, then shut down the host" to "M104 S0"),
        "ZPROBE" to ("Home and start the Z offset calibration" to "G28"),
        "LINE_PURGE" to ("Purge next to the print" to "G92 E0"),
        "SMART_PARK" to ("Park next to the print" to "G92 E0"),
        "SET_PAUSE_NEXT_LAYER" to ("Pause at the next layer change" to "{% set e = params.ENABLE|default(1)|int %}\n{% set m = params.MACRO|default('PAUSE') %}"),
        "SET_PAUSE_AT_LAYER" to ("Pause at a given layer" to "{% set e = params.ENABLE|int if params.ENABLE is defined else params.LAYER is defined %}\n{% set l = params.LAYER|default(0)|int %}"),
        "TIMELAPSE_RENDER" to ("Render the timelapse video" to "{action_respond_info(\"x\")}"),
        "_KAMP_Settings" to ("G-Code macro" to "M118 x"),
        "_CLIENT_EXTRUDE" to ("Internal helper" to "M118 x"),
    )

    val help: Map<String, String> = mapOf(
        "SCREWS_TILT_CALCULATE" to "Tool to help adjust bed leveling screws by calculating the number of turns to level it.",
        "BED_MESH_CALIBRATE" to "Perform Mesh Bed Leveling", "SAVE_CONFIG" to "Overwrite config file and restart",
        "SET_HEATER_TEMPERATURE" to "Sets a heater temperature", "EXCLUDE_OBJECT" to "Cancel moves inside a specified objects",
        "RESTART" to "Reload config file and restart host software", "FIRMWARE_RESTART" to "Restart firmware, host, and reload config",
    ) + macros.mapValues { it.value.first }

    fun settings(screws: List<MockScrew>, thread: String): Map<String, Any?> {
        val s = linkedMapOf<String, Any?>(
            "printer" to mapOf("kinematics" to "cartesian", "max_velocity" to 200.0, "max_accel" to 1000.0, "max_z_velocity" to 5.0),
            "extruder" to mapOf("min_temp" to 0.0, "max_temp" to 260.0, "min_extrude_temp" to 170.0, "max_extrude_only_distance" to 100.0, "max_extrude_only_velocity" to 53.2),
            "heater_bed" to mapOf("min_temp" to 0.0, "max_temp" to 110.0),
            "bltouch" to mapOf("x_offset" to -41.5, "y_offset" to -7.0, "z_offset" to 0.43, "samples" to 1),
            "bed_mesh" to mapOf("mesh_min" to listOf(15.0, 15.0), "mesh_max" to listOf(190.0, 215.0), "probe_count" to listOf(7, 7)),
            "idle_timeout" to mapOf("timeout" to 600.0),
            "filament_switch_sensor runout" to mapOf("pause_on_runout" to false),
        )
        if (screws.isNotEmpty()) {
            s["screws_tilt_adjust"] = screws.flatMapIndexed { i, x -> listOf("screw${i + 1}" to listOf(x.x, x.y), "screw${i + 1}_name" to x.name) }.toMap() +
                mapOf("screw_thread" to thread, "horizontal_move_z" to 10.0, "speed" to 100.0)
        }
        macros.forEach { (n, m) -> s["gcode_macro ${n.lowercase()}"] = mapOf("description" to m.first, "gcode" to m.second) }
        return s
    }
}
