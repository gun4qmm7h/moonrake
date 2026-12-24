package app.moonrake

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import app.moonrake.ui.Page
import app.moonrake.ui.Tab
import app.moonrake.ui.theme.Glyphs
import app.moonrake.ui.theme.Ink
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.max
import kotlin.math.min

class FoundationTest : UiTest() {
    private fun contrast(a: Color, b: Color): Float {
        val (x, y) = a.luminance() to b.luminance()
        return (max(x, y) + 0.05f) / (min(x, y) + 0.05f)
    }

    @Test fun `text is readable on every surface`() {
        for (on in listOf(Ink.Night, Ink.Surface, Ink.Raised)) {
            for (ink in listOf(Ink.Text, Ink.Dim, Ink.Silver, Ink.Amber, Ink.Green, Ink.Red)) assertTrue("$ink on $on is ${contrast(ink, on)}", contrast(ink, on) >= 4.5f)
            assertTrue("switched-off controls stay visible on $on: ${contrast(Ink.Off, on)}", contrast(Ink.Off, on) >= 3f)
        }
        for (fill in listOf(Ink.Silver, Ink.Red)) assertTrue(contrast(Ink.Night, fill) >= 4.5f)
    }

    @Test fun `every icon can be drawn`() {
        val getters = Glyphs::class.java.methods.filter { it.name.startsWith("get") && it.returnType.simpleName == "ImageVector" }
        assertTrue(getters.size > 40)
        for (g in getters) assertEquals(g.name, 24f, (g.invoke(Glyphs) as androidx.compose.ui.graphics.vector.ImageVector).viewportWidth)
    }

    @Test fun `every tab and page opens, and back leads home`() {
        start()
        for (t in Tab.entries) { compose.runOnIdle { nav.show(t) }; compose.waitForIdle() }
        for (p in Page.entries) { compose.runOnIdle { nav.open(p) }; compose.waitForIdle() }
        repeat(Page.entries.size) { assertTrue(nav.canGoBack); compose.runOnIdle { nav.back() } }
        assertEquals(null, nav.page)
        assertEquals(Tab.Console, nav.tab)
        compose.runOnIdle { nav.back() }
        assertEquals(Tab.Print, nav.tab)
        nothingSent()
    }

    @Test fun `the emergency stop asks first, on tabs and on pages`() {
        start(Tab.Files)
        tap("Emergency stop")
        see("Emergency stop?")
        shoot("confirm_stop")
        tap("Back")
        gone("Emergency stop?")
        assertEquals("ready", printer.klippy)
        compose.runOnIdle { nav.open(Page.History) }
        tap("Emergency stop")
        tap("Stop now")
        until("Klipper has stopped") { printer.klippy == "shutdown" }
    }

    @Test fun `lost connections and a stopped Klipper replace the content`() {
        start(Tab.Move)
        mock.down()
        see("Offline")
        shoot("offline_move")
        mock.up()
        until("it is back") { graph.session.state.value.live }
        printer.shutdown("MCU 'mcu' shutdown: Timer too close")
        see("Klipper has stopped")
        shoot("shutdown_move")
    }
}
