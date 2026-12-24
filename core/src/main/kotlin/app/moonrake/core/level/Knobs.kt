package app.moonrake.core.level

import app.moonrake.core.model.Point
import app.moonrake.core.model.PrinterInfo
import app.moonrake.core.model.ScrewConfig
import app.moonrake.core.model.ScrewReading
import app.moonrake.core.model.ScrewsConfig
import app.moonrake.core.text.Format
import kotlin.math.abs

/**
 * Reads the result of SCREWS_TILT_CALCULATE.
 *
 * What the numbers mean, from Klipper's source (klippy/extras/screws_tilt_adjust.py) and config reference:
 *  - `z` is the nozzle height at which the probe finds the bed, so a lower `z` means the bed is lower there.
 *  - The correction is `z(base) - z`. Positive means this corner has to come up.
 *  - For the CW-* threads "a clockwise rotation of the knob decreases the gap between the nozzle and the bed", so a
 *    corner that must come up gets `sign` CW. The CCW-* threads are the other way round.
 *  - One screw is the base. Everything is measured against it, so it stays as it is.
 *
 * Which way is clockwise, though? Klipper does not say from where, but the physics does. On these beds the knob is a nut
 * below a sprung plate. A normal right-hand nut tightens clockwise seen from its own side, that is from underneath, and
 * tightening pulls the plate down. Seen from above the same turn is counterclockwise. So "clockwise raises the bed", which
 * is what CW-M4 states, holds when looking down from above. The app says so next to every result and also names the
 * effect (corner up or down), which stays right even if a knob is fitted the other way round.
 */
data class KnobReading(
    val key: String,
    val name: String,
    /** Where the knob really is on the bed: the nozzle position plus the probe's offset. */
    val at: Point?,
    val z: Double,
    /** Millimetres this corner has to rise to match the reference. Negative means it has to come down. */
    val raise: Double,
    val direction: Direction,
    val turns: Turns,
    val isBase: Boolean,
) {
    val levelEnough: Boolean get() = isBase || abs(raise) <= Knobs.TOLERANCE_MM + 1e-9
}

data class Measurement(val knobs: List<KnobReading>, val takenAt: Long, val fromConsole: Boolean = false) {
    /** Highest minus lowest point across all knobs, the reference included. */
    val spread: Double get() = knobs.maxOf { it.z } - knobs.minOf { it.z }
    val levelEnough: Boolean get() = knobs.all { it.levelEnough }

    /** Largest correction first, the reference last. */
    val ordered: List<KnobReading> get() = knobs.sortedWith(compareBy<KnobReading> { it.isBase }.thenByDescending { abs(it.raise) })
}

object Knobs {
    /**
     * Close enough: 0.05 mm from the reference at every knob. Klipper's guide stops at about 6 minutes on the dial,
     * which is 0.05 mm with the M3 screws it assumes. Going by millimetres keeps the same result on coarser threads
     * (4.3 minutes on M4, 3 on M6), stays clear of a BLTouch's own scatter of roughly 0.01 to 0.02 mm, and is a quarter of
     * a 0.2 mm first layer, which the bed mesh evens out.
     */
    const val TOLERANCE_MM = 0.05

    /** Changes smaller than this say more about the probe than about the bed. */
    const val NOISE_MM = 0.02

    /** The config names the nozzle position that puts the probe over the screw, so the screw is at nozzle + offset. */
    fun physical(screw: ScrewConfig, probeOffset: Point?): Point? =
        probeOffset?.let { Point(screw.nozzle.x + it.x, screw.nozzle.y + it.y) }

    /** The name from the config, or the corner when the config gives none. */
    fun title(screw: ScrewConfig, all: List<ScrewConfig>): String {
        // "front left screw", as in Klipper's own example, reads better as "Front left".
        val name = screw.name.trim().replace(Regex("""\s+(?:screw|knob)$""", RegexOption.IGNORE_CASE), "")
        if (name.isNotEmpty() && !name.startsWith("screw at", ignoreCase = true)) return Format.sentence(name)
        val midX = (all.minOf { it.nozzle.x } + all.maxOf { it.nozzle.x }) / 2
        val midY = (all.minOf { it.nozzle.y } + all.maxOf { it.nozzle.y }) / 2
        val fb = if (screw.nozzle.y < midY) "Front" else "Back"
        return "$fb ${if (screw.nozzle.x < midX) "left" else "right"}"
    }

