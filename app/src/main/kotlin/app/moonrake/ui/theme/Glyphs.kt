package app.moonrake.ui.theme

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.addPathNodes
import androidx.compose.ui.unit.dp

/**
 * All icons, in the style of Lawnicons: 24 grid, 1.5 stroke, round caps and joins, no fills.
 * To add one, draw it on that grid and add a line here.
 */
object Glyphs {
    private fun glyph(path: String, stroke: Float = 1.5f) = lazy(LazyThreadSafetyMode.PUBLICATION) {
        ImageVector.Builder(defaultWidth = 24.dp, defaultHeight = 24.dp, viewportWidth = 24f, viewportHeight = 24f).addPath(
            pathData = addPathNodes(path), stroke = SolidColor(Color.White), strokeLineWidth = stroke, strokeLineCap = StrokeCap.Round, strokeLineJoin = StrokeJoin.Round,
        ).build()
    }

    private fun circle(x: Double, y: Double, r: Double) = "M$x ${y - r}a$r $r 0 1 0 0 ${2 * r}a$r $r 0 1 0 0 ${-2 * r}"

    // From the approved design.
    val MoonRake by glyph("M7.25 2.75h9.5v4.25l-2.75 3.25H10L7.25 7zM12.5 13a3.25 3.25 0 0 0 3.75 3.75 4.125 4.125 0 1 1-3.75-3.75z")
    val Print by glyph(circle(12.0, 12.0, 9.0) + "M12 7v5l3 2")
    val Move by glyph("M12 3v18M3 12h18M9 6l3-3 3 3M9 18l3 3 3-3M6 9l-3 3 3 3M18 9l3 3-3 3")
    val File by glyph("M6 3h8l5 5v13H6zM14 3v5h5")
    val Gcode by glyph("M12 3l8 4.5v9L12 21l-8-4.5v-9zM4 7.5l8 4.5 8-4.5M12 12v9")
    val Macro by glyph("M13 3 5 14h6l-1 7 8-11h-6z")
    val Console by glyph("M4 6l6 6-6 6M13 18h7")
    val Stop by glyph("M8.3 3h7.4L21 8.3v7.4L15.7 21H8.3L3 15.7V8.3zM12 8v5M12 16v.1")
    val Pause by glyph("M8 5v14M16 5v14")
    val Close by glyph("M6 6l12 12M18 6 6 18")
    val Camera by glyph("M3 7h12v10H3zM15 11l6-3v8l-6-3")

    // Drawn to match.
    val Play by glyph("M8 5.2v13.6l10.8-6.8z")
    val More by glyph("M5.5 12h.01M12 12h.01M18.5 12h.01", 2.4f)
    val Back by glyph("M15 5l-7 7 7 7")
    val Next by glyph("M9 5l7 7-7 7")
    val Up by glyph("M12 19V5M6 11l6-6 6 6")
    val Down by glyph("M12 5v14M6 13l6 6 6-6")
    val Left by glyph("M19 12H5M11 6l-6 6 6 6")
    val Right by glyph("M5 12h14M13 6l6 6-6 6")
    val Plus by glyph("M12 5v14M5 12h14")
    val Minus by glyph("M5 12h14")
    val Check by glyph("M5 12.5l4.7 4.7L19 7.8")
    val Home by glyph("M4 11.2 12 4l8 7.2M6 9.8V20h12V9.8M10 20v-6h4v6")
    val Lock by glyph("M6 11h12v9.5H6zM8.5 11V7.8a3.5 3.5 0 0 1 7 0V11")
    val Unlock by glyph("M6 11h12v9.5H6zM8.5 11V7.3a3.5 3.5 0 0 1 6.8-1.1")
    val Search by glyph(circle(10.5, 10.5, 6.5) + "M15.3 15.3 20.5 20.5")
    val Sort by glyph("M7 5v14M4 16l3 3 3-3M17 19V5M14 8l3-3 3 3")
    val Folder by glyph("M3.5 6h6l2 2.5h9V19h-17z")
    val Star by glyph("M12 3.8l2.5 5.2 5.7.8-4.1 4 1 5.7-5.1-2.7-5.1 2.7 1-5.7-4.1-4 5.7-.8z")
    val Send by glyph("M20.5 3.5 3.5 10l7 3.5 3.5 7zM10.5 13.5l4-4")
    val History by glyph("M4.2 9.5a8.3 8.3 0 1 1-.4 4M4 4.8v4.7h4.7M12 8v4.5l3 1.8")
    val Settings by glyph("M4 7.5h8.5M17 7.5h3M4 16.5h3M11.5 16.5H20" + circle(14.8, 7.5, 2.2) + circle(9.2, 16.5, 2.2))
    val Mesh by glyph("M4 4h16v16H4zM4 9.3h16M4 14.7h16M9.3 4v16M14.7 4v16")
    val Level by glyph("M3 8.5h18v7H3zM9.3 8.5v7M14.7 8.5v7M12 11.9v.2")
    val Skip by glyph(circle(12.0, 12.0, 9.0) + "M5.8 5.8l12.4 12.4")
    val Trash by glyph("M4.5 7h15M9.5 7V4.5h5V7M6.8 7l.8 12.8h8.8L17.2 7M10.4 10.8v5.4M13.6 10.8v5.4")
    val Warning by glyph("M12 4 2.8 19.8h18.4zM12 10v4.5M12 17v.1")
    val Info by glyph(circle(12.0, 12.0, 9.0) + "M12 11v5M12 8v.1")
    val Refresh by glyph("M19.6 14.2A8 8 0 1 1 18 6.8M18.8 3.5v4h-4")
    val Power by glyph("M12 3.5v8M7.2 6.2a8 8 0 1 0 9.6 0")
    val Heat by glyph("M10 13.6V6a2 2 0 0 1 4 0v7.6a4 4 0 1 1-4 0zM12 9v7")
    val Bell by glyph("M6.5 17v-6a5.5 5.5 0 0 1 11 0v6M4.5 17h15M10.3 20h3.4")
    val Filament by glyph(circle(12.0, 12.0, 8.5) + circle(12.0, 12.0, 2.5) + "M20.5 12v8.5")
}
