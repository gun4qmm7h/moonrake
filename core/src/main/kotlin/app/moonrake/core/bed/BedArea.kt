package app.moonrake.core.bed

import app.moonrake.core.model.Point
import app.moonrake.core.model.Toolhead

/**
 * The area a bed map shows, in the printer's coordinates. Klipper does not know how large the plate is, only how far the
 * nozzle can go, so that is the outline. Maps are drawn as seen from above by someone standing in front of the printer:
 * X runs to the right, Y away from them, and the front edge is at the bottom.
 */
data class BedArea(val left: Double, val front: Double, val right: Double, val back: Double) {
    val width: Double get() = right - left
    val depth: Double get() = back - front

    /** Where [p] is on the map: 0 to 1 from its left edge, 0 to 1 from its top edge. */
    fun place(p: Point): Point = Point((p.x - left) / width, (back - p.y) / depth)

    /** The reverse of [place], for a tap. */
    fun at(place: Point): Point = Point(left + place.x * width, back - place.y * depth)

    /** "front left", "center", "back": where on the plate [p] is, in words. */
    fun words(p: Point): String {
        val q = place(p)
        val side = if (q.x < 1 / 3.0) "left" else if (q.x > 2 / 3.0) "right" else ""
        val row = if (q.y < 1 / 3.0) "back" else if (q.y > 2 / 3.0) "front" else ""
        return listOf(row, side).filter { it.isNotEmpty() }.joinToString(" ").ifEmpty { "center" }
    }

    companion object {
        /** The nozzle's range, made larger where [points] lie outside of it. */
        fun of(toolhead: Toolhead, points: List<Point> = emptyList()): BedArea {
            val low = toolhead.min.take(2)
            val high = toolhead.max.take(2)
            val reach = if (low.size == 2 && high.size == 2 && high[0] - low[0] > 1 && high[1] - low[1] > 1) BedArea(low[0], low[1], high[0], high[1]) else null
            if (points.isEmpty()) return reach ?: BedArea(0.0, 0.0, 200.0, 200.0)
            val box = BedArea(points.minOf { it.x }, points.minOf { it.y }, points.maxOf { it.x }, points.maxOf { it.y })
            val gap = maxOf(reach?.width ?: box.width, reach?.depth ?: box.depth, 20.0) * 0.06
            // Only points outside get a margin. A bed that already contains everything keeps its real edges.
            fun low(edge: Double?, p: Double) = if (edge != null && p >= edge) edge else p - gap
            fun high(edge: Double?, p: Double) = if (edge != null && p <= edge) edge else p + gap
            return BedArea(low(reach?.left, box.left), low(reach?.front, box.front), high(reach?.right, box.right), high(reach?.back, box.back))
        }

        /** A close-up of [points] with some space around them, at least as wide as deep. */
        fun around(points: List<Point>): BedArea {
            val left = points.minOf { it.x }
            val right = points.maxOf { it.x }
            val front = points.minOf { it.y }
            val back = points.maxOf { it.y }
            val gap = maxOf(right - left, back - front, 5.0) * 0.16
            val depth = maxOf(back - front + 2 * gap, (right - left + 2 * gap) / 1.6)
            val width = maxOf(right - left + 2 * gap, depth)
            val x = (left + right) / 2
            val y = (front + back) / 2
            return BedArea(x - width / 2, y - depth / 2, x + width / 2, y + depth / 2)
        }
    }
}
