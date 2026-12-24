package app.moonrake.ui.history

import android.text.format.DateFormat
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import app.moonrake.core.files.HistoryJob
import app.moonrake.core.files.JobResult
import app.moonrake.core.text.Dates
import app.moonrake.core.text.Format
import app.moonrake.ui.Ui
import app.moonrake.ui.files.Preview
import app.moonrake.ui.files.startPrint
import app.moonrake.ui.files.startProblem
import app.moonrake.ui.parts.FactRow
import app.moonrake.ui.parts.Pill
import app.moonrake.ui.parts.PillButton
import app.moonrake.ui.parts.Sheet
import app.moonrake.ui.theme.Glyphs
import app.moonrake.ui.theme.Type

/** One past print, with a button to print the same file again while it is still there. */
@Composable
fun JobSheet(ui: Ui, job: HistoryJob, onClose: () -> Unit) {
    val state by ui.state()
    val pending by ui.pending()
    val clock24 = DateFormat.is24HourFormat(LocalContext.current)

    Sheet(Format.fileTitle(job.file), onClose, job.file.substringBeforeLast('/', "").ifEmpty { null }) {
        // The pictures go with the file.
        val meta = job.meta?.takeIf { job.exists && it.thumbnails.isNotEmpty() }
        if (meta != null) Preview(ui.model.files, meta, 200.dp, Modifier.align(Alignment.CenterHorizontally), "Preview")
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
            val (icon, tint) = look(job.result)
            Icon(icon, null, Modifier.size(24.dp), tint = tint)
            Column {
                Text(job.result.label, style = Type.Row)
                reason(job.result)?.let { Text(it, style = Type.Small) }
            }
        }
        Column { for ((name, value) in facts(job, clock24)) FactRow(name, value) }

        if (job.result == JobResult.InProgress) return@Sheet
        if (!job.exists) {
            // Moonraker compares the dates too, so a newer file of the same name does not count.
            Text("This file has been deleted or replaced since, so the print cannot be repeated.", style = Type.Small)
        } else {
            val problem = startProblem(ui, state, job.file)
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                if (problem != null) Text(problem, style = Type.Small)
                PillButton("Print again", { startPrint(ui, job.file) }, Modifier.fillMaxWidth(), Pill.Primary, Glyphs.Play, enabled = problem == null, busy = "start" in pending)
            }
        }
    }
}

private fun reason(result: JobResult): String? = when (result) {
    JobResult.Failed -> "Klipper reported an error and gave up."
    JobResult.Interrupted -> "Klipper or the printer's computer went away during the print."
    else -> null
}

private fun facts(job: HistoryJob, clock24: Boolean): List<Pair<String, String>> {
    val over = job.result != JobResult.InProgress
    return listOfNotNull(
        Dates.moment(job.startTime, clock24)?.let { "Started" to it },
        job.endTime?.takeIf { over }?.let { Dates.moment(it, clock24) }?.let { "Ended" to it },
        ("Print time" to Format.duration(job.printDuration)).takeIf { over },
        ("Total time" to Format.duration(job.totalDuration)).takeIf { over && job.totalDuration > 0 },
        job.meta?.estimatedTime?.let { "Slicer's estimate" to Format.duration(it) },
        ("Filament" to Format.metres(job.filamentUsed)).takeIf { over },
    )
}
