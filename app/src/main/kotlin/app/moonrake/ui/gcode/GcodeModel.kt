package app.moonrake.ui.gcode

import android.app.ActivityManager
import android.net.ConnectivityManager
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.core.content.getSystemService
import app.moonrake.core.files.FileMeta
import app.moonrake.core.files.Files
import app.moonrake.core.gcode.GcodeReader
import app.moonrake.core.gcode.Skips
import app.moonrake.core.gcode.Toolpath
import app.moonrake.core.gcode.UnreadableFile
import app.moonrake.core.model.obj
import app.moonrake.core.rpc.Http
import app.moonrake.core.rpc.RpcException
import app.moonrake.core.text.Format
import app.moonrake.ui.AppModel
import app.moonrake.ui.onNewPrinter
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.mapNotNull
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import java.io.File
import java.io.IOException
import java.security.MessageDigest

/** What there is to show of [file]. */
internal sealed interface Shown {
    val file: String

    /** Waits for a yes: a large file, or one that would come over mobile data. */
    class Ask(override val file: String, val why: String) : Shown

    /** [part] goes from 0 to 1, or is null when it cannot be told. */
    data class Busy(override val file: String, val reading: Boolean, val part: Float?) : Shown

    /** [size] is what was read, in bytes. */
    class Ready(override val file: String, val key: String, val size: Long, val path: Toolpath) : Shown
    class Failed(override val file: String, val why: String) : Shown
}

/** Gets G-code files from the printer, reads them, and keeps the one on screen. */
class GcodeModel(private val app: AppModel) {
    private val _shown = MutableStateFlow<Shown?>(null)
    internal val shown: StateFlow<Shown?> = _shown.asStateFlow()

    /** A file the user wants to see instead of the one being printed. */
    var picked by mutableStateOf<String?>(null)
        private set

    /** Counts up to load once more. */
    var tries by mutableIntStateOf(0)
        private set

    /** Why this phone cannot draw in 3D, once it has turned out so. */
    var flat by mutableStateOf<String?>(null)

    /** The faint picture of what is still to be printed. */
    var rest by mutableStateOf(true)

    internal val skips = Skips()
    private var agreed: String? = null
    private var leaving: Job? = null
    private val one = Mutex()
    private val folder get() = File(app.graph.context.cacheDir, "gcode")

    init {
        app.onNewPrinter { picked = null; agreed = null; _shown.value = null; tries++ }
        app.scope.launch { app.state.collect { skips.update(it.status) } }
        // A print that begins is of more interest than what was looked at before.
        app.scope.launch { app.state.mapNotNull { s -> s.status?.print?.takeIf { it.state.active }?.filename }.distinctUntilChanged().collect { picked = null } }
    }

    fun pick(file: String?) { picked = file }
    fun again() { tries++ }
    fun agree(file: String) { agreed = file; tries++ }

    fun enter() { leaving?.cancel() }

    /** A long path takes some memory, so it does not stay for good. */
    fun leave() {
        leaving?.cancel()
        leaving = app.scope.launch { delay(60_000); _shown.value = null }
    }

    /** Makes [file] the one in [shown], unless it is already. */
    suspend fun load(file: String) = one.withLock {
        val old = (_shown.value as? Shown.Ready)?.takeIf { it.file == file }
        if (old == null) _shown.value = Shown.Busy(file, false, null)
        try {
            val meta = try {
                app.session.call("server.files.metadata", buildJsonObject { put("filename", file) }).obj()?.let { Files.meta(it, file) }
            } catch (_: RpcException) {
                null // Never scanned. The file itself may still be there.
            }
            val key = "${app.session.endpoint?.label} $file ${meta?.size} ${meta?.modified}"
            if (old != null && (meta == null || old.key == key)) return@withLock
            val from = fetch(file, meta, key) ?: return@withLock
            val path = read(file, from)
            _shown.value = Shown.Ready(file, key, from.length(), path)
        } catch (e: UnreadableFile) {
            _shown.value = Shown.Failed(file, e.message.orEmpty())
        } catch (e: IOException) {
            _shown.value = Shown.Failed(file, "The file could not be loaded from the printer. ${e.message.orEmpty()}".trim())
        } catch (_: OutOfMemoryError) {
            _shown.value = Shown.Failed(file, "This phone does not have enough memory to show this file.")
        }
    }

