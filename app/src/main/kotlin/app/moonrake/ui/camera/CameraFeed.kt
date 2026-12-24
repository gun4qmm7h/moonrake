package app.moonrake.ui.camera

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix
import app.moonrake.core.camera.MjpegReader
import app.moonrake.core.camera.Webcam
import app.moonrake.core.rpc.Http
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl
import okhttp3.OkHttpClient
import okhttp3.Response
import java.io.IOException
import java.util.concurrent.TimeUnit

/** The camera did not deliver, in words for the screen. */
class NoPicture(message: String) : IOException(message)

/** Fetches pictures for as long as it is collected. The API key is not sent along: cameras are not part of Moonraker. */
class CameraFeed(client: OkHttpClient) {
    private val http = client.newBuilder().readTimeout(8, TimeUnit.SECONDS).build()

    /** Runs until cancelled, or throws [NoPicture] when the camera stops working. */
    suspend fun follow(cam: Webcam, onPicture: (Bitmap) -> Unit): Nothing = withContext(Dispatchers.IO) {
        while (true) {
            val stream = cam.stream
            val got = if (stream != null) stream(stream, cam, onPicture) else single(cam.snapshot!!, cam, onPicture)
            if (!got) throw NoPicture("The camera answers, but sends no picture.")
            // A stream that ended is opened again. Single pictures are kept slow, as each one is work for the printer's computer.
            delay(if (stream != null) 1_000 else (1_000L / cam.fps).coerceAtLeast(500))
        }
        @Suppress("UNREACHABLE_CODE") error("never")
    }

    private suspend fun <T> open(url: HttpUrl, read: suspend (Response) -> T): T = coroutineScope {
        val call = http.newCall(Http.request(url, null).build())
        // Reading blocks its thread, so leaving the screen has to cut the connection from another one.
        val cut = launch { try { awaitCancellation() } finally { call.cancel() } }
        try {
            call.execute().use { r ->
                if (r.code != 200) throw NoPicture(if (r.code in 500..599) "The camera service is not running (${r.code})." else "The camera refused the request (${r.code}).")
                read(r)
            }
        } catch (e: NoPicture) {
            throw e
        } catch (e: IOException) {
            ensureActive()
            throw NoPicture("The camera cannot be reached.")
        } finally {
            cut.cancel()
        }
    }

    private suspend fun stream(url: HttpUrl, cam: Webcam, onPicture: (Bitmap) -> Unit): Boolean = open(url) { r ->
        val reader = MjpegReader(r.body.source())
        var any = false
        while (true) {
            currentCoroutineContext().ensureActive()
            val bytes = reader.next() ?: break
            decode(bytes, cam)?.let { any = true; onPicture(it) }
        }
        any
    }

    private suspend fun single(url: HttpUrl, cam: Webcam, onPicture: (Bitmap) -> Unit): Boolean = open(url) { r ->
        decode(r.body.bytes(), cam)?.let(onPicture) != null
    }

    companion object {
        private const val MAX_WIDTH = 1920

        fun decode(bytes: ByteArray, cam: Webcam): Bitmap? {
            val size = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeByteArray(bytes, 0, bytes.size, size)
            if (size.outWidth <= 0) return null
            var sample = 1
            while (size.outWidth / sample > MAX_WIDTH) sample *= 2
            val b = BitmapFactory.decodeByteArray(bytes, 0, bytes.size, BitmapFactory.Options().apply { inSampleSize = sample }) ?: return null
            if (cam.rotation == 0 && !cam.flipHorizontal && !cam.flipVertical) return b
            val m = Matrix().apply {
                postScale(if (cam.flipHorizontal) -1f else 1f, if (cam.flipVertical) -1f else 1f)
                postRotate(cam.rotation.toFloat())
            }
            return Bitmap.createBitmap(b, 0, 0, b.width, b.height, m, true)
        }
    }
}
