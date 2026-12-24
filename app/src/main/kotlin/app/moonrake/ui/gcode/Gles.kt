package app.moonrake.ui.gcode

import android.opengl.GLES30 as G
import java.nio.ByteBuffer

/** [Gl] as Android provides it. Needs a current context on the calling thread. */
internal object Gles : Gl {
    private val one = IntArray(1)
    private inline fun new(make: (IntArray) -> Unit): Int { make(one); return one[0] }
    private inline fun old(name: Int, delete: (IntArray) -> Unit) { one[0] = name; delete(one) }

    override fun createShader(type: Int): Int = G.glCreateShader(type)
    override fun shaderSource(shader: Int, source: String) = G.glShaderSource(shader, source)
    override fun compileShader(shader: Int) = G.glCompileShader(shader)
    override fun shaderOk(shader: Int): Boolean = new { G.glGetShaderiv(shader, G.GL_COMPILE_STATUS, it, 0) } == G.GL_TRUE
    override fun shaderLog(shader: Int): String = G.glGetShaderInfoLog(shader).orEmpty()
    override fun deleteShader(shader: Int) = G.glDeleteShader(shader)
    override fun createProgram(): Int = G.glCreateProgram()
    override fun attachShader(program: Int, shader: Int) = G.glAttachShader(program, shader)
    override fun linkProgram(program: Int) = G.glLinkProgram(program)
    override fun programOk(program: Int): Boolean = new { G.glGetProgramiv(program, G.GL_LINK_STATUS, it, 0) } == G.GL_TRUE
    override fun programLog(program: Int): String = G.glGetProgramInfoLog(program).orEmpty()
    override fun useProgram(program: Int) = G.glUseProgram(program)
    override fun uniformLocation(program: Int, name: String): Int = G.glGetUniformLocation(program, name)
    override fun uniform1i(at: Int, v: Int) = G.glUniform1i(at, v)
    override fun uniform1f(at: Int, v: Float) = G.glUniform1f(at, v)
    override fun uniform3f(at: Int, x: Float, y: Float, z: Float) = G.glUniform3f(at, x, y, z)
    override fun uniform4f(at: Int, x: Float, y: Float, z: Float, w: Float) = G.glUniform4f(at, x, y, z, w)
    override fun uniform4iv(at: Int, count: Int, v: IntArray) = G.glUniform4iv(at, count, v, 0)
    override fun uniformMatrix4(at: Int, m: FloatArray) = G.glUniformMatrix4fv(at, 1, false, m, 0)

    override fun genBuffer(): Int = new { G.glGenBuffers(1, it, 0) }
    override fun bindBuffer(target: Int, buffer: Int) = G.glBindBuffer(target, buffer)
    override fun bufferData(target: Int, size: Int, data: ByteBuffer?, usage: Int) = G.glBufferData(target, size, data, usage)
    override fun bufferSubData(target: Int, offset: Int, size: Int, data: ByteBuffer) = G.glBufferSubData(target, offset, size, data)
    override fun deleteBuffer(buffer: Int) = old(buffer) { G.glDeleteBuffers(1, it, 0) }
    override fun genVertexArray(): Int = new { G.glGenVertexArrays(1, it, 0) }
    override fun bindVertexArray(array: Int) = G.glBindVertexArray(array)
    override fun enableVertexAttribArray(index: Int) = G.glEnableVertexAttribArray(index)
    override fun vertexAttribPointer(index: Int, size: Int, type: Int, stride: Int, offset: Int) = G.glVertexAttribPointer(index, size, type, false, stride, offset)
    override fun vertexAttribDivisor(index: Int, divisor: Int) = G.glVertexAttribDivisor(index, divisor)
    override fun drawArrays(mode: Int, first: Int, count: Int) = G.glDrawArrays(mode, first, count)
    override fun drawElementsInstanced(mode: Int, count: Int, type: Int, offset: Int, instances: Int) = G.glDrawElementsInstanced(mode, count, type, offset, instances)

    override fun viewport(width: Int, height: Int) = G.glViewport(0, 0, width, height)
    override fun clearColor(r: Float, g: Float, b: Float, a: Float) = G.glClearColor(r, g, b, a)
    override fun clear(mask: Int) = G.glClear(mask)
    override fun colorMask(on: Boolean) = G.glColorMask(on, on, on, on)
    override fun enable(what: Int) = G.glEnable(what)
    override fun disable(what: Int) = G.glDisable(what)
    override fun depthFunc(func: Int) = G.glDepthFunc(func)
    override fun blendFunc(source: Int, target: Int) = G.glBlendFunc(source, target)
    override fun getError(): Int = G.glGetError()
}
