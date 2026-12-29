package app.moonrake.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.vector.ImageVector
import app.moonrake.ui.theme.Glyphs

/** The bottom bar. The G-code view has no button of its own there: it is the second half of Print, see [PrintViews]. */
enum class Tab(val label: String, val icon: ImageVector) {
    Print("Print", Glyphs.Print),
    Move("Move", Glyphs.Move),
    Files("Files", Glyphs.File),
    Macros("Macros", Glyphs.Macro),
    Gcode("G-code", Glyphs.Gcode),
}

/** Screens that open on top of a tab, with a back arrow and without the bottom bar. Camera is the full screen picture. */
enum class Page { Camera, Skip, Bed, Level, History, Console, Settings }

@Stable
class Nav(tab: Tab = Tab.Print, pages: List<Page> = emptyList()) {
    var tab by mutableStateOf(tab)
        private set
    private val stack = mutableStateListOf<Page>().apply { addAll(pages) }

    /** The page on top, or null while a tab is showing. */
    val page: Page? get() = stack.lastOrNull()

    fun open(page: Page) { stack.remove(page); stack += page }

    /** Goes to a tab and closes every page. */
    fun show(tab: Tab) { stack.clear(); this.tab = tab }

    /** Back closes the top page, then leads to the first tab. After that it leaves the app. */
    val canGoBack: Boolean get() = stack.isNotEmpty() || tab != Tab.Print
    fun back() { if (stack.isNotEmpty()) stack.removeAt(stack.lastIndex) else tab = Tab.Print }

    companion object {
        val Saver = listSaver<Nav, String>(
            save = { n -> listOf(n.tab.name) + n.stack.map { it.name } },
            // An older version may have saved a name that is gone, such as the Console tab.
            restore = { l -> Nav(Tab.entries.find { it.name == l.first() } ?: Tab.Print, l.drop(1).mapNotNull { n -> Page.entries.find { it.name == n } }) },
        )
    }
}

@Composable
fun rememberNav(): Nav = rememberSaveable(saver = Nav.Saver) { Nav() }
