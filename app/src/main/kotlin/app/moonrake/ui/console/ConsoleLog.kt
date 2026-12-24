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
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import app.moonrake.core.console.ConsoleLine
import app.moonrake.ui.parts.PillButton
import app.moonrake.ui.parts.Spinner
import app.moonrake.ui.theme.Glyphs
import app.moonrake.ui.theme.Ink
import app.moonrake.ui.theme.Type

/** Where in the log the user is. New lines move it along only while its end is in view, so reading back is not disturbed. */
@Stable
internal class Reading(val list: LazyListState, follow: MutableState<Boolean>, seen: MutableLongState) {
    var follow by follow

    /** The newest line that was there when the user left the end. */
    var seen by seen

    fun toEnd() { follow = true; list.requestScrollToItem(0) }
}

@Composable
internal fun rememberReading(): Reading {
    val list = rememberLazyListState()
    val follow = rememberSaveable { mutableStateOf(true) }
    val seen = rememberSaveable { mutableLongStateOf(0) }
    return remember(list) { Reading(list, follow, seen) }
}

/** The lines, newest at the bottom. [running] are those the printer is still busy with. */
@Composable
internal fun ConsoleLines(lines: List<ConsoleLine>, running: List<String>, reading: Reading, modifier: Modifier = Modifier) = Box(modifier.fillMaxWidth()) {
    val list = reading.list
    val near = with(LocalDensity.current) { 24.dp.roundToPx() }
    LaunchedEffect(reading) {
        // The list starts at the bottom, so the first item is the newest line.
        snapshotFlow { list.isScrollInProgress to (list.firstVisibleItemIndex == 0 && list.firstVisibleItemScrollOffset < near) }
            .collect { (moving, atEnd) -> if (moving || atEnd) reading.follow = atEnd }
    }
    val newest = lines.last().id
    SideEffect {
        // Without this the list holds on to the line that was at the bottom so far.
        if (reading.follow && reading.seen != newest && !list.isScrollInProgress) { reading.seen = newest; list.requestScrollToItem(0) }
    }
    val busy = remember(lines, running) { busy(lines, running) }
    LazyColumn(Modifier.fillMaxSize(), list, contentPadding = PaddingValues(top = 12.dp, bottom = 12.dp), reverseLayout = true) {
        items(lines.asReversed(), { it.id }, { it.kind }) { Line(it, it.id in busy) }
    }
    if (!reading.follow) {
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
    horizontalArrangement = Arrangement.spacedBy(10.dp),
) {
    Box(Modifier.height(with(LocalDensity.current) { Type.Mono.lineHeight.toDp() }).width(14.dp), Alignment.Center) {
        when {
            busy -> Spinner(Modifier.semantics { contentDescription = "Running" }, 12.dp)
            line.kind == ConsoleLine.Kind.Sent -> Icon(Glyphs.Next, "Sent", Modifier.size(14.dp), tint = Ink.Dim)
            line.kind == ConsoleLine.Kind.Error -> Icon(Glyphs.Warning, "Error", Modifier.size(14.dp), tint = Ink.Red)
        }
    }
    SelectionContainer(Modifier.weight(1f)) {
        Text(
            line.text, style = Type.Mono,
            color = when (line.kind) { ConsoleLine.Kind.Sent -> Ink.Text; ConsoleLine.Kind.Output -> Ink.Dim; ConsoleLine.Kind.Error -> Ink.Red },
        )
    }
}
