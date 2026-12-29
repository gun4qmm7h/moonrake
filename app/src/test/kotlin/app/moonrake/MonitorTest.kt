package app.moonrake

import android.app.AlarmManager
import android.app.ForegroundServiceStartNotAllowedException
import android.app.Notification
import android.app.NotificationManager
import android.app.job.JobInfo
import android.app.job.JobScheduler
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.net.ConnectivityManager
import app.moonrake.alerts.CheckJob
import app.moonrake.alerts.Heartbeat
import app.moonrake.alerts.Notifier
import app.moonrake.alerts.Pace
import app.moonrake.alerts.PrintMonitor
import app.moonrake.core.alerts.AlertMemory
import app.moonrake.core.alerts.Follower
import app.moonrake.core.alerts.MemoryStore
import app.moonrake.core.alerts.OwnAct
import app.moonrake.core.net.Endpoint
import app.moonrake.core.session.MoonHttp
import app.moonrake.data.Sealer
import app.moonrake.data.Settings
import com.sun.net.httpserver.HttpServer
import java.net.InetSocketAddress
import java.util.concurrent.Executors
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.robolectric.Robolectric
import org.robolectric.Shadows.shadowOf
import org.robolectric.android.controller.ServiceController
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowPowerManager
import org.robolectric.shadows.ShadowSystemClock
import java.time.Duration

/** With the real timing, in which nothing but the printer and the phone make the monitor look. */
class CalmApp : TestApp() { override val pace = Pace() }

/** A phone on which the code for the stored key can fail with an error. */
class BrokenVaultApp : TestApp() {
    @Volatile var broken = false
    override val sealer = object : Sealer by TestSealer { override fun open(sealed: ByteArray) = if (broken) throw NoClassDefFoundError("test") else TestSealer.open(sealed) }
}

class MonitorTest : AppTest() {
    private var control: ServiceController<PrintMonitor>? = null
    private val scheduler get() = app.getSystemService(Context.JOB_SCHEDULER_SERVICE) as JobScheduler

    private fun monitor(): PrintMonitor {
        val c = Robolectric.buildService(PrintMonitor::class.java).create()
        control = c
        c.startCommand(0, 1)
        return c.get()
    }

    private fun end() { control?.destroy(); control = null }
    @After fun stop() = end()

    private fun watching() = until("the monitor follows the print") { graph.alerts.waiting.job != null && mock.bridges == 1 }

    @Config(application = CalmApp::class)
    @Test fun `goes straight back to Obico after an answer without news`() {
        var asked = 0
        val relay = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        relay.createContext("/") { x ->
            // The first wait ends without news, the second brings the alert.
            val n = if (x.requestURI.path == "/wait") ++asked else 0
            if (n == 1) Thread.sleep(1_200)
            if (n > 2) Thread.sleep(30_000)
            val alert = if (n >= 2 || x.requestURI.path == "/status" && asked >= 2)
                """{"id":"1:5","file":"a.gcode","open":true,"test":true}""" else "null"
            val body = """{"watching":true,"reason":null,"alert":$alert}""".toByteArray()
            x.sendResponseHeaders(if (x.requestURI.path == "/picture") 404 else 200, body.size.toLong())
            x.responseBody.use { it.write(body) }
        }
        relay.executor = Executors.newCachedThreadPool()
        relay.start()
        try {
            graph.settings.update { it.copy(obico = "127.0.0.1:${relay.address.port}") }
            printer.printing("bracket_v4.gcode", 0.45)
            monitor()
            until("the alert shows, long before the next look") { notice(Notifier.ID_OBICO) != null }
        } finally {
            relay.stop(0)
        }
    }

