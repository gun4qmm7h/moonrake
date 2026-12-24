package app.moonrake.ui.gcode

import app.moonrake.core.gcode.Box
import app.moonrake.core.gcode.Orbit
import app.moonrake.core.gcode.Spot
import app.moonrake.core.gcode.Toolpath
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin
import kotlin.math.sqrt

/** Colors as 0xRRGGBB. */
internal data class Paint(val line: Int, val lit: Int, val leftOut: Int, val grid: Int, val ground: Int, val nozzle: Int)

/** Everything that decides what one picture looks like. */
internal class Frame(
    val path: Toolpath,
    val view: Orbit,
    /** Everything up to this place is printed. */
    val place: Double,
    /** The first of the moves drawn in the lighter color. They go on up to [place]. */
    val lit: Int,
    /** Show faintly what is still to come. */
    val rest: Boolean,
    /** For each object the last move printed before it was left out, or null when nothing was. */
    val last: IntArray?,
    val nozzle: Spot?,
    val bed: Box,
    val paint: Paint,
)

/** Draws a [Frame] with OpenGL ES 3.0, on the one thread that has the context. */
internal class Painter(private val gl: Gl) {
    private val line = Program(Shaders.LINE_VERTEX, Shaders.LINE_FRAGMENT)
    private val bed = Program(Shaders.BED_VERTEX, Shaders.BED_FRAGMENT)
    private val nozzle = Program(Shaders.NOZZLE_VERTEX, Shaders.NOZZLE_FRAGMENT)
    private val lines = gl.genVertexArray()
    private val blank = gl.genVertexArray()
    private val shape = gl.genVertexArray()
    private val shapeSize: Int
    private var path: Toolpath? = null
    private var corners = 0

    init {
        gl.bindVertexArray(lines)
        // Which end, side and height, see the shader
        fill(floatArrayOf(1f, 1f, 1f, 1f, -1f, 1f, -1f, -1f, 1f, -1f, 1f, 1f, -1f, 1f, -1f, 1f, 1f, -1f, 1f, -1f, -1f))
        gl.enableVertexAttribArray(0)
        gl.vertexAttribPointer(0, 3, Gl.FLOAT, 12, 0)
        // Top, side, end. The last corner of each triangle tells which.
        val order = byteArrayOf(0, 1, 2, 3, 0, 2, 0, 3, 4, 5, 0, 4, 0, 5, 6, 1, 0, 6)
        gl.bindBuffer(Gl.ELEMENT_ARRAY_BUFFER, gl.genBuffer())
        gl.bufferData(Gl.ELEMENT_ARRAY_BUFFER, order.size, direct(order.size).apply { put(order); flip() }, Gl.STATIC_DRAW)

        gl.bindVertexArray(shape)
        val points = nozzleShape()
        shapeSize = points.size / 6
        fill(points)
        for (i in 0..1) { gl.enableVertexAttribArray(i); gl.vertexAttribPointer(i, 3, Gl.FLOAT, 24, i * 12) }
        check("set up")
    }

