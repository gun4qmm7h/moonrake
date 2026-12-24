package app.moonrake.ui.macros

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.snapshots.SnapshotStateMap
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import app.moonrake.core.control.Gcode
import app.moonrake.core.control.UnsafeInput
import app.moonrake.core.macros.Effect
import app.moonrake.core.macros.Macro
import app.moonrake.core.model.PrintState
import app.moonrake.core.model.Status
import app.moonrake.ui.Ui
import app.moonrake.ui.parts.Ask
import app.moonrake.ui.parts.Field
import app.moonrake.ui.parts.Pill
import app.moonrake.ui.parts.PillButton
import app.moonrake.ui.parts.Sheet
import app.moonrake.ui.parts.ToggleRow
import app.moonrake.ui.theme.Glyphs
import app.moonrake.ui.theme.Ink
import app.moonrake.ui.theme.Type

/** One macro: its parameters, what running it means right now, and the button for that. A tap in the list never runs one. */
@Composable
fun MacroSheet(ui: Ui, macro: Macro, values: SnapshotStateMap<String, String>, status: Status, onClose: () -> Unit) {
    val settings by ui.settings()
    val pending by ui.pending()
    var refused: String? = null
    val line = try { Gcode.macro(macro.name, values, macro.params) } catch (e: UnsafeInput) { refused = e.message; null }

    Sheet(macro.name, onClose, macro.description) {
        macro.params.forEachIndexed { i, p ->
            val numeric = p.default?.toDoubleOrNull() != null
            Field(
                values[p.name].orEmpty(), { values[p.name] = it }, p.name, placeholder = p.default?.let { "Default $it" } ?: "Not set",
                keyboard = KeyboardOptions(autoCorrectEnabled = false, keyboardType = if (numeric) KeyboardType.Decimal else KeyboardType.Text, imeAction = if (i < macro.params.lastIndex) ImeAction.Next else ImeAction.Done),
            )
        }
        if (macro.params.isNotEmpty()) Text(line ?: refused.orEmpty(), style = if (line != null) Type.Mono.copy(color = Ink.Dim) else Type.Small.copy(color = Ink.Red))
        ToggleRow("Favorite", macro.isIn(settings.favorites), { on -> ui.model.store.update { s -> s.copy(favorites = s.favorites.filterNot { it.equals(macro.name, true) }.toSet() + if (on) setOf(macro.name) else emptySet()) } })
        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
            when {
                status.print.state == PrintState.Printing -> Hint(Glyphs.Warning, "This would run in the middle of the print.")
                status.print.state == PrintState.Paused -> Hint(Glyphs.Warning, "This would run while the print is paused.")
                status.busy -> Hint(Glyphs.Info, "This runs once the printer is no longer busy.")
            }
            if (macro.unread) Hint(Glyphs.Warning, "Moonrake failed to read this macro. It may move the printer or heat it up.")
            if (Effect.Moves in macro.effects) Hint(Glyphs.Move, "Moves the printer. Keep your hands clear.")
            if (Effect.Heats in macro.effects) Hint(Glyphs.Heat, "Heats up.")
        }
        PillButton("Run", { run(ui, macro, values.toMap(), status.print.state, onClose) }, Modifier.fillMaxWidth(), Pill.Primary, Glyphs.Play, enabled = line != null, busy = running(macro) in pending)
    }
}

@Composable
private fun Hint(icon: ImageVector, text: String) = Row(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
    Icon(icon, null, Modifier.size(20.dp), tint = Ink.Amber)
    Text(text, style = Type.Label)
}

private fun run(ui: Ui, macro: Macro, values: Map<String, String>, print: PrintState, onClose: () -> Unit) {
    fun go() {
        onClose()
        ui.act(running(macro), { if (it.ok) ui.say("${macro.name} is done") }) { ui.model.controls.runMacro(macro, values) }
    }
    when (print) {
        PrintState.Printing -> ui.ask(Ask("Run it during the print?", "${macro.name} runs in the middle of the print and can spoil it.", "Run", danger = true) { go() })
        PrintState.Paused -> ui.ask(Ask("Run it during the pause?", "${macro.name} runs while the print is paused. Make sure that it leaves the print alone.", "Run") { go() })
        else -> go()
    }
}
