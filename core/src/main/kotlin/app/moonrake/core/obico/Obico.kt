package app.moonrake.core.obico

import app.moonrake.core.model.MoonJson
import app.moonrake.core.rpc.Http
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import okhttp3.Call
import okhttp3.Callback
import okhttp3.HttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import java.io.IOException
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/** One possible failure Obico has seen. [open] until someone answers it. A [test] one is made up to try the alert. */
data class ObicoAlert(val id: String, val file: String, val open: Boolean, val test: Boolean)

data class ObicoStatus(val watching: Boolean, val reason: String?, val alert: ObicoAlert?) {
    val failing: Boolean get() = alert?.open == true

    /** One line for the screen. */
    val line: String
        get() = when {
            failing -> "Obico: possible failure"
            watching -> "Obico: watching"
            else -> "Obico: " + (reason?.replaceFirstChar { it.lowercase() } ?: "not watching")
        }

    companion object {
        fun parse(text: String): ObicoStatus? {
            val o = try { MoonJson.parseToJsonElement(text) as? JsonObject } catch (_: Exception) { null } ?: return null
            fun JsonObject.prim(k: String) = this[k] as? JsonPrimitive
            val watching = o.prim("watching")?.booleanOrNull ?: return null
            val alert = (o["alert"] as? JsonObject)?.let { a ->
                val id = a.prim("id")?.contentOrNull ?: return@let null
                ObicoAlert(
                    id, a.prim("file")?.contentOrNull.orEmpty(),
                    a.prim("open")?.booleanOrNull == true, a.prim("test")?.booleanOrNull == true,
                )
            }
            return ObicoStatus(watching, o.prim("reason")?.contentOrNull, alert)
        }
    }
}

/**
 * Talks to the Moonrake relay beside a self-hosted Obico server. It reads, and it can answer an alert. It cannot touch
 * the printer. All calls throw IOException when the relay cannot be reached or answers with something else.
 */
class Obico(private val base: HttpUrl, client: OkHttpClient) {
    private val client = client.newBuilder().readTimeout(20, TimeUnit.SECONDS).build()
    private val patient = client.newBuilder().readTimeout(10, TimeUnit.MINUTES).callTimeout(10, TimeUnit.MINUTES).build()

    suspend fun status(): ObicoStatus = parsed(client, url("status"))

    /** Returns when there is an open alert other than [after], or after some minutes without one. */
    suspend fun await(after: String?): ObicoStatus = parsed(patient, url("wait", "after" to after.orEmpty()))

    /** The picture Obico last looked at, or null when it has none. */
    suspend fun picture(): ByteArray? = call(client, Request.Builder().url(url("picture")).build()).let { (code, body) ->
        body.takeIf { code == 200 }
    }

    /** Answers the alert, so that Obico can raise the next one. False when it is no longer the current one. */
    suspend fun acknowledge(id: String): Boolean = call(
        client, Request.Builder().url(url("ack", "id" to id)).header("X-Moonrake", "1").post(ByteArray(0).toRequestBody()).build(),
    ).first == 200

    private fun url(path: String, vararg query: Pair<String, String>): HttpUrl =
        base.newBuilder().addPathSegment(path).apply { query.forEach { (k, v) -> addQueryParameter(k, v) } }.build()

    private suspend fun parsed(client: OkHttpClient, url: HttpUrl): ObicoStatus {
        val (code, body) = call(client, Request.Builder().url(url).build())
        return ObicoStatus.parse(body.decodeToString()).takeIf { code == 200 } ?: throw IOException("Obico: HTTP $code")
    }

    private suspend fun call(client: OkHttpClient, request: Request): Pair<Int, ByteArray> =
        suspendCancellableCoroutine { cont ->
            val call = client.newCall(request)
            cont.invokeOnCancellation { call.cancel() }
            call.enqueue(object : Callback {
                override fun onFailure(call: Call, e: IOException) { if (cont.isActive) cont.resumeWithException(e) }
                override fun onResponse(call: Call, response: Response) {
                    val result = runCatching { response.use { it.code to it.body.bytes() } }
                    if (cont.isActive) result.fold({ cont.resume(it) }, { cont.resumeWithException(IOException(it)) })
                }
            })
        }
}
