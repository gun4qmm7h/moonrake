package app.moonrake.alerts

import android.app.AlarmManager
import android.app.Notification
import android.app.PendingIntent
import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ServiceInfo
import android.net.ConnectivityManager
import android.net.Network
import android.os.IBinder
import android.os.PowerManager
import android.os.SystemClock
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import androidx.core.content.getSystemService
import app.moonrake.core.alerts.Look
import app.moonrake.core.session.QuietWatch
import app.moonrake.core.session.Target
import app.moonrake.core.sparing
import app.moonrake.graph
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.io.IOException

/** How often the monitor looks, and how long it keeps trying. Tests use shorter times. */
data class Pace(
    /** While all is well. Changes at the printer are noticed at once anyway, this only refreshes the progress. */
    val refreshMs: Long = 60_000,
    /** After the first failed look, then twice as long each time, up to [refreshMs]. */
    val retryMs: Long = 5_000,
    /** Alarm for deep sleep, in which all other waiting stands still. */
    val heartbeatMs: Long = 10 * 60_000,
    /** Without any contact for this long, a job takes over that costs less battery. */
    val giveUpMs: Long = 30 * 60_000,
)

/**
 * Watches one print and then goes away. It is started while the app is on screen and a print is active, holds a silent
 * line to the printer, and stops itself as soon as the outcome is known. No print, no service.
 *
 * Its type is "connectedDevice", which exists for keeping in touch with an external device over a network and, unlike
 * "dataSync" with its six hours, has no time limit. Prints can run for days.
 *
 * Sleep: a foreground service keeps its network access in Doze, so a change at the printer wakes the phone for the
 * moment it takes to read it. In between nothing here keeps the phone awake. An inexact alarm every ten minutes catches a
 * line that broke without notice.
 */
