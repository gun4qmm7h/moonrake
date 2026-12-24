package app.moonrake.ui.console

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.moonrake.core.alerts.KlippyState
import app.moonrake.core.console.ConsoleLine
import app.moonrake.core.console.ConsoleState
import app.moonrake.core.rpc.LinkError
import app.moonrake.core.session.Link
import app.moonrake.core.session.SessionState
import app.moonrake.ui.Ui
import app.moonrake.ui.parts.IconTap
import app.moonrake.ui.parts.LinkNotice
import app.moonrake.ui.parts.LinkText
import app.moonrake.ui.parts.Loading
import app.moonrake.ui.parts.Notice
import app.moonrake.ui.parts.PillButton
import app.moonrake.ui.parts.Screen
import app.moonrake.ui.parts.Sheet
import app.moonrake.ui.parts.TextTap
import app.moonrake.ui.parts.ToggleRow
import app.moonrake.ui.parts.Trouble
import app.moonrake.ui.parts.WhileShown
import app.moonrake.ui.parts.blockedByAndroid
import app.moonrake.ui.parts.retrySeconds
import app.moonrake.ui.theme.Glyphs
import app.moonrake.ui.theme.Ink
import app.moonrake.ui.theme.Type

/** The console holds errors that came in since it was last on screen. */
@Composable
fun unreadErrors(ui: Ui): Boolean {
    val model = ui.model.console
    val log = model.state.collectAsStateWithLifecycle()
    val news by remember(model) { derivedStateOf { log.value.lines.any { it.kind == ConsoleLine.Kind.Error && it.id > model.seen } } }
    return news
}

/** Live G-code console with command entry. */
@Composable
fun ConsoleScreen(ui: Ui) {
    val model = ui.model.console
    val log by model.state.collectAsStateWithLifecycle()
    val state = ui.state()
    // Read this way, the log is not drawn again with every temperature.
    val online by remember { derivedStateOf { state.value.online } }
    val info by remember { derivedStateOf { state.value.info } }
    val calm by remember { derivedStateOf { state.value.online && (state.value.klippy == KlippyState.Ready || state.value.klippy == KlippyState.Unknown) } }
    val reading = rememberReading()
    var options by remember { mutableStateOf(false) }

    WhileShown(model::follow)
    DisposableEffect(model) { model.onScreen = true; onDispose { model.onScreen = false; model.read() } }

    Screen(ui, "Console", page = true, scroll = false, actions = { IconTap(Glyphs.Settings, "Console options", { options = true }) }) {
        // Lines that are here already stay readable without the connection, unless the user has to do something about it.
        if (!online && (log.lines.isEmpty() || blockedByAndroid(ui, state.value) || (state.value.link as? Link.Waiting)?.error == LinkError.Unauthorized)) {
            LinkNotice(ui, state.value)
        } else {
            if (log.lines.isNotEmpty()) ConsoleLines(log.lines, model.running, reading, Modifier.weight(1f)) else Column(Modifier.weight(1f).fillMaxWidth()) { Blank(log, model) }
            if (log.error != null && log.lines.isNotEmpty()) Trouble("Earlier lines are missing. ${log.error}", model::again)
            if (!calm) Situation(ui, state.value)
            ConsoleEntry(ui, online, info, log.recent, reading::toEnd)
        }
    }
    if (options) Options(ui, reading) { options = false }
}

@Composable
private fun ColumnScope.Blank(log: ConsoleState, model: ConsoleModel) = when {
    log.error != null -> Notice("Could not read the console", log.error, Glyphs.Warning, Ink.Amber) {
        PillButton("Try again", model::again, Modifier.fillMaxWidth(), icon = Glyphs.Refresh)
    }
    !log.loaded -> Loading("Reading the console")
    else -> Notice("Nothing here yet", "Commands and their answers show up here.", Glyphs.Console)
}

/** One line above the field while commands cannot reach Klipper, or only some of them can. */
@Composable
private fun Situation(ui: Ui, state: SessionState) {
    val words = LinkText.of(state, ui.model.session.endpoint?.label.orEmpty())
    val wait = retrySeconds(ui, state.link)
    val detail = when {
        !state.online -> if (wait != null && wait > 0) "Trying again in $wait s" else words.short
        state.klippy == KlippyState.Shutdown -> "FIRMWARE_RESTART starts it again."
        state.klippy == KlippyState.Error -> "RESTART reads its config again."
        state.klippy == KlippyState.Disconnected -> "It cannot take commands now."
        else -> "This takes a few seconds."
    }
    Row(
        Modifier.fillMaxWidth().heightIn(min = 48.dp).padding(vertical = 6.dp),
        horizontalArrangement = Arrangement.spacedBy(MARK_GAP), verticalAlignment = Alignment.CenterVertically,
    ) {
        if (words.calm) Mark(Glyphs.Info, null) else Mark(Glyphs.Warning, null, Ink.Amber)
        Column(Modifier.weight(1f)) {
            Text(words.title, Modifier.semantics { liveRegion = LiveRegionMode.Polite }, style = Type.Body)
            Text(detail, style = Type.Small)
        }
        if (state.link is Link.Waiting) TextTap("Try now", ui.model.session::retryNow)
    }
}

@Composable
private fun Options(ui: Ui, reading: Reading, onClose: () -> Unit) {
    val settings by ui.settings()
    Sheet("Console", onClose) {
        ToggleRow(
            "Hide temperature reports", settings.hideTemperatures,
            { hide -> reading.toEnd(); ui.model.store.update { it.copy(hideTemperatures = hide) } }, detail = "Klipper repeats them every second while something heats up",
        )
    }
}
