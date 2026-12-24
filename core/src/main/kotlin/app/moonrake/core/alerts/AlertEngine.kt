package app.moonrake.core.alerts

import app.moonrake.core.files.HistoryJob
import app.moonrake.core.files.JobResult
import app.moonrake.core.model.FilamentSensor
import app.moonrake.core.model.MoonJson
import app.moonrake.core.model.PrintState
import app.moonrake.core.model.PrintStats
import app.moonrake.core.model.arr
import app.moonrake.core.model.bool
import app.moonrake.core.model.num
import app.moonrake.core.model.obj
import app.moonrake.core.model.str
import app.moonrake.core.text.Format
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlin.math.abs

/** Klipper's state as reported through Moonraker. */
enum class KlippyState {
    Unknown, Startup, Ready, Shutdown, Error, Disconnected;

    companion object {
        fun of(text: String?): KlippyState = when (text) {
            "ready" -> Ready
            "startup" -> Startup
            "shutdown" -> Shutdown
            "error" -> Error
            "disconnected" -> Disconnected
            else -> Unknown
        }
    }
}

enum class AlertKind { Finished, Paused, Runout, Failed, Cancelled, Started }

data class Alert(val kind: AlertKind, val file: String, val title: String, val text: String)

/** The print being followed. Stored, so a restart of the app neither loses nor repeats an alert. */
data class WatchedJob(
    val file: String,
    /** When it began, by this phone's clock, in seconds. Tells two prints of the same file apart. */
    val startedAt: Double,
    /** Moonraker's history id, once known. */
    val id: String? = null,
    val paused: Boolean = false,
    /** Sensors that have reported filament during this print. Only those can run out. */
    val loaded: Set<String> = emptySet(),
    val runout: Boolean = false,
)

data class AlertMemory(val job: WatchedJob? = null) {
    fun encode(): String {
        val j = job ?: return "{}"
        return JsonObject(
            mapOf(
                "file" to JsonPrimitive(j.file), "startedAt" to JsonPrimitive(j.startedAt), "id" to JsonPrimitive(j.id),
                "paused" to JsonPrimitive(j.paused), "loaded" to JsonArray(j.loaded.sorted().map { JsonPrimitive(it) }), "runout" to JsonPrimitive(j.runout),
            ),
        ).toString()
    }

    companion object {
        fun decode(text: String?): AlertMemory {
            val o = try { text?.let { MoonJson.parseToJsonElement(it).obj() } } catch (_: Exception) { null } ?: return AlertMemory()
            return AlertMemory(
                WatchedJob(
                    file = o.str("file") ?: return AlertMemory(),
                    startedAt = o.num("startedAt") ?: return AlertMemory(),
                    id = o.str("id"),
                    paused = o.bool("paused") ?: false,
                    loaded = o.arr("loaded").orEmpty().mapNotNull { (it as? JsonPrimitive)?.content }.toSet(),
                    runout = o.bool("runout") ?: false,
                ),
            )
        }
    }
}

/** One look at the printer. Made only from fresh answers: a lost connection produces no observation at all. */
data class Observation(
    /** This phone's clock, in milliseconds. */
    val at: Long,
    val klippy: KlippyState,
    val message: String = "",
    /** Null unless Klipper is ready. */
    val print: PrintStats? = null,
    val sensors: List<FilamentSensor> = emptyList(),
    /** Newest history entries, when they were fetched. */
    val history: List<HistoryJob>? = null,
)

/** What the user just did in this app. They do not need a notification about it. */
enum class OwnAct { Pause, Cancel, Stop }

data class Decision(
    val memory: AlertMemory,
    val alerts: List<Alert> = emptyList(),
    /** The outcome is only in the history. Fetch it and call [AlertEngine.step] again. */
    val needsHistory: Boolean = false,
)

/**
 * Decides which alerts to raise. Pure: everything it knows is in its arguments, so the same rules serve the live
 * connection and the occasional background check, and share one memory that prevents duplicates.
 */
object AlertEngine {
    private const val OWN_MS = 180_000L
    private const val SAME_START_S = 90.0

    /**
     * @param discover true for background checks: a print nobody has seen yet is then announced, and so is one that is
     *   already paused. When the app itself is open the user can see that.
     */
    fun step(memory: AlertMemory, o: Observation, own: Map<OwnAct, Long> = emptyMap(), discover: Boolean = false): Decision {
        fun mine(vararg acts: OwnAct) = acts.any { a -> own[a]?.let { o.at - it in 0..OWN_MS } == true }
        val job = memory.job
        when (o.klippy) {
            KlippyState.Shutdown, KlippyState.Error -> {
                if (job == null) return Decision(memory)
                val alert = Alert(AlertKind.Failed, job.file, "Print stopped", "Klipper shut down during ${title(job)}. ${firstLine(o.message)}".trim())
                return Decision(AlertMemory(), if (mine(OwnAct.Stop)) emptyList() else listOf(alert))
            }
            KlippyState.Ready -> Unit
            // Starting up or gone: wait and see. The outcome shows up once Klipper is back.
            else -> return Decision(memory)
        }
        val p = o.print ?: return Decision(memory)
        val start = o.at / 1000.0 - p.totalDuration
        val same = job != null && job.file == p.filename && (!p.state.active || abs(start - job.startedAt) < SAME_START_S)

        if (job != null && !same) {
            // The followed print is over, and either nothing or something else is loaded now.
            val past = o.history ?: return Decision(memory, needsHistory = true)
            val closed = outcome(job, find(job, past), ::mine)
            val next = if (p.state.active) begin(p, o, start, discover) else Decision(AlertMemory())
            return Decision(next.memory, listOfNotNull(closed) + next.alerts)
        }
        if (job == null) return if (p.state.active) begin(p, o, start, discover) else Decision(memory)

        return when (p.state) {
            PrintState.Complete -> Decision(AlertMemory(), listOf(finished(job, p.totalDuration)))
            PrintState.Cancelled -> Decision(AlertMemory(), if (mine(OwnAct.Cancel, OwnAct.Stop)) emptyList() else listOf(cancelled(job)))
            PrintState.Error -> Decision(AlertMemory(), listOf(failed(job, p.message)))
            PrintState.Standby -> {
                val past = o.history ?: return Decision(memory, needsHistory = true)
                Decision(AlertMemory(), listOfNotNull(outcome(job, find(job, past), ::mine)))
            }
            PrintState.Printing, PrintState.Paused -> follow(job, p, o, mine(OwnAct.Pause))
        }
    }