class PrintMonitor : Service() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var work: Job? = null
    private var again = false
    private var lastStart = 0

    /** What the silent notification says at the moment. */
    @Volatile private var shown: Notification? = null

    private val obicoDoubts = Channel<Unit>(Channel.CONFLATED)
    /** Reasons to look at the printer now. */
    private val rings = Channel<Unit>(Channel.CONFLATED)

    /** Reasons to doubt that the line is still up. */
    private val doubts = Channel<Unit>(Channel.CONFLATED)
    private val pace by lazy { graph.pace }
    private lateinit var wake: PowerManager.WakeLock
    private lateinit var heartbeat: PendingIntent
    private val alarms by lazy { getSystemService<AlarmManager>()!! }
    private val screenOn = object : BroadcastReceiver() { override fun onReceive(context: Context, intent: Intent) = checkUp() }
    private val network = object : ConnectivityManager.NetworkCallback() { override fun onAvailable(network: Network) = checkUp() }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        running = this
        wake = getSystemService<PowerManager>()!!.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "moonrake:look").apply { setReferenceCounted(false) }
        heartbeat = PendingIntent.getBroadcast(this, 0, Intent(this, Heartbeat::class.java), PendingIntent.FLAG_IMMUTABLE)
        ContextCompat.registerReceiver(this, screenOn, IntentFilter(Intent.ACTION_SCREEN_ON), ContextCompat.RECEIVER_NOT_EXPORTED)
        try { getSystemService<ConnectivityManager>()?.registerDefaultNetworkCallback(network) } catch (_: RuntimeException) { }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        lastStart = startId
        val center = graph.alerts
        try {
            val n = shown ?: center.notifier.progress(null, center.waiting.job?.file, false)
            ServiceCompat.startForeground(this, Notifier.ID_PROGRESS, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE)
        } catch (_: Exception) {
            // Android refuses this in some situations, for example when it brings a killed service back in the background.
            CheckJob.follow(this)
            stopSelf()
            return START_NOT_STICKY
        }
        if (work?.isActive == true) {
            again = true
            ring()
        } else {
            work = scope.launch {
                do {
                    again = false
                    // If this goes wrong, a job still finds out how the print ends.
                    graph.faults.sparing("watch the print", { CheckJob.follow(this@PrintMonitor) }) { withContext(Dispatchers.Default) { watch() } }
                } while (again)
                ServiceCompat.stopForeground(this@PrintMonitor, ServiceCompat.STOP_FOREGROUND_REMOVE)
                stopSelf(lastStart)
            }
        }
        return START_STICKY
    }

    override fun onDestroy() {
        running = null
        scope.cancel()
        alarms.cancel(heartbeat)
        unregisterReceiver(screenOn)
        try { getSystemService<ConnectivityManager>()?.unregisterNetworkCallback(network) } catch (_: RuntimeException) { }
        synchronized(wake) { if (wake.isHeld) wake.release() }
        super.onDestroy()
    }

    private fun show(n: Notification) {
        shown = n
        graph.alerts.notifier.showProgress(n)
    }

    /** Something changed at the printer. Keeps the phone awake just long enough to read it. */
    private fun ring() = synchronized(wake) {
        wake.acquire(AWAKE_MS)
        rings.trySend(Unit)
        Unit
    }

    /** Time has passed or the network has changed, so the line may be dead without having said so. */
    fun checkUp() {
        doubts.trySend(Unit)
        obicoDoubts.trySend(Unit)
        ring()
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    private fun rest() = synchronized(wake) { if (rings.isEmpty && wake.isHeld) wake.release() }

    private suspend fun watch() = coroutineScope {
        val center = graph.alerts
        val target = graph.target ?: return@coroutineScope
        val follower = center.follower() ?: return@coroutineScope
        val line = Line(target)
        val keeper = launch { line.keep() }
        val ears = launch { listenToObico() }
        shown = null
        var last: Look? = null
        var contact = SystemClock.elapsedRealtime()
        var misses = 0
        while (center.active) {
            wake.acquire(AWAKE_MS)
            val look = center.look(follower)
            center.lookAtObico()
            val job = center.waiting.job
            if (look != null) {
                contact = SystemClock.elapsedRealtime()
                misses = 0
                last = look
                if (look.watching == null) break
                show(center.notifier.progress(look, null, false))
            } else {
                misses++
                if (job == null && misses >= 4) break // Never saw the print, so there is nothing to follow.
                if (job != null && SystemClock.elapsedRealtime() - contact > pace.giveUpMs) {
                    center.notifier.gaveUp(job.file)
                    CheckJob.follow(this@PrintMonitor)
                    break
                }
                if (misses > 1) show(center.notifier.progress(last, job?.file, true))
            }
            // The alarm covers deep sleep, in which the wait below stands still.
            alarms.setAndAllowWhileIdle(AlarmManager.ELAPSED_REALTIME_WAKEUP, SystemClock.elapsedRealtime() + pace.heartbeatMs, heartbeat)
            if (look != null && doubts.tryReceive().isSuccess) line.mend()
            rest()
            withTimeoutOrNull(if (misses == 0) pace.refreshMs else (pace.retryMs shl (misses - 1).coerceAtMost(4)).coerceAtMost(pace.refreshMs)) { rings.receive() }
        }
        keeper.cancel()
        ears.cancel()
    }

    /** A second silent line, to Obico. A new warning rings like a change at the printer, so the phone need not poll. */
    private suspend fun listenToObico() {
        var heard: String? = null
        while (true) {
            val obico = graph.alerts.obico()?.takeIf { graph.alerts.obicoActive }
            val answer = try { obico?.await(heard) } catch (_: IOException) { null }
            val alert = answer?.alert
            if (alert != null && alert.open && alert.id != heard) {
                heard = alert.id
                ring()
            } else if (answer == null) {
                // A delay here stands still while the phone sleeps, so it is only for a relay in trouble. shortcut: the relay
                // itself holds each answer back, so there is no guard against one that answers at once.
                withTimeoutOrNull(pace.refreshMs) { obicoDoubts.receive() }
            }
        }
    }

    /** The silent line. Losing it is itself a reason to look: Klipper may have stopped. */
    private inner class Line(private val target: Target) {
        /** Tells whether the line is alive, or null while there is none. */
        private val up = MutableStateFlow<(suspend () -> Boolean)?>(null)
        private val hurry = Channel<Unit>(Channel.CONFLATED)
        @Volatile private var run: Job? = null

        suspend fun keep() = coroutineScope {
            var tries = 0
            while (true) {
                val began = SystemClock.elapsedRealtime()
                val r = launch { graph.faults.sparing("listen to the printer", { }) { QuietWatch(graph.connector, target).run(::ring) { up.value = it }; Unit } }
                run = r
                r.join()
                up.value = null
                ring()
                tries = if (SystemClock.elapsedRealtime() - began > pace.refreshMs) 0 else tries + 1
                withTimeoutOrNull((pace.retryMs shl tries.coerceAtMost(5)).coerceAtMost(2 * pace.refreshMs)) { hurry.receive() }
            }
        }

        /** Checks the line and gives it a moment to come back if it was dead. */
        suspend fun mend() {
            up.value?.let { alive ->
                if (alive()) return
                up.value = null
                run?.cancel()
            }
            hurry.trySend(Unit)
            withTimeoutOrNull(8_000) { up.first { it != null } }
        }
    }

    companion object {
        /** A look never takes longer. The lock is given back as soon as it is done. */
        private const val AWAKE_MS = 30_000L

        @Volatile var running: PrintMonitor? = null
            private set

        /** Only while the app is on screen: Android does not allow it from the background. */
        fun start(context: Context) {
            try {
                ContextCompat.startForegroundService(context, Intent(context, PrintMonitor::class.java))
            } catch (_: Exception) {
                CheckJob.follow(context)
            }
        }

        fun stop(context: Context) { context.stopService(Intent(context, PrintMonitor::class.java)) }
    }
}

/** The ten-minute alarm. If the monitor is gone, killed by the system, a job takes over. */
class Heartbeat : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        PrintMonitor.running?.checkUp() ?: CheckJob.follow(context)
    }
}
