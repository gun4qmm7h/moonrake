package app.moonrake.ui.files

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.moonrake.core.files.FileMeta
import app.moonrake.core.files.FileSort
import app.moonrake.core.files.FilesState
import app.moonrake.core.files.Folder
import app.moonrake.core.model.PrintState
import app.moonrake.core.model.PrintStats
import app.moonrake.core.text.Dates
import app.moonrake.core.text.Format
import app.moonrake.ui.Ui
import app.moonrake.ui.parts.Field
import app.moonrake.ui.parts.IconTap
import app.moonrake.ui.parts.LinkNotice
import app.moonrake.ui.parts.ListRow
import app.moonrake.ui.parts.Loading
import app.moonrake.ui.parts.Notice
import app.moonrake.ui.parts.PillButton
import app.moonrake.ui.parts.Screen
import app.moonrake.ui.parts.Sheet
import app.moonrake.ui.parts.Trouble
import app.moonrake.ui.parts.WhileShown
import app.moonrake.ui.theme.Glyphs
import app.moonrake.ui.theme.Ink
import app.moonrake.ui.theme.Type

/** Browse, search, start and delete G-code files. Owner: library. */
@Composable
fun FilesScreen(ui: Ui) {
    val model = ui.model.files
    val files by model.state.collectAsStateWithLifecycle()
    val state = ui.state()
    // Only these two matter here. Read this way, the list is not drawn again with every temperature.
    val online by remember { derivedStateOf { state.value.online } }
    val busy by remember { derivedStateOf { state.value.status?.print?.takeIf { it.state.active }?.let { InUse(it) } } }
    var sorting by remember { mutableStateOf(false) }
    var open by rememberSaveable { mutableStateOf<String?>(null) }

    WhileShown(model::follow)
    BackHandler(online && (files.folder.isNotEmpty() || model.query.isNotEmpty()), model::back)

    Screen(ui, "Files", scroll = false, actions = { IconTap(Glyphs.Sort, "Sort", { sorting = true }, enabled = online) }) {
        if (online) Browser(ui, files, busy) { open = it.path } else LinkNotice(ui, state.value)
    }
    if (sorting) SortSheet(files, { model.sort(it); sorting = false }) { sorting = false }

    val shown = files.files.firstOrNull { it.path == open }
    if (shown != null && online) FileSheet(ui, shown) { open = null }
    // Deleted here or elsewhere. It must not pop up again when a file of that name returns.
    LaunchedEffect(files.loaded, shown == null) { if (files.loaded && shown == null) open = null }
}

/** The file of the running print. */
private data class InUse(val path: String, val paused: Boolean) {
    constructor(p: PrintStats) : this(p.filename, p.state == PrintState.Paused)
}

@Composable
private fun ColumnScope.Browser(ui: Ui, files: FilesState, inUse: InUse?, onOpen: (FileMeta) -> Unit) {
    val model = ui.model.files
    val focus = LocalFocusManager.current
    Field(
        model.query, model::search, "Search files", Modifier.padding(top = 8.dp, bottom = 4.dp), showLabel = false, placeholder = "Search", icon = Glyphs.Search,
        keyboard = KeyboardOptions(autoCorrectEnabled = false, imeAction = ImeAction.Search), actions = KeyboardActions { focus.clearFocus() },
        trailing = if (model.query.isEmpty()) null else ({ IconTap(Glyphs.Close, "Clear the search", { model.search("") }, size = 20.dp) }),
    )
    if (files.folder.isNotEmpty() && !files.searching) {
        val above = files.folder.substringBeforeLast('/', "")
        ListRow(files.folder.substringAfterLast('/'), detail = "Back to ${above.substringAfterLast('/').ifEmpty { "all files" }}", onClick = model::back, leading = { RowIcon(Glyphs.Back) })
    }
    if (files.loaded && files.error != null) Trouble("This list may be out of date. ${files.error}", model::again, Modifier.padding(vertical = 4.dp))
    when {
        !files.loaded && files.error != null -> Notice("Could not read the files", files.error, Glyphs.Warning, Ink.Amber) {
            PillButton("Try again", model::again, Modifier.fillMaxWidth(), icon = Glyphs.Refresh)
        }
        !files.loaded -> Loading("Reading the files")
        files.empty && files.searching -> Notice("No match", "No file or folder name contains \u201C${files.query.trim()}\u201D.", Glyphs.Search)
        files.empty && files.folder.isNotEmpty() -> Notice("This folder is empty", null, Glyphs.Folder)
        files.empty -> Notice("No files yet", "Send a print from your slicer and it shows up here.", Glyphs.File)
        else -> FileList(ui, files, inUse) { focus.clearFocus(); onOpen(it) }
    }
}

