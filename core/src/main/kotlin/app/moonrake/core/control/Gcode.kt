package app.moonrake.core.control

import app.moonrake.core.macros.MacroParam
import java.math.BigDecimal
import java.math.RoundingMode
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/** Thrown instead of sending something that could be read as more than one command, or as a different one. */
class UnsafeInput(message: String) : IllegalArgumentException(message)

/**
 * Builds every G-code line the app sends on its own. Numbers are always written with "." and without exponents
 * whatever the phone's language, and are limited to what the printer allows. Text taken from files, objects or the
 * keyboard is quoted, or refused when Klipper has no way to quote it.
 */
object Gcode {
    const val SPEED_MIN = 10
    const val SPEED_MAX = 300
    const val FLOW_MIN = 50
    const val FLOW_MAX = 150
    const val Z_STEP_MAX = 0.1
    const val Z_OFFSET_MAX = 2.0

    fun decimal(v: Double, places: Int): String {
        if (!v.isFinite()) throw UnsafeInput("Not a number")
        val d = BigDecimal(v).setScale(places, RoundingMode.HALF_UP).stripTrailingZeros()
        return if (d.signum() == 0) "0" else d.toPlainString()
    }

    /** Off is 0. Anything above the configured maximum is limited to it. */
    fun heater(name: String, target: Double, maxTemp: Double?): String {
        if (!NAME.matches(name)) throw UnsafeInput("Unknown heater")
        val limit = maxTemp ?: throw UnsafeInput("The printer did not report a limit for this heater")
        return "SET_HEATER_TEMPERATURE HEATER=$name TARGET=${decimal(target.coerceIn(0.0, limit), 0)}"
    }

    fun fan(fraction: Double): String = "M106 S${(limit(fraction, 0.0, 1.0) * 255).roundToInt()}"
    fun speed(percent: Int): String = "M220 S${percent.coerceIn(SPEED_MIN, SPEED_MAX)}"
    fun flow(percent: Int): String = "M221 S${percent.coerceIn(FLOW_MIN, FLOW_MAX)}"

    /** Babystep. [current] is the offset now in force, so the total can be limited as well as the step. */
    fun zAdjust(step: Double, current: Double, homed: Boolean): String {
        val s = limit(step, -Z_STEP_MAX, Z_STEP_MAX)
        val allowed = limit(current + s, -Z_OFFSET_MAX, Z_OFFSET_MAX) - current
        // MOVE applies the change at once; Klipper refuses that on an axis that is not homed.
        return "SET_GCODE_OFFSET Z_ADJUST=${decimal(allowed, 3)} MOVE=${if (homed) 1 else 0}"
    }

    fun zReset(homed: Boolean): String = "SET_GCODE_OFFSET Z=0 MOVE=${if (homed) 1 else 0}"

    fun home(axes: String = ""): String {
        val a = axes.uppercase()
        if (a.any { it !in "XYZ" }) throw UnsafeInput("Unknown axis")
        return if (a.isEmpty() || a.length == 3) "G28" else "G28 " + a.toList().distinct().joinToString(" ")
    }

    /**
     * How far a jog may really go from [position]. Z is never taken below 0 here: many configs allow a few millimetres
     * under the bed for probing, which would drive the nozzle into it.
     */
    fun jogDistance(axis: Char, distance: Double, position: Double, axisMin: Double, axisMax: Double): Double {
        val low = if (axis.uppercaseChar() == 'Z') max(axisMin, 0.0) else axisMin
        if (!distance.isFinite() || !position.isFinite() || axisMax <= low) return 0.0
        // Never further than asked and never the other way, even if the axis is already outside.
        val d = if (distance > 0) min(distance, axisMax - position).coerceAtLeast(0.0) else max(distance, low - position).coerceAtMost(0.0)
        return if (abs(d) < 0.005) 0.0 else d
    }

    fun jog(axis: Char, distance: Double, mmPerSecond: Double): String {
        val a = axis.uppercaseChar()
        if (a !in "XYZ") throw UnsafeInput("Unknown axis")
        return relative("G91", "G1 $a${decimal(distance, 3)} F${decimal(mmPerSecond.coerceIn(0.1, 1000.0) * 60, 0)}")
    }

