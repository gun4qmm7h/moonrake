package app.moonrake.ui

import android.os.SystemClock
import app.moonrake.Graph
import app.moonrake.core.control.Controls
import app.moonrake.core.control.MotionLock
import app.moonrake.core.level.LevelGuide
import app.moonrake.core.level.MeshGuide
import app.moonrake.core.session.Outcome
import app.moonrake.core.session.PrinterSession
import app.moonrake.core.session.SessionState
import app.moonrake.core.sparing
import app.moonrake.data.Settings
import app.moonrake.data.SettingsStore
import app.moonrake.ui.console.ConsoleModel
import app.moonrake.ui.files.FilesModel
import app.moonrake.ui.gcode.GcodeModel
import app.moonrake.ui.history.HistoryModel
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.merge
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * What the screens share. It lives as long as the app, so an action is not cut short when its screen goes away and
 * lists do not reload on every visit.
 */
class AppModel(val graph: Graph) {
    /** The file whose print a notification asked to cancel, until the screen has put the question. */
    val cancelAsked = MutableStateFlow<String?>(null)

    val scope: CoroutineScope get() = graph.scope
    val session: PrinterSession get() = graph.session

    /** Connection, printer info and current values in one consistent piece. */
    val state: StateFlow<SessionState> get() = graph.session.state
    val controls: Controls get() = graph.controls
    val lock: StateFlow<MotionLock> get() = graph.controls.lock
    val guide: LevelGuide get() = graph.guide
    val store: SettingsStore get() = graph.settings
    val settings: StateFlow<Settings> get() = graph.settings.flow

    val files = FilesModel(this)
    val console = ConsoleModel(this)
    val history = HistoryModel(this)
    val gcode = GcodeModel(this)

    /** Measures a bed mesh. Lives here so that it goes on counting while another screen is open. */
    val mesh = MeshGuide(session, controls, scope, ::now)

    /** The clock that [MotionLock], link retry times and measurements use. */
    fun now(): Long = SystemClock.elapsedRealtime()

    private val _pending = MutableStateFlow<Map<String, Long>>(emptyMap())

    /** Actions the printer has not answered yet, with the time they were sent. */
    val pending: StateFlow<Map<String, Long>> = _pending.asStateFlow()

    private val _messages = MutableSharedFlow<String>(extraBufferCapacity = 8, onBufferOverflow = BufferOverflow.DROP_OLDEST)

    /** Short notes for the bar at the bottom of the screen. */
    val messages: Flow<String> = merge(_messages, graph.faults.messages)

    fun say(text: String) { _messages.tryEmit(text) }

    /**
     * Sends something to the printer. While [key] is pending, a second call with it does nothing, so a double tap sends
     * once. Pass null where every tap counts, as with jogging. If it did not work, the reason is shown.
     * [then] runs on the main thread.
     */
    fun act(key: String?, then: (Outcome) -> Unit = {}, block: suspend () -> Outcome) {
        if (key != null && !claim(key)) return
        scope.launch {
            val o = try {
                graph.faults.sparing("do that", { Outcome.Unsure("Something went wrong in Moonrake. Check the printer before trying again.") }) { block() }
            } finally {
                if (key != null) _pending.update { it - key }
            }
            o.text?.let(::say)
            withContext(Dispatchers.Main) { then(o) }
        }
    }

    private fun claim(key: String): Boolean {
        while (true) {
            val old = _pending.value
            if (key in old) return false
            if (_pending.compareAndSet(old, old + (key to now()))) return true
        }
    }
}
