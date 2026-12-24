package app.moonrake.core.print

import app.moonrake.core.files.FileMeta
import app.moonrake.core.model.Status
import kotlin.math.ceil

/** Where a print stands. */
data class PrintProgress(
    /** Share of the G-code between its first and last move that has been read, 0 to 1. */
    val fraction: Double,
    /** Seconds left, or null while there is nothing to base an estimate on. */
    val remaining: Double?,
    val layer: Int?,
    val layers: Int?,
    val height: Double?,
)

object Progress {
    /**
     * Same measure as Mainsail's default ("file-relative"), so both show the same percentage: position between the
     * slicer's header and footer, which would otherwise skew small files.
     */
    fun fraction(status: Status, meta: FileMeta?): Double {
        val start = meta?.gcodeStart
        val end = meta?.gcodeEnd
        if (meta == null || meta.path != status.print.filename || start == null || end == null || end <= start) return status.sd.progress
        val pos = status.sd.position
        return when {
            pos <= start -> 0.0
            pos >= end -> 1.0
            else -> (pos - start).toDouble() / (end - start)
        }
    }

    fun of(status: Status, meta: FileMeta?): PrintProgress {
        val m = meta?.takeIf { it.path == status.print.filename }
        val f = fraction(status, m)
        // Bytes read and filament used both stand in for "work done". Averaging them evens out dense and sparse areas.
        val used = m?.filamentTotal?.takeIf { it > 0 }?.let { (status.print.filamentUsed / it).coerceIn(0.0, 1.0) }
        val work = if (used != null && f > 0 && f < 1) (f + used) / 2 else f
        return PrintProgress(
            fraction = f,
            remaining = Estimate.remaining(status.print.printDuration, work, m?.estimatedTime),
            layer = Layers.current(status, m),
            layers = Layers.total(status, m),
            height = status.move.gcodePosition.getOrNull(2),
        )
    }
}

/**
 * Time left. Two sources, each good at a different stage:
 *  - the slicer's total time is there from the first second, but does not know how this printer really performs;
 *  - the pace so far (time spent / work done) includes that, but jumps around while little has been printed.
 * So the slicer leads at the start and the measured pace takes over by the halfway point. Mainsail offers both as
 * separate figures and averages them for its ETA, which lands in the same range.
 */
object Estimate {
    private const val PACE_FROM = 0.02
    private const val PACE_FULL = 0.50
    private const val MIN_WORK = 0.01
    private const val MIN_SECONDS = 60.0

    fun remaining(printed: Double, work: Double, slicerTotal: Double?): Double? {
        val w = work.coerceIn(0.0, 1.0)
        if (w >= 1.0) return 0.0
        val slicer = slicerTotal?.takeIf { it > 0 }?.let { it * (1 - w) }
        val pace = if (w >= MIN_WORK && printed >= MIN_SECONDS) printed * (1 - w) / w else null
        return when {
            slicer != null && pace != null -> {
                val trust = ((w - PACE_FROM) / (PACE_FULL - PACE_FROM)).coerceIn(0.0, 1.0)
                pace * trust + slicer * (1 - trust)
            }
            slicer != null -> slicer
            // Without a slicer time, wait until the pace means something.
            pace != null && w >= 0.03 -> pace
            else -> null
        }
    }
}

object Layers {
    /** The slicer's count when it sets SET_PRINT_STATS_INFO or stores one, else worked out from the heights. */
    fun total(status: Status, meta: FileMeta?): Int? =
        status.print.totalLayer?.takeIf { it > 0 }
            ?: meta?.layerCount?.takeIf { it > 0 }
            ?: meta?.objectHeight?.let { number(it, meta.firstLayerHeight, meta.layerHeight) }?.takeIf { it > 0 }

    fun current(status: Status, meta: FileMeta?): Int? {
        status.print.currentLayer?.let { if (status.print.totalLayer != null) return it }
        if (status.print.printDuration <= 0) return null
        val z = status.move.gcodePosition.getOrNull(2) ?: return null
        val n = number(z, meta?.firstLayerHeight, meta?.layerHeight) ?: return null
        val top = total(status, meta) ?: return n.coerceAtLeast(1)
        return n.coerceIn(1, top)
    }

    /** The small allowance keeps 1.96 mm from landing on layer 13 instead of 12 through floating-point error. */
    fun number(z: Double, first: Double?, layer: Double?): Int? {
        if (layer == null || layer <= 0) return null
        val f = first?.takeIf { it > 0 } ?: layer
        return ceil((z - f) / layer + 1 - 1e-3).toInt().coerceAtLeast(0)
    }
}
