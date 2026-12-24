package app.moonrake.core.print

import app.moonrake.core.model.PrintState
import kotlin.math.roundToInt

/** Colours of the progress ring, as opaque ARGB. The active tab uses the same one. */
object RingColor {
    const val SILVER: Int = 0xFFDFE4EC.toInt()
    const val AMBER: Int = 0xFFFFBE6B.toInt()
    const val GREEN: Int = 0xFF86D9A4.toInt()
    const val RED: Int = 0xFFFF8A7A.toInt()

    const val FADE_FROM = 0.80
    const val FADE_TO = 0.90

    fun of(state: PrintState, fraction: Double): Int = when (state) {
        PrintState.Complete -> GREEN
        PrintState.Error -> RED
        PrintState.Printing, PrintState.Paused -> progress(fraction)
        PrintState.Standby, PrintState.Cancelled -> SILVER
    }

    /** Silver up to 80%, amber from 90%, and an even blend in between with no visible step at either end. */
    fun progress(fraction: Double): Int {
        val t = ((fraction - FADE_FROM) / (FADE_TO - FADE_FROM)).let { if (it.isNaN()) 0.0 else it.coerceIn(0.0, 1.0) }
        return mix(SILVER, AMBER, t * t * (3 - 2 * t))
    }

    fun mix(a: Int, b: Int, t: Double): Int {
        fun ch(shift: Int): Int {
            val x = (a ushr shift) and 0xFF
            val y = (b ushr shift) and 0xFF
            return (x + (y - x) * t).roundToInt().coerceIn(0, 255) shl shift
        }
        return ch(24) or ch(16) or ch(8) or ch(0)
    }
}
