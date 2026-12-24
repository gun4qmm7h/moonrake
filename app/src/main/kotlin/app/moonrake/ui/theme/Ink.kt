package app.moonrake.ui.theme

import androidx.compose.ui.graphics.Color
import app.moonrake.core.print.RingColor

/** The approved palette. Text on [Night], [Surface] and [Raised] keeps at least 4.5:1, checked by a test. */
object Ink {
    val Night = Color(0xFF07090D)
    val Surface = Color(0xFF12161D)
    val Raised = Color(0xFF171C25)
    val Line = Color(0xFF222934)

    val Text = Color(0xFFE9ECF2)
    val Dim = Color(0xFF98A0AE)

    /** Controls that cannot be used right now. */
    val Off = Color(0xFF6B7382)

    /** Primary buttons, and the ring while printing. */
    val Silver = Color(RingColor.SILVER)
    val Amber = Color(RingColor.AMBER)
    val Green = Color(RingColor.GREEN)

    /** Emergency stop and errors. Never without an icon or words that say the same. */
    val Red = Color(RingColor.RED)
}
