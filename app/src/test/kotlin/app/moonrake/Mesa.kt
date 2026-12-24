package app.moonrake

import app.moonrake.ui.gcode.Frame
import app.moonrake.ui.gcode.Gl
import app.moonrake.ui.gcode.Painter
import com.sun.jna.Library
import com.sun.jna.Native
import com.sun.jna.Pointer
import com.sun.jna.ptr.IntByReference
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * OpenGL ES 3 without a screen, by Mesa's software driver. A machine without libEGL and libGLESv2 has none, and
 * the tests that need it are skipped there.
 */
internal class Mesa private constructor(private val es: Es) : Gl {
    interface Egl : Library {
        fun eglGetPlatformDisplay(platform: Int, native: Pointer?, attributes: Pointer?): Pointer?
        fun eglInitialize(display: Pointer, major: IntByReference, minor: IntByReference): Boolean
        fun eglBindAPI(api: Int): Boolean
        fun eglChooseConfig(display: Pointer, attributes: IntArray, configs: Array<Pointer?>, size: Int, count: IntByReference): Boolean
        fun eglCreateContext(display: Pointer, config: Pointer?, share: Pointer?, attributes: IntArray): Pointer?
        fun eglMakeCurrent(display: Pointer, draw: Pointer?, read: Pointer?, context: Pointer?): Boolean
    }

    interface Es : Library {
        fun glCreateShader(type: Int): Int
        fun glShaderSource(shader: Int, count: Int, source: Array<String>, length: Pointer?)
        fun glCompileShader(shader: Int)
        fun glGetShaderiv(shader: Int, name: Int, out: IntByReference)
        fun glGetShaderInfoLog(shader: Int, size: Int, length: IntByReference, out: ByteArray)
        fun glDeleteShader(shader: Int)
        fun glCreateProgram(): Int
        fun glAttachShader(program: Int, shader: Int)
        fun glLinkProgram(program: Int)
        fun glGetProgramiv(program: Int, name: Int, out: IntByReference)
        fun glGetProgramInfoLog(program: Int, size: Int, length: IntByReference, out: ByteArray)
        fun glUseProgram(program: Int)
        fun glGetUniformLocation(program: Int, name: String): Int
        fun glUniform1i(at: Int, v: Int)
        fun glUniform1f(at: Int, v: Float)
        fun glUniform3f(at: Int, x: Float, y: Float, z: Float)
        fun glUniform4f(at: Int, x: Float, y: Float, z: Float, w: Float)
        fun glUniform4iv(at: Int, count: Int, v: IntArray)
        fun glUniformMatrix4fv(at: Int, count: Int, transpose: Byte, m: FloatArray)
        fun glGenBuffers(n: Int, out: IntByReference)
        fun glBindBuffer(target: Int, buffer: Int)
        fun glBufferData(target: Int, size: Long, data: ByteBuffer?, usage: Int)
        fun glBufferSubData(target: Int, offset: Long, size: Long, data: ByteBuffer)
        fun glDeleteBuffers(n: Int, names: IntByReference)
        fun glGenVertexArrays(n: Int, out: IntByReference)
        fun glBindVertexArray(array: Int)
        fun glEnableVertexAttribArray(index: Int)
        fun glVertexAttribPointer(index: Int, size: Int, type: Int, normalized: Byte, stride: Int, offset: Long)
        fun glVertexAttribDivisor(index: Int, divisor: Int)
        fun glDrawArrays(mode: Int, first: Int, count: Int)
        fun glDrawElementsInstanced(mode: Int, count: Int, type: Int, offset: Long, instances: Int)
        fun glViewport(x: Int, y: Int, width: Int, height: Int)
        fun glClearColor(r: Float, g: Float, b: Float, a: Float)
        fun glClear(mask: Int)
        fun glColorMask(r: Byte, g: Byte, b: Byte, a: Byte)
        fun glEnable(what: Int)
        fun glDisable(what: Int)
        fun glDepthFunc(func: Int)
        fun glBlendFunc(source: Int, target: Int)
        fun glGetError(): Int

