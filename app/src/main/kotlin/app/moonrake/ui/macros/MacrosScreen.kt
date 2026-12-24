package app.moonrake.ui.macros

import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import app.moonrake.core.macros.Macro
import app.moonrake.core.macros.Macros
import app.moonrake.ui.Ui
import app.moonrake.ui.parts.Field
import app.moonrake.ui.parts.GroupTitle
import app.moonrake.ui.parts.IconTap
import app.moonrake.ui.parts.ListRow
import app.moonrake.ui.parts.Live
import app.moonrake.ui.parts.Notice
import app.moonrake.ui.parts.Screen
import app.moonrake.ui.parts.Spinner
import app.moonrake.ui.parts.lasting
import app.moonrake.ui.theme.Glyphs

/** Klipper macros with favorites, search and parameters. Owner: library. */
@Composable
fun MacrosScreen(ui: Ui) {
    val state by ui.state()
    var open by rememberSaveable { mutableStateOf<String?>(null) }
    // Kept out here, so that a short loss of the connection takes away neither what was typed nor the place in the list.
    val values = remember(open) { mutableStateMapOf<String, String>() }
    var query by rememberSaveable { mutableStateOf("") }
    val place = rememberLazyListState()
    Screen(ui, "Macros", scroll = false) {
        Live(ui, state) { status, info ->
            MacroList(ui, info.macros, query, { query = it }, place) { open = it.name }
            open?.let { info.macro(it) }?.let { MacroSheet(ui, it, values, status) { open = null } }
        }
    }
}

@Composable
private fun ColumnScope.MacroList(ui: Ui, macros: List<Macro>, query: String, onQuery: (String) -> Unit, place: LazyListState, onOpen: (Macro) -> Unit) {
    if (macros.isEmpty()) return Notice("No macros", "Macros from Klipper's config show up here, except those with a name that starts with \u201C_\u201D.", Glyphs.Macro)
    val settings by ui.settings()
    val pending by ui.pending()
    val focus = LocalFocusManager.current
    Field(
        query, onQuery, "Search macros", Modifier.padding(top = 8.dp, bottom = 4.dp), showLabel = false, placeholder = "Search", icon = Glyphs.Search,
        keyboard = KeyboardOptions(autoCorrectEnabled = false, imeAction = ImeAction.Search), actions = KeyboardActions { focus.clearFocus() },
        trailing = if (query.isEmpty()) null else ({ IconTap(Glyphs.Close, "Clear the search", { onQuery("") }, size = 20.dp) }),
    )
    val found = remember(macros, query) { Macros.search(macros, query) }
    if (found.isEmpty()) return Notice("No match", "No macro is called or described like \u201C${query.trim()}\u201D.", Glyphs.Search)
    val (liked, others) = remember(found, settings.favorites) { found.partition { it.isIn(settings.favorites) } }
    // Matches are shown from the first one on. After a search the list is where it was.
    val list = if (query.isBlank()) place else remember(query) { LazyListState() }
    LazyColumn(Modifier.weight(1f).fillMaxWidth(), list, contentPadding = PaddingValues(top = 4.dp, bottom = 16.dp)) {
        fun LazyListScope.rows(list: List<Macro>) = items(list, { it.name }, { "macro" }) { m ->
            val running = lasting(running(m) in pending)
            ListRow(m.name, detail = if (running) "Running" else m.description, onClick = { focus.clearFocus(); onOpen(m) }, trailing = if (running) ({ Spinner(Modifier.padding(end = 3.dp)) }) else null)
        }
        // No macro name has a slash in it.
        if (liked.isNotEmpty()) item("/favorites", "title") { GroupTitle("Favorites") }
        rows(liked)
        if (liked.isNotEmpty() && others.isNotEmpty()) item("/others", "title") { GroupTitle("Other macros") }
        rows(others)
    }
}

/** Klipper does not tell upper and lower case apart. */
internal fun Macro.isIn(favorites: Set<String>): Boolean = favorites.any { it.equals(name, ignoreCase = true) }

/** Key of the running macro, see [app.moonrake.ui.AppModel.pending]. */
internal fun running(m: Macro) = "macro ${m.name}"
