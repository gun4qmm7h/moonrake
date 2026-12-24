package app.moonrake.core.alerts

import app.moonrake.core.files.FileMeta
import app.moonrake.core.model.Status
import app.moonrake.core.print.PrintProgress
import app.moonrake.core.print.Progress
import app.moonrake.core.session.MoonHttp
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

interface MemoryStore {
    suspend fun load(): AlertMemory
    suspend fun save(memory: AlertMemory)
}

/** Result of one look at the printer. */
data class Look(
    val klippy: KlippyState,
    val status: Status?,
    val job: FileMeta?,
    val alerts: List<Alert>,
    /** The print still being followed, or null when there is nothing left to wait for. */
    val watching: WatchedJob?,
) {
    val progress: PrintProgress? get() = status?.let { Progress.of(it, job) }
}

/**
 * Looks at the printer and decides about alerts. The print monitor and the background check share one [lock] and one
 * memory, so whichever looks first raises the alert and the other stays quiet.
 */
class Follower(
    private val http: MoonHttp,
    private val store: MemoryStore,
    private val own: () -> Map<OwnAct, Long>,
    private val clock: () -> Long = System::currentTimeMillis,
    private val lock: Mutex = Mutex(),
) {
    private var meta: FileMeta? = null

    /** Throws IOException when the printer cannot be reached. Nothing is decided and nothing forgotten in that case. */
    suspend fun look(discover: Boolean = false): Look = lock.withLock {
        val snap = http.look()
        val print = snap.status?.print
        val memory = store.load()
        // The history id ties this print to its later outcome, so fetch it when a print first shows up.
        val fresh = print?.state?.active == true && (memory.job == null || memory.job.file != print.filename || memory.job.id == null)
        var o = Observation(clock(), snap.klippy, snap.message, print, snap.status?.sensors.orEmpty(), if (fresh) http.history() else null)
        var d = AlertEngine.step(memory, o, own(), discover)
        if (d.needsHistory) {
            o = o.copy(history = http.history())
            d = AlertEngine.step(memory, o, own(), discover)
        }
        if (d.memory != memory) store.save(d.memory)
        if (print != null && print.filename.isNotEmpty() && meta?.path != print.filename) meta = http.metadata(print.filename)
        Look(snap.klippy, snap.status, meta?.takeIf { it.path == print?.filename }, d.alerts, d.memory.job)
    }
}
