package app.moonrake.ui.history

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.moonrake.core.files.HistoryJob
import app.moonrake.core.files.HistoryState
import app.moonrake.core.files.HistoryTotals
import app.moonrake.core.files.JobResult
import app.moonrake.core.text.Dates
import app.moonrake.core.text.Format
import app.moonrake.ui.Ui
import app.moonrake.ui.parts.Hairline
import app.moonrake.ui.parts.LinkNotice
import app.moonrake.ui.parts.ListRow
import app.moonrake.ui.parts.Loading
import app.moonrake.ui.parts.Notice
import app.moonrake.ui.parts.PillButton
import app.moonrake.ui.parts.Screen
import app.moonrake.ui.parts.Spinner
import app.moonrake.ui.parts.Trouble
import app.moonrake.ui.parts.ValueCell
import app.moonrake.ui.parts.WhileShown
import app.moonrake.ui.theme.Glyphs
import app.moonrake.ui.theme.Ink

/** Past prints and totals. Owner: library. */
@Composable
fun HistoryScreen(ui: Ui) {
    val model = ui.model.history
    val history by model.state.collectAsStateWithLifecycle()
    val state = ui.state()
    // Read this way, the list is not drawn again with every temperature.
    val online by remember { derivedStateOf { state.value.online } }
    var open by rememberSaveable { mutableStateOf<String?>(null) }
    // Kept out here, so that a short loss of the connection does not lose the place.
    val list = rememberLazyListState()

    WhileShown(model::follow)
    Screen(ui, "History", page = true, scroll = false) {
        if (online) Prints(model, history, list) { open = it.id } else LinkNotice(ui, state.value)
    }
    val job = history.jobs.firstOrNull { it.id == open }
    if (job != null && online) JobSheet(ui, job) { open = null }
}

@Composable
private fun ColumnScope.Prints(model: HistoryModel, history: HistoryState, list: LazyListState, onOpen: (HistoryJob) -> Unit) {
    val error = history.error
    when {
        !history.loaded && error != null -> Notice("Could not read the history", error, Glyphs.Warning, Ink.Amber) {
            PillButton("Try again", model::again, Modifier.fillMaxWidth(), icon = Glyphs.Refresh)
        }
        !history.loaded -> Loading("Reading the history")
        history.jobs.isEmpty() -> Notice("No prints yet", "Every print shows up here, with its outcome.", Glyphs.History)
        else -> {
            if (error != null) Trouble("Not everything could be read. $error", model::again, Modifier.padding(vertical = 4.dp))
            JobList(model, history, list, onOpen)
        }
    }
}

@Composable
private fun ColumnScope.JobList(model: HistoryModel, history: HistoryState, list: LazyListState, onOpen: (HistoryJob) -> Unit) {
    val nearEnd by remember(list) { derivedStateOf { list.layoutInfo.let { l -> l.visibleItemsInfo.lastOrNull()?.let { it.index >= l.totalItemsCount - 10 } == true } } }
    // After an error it waits for "Try again".
    LaunchedEffect(nearEnd, history.jobs.size, history.error) { if (nearEnd && history.error == null) model.more() }

    LazyColumn(Modifier.weight(1f).fillMaxWidth(), list, contentPadding = PaddingValues(top = 4.dp, bottom = 16.dp)) {
        history.totals?.let { item("totals", "totals") { Totals(it) } }
        items(history.jobs, { it.id }, { "job" }) { JobRow(it) { onOpen(it) } }
        if (history.loadingMore) item("more", "more") { Box(Modifier.fillMaxWidth().padding(vertical = 16.dp), Alignment.Center) { Spinner(size = 24.dp) } }
    }
}

@Composable
private fun Totals(t: HistoryTotals) = Column(Modifier.padding(bottom = 8.dp)) {
    FlowRow(Modifier.fillMaxWidth().padding(bottom = 14.dp), Arrangement.spacedBy(28.dp), Arrangement.spacedBy(10.dp)) {
        ValueCell("${t.jobs}", if (t.jobs == 1) "Print" else "Prints")
        ValueCell(Format.duration(t.printTime), "Print time")
        ValueCell(Format.metres(t.filament), "Filament")
        ValueCell(Format.duration(t.longest), "Longest")
    }
    Hairline()
}

@Composable
private fun JobRow(job: HistoryJob, onClick: () -> Unit) {
    val (icon, tint) = look(job.result)
    val detail = listOfNotNull(
        job.result.label,
        Format.duration(job.printDuration).takeIf { job.result != JobResult.InProgress && job.printDuration >= 30 },
        Format.metres(job.filamentUsed).takeIf { job.result != JobResult.InProgress && job.filamentUsed >= 50 },
        remember(job.startTime) { Dates.day(job.startTime) },
    )
    ListRow(Format.fileTitle(job.file), detail = detail.joinToString(" \u00B7 "), icon = icon, iconTint = tint, onClick = onClick)
}

/** The word next to it says the same, so the color is never needed to tell outcomes apart. */
internal fun look(result: JobResult): Pair<ImageVector, Color> = when (result) {
    JobResult.InProgress -> Glyphs.Print to Ink.Silver
    JobResult.Completed -> Glyphs.Check to Ink.Green
    JobResult.Cancelled -> Glyphs.Close to Ink.Dim
    JobResult.Failed, JobResult.Interrupted -> Glyphs.Warning to Ink.Red
    JobResult.Unknown -> Glyphs.Info to Ink.Dim
}
