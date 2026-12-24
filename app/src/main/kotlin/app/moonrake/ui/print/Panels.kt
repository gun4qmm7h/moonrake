package app.moonrake.ui.print

import android.text.format.DateFormat
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import app.moonrake.core.control.Gcode
import app.moonrake.core.model.Heater
import app.moonrake.core.model.PrinterInfo
import app.moonrake.core.model.Status
import app.moonrake.core.session.Outcome
import app.moonrake.core.session.SessionState
import app.moonrake.core.text.Format
import app.moonrake.ui.Ui
import app.moonrake.ui.parts.Amount
import app.moonrake.ui.parts.Ask
import app.moonrake.ui.parts.FactRow
import app.moonrake.ui.parts.ListRow
import app.moonrake.ui.parts.Pill
import app.moonrake.ui.parts.PillButton
import app.moonrake.ui.parts.Sheet
import app.moonrake.ui.parts.TextTap
import app.moonrake.ui.theme.Glyphs
import app.moonrake.ui.theme.Type
import java.util.Date
import kotlin.math.roundToInt

/** Starting points for common filaments. Limited to what the printer's config allows. */
enum class Preset(val label: String, val nozzle: Int, val bed: Int) { Pla("PLA", 210, 60), Petg("PETG", 240, 80), Abs("ABS", 250, 100) }

@Composable
internal fun Panels(ui: Ui, panel: Panel, state: SessionState, status: Status, info: PrinterInfo, close: () -> Unit) {
    when (panel) {
        Panel.Nozzle -> HeaterSheet(ui, "Nozzle", status.toolhead.extruder, status.nozzle, info.nozzleMax, Preset.entries.map { it.label to it.nozzle }, status, info, close)
        Panel.Bed -> HeaterSheet(ui, "Bed", "heater_bed", status.bed, info.bedMax, Preset.entries.map { it.label to it.bed }, status, info, close)
        Panel.Preheat -> PreheatSheet(ui, status, info, close)
        Panel.Fan -> PercentSheet(
            ui, "Part cooling fan", null, status.fan, 0..100, 5, listOf(0, 50, 100), "fan", close,
        ) { ui.model.controls.setFan(it / 100.0) }
        Panel.Speed -> PercentSheet(
            ui, "Print speed", "In percent of what the slicer planned.", status.move.speedFactor, Gcode.SPEED_MIN..200, 5, listOf(50, 100, 150), "speed", close,
        ) { ui.model.controls.setSpeed(it) }
        Panel.Flow -> PercentSheet(
            ui, "Flow", "How much filament is pushed out, in percent.", status.move.extrudeFactor, Gcode.FLOW_MIN..Gcode.FLOW_MAX, 1, listOf(95, 100, 105), "flow", close,
        ) { ui.model.controls.setFlow(it) }
        Panel.ZOffset -> ZOffsetSheet(ui, status, close)
        Panel.Details -> DetailsSheet(state, status, close)
    }
}

