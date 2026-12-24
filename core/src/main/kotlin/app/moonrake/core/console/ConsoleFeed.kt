package app.moonrake.core.console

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
        // Only this coroutine touches the log.
        scope.launch {
            session.events.collect { e ->
                when (e) {
                    is SessionEvent.Console -> log.add(e.text, e.sent)
                    is SessionEvent.ConsoleStore -> log.load(e.store)
                    else -> return@collect
                }
                _state.update { ConsoleState(log.snapshot, log.recent, it.loaded || e is SessionEvent.ConsoleStore, if (e is SessionEvent.ConsoleStore) null else it.error) }
            }
        }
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
