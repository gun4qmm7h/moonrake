package app.moonrake.core.console

import app.moonrake.core.reading
import app.moonrake.core.rpc.RpcException
import app.moonrake.core.session.PrinterSession
import app.moonrake.core.session.Refresher
import app.moonrake.core.session.SessionEvent
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

data class ConsoleState(
    /** Oldest first. */
    val lines: List<ConsoleLine> = emptyList(),
    /** Commands sent before, newest first. */
    val recent: List<String> = emptyList(),
    /** False until Moonraker's stored lines are here. Lines received live may show up earlier. */
    val loaded: Boolean = false,
    /** Why the stored lines could not be read. */
    val error: String? = null,
)

/**
 * The console. Live lines are collected all the time. What was said before the app connected is read from Moonraker's
 * store once a screen runs [follow], and again after the link was down.
 */
class ConsoleFeed(private val session: PrinterSession, scope: CoroutineScope) {
    private val log = ConsoleLog()
    private val _state = MutableStateFlow(ConsoleState())
    val state: StateFlow<ConsoleState> = _state.asStateFlow()
    private val refresher = Refresher(session, scope)

    init {
        scope.launch {
            session.events.collect { e ->
                try {
                    session.faults.reading("read the console") { take(e) }
                } catch (x: RpcException) {
                    _state.update { it.copy(error = x.message) } // One line less. The next ones still count.
                }
            }
        }
    }

    private fun take(e: SessionEvent) = when (e) {
        is SessionEvent.Console -> change { log.add(e.text, e.sent) }
        is SessionEvent.ConsoleStore -> change({ it.copy(loaded = true, error = null) }) { log.load(e.store) }
        else -> Unit
    }

    private fun change(status: (ConsoleState) -> ConsoleState = { it }, edit: () -> Unit) = synchronized(log) {
        edit()
        _state.update { status(it).copy(lines = log.snapshot, recent = log.recent) }
    }

    /** Adds an error of this app's own, for example that a command could not be sent. */
    fun note(text: String) = change { log.add("!! $text") }

    /** Another printer has been set up. */
    fun forget() {
        change({ ConsoleState() }) { log.clear() }
        refresher.again()
    }

    suspend fun follow() = refresher.keep(flowOf(Unit)) {
        try {
            session.readConsole(STORED)
            true
        } catch (e: RpcException) {
            _state.update { it.copy(error = e.message) }
            false
        }
    }

    fun again() = refresher.again()

    fun skipTemperatures(skip: Boolean) {
        if (log.skipTemperatures == skip) return
        log.skipTemperatures = skip
        refresher.again()
    }

    private companion object {
        /** Moonraker keeps this many unless configured otherwise. More than the log holds, because some are left out. */
        const val STORED = 1_000
    }
}
