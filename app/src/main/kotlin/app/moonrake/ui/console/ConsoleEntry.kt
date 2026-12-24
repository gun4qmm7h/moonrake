package app.moonrake.ui.console

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.moonrake.core.console.Completion
import app.moonrake.core.console.Suggestion
import app.moonrake.core.control.Commands
import app.moonrake.core.model.PrinterInfo
import app.moonrake.ui.Ui
import app.moonrake.ui.parts.Field
import app.moonrake.ui.parts.Hairline
import app.moonrake.ui.parts.IconTap
import app.moonrake.ui.theme.Glyphs
import app.moonrake.ui.theme.Ink
import app.moonrake.ui.theme.Type

/** The field for commands, with earlier ones and the printer's own list as suggestions. Tapping a suggestion never sends it. */
@Composable
internal fun ConsoleEntry(ui: Ui, online: Boolean, info: PrinterInfo?, recent: List<String>, onSent: () -> Unit) {
    val model = ui.model.console
    val draft = model.draft
    var focused by remember { mutableStateOf(false) }
    var earlier by rememberSaveable { mutableStateOf(false) }
    // The stop works without the connection as well.
    val ready = draft.text.isNotBlank() && (online || Commands.isEmergencyStop(draft.text))
    fun send() { if (ready) submit(ui) { earlier = false; onSent() } }

    // Completing makes sense only at the end of the line.
    val typing = focused && draft.text.isNotBlank() && draft.selection.min == draft.text.length
    val offers = remember(earlier, typing, draft.text, info, recent) {
        if (earlier) recent.map { Suggestion(it, it, recent = true) } else if (typing) Completion.of(draft.text, info, recent) else emptyList()
    }
    Column {
        // The field gets its room first. On a phone lying on its side, the keyboard leaves little more than that.
        if (offers.isNotEmpty()) key(earlier, draft.text) { Offers(offers, Modifier.weight(1f, fill = false)) { model.fill(it.line); earlier = false } }
        Field(
            draft, { if (it.text != draft.text) earlier = false; model.draft = it }, "Command",
            Modifier.padding(top = 8.dp, bottom = 8.dp).onFocusChanged { focused = it.hasFocus }, placeholder = "Command", style = Type.Mono.copy(fontSize = Type.Body.fontSize, lineHeight = Type.Body.lineHeight),
            keyboard = KeyboardOptions(autoCorrectEnabled = false, imeAction = ImeAction.Send), actions = KeyboardActions { send() },
        ) {
            Row {
                IconTap(
                    Glyphs.History, "Earlier commands", { earlier = !earlier }, Modifier.semantics { stateDescription = if (earlier) "Shown" else "Hidden" },
                    tint = if (earlier) Ink.Text else Ink.Dim, size = 22.dp, enabled = recent.isNotEmpty(),
                )
                IconTap(Glyphs.Send, "Send", ::send, tint = Ink.Silver, enabled = ready)
            }
        }
    }
}

/** The best match is at the bottom, next to the field. */
@Composable
private fun Offers(offers: List<Suggestion>, modifier: Modifier, onPick: (Suggestion) -> Unit) {
    Hairline()
    LazyColumn(modifier.fillMaxWidth().heightIn(max = 232.dp), rememberLazyListState(), contentPadding = PaddingValues(vertical = 4.dp), reverseLayout = true) {
        items(offers) { o ->
            Row(
                Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).clickable(role = Role.Button) { onPick(o) }.heightIn(min = 48.dp).padding(vertical = 5.dp),
                horizontalArrangement = Arrangement.spacedBy(MARK_GAP), verticalAlignment = Alignment.CenterVertically,
            ) {
                Mark(if (o.recent) Glyphs.History else null, if (o.recent) "Sent before" else null)
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(1.dp)) {
                    Text(o.label, style = Type.Mono, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    if (o.help != null) Text(o.help.orEmpty(), style = Type.Small, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            }
        }
    }
}
