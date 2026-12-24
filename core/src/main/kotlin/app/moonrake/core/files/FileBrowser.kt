package app.moonrake.core.files

import app.moonrake.core.model.obj
import app.moonrake.core.reading
import app.moonrake.core.rpc.RpcException
import app.moonrake.core.session.PrinterSession
import app.moonrake.core.session.Refresher
import app.moonrake.core.session.SessionEvent
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/** What the file screen shows: one folder, or the matches of a search through all of them. */
data class FilesState(
    /** Path below the gcodes folder. Empty for that folder itself. */
    val folder: String = "",
    val query: String = "",
    val sort: FileSort = FileSort.Newest,
    val folders: List<Folder> = emptyList(),
    val files: List<FileMeta> = emptyList(),
    val freeBytes: Long? = null,
    /** False until the printer has answered for this folder or search. */
    val loaded: Boolean = false,
    /** Why the last attempt to read it failed. What was read before may still be here. */
    val error: String? = null,
) {
    val searching: Boolean get() = query.isNotBlank()
    val empty: Boolean get() = folders.isEmpty() && files.isEmpty()
}

/** Reads folders and searches files. Asks the printer only while a screen runs [follow] and something may have changed. */
class FileBrowser(private val session: PrinterSession, scope: CoroutineScope) {
    private data class Known(
        val folder: String = "",
        val query: String = "",
        val sort: FileSort = FileSort.Newest,
        /** Folders visited, the latest last. Going back to one shows it at once. */
        val listings: Map<String, Listing> = emptyMap(),
        /** Every file there is, without slicer data. Read once a search begins. */
        val all: List<FileMeta>? = null,
        val error: String? = null,
    ) {
        val view: View get() = if (query.isNotBlank()) View(null) else View(folder)

        fun has(view: View): Boolean = if (view.folder == null) all != null else view.folder in listings
    }

    /** What has to be read: a folder, or for null the list of all files. */
    private data class View(val folder: String?)

    private val known = MutableStateFlow(Known())
    private val refresher = Refresher(session, scope) { it == SessionEvent.FilesChanged }
    val state: StateFlow<FilesState> = known.map(::show).stateIn(scope, SharingStarted.Eagerly, FilesState())

    /** Keeps the list current until cancelled. Call it while the list is on screen. */
    suspend fun follow() = refresher.keep(known.map { it.view }, { known.value.has(it) }, ::read)

    /** Tries again after an error. */
    fun again() = refresher.again()

    fun open(folder: String) = known.update { it.copy(folder = folder.trim('/'), query = "", error = null) }
    fun up() = open(known.value.folder.substringBeforeLast('/', ""))
    fun sort(by: FileSort) = known.update { it.copy(sort = by) }
    fun search(text: String) = known.update { it.copy(query = text, error = if (text.isBlank() == it.query.isBlank()) it.error else null) }

    /** Another printer has been set up. */
    fun forget() {
        known.update { Known(sort = it.sort) }
        synchronized(details) { details.clear() }
        refresher.again()
    }

    private suspend fun read(view: View): Boolean = try {
        if (view.folder == null) {
            val all = session.faults.reading("read the list of files") { Files.all(session.call("server.files.list", buildJsonObject { put("root", Files.ROOT) }, SLOW)) }
            known.update { it.copy(all = all, error = if (it.view == view) null else it.error) }
        } else {
            val path = if (view.folder.isEmpty()) Files.ROOT else "${Files.ROOT}/${view.folder}"
            val listing = session.faults.reading("read the folder") {
                Files.listing(session.call("server.files.get_directory", buildJsonObject { put("path", path); put("extended", true) }, SLOW), view.folder)
            }
            known.update { k ->
                val keep = (k.listings - view.folder).entries.toList().takeLast(FOLDERS - 1).associate { it.key to it.value }
                k.copy(listings = keep + (view.folder to listing), error = if (k.view == view) null else k.error)
            }
        }
        true
    } catch (e: RpcException) {
        known.update { k ->
            // A folder that Moonraker refuses to list is gone. Without an answer, what was read before may still be right.
            val left = if (e is RpcException.Refused && view.folder != null) k.copy(listings = k.listings - view.folder) else k
            if (k.view == view) left.copy(error = e.message) else left
        }
        false
    }

    private fun show(k: Known): FilesState {
        val s = FilesState(k.folder, k.query, k.sort, error = k.error)
        if (!s.searching) {
            val l = k.listings[k.folder] ?: return s
            return s.copy(folders = l.folders.sortedWith(BY_NAME), files = Files.sort(l.files, k.sort), freeBytes = l.freeBytes, loaded = true)
        }
        // Print times are only known for files in folders that have been opened, so sorting by them would mislead.
        val sort = if (k.sort == FileSort.Time) FileSort.Newest else k.sort
        val all = k.all ?: return s.copy(sort = sort)
        val read = k.listings.values.flatMap { it.files }.associateBy { it.path }
        val hits = Files.search(all, k.query).map { f -> read[f.path]?.takeIf { it.modified == f.modified } ?: f }
        return s.copy(sort = sort, files = Files.sort(hits, sort), loaded = true)
    }

    private val gate = Semaphore(3)
    private val details = object : LinkedHashMap<String, FileMeta>(64, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, FileMeta>) = size > DETAILS
    }

    /** The same file with its slicer data, which search results lack. Returns [file] itself when there is none. */
    suspend fun details(file: FileMeta): FileMeta {
        val key = "${file.modified} ${file.path}"
        synchronized(details) { details[key] }?.let { return it }
        return gate.withPermit {
            val found = try {
                session.faults.reading("read the slicer's data") { session.call("server.files.metadata", buildJsonObject { put("filename", file.path) }).obj()?.let { Files.meta(it, file.path) } }
            } catch (_: RpcException.Refused) {
                null // Never scanned, or deleted in the meantime.
            } catch (_: RpcException) {
                return@withPermit file
            }
            (found ?: file).also { synchronized(details) { details[key] = it } }
        }
    }

    private companion object {
        /** Hundreds of files with slicer data take a small printer computer a while. */
        const val SLOW = 20_000L
        const val FOLDERS = 12
        const val DETAILS = 300
        val BY_NAME = compareBy(String.CASE_INSENSITIVE_ORDER) { f: Folder -> f.name }
    }
}
