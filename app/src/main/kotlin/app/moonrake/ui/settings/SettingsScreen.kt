package app.moonrake.ui.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import app.moonrake.BuildConfig
import app.moonrake.R
import app.moonrake.core.net.Endpoint
import app.moonrake.ui.Ui
import app.moonrake.ui.parts.Access
import app.moonrake.ui.parts.Field
import app.moonrake.ui.parts.GroupTitle
import app.moonrake.ui.parts.ListRow
import app.moonrake.ui.parts.Pill
import app.moonrake.ui.parts.PillButton
import app.moonrake.ui.parts.Screen
import app.moonrake.ui.parts.Sheet
import app.moonrake.ui.parts.ToggleRow
import app.moonrake.ui.parts.hasAccess
import app.moonrake.ui.parts.rememberRequest
import app.moonrake.ui.theme.Glyphs
import app.moonrake.ui.theme.Ink
import app.moonrake.ui.theme.Type

private enum class Edit { Address, Key, Font, Obico }

/** Printer address, API key and alerts. */
@Composable
fun SettingsScreen(ui: Ui) {
    val s by ui.settings()
    val resources = LocalResources.current
    val graph = ui.model.graph
    var edit by remember { mutableStateOf<Edit?>(null) }
    var hasKey by remember { mutableStateOf(graph.vault.present) }
    val allowed = hasAccess(Access.Notifications)
    fun change(f: (app.moonrake.data.Settings) -> app.moonrake.data.Settings) = graph.settings.update(f)
    // Also stored after a "no": the row below then says what is in the way.
    val turnOn = rememberRequest(Access.Notifications, orSettings = true) { change { it.copy(alerts = true) } }
    val allowNetwork = rememberRequest(Access.LocalNetwork, orSettings = true) { ui.model.session.retryNow() }

    Screen(ui, "Settings", page = true) {
        GroupTitle("Printer")
        ListRow("Address", detail = s.endpoint?.label, icon = Glyphs.Settings, onClick = { edit = Edit.Address })
        ListRow("API key", detail = if (hasKey) "Stored on this phone" else "None. Most home networks do not need one.", icon = Glyphs.Lock, onClick = { edit = Edit.Key })
        if (!hasAccess(Access.LocalNetwork)) {
            ListRow("Local network access is off", detail = "Android may block the way to the printer. Tap to allow it.", icon = Glyphs.Warning, iconTint = Ink.Amber, onClick = allowNetwork)
        }

        GroupTitle("Alerts")
        val on = s.alerts && allowed
        ToggleRow("Notify me about prints", on, { if (it) turnOn() else change { c -> c.copy(alerts = false) } }, detail = "Watches the printer only while something is printing")
        if (s.alerts && !allowed) {
            ListRow("Notifications are blocked", detail = "Android does not let Moonrake show any. Tap to allow them.", icon = Glyphs.Warning, iconTint = Ink.Amber, onClick = turnOn)
        }
        ToggleRow("Finished", s.alertFinished, { v -> change { it.copy(alertFinished = v) } }, enabled = on)
        ToggleRow("Paused or out of filament", s.alertAttention, { v -> change { it.copy(alertAttention = v) } }, enabled = on)
        ToggleRow("Failed, cancelled or Klipper stopped", s.alertFailed, { v -> change { it.copy(alertFailed = v) } }, enabled = on)
        ToggleRow(
            "Look for prints started elsewhere", s.backgroundCheck, { v -> change { it.copy(backgroundCheck = v) } }, enabled = on,
            detail = "Checks about every 15 minutes, less often while the phone sleeps. Without this, open Moonrake once after starting a print from Mainsail or a slicer.",
        )

        ToggleRow(
            "Possible failure (Obico)", s.obicoAlerts, { v -> change { it.copy(obicoAlerts = v) } }, enabled = on && s.obico.isNotBlank(),
            detail = "A warning with a picture when Obico thinks a print is going wrong. It never pauses by itself.",
        )
        ListRow("Obico relay", detail = s.obico.ifBlank { "Not set up" }, icon = Glyphs.Settings, onClick = { edit = Edit.Obico })
        GroupTitle("About")
        ListRow("Moonrake ${BuildConfig.VERSION_NAME}", detail = "Free software under the GPL, version 3 or later. No account, no tracking. It talks to your printer and nothing else.", icon = Glyphs.MoonRake)
        ListRow("Figtree typeface", detail = "SIL Open Font License 1.1", icon = Glyphs.File, onClick = { edit = Edit.Font })
    }

    when (edit) {
        Edit.Address -> AddressSheet(s.endpoint?.label.orEmpty(), { edit = null }) { graph.use(it) }
        Edit.Key -> KeySheet(hasKey, { edit = null }) { key ->
            if (!graph.useKey(key)) ui.say("The key could not be stored safely, so it was not saved.")
            hasKey = graph.vault.present
        }
        Edit.Font -> Sheet("Figtree", { edit = null }) {
            Text(remember { resources.openRawResource(R.raw.figtree_ofl).use { it.readBytes().toString(Charsets.UTF_8) } }, style = Type.Small)
        }
        Edit.Obico -> ObicoSheet(s.obico, { edit = null }) { address -> change { it.copy(obico = address) } }
        null -> Unit
    }
}

