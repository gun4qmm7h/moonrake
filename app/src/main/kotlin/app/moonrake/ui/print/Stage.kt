package app.moonrake.ui.print

import app.moonrake.core.model.PrintState
import app.moonrake.core.model.Status
import app.moonrake.core.session.SessionState
import app.moonrake.core.text.Format

/** What the Print tab is about. */
enum class Stage {
    /** No current values. */
    Away, Idle,

    /** A job is loaded, but nothing has been extruded yet: heating, homing, probing. */
    Warming, Printing, Paused, Finished, Cancelled, Failed;

    val active: Boolean get() = this == Warming || this == Printing || this == Paused
    val over: Boolean get() = this == Finished || this == Cancelled || this == Failed

    companion object {
        fun of(s: SessionState): Stage {
            val p = s.status?.takeIf { s.live }?.print ?: return Away
            return when (p.state) {
                PrintState.Standby -> Idle
                PrintState.Printing -> if (p.printDuration <= 0) Warming else Printing
                PrintState.Paused -> Paused
                PrintState.Complete -> Finished
                PrintState.Cancelled -> Cancelled
                PrintState.Error -> Failed
            }
        }
    }
}

/** The two lines inside the ring, and how far it is filled (null for an empty track). */
data class RingWords(val big: String, val small: String, val fraction: Float?, val figure: Boolean)

object PrintText {
    fun ring(s: SessionState): RingWords? {
        val p = s.progress ?: return null
        val f = p.fraction.toFloat()
        val percent = "${Format.progress(p.fraction, false)}%"
        return when (Stage.of(s)) {
            Stage.Away -> null
            Stage.Idle -> RingWords("Ready", "Nothing is printing", null, false)
            Stage.Warming -> RingWords(percent, if (heating(s.status!!)) "Heating up" else "Getting ready", f, true)
            Stage.Printing -> RingWords(percent, Format.left(p.remaining), f, true)
            Stage.Paused -> RingWords(percent, "Paused", f, true)
            Stage.Finished -> RingWords("100%", "Finished", 1f, true)
            Stage.Cancelled -> RingWords("Cancelled", "Stopped early", null, false)
            Stage.Failed -> RingWords("Failed", "Stopped with an error", if (f > 0) f else 1f, false)
        }
    }

    fun title(s: SessionState): String = s.status?.takeIf { s.live && Stage.of(s) != Stage.Idle }?.print?.filename?.let(Format::fileTitle)?.ifEmpty { null } ?: "Moonrake"

    fun heating(s: Status): Boolean = listOf(s.nozzle, s.bed).any { h -> h != null && (h.target ?: 0.0) > 0 && (h.temperature ?: 0.0) < (h.target ?: 0.0) - 3 }

    /** "of 215°" while a heater is on its way, nothing once it is there. */
    fun target(temperature: Double?, target: Double?): String? {
        val t = target ?: return null
        if (t <= 0 || temperature == null || kotlin.math.abs(temperature - t) <= 2.5) return null
        return "of ${Format.degrees(t)}"
    }

    /** What the app last knew before the connection was lost. Always in the past tense. */
    fun lastSeen(s: SessionState, now: Long): String? {
        val seen = s.lastSeen ?: return null
        val ago = ((now - seen.at).coerceAtLeast(0) / 1000).let { sec -> if (sec < 60) "moments ago" else Format.duration(sec.toDouble()) + " ago" }
        return "Last seen $ago: ${Format.fileTitle(seen.file)}, ${if (seen.printing) "printing" else "paused"} at ${seen.percent}%."
    }
}
