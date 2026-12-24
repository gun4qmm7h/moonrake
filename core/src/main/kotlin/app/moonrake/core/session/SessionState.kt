package app.moonrake.core.session

import app.moonrake.core.alerts.KlippyState
import app.moonrake.core.files.FileMeta
import app.moonrake.core.model.PrinterInfo
import app.moonrake.core.model.Status
import app.moonrake.core.print.PrintProgress
import app.moonrake.core.print.Progress
import app.moonrake.core.rpc.LinkError
import kotlinx.serialization.json.JsonElement

/** The connection to Moonraker, separate from Klipper's own state. */
sealed interface Link {
    /** Nobody needs the connection. */
    data object Off : Link
    data object Connecting : Link

    /** Trying again at [retryAt] (session clock). [fault] names what went wrong inside the app, if that was the reason. */
    data class Waiting(val error: LinkError, val retryAt: Long, val attempt: Int, val fault: String? = null) : Link
    data class Online(val since: Long) : Link
}

/** Remembered only to say "last seen", never shown as current. */
data class LastSeen(val file: String, val percent: Int, val printing: Boolean, val at: Long)

data class SessionState(
    val link: Link = Link.Off,
    val klippy: KlippyState = KlippyState.Unknown,
    val klippyMessage: String = "",
    val info: PrinterInfo? = null,
    /** Current values, or null whenever they are not known to be current. */
    val status: Status? = null,
    /** Slicer metadata of the file in [Status.print]. */
    val job: FileMeta? = null,
    val lastSeen: LastSeen? = null,
    /**
     * Counts every change that takes a permission away: the printer stops being [live], or a print starts, pauses, goes on
     * or ends. Something allowed at one count needs asking again at the next. Unlike the changes themselves, which come and
     * go before everybody has seen them, the count cannot be missed.
     */
    val era: Int = 0,
) {
    val online: Boolean get() = link is Link.Online

    /** Online, Klipper ready and every value fresh. */
    val live: Boolean get() = online && klippy == KlippyState.Ready && status != null

    val progress: PrintProgress? get() = status?.let { Progress.of(it, job) }

    /** This state as the one that follows [old]. */
    internal fun after(old: SessionState): SessionState {
        val was = old.status?.print?.state
        val now = status?.print?.state
        val ended = old.live && !live || was != now && (was?.active == true || now?.active == true)
        return copy(era = if (ended) old.era + 1 else old.era)
    }
}

sealed interface SessionEvent {
    /** A line from Klipper, or one that this app sent. */
    data class Console(val text: String, val sent: Boolean) : SessionEvent

    /** The answer to [PrinterSession.readConsole]: everything said up to this point, replacing earlier lines. */
    data class ConsoleStore(val store: JsonElement) : SessionEvent
    data object FilesChanged : SessionEvent
    data object HistoryChanged : SessionEvent
    data object Synced : SessionEvent
    data object WebcamsChanged : SessionEvent
}

data class Timings(
    /** Silence before the link is checked. */
    val quiet: Long = 4_000,
    val probe: Long = 4_000,
    /** A control action needs proof this recent that the printer is reachable. */
    val fresh: Long = 3_000,
    val controlProbe: Long = 2_500,
    val call: Long = 10_000,
    val klippyPoll: Long = 2_500,
    /** Keeps the connection through a screen rotation or a quick app switch. */
    val linger: Long = 4_000,
    val stable: Long = 10_000,
    val stop: Long = 3_000,
)

/** 1, 2, 4, 8, 15, then every 30 seconds, each varied by up to 20% so that clients do not all return at once. */
class Backoff(private val random: () -> Double = Math::random) {
    fun delay(attempt: Int): Long {
        val base = STEPS[attempt.coerceIn(0, STEPS.lastIndex)]
        return (base * (0.8 + 0.4 * random().coerceIn(0.0, 1.0))).toLong()
    }

    private companion object {
        val STEPS = longArrayOf(1_000, 2_000, 4_000, 8_000, 15_000, 30_000)
    }
}

/** What became of a control action. */
sealed interface Outcome {
    data object Done : Outcome

    /** Moonraker, Klipper or the app's own rules said no. */
    data class Refused(val message: String) : Outcome

    /** Never left the phone. */
    data class NotSent(val message: String) : Outcome

    /** Sent, but no answer came back. It may have happened. */
    data class Unsure(val message: String) : Outcome

    val ok: Boolean get() = this is Done
    val text: String?
        get() = when (this) {
            Done -> null
            is Refused -> message
            is NotSent -> message
            is Unsure -> message
        }
}
