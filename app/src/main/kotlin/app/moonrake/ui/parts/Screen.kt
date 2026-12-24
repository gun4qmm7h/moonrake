package app.moonrake.ui.parts

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.coerceAtLeast
import androidx.compose.ui.unit.dp
import app.moonrake.ui.Ui
import app.moonrake.ui.console.unreadErrors
import app.moonrake.ui.theme.Glyphs
import app.moonrake.ui.theme.Ink
import app.moonrake.ui.theme.Type

/**
 * The frame of every screen: title on the left, emergency stop on the right, content below. Tabs also get the "More"
 * button, pages a back arrow instead.
 *
 * With [scroll] the content scrolls when it does not fit, for example with large text, and otherwise fills the height, so
 * `Arrangement.SpaceBetween` works. Lists bring their own scrolling: pass false and give the list `Modifier.weight(1f)`.
 */
@Composable
fun Screen(
    ui: Ui,
    title: String,
    page: Boolean = false,
    scroll: Boolean = true,
    arrangement: Arrangement.Vertical = Arrangement.Top,
    /** Extra buttons to the left of "More" and the emergency stop. Use [IconTap]. */
    actions: @Composable RowScope.() -> Unit = {},
    content: @Composable ColumnScope.() -> Unit,
) {
    val status = WindowInsets.safeDrawing.asPaddingValues().calculateTopPadding()
    val least = if (isShort()) 8.dp else 40.dp
    Column(Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Horizontal)).padding(top = status.coerceAtLeast(least), start = 24.dp, end = 24.dp)) {
        Header(ui, title, page, actions)
        if (scroll) {
            BoxWithConstraints(Modifier.weight(1f)) {
                val full = maxHeight
                Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).heightIn(min = full).padding(bottom = 10.dp), verticalArrangement = arrangement, content = content)
            }
        } else {
            Column(Modifier.fillMaxWidth().weight(1f), verticalArrangement = arrangement, content = content)
        }
    }
}

/** A phone lying on its side. There is little height then, so the spacing shrinks. */
@Composable
fun isShort(): Boolean = with(LocalDensity.current) { LocalWindowInfo.current.containerSize.height.toDp() } < 480.dp

@Composable
private fun Header(ui: Ui, title: String, page: Boolean, actions: @Composable RowScope.() -> Unit) = Row(Modifier.fillMaxWidth().heightIn(min = 48.dp), verticalAlignment = Alignment.CenterVertically) {
    if (page) IconTap(Glyphs.Back, "Back", ui.nav::back, Modifier.offset(x = (-12).dp))
    Text(title, Modifier.weight(1f).semantics { heading() }, style = Type.Title, maxLines = 1, overflow = TextOverflow.Ellipsis)
    Row(Modifier.offset(x = 12.dp), verticalAlignment = Alignment.CenterVertically) {
        actions()
        if (!page) Box {
            val news = unreadErrors(ui)
            IconTap(Glyphs.More, if (news) "More, new errors in the console" else "More", { ui.more = true })
            if (news) Box(Modifier.align(Alignment.TopEnd).padding(10.dp).size(8.dp).background(Ink.Red, CircleShape))
        }
        IconTap(Glyphs.Stop, "Emergency stop", { ui.ask(Asks.stop(ui)) }, tint = Ink.Red, size = 26.dp)
    }
}
