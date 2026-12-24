package app.moonrake.core.net

import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

/** Where Moonraker listens. Host may be a LAN address, a Tailscale address or a MagicDNS name. */
data class Endpoint(val host: String, val port: Int = DEFAULT_PORT, val tls: Boolean = false) {

    val scheme: String get() = if (tls) "https" else "http"

    /** Base URL of the Moonraker API. */
    fun http(): HttpUrl = HttpUrl.Builder().scheme(scheme).host(host).port(port).build()

    /** OkHttp takes http(s) URLs for websockets and performs the upgrade itself. */
    fun websocket(): HttpUrl = http().newBuilder().addPathSegment("websocket").build()

    /**
     * Moonraker's pass-through to Klipper's own API. Unlike the main websocket it carries nothing but the requested
     * updates, while the main one also gets process statistics every second.
     */
    fun bridge(): HttpUrl = http().newBuilder().addPathSegment("klippysocket").build()

    /** Host and port the way a person would type them. */
    val label: String
        get() {
            val h = if (host.contains(':')) "[$host]" else host
            return (if (tls) "https://" else "") + "$h:$port"
        }

    /** An address that only means this printer inside the home network. Tailscale's 100.64.0.0/10 is not one of them. */
    val isLocal: Boolean
        get() = LOCAL.containsMatchIn(host) || host.endsWith(".local") || host.endsWith(".lan") || (!host.contains('.') && !host.contains(':'))

    /**
     * Webcam URLs are usually relative ("/webcam/?action=stream") and served by the web server that hosts
     * Mainsail, on port 80 (or 443), not by Moonraker's own port.
     */
    fun webcam(url: String?): HttpUrl? {
        val u = url?.trim().orEmpty()
        if (u.isEmpty()) return null
        if (u.startsWith("http://", true) || u.startsWith("https://", true)) return u.toHttpUrlOrNull()
        if (u.contains("://")) return null
        val base = HttpUrl.Builder().scheme(scheme).host(host).build()
        return base.resolve(if (u.startsWith("/")) u else "/$u")
    }

    /** URL of a file below a registered root, with every path segment escaped. */
    fun file(root: String, path: String): HttpUrl {
        val b = http().newBuilder().addPathSegment("server").addPathSegment("files").addPathSegment(root)
        path.split('/').filter { it.isNotEmpty() }.forEach { b.addPathSegment(it) }
        return b.build()
    }

    companion object {
        const val DEFAULT_PORT = 7125
        private val LOCAL = Regex("""^(10\.|192\.168\.|172\.(1[6-9]|2[0-9]|3[01])\.|169\.254\.|127\.|fe80:)""")

        /**
         * Accepts what people paste: "192.168.1.20", "printer:7125", "http://printer.local/", "[fd7a::1]:7125".
         * A port in the text wins over [port]. Returns null when there is no usable host.
         */
        fun parse(text: String, port: Int? = null): Endpoint? {
            var t = text.trim()
            if (t.isEmpty() || t.any { it.isWhitespace() || it.isISOControl() }) return null
            var tls = false
            when {
                t.startsWith("https://", true) -> { tls = true; t = t.substring(8) }
                t.startsWith("wss://", true) -> { tls = true; t = t.substring(6) }
                t.startsWith("http://", true) -> t = t.substring(7)
                t.startsWith("ws://", true) -> t = t.substring(5)
                t.contains("://") -> return null
            }
            t = t.substringBefore('/').substringBefore('?').substringBefore('#')
            if (t.isEmpty() || t.contains('@')) return null
            // A bare IPv6 address has several colons and no brackets.
            if (!t.startsWith("[") && t.count { it == ':' } > 1) t = "[$t]"
            val url = ((if (tls) "https://" else "http://") + t).toHttpUrlOrNull() ?: return null
            val explicit = t.substringAfterLast(']').let { rest -> if (t.startsWith("[")) rest.startsWith(":") else t.contains(':') }
            val p = when {
                explicit -> url.port
                port != null -> port
                tls -> 443
                else -> DEFAULT_PORT
            }
            if (p !in 1..65535) return null
            return Endpoint(url.host, p, tls)
        }
    }
}
