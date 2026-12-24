package app.moonrake.core.files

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
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

data class HistoryState(
    /** Newest first. */
    val jobs: List<HistoryJob> = emptyList(),
    val totals: HistoryTotals? = null,
    /** False until the first answer. */
    val loaded: Boolean = false,
    /** There are older prints than the last one in [jobs]. */
    val more: Boolean = false,
    val loadingMore: Boolean = false,
    /** Why the last attempt failed. What was read before may still be here. */
    val error: String? = null,
)

/** Reads past prints page by page. Asks the printer only while a screen runs [follow] and something may have changed. */
class HistoryPager(private val session: PrinterSession, private val scope: CoroutineScope) {
    private val _state = MutableStateFlow(HistoryState())
    val state: StateFlow<HistoryState> = _state.asStateFlow()

    // A deleted file changes the list too: its prints cannot be repeated any more.
    private val refresher = Refresher(session, scope) { it == SessionEvent.HistoryChanged || it == SessionEvent.FilesChanged }

    /** One request at a time, so pages cannot overtake each other. */
    private val turn = Mutex()

    suspend fun follow() = refresher.keep(flowOf(Unit)) { turn.withLock { refresh() } }
    fun again() = refresher.again()

    /** Another printer has been set up. */
    fun forget() { _state.value = HistoryState(); refresher.again() }

    private suspend fun page(start: Int): List<HistoryJob> = History.jobs(
        session.call("server.history.list", buildJsonObject { put("start", start); put("limit", PAGE); put("order", "desc") }),
    )

    private suspend fun refresh(): Boolean = try {
        val first = page(0)
        val totals = History.totals(session.call("server.history.totals"))
        _state.update { s ->
            // Pages loaded earlier stay if the new first page still reaches them.
            val older = s.jobs.indexOfFirst { it.id == first.lastOrNull()?.id }.let { i -> if (i < 0) emptyList() else s.jobs.drop(i + 1) }
            HistoryState((first + older).distinctBy { it.id }, totals, loaded = true, more = if (older.isEmpty()) first.size >= PAGE else s.more)
        }
        true
    } catch (e: RpcException) {
        _state.update { it.copy(error = words(e)) }
        false
    }

    /** Loads the next page, if there is one and it is not on its way already. */
    fun more() {
        val s = _state.value
        if (!s.more || s.loadingMore || !_state.compareAndSet(s, s.copy(loadingMore = true, error = null))) return
        scope.launch {
            turn.withLock {
                try {
                    val next = page(_state.value.jobs.size)
                    _state.update { it.copy(jobs = (it.jobs + next).distinctBy { j -> j.id }, more = next.size >= PAGE, loadingMore = false) }
                } catch (e: RpcException) {
                    _state.update { it.copy(loadingMore = false, error = words(e)) }
                }
            }
        }
    }

    private fun words(e: RpcException): String =
        if (e is RpcException.Refused && e.message.orEmpty().contains("Method not found", ignoreCase = true)) "Moonraker does not keep a history. Add [history] to its config to switch it on."
        else e.message.orEmpty()

    companion object {
        const val PAGE = 30
    }
}