        // Only for the picture that stands in for the window
        fun glGenFramebuffers(n: Int, out: IntByReference)
        fun glBindFramebuffer(target: Int, framebuffer: Int)
        fun glDeleteFramebuffers(n: Int, names: IntByReference)
        fun glGenRenderbuffers(n: Int, out: IntByReference)
        fun glBindRenderbuffer(target: Int, renderbuffer: Int)
        fun glRenderbufferStorageMultisample(target: Int, samples: Int, format: Int, width: Int, height: Int)
        fun glFramebufferRenderbuffer(target: Int, attachment: Int, kind: Int, renderbuffer: Int)
        fun glDeleteRenderbuffers(n: Int, names: IntByReference)
        fun glCheckFramebufferStatus(target: Int): Int
        fun glBlitFramebuffer(a: Int, b: Int, c: Int, d: Int, e: Int, f: Int, g: Int, h: Int, mask: Int, filter: Int)
        fun glReadPixels(x: Int, y: Int, width: Int, height: Int, format: Int, type: Int, out: ByteBuffer)
    }

    private fun new(make: (IntByReference) -> Unit) = IntByReference().also(make).value
    private fun log(read: (Int, IntByReference, ByteArray) -> Unit): String { val n = IntByReference(); val b = ByteArray(4000); read(b.size, n, b); return String(b, 0, n.value) }

    override fun createShader(type: Int) = es.glCreateShader(type)
    override fun shaderSource(shader: Int, source: String) = es.glShaderSource(shader, 1, arrayOf(source), null)
    override fun compileShader(shader: Int) = es.glCompileShader(shader)
    override fun shaderOk(shader: Int) = new { es.glGetShaderiv(shader, 0x8B81, it) } == 1
    override fun shaderLog(shader: Int) = log { size, n, out -> es.glGetShaderInfoLog(shader, size, n, out) }
    override fun deleteShader(shader: Int) = es.glDeleteShader(shader)
    override fun createProgram() = es.glCreateProgram()
    override fun attachShader(program: Int, shader: Int) = es.glAttachShader(program, shader)
    override fun linkProgram(program: Int) = es.glLinkProgram(program)
    override fun programOk(program: Int) = new { es.glGetProgramiv(program, 0x8B82, it) } == 1
    override fun programLog(program: Int) = log { size, n, out -> es.glGetProgramInfoLog(program, size, n, out) }
    override fun useProgram(program: Int) = es.glUseProgram(program)
    override fun uniformLocation(program: Int, name: String) = es.glGetUniformLocation(program, name).also { check(it >= 0) { "No uniform $name" } }
    override fun uniform1i(at: Int, v: Int) = es.glUniform1i(at, v)
    override fun uniform1f(at: Int, v: Float) = es.glUniform1f(at, v)
    override fun uniform3f(at: Int, x: Float, y: Float, z: Float) = es.glUniform3f(at, x, y, z)
    override fun uniform4f(at: Int, x: Float, y: Float, z: Float, w: Float) = es.glUniform4f(at, x, y, z, w)
    override fun uniform4iv(at: Int, count: Int, v: IntArray) = es.glUniform4iv(at, count, v)
    override fun uniformMatrix4(at: Int, m: FloatArray) = es.glUniformMatrix4fv(at, 1, 0, m)
    override fun genBuffer() = new { es.glGenBuffers(1, it) }
    override fun bindBuffer(target: Int, buffer: Int) = es.glBindBuffer(target, buffer)
    override fun bufferData(target: Int, size: Int, data: ByteBuffer?, usage: Int) {
        check(data == null || data.remaining() == size) { "$size bytes promised, ${data?.remaining()} there" }
        es.glBufferData(target, size.toLong(), data, usage)
    }
    override fun bufferSubData(target: Int, offset: Int, size: Int, data: ByteBuffer) = es.glBufferSubData(target, offset.toLong(), size.toLong(), data)
    override fun deleteBuffer(buffer: Int) = es.glDeleteBuffers(1, IntByReference(buffer))
    override fun genVertexArray() = new { es.glGenVertexArrays(1, it) }
    override fun bindVertexArray(array: Int) = es.glBindVertexArray(array)
    override fun enableVertexAttribArray(index: Int) = es.glEnableVertexAttribArray(index)
    override fun vertexAttribPointer(index: Int, size: Int, type: Int, stride: Int, offset: Int) = es.glVertexAttribPointer(index, size, type, 0, stride, offset.toLong())
    override fun vertexAttribDivisor(index: Int, divisor: Int) = es.glVertexAttribDivisor(index, divisor)
    override fun drawArrays(mode: Int, first: Int, count: Int) = es.glDrawArrays(mode, first, count)
    override fun drawElementsInstanced(mode: Int, count: Int, type: Int, offset: Int, instances: Int) = es.glDrawElementsInstanced(mode, count, type, offset.toLong(), instances)
    override fun viewport(width: Int, height: Int) = es.glViewport(0, 0, width, height)
    override fun clearColor(r: Float, g: Float, b: Float, a: Float) = es.glClearColor(r, g, b, a)
    override fun clear(mask: Int) = es.glClear(mask)
    override fun colorMask(on: Boolean) = (if (on) 1 else 0).toByte().let { es.glColorMask(it, it, it, it) }
    override fun enable(what: Int) = es.glEnable(what)
    override fun disable(what: Int) = es.glDisable(what)
    override fun depthFunc(func: Int) = es.glDepthFunc(func)
    override fun blendFunc(source: Int, target: Int) = es.glBlendFunc(source, target)
    override fun getError() = es.glGetError()

