package app.moonrake.ui.skip

import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.moonrake.core.bed.BedArea
import app.moonrake.core.bed.Part
import app.moonrake.core.model.Point
import app.moonrake.ui.bed.BedMap
import app.moonrake.ui.theme.Ink
import app.moonrake.ui.theme.Type

/** How an object looks, on the map and in the list. Each one differs in its lines or its fill, not only in its color. */
internal enum class Look(val ink: Color) {
    Plain(Ink.Text), Now(Ink.Text), Skipped(Ink.Dim), Picked(Ink.Night);

    companion object {
        fun of(part: Part, picked: Boolean): Look = if (part.skipped) Skipped else if (picked) Picked else if (part.current) Now else Plain
    }
}

/**
 * The print from above, with the same numbers as the list. [picked] stands out while a question about it is open. [onTap]
 * gets the spot in the printer's millimetres, and how far a finger may be off. With [closeUp] the [area] is a piece of the bed.
 */
@Composable
internal fun ObjectMap(
    area: BedArea, parts: List<Part>, picked: Collection<String>, nozzle: Point?, spoken: String, onTap: (Point, Double) -> Unit, modifier: Modifier = Modifier, closeUp: Boolean = false,
) {
    val measurer = rememberTextMeasurer(cacheSize = 64)
    val tap by rememberUpdatedState(onTap)
    BedMap(area, modifier, if (closeUp) 300.dp else 340.dp, closeUp, draw = { place ->
        // Large ones first, so that they do not cover a small one that lies on top of them or inside.
        val shown = parts.filter { it.center != null }.map { it to shape(it, place) }.sortedByDescending { (_, s) -> s.getBounds().let { it.width * it.height } }
        val shapes = shown.map { it.second }
        val looks = shown.map { Look.of(it.first, it.first.name in picked) }
        for (i in shown.indices) outline(shapes[i], looks[i])
        // Large text makes the numbers larger too, as far as the objects have room for it.
        val style = Type.Value.copy(fontSize = 15.sp * minOf(1f, 1.4f / fontScale), lineHeight = 18.sp * minOf(1f, 1.4f / fontScale))
        val texts = shown.map { measurer.measure("${it.first.number}", style) }
        val spots = numbers(shapes.map { it.getBounds() }, texts.map { Size(it.size.width.toFloat(), it.size.height.toFloat()) }, size, 4.dp.toPx())
        val tip = nozzle?.let(place)
        tip?.let { crosshair(it) }
        for (i in shown.indices) {
            val at = spots[i] ?: continue
            val look = looks[i]
            // Keeps the number readable on top of the cross of a skipped object and of the nozzle.
            if (look == Look.Skipped || tip != null && at.box.inflate(13.dp.toPx()).contains(tip)) {
                drawRect(if (!at.inside || look == Look.Skipped) Ink.Night else if (look == Look.Picked) Ink.Silver else Ink.Raised, at.box.topLeft - Offset(2.dp.toPx(), 0f), Size(at.box.width + 4.dp.toPx(), at.box.height))
            }
            drawText(texts[i], if (at.inside || look == Look.Skipped) look.ink else Ink.Text, at.box.topLeft)
        }
    }) {
        Box(
            Modifier.fillMaxSize().semantics { contentDescription = spoken }.pointerInput(area) {
                detectTapGestures { tap(area.at(Point(it.x / size.width.toDouble(), it.y / size.height.toDouble())), 24.dp.toPx() / size.width * area.width) }
            },
        )
    }
}

/** What the slicer reported, or a dot where it reported no outline or one too small to see. */
private fun DrawScope.shape(part: Part, place: (Point) -> Offset): Path {
    val path = Path()
    part.outline.forEachIndexed { i, p -> place(p).let { if (i == 0) path.moveTo(it.x, it.y) else path.lineTo(it.x, it.y) } }
    if (part.outline.isNotEmpty()) path.close()
    val small = 7.dp.toPx()
    if (part.outline.isNotEmpty() && path.getBounds().let { it.width >= small || it.height >= small }) return path
    return Path().apply { addOval(Rect(place(part.center!!), if (part.outline.isEmpty()) 9.dp.toPx() else 3.5.dp.toPx())) }
}

