package app.moonrake.alerts

import android.content.Context
import androidx.core.content.edit
import app.moonrake.Graph
import app.moonrake.core.alerts.AlertMemory
import app.moonrake.core.alerts.Follower
import app.moonrake.core.alerts.Look
import app.moonrake.core.alerts.MemoryStore
import app.moonrake.core.alerts.OwnAct
import app.moonrake.core.session.MoonHttp
import app.moonrake.core.sparing
import kotlinx.coroutines.sync.Mutex
import java.io.IOException
import java.util.concurrent.ConcurrentHashMap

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
        return look
    }
}