@Composable
private fun HeaterSheet(
    ui: Ui, title: String, name: String, heater: Heater?, max: Double?, presets: List<Pair<String, Int>>, status: Status, info: PrinterInfo, close: () -> Unit,
) {
    val now = heater?.target ?: 0.0
    val top = max?.toInt()
    Sheet(title, close, "Now ${Format.degrees(heater?.temperature)}, " + if (now > 0) "set to ${Format.degrees(now)}" else "heater off") {
        if (top == null) return@Sheet Text("The printer did not report a limit for this heater, so it cannot be set from here.", style = Type.Label)
        val usable = presets.filter { it.second <= top }
        var value by remember { mutableIntStateOf(if (now > 0) now.roundToInt() else usable.firstOrNull()?.second ?: 0) }
        Amount(value, { value = it }, 0..top, title) { Format.degrees(it.toDouble()) }
        Quick(usable.map { "${it.first} ${it.second}\u00B0" to it.second }, value) { value = it }
        fun send(target: Int) = ui.act("heat") { ui.model.controls.setHeater(name, target.toDouble()) }
        // Ending the heat in the middle of a print ruins it, so that needs a second look.
        fun set(target: Int) {
            val nozzle = name != "heater_bed"
            val risky = status.print.state.active && if (nozzle) target < info.minExtrudeTemp else target < now - 20
            close()
            if (!risky) return send(target)
            ui.ask(
                Ask(
                    if (target == 0) "Turn the ${title.lowercase()} off during a print?" else "Set only ${Format.degrees(target.toDouble())} during a print?",
                    if (nozzle) "Below ${Format.degrees(info.minExtrudeTemp)} Klipper refuses to extrude, and the print fails." else "The part may come loose from the bed.",
                    if (target == 0) "Turn off" else "Set anyway", danger = true, no = "Keep",
                ) { send(target) },
            )
        }
        Row(Modifier.fillMaxWidth().padding(top = 4.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            PillButton("Turn off", { set(0) }, Modifier.weight(1f), enabled = now > 0)
            PillButton("Set to ${Format.degrees(value.toDouble())}", { set(value) }, Modifier.weight(1.5f), Pill.Primary, enabled = value.toDouble() != now)
        }
    }
}

@Composable
private fun Quick(options: List<Pair<String, Int>>, value: Int, onPick: (Int) -> Unit) = Row(Modifier.fillMaxWidth().height(IntrinsicSize.Min), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
    for ((label, v) in options) PillButton(label, { onPick(v) }, Modifier.weight(1f).fillMaxHeight(), height = 48.dp, inset = 8.dp, enabled = v != value)
}

@Composable
private fun PreheatSheet(ui: Ui, status: Status, info: PrinterInfo, close: () -> Unit) = Sheet("Preheat", close, "Warms up the nozzle and the bed right away") {
    val c = ui.model.controls
    Column {
        for (p in Preset.entries) {
            val nozzle = p.nozzle.takeIf { info.hasExtruder && it <= (info.nozzleMax ?: 0.0) }
            val bed = p.bed.takeIf { info.hasBed && it <= (info.bedMax ?: 0.0) }
            if (nozzle == null && bed == null) continue
            ListRow(p.label, detail = listOfNotNull(nozzle?.let { "Nozzle $it\u00B0" }, bed?.let { "Bed $it\u00B0" }).joinToString(", "), icon = Glyphs.Heat, onClick = {
                close()
                ui.act("heat") {
                    val first = if (nozzle != null) c.setHeater(status.toolhead.extruder, nozzle.toDouble()) else null
                    if (bed == null || first?.ok == false) first!! else c.setHeater("heater_bed", bed.toDouble())
                }
            })
        }
        val on = (status.nozzle?.target ?: 0.0) > 0 || (status.bed?.target ?: 0.0) > 0
        ListRow("Turn heaters off", icon = Glyphs.Power, enabled = on, onClick = {
            close()
            ui.act("heat") {
                val first = if (info.hasExtruder) c.setHeater(status.toolhead.extruder, 0.0) else null
                if (!info.hasBed || first?.ok == false) first!! else c.setHeater("heater_bed", 0.0)
            }
        })
    }
}

@Composable
private fun PercentSheet(
    ui: Ui, title: String, about: String?, current: Double?, range: IntRange, step: Int, quick: List<Int>, key: String, close: () -> Unit, send: suspend (Int) -> Outcome,
) {
    val now = ((current ?: 0.0) * 100).roundToInt()
    Sheet(title, close, about ?: "Now $now%") {
        var value by remember { mutableIntStateOf(now) }
        Amount(value, { value = it }, minOf(range.first, now)..maxOf(range.last, now), title, step = step) { "$it%" }
        Quick(quick.map { (if (it == 0) "Off" else "$it%") to it }, value) { value = it }
        PillButton(if (value == 0) "Turn off" else "Set to $value%", { close(); ui.act(key) { send(value) } }, Modifier.fillMaxWidth().padding(top = 4.dp), Pill.Primary, enabled = value != now)
    }
}

@Composable
private fun ZOffsetSheet(ui: Ui, status: Status, close: () -> Unit) = Sheet("Z offset", close, "Fine-tunes the first layer while it prints") {
    val z = status.move.zOffset ?: 0.0
    val c = ui.model.controls
    Text(Format.fixed(z, 3) + " mm", Modifier.fillMaxWidth(), style = Type.Figure, textAlign = TextAlign.Center)
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        for (step in listOf(-0.05, -0.01, 0.01, 0.05)) PillButton(Format.signed(step, 2), { ui.act(null) { c.adjustZ(step) } }, Modifier.weight(1f))
    }
    Text("Minus moves the nozzle closer to the bed, plus moves it away. Each tap applies at once. The offset is lost when Klipper restarts.", style = Type.Label)
    TextTap("Set back to 0", {
        close()
        ui.ask(Ask("Set the Z offset to 0?", "The nozzle ${if (z < 0) "moves up" else "moves down"} by ${Format.fixed(kotlin.math.abs(z), 3)} mm right away.", "Set to 0") { ui.act("z") { c.resetZ() } })
    }, enabled = kotlin.math.abs(z) > 0.0005)
}

@Composable
private fun DetailsSheet(state: SessionState, status: Status, close: () -> Unit) {
    val p = state.progress ?: return
    val job = state.job
    val stage = Stage.of(state)
    val context = LocalContext.current
    Sheet(Format.fileTitle(status.print.filename).ifEmpty { "Print" }, close) {
        Column {
            if (stage.active) {
                FactRow("Progress", "${Format.progress(p.fraction, false)}%")
                val left = p.remaining
                if (left != null && stage != Stage.Paused) {
                    FactRow("Time left", Format.duration(left))
                    FactRow("Done around", DateFormat.getTimeFormat(context).format(Date(System.currentTimeMillis() + (left * 1000).toLong())))
                }
            }
            FactRow("Printing time", Format.duration(status.print.printDuration))
            if (status.print.totalDuration - status.print.printDuration >= 60) FactRow("With heating and pauses", Format.duration(status.print.totalDuration))
            job?.estimatedTime?.let { FactRow("Slicer's estimate", Format.duration(it)) }
            if (stage.active) {
                p.layer?.let { l -> FactRow("Layer", if (p.layers != null) "$l of ${p.layers}" else "$l") }
                p.height?.let { h -> FactRow("Height", Format.fixed(h, 2) + (job?.objectHeight?.let { " of " + Format.fixed(it, 2) }.orEmpty()) + " mm") }
            }
            FactRow("Filament used", Format.metres(status.print.filamentUsed) + (job?.filamentTotal?.let { " of " + Format.metres(it) }.orEmpty()))
            for (s in status.sensors) if (s.enabled && s.detected != null) FactRow(if (status.sensors.size == 1) "Filament sensor" else "Sensor ${s.name}", if (s.detected == true) "Filament in place" else "No filament seen")
        }
        if (stage.active) Text("The time left starts from the slicer's estimate and moves over to the measured pace until the print is halfway.", style = Type.Small)
    }
}
