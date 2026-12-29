package app.moonrake

import app.moonrake.alerts.Notifier
import app.moonrake.core.obico.ObicoAlert
import app.moonrake.core.obico.ObicoStatus
import app.moonrake.data.Settings
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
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
}
