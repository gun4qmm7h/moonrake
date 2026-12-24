package app.moonrake.ui.files

import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.ImageBitmap
import app.moonrake.core.files.FileBrowser
import app.moonrake.core.files.FileMeta
import app.moonrake.core.files.FileSort
import app.moonrake.core.files.Files
import app.moonrake.core.files.FilesState
import app.moonrake.ui.AppModel
import app.moonrake.ui.onNewPrinter
import kotlinx.coroutines.flow.StateFlow

/** Folder contents, search and thumbnails, kept while the app lives. Owner: library. */
class FilesModel(private val app: AppModel) {
    private val browser = FileBrowser(app.session, app.scope)
    private val pictures = Pictures(app.graph.client)
    val state: StateFlow<FilesState> get() = browser.state

    /** Text of the search field. [state] follows a moment later, too late for a keyboard. */
    var query by mutableStateOf("")
        private set

    private val places = HashMap<String, LazyListState>()

    init {
        app.onNewPrinter {
            query = ""
            pictures.clear()
            synchronized(places) { places.clear() }
            browser.forget()
        }
    }

    /** How far each folder was scrolled. It starts at the top when the order changes. */
    fun place(folder: String, sort: FileSort): LazyListState = synchronized(places) { places.getOrPut("$sort/$folder") { LazyListState() } }

    /** Runs while the list is on screen. */
    suspend fun follow() = browser.follow()
    fun again() = browser.again()
    fun open(folder: String) { query = ""; browser.open(folder) }
    fun search(text: String) { query = text; browser.search(text) }
    fun sort(by: FileSort) = browser.sort(by)

    /** Ends a search, or goes to the folder above. */
    fun back() = if (query.isNotEmpty()) search("") else open(state.value.folder.substringBeforeLast('/', ""))

    /** The file with its slicer data. Search results come without it, folders with it. */
    suspend fun details(file: FileMeta): FileMeta = if (file.slicer != null || file.thumbnails.isNotEmpty()) file else browser.details(file)

    private fun key(file: FileMeta, path: String) = "${file.modified} $path"

    /** The preview if it is in memory. [px] is its size on screen. */
    fun pictureNow(file: FileMeta, px: Int): ImageBitmap? = file.thumbnailPath(px)?.let { pictures.ready(key(file, it)) }

    suspend fun picture(file: FileMeta, px: Int): ImageBitmap? {
        val path = file.thumbnailPath(px) ?: return null
        val url = app.session.endpoint?.file(Files.ROOT, path) ?: return null
        return pictures.load(key(file, path), url, app.session.apiKey, px)
    }
}