    /** The file on this phone, or null when the user has to be asked first. */
    private suspend fun fetch(file: String, meta: FileMeta?, key: String): File? {
        val name = MessageDigest.getInstance("SHA-256").digest(key.toByteArray()).joinToString("") { "%02x".format(it) }
        val kept = File(folder, name)
        // Without its date there is no telling whether the file is still the same.
        if (meta != null && kept.length() == meta.size && meta.size > 0) return kept.apply { setLastModified(System.currentTimeMillis()) }
        val size = meta?.size ?: 0
        if (size > LARGEST) throw UnreadableFile("This file has ${Format.bytes(size)}. That is too much for a phone.")
        if (agreed != file) {
            val paid = app.graph.context.getSystemService<ConnectivityManager>()?.isActiveNetworkMetered == true
            val why = if (paid) "It would be loaded over a connection that may cost money." else if (size > LARGE) "Loading it may take a while." else null
            if (why != null) {
                _shown.value = Shown.Ask(file, (if (size > 0) "This file has ${Format.bytes(size)}. " else "") + why)
                return null
            }
        }
        val url = app.session.endpoint?.file(Files.ROOT, file) ?: throw IOException("No printer is set up.")
        val call = app.graph.client.newCall(Http.request(url, app.session.apiKey).build())
        val part = File(folder, "$name.part")
        return coroutineScope {
            // The thread below waits for the network and does not notice by itself that nobody wants the file any more.
            val watch = launch(start = CoroutineStart.UNDISPATCHED) { try { awaitCancellation() } finally { call.cancel() } }
            withContext(Dispatchers.IO) {
                try {
                    folder.mkdirs()
                    call.execute().use { r ->
                        if (r.code == 404) throw UnreadableFile("This file is no longer on the printer.")
                        if (!r.isSuccessful) throw IOException("The printer answered with error ${r.code}.")
                        val whole = r.body.contentLength().takeIf { it > 0 } ?: size
                        val buffer = ByteArray(64 * 1024)
                        var got = 0L
                        r.body.byteStream().use { from ->
                            part.outputStream().use { to ->
                                while (true) {
                                    val n = from.read(buffer)
                                    if (n < 0) break
                                    ensureActive()
                                    to.write(buffer, 0, n)
                                    got += n
                                    if (got > LARGEST) throw UnreadableFile("This file is too large for a phone.")
                                    progress(file, false, got, whole)
                                }
                            }
                        }
                        if (size > 0 && got != size) throw IOException("It changed in the meantime.")
                    }
                    if (!part.renameTo(kept)) throw IOException("There is no room for it on this phone.")
                } finally {
                    part.delete()
                }
                folder.listFiles().orEmpty().sortedByDescending { it.lastModified() }.drop(KEPT).forEach { it.delete() }
            }
            watch.cancel()
            kept
        }
    }

    private suspend fun read(file: String, from: File): Toolpath = withContext(Dispatchers.Default) {
        val memory = app.graph.context.getSystemService<ActivityManager>()
        val most = if (memory == null || memory.isLowRamDevice || memory.memoryClass < 256) 300_000 else 800_000
        val size = from.length()
        val path = from.inputStream().use { GcodeReader(most, expected = size).read(it) { done -> ensureActive(); progress(file, true, done, size) } }
        if (path.box == null) throw UnreadableFile("Nothing gets printed by this file.")
        path
    }

    /** Whole percents, so that the screen is not drawn for every piece. */
    private fun progress(file: String, reading: Boolean, done: Long, of: Long) {
        _shown.value = Shown.Busy(file, reading, if (of > 0) (done * 100 / of).coerceAtMost(100) / 100f else null)
    }

    private companion object {
        const val LARGE = 50L * 1024 * 1024
        const val LARGEST = 300L * 1024 * 1024

        /** How many files stay in the phone's cache. */
        const val KEPT = 3
    }
}