@Composable
private fun ColumnScope.FileList(ui: Ui, files: FilesState, inUse: InUse?, onOpen: (FileMeta) -> Unit) {
    val model = ui.model.files
    val place = if (files.searching) remember(files.query, files.sort) { LazyListState() } else remember(files.folder, files.sort) { model.place(files.folder, files.sort) }
    LazyColumn(Modifier.weight(1f).fillMaxWidth(), place, contentPadding = PaddingValues(top = 4.dp, bottom = 16.dp)) {
        // No path starts with a slash, so these keys cannot clash.
        items(files.folders, { "/" + it.path }, { "folder" }) { FolderRow(it) { model.open(it.path) } }
        items(files.files, { it.path }, { "file" }) { f ->
            FileRow(model, f, files.searching, files.sort, inUse?.takeIf { it.path == f.path }) { onOpen(f) }
        }
        item("/", "end") {
            Text(listOfNotNull(count(files.files.size), files.freeBytes?.let { "${Format.bytes(it)} free" }).joinToString(" \u00B7 "), Modifier.padding(top = 16.dp), style = Type.Small)
        }
    }
}

private fun count(files: Int) = if (files == 1) "1 file" else "$files files"

@Composable
private fun FolderRow(folder: Folder, onClick: () -> Unit) = ListRow(
    folder.name, onClick = onClick,
    leading = { RowIcon(Glyphs.Folder, "Folder") }, trailing = { Icon(Glyphs.Next, null, Modifier.size(20.dp), tint = Ink.Dim) },
)

/** As wide as the pictures, so that all names start at the same place. */
@Composable
private fun RowIcon(icon: ImageVector, label: String? = null) = Box(Modifier.size(PICTURE), Alignment.Center) { Icon(icon, label, Modifier.size(24.dp), tint = Ink.Dim) }

@Composable
private fun FileRow(model: FilesModel, listed: FileMeta, searching: Boolean, sort: FileSort, inUse: InUse?, onClick: () -> Unit) {
    var file by remember(listed) { mutableStateOf(listed) }
    if (searching) LaunchedEffect(listed) { file = model.details(listed) }
    val time = file.estimatedTime?.let { Format.duration(it) }
    val detail = listOfNotNull(
        inUse?.let { if (it.paused) "Paused" else "Printing now" },
        file.folder.takeIf { searching && it.isNotEmpty() },
        if (sort == FileSort.Size) Format.bytes(file.size) else time ?: Format.bytes(file.size),
        remember(file.modified) { Dates.day(file.modified) },
    )
    ListRow(Format.fileTitle(file.path), detail = detail.joinToString(" \u00B7 "), onClick = onClick, leading = { Preview(model, file, PICTURE) })
}

private val PICTURE = 48.dp

@Composable
private fun SortSheet(files: FilesState, onPick: (FileSort) -> Unit, onClose: () -> Unit) = Sheet("Sort by", onClose) {
    Column {
        // Search results come without print times.
        for (s in FileSort.entries) if (!files.searching || s != FileSort.Time) {
            val on = s == files.sort
            ListRow(s.label, Modifier.semantics { selected = on }, onClick = { onPick(s) }, trailing = { if (on) Icon(Glyphs.Check, null, Modifier.size(22.dp), tint = Ink.Text) })
        }
    }
}
