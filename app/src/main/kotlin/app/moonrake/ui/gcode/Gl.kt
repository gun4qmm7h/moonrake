package app.moonrake.ui.gcode

import java.nio.ByteBuffer

/**
 * The part of OpenGL ES 3.0 that [Painter] uses. On the phone Android's own functions stand behind it. Tests put another
 * implementation there, so that the drawing code can be run and looked at without a phone.
 */
internal interface Gl {
    fun createShader(type: Int): Int
    fun shaderSource(shader: Int, source: String)
    fun compileShader(shader: Int)
    fun shaderOk(shader: Int): Boolean
    fun shaderLog(shader: Int): String
    fun deleteShader(shader: Int)
    fun createProgram(): Int
    fun attachShader(program: Int, shader: Int)
    fun linkProgram(program: Int)
    fun programOk(program: Int): Boolean
    fun programLog(program: Int): String
    fun useProgram(program: Int)
    fun uniformLocation(program: Int, name: String): Int
    fun uniform1i(at: Int, v: Int)
    fun uniform1f(at: Int, v: Float)
    fun uniform3f(at: Int, x: Float, y: Float, z: Float)
    fun uniform4f(at: Int, x: Float, y: Float, z: Float, w: Float)
    fun uniform4iv(at: Int, count: Int, v: IntArray)
    fun uniformMatrix4(at: Int, m: FloatArray)

    fun genBuffer(): Int
    fun bindBuffer(target: Int, buffer: Int)
    fun bufferData(target: Int, size: Int, data: ByteBuffer?, usage: Int)
    fun bufferSubData(target: Int, offset: Int, size: Int, data: ByteBuffer)
    fun deleteBuffer(buffer: Int)
    fun genVertexArray(): Int
    fun bindVertexArray(array: Int)
    fun enableVertexAttribArray(index: Int)
    fun vertexAttribPointer(index: Int, size: Int, type: Int, stride: Int, offset: Int)
    fun vertexAttribDivisor(index: Int, divisor: Int)
    fun drawArrays(mode: Int, first: Int, count: Int)
    fun drawElementsInstanced(mode: Int, count: Int, type: Int, offset: Int, instances: Int)

    fun viewport(width: Int, height: Int)
    fun clearColor(r: Float, g: Float, b: Float, a: Float)
    fun clear(mask: Int)
    fun colorMask(on: Boolean)
    fun enable(what: Int)
    fun disable(what: Int)
    fun depthFunc(func: Int)
    fun blendFunc(source: Int, target: Int)
    fun getError(): Int

    companion object {
        const val TRIANGLES = 4
        const val TRIANGLE_STRIP = 5
        const val ONE = 1
        const val ONE_MINUS_SRC_ALPHA = 0x0303
        const val LEQUAL = 0x0203
        const val DEPTH_TEST = 0x0B71
        const val BLEND = 0x0BE2
        const val UNSIGNED_BYTE = 0x1401
        const val FLOAT = 0x1406
        const val DEPTH_BUFFER_BIT = 0x0100
        const val COLOR_BUFFER_BIT = 0x4000
        const val ARRAY_BUFFER = 0x8892
        const val ELEMENT_ARRAY_BUFFER = 0x8893
        const val STATIC_DRAW = 0x88E4
        const val FRAGMENT_SHADER = 0x8B30
        const val VERTEX_SHADER = 0x8B31
        const val OUT_OF_MEMORY = 0x0505
    }
}

/** The graphics driver did not do what it should. */
internal class GlTrouble(message: String) : RuntimeException(message)
