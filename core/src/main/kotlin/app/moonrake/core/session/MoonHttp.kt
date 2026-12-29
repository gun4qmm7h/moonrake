package app.moonrake.core.session

import app.moonrake.core.alerts.KlippyState
import app.moonrake.core.files.FileMeta
import app.moonrake.core.files.Files
import app.moonrake.core.files.History
import app.moonrake.core.files.HistoryJob
import app.moonrake.core.model.MoonJson
import app.moonrake.core.model.Status
import app.moonrake.core.model.StatusTree
import app.moonrake.core.model.arr
import app.moonrake.core.model.bool
import app.moonrake.core.model.int
import app.moonrake.core.model.obj
import app.moonrake.core.model.str
import app.moonrake.core.rpc.Http
import app.moonrake.core.rpc.JsonRpc
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonPrimitive
import okhttp3.Call
import okhttp3.Callback
import okhttp3.HttpUrl
import okhttp3.OkHttpClient
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import java.io.IOException
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/** Moonraker answered, but not with a result. */
class HttpRefused(val code: Int, message: String) : IOException(message)

/** One complete, consistent look at the printer. */
data class Snapshot(val klippy: KlippyState, val message: String, val status: Status?)

/** Single read-only requests, for the background where no lasting connection is wanted. */
class MoonHttp(private val target: Target, private val client: OkHttpClient) {
    private var sensors: List<String>? = null

    private fun url(path: String, query: List<Pair<String, String?>> = emptyList()): HttpUrl =
        target.endpoint.http().newBuilder().addPathSegments(path).apply { query.forEach { (k, v) -> addQueryParameter(k, v) } }.build()

    suspend fun get(path: String, query: List<Pair<String, String?>> = emptyList()): JsonElement {
        val body = suspendCancellableCoroutine { cont ->
            val call = client.newCall(Http.request(url(path, query), target.apiKey).build())
            cont.invokeOnCancellation { call.cancel() }
            call.enqueue(object : Callback {
                override fun onFailure(call: Call, e: IOException) { if (cont.isActive) cont.resumeWithException(e) }
                override fun onResponse(call: Call, response: Response) {
                    val result = runCatching { response.use { it.code to it.body.string() } }
                    if (cont.isActive) result.fold({ cont.resume(it) }, { cont.resumeWithException(if (it is IOException) it else IOException(it)) })
                }
            })
        }
        val o = try { MoonJson.parseToJsonElement(body.second).obj() } catch (_: Exception) { null }
        o?.get("result")?.let { if (body.first in 200..299) return it }
        val e = o?.obj("error")
        throw HttpRefused(e?.int("code") ?: body.first, JsonRpc.cleanError(e?.str("message") ?: "HTTP ${body.first}"))
    }

    /** The one command that works without a lasting connection, for the button of a notification. */
    suspend fun pause() {
        val request = Http.request(url("printer/print/pause"), target.apiKey).post(ByteArray(0).toRequestBody()).build()
        withContext(Dispatchers.IO) {
            client.newCall(request).execute().use { if (!it.isSuccessful) throw HttpRefused(it.code, "HTTP ${it.code}") }
        }
    }

    /** Throws IOException when the printer cannot be reached. That is never the same as "the print ended". */
    suspend fun look(): Snapshot {
        try {
            val names = sensors ?: get("printer/objects/list").obj()?.arr("objects").orEmpty()
                .mapNotNull { (it as? JsonPrimitive)?.content }.filter { PrinterSession.isFilamentSensor(it) }.also { sensors = it }
            val wanted = listOf<Pair<String, String?>>("webhooks" to null, "print_stats" to null, "virtual_sdcard" to null, "gcode_move" to "gcode_position") +
                names.map { it to "filament_detected,enabled" }
            val status = get("printer/objects/query", wanted).obj()?.obj("status")
            if (status != null) {
                val s = StatusTree().reset(status)
                val k = KlippyState.of(s.webhooksState ?: "ready")
                return Snapshot(k, s.webhooksMessage.orEmpty(), if (k == KlippyState.Ready) s else null)
            }
        } catch (_: HttpRefused) {
            // Moonraker is there but Klipper did not answer. Ask Moonraker what it knows.
        }
        val info = get("server/info").obj()
        val k = if (info?.bool("klippy_connected") == true) KlippyState.of(info.str("klippy_state")) else KlippyState.Disconnected
        // "ready" here means Klipper came up between the two requests. The next look will have the details.
        if (k == KlippyState.Ready || k == KlippyState.Disconnected) return Snapshot(if (k == KlippyState.Ready) KlippyState.Startup else k, "", null)
        val message = try { get("printer/info").obj()?.str("state_message") } catch (_: HttpRefused) { null }
        return Snapshot(k, message.orEmpty(), null)
    }

    suspend fun history(limit: Int = 8): List<HistoryJob> = History.jobs(get("server/history/list", listOf("limit" to "$limit", "order" to "desc")))

    suspend fun metadata(file: String): FileMeta? = try {
        get("server/files/metadata", listOf("filename" to file)).takeIf { it !is JsonNull }?.obj()?.let { Files.meta(it, file) }
    } catch (_: HttpRefused) {
        null
    }
}