@Composable
private fun AddressSheet(now: String, close: () -> Unit, save: (Endpoint) -> Unit) = Sheet("Printer address", close) {
    var text by remember { mutableStateOf(now) }
    var error by remember { mutableStateOf<String?>(null) }
    fun done() {
        val e = Endpoint.parse(text)
        if (e == null) error = BAD_ADDRESS else { save(e); close() }
    }
    AddressField(text, { text = it; error = null }, error, ::done)
    Text("An address at home, or a Tailscale address or name to reach the printer from anywhere. The port is ${Endpoint.DEFAULT_PORT} unless you add another.", style = Type.Label)
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        PillButton("Back", close, Modifier.weight(1f))
        PillButton("Save", ::done, Modifier.weight(1.4f), Pill.Primary)
    }
}

@Composable
private fun ObicoSheet(now: String, close: () -> Unit, save: (String) -> Unit) = Sheet("Obico relay", close) {
    var text by remember { mutableStateOf(now) }
    var error by remember { mutableStateOf<String?>(null) }
    fun done() {
        val address = text.trim()
        if (address.isNotEmpty() && Endpoint.parse(address) == null) error = BAD_ADDRESS else { save(address); close() }
    }
    AddressField(text, { text = it; error = null }, error, ::done)
    Text("The Moonrake relay beside your Obico server, with its port, such as 192.168.1.30:3335. Empty turns it off.", style = Type.Label)
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        PillButton("Back", close, Modifier.weight(1f))
        PillButton("Save", ::done, Modifier.weight(1.4f), Pill.Primary)
    }
}

internal const val BAD_ADDRESS = "This is not an address. Try something like 192.168.1.20 or printer.local:7125."

@Composable
internal fun AddressField(text: String, onChange: (String) -> Unit, error: String?, done: () -> Unit) = Field(
    text, onChange, "Address", placeholder = "192.168.1.20", error = error,
    keyboard = KeyboardOptions(capitalization = KeyboardCapitalization.None, autoCorrectEnabled = false, keyboardType = KeyboardType.Uri, imeAction = ImeAction.Done),
    actions = KeyboardActions(onDone = { done() }),
)

@Composable
internal fun KeyField(text: String, onChange: (String) -> Unit, done: () -> Unit) = Field(
    text, onChange, "API key", placeholder = "32 characters",
    keyboard = KeyboardOptions(capitalization = KeyboardCapitalization.None, autoCorrectEnabled = false, keyboardType = KeyboardType.Password, imeAction = ImeAction.Done),
    actions = KeyboardActions(onDone = { done() }), visual = PasswordVisualTransformation(),
)

@Composable
private fun KeySheet(present: Boolean, close: () -> Unit, save: (String?) -> Unit) = Sheet("API key", close) {
    var text by remember { mutableStateOf("") }
    fun done() { if (text.isNotBlank()) save(text); close() }
    KeyField(text, { text = it }, ::done)
    Text(
        "Only needed if Moonraker does not trust this phone's address. It is kept encrypted on this phone and left out of backups. " +
            "Moonraker itself uses plain HTTP, so at home the key crosses your network unencrypted.",
        style = Type.Label,
    )
    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        PillButton("Save", ::done, Modifier.fillMaxWidth(), Pill.Primary, enabled = text.isNotBlank())
        if (present) PillButton("Remove the stored key", { save(null); close() }, Modifier.fillMaxWidth())
    }
}
