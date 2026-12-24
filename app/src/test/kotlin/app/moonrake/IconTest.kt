package app.moonrake

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.drawable.AdaptiveIconDrawable
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.robolectric.annotation.GraphicsMode
import java.io.File
import kotlin.math.hypot

/** The launcher icon as it is, the themed version in light and dark, and the notification icon. */
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class IconTest : AppTest() {
    private val size = 432 // 108 dp, four times enlarged.

    /** Pixels the launcher shows for sure lie within 33 dp of the center. */
    private fun reach(b: Bitmap): Double {
        var far = 0.0
        for (y in 0 until b.height) for (x in 0 until b.width) if (Color.alpha(b.getPixel(x, y)) > 40) far = maxOf(far, hypot(x - b.width / 2.0, y - b.height / 2.0))
        return far / b.width * 108
    }

    @Test fun icons() {
        val icon = app.getDrawable(R.mipmap.ic_launcher) as AdaptiveIconDrawable
        assertNotNull("for themed icons", icon.monochrome)
        for (layer in listOf(icon.foreground!!, icon.monochrome!!)) {
            val b = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
            layer.setBounds(0, 0, size, size); layer.draw(Canvas(b))
            assertTrue("inside the safe zone: ${reach(b)}", reach(b) in 15.0..33.0)
        }
        val sheet = Bitmap.createBitmap(4 * 330 + 30, 350, Bitmap.Config.ARGB_8888)
        val c = Canvas(sheet).apply { drawColor(0xFF2A3038.toInt()) }
        fun circle(i: Int, fill: Int?, art: android.graphics.drawable.Drawable, tint: Int?, around: Int = size) {
            c.save()
            c.translate(30f + i * 330, 25f)
            val round = Path().apply { addCircle(150f, 150f, 144f, Path.Direction.CW) }
            c.clipPath(round)
            if (fill != null) c.drawPaint(Paint().apply { color = fill })
            // A launcher shows the middle 72 of the 108 dp.
            val off = (300 - around) / 2
            art.setBounds(off, off, off + around, off + around)
            if (tint != null) art.mutate().setTint(tint)
            art.draw(c)
            c.restore()
        }
        circle(0, app.getColor(R.color.icon_background), icon.foreground!!, null)
        circle(1, 0xFFD7E3F8.toInt(), icon.monochrome!!, 0xFF101C2B.toInt())
        circle(2, 0xFF23303F.toInt(), (app.getDrawable(R.mipmap.ic_launcher) as AdaptiveIconDrawable).monochrome!!, 0xFFD7E3F8.toInt())
        circle(3, 0xFF07090D.toInt(), app.getDrawable(R.drawable.ic_notification)!!, Color.WHITE, 160)
        File("../screenshots/icon.png").outputStream().use { sheet.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }
}
