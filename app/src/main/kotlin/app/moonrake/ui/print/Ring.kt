package app.moonrake.ui.print

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import app.moonrake.core.print.RingColor
import app.moonrake.core.session.SessionState
import app.moonrake.ui.theme.Ink

/** Color of the ring and of the active tab: silver, amber near the end, green when done. */
fun ringColorOf(state: SessionState): Color {
    val print = state.status?.print ?: return Ink.Silver
    return if (state.live) Color(RingColor.of(print.state, state.progress?.fraction ?: 0.0)) else Ink.Silver
}

/** The same, changing gently. With animations switched off in Android's settings it changes at once. */
@Composable
fun ringColor(state: SessionState): Color {
    val c by animateColorAsState(ringColorOf(state), tween(900), label = "ring color")
    return c
}

/**
 * The progress ring of the approved design: 280 across, 12 wide. [fraction] null draws the empty track. [content] is laid
 * over it and gets the scale, which is below 1 only when there is not enough room. Needs a limited width; a limited height is
 * respected as well.
 */
@Composable
fun Ring(fraction: Float?, color: Color, modifier: Modifier = Modifier, max: Dp = 280.dp, content: @Composable BoxScope.(Float) -> Unit) {
    val shown by animateFloatAsState(fraction?.coerceIn(0f, 1f) ?: 0f, tween(900, easing = FastOutSlowInEasing), label = "ring")
    BoxWithConstraints(modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
        val side = minOf(maxWidth, maxHeight, max)
        Box(Modifier.size(side)) {
            Canvas(Modifier.size(side)) {
                val u = size.width / 280f
                val stroke = Stroke(12 * u, cap = StrokeCap.Round)
                val at = Offset(14 * u, 14 * u)
                val span = Size(252 * u, 252 * u)
                drawArc(Ink.Raised, 0f, 360f, false, at, span, style = Stroke(12 * u))
                if (shown > 0.001f) drawArc(color, -90f, 360f * shown, false, at, span, style = stroke)
            }
            Box(Modifier.size(side).widthIn(max = side)) { content(side / 280.dp) }
        }
    }
}
