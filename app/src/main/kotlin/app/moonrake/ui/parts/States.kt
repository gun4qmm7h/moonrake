package app.moonrake.ui.parts

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import app.moonrake.core.alerts.KlippyState
import app.moonrake.core.model.PrinterInfo
import app.moonrake.core.model.Status
import app.moonrake.core.rpc.LinkError
import app.moonrake.core.session.Link
import app.moonrake.core.session.SessionState
import app.moonrake.ui.Page
import app.moonrake.ui.Ui
import app.moonrake.ui.theme.Glyphs
import app.moonrake.ui.theme.Ink
import app.moonrake.ui.theme.Type
import kotlinx.coroutines.delay

/**
 * Shows [content] only while every value is known to be current, and otherwise says what is wrong and what helps.
 * Nothing that comes from the printer may be shown outside of this, so old values never pass for live ones.
 */
@Composable
fun ColumnScope.Live(ui: Ui, state: SessionState, content: @Composable ColumnScope.(Status, PrinterInfo) -> Unit) {
    val status = state.status
    val info = state.info
    if (state.live && status != null && info != null) content(status, info) else LinkNotice(ui, state)
}

/** A message in place of content: something is missing, empty or wrong. */
@Composable
fun ColumnScope.Notice(title: String, text: String?, icon: ImageVector? = null, tint: Color = Ink.Dim, buttons: @Composable ColumnScope.() -> Unit = {}) = Column(
    Modifier.weight(1f, fill = false).fillMaxWidth().padding(top = 72.dp, bottom = 24.dp).align(Alignment.CenterHorizontally).semantics { liveRegion = LiveRegionMode.Polite },
    horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(12.dp),
) {
    if (icon != null) Icon(icon, null, Modifier.size(40.dp).padding(bottom = 4.dp), tint = tint)
    Text(title, Modifier.semantics { heading() }, style = Type.Heading, textAlign = TextAlign.Center)
    if (text != null) Text(text, Modifier.widthIn(max = 320.dp), style = Type.Label, textAlign = TextAlign.Center)
    Column(Modifier.widthIn(max = 280.dp).padding(top = 12.dp), verticalArrangement = Arrangement.spacedBy(10.dp), content = buttons)
}

/**
 * What to say about the connection. [LinkNotice] shows [title] and [text]. The Print tab puts [word] and [short] in the ring.
 * [calm] is true while waiting is all there is to do.
 */
data class LinkWords(val title: String, val text: String, val word: String, val short: String, val calm: Boolean = false)

object LinkText {
    /** [blocked]: Android keeps the app away from the local network, see [blockedByAndroid]. */
    fun of(s: SessionState, address: String, blocked: Boolean = false): LinkWords = when (val l = s.link) {
        Link.Off -> LinkWords("Not connected", address, "Off", "Not connected", calm = true)
        Link.Connecting -> LinkWords("Connecting", address, "Connecting", "One moment", calm = true)
        is Link.Waiting -> when {
            l.error == LinkError.Unauthorized -> LinkWords("API key needed", why(l.error, address), "Locked", "API key needed")
            l.error == LinkError.Other -> LinkWords("Something went wrong", why(l.error, address) + l.fault?.let { " ($it)" }.orEmpty(), "Error", "Trying again")
            blocked -> LinkWords("Access is off", "Android keeps Moonrake from reaching devices on your network. Allow it, and the printer can be found at $address.", "Offline", "Access is off")
            else -> LinkWords("Offline", why(l.error, address), "Offline", "Trying again")
        }
        is Link.Online -> when (s.klippy) {
            KlippyState.Ready, KlippyState.Unknown -> LinkWords("Connecting", address, "Connecting", "One moment", calm = true)
            KlippyState.Startup -> LinkWords("Klipper is starting", "This takes a few seconds.", "Starting", "Klipper is starting", calm = true)
            KlippyState.Shutdown -> LinkWords("Klipper has stopped", reason(s.klippyMessage).ifEmpty { "It shut down to protect the printer." }, "Stopped", "Klipper shut down")
            KlippyState.Error -> LinkWords("Klipper reports an error", reason(s.klippyMessage).ifEmpty { "Check its log for the reason." }, "Error", "Klipper cannot start")
            KlippyState.Disconnected -> LinkWords("Klipper is not running", "Moonraker answers, but Klipper does not. It may still be restarting.", "Waiting", "Klipper is not running")
        }
    }

    /** Klipper wraps its message by hand and ends with instructions for the command line, which the buttons below replace. */
    fun reason(message: String): String = message.substringBefore("Once the underlying issue").substringBefore("Printer is shutdown").substringBefore("Printer is halted")
        .lines().joinToString(" ") { it.trim() }.trim()

