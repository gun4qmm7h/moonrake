package app.moonrake.ui.bed

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.moonrake.core.level.Direction
import app.moonrake.core.level.KnobReading
import app.moonrake.ui.theme.Glyphs
import app.moonrake.ui.theme.Ink
import app.moonrake.ui.theme.Type
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

/** What a knob on the map shows. */
sealed interface KnobLook {
    /** Nothing is known about it yet. */
    data object Waiting : KnobLook
    data object Measuring : KnobLook
    data object Measured : KnobLook
    data class Read(val knob: KnobReading, val turned: Boolean) : KnobLook
}

val KNOB: Dp = 66.dp

/** A knob from above. The arrow starts at the top and runs as far as the knob has to be turned, in the right direction. */
@Composable
fun KnobMark(look: KnobLook, modifier: Modifier = Modifier) = Box(modifier.size(KNOB), contentAlignment = Alignment.Center) {
    val knob = (look as? KnobLook.Read)?.knob
    when {
        knob == null -> {
            Canvas(Modifier.fillMaxSize()) { ring(if (look == KnobLook.Measuring) Ink.Silver else Ink.Off, if (look == KnobLook.Measuring) 3f else 1.5f) }
            if (look == KnobLook.Measured) Mark(Glyphs.Check, Ink.Dim)
        }
        knob.isBase -> {
            Canvas(Modifier.fillMaxSize()) { ring(Ink.Off, 1.5f) }
            Mark(Glyphs.Lock, Ink.Dim)
        }
        knob.levelEnough -> {
            Canvas(Modifier.fillMaxSize()) { ring(Ink.Green, 1.5f) }
            Mark(Glyphs.Check, Ink.Green)
        }
        look.turned -> {
            Canvas(Modifier.fillMaxSize()) { ring(Ink.Off, 1.5f) }
            Mark(Glyphs.Check, Ink.Silver)
        }
        else -> {
            Canvas(Modifier.fillMaxSize()) {
                ring(Ink.Line, 3.5f)
                turnArrow(knob.direction, knob.turns.turns, Ink.Silver)
            }
            // The circle does not grow with the text size, so its text does not either. The list below says the same in words.
            Fixed { Text(knob.turns.short, style = Type.Value.copy(fontSize = 21.sp)) }
        }
    }
}

@Composable
private fun Mark(icon: ImageVector, tint: Color) = Icon(icon, null, Modifier.size(24.dp), tint = tint)

/** Text inside drawings of a fixed size ignores the system's text size. Only for what is also written elsewhere. */
@Composable
internal fun Fixed(content: @Composable () -> Unit) {
    val d = LocalDensity.current
    androidx.compose.runtime.CompositionLocalProvider(LocalDensity provides Density(d.density, 1f), content = content)
}

private val EDGE = 7.dp

private fun DrawScope.ring(color: Color, width: Float) = drawCircle(color, size.minDimension / 2 - EDGE.toPx(), style = Stroke(width.dp.toPx()))

private fun DrawScope.turnArrow(direction: Direction, turns: Double, color: Color) {
    val r = size.minDimension / 2 - EDGE.toPx()
    val sign = if (direction == Direction.Clockwise) 1 else -1
    // A tiny amount still needs room for its arrow head, and a full turn must not bite its own tail.
    val sweep = (turns * 360).coerceIn(32.0, 318.0)
    val width = 3.5.dp.toPx()
    drawArc(color, -90f, (sweep * sign).toFloat(), false, Offset(center.x - r, center.y - r), Size(2 * r, 2 * r), style = Stroke(width, cap = StrokeCap.Round))
    val end = (-90 + sweep * sign) * PI / 180
    val tip = Offset(center.x + (r * cos(end)).toFloat(), center.y + (r * sin(end)).toFloat())
    val ahead = end + sign * PI / 2
    val wing = 8.5.dp.toPx()
    for (side in listOf(-1, 1)) {
        val a = ahead + PI + side * 0.72 - sign * 0.12
        drawLine(color, tip, Offset(tip.x + (wing * cos(a)).toFloat(), tip.y + (wing * sin(a)).toFloat()), width, StrokeCap.Round)
    }
}

/** The round check box of a list entry. */
@Composable
internal fun Tick(on: Boolean) = Box(
    Modifier.size(28.dp).clip(CircleShape).then(if (on) Modifier.background(Ink.Silver) else Modifier.border(1.5.dp, Ink.Dim, CircleShape)),
    contentAlignment = Alignment.Center,
) { if (on) Icon(Glyphs.Check, null, Modifier.size(18.dp), tint = Ink.Night) }
