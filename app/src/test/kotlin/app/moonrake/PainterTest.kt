package app.moonrake

import app.moonrake.core.gcode.Box
import app.moonrake.core.gcode.GcodeReader
import app.moonrake.core.gcode.Orbit
import app.moonrake.core.gcode.Spot
import app.moonrake.mock.Slicer
import app.moonrake.ui.gcode.Frame
import app.moonrake.ui.gcode.Paint
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeNotNull
import org.junit.Test
import java.awt.image.BufferedImage
import java.io.ByteArrayInputStream
import java.io.File
import javax.imageio.ImageIO

/** The app's own shaders and drawing code on a real OpenGL ES. What they look like on the phone's chip only the phone shows. */
class PainterTest {
    private val paint = Paint(line = 0xD9774B, lit = 0xF7B08C, leftOut = 0x5C6473, grid = 0x3A4352, ground = 0x07090D, nozzle = 0xE0B04A)
    private val bed = Box(0f, 0f, 235f, 235f, 250f)
    private val path = GcodeReader(1_000_000).read(ByteArrayInputStream(Slicer().slice(Slicer.bracket()).bytes))
    private val w = 1080
    private val h = 1400

    private fun save(name: String, p: IntArray) {
        val i = BufferedImage(w, h, BufferedImage.TYPE_INT_RGB)
        i.setRGB(0, 0, w, h, p, 0, w)
        ImageIO.write(i, "png", File("build/gl").apply { mkdirs() }.resolve("$name.png"))
    }

    private fun reddish(p: IntArray) = p.count { (it shr 16 and 255) > (it and 255) + 60 }

    @Test fun `draws a print`() {
        val mesa = Mesa.start()
        assumeNotNull(mesa)
        val view = Orbit.around(path.box!!, w, h)
        val layer = path.layers[44]
        val place = layer.first + 90.4
        fun frame(place: Double, eye: Orbit = view, rest: Boolean = true, last: IntArray? = null, nozzle: Spot? = path.at(place), lit: Int = layer.first) =
            Frame(path, eye, place, lit, rest, last, nozzle, bed, paint)
        val live = mesa!!.picture(frame(place), w, h)
        save("live", live)
        val alone = mesa.picture(frame(place, rest = false, nozzle = null), w, h)
        val none = mesa.picture(frame(0.0, rest = false, nozzle = null, lit = 1), w, h)
        assertEquals("nothing printed", 0, reddish(none))
        val whole = mesa.picture(frame(path.end, rest = false, nozzle = null, lit = path.corners), w, h)
        save("whole", whole)
        assertTrue("${reddish(alone)} ${reddish(whole)}", reddish(alone) > 50_000 && reddish(whole) > reddish(alone) * 1.1)
        // The nozzle is where its place is on the screen.
        val at = view.pixel(path.at(place), w, h)
        assertTrue("$at", live[(at.y.toInt() - 12) * w + at.x.toInt()].let { (it shr 16 and 255) > 120 && (it and 255) < 140 })
        // An object left out from the start is not shown as printed.
        val skipped = IntArray(256) { if (it == 1) -1 else Int.MAX_VALUE }
        val left = mesa.picture(frame(place, rest = false, last = skipped, nozzle = null), w, h)
        assertTrue("${reddish(left)} ${reddish(alone)}", reddish(left) < reddish(alone) * 0.95)
        save("top", mesa.picture(frame(place, eye = Orbit.around(path.box!!, w, h, above = true), last = skipped), w, h))
        save("close", mesa.picture(frame(place, eye = view.zoom(6.0, at.x, at.y, w, h, bed)), w, h))
    }
}
