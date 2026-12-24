package app.moonrake.core

import app.moonrake.core.rpc.RpcException
import kotlinx.coroutines.CancellationException

/**
 * Hears about mistakes in this app, as opposed to trouble with the printer or the network. A mistake may cost the detail
 * it concerns, but never the whole app, which might be watching a print. So it is caught close to where it happens and
 * reported here to be shown.
 */
fun interface Faults {
    /** [what] completes "Moonrake failed to ...". */
    fun note(what: String, cause: Throwable)

    companion object {
        val None = Faults { _, _ -> }
    }
}

/**
 * Runs [block]. When it fails, that is reported and [otherwise] takes its place. This covers every kind of failure, also
 * code that Android cannot load or set up. Such an error is not an exception, and would end the app.
 */
inline fun <T> Faults.sparing(what: String, otherwise: () -> T, block: () -> T): T = try {
    block()
} catch (e: CancellationException) {
    throw e
} catch (e: Throwable) {
    note(what, e)
    otherwise()
}

/** For a call and the reading of its answer. An answer that this app cannot cope with counts as a failed call, which every caller handles. */
inline fun <T> Faults.reading(what: String, block: () -> T): T = try {
    block()
} catch (e: CancellationException) {
    throw e
} catch (e: RpcException) {
    throw e
} catch (e: Throwable) {
    note(what, e)
    throw RpcException.NotUnderstood()
}

/** What is at the bottom of it, for a report. For example "PatternSyntaxException". */
val Throwable.root: String
    get() = generateSequence(this) { it.cause }.take(10).last().javaClass.let { it.simpleName.ifEmpty { it.name } }
