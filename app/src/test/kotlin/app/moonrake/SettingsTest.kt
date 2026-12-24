package app.moonrake

import android.content.Intent
import android.provider.Settings.ACTION_APPLICATION_DETAILS_SETTINGS
import app.moonrake.core.net.Endpoint
import app.moonrake.mock.MockMoonraker
import app.moonrake.mock.MockPrinter
import app.moonrake.ui.Page
import app.moonrake.ui.parts.Access
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf

class SettingsTest : UiTest() {
    private val s get() = graph.settings.now

    @Test fun `alerts and what they are about`() {
        start(page = Page.Settings)
        see("127.0.0.1:${mock.port}")
        shoot("settings")
        tap("Notify me about prints")
        assertTrue(s.alerts)
        tap("Finished"); assertFalse(s.alertFinished)
        tap("Paused or out of filament"); assertFalse(s.alertAttention)
        tap("Failed, cancelled or Klipper stopped"); assertFalse(s.alertFailed)
        assertFalse("off by default", s.backgroundCheck)
        tap("Look for prints started elsewhere"); assertTrue(s.backgroundCheck)
        shoot("settings_alerts")
        tap("Notify me about prints")
        assertFalse(s.alerts)
        nothingSent()
    }

    @Test fun `blocked notifications lead to Android's settings`() {
        deny(Access.Notifications)
        start(page = Page.Settings)
        tap("Notify me about prints")
        assertEquals(Access.Notifications.permission, asked)
        answer(yes = false) // At once, the way Android does it after the second no.
        see("Notifications are blocked")
        assertFalse(graph.alerts.active)
        val opened: Intent = shadowOf(RuntimeEnvironment.getApplication()).nextStartedActivity
        assertEquals(ACTION_APPLICATION_DETAILS_SETTINGS, opened.action)
        assertEquals("package:app.moonrake.debug", opened.dataString)
        shoot("settings_blocked")
    }

    @Test fun `another address`() {
        MockPrinter().use { p ->
            MockMoonraker(p).start().use { other ->
                start(page = Page.Settings)
                tap("Address")
                type("printer .local")
                tap("Save")
                see("This is not an address.")
                shoot("settings_address")
                type("127.0.0.1:${other.port}")
                tap("Save")
                gone("This is not an address.")
                assertEquals(Endpoint("127.0.0.1", other.port), s.endpoint)
                until("the other printer is live") { other.sockets == 1 && graph.session.state.value.live }
                until("the old connection is closed") { mock.sockets == 0 }
            }
        }
    }

    @Test fun `the font's license can be read`() {
        start(page = Page.Settings)
        tap("Figtree typeface")
        see("SIL OPEN FONT LICENSE")
    }

    @Test fun `large text still fits`() {
        start(page = Page.Settings, fontScale = 1.6f)
        shoot("settings_large_text")
    }
}
