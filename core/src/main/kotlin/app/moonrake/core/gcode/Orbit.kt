package app.moonrake.core.gcode

import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin
import kotlin.math.tan

/** A place on the screen: pixels from the left and from the top. */
data class Pixel(val x: Double, val y: Double)

/**
 * A camera that goes round a point and always looks at it. Angles are in degrees. With both at 0 it stands level in front of
 * the printer and looks to the back; a larger [yaw] takes it to the left, [pitch] 90 looks straight down with the back of
 * the bed on top.
 */
data class Orbit(
    val yaw: Double,
    val pitch: Double,
    /** From the camera to the point in the middle of the picture, in millimetres. */
    val distance: Double,
    val x: Double,
    val y: Double,
    val z: Double,
) {
    private val sy get() = sin(yaw * PI / 180)
    private val cy get() = cos(yaw * PI / 180)
    private val sp get() = sin(pitch * PI / 180)
    private val cp get() = cos(pitch * PI / 180)

    /** Where the camera is. */
    val eye: Spot get() = Spot(x - distance * sy * cp, y - distance * cy * cp, z + distance * sp)

    val fromAbove: Boolean get() = pitch >= STRAIGHT

    /** Moves the camera as if the finger pushed the model around. */
    fun turn(dx: Double, dy: Double): Orbit = copy(yaw = (yaw + dx) % 360, pitch = (pitch + dy).coerceIn(LOWEST, 90.0))

    /** Follows a finger that moved by so many pixels, so that what was under it stays there. */
    fun pan(dx: Double, dy: Double, width: Int, height: Int, room: Box): Orbit {
        val mm = scale(width, height)
        val right = -dx * mm
        val up = dy * mm
        return copy(x = x + right * cy + up * sy * sp, y = y - right * sy + up * cy * sp, z = z + up * cp).within(room)
    }

    /** Comes closer by the factor [by], towards the pixel [fx], [fy]. */
    fun zoom(by: Double, fx: Double, fy: Double, width: Int, height: Int, room: Box): Orbit {
        val to = (distance / by).coerceIn(NEAREST, FURTHEST)
        val shift = 1 - to / distance
        return pan((width / 2.0 - fx) * shift, (height / 2.0 - fy) * shift, width, height, room).copy(distance = to)
    }

    private fun within(room: Box) = copy(
        x = x.coerceIn(room.left.toDouble(), room.right.toDouble()),
        y = y.coerceIn(room.front.toDouble(), room.back.toDouble()),
        z = z.coerceIn(0.0, room.top.toDouble()),
    )

    /** Millimetres per pixel in the middle of the picture. */
    fun scale(width: Int, height: Int): Double = 2 * distance * TAN / min(width, height).coerceAtLeast(1)

    /** From millimetres to what OpenGL calls clip space, column by column. */
    fun matrix(width: Int, height: Int): FloatArray {
        val w = width.coerceAtLeast(1).toDouble()
        val h = height.coerceAtLeast(1).toDouble()
        val sx = min(w, h) / w / TAN
        val su = min(w, h) / h / TAN
        val near = max(0.5, distance / 40)
        val far = distance + 1_500
        val e = eye
        // Rows of the camera's axes: to the right, up, and forward.
        val rx = cy; val ry = -sy; val rz = 0.0
        val ux = sy * sp; val uy = cy * sp; val uz = cp
        val fx = sy * cp; val fy = cy * cp; val fz = -sp
        fun at(ax: Double, ay: Double, az: Double) = -(ax * e.x + ay * e.y + az * e.z)
        val a = (far + near) / (far - near)
        val b = -2 * far * near / (far - near)
        return doubleArrayOf(
            sx * rx, su * ux, a * fx, fx,
            sx * ry, su * uy, a * fy, fy,
            sx * rz, su * uz, a * fz, fz,
            sx * at(rx, ry, rz), su * at(ux, uy, uz), a * at(fx, fy, fz) + b, at(fx, fy, fz),
        ).let { m -> FloatArray(16) { m[it].toFloat() } }
    }

    /** Where a point appears on the screen. */
    fun pixel(p: Spot, width: Int, height: Int): Pixel {
        val m = matrix(width, height)
        fun row(i: Int) = m[i] * p.x + m[i + 4] * p.y + m[i + 8] * p.z + m[i + 12]
        val w = row(3)
        return Pixel((row(0) / w + 1) / 2 * width, (1 - row(1) / w) / 2 * height)
    }

    companion object {
        /** Tangent of half the angle that the shorter side of the picture covers. A long lens: parallel lines stay nearly so. */
        private const val TAN = 0.28
        private const val LOWEST = 4.0
        private const val STRAIGHT = 89.5
        const val NEAREST = 12.0
        const val FURTHEST = 3_000.0

        /** Shows all of [box], from a corner as in a workshop, or from above. */
        fun around(box: Box, width: Int, height: Int, above: Boolean = false): Orbit {
            val o = Orbit(
                yaw = if (above) 0.0 else 38.0, pitch = if (above) 90.0 else 32.0, distance = 0.0,
                x = (box.left + box.right) / 2.0, y = (box.front + box.back) / 2.0, z = if (above) 0.0 else box.top / 2.0,
            )
            val short = min(width, height).coerceAtLeast(1)
            val tx = TAN * width / short * FILL
            val tu = TAN * height / short * FILL
            var far = 0.0
            for (x in listOf(box.left, box.right)) for (y in listOf(box.front, box.back)) for (z in listOf(0f, box.top)) {
                val dx = x - o.x; val dy = y - o.y; val dz = z - o.z
                val right = dx * o.cy - dy * o.sy
                val up = dx * o.sy * o.sp + dy * o.cy * o.sp + dz * o.cp
                val on = dx * o.sy * o.cp + dy * o.cy * o.cp - dz * o.sp
                far = max(far, max(kotlin.math.abs(right) / tx, kotlin.math.abs(up) / tu) - on)
            }
            return o.copy(distance = far.coerceIn(NEAREST * 2, FURTHEST))
        }

        /** How much of the picture the model may take. */
        private const val FILL = 0.86
    }
}
