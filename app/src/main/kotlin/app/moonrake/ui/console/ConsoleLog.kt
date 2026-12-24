package app.moonrake.ui.console

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.MutableLongState
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.moonrake.core.console.ConsoleLine
import app.moonrake.ui.parts.PillButton
import app.moonrake.ui.parts.Spinner
import app.moonrake.ui.parts.lasting
import app.moonrake.ui.theme.Glyphs
import app.moonrake.ui.theme.Ink
import app.moonrake.ui.theme.Type

/** Where in the log the user is. The list starts at the bottom, so its first item is the newest line. */
@Stable
internal class Reading(val list: LazyListState, private val near: Int, seen: MutableLongState) {
    /** While this holds, new lines move the log along. Otherwise it stays put, so that reading back is not disturbed. */
    val atEnd by derivedStateOf { list.firstVisibleItemIndex == 0 && list.firstVisibleItemScrollOffset < near }

    /** The newest line that has been on screen. */
    var seen by seen

    fun toEnd() = list.requestScrollToItem(0)
}

@Composable
internal fun rememberReading(): Reading {
    val list = rememberLazyListState()
    val near = with(LocalDensity.current) { 24.dp.roundToPx() }
    val seen = rememberSaveable { mutableLongStateOf(0) }
    return remember(list, near) { Reading(list, near, seen) }
}

/** Space between a mark and the text next to it. */
internal val MARK_GAP = 8.dp

/**
 * The small sign to the left of a line. It grows with the text and always takes the same room, so that all text on this
 * screen starts in one column. With a [label] but no [icon] it is a spinner.
 */
@Composable
internal fun Mark(icon: ImageVector?, label: String?, tint: Color = Ink.Dim) {
    val size = with(LocalDensity.current) { 16.sp.toDp() }
    val room = Modifier.width(size).height(with(LocalDensity.current) { Type.Mono.lineHeight.toDp() })
    Box(if (label == null) room else room.clearAndSetSemantics { contentDescription = label }, Alignment.Center) {
        if (icon != null) Icon(icon, null, Modifier.size(size), tint = tint) else if (label != null) Spinner(size = size * 0.8f)
    }
}

/** The lines, newest at the bottom. [running] are those the printer is still busy with. */
@Composable
internal fun ConsoleLines(lines: List<ConsoleLine>, running: List<String>, reading: Reading, modifier: Modifier = Modifier) = Box(modifier.fillMaxWidth()) {
    val list = reading.list
    LaunchedEffect(reading) {
        snapshotFlow { list.layoutInfo.visibleItemsInfo.firstOrNull()?.key as? Long }.collect { if (it != null && it > reading.seen) reading.seen = it }
    }
    val newest = lines.last().id
    // Left alone, the list holds on to the line that was at the bottom so far. A finger on it is not interrupted.
    SideEffect { if (newest > reading.seen && reading.atEnd && !list.isScrollInProgress) reading.toEnd() }
    val busy = remember(lines, running) { busy(lines, running) }
    LazyColumn(Modifier.fillMaxSize(), list, contentPadding = PaddingValues(top = 12.dp, bottom = 12.dp), reverseLayout = true) {
        items(lines.asReversed(), { it.id }, { it.kind }) { Line(it, it.id in busy) }
    }
    if (!reading.atEnd) {
        val more = lines.count { it.id > reading.seen }
        PillButton(
            if (more == 0) "Latest" else if (more == 1) "1 new line" else "$more new lines", reading::toEnd,
            Modifier.align(Alignment.BottomCenter).padding(bottom = 8.dp), icon = Glyphs.Down, height = 48.dp,
        )
    }
}

/** The last lines sent that match those still [running]. */
private fun busy(lines: List<ConsoleLine>, running: List<String>): Set<Long> {
    if (running.isEmpty()) return emptySet()
    val open = running.toMutableList()
    return lines.asReversed().asSequence().filter { it.kind == ConsoleLine.Kind.Sent && open.remove(it.text) }.map { it.id }.toSet()
}

@Composable
private fun Line(line: ConsoleLine, busy: Boolean) = Row(
    // A command stands a little apart from the answer to the one before.
    Modifier.fillMaxWidth().padding(top = if (line.kind == ConsoleLine.Kind.Sent) 12.dp else 3.dp, bottom = 3.dp).semantics(mergeDescendants = true) { },
    horizontalArrangement = Arrangement.spacedBy(MARK_GAP),
) {
    when {
        lasting(busy) -> Mark(null, "Running")
        line.kind == ConsoleLine.Kind.Sent -> Mark(Glyphs.Next, "Sent")
        line.kind == ConsoleLine.Kind.Error -> Mark(Glyphs.Warning, "Error", Ink.Red)
        else -> Mark(null, null)
    }
    SelectionContainer(Modifier.weight(1f)) {
        Text(
            line.text, style = Type.Mono,
            color = when (line.kind) { ConsoleLine.Kind.Sent -> Ink.Text; ConsoleLine.Kind.Output -> Ink.Dim; ConsoleLine.Kind.Error -> Ink.Red },
        )
    }
}
