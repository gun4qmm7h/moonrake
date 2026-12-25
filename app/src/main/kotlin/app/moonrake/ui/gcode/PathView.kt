package app.moonrake.ui.gcode

import android.annotation.SuppressLint
import android.content.Context
import android.opengl.EGL14
import android.opengl.EGLConfig
import android.opengl.EGLExt
import android.os.SystemClock
import android.view.Surface
import android.view.SurfaceHolder
import android.view.SurfaceView
import app.moonrake.core.gcode.Box
import app.moonrake.core.gcode.Glide
import app.moonrake.core.gcode.Orbit
import app.moonrake.core.gcode.Toolpath

/** What [PathView] shows, until it gets the next one. */
internal class Scene(
    val path: Toolpath,
    val view: Orbit,
    val place: Double,
    /** The layer in the lighter color, or -1 for none. While [live] it is the one at the nozzle. */
    val layer: Int,
    /** Glide to [place] instead of jumping there. */
    val live: Boolean,
    val smooth: Boolean,
    val nozzle: Boolean,
    val rest: Boolean,
    val last: IntArray?,
    val bed: Box,
    val paint: Paint,
)

/** Draws a [Scene] in 3D on a thread of its own. If that fails, [onTrouble] hears about it once, on the main thread. */
@SuppressLint("ViewConstructor")
internal class PathView(context: Context, private val onTrouble: (String) -> Unit) : SurfaceView(context), SurfaceHolder.Callback {
    private var drawer: Drawer? = null
    private var scene: Scene? = null

    init { holder.addCallback(this) }

    fun show(s: Scene) { scene = s; drawer?.show(s) }

    /** Android makes the surface just before the window is drawn, but Compose gives this view its size after that. So ask once more. */
    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) { super.onSizeChanged(w, h, oldw, oldh); post { invalidate() } }

    override fun surfaceCreated(holder: SurfaceHolder) = Unit

    override fun surfaceChanged(holder: SurfaceHolder, format: Int, width: Int, height: Int) {
        val d = drawer ?: Drawer(holder.surface) { why -> post { onTrouble(why) } }.also { drawer = it; it.start() }
        d.size(width, height)
        scene?.let(d::show)
    }

    override fun surfaceDestroyed(holder: SurfaceHolder) {
        // Android takes the surface away when this returns, so nothing may be drawing then.
        drawer?.end()
        drawer = null
    }
}

private class Drawer(private val surface: Surface, private val onTrouble: (String) -> Unit) : Thread("gcode-gl") {
    private val lock = Object()
    private var scene: Scene? = null
    private var width = 0
    private var height = 0
    private var changed = false
    private var over = false

    fun show(s: Scene) = change { scene = s }
    fun size(w: Int, h: Int) = change { width = w; height = h }
    fun end() { change { over = true }; join() }

    private fun change(what: () -> Unit) = synchronized(lock) { what(); changed = true; lock.notifyAll() }

    override fun run() {
        try {
            // The graphics driver may drop everything, for example when the phone wakes up. Then it starts over.
            var failed = 0
            while (failed < 3) {
                val pictures = Screen(surface).use { screen -> pictures(screen) } ?: return
                failed = if (pictures > 0) 0 else failed + 1
            }
            throw GlTrouble("The graphics chip keeps dropping the picture")
        } catch (e: Throwable) {
            if (synchronized(lock) { !over }) onTrouble(e.message ?: e.javaClass.simpleName)
        }
    }

