package app.moonrake.ui.setup

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import app.moonrake.BuildConfig
import app.moonrake.core.net.Endpoint
import app.moonrake.ui.Ui
import app.moonrake.ui.parts.Access
import app.moonrake.ui.parts.Pill
import app.moonrake.ui.parts.PillButton
import app.moonrake.ui.parts.Sheet
import app.moonrake.ui.parts.TextTap
import app.moonrake.ui.parts.rememberRequest
import app.moonrake.ui.settings.AddressField
import app.moonrake.ui.settings.BAD_ADDRESS
import app.moonrake.ui.settings.KeyField
import app.moonrake.ui.theme.Glyphs
import app.moonrake.ui.theme.Ink
import app.moonrake.ui.theme.Type

/** First start: where is the printer? Owner: lead. */
@Composable
fun SetupScreen(ui: Ui) {
    var text by rememberSaveable { mutableStateOf(BuildConfig.SUGGESTED_ADDRESS) }
    var key by remember { mutableStateOf("") }
    var withKey by rememberSaveable { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    // Whatever the answer, try. Without the permission the connection may fail, and the next screen says so.
    val connect = rememberRequest(Access.LocalNetwork) { Endpoint.parse(text)?.let { ui.model.graph.useKey(key); ui.model.graph.use(it) } }
    fun go() { if (Endpoint.parse(text) == null) error = BAD_ADDRESS else connect() }

    Box(Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.safeDrawing), contentAlignment = Alignment.Center) {
        Column(Modifier.widthIn(max = 420.dp).verticalScroll(rememberScrollState()).padding(horizontal = 24.dp, vertical = 32.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
            Icon(Glyphs.MoonRake, null, Modifier.size(88.dp).align(Alignment.CenterHorizontally), tint = Ink.Silver)
            Text("Moonrake", Modifier.fillMaxWidth().semantics { heading() }, style = Type.Figure, textAlign = TextAlign.Center)
            Text("Where is your printer? Enter the address of Moonraker, the same one you use for Mainsail or Fluidd.", Modifier.fillMaxWidth().padding(bottom = 12.dp), style = Type.Label, textAlign = TextAlign.Center)
            AddressField(text, { text = it; error = null }, error, ::go)
            if (withKey) KeyField(key, { key = it }, ::go)
            PillButton("Connect", ::go, Modifier.fillMaxWidth().padding(top = 8.dp), Pill.Primary)
            if (!withKey) TextTap("Add an API key", { withKey = true }, Modifier.align(Alignment.CenterHorizontally), color = Ink.Dim)
        }
    }
}

/** Offered once, after the first successful connection. */
@Composable
fun AlertsOffer(ui: Ui) {
    val s by ui.settings()
    val state by ui.state()
    if (s.alertsOffered || !state.live) return
    fun close(on: Boolean) = ui.model.store.update { it.copy(alertsOffered = true, alerts = on) }
    val ask = rememberRequest(Access.Notifications) { close(it) }
    Sheet("Alerts", { close(false) }) {
        Text("Moonrake can tell you when a print finishes, pauses, runs out of filament or fails.", style = Type.Body, color = Ink.Dim)
        Text("It watches the printer only while something is printing. Otherwise nothing runs in the background.", style = Type.Body, color = Ink.Dim)
        Column(Modifier.padding(top = 8.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            PillButton("Turn on alerts", ask, Modifier.fillMaxWidth(), Pill.Primary, Glyphs.Bell)
            PillButton("Not now", { close(false) }, Modifier.fillMaxWidth())
        }
    }
}
