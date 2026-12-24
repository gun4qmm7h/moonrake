package app.moonrake.ui.files

import android.text.format.DateFormat
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import app.moonrake.core.control.Act
import app.moonrake.core.control.Gcode
import app.moonrake.core.control.UnsafeInput
import app.moonrake.core.files.FileMeta
import app.moonrake.core.session.SessionState
import app.moonrake.core.text.Dates
import app.moonrake.core.text.Format
import app.moonrake.ui.Tab
import app.moonrake.ui.Ui
import app.moonrake.ui.parts.Ask
import app.moonrake.ui.parts.Asks
import app.moonrake.ui.parts.FactRow
import app.moonrake.ui.parts.Pill
import app.moonrake.ui.parts.PillButton
import app.moonrake.ui.parts.Sheet
import app.moonrake.ui.theme.Glyphs
import app.moonrake.ui.theme.Type

/** What is known about one file, with the buttons to print and to delete it. */
@Composable
fun FileSheet(ui: Ui, listed: FileMeta, onClose: () -> Unit) {
    val model = ui.model.files
    val state by ui.state()
    val pending by ui.pending()
    var file by remember(listed) { mutableStateOf(listed) }
    var complete by remember(listed) { mutableStateOf(false) }
    LaunchedEffect(listed) { file = model.details(listed); complete = true }
    val clock24 = DateFormat.is24HourFormat(LocalContext.current)

    Sheet(Format.fileTitle(file.path), onClose, file.folder.ifEmpty { null }) {
        if (file.thumbnails.isNotEmpty()) Preview(model, file, 200.dp, Modifier.align(Alignment.CenterHorizontally), "Preview")
        Column { for ((name, value) in facts(file, clock24)) FactRow(name, value) }
        if (complete && file.slicer == null && file.estimatedTime == null) Text("The slicer left no details in this file, so its print time is not known.", style = Type.Small)

        val printing = state.status?.print?.let { it.state.active && it.filename == file.path } == true
        val problem = if (printing) "This file is being printed" else startProblem(ui, state, file.path)
        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
            if (problem != null) Text(problem, style = Type.Small)
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
                PillButton("Print", { startPrint(ui, file.path) }, Modifier.weight(1.6f), Pill.Primary, Glyphs.Play, enabled = problem == null, busy = "start" in pending)
                PillButton("Preview", { ui.model.gcode.pick(file.path); ui.nav.show(Tab.Gcode) }, Modifier.weight(1.3f), enabled = state.online, inset = 8.dp)
                PillButton("Delete", { ui.ask(delete(ui, file.path)) }, Modifier.weight(1.2f), enabled = !printing && state.online, busy = deleting(file.path) in pending, inset = 8.dp)
            }
        }
    }
}

/** Why this file cannot be printed at the moment, or null when it can. */
fun startProblem(ui: Ui, state: SessionState, path: String): String? = when {
    !state.online -> "Not connected to the printer"
    !state.live -> "Klipper is not ready"
    else -> ui.model.controls.block(Act.StartPrint) ?: try { Gcode.filePath(path); null } catch (e: UnsafeInput) { e.message }
}

/** Asks first, and then shows the print. */
fun startPrint(ui: Ui, path: String) = ui.ask(Asks.startPrint(ui, path) { ui.nav.show(Tab.Print) })

private fun deleting(path: String) = "delete $path"

private fun delete(ui: Ui, path: String) = Ask("Delete this file?", "$path is removed from the printer for good.", "Delete", danger = true, no = "Keep") {
    ui.act(deleting(path), { ui.model.files.again() }) { ui.model.controls.deleteFile(path) }
}

private fun facts(f: FileMeta, clock24: Boolean): List<Pair<String, String>> {
    val filament = listOfNotNull(f.filamentTotal?.let { Format.metres(it) }, f.filamentWeight?.let { "${Format.fixed(it, 0)} g" }, f.filamentType?.split(';')?.distinct()?.joinToString("/"))
    val heat = listOfNotNull(f.nozzleTemp?.let { "Nozzle ${Format.degrees(it)}" }, f.bedTemp?.let { "bed ${Format.degrees(it)}" })
    return listOfNotNull(
        f.estimatedTime?.let { "Print time" to Format.duration(it) },
        filament.takeIf { it.isNotEmpty() }?.let { "Filament" to it.joinToString(", ") },
        f.layerHeight?.let { "Layer height" to "${Format.fixed(it, 2)} mm" },
        f.objectHeight?.let { "Height" to "${Format.fixed(it, 1)} mm" },
        heat.takeIf { it.isNotEmpty() }?.let { "Heating" to Format.sentence(it.joinToString(", ")) },
        "Size" to Format.bytes(f.size),
        Dates.moment(f.modified, clock24)?.let { "Added" to it },
        f.lastPrinted?.let { Dates.moment(it, clock24) }?.let { "Last printed" to it },
        f.slicer?.let { "Slicer" to it },
    )
}