    /** Draws until the end, then returns null, or until the driver has dropped everything, then returns how many pictures were drawn. */
    private fun pictures(screen: Screen): Int? {
        val painter = Painter(Gles)
        var glide: Glide? = null
        var on: Toolpath? = null
        var count = 0
        while (true) {
            val s: Scene?
            val w: Int
            val h: Int
            val fresh: Boolean
            synchronized(lock) {
                while (!over && !changed && glide?.moving != true) lock.wait()
                if (over) return null
                fresh = changed
                changed = false
                s = scene; w = width; h = height
            }
            if (s == null || w < 1 || h < 1) continue
            val now = SystemClock.uptimeMillis()
            if (on !== s.path) { on = s.path; glide = null }
            var place = s.place
            if (s.live) {
                val g = glide ?: Glide(s.path).also { glide = it; it.aim(s.place, now, false) }
                if (fresh) g.aim(s.place, now, s.smooth)
                place = g.step(now)
            } else {
                glide = null
            }
            val layer = if (s.live) s.path.layerOf(place.toInt() + 1) else s.layer
            val lit = if (layer < 0) s.path.corners else s.path.layers[layer].first
            painter.draw(Frame(s.path, s.view, place, lit, s.rest, s.last, if (s.nozzle) s.path.at(place) else null, s.bed, s.paint), w, h)
            if (!screen.show()) return count
            count++
            // About 30 pictures a second while something moves are enough, and spare the battery.
            if (glide?.moving == true) sleep((33 - (SystemClock.uptimeMillis() - now)).coerceAtLeast(1))
        }
    }
}

/** The connection between OpenGL and a surface, for the thread that makes it. */
private class Screen(surface: Surface) : AutoCloseable {
    private val display = EGL14.eglGetDisplay(EGL14.EGL_DEFAULT_DISPLAY)
    private var context = EGL14.EGL_NO_CONTEXT
    private var target = EGL14.EGL_NO_SURFACE

    init {
        try {
            val version = IntArray(2)
            if (!EGL14.eglInitialize(display, version, 0, version, 1)) fail("start")
            // Smooth edges and exact depth if possible, or else whatever there is.
            val config = config(24, 4) ?: config(24, 0) ?: config(16, 0) ?: fail("find a format")
            context = EGL14.eglCreateContext(display, config, EGL14.EGL_NO_CONTEXT, intArrayOf(EGL14.EGL_CONTEXT_CLIENT_VERSION, 3, EGL14.EGL_NONE), 0)
            if (context == EGL14.EGL_NO_CONTEXT) fail("start OpenGL ES 3")
            target = EGL14.eglCreateWindowSurface(display, config, surface, intArrayOf(EGL14.EGL_NONE), 0)
            if (target == EGL14.EGL_NO_SURFACE) fail("use the screen")
            if (!EGL14.eglMakeCurrent(display, target, target, context)) fail("begin")
        } catch (e: Throwable) {
            close()
            throw e
        }
    }

    private fun config(depth: Int, samples: Int): EGLConfig? {
        val wanted = intArrayOf(
            EGL14.EGL_RENDERABLE_TYPE, EGLExt.EGL_OPENGL_ES3_BIT_KHR, EGL14.EGL_SURFACE_TYPE, EGL14.EGL_WINDOW_BIT,
            EGL14.EGL_RED_SIZE, 8, EGL14.EGL_GREEN_SIZE, 8, EGL14.EGL_BLUE_SIZE, 8, EGL14.EGL_DEPTH_SIZE, depth,
            EGL14.EGL_SAMPLE_BUFFERS, if (samples > 0) 1 else 0, EGL14.EGL_SAMPLES, samples, EGL14.EGL_NONE,
        )
        val found = arrayOfNulls<EGLConfig>(1)
        val count = IntArray(1)
        return if (EGL14.eglChooseConfig(display, wanted, 0, found, 0, 1, count, 0) && count[0] > 0) found[0] else null
    }

    /** Puts what was drawn on the screen. False when the driver has dropped everything. */
    fun show(): Boolean {
        if (EGL14.eglSwapBuffers(display, target)) return true
        val e = EGL14.eglGetError()
        if (e == EGL14.EGL_CONTEXT_LOST) return false
        throw GlTrouble("The picture cannot be shown (error ${Integer.toHexString(e)})")
    }

    private fun fail(what: String): Nothing = throw GlTrouble("The graphics chip could not $what (error ${Integer.toHexString(EGL14.eglGetError())})")

    override fun close() {
        EGL14.eglMakeCurrent(display, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_CONTEXT)
        if (target != EGL14.EGL_NO_SURFACE) EGL14.eglDestroySurface(display, target)
        if (context != EGL14.EGL_NO_CONTEXT) EGL14.eglDestroyContext(display, context)
        // Other parts of Android use the same display, so it stays initialized.
        EGL14.eglReleaseThread()
    }
}