    @Test fun `follows a print to its end, tells once and goes away`() {
        printer.printing("bracket_v4.gcode", 0.45)
        val m = monitor()
        assertEquals(ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE, m.foregroundServiceType)
        watching()
        until("the progress shows") { text(Notifier.ID_PROGRESS)?.startsWith("45%, done around ") == true }
        assertEquals("bracket_v4", title(Notifier.ID_PROGRESS))
        assertEquals("nothing else yet", 1, notices().size)
        val n = notice(Notifier.ID_PROGRESS)!!
        assertEquals("shown in full on the lock screen", Notification.VISIBILITY_PUBLIC, n.visibility)
        assertTrue("stays while the service runs", n.flags and Notification.FLAG_ONGOING_EVENT != 0)
        assertEquals("the progress makes no sound", NotificationManager.IMPORTANCE_LOW, manager.getNotificationChannel(n.channelId).importance)
        until("the phone may sleep in between") { !ShadowPowerManager.getLatestWakeLock().isHeld }

        printer.finishNow()
        until("it stops itself") { m.gone }
        assertEquals("Print finished", title(Notifier.ID_OUTCOME))
        assertTrue(text(Notifier.ID_OUTCOME)!!.startsWith("bracket_v4 is done after "))
        assertEquals(NotificationManager.IMPORTANCE_DEFAULT, manager.getNotificationChannel(notice(Notifier.ID_OUTCOME)!!.channelId).importance)
        assertNull("the progress is gone", notice(Notifier.ID_PROGRESS))
        until("the line is closed") { mock.bridges == 0 }
        end()
        assertNull(PrintMonitor.running)
        assertTrue("no alarm is left", shadowOf(app.getSystemService(Context.ALARM_SERVICE) as AlarmManager).scheduledAlarms.isEmpty())

        // Whoever looks next has nothing to add.
        manager.cancelAll()
        val again = monitor()
        until("the second one stops as well") { again.gone }
        runBlocking { CheckJob.check(app, CheckJob.PERIODIC) }
        assertEquals(emptyList<String>(), notices())
    }

    @Test fun `without a print it stops at once and says nothing`() {
        val m = monitor()
        until("it stops itself") { m.gone }
        assertEquals(emptyList<String>(), notices())
    }

    @Test fun `without an answer it gives up soon if it never saw a print`() {
        mock.down()
        val m = monitor()
        until("it stops itself") { m.gone }
        assertEquals(emptyList<String>(), notices())
    }

    @Test fun `a lost connection is no outcome, and the real one is caught later`() {
        printer.printing("bracket_v4.gcode", 0.9)
        val m = monitor()
        watching()
        mock.down()
        until("it says so quietly") { text(Notifier.ID_PROGRESS) == "Printer out of reach, still trying" }
        control!!.startCommand(0, 2)
        assertEquals("opening the app does not hide that", "Printer out of reach, still trying", text(Notifier.ID_PROGRESS))
        rest(600)
        assertNull("no alert", notice(Notifier.ID_OUTCOME))
        assertFalse(m.gone)
        printer.finishNow()
        mock.up()
        until("the outcome is known") { title(Notifier.ID_OUTCOME) == "Print finished" }
        until("it stops itself") { m.gone }
    }

    @Test fun `gives up after half an hour, and a job finds out how it ended`() {
        printer.printing("bracket_v4.gcode", 0.9)
        val m = monitor()
        watching()
        mock.down()
        until("it notices") { text(Notifier.ID_PROGRESS) == "Printer out of reach, still trying" }
        ShadowSystemClock.advanceBy(Duration.ofMinutes(31))
        until("it stops itself") { m.gone }
        assertEquals("Lost sight of bracket_v4", title(Notifier.ID_STARTED))
        assertNull("no alert", notice(Notifier.ID_OUTCOME))
        end()
        val job = scheduler.getPendingJob(CheckJob.FOLLOW)
        assertNotNull("a job takes over", job)
        assertEquals("only at home", JobInfo.NETWORK_TYPE_UNMETERED, job!!.networkType)

        assertTrue("still out of reach: try again", runBlocking { CheckJob.check(app, CheckJob.FOLLOW) })
        printer.failNow("Heater extruder not heating at expected rate")
        mock.up()
        assertFalse("done", runBlocking { CheckJob.check(app, CheckJob.FOLLOW) })
        assertEquals("Print failed", title(Notifier.ID_OUTCOME))
        assertTrue(text(Notifier.ID_OUTCOME)!!.contains("Heater extruder not heating"))
        assertNull("replaces the note about losing sight", notice(Notifier.ID_STARTED))
    }

    @Test fun `a pause is reported and taken back`() {
        printer.printing("bracket_v4.gcode", 0.5)
        monitor()
        watching()
        printer.pauseNow()
        until("the pause is reported") { title(Notifier.ID_ATTENTION) == "Print paused" }
        assertEquals("bracket_v4 is waiting for you.", text(Notifier.ID_ATTENTION))
        assertEquals("loud", NotificationManager.IMPORTANCE_HIGH, manager.getNotificationChannel(notice(Notifier.ID_ATTENTION)!!.channelId).importance)
        until("the progress says so too") { text(Notifier.ID_PROGRESS) == "Paused at 50%" }
        printer.state = "printing"
        until("the note goes away once the print goes on") { notice(Notifier.ID_ATTENTION) == null }
    }