    fun why(e: LinkError, address: String): String = when (e) {
        LinkError.Timeout -> "No answer from $address. Is the printer switched on, and is this phone on the same network?"
        LinkError.Refused -> "Nothing is listening at $address. Moonraker may still be starting, or the port is wrong."
        LinkError.UnknownHost -> "The name in $address cannot be found."
        LinkError.NoRoute -> "There is no way to $address from this network. Is this phone at home, or its VPN on?"
        LinkError.Unauthorized -> "Moonraker does not accept this phone without a valid API key. Enter one in the settings."
        LinkError.NotMoonraker -> "Something answers at $address, but it is not Moonraker. Check the port."
        LinkError.Busy -> "Moonraker at $address is not ready yet."
        LinkError.Tls -> "The secure connection to $address failed."
        LinkError.Closed, LinkError.Quiet -> "The connection to $address was lost."
        LinkError.Other -> "Moonrake cannot use the connection to $address. That is a mistake in the app, not in the printer. It keeps trying."
    }
}

/**
 * True when connecting has failed and the likely reason is a permission that the user has not granted. Not a condition for
 * trying: a VPN such as Tailscale may well work without it.
 */
@Composable
fun blockedByAndroid(ui: Ui, state: SessionState): Boolean =
    !hasAccess(Access.LocalNetwork) && state.link is Link.Waiting && ui.model.session.endpoint?.isLocal == true

/** Seconds until the next attempt, counting down. */
@Composable
fun retrySeconds(ui: Ui, link: Link): Int? {
    if (link !is Link.Waiting) return null
    val left by produceState(((link.retryAt - ui.model.now() + 999) / 1000).toInt(), link) {
        while (true) { value = ((link.retryAt - ui.model.now() + 999) / 1000).toInt(); delay(250) }
    }
    return left.coerceAtLeast(0)
}

/** The whole-screen version for tabs other than Print. */
@Composable
fun ColumnScope.LinkNotice(ui: Ui, state: SessionState) {
    val words = LinkText.of(state, ui.model.session.endpoint?.label ?: "No printer is set up yet", blockedByAndroid(ui, state))
    val wait = retrySeconds(ui, state.link)
    Notice(words.title, words.text) {
        LinkButtons(ui, state, wait)
    }
}

/** What can be done about it. */
@Composable
fun ColumnScope.LinkButtons(ui: Ui, state: SessionState, wait: Int?) {
    val wide = Modifier.fillMaxWidth()
    val pending by ui.pending()
    val link = state.link
    when {
        link is Link.Waiting && link.error == LinkError.Unauthorized -> PillButton("Settings", { ui.nav.open(Page.Settings) }, wide, Pill.Primary, Glyphs.Settings)
        blockedByAndroid(ui, state) -> {
            val allow = rememberRequest(Access.LocalNetwork, orSettings = true) { ui.model.session.retryNow() }
            PillButton("Allow access", allow, wide, Pill.Primary)
            PillButton("Try anyway", { ui.model.session.retryNow() }, wide, icon = Glyphs.Refresh)
        }
        link is Link.Waiting -> PillButton(if (wait == null || wait < 1) "Try now" else "Try now (again in $wait s)", { ui.model.session.retryNow() }, wide, Pill.Primary, Glyphs.Refresh)
        link !is Link.Online -> Unit
        state.klippy == KlippyState.Shutdown || state.klippy == KlippyState.Error -> {
            PillButton("Firmware restart", { ui.ask(restart(ui, true)) }, wide, Pill.Primary, Glyphs.Refresh, busy = "restart" in pending)
            PillButton("Restart Klipper only", { ui.ask(restart(ui, false)) }, wide, enabled = "restart" !in pending)
        }
        state.klippy == KlippyState.Disconnected -> PillButton("Start Klipper", { ui.ask(startKlipper(ui)) }, wide, Pill.Quiet, Glyphs.Power, busy = "restart" in pending)
    }
}

private fun restart(ui: Ui, firmware: Boolean) = Ask(
    if (firmware) "Restart the firmware?" else "Restart Klipper?",
    if (firmware) "Klipper and the printer's boards start over. Find out why it stopped first, for example a loose cable or a heater that did not warm up."
    else "Klipper reads its config again. After an emergency stop a firmware restart is needed instead.",
    "Restart",
) { ui.act("restart") { ui.model.controls.restart(firmware) } }

private fun startKlipper(ui: Ui) = Ask(
    "Start Klipper?", "Moonraker starts the Klipper service on the printer's computer. If it is only restarting, give it a few seconds first.", "Start",
) { ui.act("restart") { ui.model.controls.startKlipper() } }

/** A clock that ticks while it is on screen, for countdowns. In the time base of [app.moonrake.ui.AppModel.now]. */
@Composable
fun ticking(ui: Ui, everyMs: Long = 250): Long {
    var t by remember { mutableLongStateOf(ui.model.now()) }
    androidx.compose.runtime.LaunchedEffect(everyMs) { while (true) { t = ui.model.now(); delay(everyMs) } }
    return t
}
