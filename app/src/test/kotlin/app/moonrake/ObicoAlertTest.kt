package app.moonrake

import android.app.Notification
import android.graphics.Bitmap
import app.moonrake.alerts.Notifier
import app.moonrake.core.obico.ObicoAlert
import app.moonrake.core.obico.ObicoStatus
import app.moonrake.data.Settings
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ObicoAlertTest : AppTest() {
    private val alert = ObicoStatus(true, null, ObicoAlert("1:5", "bracket.gcode", open = true, test = true))
    private fun hear(s: ObicoStatus) = runBlocking { graph.alerts.heard(s) { null } }
    private fun settings(change: (Settings) -> Settings) = graph.settings.update(change)

    @Test fun `tells about a possible failure once, with its buttons`() {
        settings { it.copy(alerts = true, obico = "127.0.0.1:1") }
        hear(alert)
        assertEquals("Possible print failure", title(Notifier.ID_OBICO))
        assertEquals(listOf("Pause", "Cancel", "Ignore"), notice(Notifier.ID_OBICO)!!.actions.map { it.title.toString() })
        manager.cancel(Notifier.ID_OBICO)
        hear(alert)
        assertNull("not twice", notice(Notifier.ID_OBICO))
    }

    @Test fun `takes the notice back once the alert is answered`() {
        settings { it.copy(alerts = true, obico = "127.0.0.1:1") }
        hear(alert)
        hear(ObicoStatus(true, null, alert.alert!!.copy(open = false)))
        assertNull(notice(Notifier.ID_OBICO))
    }

    @Test fun `stays quiet when switched off`() {
        settings { it.copy(alerts = true, obico = "127.0.0.1:1", obicoAlerts = false) }
        hear(alert)
        assertNull(notice(Notifier.ID_OBICO))
    }

    private fun press(file: String, test: Boolean = false) = runBlocking { graph.alerts.answer("1:5", file, test, pause = true) }

    @Test fun `Pause pauses the print Obico saw`() {
        printer.printing("bracket_v4.gcode", 0.45)
        press("bracket_v4.gcode")
        until("the printer is paused") { printer.state == "paused" }
    }

    @Test fun `Pause leaves another print and a test alert alone`() {
        printer.printing("bracket_v4.gcode", 0.45)
        press("other.gcode")
        assertEquals("Nothing was paused: that print is no longer running.", text(Notifier.ID_OBICO_NOTE))
        press("bracket_v4.gcode", test = true)
        assertEquals("Test alert: nothing was paused.", text(Notifier.ID_OBICO_NOTE))
        assertEquals("printing", printer.state)
    }

    @Test fun `Pause matches a file in a folder`() {
        printer.printing("bracket_v4.gcode", 0.45)
        press("sub/bracket_v4.gcode")
        until("the printer is paused") { printer.state == "paused" }
    }

    @Test fun `the opened notice shows the picture without a second small copy`() {
        settings { it.copy(alerts = true, obico = "127.0.0.1:1") }
        val png = java.io.ByteArrayOutputStream().also {
            Bitmap.createBitmap(8, 8, Bitmap.Config.ARGB_8888).compress(Bitmap.CompressFormat.PNG, 100, it)
        }.toByteArray()
        runBlocking { graph.alerts.heard(alert) { png } }
        val extras = notice(Notifier.ID_OBICO)!!.extras
        assertTrue(extras.containsKey(Notification.EXTRA_LARGE_ICON_BIG))
        assertNull(extras.get(Notification.EXTRA_LARGE_ICON_BIG))
    }
}