    @Config(application = CalmApp::class)
    @Test fun `opening the app again refreshes the progress at once`() {
        printer.printing("bracket_v4.gcode", 0.5)
        monitor()
        watching()
        until("the progress shows") { text(Notifier.ID_PROGRESS)?.startsWith("50%") == true }
        until("it rests") { !ShadowPowerManager.getLatestWakeLock().isHeld }
        printer.progress = 0.6
        rest(400)
        assertTrue("nothing has happened that is worth waking up for", text(Notifier.ID_PROGRESS)!!.startsWith("50%"))
        control!!.startCommand(0, 2)
        assertTrue("what is known stays until then", text(Notifier.ID_PROGRESS)!!.startsWith("50%"))
        until("it has looked again") { text(Notifier.ID_PROGRESS)!!.startsWith("60%") }
    }

    @Test fun `running out of filament is reported`() {
        printer.printing("bracket_v4.gcode", 0.5)
        monitor()
        watching()
        printer.filamentDetected = false
        until("it is reported") { title(Notifier.ID_ATTENTION) == "Filament ran out" }
    }

    @Test fun `cancelled elsewhere is reported, cancelled in this app is not`() {
        printer.printing("bracket_v4.gcode", 0.5)
        val m = monitor()
        watching()
        printer.script("CANCEL_PRINT") { }
        until("it is reported") { title(Notifier.ID_OUTCOME) == "Print cancelled" }
        until("it stops itself") { m.gone }
        end(); manager.cancelAll()

        printer.printing("bracket_v4.gcode", 0.5)
        val second = monitor()
        watching()
        graph.alerts.noteOwn(OwnAct.Cancel)
        printer.script("CANCEL_PRINT") { }
        until("it stops itself") { second.gone }
        assertEquals(emptyList<String>(), notices())
    }

    @Test fun `Klipper shutting down is reported`() {
        printer.printing("bracket_v4.gcode", 0.5)
        val m = monitor()
        watching()
        printer.shutdown("MCU 'mcu' shutdown: Timer too close")
        until("it is reported") { title(Notifier.ID_OUTCOME) == "Print stopped" }
        assertTrue(text(Notifier.ID_OUTCOME)!!.contains("Timer too close"))
        until("it stops itself") { m.gone }
    }

    @Test fun `kinds the user does not want stay silent`() {
        graph.settings.update { it.copy(alertAttention = false, alertFinished = false) }
        printer.printing("bracket_v4.gcode", 0.5)
        val m = monitor()
        watching()
        printer.pauseNow()
        until("the pause is noticed") { text(Notifier.ID_PROGRESS) == "Paused at 50%" }
        assertNull(notice(Notifier.ID_ATTENTION))
        printer.finishNow()
        until("it stops itself") { m.gone }
        assertEquals(emptyList<String>(), notices())
    }

    @Test fun `switching alerts off ends it`() {
        printer.printing("bracket_v4.gcode", 0.5)
        val m = monitor()
        watching()
        graph.settings.update { it.copy(alerts = false) }
        until("it stops itself") { m.gone }
        printer.finishNow()
        rest(300)
        assertEquals(emptyList<String>(), notices())
    }

    @Config(application = CalmApp::class)
    @Test fun `the alarm finds out what a dead line has missed`() {
        printer.printing("bracket_v4.gcode", 0.5)
        val m = monitor()
        watching()
        until("it rests") { !ShadowPowerManager.getLatestWakeLock().isHeld }
        mock.freeze()
        printer.finishNow()
        rest(400)
        assertFalse("nobody has told it", m.gone)
        Heartbeat().onReceive(app, Intent())
        until("the outcome is known") { title(Notifier.ID_OUTCOME) == "Print finished" }
        until("it stops itself") { m.gone }
        end()
        Heartbeat().onReceive(app, Intent())
        assertNull("nothing left to follow", scheduler.getPendingJob(CheckJob.FOLLOW))
    }

