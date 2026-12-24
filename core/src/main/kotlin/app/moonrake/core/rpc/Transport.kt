package app.moonrake.core.rpc

import kotlinx.coroutines.CancellableContinuation
import kotlinx.coroutines.suspendCancellableCoroutine
import okhttp3.ConnectionPool
import okhttp3.Dispatcher
import okhttp3.HttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okio.ByteString
import java.io.IOException
import java.net.ConnectException
import java.net.InetAddress
import java.net.NoRouteToHostException
import java.net.Proxy
import java.net.Socket
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import javax.net.SocketFactory
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/** Why a connection could not be made or was lost, in terms a person can act on. [Other] is a mistake in this app. */
enum class LinkError {
    Timeout, Refused, UnknownHost, NoRoute, Unauthorized, NotMoonraker, Busy, Tls, Closed, Quiet, Other;

    companion object {
        fun of(t: Throwable?): LinkError = when (t) {
            is ConnectRejected -> t.error
            is SocketTimeoutException -> Timeout
            is UnknownHostException -> UnknownHost
            is NoRouteToHostException -> NoRoute
            is ConnectException -> when {
                t.message.orEmpty().contains("timed out", true) || t.message.orEmpty().contains("ETIMEDOUT") -> Timeout
                t.message.orEmpty().contains("unreachable", true) || t.message.orEmpty().contains("EHOSTUNREACH") ||
                    t.message.orEmpty().contains("ENETUNREACH") -> NoRoute
                else -> Refused
            }
            is javax.net.ssl.SSLException -> Tls
            is IOException -> if (t.cause != null && t.cause !== t) of(t.cause).let { if (it == Other) Closed else it } else Closed
            else -> Other
        }
    }
}

class ConnectRejected(val error: LinkError, message: String) : IOException(message)

/** One websocket. Callbacks arrive in order on a single reader thread. */
interface LiveSocket : Wire {
    /** Says goodbye properly. */
    fun close()

    /** Drops the connection at once, together with anything not yet delivered. */
    fun abort()
}

interface Connector {
    suspend fun open(url: HttpUrl, apiKey: String?, onText: (String) -> Unit, onClosed: (LinkError) -> Unit): LiveSocket

    /** A single HTTP POST with short timeouts, for the emergency stop when no websocket is up. Returns true on 2xx. */
    suspend fun post(url: HttpUrl, apiKey: String?): Boolean
}

object Http {
    /**
     * Sockets that discard undelivered data when closed. With the default setting the kernel keeps retrying after a
     * close, so a command sent just as the Wi-Fi dropped could reach the printer much later.
     */
    private object DiscardOnClose : SocketFactory() {
        private fun Socket.discard() = apply { setSoLinger(true, 0) }
        override fun createSocket(): Socket = Socket().discard()
        override fun createSocket(host: String?, port: Int): Socket = Socket(host, port).discard()
        override fun createSocket(host: String?, port: Int, localHost: InetAddress?, localPort: Int): Socket =
            Socket(host, port, localHost, localPort).discard()
        override fun createSocket(host: InetAddress?, port: Int): Socket = Socket(host, port).discard()
        override fun createSocket(address: InetAddress?, port: Int, localAddress: InetAddress?, localPort: Int): Socket =
            Socket(address, port, localAddress, localPort).discard()
    }

    private val threadCount = AtomicInteger()

    /** Android throws SecurityException rather than IOException when networking is denied. That must not end the app. */
    private fun pool() = ThreadPoolExecutor(0, 8, 30, TimeUnit.SECONDS, LinkedBlockingQueue()) { r ->
        Thread(r, "net-${threadCount.incrementAndGet()}").apply {
            isDaemon = true
            setUncaughtExceptionHandler { _, _ -> }
        }
    }.apply { corePoolSize = 4; allowCoreThreadTimeOut(true) }

    /**
     * Shared settings: no cookies, no cache, no redirects to other hosts, no system proxy (the printer is a local
     * device) and nothing that contacts any address but the one asked for.
     */
    fun client(connectMs: Long = 5_000, readMs: Long = 15_000): OkHttpClient = OkHttpClient.Builder()
        .dispatcher(Dispatcher(pool()).apply { maxRequestsPerHost = 4 })
        .socketFactory(DiscardOnClose)
        // No idle connections: after the phone has changed networks they are dead, and the first request would fail on one.
        .connectionPool(ConnectionPool(0, 1, TimeUnit.NANOSECONDS))
        .proxy(Proxy.NO_PROXY)
        .connectTimeout(connectMs, TimeUnit.MILLISECONDS)
        .readTimeout(readMs, TimeUnit.MILLISECONDS)
        .writeTimeout(readMs, TimeUnit.MILLISECONDS)
        .retryOnConnectionFailure(false)
        .followRedirects(false)
        .followSslRedirects(false)
        .build()

