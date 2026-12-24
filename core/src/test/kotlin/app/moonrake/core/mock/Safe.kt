package app.moonrake.core.mock

import app.moonrake.core.net.Endpoint

/** Tests get their address only from here, so none of them can ever reach a real printer. */
object Safe {
    fun endpoint(port: Int): Endpoint {
        require(port != Endpoint.DEFAULT_PORT) { "7125 is where a real Moonraker listens" }
        return Endpoint("127.0.0.1", port)
    }
}
