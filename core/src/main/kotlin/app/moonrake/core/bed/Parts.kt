package app.moonrake.core.bed

import app.moonrake.core.model.ExcludeObjects
import app.moonrake.core.model.Point
import app.moonrake.core.text.Format
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min

/** One object of the running print, ready for the map and the list. */
data class Part(
    /** Klipper's name for it, which goes into the command. */
    val name: String,
    /** The same number on the map and in the list. */
    val number: Int,
    val label: String,
    val center: Point?,
    /** Corners as the slicer reported them. Empty when it reported none. */
    val outline: List<Point>,
    val skipped: Boolean,
    /** The nozzle is working on it right now. */
    val current: Boolean,
)

object Parts {
    /** In the order Klipper lists them, which is the order in which they appeared in the file. */
    fun of(e: ExcludeObjects): List<Part> {
        val all = e.objects.filter { it.name.isNotBlank() }.distinctBy { it.name }
        val plain = all.map { title(it.name) }
        val shared = plain.groupingBy { it }.eachCount()
        val seen = HashMap<String, Int>()
        return all.mapIndexed { i, o ->
            val title = plain[i]
            val outline = if (o.polygon.size >= 3) o.polygon else emptyList()
            val skipped = o.name in e.excluded
            Part(
                name = o.name,
                number = i + 1,
                label = if (shared.getValue(title) == 1) title else "$title (${seen.merge(title, 1, Int::plus)})",
                center = o.center ?: middle(o.polygon),
                outline = outline,
                skipped = skipped,
                // Klipper keeps naming an object it is passing over.
                current = o.name == e.current && !skipped,
            )
        }
    }

    // PrusaSlicer and OrcaSlicer: "bracket.stl_id_0_copy_1", with "bracket.stl" for a single one in others.
    private val COPY = Regex("""[ _]+id[ _]*\d+([ _]+copy[ _]*\d+)?$""")
    private val FILE = Regex("""\.(stl|3mf|step|stp|obj|amf|ply)$""")

    /** Klipper turns names into capitals. "BRACKET_V4.STL_ID_0_COPY_0" becomes "Bracket v4". */
    fun title(name: String): String {
        val t = name.lowercase().replace(COPY, "").replace(FILE, "").replace('_', ' ').replace(Regex("\\s+"), " ").trim()
        return Format.sentence(t.ifEmpty { name })
    }

    private fun middle(points: List<Point>): Point? =
        if (points.isEmpty()) null else Point((points.minOf { it.x } + points.maxOf { it.x }) / 2, (points.minOf { it.y } + points.maxOf { it.y }) / 2)

    /**
     * What a tap at [p] can mean, nearest first. [reach] is how far a finger misses, in the printer's millimetres. A tap
     * inside exactly one object means that one, as long as it is large enough to be hit on purpose. Otherwise every object
     * within reach is a candidate, and the screen asks which one if there are several.
     */
    fun at(parts: List<Part>, p: Point, reach: Double): List<Part> {
        val near = parts.filter { !it.skipped }.mapNotNull { part -> distance(part, p)?.let { part to it } }.filter { it.second <= reach }
            .sortedWith(compareBy({ it.second }, { it.first.center?.let { c -> hypot(c.x - p.x, c.y - p.y) } ?: 0.0 }))
        val inside = near.filter { it.second == 0.0 }.map { it.first }
        val only = inside.singleOrNull()
        return if (only != null && size(only) >= reach) listOf(only) else near.map { it.first }
    }

    /** The shorter side of the box around it. */
    private fun size(part: Part): Double =
        if (part.outline.isEmpty()) 0.0 else min(part.outline.maxOf { it.x } - part.outline.minOf { it.x }, part.outline.maxOf { it.y } - part.outline.minOf { it.y })

    /** 0 inside the outline, else the distance to its nearest edge. Without an outline the center counts. */
    fun distance(part: Part, p: Point): Double? {
        val o = part.outline
        if (o.isEmpty()) return part.center?.let { hypot(it.x - p.x, it.y - p.y) }
        if (contains(o, p)) return 0.0
        return o.indices.minOf { i -> toSegment(p, o[i], o[(i + 1) % o.size]) }
    }

    private fun contains(o: List<Point>, p: Point): Boolean {
        var inside = false
        var j = o.lastIndex
        for (i in o.indices) {
            val a = o[i]
            val b = o[j]
            if ((a.y > p.y) != (b.y > p.y) && p.x < (b.x - a.x) * (p.y - a.y) / (b.y - a.y) + a.x) inside = !inside
            j = i
        }
        return inside
    }

    private fun toSegment(p: Point, a: Point, b: Point): Double {
        val dx = b.x - a.x
        val dy = b.y - a.y
        val len = dx * dx + dy * dy
        val t = if (len == 0.0) 0.0 else max(0.0, min(1.0, ((p.x - a.x) * dx + (p.y - a.y) * dy) / len))
        return hypot(p.x - (a.x + t * dx), p.y - (a.y + t * dy))
    }
}
