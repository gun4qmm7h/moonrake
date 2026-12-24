package app.moonrake.core.control

import app.moonrake.core.macros.Effect
import app.moonrake.core.model.PrintState
import app.moonrake.core.model.PrinterInfo
import app.moonrake.core.model.Status

/** Things that are only allowed in some printer states. */
enum class Act {
    Jog, Home, Extrude, Filament, MotorsOff, StartPrint, MeshCalibrate, MeshLoad, LevelBed, HeatBedForLevel, SaveConfig, Restart, Pause, Resume, Cancel,
}

/**
 * One place that decides what may be sent. The screens use it to disable controls, and [Controls] checks it again at
 * the moment of sending, because the state can change between drawing a button and pressing it.
 */
object Rules {
    /**
     * Null when allowed, otherwise the reason in plain words. [ownMove] is true while the printer is only busy with a
     * jog or extrusion from this app, which must not block the next one.
     */
    fun block(act: Act, status: Status?, info: PrinterInfo?, ownMove: Boolean = false): String? {
        if (status == null || info == null) return "Not connected to the printer"
        val p = status.print.state
        val printing = p == PrintState.Printing
        val paused = p == PrintState.Paused
        val busy = status.busy && !ownMove
        return when (act) {
            Act.Jog -> if (p.active) "Not while a print is running" else if (busy) "The printer is busy" else null
            Act.Home -> if (p.active) "Not while a print is running" else if (status.busy) "The printer is busy" else null
            // Changing filament during a pause needs the extruder, so only a moving print blocks these two.
            Act.Extrude -> when {
                printing -> "Not while a print is running"
                !info.hasExtruder -> "No extruder"
                busy -> "The printer is busy"
                !hotEnough(status, info) -> "Nozzle is below ${info.minExtrudeTemp.toInt()}\u00B0"
                else -> null
            }
            Act.Filament -> if (printing) "Pause the print first" else if (status.busy) "The printer is busy" else null
            Act.MotorsOff -> if (p.active) "Not while a print is running" else if (status.busy) "The printer is busy" else null
            Act.StartPrint -> if (printing || paused) "A print is already running" else if (status.busy) "The printer is busy" else null
            Act.MeshCalibrate, Act.LevelBed, Act.MeshLoad, Act.HeatBedForLevel ->
                if (p.active) "Not while a print is running" else if (status.busy && act != Act.HeatBedForLevel) "The printer is busy" else null
            Act.SaveConfig -> if (p.active) "Not while a print is running: Klipper restarts" else if (status.busy) "The printer is busy" else null
            Act.Restart -> if (p.active) "Not while a print is running" else null
            Act.Pause -> if (printing) null else "Nothing is printing"
            Act.Resume -> if (paused) null else "The print is not paused"
            Act.Cancel -> if (p.active) null else "Nothing is printing"
        }
    }

    fun hotEnough(status: Status, info: PrinterInfo): Boolean {
        val n = status.nozzle ?: return false
        return n.canExtrude ?: ((n.temperature ?: 0.0) >= info.minExtrudeTemp)
    }

    fun axisHomed(status: Status, axis: Char): Boolean = status.toolhead.homed(axis)
}

/** What to warn about before a console command or macro is sent. */
enum class Caution { None, WhilePrinting, Moves, Stops, Restarts }

object Commands {
    private val MOVES = setOf(
        "G0", "G1", "G2", "G3", "G28", "G29", "G30", "G32", "FORCE_MOVE", "BED_MESH_CALIBRATE", "SCREWS_TILT_CALCULATE",
        "BED_SCREWS_ADJUST", "PROBE", "PROBE_ACCURACY", "PROBE_CALIBRATE", "Z_TILT_ADJUST", "QUAD_GANTRY_LEVEL", "DELTA_CALIBRATE",
        "Z_ENDSTOP_CALIBRATE", "MANUAL_PROBE", "TESTZ", "STEPPER_BUZZ", "MANUAL_STEPPER", "AXIS_TWIST_COMPENSATION_CALIBRATE",
        "SHAPER_CALIBRATE", "TEST_RESONANCES", "SET_KINEMATIC_POSITION", "SDCARD_PRINT_FILE", "RESUME", "M24", "ZPROBE",
    )
    private val RESTARTS = setOf("RESTART", "FIRMWARE_RESTART", "SAVE_CONFIG")

    private val WORD = Regex("""^(?:N[0-9]+\s*)?([A-Z_]+[0-9.]*)""")

    /**
     * The command in a line, read the way Klipper does it: a comment, a line number such as N10 and a checksum do not
     * count, and nothing needs to separate a G or M number from what follows. "n5m112*33 ;now" is M112.
     */
    fun word(line: String): String {
        val t = line.substringBefore(';').trim().uppercase()
        return WORD.find(t)?.groupValues?.get(1) ?: t
    }

    fun isEmergencyStop(line: String): Boolean = word(line) == "M112"

    fun restarts(line: String): Boolean = word(line) in RESTARTS

    /** True for a command [word] that is known to move the printer. Macros can hide more, see [app.moonrake.core.macros.Macro.effects]. */
    fun moves(word: String): Boolean = word in MOVES

    /** With [info] it also knows which of the printer's macros move it. */
    fun caution(line: String, print: PrintState?, info: PrinterInfo? = null): Caution {
        val w = word(line)
        return when {
            w == "M112" -> Caution.Stops
            w in RESTARTS -> Caution.Restarts
            print?.active == true -> Caution.WhilePrinting
            w in MOVES || info?.macro(w)?.effects?.contains(Effect.Moves) == true -> Caution.Moves
            else -> Caution.None
        }
    }
}
