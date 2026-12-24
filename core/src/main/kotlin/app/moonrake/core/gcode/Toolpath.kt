package app.moonrake.core.gcode

import kotlin.math.sqrt

/** Where something is, in the printer's millimetres. */
data class Spot(val x: Double, val y: Double, val z: Double)

/** One layer. Its moves start with number [first] and go on to the first one of the next layer. */
class Layer(val first: Int, /** Height of the nozzle, which is the top of the printed line. */ val z: Float, /** How thick its lines are. */ val height: Float)

/** The space that something takes. */
data class Box(val left: Float, val front: Float, val right: Float, val back: Float, val top: Float) {
    val width: Float get() = right - left
    val depth: Float get() = back - front
}

/**
 * The way of the nozzle through one file: a line with corners, kept in plain arrays because a large file has a million of
 * them. Move number i ends at corner i and starts at the one before. A place on the way is a number too: 7.25 is where a
 * quarter of move 8 is done.
 */
class Toolpath internal constructor(
    val corners: Int,
    val x: FloatArray,
    val y: FloatArray,
    val z: FloatArray,
    /** Where the command of a move ends in the file. Klipper reports this position once it has read the command. */
    private val ends: IntArray,
    private val kinds: ByteArray,
    private val parts: ByteArray,
    val layers: List<Layer>,
    /** Names of the objects as the file gives them to Klipper, in capitals. [part] 1 is the first one. */
    val names: List<String>,
    /** What gets printed, without lines drawn before the first layer to clean the nozzle. Null when nothing does. */
    val box: Box?,
    /** Red, green and blue of the filament, if the slicer wrote it down. */
    val color: Int?,
    /** How far the line may be off from the file, in millimetres. */
    val tolerance: Double,
    /** The file has more than this, but it did not fit. */
    val cut: Boolean,
) {
    /** The last place on the way. */
    val end: Double get() = (corners - 1).coerceAtLeast(0).toDouble()

    fun prints(move: Int): Boolean = kinds[move].toInt().let { it != TRAVEL && it != JUMP }

    /** From somewhere that the file does not tell, for example after homing. */
    fun jumps(move: Int): Boolean = kinds[move].toInt() == JUMP

    /** Width of the printed line in hundredths of a millimetre, or 0 where nothing is printed. */
    fun width(move: Int): Int = if (prints(move)) kinds[move].toInt() and 255 else 0

    /** The object that a move belongs to, or 0. */
    fun part(move: Int): Int = parts[move].toInt() and 255

    /** The layer of a move, counted from 0. */
    fun layerOf(move: Int): Int {
        var low = 0
        var high = layers.lastIndex
        while (low < high) {
            val mid = (low + high + 1) ushr 1
            if (layers[mid].first <= move) low = mid else high = mid - 1
        }
        return low
    }

    /** The last move of a layer. */
    fun lastOf(layer: Int): Int = if (layer < layers.lastIndex) layers[layer + 1].first - 1 else corners - 1

    /** The last corner whose command lies completely before [position] in the file, or 0. */
    fun readUpTo(position: Long): Int {
        var low = 0
        var high = corners - 1
        while (low < high) {
            val mid = (low + high + 1) ushr 1
            if (ends[mid] <= position) low = mid else high = mid - 1
        }
        return low
    }

    /** The last move that comes from the same command as [move]. An arc has many. */
    fun lastOfCommand(move: Int): Int {
        var i = move
        while (i + 1 < corners && ends[i + 1] == ends[move]) i++
        return i
    }

    fun at(place: Double): Spot {
        if (corners == 0) return Spot(0.0, 0.0, 0.0)
        val from = place.toInt().coerceIn(0, corners - 1)
        val to = minOf(from + 1, corners - 1)
        val f = (place - from).coerceIn(0.0, 1.0)
        fun mix(a: FloatArray) = a[from] + (a[to] - a[from]) * f
        return Spot(mix(x), mix(y), mix(z))
    }

    /** Length of a move in millimetres. A jump has none. */
    fun length(move: Int): Double {
        if (move !in 1 until corners || jumps(move)) return 0.0
        val dx = (x[move] - x[move - 1]).toDouble()
        val dy = (y[move] - y[move - 1]).toDouble()
        val dz = (z[move] - z[move - 1]).toDouble()
        return sqrt(dx * dx + dy * dy + dz * dz)
    }

    /** Millimetres from one place to a later one, or [limit] if it is further than that. */
    fun between(from: Double, to: Double, limit: Double = Double.MAX_VALUE): Double {
        var i = from.toInt()
        val last = to.toInt()
        if (i == last) return (to - from) * length(i + 1)
        var sum = (i + 1 - from) * length(i + 1)
        while (++i < last && sum < limit) sum += length(i + 1)
        if (sum < limit) sum += (to - last) * length(last + 1)
        return minOf(sum, limit)
    }

    /** The place that is [mm] further on, but not behind [goal]. */
    fun onward(from: Double, mm: Double, goal: Double): Double {
        var place = from
        var left = mm
        while (place < goal) {
            val i = place.toInt()
            val stop = minOf(i + 1.0, goal)
            val whole = length(i + 1)
            val step = (stop - place) * whole
            if (step > left) return place + left / whole
            left -= step
            place = stop
        }
        return goal
    }

    internal companion object {
        const val TRAVEL = 0
        const val JUMP = -1
    }
}
