package app.moonrake

import android.content.Context
import android.net.ConnectivityManager
import androidx.lifecycle.Lifecycle
import androidx.test.core.app.ActivityScenario
import app.moonrake.alerts.PrintMonitor
import app.moonrake.core.alerts.AlertMemory
import app.moonrake.core.alerts.WatchedJob
import app.moonrake.core.session.Link
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.robolectric.Shadows.shadowOf

/** The one activity: when the app is connected, and when it starts to watch a print. */
class ActivityTest : AppTest() {
    private fun live() = until("the connection is live") { graph.session.state.value.live }
    private fun startedService() = shadowOf(app).nextStartedService?.component?.className

    @Test fun `connected only while on screen`() {
        ActivityScenario.launch(MainActivity::class.java).use { a ->
            live()
            assertEquals(1, mock.sockets)
            val callbacks = shadowOf(app.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager).networkCallbacks
            assertEquals("hears about new networks", 1, callbacks.size)
            a.moveToState(Lifecycle.State.CREATED)
            until("it hangs up") { mock.sockets == 0 && graph.session.state.value.link == Link.Off }
            assertTrue(callbacks.isEmpty())
            a.moveToState(Lifecycle.State.RESUMED)
            live()
        }
    }

    @Test fun `no print, no service`() {
        ActivityScenario.launch(MainActivity::class.java).use {
            live()
            rest(300)
            assertNull(startedService())
        }
    }

    @Test fun `a print starts the monitor, once`() {
        printer.printing("bracket_v4.gcode", 0.3)
        ActivityScenario.launch(MainActivity::class.java).use {
            live()
            var started: String? = null
            until("the monitor is started") { startedService()?.let { s -> started = s; true } == true }
            assertEquals(PrintMonitor::class.java.name, started)
            rest(500)
            assertNull(startedService())
        }
    }

    @Test fun `no monitor without alerts`() {
        graph.settings.update { it.copy(alerts = false) }
        printer.printing("bracket_v4.gcode", 0.3)
        ActivityScenario.launch(MainActivity::class.java).use {
            live()
            rest(300)
            assertNull(startedService())
            graph.settings.update { s -> s.copy(alerts = true) }
            until("the monitor starts with the setting") { startedService() == PrintMonitor::class.java.name }
        }
    }

    @Test fun `an outcome that is on screen is not announced later`() {
        app.getSharedPreferences("alerts", Context.MODE_PRIVATE).edit().putString("memory", AlertMemory(WatchedJob("bracket_v4.gcode", 1.0)).encode()).commit()
        ActivityScenario.launch(MainActivity::class.java).use {
            live()
            until("it is forgotten") { graph.alerts.waiting.job == null }
            assertEquals(emptyList<String>(), notices())
        }
    }
}