    private fun target(samples: Int, width: Int, height: Int, depth: Boolean): Pair<Int, List<Int>> {
        val f = new { es.glGenFramebuffers(1, it) }
        es.glBindFramebuffer(FRAMEBUFFER, f)
        val parts = (if (depth) listOf(0x8CE0 to 0x8058, 0x8D00 to 0x81A6) else listOf(0x8CE0 to 0x8058)).map { (attachment, format) ->
            val r = new { es.glGenRenderbuffers(1, it) }
            es.glBindRenderbuffer(RENDERBUFFER, r)
            es.glRenderbufferStorageMultisample(RENDERBUFFER, samples, format, width, height)
            es.glFramebufferRenderbuffer(FRAMEBUFFER, attachment, RENDERBUFFER, r)
            r
        }
        check(es.glCheckFramebufferStatus(FRAMEBUFFER) == 0x8CD5)
        return f to parts
    }

    /** The picture as 0xAARRGGBB, row by row from the top. */
    fun picture(frame: Frame, width: Int, height: Int): IntArray {
        val window = target(4, width, height, true)
        Painter(this).draw(frame, width, height)
        val flat = target(0, width, height, false)
        es.glBindFramebuffer(0x8CA8, window.first)
        es.glBlitFramebuffer(0, 0, width, height, 0, 0, width, height, Gl.COLOR_BUFFER_BIT, 0x2600)
        es.glBindFramebuffer(FRAMEBUFFER, flat.first)
        val b = ByteBuffer.allocateDirect(width * height * 4).order(ByteOrder.LITTLE_ENDIAN)
        es.glReadPixels(0, 0, width, height, 0x1908, Gl.UNSIGNED_BYTE, b)
        for ((f, parts) in listOf(window, flat)) { es.glDeleteFramebuffers(1, IntByReference(f)); parts.forEach { es.glDeleteRenderbuffers(1, IntByReference(it)) } }
        check(es.glGetError() == 0)
        return IntArray(width * height) { i ->
            val v = b.getInt(((height - 1 - i / width) * width + i % width) * 4)
            (0xFF shl 24) or (v and 0xFF shl 16) or (v and 0xFF00) or (v shr 16 and 0xFF)
        }
    }

    companion object {
        private const val FRAMEBUFFER = 0x8D40
        private const val RENDERBUFFER = 0x8D41

        /** Null when this machine cannot do it. The context belongs to the calling thread. */
        fun start(): Mesa? = try {
            val egl = Native.load("libEGL.so.1", Egl::class.java)
            val es = Native.load("libGLESv2.so.2", Es::class.java)
            val display = egl.eglGetPlatformDisplay(0x31DD, null, null)!!
            check(egl.eglInitialize(display, IntByReference(), IntByReference()) && egl.eglBindAPI(0x30A0))
            val configs = arrayOfNulls<Pointer>(1)
            egl.eglChooseConfig(display, intArrayOf(0x3040, 0x40, 0x3033, 0, 0x3038), configs, 1, IntByReference())
            val context = egl.eglCreateContext(display, configs[0], null, intArrayOf(0x3098, 3, 0x3038))!!
            check(egl.eglMakeCurrent(display, null, null, context))
            Mesa(es)
        } catch (e: Throwable) {
            println("No software OpenGL ES here: $e")
            null
        }
    }
}
