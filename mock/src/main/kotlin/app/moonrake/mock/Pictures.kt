package app.moonrake.mock

import java.awt.BasicStroke
import java.awt.Color
import java.awt.Graphics2D
import java.awt.Polygon
import java.awt.RenderingHints
import java.awt.image.BufferedImage
import java.io.ByteArrayOutputStream
import javax.imageio.ImageIO

/** Drawn on the fly, so no image files are needed. */
internal object Pictures {
    init { System.setProperty("java.awt.headless", "true") }

    private val top = Color(0xF2, 0x9A, 0x5B)
    private val left = Color(0xD8, 0x74, 0x34)
    private val right = Color(0xA9, 0x55, 0x22)

    /** A simple block-shaped part, the way slicers render previews. */
    fun part(kind: Int, size: Int): ByteArray {
        val img = BufferedImage(size, size, BufferedImage.TYPE_INT_ARGB)
        val g = img.createGraphics().smooth()
        g.scale(size / 100.0, size / 100.0)
        when (kind) {
            1 -> { g.box(50.0, 74.0, 34.0, 20.0, 8.0); g.box(36.0, 58.0, 10.0, 20.0, 34.0) }
            2 -> { g.box(50.0, 70.0, 22.0, 22.0, 12.0); g.box(50.0, 56.0, 10.0, 22.0, 14.0) }
            3 -> { g.box(50.0, 72.0, 28.0, 28.0, 22.0); g.box(50.0, 48.0, 14.0, 14.0, 20.0) }
            else -> { g.box(50.0, 78.0, 32.0, 32.0, 8.0); g.box(50.0, 68.0, 8.0, 8.0, 46.0) }
        }
        g.dispose()
        return img.encode("png")
    }

    private fun Graphics2D.box(cx: Double, cy: Double, w: Double, d: Double, h: Double) {
        fun p(x: Double, y: Double, z: Double) = (cx + (x - y) * 0.87).toInt() to (cy + (x + y) * 0.5 - z).toInt()
        fun face(c: Color, vararg q: Pair<Int, Int>) { color = c; fillPolygon(Polygon(q.map { it.first }.toIntArray(), q.map { it.second }.toIntArray(), q.size)) }
        val a = w / 2; val b = d / 2
        face(top, p(-a, -b, h), p(a, -b, h), p(a, b, h), p(-a, b, h))
        face(left, p(-a, b, h), p(a, b, h), p(a, b, 0.0), p(-a, b, 0.0))
        face(right, p(a, -b, h), p(a, b, h), p(a, b, 0.0), p(a, -b, 0.0))
    }

    /** One webcam frame: a printer seen from the front, with the head moving along. */
    fun camera(frame: Int): ByteArray {
        val img = BufferedImage(640, 480, BufferedImage.TYPE_INT_RGB)
        val g = img.createGraphics().smooth()
        g.color = Color(0x1B, 0x1E, 0x24); g.fillRect(0, 0, 640, 480)
        g.color = Color(0x2B, 0x30, 0x39); g.fillRect(0, 380, 640, 100)
        g.color = Color(0x3A, 0x40, 0x4B); g.fillRect(90, 40, 26, 360); g.fillRect(524, 40, 26, 360); g.fillRect(90, 40, 460, 22)
        g.color = Color(0x50, 0x58, 0x66); g.fillRect(116, 190, 408, 20)
        g.color = Color(0x12, 0x14, 0x18); g.fillRect(150, 360, 340, 14)
        g.color = left; g.fillRect(270, 300, 100, 60)
        val x = 250 + (frame * 7) % 120
        g.color = Color(0x62, 0x6B, 0x7B); g.fillRect(x, 170, 60, 70)
        g.color = Color(0xC9, 0xA4, 0x5C); g.fillPolygon(intArrayOf(x + 20, x + 40, x + 30), intArrayOf(240, 240, 300), 3)
        g.stroke = BasicStroke(3f)
        g.dispose()
        return img.encode("jpg")
    }

    private fun Graphics2D.smooth() = apply { setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON) }
    private fun BufferedImage.encode(type: String) = ByteArrayOutputStream().also { ImageIO.write(this, type, it) }.toByteArray()
}