    fun extrude(mm: Double, mmPerSecond: Double, maxDistance: Double, maxSpeed: Double?): String {
        val d = limit(mm, -maxDistance, maxDistance)
        val s = limit(mmPerSecond, 0.1, maxSpeed?.coerceAtLeast(0.1) ?: 100.0)
        return relative("M83", "G1 E${decimal(d, 2)} F${decimal(s * 60, 0)}")
    }

    /** Leaves absolute/relative mode and feed rate as they were. */
    private fun relative(mode: String, move: String) =
        "SAVE_GCODE_STATE NAME=_moonrake\n$mode\n$move\nRESTORE_GCODE_STATE NAME=_moonrake"

    const val MOTORS_OFF = "M84"
    const val SCREWS = "SCREWS_TILT_CALCULATE"
    const val MESH = "BED_MESH_CALIBRATE"
    const val MESH_CLEAR = "BED_MESH_CLEAR"
    const val SAVE_CONFIG = "SAVE_CONFIG"

    fun meshLoad(profile: String): String = "BED_MESH_PROFILE LOAD=${quote(profile)}"

    fun exclude(objectName: String): String = "EXCLUDE_OBJECT NAME=${quote(objectName)}"

    /** Parameters left empty are not sent, so the macro falls back to its own default. */
    fun macro(name: String, values: Map<String, String> = emptyMap(), known: List<MacroParam> = emptyList()): String {
        if (!NAME.matches(name)) throw UnsafeInput("This macro name cannot be sent safely")
        val order = known.map { it.name } + values.keys.filter { k -> known.none { it.name == k } }
        val parts = order.mapNotNull { k ->
            val v = values[k]?.trim().orEmpty()
            if (v.isEmpty()) return@mapNotNull null
            if (!NAME.matches(k)) throw UnsafeInput("Unknown parameter")
            "$k=${quote(v)}"
        }
        return (listOf(name) + parts).joinToString(" ")
    }

    /**
     * Klipper reads parameters with shell-like quoting, after cutting the line at `#`, `*` or `;`. Those three and
     * line breaks cannot be escaped, so text with them is refused.
     */
    fun quote(text: String): String {
        if (text.isEmpty()) throw UnsafeInput("Empty value")
        if (text.any { it.isISOControl() || it == '\u2028' || it == '\u2029' }) throw UnsafeInput("The text contains a line break or control character")
        if (text.any { it in "#*;" }) throw UnsafeInput("Klipper cannot take text with #, * or ;")
        if (PLAIN.matches(text)) return text
        return "\"" + text.replace("\\", "\\\\").replace("\"", "\\\"") + "\""
    }

    /** One typed console line. A pasted line break must not smuggle in a second command. */
    fun console(text: String): String {
        val t = text.trim()
        if (t.isEmpty()) throw UnsafeInput("Nothing to send")
        if (t.any { it == '\n' || it == '\r' || it == '\u0085' || it == '\u2028' || it == '\u2029' }) throw UnsafeInput("One command at a time")
        if (t.any { it.isISOControl() && it != '\t' }) throw UnsafeInput("The text contains a control character")
        return t
    }

    /**
     * Moonraker puts the name between double quotes into a G-code line itself. It escapes double quotes in the name, but no
     * backslashes, so a name with one of those could break out and is refused here. Klipper before version 0.13 cannot
     * read # * and ; even between quotes.
     */
    fun filePath(path: String): String {
        if (path.isBlank()) throw UnsafeInput("No file name")
        if (path.any { it.isISOControl() || it == '\u2028' || it == '\u2029' }) throw UnsafeInput("The file name contains a line break or control character")
        if (path.any { it in "\\#*;" }) throw UnsafeInput("Rename the file first: Klipper cannot open names with \\ # * or ;")
        if (path.split('/').any { it == ".." || it == "." }) throw UnsafeInput("Not a valid file path")
        return path.trimStart('/')
    }

    private fun limit(v: Double, low: Double, high: Double): Double {
        if (!v.isFinite()) throw UnsafeInput("Not a number")
        return min(max(v, low), high)
    }

    private val NAME = Regex("[A-Za-z_][A-Za-z0-9_]*")
    private val PLAIN = Regex("[A-Za-z0-9_.,:+/-]+")
}
