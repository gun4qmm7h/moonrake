package app.moonrake

import app.moonrake.core.net.Endpoint
import app.moonrake.data.Settings
import app.moonrake.mock.MockMoonraker
import app.moonrake.ui.Page
import app.moonrake.ui.parts.Access
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SetupTest : UiTest() {
    @Test fun `first start asks for the address, then offers alerts once`() {
        start(live = false, first = true)
        see("Where is your printer?"); see(Settings.SUGGESTED_ADDRESS)
        shoot("setup")
        type("not an address")
        tap("Connect")
        see("This is not an address.")
        shoot("setup_bad_address")
        assertNull(graph.settings.now.endpoint)
        assertEquals("nothing was contacted", 0, mock.calls.size)

        type("127.0.0.1:${mock.port}")
        tap("Connect")
        see("Turn on alerts")
        assertEquals(Endpoint("127.0.0.1", mock.port), graph.settings.now.endpoint)
        shoot("alerts_offer")
        tap("Not now")
        gone("Turn on alerts")
        assertFalse(graph.settings.now.alerts)
        assertTrue(graph.settings.now.alertsOffered)
        see("Ready")
        nothingSent()
    }

    @Test fun `the network question comes with the first connection, and a no does not end it`() {
        deny(Access.LocalNetwork); deny(Access.Notifications)
        start(live = false, first = true)
        assertNull("not before it is needed", asked)
        type("127.0.0.1:${mock.port}")
        tap("Connect")
        assertEquals(Access.LocalNetwork.permission, asked)
        assertNull(graph.settings.now.endpoint)
        answer(yes = false)
        see("Turn on alerts") // Here the mock can be reached anyway.
        tap("Turn on alerts")
        assertEquals(Access.Notifications.permission, asked)
        answer(yes = true)
        gone("Turn on alerts")
        assertTrue(graph.settings.now.alerts)
        assertTrue(graph.alerts.active)
    }

    @Test fun `without access to the network it says what is in the way`() {
        deny(Access.LocalNetwork)
        mock.down()
        start(live = false)
        see("Access is off"); see("Android keeps Moonrake from reaching devices on your network.")
        shoot("print_no_access")
        tap("Allow access")
        assertEquals(Access.LocalNetwork.permission, asked)
        answer(yes = true)
        mock.up()
        until("it connects") { graph.session.state.value.live }
    }

    @Test fun `a printer that wants an API key`() {
        mock.close()
        mock = MockMoonraker(printer, apiKey = "0123456789abcdef0123456789abcdef").start()
        start(live = false)
        see("API key needed")
        shoot("print_api_key")
        tap("Settings")
        assertEquals(Page.Settings, nav.page)
        tap("API key")
        type("0123456789abcdef0123456789abcdef")
        shoot("settings_key")
        tap("Save")
        until("it connects") { graph.session.state.value.live }
        see("Stored on this phone")
        tap("API key"); tap("Remove the stored key")
        see("None. Most home networks do not need one.")
        assertFalse(graph.vault.present)
    }
}