    @Config(application = CalmApp::class)
    @Test fun `a dead line is replaced after a change of network`() {
        printer.printing("bracket_v4.gcode", 0.5)
        monitor()
        watching()
        until("it rests") { !ShadowPowerManager.getLatestWakeLock().isHeld }
        mock.freeze()
        val network = app.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
        shadowOf(network).networkCallbacks.single().onAvailable(network.activeNetwork!!)
        until("there is a new line", 15) { mock.bridges == 1 }
        printer.pauseNow()
        until("which works") { title(Notifier.ID_ATTENTION) == "Print paused" }
    }

    @Test fun `Android refusing the service leads to a job instead`() {
        printer.printing("bracket_v4.gcode", 0.5)
        val first = monitor()
        watching()
        assertFalse(first.gone)
        end() // Killed by the system. Its sticky restart happens in the background, where Android may refuse it.
        val c = Robolectric.buildService(PrintMonitor::class.java).create()
        control = c
        shadowOf(c.get()).setThrowInStartForeground(ForegroundServiceStartNotAllowedException("not from the background"))
        c.startCommand(0, 2)
        assertTrue(c.get().gone)
        assertNotNull(scheduler.getPendingJob(CheckJob.FOLLOW))
    }

    @Test fun `an error inside the app is no outcome either`() {
        printer.printing("bracket_v4.gcode", 0.5)
        val broken = object : MemoryStore {
            override suspend fun load(): AlertMemory = throw NoClassDefFoundError("test")
            override suspend fun save(memory: AlertMemory) = Unit
        }
        assertNull(runBlocking { graph.alerts.look(Follower(MoonHttp(graph.target!!, graph.client), broken, { emptyMap() })) })
        assertEquals("nothing is announced that is not known", emptyList<String>(), notices())
        assertEquals("Moonrake failed to look at the print. That is a mistake in the app (NoClassDefFoundError).", runBlocking { graph.faults.messages.first() })
    }

    @Config(application = BrokenVaultApp::class)
    @Test fun `if the watch itself breaks, a job finds out how the print ends`() {
        graph.vault.write("0123456789abcdef")
        printer.printing("bracket_v4.gcode", 0.5)
        monitor()
        watching()
        end()
        (app as BrokenVaultApp).broken = true
        val again = monitor()
        until("it has gone") { again.gone }
        assertNotNull(scheduler.getPendingJob(CheckJob.FOLLOW))
    }

    @Test fun `the background check finds prints started elsewhere, and their end`() {
        graph.settings.update { it.copy(backgroundCheck = true) }
        fun check() = runBlocking { CheckJob.check(app, CheckJob.PERIODIC) }
        assertFalse(check())
        assertEquals("idle: nothing to say", emptyList<String>(), notices())
        printer.printing("bracket_v4.gcode", 0.2)
        check()
        assertEquals("Printing bracket_v4", title(Notifier.ID_STARTED))
        manager.cancelAll()
        check()
        assertEquals("said once", emptyList<String>(), notices())
        printer.finishNow()
        check()
        assertEquals("Print finished", title(Notifier.ID_OUTCOME))
        mock.down()
        assertFalse("out of reach is no news, the next one comes anyway", check())
    }

    @Test fun `the background check is planned only when wanted`() {
        fun plan(alerts: Boolean, check: Boolean, host: String = "192.168.1.20") = CheckJob.plan(app, Settings(Endpoint(host), alerts = alerts, backgroundCheck = check))
        plan(alerts = true, check = false); assertNull(scheduler.getPendingJob(CheckJob.PERIODIC))
        plan(alerts = false, check = true); assertNull(scheduler.getPendingJob(CheckJob.PERIODIC))
        plan(alerts = true, check = true)
        val job = scheduler.getPendingJob(CheckJob.PERIODIC)!!
        assertEquals(15 * 60_000L, job.intervalMillis)
        assertTrue("survives a restart of the phone", job.isPersisted)
        assertEquals("a home address only from a network without a data plan", JobInfo.NETWORK_TYPE_UNMETERED, job.networkType)
        plan(alerts = true, check = true, host = "100.101.102.103")
        assertEquals("Tailscale works from everywhere", JobInfo.NETWORK_TYPE_ANY, scheduler.getPendingJob(CheckJob.PERIODIC)!!.networkType)
        plan(alerts = true, check = false); assertNull(scheduler.getPendingJob(CheckJob.PERIODIC))
    }
}