    private fun begin(p: PrintStats, o: Observation, start: Double, discover: Boolean): Decision {
        val paused = p.state == PrintState.Paused
        val job = WatchedJob(
            file = p.filename,
            startedAt = start,
            id = o.history?.firstOrNull { it.file == p.filename && it.result == JobResult.InProgress }?.id,
            paused = paused,
            loaded = o.sensors.filter { it.enabled && it.detected == true }.map { it.key }.toSet(),
        )
        val alert = when {
            !discover -> null
            paused -> paused(job)
            else -> Alert(AlertKind.Started, job.file, "Printing ${title(job)}", "Started from another device. Open to follow it live.")
        }
        return Decision(AlertMemory(job), listOfNotNull(alert))
    }

    /**
     * A sensor counts as run out only when it goes from filament to no filament during this print. A sensor that reads
     * "no filament" all along is unplugged, unused or inverted, and must not raise an alarm.
     */
    private fun follow(job: WatchedJob, p: PrintStats, o: Observation, ownPause: Boolean): Decision {
        val sensors = o.sensors.filter { it.enabled }
        val gone = sensors.any { it.detected == false && it.key in job.loaded }
        val loaded = job.loaded.filter { k -> sensors.none { it.key == k && it.detected == false } }.toSet() +
            sensors.filter { it.detected == true }.map { it.key }
        val isPaused = p.state == PrintState.Paused
        val justPaused = isPaused && !job.paused
        val alerts = ArrayList<Alert>(1)
        val ranOut = job.runout || gone
        if (gone && !job.runout) {
            alerts += Alert(
                AlertKind.Runout, job.file, "Filament ran out",
                if (isPaused) "${title(job)} is paused. Load new filament, then resume." else "${title(job)} is still printing. Pause it and load new filament.",
            )
        } else if (justPaused && !ownPause) {
            alerts += if (ranOut) Alert(AlertKind.Paused, job.file, "Print paused", "${title(job)} is waiting for new filament.") else paused(job)
        }
        val refilled = loaded.isNotEmpty() && !gone
        return Decision(
            AlertMemory(
                job.copy(
                    paused = isPaused,
                    loaded = loaded,
                    runout = if (refilled && !isPaused) false else ranOut,
                    id = job.id ?: o.history?.firstOrNull { it.file == job.file && it.result == JobResult.InProgress }?.id,
                ),
            ),
            alerts,
        )
    }

    private fun find(job: WatchedJob, past: List<HistoryJob>): HistoryJob? =
        if (job.id != null) past.firstOrNull { it.id == job.id } else past.firstOrNull { it.file == job.file && it.result != JobResult.InProgress }

    private fun outcome(job: WatchedJob, h: HistoryJob?, mine: (Array<out OwnAct>) -> Boolean): Alert? = when (h?.result) {
        JobResult.Completed -> finished(job, h.totalDuration)
        JobResult.Cancelled -> if (mine(arrayOf(OwnAct.Cancel, OwnAct.Stop))) null else cancelled(job)
        JobResult.Failed -> failed(job, "")
        JobResult.Interrupted -> if (mine(arrayOf(OwnAct.Stop))) null else failed(job, "Klipper or its host stopped during the print.")
        // Nothing reliable to report. Saying "finished" here could be wrong.
        else -> null
    }

    private fun title(j: WatchedJob) = Format.fileTitle(j.file)
    private fun finished(j: WatchedJob, seconds: Double) =
        Alert(AlertKind.Finished, j.file, "Print finished", if (seconds >= 60) "${title(j)} is done after ${Format.duration(seconds)}." else "${title(j)} is done.")
    private fun paused(j: WatchedJob) = Alert(AlertKind.Paused, j.file, "Print paused", "${title(j)} is waiting for you.")
    private fun cancelled(j: WatchedJob) = Alert(AlertKind.Cancelled, j.file, "Print cancelled", "${title(j)} was cancelled.")
    private fun failed(j: WatchedJob, why: String) =
        Alert(AlertKind.Failed, j.file, "Print failed", "${title(j)} stopped with an error. ${firstLine(why)}".trim())
    private fun firstLine(s: String) = s.lineSequence().map { it.trim() }.firstOrNull { it.isNotEmpty() }?.take(200).orEmpty()
}
