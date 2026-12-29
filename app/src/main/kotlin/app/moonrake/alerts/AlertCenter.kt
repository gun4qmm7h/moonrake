package app.moonrake.alerts

import android.content.Context
import androidx.core.content.edit
import app.moonrake.Graph
import app.moonrake.core.alerts.AlertMemory
import app.moonrake.core.alerts.Follower
import app.moonrake.core.alerts.Look
import app.moonrake.core.alerts.MemoryStore
import app.moonrake.core.alerts.OwnAct
import app.moonrake.core.model.PrintState
import app.moonrake.core.net.Endpoint
import app.moonrake.core.obico.Obico
import app.moonrake.core.obico.ObicoStatus
import app.moonrake.core.session.MoonHttp
import app.moonrake.core.sparing
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.io.IOException
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit

/**
 * One place for everything that may raise an alert. The print monitor and the background job both look at the printer
 * through here, with one shared memory, so the same event is never announced twice.
 */
class AlertCenter(private val graph: Graph) {
    val notifier = Notifier(graph.context)
    private val prefs = graph.context.getSharedPreferences("alerts", Context.MODE_PRIVATE)
    private val lock = Mutex()
    private val own = ConcurrentHashMap<OwnAct, Long>()

    private val store = object : MemoryStore {
        override suspend fun load() = AlertMemory.decode(prefs.getString("memory", null))
        override suspend fun save(memory: AlertMemory) = prefs.edit(commit = true) { putString("memory", memory.encode()) }
    }

    fun noteOwn(act: OwnAct) { own[act] = System.currentTimeMillis() }

    /** Alerts are wanted, and Android lets the app show them. */
    val active: Boolean get() = graph.settings.now.alerts && notifier.allowed

    /** A print has been seen and its end has not. */
    val waiting: AlertMemory get() = AlertMemory.decode(prefs.getString("memory", null))

    /** Forgets the followed print, for example when another printer is set up. */
    fun forget() = prefs.edit(commit = true) { remove("memory") }

    fun follower(): Follower? = graph.target?.let { Follower(MoonHttp(it, graph.client), store, { own.toMap() }, lock = lock) }

    /**
     * Looks once and posts what is new. Returns null when the printer is out of reach, and also when the app could not cope
     * with its answer: the next look may go better, while an error here would end the watch over a running print.
     */
    suspend fun look(follower: Follower, discover: Boolean = false): Look? {
        val look = graph.faults.sparing("look at the print", { return null }) {
            try { follower.look(discover) } catch (_: IOException) { return null }
        }
        look.alerts.filter { graph.settings.now.wants(it.kind) }.forEach(notifier::alert)
        if (look.watching?.paused != true) notifier.clearAttention(look)
        if (look.watching == null) notifier.clearSuspect()
        return look
    }

    /** The relay beside Obico, or null when none is set up. */
    fun obico(): Obico? = graph.settings.now.obico.takeIf { it.isNotBlank() }?.let(Endpoint::parse)
        ?.let { Obico(it.http(), graph.client) }

    /** Obico's warnings are wanted and Android lets the app show them. */
    val obicoActive: Boolean get() = active && graph.settings.now.obicoAlerts && graph.settings.now.obico.isNotBlank()

    /** Asks Obico once. Out of reach is not worth a word: the next look asks again. */
    suspend fun lookAtObico() {
        if (!obicoActive) return
        val obico = obico() ?: return
        graph.faults.sparing("ask Obico", { }) {
            try { heard(obico.status()) { obico.picture() } } catch (_: IOException) { }
        }
    }

    /** Posts an open alert that is new, and takes the notice back once it has been answered elsewhere. */
    suspend fun heard(status: ObicoStatus, picture: suspend () -> ByteArray?) = lock.withLock {
        val alert = status.alert
        if (alert == null || !alert.open) {
            notifier.clearSuspect()
        } else if (obicoActive && prefs.getString("obico_seen", null) != alert.id) {
            val image = try { picture() } catch (_: IOException) { null }
            notifier.suspect(alert, image)
            prefs.edit(commit = true) { putString("obico_seen", alert.id) }
        }
    }

    /** A button of the notification. Never pauses for a made-up alert or for another print than the one seen. */
    suspend fun answer(id: String, file: String, test: Boolean, pause: Boolean) {
        notifier.clearSuspect()
        if (pause) pauseSeen(file, test)?.let(notifier::suspectNote)
        try { obico()?.acknowledge(id) } catch (_: IOException) { }
    }

    /** Pauses, if the print Obico saw is still running. Returns what to say when that is not certain. */
    private suspend fun pauseSeen(file: String, test: Boolean): String? {
        if (test) return "Test alert: nothing was paused."
        val target = graph.target ?: return "Nothing was paused: no printer is set up."
        // Short, because Android gives the button only a moment.
        val printer = MoonHttp(target, graph.client.newBuilder().callTimeout(3, TimeUnit.SECONDS).build())
        var sent = false
        return try {
            val print = printer.look().status?.print
            // Obico may name a file without its folder.
            if (print?.state != PrintState.Printing || print.filename.substringAfterLast('/') != file.substringAfterLast('/')) {
                "Nothing was paused: that print is no longer running."
            } else {
                noteOwn(OwnAct.Pause)
                sent = true
                printer.pause()
                null
            }
        } catch (_: IOException) {
            // Moonraker may answer only after the pause macro has finished.
            if (sent) "Pause sent, but not confirmed. Open Moonrake and check."
            else "Could not pause the printer. Open Moonrake and check."
        }
    }
}
