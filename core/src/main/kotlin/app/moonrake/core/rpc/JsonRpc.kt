package app.moonrake.core.rpc

import app.moonrake.core.model.MoonJson
import app.moonrake.core.model.int
import app.moonrake.core.model.long
import app.moonrake.core.model.obj
import app.moonrake.core.model.str
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong

/** Why a call did not produce a result. The difference matters: only [Refused] means "the printer said no". */
sealed class RpcException(message: String) : Exception(message) {
    /** Moonraker or Klipper answered with an error. */
    class Refused(val code: Int, message: String) : RpcException(message)

    /** The request was never handed to the network. */
    class NotSent : RpcException("Not connected. Nothing was sent.")

    /** Sent, but the link dropped or timed out before an answer. The printer may or may not have acted. */
    class NoAnswer(message: String = "The connection dropped before the printer answered.") : RpcException(message)

    /** The answer came, but this app failed to read it. That is a mistake in the app. */
    class NotUnderstood : RpcException("Moonrake cannot make sense of the printer's answer.")
}

/** A server push such as notify_status_update. */
data class Notification(val method: String, val params: JsonArray)

sealed interface Incoming {
    data class Result(val id: Long, val result: JsonElement) : Incoming
    data class Failure(val id: Long?, val code: Int, val message: String) : Incoming
    data class Push(val notification: Notification) : Incoming
    data object Ignored : Incoming
}

object JsonRpc {
    fun request(id: Long, method: String, params: JsonObject? = null): String {
        val m = LinkedHashMap<String, JsonElement>()
        m["jsonrpc"] = JsonPrimitive("2.0")
        m["method"] = JsonPrimitive(method)
        if (params != null) m["params"] = params
        m["id"] = JsonPrimitive(id)
        return JsonObject(m).toString()
    }

    /** Never throws: a frame that is not valid JSON-RPC is ignored. */
    fun decode(text: String): Incoming {
        val o = try {
            MoonJson.parseToJsonElement(text).obj()
        } catch (_: Exception) {
            null
        } ?: return Incoming.Ignored
        val method = o.str("method")
        if (method != null) {
            // A request from the server would carry an id; Moonraker does not send any to clients.
            if (o["id"].let { it != null && it !is JsonNull }) return Incoming.Ignored
            return Incoming.Push(Notification(method, o["params"] as? JsonArray ?: JsonArray(emptyList())))
        }
        o.obj("error")?.let { e ->
            return Incoming.Failure(o.long("id"), e.int("code") ?: 0, cleanError(e.str("message")))
        }
        val id = o.long("id") ?: return Incoming.Ignored
        val result = o["result"] ?: return Incoming.Ignored
        return Incoming.Result(id, result)
    }

    /**
     * Klipper errors relayed by Moonraker often arrive as a Python dict in text form:
     * `{'error': 'WebRequestError', 'message': 'Must home axis first'}`. Keep only the readable part.
     */
    fun cleanError(raw: String?): String {
        val t = raw?.trim().orEmpty()
        if (t.isEmpty()) return "Unknown error"
        val m = Regex("""^\{.*?['"]message['"]\s*:\s*(['"])(.*)\1\s*\}$""", RegexOption.DOT_MATCHES_ALL).find(t)
        val s = (m?.groupValues?.get(2) ?: t).replace("\\n", "\n").replace("\\'", "'").replace("\\\"", "\"")
        return s.lines().joinToString(" ") { it.trim() }.trim().ifEmpty { "Unknown error" }
    }
}

/** One open connection as seen by the RPC layer. */
interface Wire {
    /** False when the frame could not be handed to the socket. */
    fun send(text: String): Boolean
}

/**
 * Matches answers to requests over one connection. When that connection closes, everything still waiting
 * fails and nothing carries over to the next connection.
 */
class RpcClient(private val wire: Wire, private val onPush: (Notification) -> Unit) {
    private class Pending(val answer: CompletableDeferred<JsonElement>, val inOrder: ((JsonElement) -> Unit)?)

    private val ids = AtomicLong(1)
    private val pending = ConcurrentHashMap<Long, Pending>()
    private val closed = AtomicBoolean(false)

    val waiting: Int get() = pending.size

    /**
     * Sends a request and waits for its answer. A null [timeoutMs] waits as long as the connection lives, which is
     * right for G-code: Moonraker answers only once the script has finished.
     *
     * [inOrder] runs on the reader thread before any later frame is handled. A subscription needs that, so its first
     * full status is stored before the updates that follow it.
     */
    suspend fun call(
        method: String,
        params: JsonObject? = null,
        timeoutMs: Long? = 10_000,
        inOrder: ((JsonElement) -> Unit)? = null,
    ): JsonElement {
        if (closed.get()) throw RpcException.NotSent()
        val id = ids.getAndIncrement()
        val answer = CompletableDeferred<JsonElement>()
        pending[id] = Pending(answer, inOrder)
        try {
            if (closed.get() || !wire.send(JsonRpc.request(id, method, params))) throw RpcException.NotSent()
            if (timeoutMs == null) return answer.await()
            return withTimeoutOrNull(timeoutMs) { answer.await() } ?: throw RpcException.NoAnswer("The printer did not answer in time.")
        } finally {
            pending.remove(id)
        }
    }

    fun onFrame(text: String) {
        when (val m = JsonRpc.decode(text)) {
            is Incoming.Result -> pending.remove(m.id)?.let { p ->
                if (!closed.get()) p.inOrder?.invoke(m.result)
                p.answer.complete(m.result)
            }
            is Incoming.Failure -> m.id?.let { pending.remove(it) }?.answer?.completeExceptionally(RpcException.Refused(m.code, m.message))
            is Incoming.Push -> if (!closed.get()) onPush(m.notification)
            Incoming.Ignored -> Unit
        }
    }

    fun close() {
        closed.set(true)
        // Calls come and go on other threads meanwhile. Only the map's own iterator can cope with that. Kotlin's toList(),
        // for one, looks at the size first and then fails if the last call has just gone.
        val each = pending.values.iterator()
        while (each.hasNext()) {
            val p = each.next()
            each.remove()
            p.answer.completeExceptionally(RpcException.NoAnswer())
        }
    }
}
