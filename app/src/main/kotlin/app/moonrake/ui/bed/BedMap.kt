package app.moonrake.ui.bed

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.geometry.toRect
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.layout.ParentDataModifier
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import app.moonrake.core.bed.BedArea
import app.moonrake.core.model.Point
import app.moonrake.ui.theme.Ink
import app.moonrake.ui.theme.Type
import kotlin.math.roundToInt

/** Places things on a [BedMap]. What has no place goes to the middle. */
object BedScope {
    /** Centers this on a spot of the bed, in the printer's millimetres. [down] moves it from there, for a label. */
    fun Modifier.at(spot: Point, down: Dp = 0.dp): Modifier = this.then(Spot(spot, down))
}

private data class Spot(val at: Point, val down: Dp) : ParentDataModifier {
    override fun Density.modifyParentData(parentData: Any?): Any = this@Spot
}

/**
 * The bed as seen from above by someone in front of the printer: front at the bottom, marked with a handle and the word.
 * [draw] gets a function that turns the printer's millimetres into a position on the canvas. Nothing here is mirrored in
 * right-to-left languages, because the real bed is not either. With [closeUp] it shows a piece of the bed, cut off at the
 * edges.
 */
@Composable
fun BedMap(
    area: BedArea,
    modifier: Modifier = Modifier,
    max: Dp = 300.dp,
    closeUp: Boolean = false,
    draw: DrawScope.(place: (Point) -> Offset) -> Unit = {},
    content: @Composable BedScope.() -> Unit = {},
) {
    val aspect = (area.width / area.depth).toFloat().coerceIn(0.2f, 5f)
    Column(modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally) {
        Layout(
            content = { BedScope.content() },
            modifier = Modifier.widthIn(max = if (aspect >= 1f) max else max * aspect).fillMaxWidth().aspectRatio(aspect).drawBehind {
                val line = 1.dp.toPx()
                val round = CornerRadius(20.dp.toPx())
                val place = { p: Point -> area.place(p).let { Offset((it.x * size.width).toFloat(), (it.y * size.height).toFloat()) } }
                if (closeUp) clipPath(Path().apply { addRoundRect(RoundRect(size.toRect(), round)) }) { draw(place) }
                drawRoundRect(Ink.Off, Offset(line / 2, line / 2), size.copy(size.width - line, size.height - line), round, Stroke(line))
                if (closeUp) return@drawBehind
                val half = 22.dp.toPx()
                drawLine(Ink.Dim, Offset(center.x - half, size.height - line / 2), Offset(center.x + half, size.height - line / 2), 4.dp.toPx(), StrokeCap.Round)
                draw(place)
            },
        ) { children, limits ->
            val w = limits.maxWidth
            val h = limits.maxHeight
            val measured = children.map { it.measure(limits.copy(minWidth = 0, minHeight = 0)) to it.parentData as? Spot }
            layout(w, h) {
                for ((child, spot) in measured) {
                    val q = spot?.let { area.place(it.at) } ?: Point(0.5, 0.5)
                    val x = (q.x * w - child.width / 2.0).roundToInt()
                    val y = (q.y * h - child.height / 2.0).roundToInt() + (spot?.down?.roundToPx() ?: 0)
                    child.place(x.coerceIn(0, maxOf(0, w - child.width)), y.coerceIn(0, maxOf(0, h - child.height)))
                }
            }
        }
        Text(if (closeUp) "Toward the front" else "Front", Modifier.padding(top = 6.dp), style = Type.Small)
    }
}

/** Keeps the screen on, for pages that are read with both hands at the printer. */
@Composable
internal fun KeepAwake(on: Boolean) {
    val view = LocalView.current
    DisposableEffect(on) {
        view.keepScreenOn = on
        onDispose { view.keepScreenOn = false }
    }
}
