package app.moonrake.core.session

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.concurrent.ConcurrentHashMap

/**
 * Keeps lists from the printer up to date without asking for them needlessly. A list is read while a screen shows it
 * ([keep] runs), and again only when it may have changed: after an [outdated] event, or once the link was down.
 */
class Refresher(private val session: PrinterSession, scope: CoroutineScope, outdated: (SessionEvent) -> Boolean = { false }) {
    private val stamp = MutableStateFlow(0)
    private val readAt = ConcurrentHashMap<Any, Int>()

    init {
        scope.launch { session.events.collect { if (outdated(it)) again() } }
        // Each connection carries its own start time, so even an interruption too short to be noticed counts.
        scope.launch { session.state.map { it.link as? Link.Online }.distinctUntilChanged().collect { again() } }
    }

    /** Everything read so far counts as out of date. */
    fun again() = stamp.update { it + 1 }

    /**
     * Runs until it is cancelled. Calls [read] for whatever [wanted] names, as long as there is a connection. [read]
     * returns true when it worked. What was read counts only while [has] says that it is still there. A burst of changes
     * leads to a few reads, not to one for each. Works in the background, so a screen can call it from the main thread.
     */
    suspend fun <K : Any> keep(wanted: Flow<K>, has: (K) -> Boolean = { true }, read: suspend (K) -> Boolean) = withContext(Dispatchers.Default) {
        wanted.distinctUntilChanged().collectLatest { k ->
            stamp.collect { s ->
                if (readAt[k] == s && has(k) || !session.state.value.online) return@collect
                if (read(k)) readAt[k] = s
                delay(PAUSE_MS)
            }
        }
    }

    private companion object {
        const val PAUSE_MS = 250L
    }
}
