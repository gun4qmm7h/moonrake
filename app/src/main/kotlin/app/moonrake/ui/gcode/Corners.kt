package app.moonrake.ui.gcode

import app.moonrake.core.gcode.Toolpath
import java.nio.ByteBuffer
import kotlin.math.PI
import kotlin.math.atan2
import kotlin.math.hypot
import kotlin.math.roundToInt

/**
 * The corners of a path as the graphics chip reads them, 16 bytes each: the point as three floats, then the angle of the
 * joint, the width and the height of the line that ends here in hundredths of a millimetre, and the object it belongs to.
 */
internal object Corners {
    const val BYTES = 16

    /** The angle of a joint that is none: the line simply ends. */
    const val SQUARE = 255

    /** Writes the corners from [from] up to [until] into [out], which has to use the byte order of the machine. */
    fun put(p: Toolpath, from: Int, until: Int, out: ByteBuffer) {
        var layer = p.layerOf(from)
        var next = if (layer < p.layers.lastIndex) p.layers[layer + 1].first else Int.MAX_VALUE
        for (i in from until until) {
            while (i >= next) {
                layer++
                next = if (layer < p.layers.lastIndex) p.layers[layer + 1].first else Int.MAX_VALUE
            }
            out.putFloat(p.x[i]).putFloat(p.y[i]).putFloat(p.z[i])
            out.put(joint(p, i).toByte())
            out.put(p.width(i).toByte())
            out.put(if (p.layers.isEmpty()) 0 else (p.layers[layer].height * 100).roundToInt().coerceIn(1, 255).toByte())
            out.put(p.part(i).toByte())
        }
    }

    /** The direction of the line that halves the angle at a corner, from 0 for 0 degrees to 254 for almost 180. */
    fun joint(p: Toolpath, i: Int): Int {
        if (i < 1 || i + 1 >= p.corners || !p.prints(i) || !p.prints(i + 1) || p.part(i) != p.part(i + 1)) return SQUARE
        val ax = p.x[i] - p.x[i - 1]
        val ay = p.y[i] - p.y[i - 1]
        val bx = p.x[i + 1] - p.x[i]
        val by = p.y[i + 1] - p.y[i]
        val a = hypot(ax, ay)
        val b = hypot(bx, by)
        if (a < 1e-4f || b < 1e-4f) return SQUARE
        val x = -(ay / a + by / b)
        val y = ax / a + bx / b
        // In a sharp turn the outer corner would stick out far.
        if (hypot(x, y) < 1.25f) return SQUARE
        val angle = atan2(y, x).toDouble().let { if (it < 0) it + PI else it }
        return (angle / PI * 255).roundToInt() % 255
    }
}