internal fun DrawScope.outline(path: Path, look: Look) {
    val thin = 1.25.dp.toPx()
    when (look) {
        Look.Skipped -> {
            val box = path.getBounds()
            clipPath(path) {
                drawLine(Ink.Off, box.topLeft, box.bottomRight, thin)
                drawLine(Ink.Off, box.topRight, box.bottomLeft, thin)
            }
            val dash = 4.dp.toPx()
            drawPath(path, Ink.Off, style = Stroke(thin, join = StrokeJoin.Round, pathEffect = PathEffect.dashPathEffect(floatArrayOf(dash, dash * 0.75f))))
        }
        Look.Picked -> {
            drawPath(path, Ink.Silver)
            // Sets it apart from another one around it.
            drawPath(path, Ink.Night, style = Stroke(thin, join = StrokeJoin.Round))
        }
        else -> {
            drawPath(path, Ink.Raised)
            drawPath(path, if (look == Look.Now) Ink.Silver else Ink.Dim, style = Stroke(if (look == Look.Now) thin * 2.4f else thin, join = StrokeJoin.Round))
        }
    }
}

/** Where the nozzle is. The dark rim keeps it visible on top of an object. */
internal fun DrawScope.crosshair(at: Offset) {
    val r = 4.5.dp.toPx()
    // Long enough to show on all sides of a number it stands on.
    val far = 12.5.dp.toPx()
    drawCircle(Ink.Night, r, at)
    for ((color, width) in listOf(Ink.Night to 4.5.dp.toPx(), Ink.Silver to 1.75.dp.toPx())) {
        drawCircle(color, r, at, style = Stroke(width))
        for (d in listOf(Offset(1f, 0f), Offset(-1f, 0f), Offset(0f, 1f), Offset(0f, -1f))) drawLine(color, at + d * r, at + d * far, width, StrokeCap.Round)
    }
}

private class Spot(val box: Rect, val inside: Boolean)

/**
 * Where the numbers go: on the object if it is large enough, else next to it if there is clear space, and nowhere in a
 * crowd, where nobody could tell what a number belongs to. Small ones choose first, because a large one around them has
 * more room to give.
 */
private fun numbers(objects: List<Rect>, texts: List<Size>, map: Size, gap: Float): List<Spot?> {
    val spots = arrayOfNulls<Spot>(objects.size)
    val whole = Rect(Offset.Zero, map)
    for (i in objects.indices.sortedBy { objects[it].minDimension }) {
        val o = objects[i]
        val t = texts[i]
        fun box(x: Float, y: Float) = Rect(Offset(x - t.width / 2, y - t.height / 2), t)
        fun free(r: Rect) = spots.none { it != null && it.box.overlaps(r.inflate(gap)) }
        val on = box(o.center.x, o.center.y).takeIf { o.width >= t.width + 1.5f * gap && o.height >= t.height && free(it) }
        val beside = if (on != null) null else listOf(
            box(o.center.x, o.top - gap - t.height / 2), box(o.center.x, o.bottom + gap + t.height / 2), box(o.right + gap + t.width / 2, o.center.y), box(o.left - gap - t.width / 2, o.center.y),
        ).firstOrNull { r ->
            free(r) && whole.contains(r.topLeft) && whole.contains(r.bottomRight) &&
                objects.none { it != o && it.overlaps(r.inflate(1.5f * gap)) && !(it.contains(o.topLeft) && it.contains(o.bottomRight - Offset(1f, 1f))) }
        }
        spots[i] = on?.let { Spot(it, true) } ?: beside?.let { Spot(it, false) }
    }
    return spots.toList()
}
