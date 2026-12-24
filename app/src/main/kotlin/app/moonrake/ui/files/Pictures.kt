package app.moonrake.ui.files

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.util.LruCache
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import app.moonrake.core.rpc.Http
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import okhttp3.Call
import okhttp3.Callback
import okhttp3.HttpUrl
import okhttp3.OkHttpClient
import okhttp3.Response
import java.io.IOException
import java.util.Collections
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/**
 * Loads the preview pictures that slicers put into G-code files. The last ones stay in memory, none are stored on the
 * phone. Never more than two at a time: the client allows four requests to the printer at once, and an emergency stop
 * must always find a free one.
 */
class Pictures(private val client: OkHttpClient) {
    private val gate = Semaphore(2)
    private val cache = object : LruCache<String, ImageBitmap>(MEMORY) {
        override fun sizeOf(key: String, value: ImageBitmap) = value.width * value.height * 4
    }

    /** Pictures that are missing on the printer or damaged. Asking again would not help. */
    private val hopeless = Collections.synchronizedSet(HashSet<String>())

    /** What is in memory already, so a row that scrolls back in does not flicker. */
    fun ready(key: String): ImageBitmap? = cache[key]

    fun clear() { cache.evictAll(); hopeless.clear() }

    /** The picture at [url], about [px] pixels wide. [key] must change when the file does. Null when there is none to show. */
    suspend fun load(key: String, url: HttpUrl, apiKey: String?, px: Int): ImageBitmap? {
        if (key in hopeless) return null
        return gate.withPermit {
            cache[key]?.let { return@withPermit it }
            val bytes = try { fetch(url, apiKey) } catch (_: IOException) { return@withPermit null }
            val picture = bytes?.let { withContext(Dispatchers.Default) { decode(it, px) } }
            if (picture == null) hopeless += key else cache.put(key, picture)
            picture
        }
    }

    /** Null when the printer answers without a picture. */
    private suspend fun fetch(url: HttpUrl, apiKey: String?): ByteArray? = suspendCancellableCoroutine { cont ->
        val call = client.newCall(Http.request(url, apiKey).build())
        cont.invokeOnCancellation { call.cancel() }
        call.enqueue(object : Callback {
            override fun onFailure(call: Call, e: IOException) { if (cont.isActive) cont.resumeWithException(e) }
            override fun onResponse(call: Call, response: Response) {
                val result = runCatching {
                    response.use { r ->
                        if (r.code >= 500) throw IOException("HTTP ${r.code}")
                        if (!r.isSuccessful) return@use null
                        val source = r.body.source()
                        if (source.request(LARGEST + 1)) null else source.readByteArray()
                    }
                }
                if (cont.isActive) result.fold({ cont.resume(it) }, { cont.resumeWithException(if (it is IOException) it else IOException(it)) })
            }
        })
    }

    private fun decode(bytes: ByteArray, px: Int): ImageBitmap? {
        val size = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, size)
        if (size.outWidth !in 1..PIXELS || size.outHeight !in 1..PIXELS) return null
        val o = BitmapFactory.Options().apply {
            inSampleSize = 1
            while (size.outWidth / (inSampleSize * 2) >= px && size.outHeight / (inSampleSize * 2) >= px) inSampleSize *= 2
            inPreferredConfig = Bitmap.Config.ARGB_8888
        }
        return try { BitmapFactory.decodeByteArray(bytes, 0, bytes.size, o)?.asImageBitmap() } catch (_: OutOfMemoryError) { null }
    }

    private companion object {
        const val MEMORY = 12 * 1024 * 1024
        const val LARGEST = 8L * 1024 * 1024
        const val PIXELS = 4096
    }
}