    fun request(url: HttpUrl, apiKey: String?): Request.Builder = Request.Builder().url(url).apply {
        if (!apiKey.isNullOrBlank()) header("X-Api-Key", apiKey)
    }
}

class OkHttpConnector(client: OkHttpClient = Http.client()) : Connector {
    // A websocket is silent for long stretches, so it must not have a read timeout. Liveness is checked by the session.
    private val sockets = client.newBuilder().readTimeout(0, TimeUnit.MILLISECONDS).build()
    private val quick = client.newBuilder().connectTimeout(2_500, TimeUnit.MILLISECONDS).readTimeout(3, TimeUnit.SECONDS)
        .callTimeout(5, TimeUnit.SECONDS).build()

    override suspend fun open(url: HttpUrl, apiKey: String?, onText: (String) -> Unit, onClosed: (LinkError) -> Unit): LiveSocket =
        suspendCancellableCoroutine { cont ->
            val listener = Listener(cont, onText, onClosed)
            val ws = try {
                sockets.newWebSocket(Http.request(url, apiKey).build(), listener)
            } catch (_: IllegalArgumentException) {
                // The key has a character in it that no header can carry, such as an invisible one that was pasted along.
                cont.resumeWithException(ConnectRejected(LinkError.Unauthorized, "The API key cannot be sent"))
                return@suspendCancellableCoroutine
            } catch (e: Exception) {
                cont.resumeWithException(ConnectRejected(LinkError.of(e), e.message.orEmpty()))
                return@suspendCancellableCoroutine
            }
            cont.invokeOnCancellation { ws.cancel() }
        }

    private class Listener(
        private val cont: CancellableContinuation<LiveSocket>,
        private val onText: (String) -> Unit,
        private val onClosed: (LinkError) -> Unit,
    ) : WebSocketListener() {
        private val opened = AtomicBoolean(false)
        private val ended = AtomicBoolean(false)

        override fun onOpen(webSocket: WebSocket, response: Response) {
            opened.set(true)
            val s = object : LiveSocket {
                override fun send(text: String) = !ended.get() && webSocket.send(text)
                override fun close() { if (!webSocket.close(1000, null)) webSocket.cancel() }
                override fun abort() = webSocket.cancel()
            }
            if (cont.isActive) cont.resume(s) else webSocket.cancel()
        }

        override fun onMessage(webSocket: WebSocket, text: String) = onText(text)
        override fun onMessage(webSocket: WebSocket, bytes: ByteString) = onText(bytes.utf8())

        override fun onClosing(webSocket: WebSocket, code: Int, reason: String) {
            webSocket.close(1000, null)
            end(LinkError.Closed)
        }

        override fun onClosed(webSocket: WebSocket, code: Int, reason: String) = end(LinkError.Closed)

        override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
            val error = when (response?.code) {
                null -> LinkError.of(t)
                401, 403 -> LinkError.Unauthorized
                502, 503, 504 -> LinkError.Busy
                else -> LinkError.NotMoonraker
            }
            response?.close()
            if (!opened.get()) {
                if (cont.isActive) cont.resumeWithException(ConnectRejected(error, t.message.orEmpty()))
            } else {
                end(error)
            }
        }

        private fun end(error: LinkError) { if (ended.compareAndSet(false, true)) onClosed(error) }
    }

    override suspend fun post(url: HttpUrl, apiKey: String?): Boolean = suspendCancellableCoroutine { cont ->
        val call = quick.newCall(Http.request(url, apiKey).post(okhttp3.RequestBody.EMPTY).build())
        cont.invokeOnCancellation { call.cancel() }
        call.enqueue(object : okhttp3.Callback {
            override fun onFailure(call: okhttp3.Call, e: IOException) { if (cont.isActive) cont.resumeWithException(e) }
            override fun onResponse(call: okhttp3.Call, response: Response) {
                val ok = response.isSuccessful
                response.close()
                if (cont.isActive) cont.resume(ok)
            }
        })
    }
}
