package app.moonrake.ui.bed

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.moonrake.core.level.MeshReport
import app.moonrake.core.text.Format
import app.moonrake.ui.theme.Ink
import app.moonrake.ui.theme.Type

/** One hue from dark to light, so the order of the heights shows without telling colors apart. */
internal object HeatScale {
    private val LOW = Color(0xFF1C2534)
    private val HIGH = Ink.Silver

    /** A bed flatter than this must not look dramatic just because the scale has been stretched. */
    private const val SMALLEST = 0.10

    /** [part] from 0, the lowest, to 1, the highest. Blended so that equal steps look equally large. */
    fun color(part: Float): Color = lerp(LOW, HIGH, part.coerceIn(0f, 1f))

    fun part(v: Double, r: MeshReport): Float {
        val span = maxOf(r.range, SMALLEST)
        return ((v - (r.min + r.max) / 2) / span + 0.5).toFloat()
    }

    /** Black or white, whichever is easier to read on [fill]. One of them always reaches 4.5 to 1. */
    fun ink(fill: Color): Color = if (fill.luminance() > 0.179f) Color.Black else Color.White
}

/**
 * One square per measured point, with its height, as seen from above and with the front at the bottom. [rows] start at the
 * front, as Klipper gives them. The lowest and the highest point are outlined and carry an arrow.
 */
@Composable
internal fun Heatmap(
    rows: List<List<Double>>,
    report: MeshReport,
    picked: Pair<Int, Int>?,
    onPick: (Pair<Int, Int>?) -> Unit,
    said: String,
    modifier: Modifier = Modifier,
) = Column(modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally) {
    val cols = rows.first().size
    val pick by rememberUpdatedState(onPick)
    val chosen by rememberUpdatedState(picked)
    // The squares do not grow with the text size. The figures below them do, and so does the line for a tapped square.
    Fixed {
        val measurer = rememberTextMeasurer(rows.size * cols + 4)
        Canvas(
            Modifier.widthIn(max = if (rows.size > cols) TALLEST * (cols / rows.size.toFloat()) else TALLEST).fillMaxWidth().aspectRatio(cols / rows.size.toFloat())
                .pointerInput(rows) {
                    detectTapGestures { at ->
                        val cell = size.width / cols.toFloat()
                        val spot = (rows.lastIndex - (at.y / cell).toInt()).coerceIn(rows.indices) to (at.x / cell).toInt().coerceIn(0, cols - 1)
                        pick(if (spot == chosen) null else spot)
                    }
                }
                .semantics { contentDescription = said },
        ) {
            val cell = size.width / cols
            for ((r, row) in rows.withIndex()) for ((c, v) in row.withIndex()) {
                val spot = r to c
                val arrow = if (report.range < 0.005) null else if (spot == report.maxAt) "\u2191" else if (spot == report.minAt) "\u2193" else null
                square(measurer, Offset(c * cell, (rows.lastIndex - r) * cell), cell, v, HeatScale.color(HeatScale.part(v, report)), arrow, spot == picked)
            }
        }
    }
    Box(Modifier.padding(top = 8.dp).size(44.dp, 4.dp).clip(CircleShape).background(Ink.Dim))
    Text("Front", Modifier.padding(top = 4.dp), style = Type.Small)
}

private val TALLEST = 380.dp

private fun DrawScope.square(measurer: TextMeasurer, at: Offset, cell: Float, v: Double, fill: Color, arrow: String?, picked: Boolean) {
    val gap = 1.dp.toPx()
    val corner = CornerRadius(5.dp.toPx())
    val ink = HeatScale.ink(fill)
    drawRoundRect(fill, at + Offset(gap, gap), Size(cell - 2 * gap, cell - 2 * gap), corner)
    if (arrow != null || picked) {
        val line = (if (picked) 2.5.dp else 1.5.dp).toPx()
        val inset = gap + line / 2 + (if (picked) 0f else 2.dp.toPx())
        drawRoundRect(if (picked) Ink.Amber else ink, at + Offset(inset, inset), Size(cell - 2 * inset, cell - 2 * inset), corner, Stroke(line))
    }
    val size = minOf(13f, cell.toDp().value * 0.265f)
    if (size < 8.5f) return
    val style = TextStyle(color = ink, fontFamily = Type.Small.fontFamily, fontSize = size.sp, fontFeatureSettings = "tnum")
    val number = measurer.measure(Format.signed(v, 2), style, maxLines = 1, softWrap = false)
    val mark = arrow?.let { measurer.measure(it, style, maxLines = 1) }
    val height = number.size.height + (mark?.size?.height ?: 0) * 0.8f
    var y = at.y + (cell - height) / 2
    if (mark != null) {
        drawText(mark, topLeft = Offset(at.x + (cell - mark.size.width) / 2, y))
        y += mark.size.height * 0.8f
    }
    drawText(number, topLeft = Offset(at.x + (cell - number.size.width) / 2, y))
}

/** Which end of the scale is which. */
@Composable
internal fun HeatLegend(modifier: Modifier = Modifier) = Row(
    modifier.fillMaxWidth().clearAndSetSemantics {}, horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically,
) {
    Text("Low", style = Type.Small)
    Box(Modifier.weight(1f).height(6.dp).clip(CircleShape).background(Brush.horizontalGradient((0..8).map { HeatScale.color(it / 8f) })))
    Text("High", style = Type.Small)
}
