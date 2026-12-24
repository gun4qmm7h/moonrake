package app.moonrake

import android.util.Log
import app.moonrake.core.Faults
import app.moonrake.core.root
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.receiveAsFlow
import java.util.concurrent.ConcurrentHashMap

/** Shows mistakes of the app at the bottom of the screen and writes them to the phone's own log. Each one once, since some would come back four times a second. */
class FaultLog : Faults {
    private val told = ConcurrentHashMap.newKeySet<String>()
    private val latest = Channel<String>(Channel.CONFLATED)

    /** The latest that has not been shown yet. It waits until the app is on screen. */
    val messages: Flow<String> = latest.receiveAsFlow()

    /** The last resort for work in the background. Without it, an error there would end the app. */
    val handler = CoroutineExceptionHandler { _, e -> note("finish something in the background", e) }

    override fun note(what: String, cause: Throwable) {
        if (!told.add("$what: ${cause.root}")) return
        Log.e("Moonrake", "Failed to $what", cause)
        latest.trySend("Moonrake failed to $what. That is a mistake in the app (${cause.root}).")
    }
}
