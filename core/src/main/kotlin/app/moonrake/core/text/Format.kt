package app.moonrake.core.text

import java.math.BigDecimal
import java.math.RoundingMode
import kotlin.math.abs
import kotlin.math.floor
import kotlin.math.roundToLong

/** Text for people. Always "." as the decimal mark, so it reads the same as Klipper's own output. */
object Format {
    const val MINUS = "\u2212"
    const val NONE = "\u2013"

    fun fixed(v: Double, places: Int): String {
        if (!v.isFinite()) return NONE
        val d = BigDecimal(v).setScale(places, RoundingMode.HALF_UP)
        val t = d.abs().toPlainString()
        return if (d.signum() < 0) MINUS + t else t
    }

    fun signed(v: Double, places: Int): String {
        val t = fixed(v, places)
        return if (v > 0 && t.any { it in '1'..'9' }) "+$t" else t
    }

    fun degrees(v: Double?): String = if (v == null) NONE else fixed(v, 0) + "\u00B0"

    fun percent(fraction: Double?): String = if (fraction == null) NONE else "${(fraction * 100).roundToLong()}%"

    /** Print progress is rounded down, so it never shows 100% before the print is over. */
    fun progress(fraction: Double, finished: Boolean): Int =
        if (finished) 100 else floor(fraction.coerceIn(0.0, 1.0) * 100 + 1e-9).toInt().coerceAtMost(99)

    /** "51 min", "1 h 12 min", "1 d 3 h". Rounds to the nearest minute. */
    fun duration(seconds: Double): String {
        val m = (seconds.coerceAtLeast(0.0) / 60).roundToLong()
        val h = m / 60
        val d = h / 24
        return when {
            m < 60 -> "$m min"
            h < 24 -> if (m % 60 == 0L) "$h h" else "$h h ${m % 60} min"
            else -> if (h % 24 == 0L) "$d d" else "$d d ${h % 24} h"
        }
    }

    fun left(seconds: Double?): String = when {
        seconds == null -> "Working out time left"
        seconds < 45 -> "Less than a minute left"
        else -> duration(seconds) + " left"
    }

    fun bytes(n: Long): String = when {
        n < 1_000 -> "$n B"
        n < 1_000_000 -> "${n / 1_000} kB"
        n < 1_000_000_000 -> fixed(n / 1e6, 1) + " MB"
        else -> fixed(n / 1e9, 1) + " GB"
    }

    /** Filament length from millimetres. */
    fun metres(mm: Double): String = if (abs(mm) >= 100_000) fixed(mm / 1000, 0) + " m" else fixed(mm / 1000, 1) + " m"

    /** "folder/part_v1.gcode" becomes "part_v1". */
    fun fileTitle(path: String): String {
        val name = path.substringAfterLast('/')
        val dot = name.lastIndexOf('.')
        return if (dot > 0 && name.substring(dot + 1).lowercase() in setOf("gcode", "g", "gco", "ufp", "nc", "bgcode")) name.substring(0, dot) else name
    }

    /** "front left" becomes "Front left". */
    fun sentence(s: String): String = s.trim().replaceFirstChar { it.uppercase() }
}