    fun draw(f: Frame, width: Int, height: Int) {
        if (f.path !== path) load(f.path)
        val to = min(f.place.toInt(), f.path.corners - 1)
        val g = f.paint.ground
        val view = f.view.matrix(width, height)
        gl.viewport(width, height)
        gl.clearColor((g shr 16 and 255) / 255f, (g shr 8 and 255) / 255f, (g and 255) / 255f, 1f)
        gl.clear(Gl.COLOR_BUFFER_BIT or Gl.DEPTH_BUFFER_BIT)
        gl.enable(Gl.DEPTH_TEST)
        gl.depthFunc(Gl.LEQUAL)
        gl.disable(Gl.BLEND)

        // What is printed, up to somewhere in the middle of a line
        gl.useProgram(line.id)
        gl.uniformMatrix4(line["uView"], view)
        f.view.eye.let { gl.uniform3f(line["uEye"], it.x.toFloat(), it.y.toFloat(), it.z.toFloat()) }
        light(line, f.view, 0.0)
        color(line["uLeftOut"], f.paint.leftOut)
        gl.uniform4iv(line["uLast"], 64, f.last ?: ALL)
        gl.uniform1i(line["uToCome"], 0)
        gl.uniform1f(line["uStrength"], 1f)
        val part = (f.place - to).toFloat()
        val until = if (part > 0 && to + 1 < f.path.corners) to + 1 else to
        gl.uniform1i(line["uTip"], if (until > to) until else -1)
        gl.uniform1f(line["uTipPart"], part)
        moves(1, min(until, f.lit - 1), f.paint.line)
        moves(max(1, f.lit), until, f.paint.lit)

        f.nozzle?.let { at ->
            gl.bindVertexArray(shape)
            gl.useProgram(nozzle.id)
            gl.uniformMatrix4(nozzle["uView"], view)
            gl.uniform3f(nozzle["uAt"], at.x.toFloat(), at.y.toFloat(), at.z.toFloat())
            // As large as a real one, but never too small to be seen, and close up not so large that it hides the print
            val screen = f.view.scale(width, height) * min(width, height) / NOZZLE_HEIGHT
            gl.uniform1f(nozzle["uSize"], 1.0.coerceIn(screen * 0.075, screen * 0.2).toFloat())
            light(nozzle, f.view, 0.5)
            color(nozzle["uColor"], f.paint.nozzle)
            gl.drawArrays(Gl.TRIANGLES, 0, shapeSize)
        }

        gl.enable(Gl.BLEND)
        gl.blendFunc(Gl.ONE, Gl.ONE_MINUS_SRC_ALPHA)
        gl.bindVertexArray(blank)
        gl.useProgram(bed.id)
        gl.uniformMatrix4(bed["uView"], view)
        gl.uniform4f(bed["uBed"], f.bed.left, f.bed.front, f.bed.right, f.bed.back)
        color(bed["uColor"], f.paint.grid)
        gl.drawArrays(Gl.TRIANGLE_STRIP, 0, 4)

        if (f.rest) {
            gl.useProgram(line.id)
            gl.uniform1i(line["uToCome"], 1)
            gl.uniform1i(line["uDone"], to)
            gl.uniform1i(line["uTip"], -1)
            gl.uniform1f(line["uStrength"], FAINT)
            // Objects that were left out have gaps further back.
            val from = max(1, 1 + (f.last?.minOrNull()?.let { min(it, to) } ?: to))
            // First only how far away everything is, so that of all lines in a row just the nearest one shows.
            gl.colorMask(false)
            moves(from, f.path.corners - 1, f.paint.line)
            gl.colorMask(true)
            moves(from, f.path.corners - 1, f.paint.line)
        }
        check("draw")
    }

    private fun moves(from: Int, to: Int, rgb: Int) {
        if (to < from) return
        color(line["uColor"], rgb)
        gl.bindVertexArray(lines)
        gl.bindBuffer(Gl.ARRAY_BUFFER, corners)
        for (i in 1..4) { gl.enableVertexAttribArray(i); gl.vertexAttribDivisor(i, 1) }
        // In portions, so that the graphics chip never has to work through all of it in one go.
        for (first in from..to step PORTION) {
            val at = (first - 1) * Corners.BYTES
            for (end in 0..1) {
                gl.vertexAttribPointer(1 + 2 * end, 3, Gl.FLOAT, Corners.BYTES, at + end * Corners.BYTES)
                gl.vertexAttribPointer(2 + 2 * end, 4, Gl.UNSIGNED_BYTE, Corners.BYTES, at + end * Corners.BYTES + 12)
            }
            gl.uniform1i(line["uFirst"], first)
            gl.drawElementsInstanced(Gl.TRIANGLES, 18, Gl.UNSIGNED_BYTE, 0, min(PORTION, to - first + 1))
        }
    }

    /** The light comes from the left, over the shoulder of whoever looks. */
    private fun light(p: Program, view: Orbit, up: Double) {
        val a = (view.yaw + 38) * PI / 180
        val level = sqrt(1 - up * up)
        gl.uniform3f(p["uLight"], (-sin(a) * level).toFloat(), (-cos(a) * level).toFloat(), up.toFloat())
    }

    private fun color(at: Int, rgb: Int) = gl.uniform3f(at, (rgb shr 16 and 255) / 255f, (rgb shr 8 and 255) / 255f, (rgb and 255) / 255f)