    /**
     * Combines the results with the config. Null when they do not belong together: a screw is missing or unknown, there
     * is not exactly one reference, or a value cannot be read. Showing half a result would send someone to a wrong knob.
     */
    fun read(results: Map<String, ScrewReading>, config: ScrewsConfig, info: PrinterInfo?, now: Long, fromConsole: Boolean = false): Measurement? {
        if (results.isEmpty() || results.keys != config.screws.map { it.key }.toSet()) return null
        val base = results.values.singleOrNull { it.isBase } ?: return null
        val knobs = config.screws.map { s ->
            val r = results.getValue(s.key)
            KnobReading(
                key = s.key,
                name = title(s, config.screws),
                at = physical(s, info?.probeOffset),
                z = r.z,
                raise = if (r.isBase) 0.0 else base.z - r.z,
                direction = Direction.of(r.sign) ?: return null,
                turns = Turns.parse(r.adjust) ?: return null,
                isBase = r.isBase,
            )
        }
        return Measurement(knobs, now, fromConsole)
    }

    /**
     * True when Klipper's direction fits the measured height and the configured thread. A mismatch would mean an
     * unexpected Klipper version, and then no direction should be trusted.
     */
    fun consistent(m: Measurement, thread: String): Boolean {
        val t = Thread.of(thread) ?: return true
        return m.knobs.all { k ->
            k.isBase || abs(k.raise) < 0.001 || (k.direction == Direction.Clockwise) == ((k.raise > 0) == t.clockwiseRaises)
        }
    }

    // Klipper prints, for the reference:  "front left (base) : x=73.0, y=38.5, z=2.48750"
    // and for the others:                 "back left : x=73.0, y=208.5, z=2.36000 : adjust CW 00:11"
    private val LINE = Regex(
        """^(?://\s*)?(.+?)( \(base\))? : x=(-?[0-9.]+), y=(-?[0-9.]+), z=(-?[0-9.]+)(?: : adjust (CW|CCW) ([0-9]+:[0-9]+))?\s*$""",
    )

    /** Fallback for Klipper versions without the structured results: reads the console lines of this run only. */
    fun fromConsole(lines: List<String>, config: ScrewsConfig): Map<String, ScrewReading> {
        val clockwise = Thread.of(config.thread)?.clockwiseRaises ?: true
        val out = LinkedHashMap<String, ScrewReading>()
        for (line in lines.flatMap { it.lines() }) {
            val m = LINE.find(line.trim()) ?: continue
            val x = m.groupValues[3].toDoubleOrNull() ?: continue
            val y = m.groupValues[4].toDoubleOrNull() ?: continue
            val z = m.groupValues[5].toDoubleOrNull() ?: continue
            // Coordinates are printed with one decimal and identify the screw better than a free-form name.
            val s = config.screws.firstOrNull { abs(it.nozzle.x - x) < 0.06 && abs(it.nozzle.y - y) < 0.06 } ?: continue
            val base = m.groupValues[2].isNotEmpty()
            if (!base && m.groupValues[7].isEmpty()) continue
            out[s.key] = ScrewReading(z, if (base) (if (clockwise) "CW" else "CCW") else m.groupValues[6], if (base) "00:00" else m.groupValues[7], base)
        }
        return out
    }

    private val PROBED = Regex("""^(?://\s*)?probe:? at (-?[0-9.]+),(-?[0-9.]+) (?:is|bed will contact at) z=""")

    /** The spot a probe report belongs to, or null for any other line. Several samples at one spot count once. */
    fun probedAt(line: String): String? = PROBED.find(line.trim())?.let { it.groupValues[1] + "," + it.groupValues[2] }
}

/** What re-measuring showed. */
enum class Trend { First, LevelEnough, Better, NoChange, Worse, WrongWay }

object Trends {
    /**
     * Compares two measurements. [turned] holds the knobs the user ticked off in between. If those corners moved
     * against the correction, the knobs were most likely turned the wrong way, which is worth saying before anything else.
     */
    fun of(previous: Measurement?, current: Measurement, turned: Set<String>): Trend {
        if (current.levelEnough) return Trend.LevelEnough
        if (previous == null) return Trend.First
        if (current.spread < previous.spread - Knobs.NOISE_MM) return Trend.Better
        var against = 0
        var along = 0
        for (k in previous.knobs) {
            if (k.key !in turned || k.isBase || abs(k.raise) <= Knobs.TOLERANCE_MM) continue
            val now = current.knobs.firstOrNull { it.key == k.key } ?: continue
            val moved = k.raise - now.raise // Positive when the corner came up against the reference.
            if (abs(moved) < Knobs.NOISE_MM) continue
            if ((moved > 0) == (k.raise > 0)) along++ else against++
        }
        if (against > 0 && against > along) return Trend.WrongWay
        return if (current.spread > previous.spread + Knobs.NOISE_MM) Trend.Worse else Trend.NoChange
    }
}
