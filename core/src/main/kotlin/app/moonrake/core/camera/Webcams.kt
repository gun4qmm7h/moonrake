package app.moonrake.core.camera

import app.moonrake.core.model.arr
import app.moonrake.core.model.bool
import app.moonrake.core.model.int
import app.moonrake.core.model.str
import app.moonrake.core.net.Endpoint
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import okhttp3.HttpUrl
import okio.BufferedSource
import okio.ByteString.Companion.decodeHex
import java.io.IOException

data class Webcam(
    val name: String,
    /** A stream of JPEG pictures, or null when the camera only offers something else, such as WebRTC. */
    val stream: HttpUrl?,
    /** A single picture, fetched again and again when there is no usable stream. */
    val snapshot: HttpUrl?,
    val fps: Int = 5,
    val flipHorizontal: Boolean = false,
    val flipVertical: Boolean = false,
    /** Clockwise, in degrees. */
    val rotation: Int = 0,
    /** Width divided by height. */
    val aspect: Float = 4f / 3f,
)

object Webcams {
    private val MJPEG = setOf("mjpegstreamer", "uv4l-mjpeg")

    /** Result of server.webcams.list. Cameras that are switched off or have no usable address are left out. */
    fun read(result: JsonElement, endpoint: Endpoint): List<Webcam> = (result as? JsonObject)?.arr("webcams").orEmpty().mapNotNull { e ->
        val o = e as? JsonObject ?: return@mapNotNull null
        if (o.bool("enabled") == false) return@mapNotNull null
        val stream = if (o.str("service") in MJPEG) endpoint.webcam(o.str("stream_url")) else null
        val snapshot = endpoint.webcam(o.str("snapshot_url"))
        if (stream == null && snapshot == null) return@mapNotNull null
        val ratio = o.str("aspect_ratio")?.split(':')?.mapNotNull { it.trim().toFloatOrNull() }?.takeIf { it.size == 2 && it.all { v -> v > 0 } }
        Webcam(
            name = o.str("name")?.takeIf { it.isNotBlank() } ?: "Camera",
            stream = stream,
            snapshot = snapshot,
            fps = (o.int("target_fps") ?: 5).coerceIn(1, 30),
            flipHorizontal = o.bool("flip_horizontal") ?: false,
            flipVertical = o.bool("flip_vertical") ?: false,
            rotation = (((o.int("rotation") ?: 0) % 360) + 360) % 360,
            aspect = ratio?.let { it[0] / it[1] } ?: (4f / 3f),
        )
    }
}

/** Splits a multipart/x-mixed-replace response into its JPEG pictures. */
class MjpegReader(private val source: BufferedSource) {
    /** Blocks until the next picture is complete. Null at the end of the stream. */
    fun next(): ByteArray? {
        var length: Long? = null
        // Part header: a boundary, a few fields and an empty line.
        while (true) {
            if (source.request(2) && source.rangeEquals(0, START)) break // No header at all, just pictures in a row.
            val line = source.readUtf8Line() ?: return null
            if (line.startsWith("Content-Length:", ignoreCase = true)) length = line.substringAfter(':').trim().toLongOrNull()
            if (line.isEmpty() && length != null) break
        }
        if (length != null) {
            if (length !in 1..MAX) throw IOException("Unexpected picture size")
            return if (source.request(length)) source.readByteArray(length) else null
        }
        val end = source.indexOf(END)
        if (end < 0) return null
        if (end > MAX) throw IOException("Unexpected picture size")
        return source.readByteArray(end + 2)
    }

    private companion object {
        val START = "ffd8".decodeHex()
        val END = "ffd9".decodeHex()
        const val MAX = 16L * 1024 * 1024
    }
}