    private fun load(p: Toolpath) {
        if (corners != 0) gl.deleteBuffer(corners)
        path = null
        corners = gl.genBuffer()
        gl.bindVertexArray(blank)
        gl.bindBuffer(Gl.ARRAY_BUFFER, corners)
        gl.bufferData(Gl.ARRAY_BUFFER, max(1, p.corners) * Corners.BYTES, null, Gl.STATIC_DRAW)
        val piece = direct(CHUNK * Corners.BYTES)
        for (at in 0 until p.corners step CHUNK) {
            piece.clear()
            Corners.put(p, at, min(at + CHUNK, p.corners), piece)
            piece.flip()
            gl.bufferSubData(Gl.ARRAY_BUFFER, at * Corners.BYTES, piece.remaining(), piece)
        }
        check("load the path")
        path = p
    }

    private fun direct(bytes: Int): ByteBuffer = ByteBuffer.allocateDirect(bytes).order(ByteOrder.nativeOrder())

    private fun fill(v: FloatArray) {
        gl.bindBuffer(Gl.ARRAY_BUFFER, gl.genBuffer())
        gl.bufferData(Gl.ARRAY_BUFFER, v.size * 4, direct(v.size * 4).apply { v.forEach { putFloat(it) }; flip() }, Gl.STATIC_DRAW)
    }

    private fun check(what: String) {
        val e = gl.getError()
        if (e != 0) throw GlTrouble(if (e == Gl.OUT_OF_MEMORY) "Not enough graphics memory to $what" else "The graphics chip could not $what (error ${Integer.toHexString(e)})")
    }

    private inner class Program(vertex: String, fragment: String) {
        val id = gl.createProgram()
        private val places = HashMap<String, Int>()

        init {
            for ((type, source) in listOf(Gl.VERTEX_SHADER to vertex, Gl.FRAGMENT_SHADER to fragment)) {
                val s = gl.createShader(type)
                gl.shaderSource(s, source)
                gl.compileShader(s)
                if (!gl.shaderOk(s)) throw GlTrouble("The graphics driver refuses a shader: " + gl.shaderLog(s).trim().take(200))
                gl.attachShader(id, s)
                gl.deleteShader(s)
            }
            gl.linkProgram(id)
            if (!gl.programOk(id)) throw GlTrouble("The graphics driver refuses a program: " + gl.programLog(id).trim().take(200))
        }

        operator fun get(name: String): Int = places.getOrPut(name) { gl.uniformLocation(id, name) }
    }

    private companion object {
        /** Corners that are sent to the graphics chip at once. */
        const val CHUNK = 32 * 1024
        const val PORTION = 40_000

        /** How strong the part that is still to come is shown. */
        const val FAINT = 0.13f
        val ALL = IntArray(256) { Int.MAX_VALUE }

        /** Millimetres from the tip to the top of the shape below. */
        const val NOZZLE_HEIGHT = 13.0

        /** A nozzle standing on its tip: a cone, a hexagon and a round shaft. Triangles of points and the directions they face. */
        fun nozzleShape(): FloatArray {
            val out = ArrayList<Float>()
            fun ring(pieces: Int, r1: Double, z1: Double, r2: Double, z2: Double, round: Boolean) {
                val lean = (r1 - r2) / (z2 - z1)
                val n = sqrt(1 + lean * lean)
                for (i in 0 until pieces) {
                    val a = 2 * PI * i / pieces
                    val b = 2 * PI * (i + 1) / pieces
                    for ((at, top) in listOf(a to false, b to false, b to true, a to false, b to true, a to true)) {
                        val r = if (top) r2 else r1
                        val facing = if (round) at else (a + b) / 2
                        listOf(r * cos(at), r * sin(at), if (top) z2 else z1, cos(facing) / n, sin(facing) / n, lean / n).forEach { out += it.toFloat() }
                    }
                }
            }
            fun lid(pieces: Int, r: Double, z: Double) {
                for (i in 0 until pieces) for ((s, at) in listOf(0.0 to 0, r to i, r to i + 1)) {
                    val a = 2 * PI * at / pieces
                    listOf(s * cos(a), s * sin(a), z, 0.0, 0.0, 1.0).forEach { out += it.toFloat() }
                }
            }
            ring(24, 0.35, 0.0, 2.6, 2.6, true)
            ring(6, 3.9, 2.6, 3.9, 6.4, false)
            lid(6, 3.9, 6.4)
            ring(24, 2.6, 6.4, 2.6, NOZZLE_HEIGHT, true)
            lid(24, 2.6, NOZZLE_HEIGHT)
            return out.toFloatArray()
        }
    }
}
