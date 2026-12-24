package app.moonrake.ui.gcode

import androidx.compose.foundation.Canvas
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import app.moonrake.core.gcode.Toolpath
import app.moonrake.ui.theme.Ink
import kotlin.math.min

/** One layer from above, for phones that cannot draw in 3D. */
@Composable
internal fun FlatView(path: Toolpath, layer: Int, place: Double, rest: Boolean, ink: Color, modifier: Modifier = Modifier) = Canvas(modifier) {
    val box = path.box ?: return@Canvas
    val scale = min(size.width / box.width.coerceAtLeast(1f), size.height / box.depth.coerceAtLeast(1f)) * 0.9f
    fun x(mm: Double) = (size.width / 2 + (mm - (box.left + box.right) / 2) * scale).toFloat()
    fun y(mm: Double) = (size.height / 2 - (mm - (box.front + box.back) / 2) * scale).toFloat()
    val first = path.layers[layer].first.coerceAtLeast(1)
    val last = path.lastOf(layer)
    val done = Path()
    val toCome = Path()
    var pen: Path? = null
    for (i in first..last) {
        if (!path.prints(i)) { pen = null; continue }
        val p = if (i <= place) done else toCome
        if (pen !== p) p.moveTo(x(path.x[i - 1].toDouble()), y(path.y[i - 1].toDouble()))
        p.lineTo(x(path.x[i].toDouble()), y(path.y[i].toDouble()))
        pen = p
    }
    val stroke = Stroke((0.4f * scale).coerceIn(1f, 12f), cap = StrokeCap.Round, join = StrokeJoin.Round)
    if (rest) drawPath(toCome, Ink.Line, style = stroke)
    drawPath(done, ink, style = stroke)
    if (place > first && place < last) path.at(place).let { drawCircle(Ink.Amber, 8f, Offset(x(it.x), y(it.y))) }
}
