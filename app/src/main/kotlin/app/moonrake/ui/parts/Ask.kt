package app.moonrake.ui.parts

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import app.moonrake.core.text.Format
import app.moonrake.ui.Ui
import app.moonrake.ui.theme.Ink
import app.moonrake.ui.theme.Type

/** A question before something that moves, heats, destroys or interrupts. */
class Ask(
    val title: String,
    /** What will happen, in one or two sentences. */
    val text: String,
    /** The button that goes ahead. Names the action, never "OK" or "Yes". */
    val yes: String,
    val danger: Boolean = false,
    val no: String = "Back",
    val onYes: () -> Unit,
)

@Composable
fun AskDialog(ui: Ui) {
    val a = ui.asking ?: return
    Dialog(onDismissRequest = ui::answered) {
        Column(
            Modifier.widthIn(max = 380.dp).fillMaxWidth().clip(RoundedCornerShape(28.dp)).background(Ink.Surface).verticalScroll(rememberScrollState()).padding(24.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Text(a.title, Modifier.semantics { heading() }, style = Type.Heading)
            Text(a.text, style = Type.Body, color = Ink.Dim)
            Row(Modifier.fillMaxWidth().padding(top = 12.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                PillButton(a.no, ui::answered, Modifier.weight(1f), height = 54.dp)
                PillButton(a.yes, { ui.answered(); a.onYes() }, Modifier.weight(1.4f), kind = if (a.danger) Pill.Danger else Pill.Primary, height = 54.dp)
            }
        }
    }
}

/** Questions that more than one screen asks. */
object Asks {
    fun stop(ui: Ui) = Ask(
        "Emergency stop?", "Klipper halts at once. Motors and heaters switch off, a running print is lost, and Klipper has to be restarted.",
        "Stop now", danger = true,
    ) { ui.act("stop") { ui.model.controls.emergencyStop() } }

    fun startPrint(ui: Ui, path: String, then: () -> Unit = {}) = Ask(
        "Start printing?", "${Format.fileTitle(path)} starts right away. The printer heats up and moves, so make sure the bed is empty.", "Start",
    ) { ui.act("start", { if (it.ok) then() }) { ui.model.controls.startPrint(path) } }

    fun home(ui: Ui, axes: String = "") = Ask(
        if (axes.isEmpty()) "Home all axes?" else "Home ${axes.uppercase()}?", "The printer moves right away. Keep your hands clear and make sure nothing is in the way.", "Home",
    ) { ui.act("home") { ui.model.controls.home(axes) } }
}
