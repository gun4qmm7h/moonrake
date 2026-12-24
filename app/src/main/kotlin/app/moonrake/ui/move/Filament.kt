package app.moonrake.ui.move

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import app.moonrake.core.control.Act
import app.moonrake.core.control.Rules
import app.moonrake.core.macros.FilamentMacros
import app.moonrake.core.macros.Macro
import app.moonrake.core.model.PrintState
import app.moonrake.core.model.PrinterInfo
import app.moonrake.core.model.Status
import app.moonrake.core.session.SessionState
import app.moonrake.core.text.Format
import app.moonrake.ui.Ui
import app.moonrake.ui.parts.Amount
import app.moonrake.ui.parts.Choice
import app.moonrake.ui.parts.GroupTitle
import app.moonrake.ui.parts.ListRow
import app.moonrake.ui.parts.Pill
import app.moonrake.ui.parts.PillButton
import app.moonrake.ui.parts.Sheet
import app.moonrake.ui.print.Panel
import app.moonrake.ui.print.Panels
import app.moonrake.ui.theme.Glyphs
import app.moonrake.ui.theme.Ink
import app.moonrake.ui.theme.Type
import kotlin.math.roundToInt

/** How much filament one tap moves, in millimetres. */
private val LENGTHS = listOf(5, 10, 25, 50)

/** Millimetres per second. Slow enough for any hotend to melt it. */
private const val FEED = 3.0

@Composable
internal fun ColumnScope.Filament(ui: Ui, state: SessionState, status: Status, info: PrinterInfo, left: Int) {
    if (!info.hasExtruder) return
    val c = ui.model.controls
    val pending by ui.pending()
    val blocked = c.block(Act.Extrude)
    val lengths = remember(info.maxExtrudeDistance) { LENGTHS.filter { it <= info.maxExtrudeDistance }.ifEmpty { listOf(info.maxExtrudeDistance.toInt()) } }
    var picked by remember { mutableIntStateOf(10) }
    val length = if (picked in lengths) picked else lengths.last()
    var heating by remember { mutableStateOf(false) }
    var running by remember { mutableStateOf<Macro?>(null) }
    fun move(mm: Int) = if (left > 0) ui.act(null) { c.extrude(mm.toDouble(), FEED) } else ui.ask(unlock(ui, status))

    Row(verticalAlignment = Alignment.Bottom) {
        GroupTitle("Filament", Modifier.weight(1f))
        if (left > 0) Text("Unlocked for $left s", Modifier.padding(bottom = 6.dp), style = Type.Small, color = if (left <= 10) Ink.Amber else Ink.Dim)
    }
    Nozzle(status, info) { heating = true }
    Choice(lengths, length, { picked = it }, { "$it mm" }, enabled = blocked == null)
    Row(Modifier.fillMaxWidth().padding(top = 8.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        PillButton("Retract", { move(-length) }, Modifier.weight(1f), icon = Glyphs.Up, enabled = blocked == null)
        PillButton("Extrude", { move(length) }, Modifier.weight(1f), icon = Glyphs.Down, enabled = blocked == null)
    }
    val macros = remember(info) { FilamentMacros.of(info) }
    val macroBlocked = c.block(Act.Filament)
    if (macros.load != null || macros.unload != null) Row(Modifier.fillMaxWidth().padding(top = 10.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        for ((text, macro) in listOf("Unload" to macros.unload, "Load" to macros.load)) if (macro != null) {
            val busy = key(macro) in pending
            PillButton(if (busy) "${text}ing" else text, { running = macro }, Modifier.weight(1f), icon = Glyphs.Filament, enabled = macroBlocked == null || busy, busy = busy)
        }
    }
    if (status.print.state == PrintState.Printing) Text("Pause the print to change filament.", Modifier.fillMaxWidth().padding(top = 10.dp), style = Type.Label, textAlign = TextAlign.Center)

    if (heating) Panels(ui, Panel.Nozzle, state, status, info) { heating = false }
    running?.let { MacroSheet(ui, it, it == macros.load, status, info, macroBlocked) { running = null } }
}

private fun key(macro: Macro) = "macro ${macro.name}"

/** How hot the nozzle is, whether that is enough, and the way to change it. */
@Composable
private fun Nozzle(status: Status, info: PrinterInfo, onClick: () -> Unit) {
    val target = status.nozzle?.target ?: 0.0
    val least = Format.degrees(info.minExtrudeTemp)
    ListRow(
        "Nozzle ${Format.degrees(status.nozzle?.temperature)}",
        detail = when {
            Rules.hotEnough(status, info) -> if (target > 0) "Set to ${Format.degrees(target)}" else "Heater is off"
            target >= info.minExtrudeTemp -> "Warming up to ${Format.degrees(target)}"
            else -> "Too cold. Filament moves from $least on."
        },
        icon = Glyphs.Heat, onClick = onClick, trailing = { Icon(Glyphs.Next, null, Modifier.size(20.dp), tint = Ink.Dim) },
    )
}

/** Runs one of the printer's own macros. They heat and feed by themselves, so this asks once and does not need the lock. */
@Composable
private fun MacroSheet(ui: Ui, macro: Macro, load: Boolean, status: Status, info: PrinterInfo, blocked: String?, close: () -> Unit) = Sheet(if (load) "Load filament" else "Unload filament", close) {
    val heat = FilamentMacros.heat(macro)
    val top = info.nozzleMax?.toInt()
    val target = status.nozzle?.target ?: 0.0
    val range = if (heat != null && top != null && top > info.minExtrudeTemp) info.minExtrudeTemp.toInt()..top else null
    var degrees by remember { mutableIntStateOf((if (target >= info.minExtrudeTemp) target else heat?.default?.toDoubleOrNull() ?: 200.0).roundToInt()) }
    if (range != null) Amount(degrees.coerceIn(range), { degrees = it }, range, "Nozzle temperature", step = 5) { "$it\u00B0" }
    Text(
        "This runs the printer\u2019s ${macro.name} macro. " + (if (range != null) "The nozzle heats up first, then the filament moves by itself." else "The filament then moves by itself.") +
            if (range == null && !Rules.hotEnough(status, info)) " The nozzle is still cold. Heat it first if the macro does not do that." else "",
        style = Type.Label,
    )
    PillButton(if (load) "Load now" else "Unload now", {
        close()
        ui.act(key(macro), { if (it.ok) ui.say(if (load) "Filament is loaded." else "Filament is unloaded.") }) {
            ui.model.controls.filament(macro, if (range != null) mapOf(heat!!.name to "${degrees.coerceIn(range)}") else emptyMap())
        }
    }, Modifier.fillMaxWidth().padding(top = 4.dp), Pill.Primary, enabled = blocked == null)
    if (blocked != null) Text(blocked, Modifier.fillMaxWidth(), style = Type.Small, textAlign = TextAlign.Center)
}
