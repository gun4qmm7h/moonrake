package app.moonrake.core.session

import app.moonrake.core.model.MoonJson
import app.moonrake.core.model.arr
import app.moonrake.core.model.long
import app.moonrake.core.model.obj
import app.moonrake.core.rpc.Connector
import app.moonrake.core.rpc.LinkError
import app.moonrake.core.rpc.LiveSocket
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicLong

/**
 * A silent line to Klipper for the background. It asks to be told only when the print state, the loaded file, a filament
 * sensor or Klipper itself changes, so the phone can sleep until something happens. What happened is then read
 * with a fresh [MoonHttp.look]: this is a doorbell, not a source of values.
 */
class QuietWatch(private val connector: Connector, private val target: Target) {

    /**
     * Connects, subscribes and calls [ring] for every change until the line drops. Returns why it ended.
     * [onReady] receives a check that tells whether the line is still alive.
     */
    suspend fun run(ring: () -> Unit, onReady: (suspend () -> Boolean) -> Unit = {}): LinkError {
        val ended = CompletableDeferred<LinkError>()
        val pending = ConcurrentHashMap<Long, CompletableDeferred<JsonObject?>>()
        val ids = AtomicLong(1)
        var socket: LiveSocket? = null

        suspend fun ask(method: String, params: JsonObject, timeout: Long = 8_000): JsonObject? {
            val id = ids.getAndIncrement()
            val answer = CompletableDeferred<JsonObject?>()
            pending[id] = answer
            try {
                val text = buildJsonObject { put("id", id); put("method", method); put("params", params) }.toString()
                if (socket?.send(text) != true) return null
                return withTimeoutOrNull(timeout) { answer.await() }
            } finally {
                pending.remove(id)
            }
        }

        try {
            socket = connector.open(target.endpoint.bridge(), target.apiKey, { text ->
                val o = try { MoonJson.parseToJsonElement(text).obj() } catch (_: Exception) { null }
                if (o != null) {
                    val id = o.long("id")
                    if (id != null) pending.remove(id)?.complete(o.obj("result")) else if ("params" in o) ring()
                }
            }) { why ->
                ended.complete(why)
                pending.values.forEach { it.complete(null) }
            }
            val objects = ask("objects/list", JsonObject(emptyMap()))?.arr("objects")?.mapNotNull { (it as? JsonPrimitive)?.content }
                ?: return if (ended.isCompleted) ended.await() else LinkError.Quiet
            ask("objects/subscribe", buildJsonObject { put("objects", wanted(objects)); put("response_template", buildJsonObject { put("key", "status") }) })
                ?: return if (ended.isCompleted) ended.await() else LinkError.Quiet
            onReady { ask("info", JsonObject(emptyMap()), 6_000) != null }
            // Something may have changed before the subscription took effect.
            ring()
            return ended.await()
        } catch (e: java.io.IOException) {
            return LinkError.of(e)
        } finally {
            if (ended.isCompleted) socket?.abort() else socket?.close()
        }
    }

    private fun wanted(objects: List<String>): JsonObject {
        fun fields(vararg f: String): JsonElement = JsonArray(f.map { JsonPrimitive(it) })
        val out = LinkedHashMap<String, JsonElement>()
        // Only fields that stay still. print_duration, for one, would ring four times a second.
        if ("webhooks" in objects) out["webhooks"] = JsonNull
        if ("print_stats" in objects) out["print_stats"] = fields("state", "filename", "message")
        objects.filter { PrinterSession.isFilamentSensor(it) }.forEach { out[it] = fields("filament_detected", "enabled") }
        return JsonObject(out)
    }
}
