package app.moonrake.core.level

import app.moonrake.core.text.Format
import kotlin.math.abs
import kotlin.math.floor
import kotlin.math.roundToInt

/**
 * How far to turn a knob. Klipper writes this like a clock face, "turns:minutes": 01:15 is one full turn and 15 of the
 * 60 minutes round the dial, so one and a quarter turns. It is not 1.15 turns.
 */
data class Turns(val minutes: Int) {
    val turns: Double get() = minutes / 60.0
    val full: Int get() = minutes / 60
    val rest: Int get() = minutes % 60

    /** Klipper's own notation, for comparing with the console. */
    val clock: String get() = "%02d:%02d".format(java.util.Locale.ROOT, full, rest)

    /** For a small space: "\u00BC", "1\u215C", rounded to eighths like [words]. */
    val short: String
        get() {
            val eighths = (minutes / 7.5).roundToInt()
            val part = PARTS[eighths % 8]
            return if (eighths == 0) "<\u215B" else if (eighths < 8) part else "${eighths / 8}$part"
        }

    /** "a quarter turn", "just over half a turn", "1 full turn and a quarter". */
    val words: String
        get() {
            if (minutes == 0) return "no turn"
            if (minutes < 3) return "a tiny nudge"
            val eighth = (rest / 7.5).roundToInt() // 0 to 8
            val off = rest - eighth * 7.5
            val about = when {
                off > 1.5 -> "just over "
                off < -1.5 -> "just under "
                else -> ""
            }
            val turnsFull = if (eighth == 8) full + 1 else full
            val part = if (eighth == 8) 0 else eighth
            return if (turnsFull == 0) {
                if (part == 0) "a tiny nudge" else about + SHORT.getValue(part)
            } else {
                val whole = if (turnsFull == 1) "1 full turn" else "$turnsFull full turns"
                about + whole + if (part == 0) "" else " and " + AND.getValue(part)
            }
        }

    companion object {
        private val PARTS = listOf("", "\u215B", "\u00BC", "\u215C", "\u00BD", "\u215D", "\u00BE", "\u215E")
        private val SHORT = mapOf(
            1 to "an eighth of a turn", 2 to "a quarter turn", 3 to "three eighths of a turn", 4 to "half a turn",
            5 to "five eighths of a turn", 6 to "three quarters of a turn", 7 to "seven eighths of a turn",
        )
        private val AND = mapOf(
            1 to "an eighth", 2 to "a quarter", 3 to "three eighths", 4 to "a half", 5 to "five eighths", 6 to "three quarters", 7 to "seven eighths",
        )
        private val CLOCK = Regex("""^\s*([0-9]{1,3}):([0-9]{1,2})\s*$""")

        /** Klipper rounds minutes on their own, so "00:60" is possible and means one full turn. Null when malformed. */
        fun parse(adjust: String): Turns? {
            val m = CLOCK.find(adjust) ?: return null
            val min = m.groupValues[2].toInt()
            return if (min > 60) null else Turns(m.groupValues[1].toInt() * 60 + min)
        }
    }
}

/** Direction as Klipper gives it: seen from above, looking down on the bed. See [Knobs]. */
enum class Direction(val word: String) {
    Clockwise("clockwise"), Counterclockwise("counterclockwise");

    companion object {
        fun of(sign: String): Direction? = when (sign.trim().uppercase()) {
            "CW" -> Clockwise
            "CCW" -> Counterclockwise
            else -> null
        }
    }
}

/** A thread from `screw_thread`, for example CW-M4. */
data class Thread(val clockwiseRaises: Boolean, val size: String, val pitch: Double) {
    companion object {
        /** Pitches Klipper uses, in mm of bed travel per turn. */
        private val PITCH = mapOf("M3" to 0.5, "M4" to 0.7, "M5" to 0.8, "M6" to 1.0)

        fun of(text: String): Thread? {
            val t = text.trim().uppercase()
            val size = t.substringAfter('-', "")
            val pitch = PITCH[size] ?: return null
            return when (t.substringBefore('-')) {
                "CW" -> Thread(true, size, pitch)
                "CCW" -> Thread(false, size, pitch)
                else -> null
            }
        }
    }
}

object TurnText {
    /** "Turn clockwise, a quarter turn". */
    fun instruction(direction: Direction, turns: Turns): String = "Turn ${direction.word}, ${turns.words}"

    /** The whole instruction for one knob: "Back left: turn clockwise, a quarter turn". */
    fun line(k: KnobReading): String = when {
        k.isBase -> "${k.name}: don\u2019t turn"
        k.levelEnough -> "${k.name}: leave it"
        else -> "${k.name}: turn ${k.direction.word}, ${k.turns.words}"
    }

    /** The exact value under the words: "00:16 on Klipper's dial, 0.27 turns". */
    fun exact(turns: Turns): String = "${turns.clock} on Klipper\u2019s dial, ${Format.fixed(turns.turns, 2)} turns"

    /** What the turn does to the bed, as a cross-check on the direction. */
    fun effect(raise: Double): String {
        val mm = Format.fixed(abs(raise), 2)
        return if (floor(abs(raise) * 1000) < 1) "Level with the reference" else if (raise > 0) "Raises this corner by $mm mm" else "Lowers this corner by $mm mm"
    }
}
