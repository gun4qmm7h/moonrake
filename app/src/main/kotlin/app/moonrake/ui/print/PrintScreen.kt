package app.moonrake.ui.print

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.paddingFromBaseline
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import app.moonrake.core.control.Act
import app.moonrake.core.model.PrinterInfo
import app.moonrake.core.model.Status
import app.moonrake.core.obico.ObicoStatus
import app.moonrake.core.session.SessionState
import app.moonrake.core.text.Format
import app.moonrake.ui.Page
import app.moonrake.ui.Tab
import app.moonrake.ui.Ui
import app.moonrake.ui.camera.CameraView
import app.moonrake.ui.camera.cameras
import app.moonrake.ui.parts.Ask
import app.moonrake.ui.parts.Asks
import app.moonrake.ui.parts.Choice
import app.moonrake.ui.parts.Figure
import app.moonrake.ui.parts.FigureBand
import app.moonrake.ui.parts.LinkButtons
import app.moonrake.ui.parts.LinkText
import app.moonrake.ui.parts.Pill
import app.moonrake.ui.parts.PillButton
import app.moonrake.ui.parts.Screen
import app.moonrake.ui.parts.ValueCell
import app.moonrake.ui.parts.blockedByAndroid
import app.moonrake.ui.parts.isShort
import app.moonrake.ui.parts.retrySeconds
import app.moonrake.ui.parts.ticking
import app.moonrake.ui.theme.Glyphs
import app.moonrake.ui.theme.Ink
import app.moonrake.ui.theme.Type
import kotlinx.coroutines.delay
import java.io.IOException

/** The sheets that can open here. */
internal enum class Panel { Nozzle, Bed, Preheat, Fan, Speed, Flow, ZOffset, Details }

/** The main screen: the first camera if there is one, the ring, temperatures, the values that are tuned while printing, and what to do next. */
@Composable
fun PrintScreen(ui: Ui) {
    val state by ui.state()
    var panel by remember { mutableStateOf<Panel?>(null) }
    val wide = isShort()
    val cam = cameras(ui)?.let { it.getOrNull(ui.camera) ?: it.firstOrNull() }?.takeIf { state.online }
    Screen(ui, PrintText.title(state), scroll = !wide, arrangement = Arrangement.SpaceBetween) {
        val ring: @Composable () -> Unit = { ProgressRing(ui, state, if (cam != null && !wide) 180.dp else 280.dp) { if (Stage.of(state).let { it.active || it.over }) panel = Panel.Details } }
        val picture: @Composable (Modifier) -> Unit = { m ->
            if (cam != null) CameraView(ui, cam, m.clip(RoundedCornerShape(20.dp)).clickable(onClickLabel = "Full screen") { ui.nav.open(Page.Camera) })
        }
        if (wide) {
            PrintViews(ui)
            Row(Modifier.fillMaxWidth().weight(1f), horizontalArrangement = Arrangement.spacedBy(32.dp), verticalAlignment = Alignment.CenterVertically) {
                if (cam != null) Box(Modifier.weight(1f)) { picture(Modifier) }
                Box(Modifier.weight(1f)) { ring() }
                Column(Modifier.weight(1.3f).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(16.dp)) { Below(ui, state) { panel = it } }
            }
        } else {
            PrintViews(ui)
            picture(Modifier.padding(vertical = 8.dp))
            ObicoLine(ui)
            ring()
            Below(ui, state) { panel = it }
        }
    }
    val status = state.status
    val info = state.info
    val open = panel
    // A sheet with old numbers would be worse than none, so it closes with the connection.
    if (open != null && state.live && status != null && info != null) Panels(ui, open, state, status, info) { panel = null }
}

/** Whether Obico is watching, asked again every few seconds while the screen is up. Nothing without a relay. */
@Composable
private fun ObicoLine(ui: Ui) {
    val s by ui.settings()
    if (s.obico.isBlank()) return
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val status by produceState<ObicoStatus?>(null, s.obico, lifecycle) {
        val obico = ui.model.graph.alerts.obico() ?: return@produceState
        lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            while (true) {
                value = try { obico.status() } catch (_: IOException) { ObicoStatus(false, "Out of reach", null) }
                delay(10_000)
            }
        }
    }
    status?.let {
        Text(it.line, Modifier.fillMaxWidth(), style = Type.Label, textAlign = TextAlign.Center,
            color = if (it.failing) Ink.Red else Ink.Dim)
    }
}

/** Switches the Print tab between its two views. */
@Composable
fun PrintViews(ui: Ui) = Choice(listOf(Tab.Print, Tab.Gcode), ui.nav.tab, ui.nav::show, { if (it == Tab.Gcode) "G-code" else "Status" })

@Composable
private fun ProgressRing(ui: Ui, state: SessionState, max: Dp, onClick: () -> Unit) {
    val words = PrintText.ring(state)
    val blocked = blockedByAndroid(ui, state)
    val link = if (words == null) LinkText.of(state, ui.model.session.endpoint?.label.orEmpty(), blocked) else null
    val big = words?.big ?: link!!.word
    val wait = retrySeconds(ui, state.link)
    val small = words?.small ?: if (wait != null && link!!.word == "Offline" && !blocked) (if (wait < 1) "Trying again" else "Trying again in $wait s") else link!!.short
    val tap = Stage.of(state).let { it.active || it.over }
    Ring(words?.fraction, ringColor(state), max = max) { scale ->
        val spoken = Modifier.clearAndSetSemantics {
            contentDescription = "${big.replace("%", " percent")}, $small"
            if (tap) { role = Role.Button; onClick("Details") { onClick(); true } }
        }
        Box(Modifier.fillMaxSize().clip(CircleShape).then(if (tap) Modifier.clickable(onClick = onClick) else Modifier).then(spoken)) {
            Line(big, 154 * scale, if (words?.figure == true) Type.Huge else Type.Huge.copy(fontSize = 44.sp, lineHeight = 50.sp), scale, if (words?.figure == true) 210 else 226)
            Line(small, 188 * scale, Type.Label.copy(fontSize = 18.sp, lineHeight = 24.sp), scale, 200)
        }
    }
}

/** One centered line with its baseline where the design has it. The text grows with the system setting as far as the ring allows. */
@Composable
private fun BoxScope.Line(text: String, baseline: Float, style: TextStyle, scale: Float, width: Int) {
    val d = LocalDensity.current
    val wanted = with(d) { style.fontSize.toDp() }
    val limit = (style.fontSize.value * 1.2f).dp
    val size = with(d) { (minOf(wanted, limit) * scale).toSp() }
    Text(
        text, Modifier.align(Alignment.TopCenter).widthIn(max = (width * scale).dp).paddingFromBaseline(top = baseline.dp),
        style = style.copy(fontSize = size, lineHeight = size * 1.05f), maxLines = 1, softWrap = false, overflow = TextOverflow.Visible, textAlign = TextAlign.Center,
    )
}

@Composable
private fun ColumnScope.Below(ui: Ui, state: SessionState, open: (Panel) -> Unit) {
    val status = state.status
    val info = state.info
    if (!state.live || status == null || info == null) return Away(ui, state)
    val stage = Stage.of(state)
    if (stage == Stage.Failed && status.print.message.isNotBlank()) {
        Text(status.print.message.trim(), Modifier.fillMaxWidth(), style = Type.Label, textAlign = TextAlign.Center, maxLines = 4, overflow = TextOverflow.Ellipsis)
    }
    Temperatures(status, info, open)
    Tuning(status, info, open)
    Buttons(ui, stage, status, open)
}

@Composable
private fun Temperatures(status: Status, info: PrinterInfo, open: (Panel) -> Unit) = FigureBand {
    if (info.hasExtruder) Figure(Format.degrees(status.nozzle?.temperature), "Nozzle", PrintText.target(status.nozzle?.temperature, status.nozzle?.target)) { open(Panel.Nozzle) }
    if (info.hasBed) Figure(Format.degrees(status.bed?.temperature), "Bed", PrintText.target(status.bed?.temperature, status.bed?.target)) { open(Panel.Bed) }
}

@Composable
private fun Tuning(status: Status, info: PrinterInfo, open: (Panel) -> Unit) = FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, maxItemsInEachRow = 4) {
    if (info.hasFan) ValueCell(Format.percent(status.fan), "Fan") { open(Panel.Fan) }
    ValueCell(Format.percent(status.move.speedFactor), "Speed") { open(Panel.Speed) }
    ValueCell(Format.percent(status.move.extrudeFactor), "Flow") { open(Panel.Flow) }
    ValueCell(status.move.zOffset?.let { Format.fixed(it, 2) } ?: Format.NONE, "Z offset") { open(Panel.ZOffset) }
}

@Composable
private fun Buttons(ui: Ui, stage: Stage, status: Status, open: (Panel) -> Unit) {
    val pending by ui.pending()
    val c = ui.model.controls
    val path = status.print.filename
    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        val waiting = listOf("pause", "resume", "cancel").firstNotNullOfOrNull { pending[it] }
        if (waiting != null && ticking(ui) - waiting > 4_000) {
            Text("The printer finishes its current command first, such as heating or homing.", Modifier.fillMaxWidth(), style = Type.Small, textAlign = TextAlign.Center)
        }
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            when {
                stage.active -> {
                    if (stage == Stage.Paused) {
                        PillButton("Resume", { ui.act("resume") { c.resume() } }, Modifier.weight(2f), Pill.Primary, Glyphs.Play, enabled = "cancel" !in pending, busy = "resume" in pending)
                    } else {
                        PillButton(if ("pause" in pending) "Pausing" else "Pause", { ui.act("pause") { c.pause() } }, Modifier.weight(2f), Pill.Primary, Glyphs.Pause, enabled = "cancel" !in pending, busy = "pause" in pending)
                    }
                    PillButton("Cancel", { ui.ask(cancel(ui, path)) }, Modifier.weight(1f), busy = "cancel" in pending)
                }
                stage.over && path.isNotEmpty() -> {
                    PillButton("Print again", { ui.ask(Asks.startPrint(ui, path)) }, Modifier.weight(1f), Pill.Primary, busy = "start" in pending, enabled = c.block(Act.StartPrint) == null)
                    PillButton("Files", { ui.nav.show(Tab.Files) }, Modifier.weight(1f))
                }
                else -> {
                    PillButton("Choose a file", { ui.nav.show(Tab.Files) }, Modifier.weight(1.5f), Pill.Primary)
                    PillButton("Preheat", { open(Panel.Preheat) }, Modifier.weight(1f))
                }
            }
        }
    }
}

internal fun cancel(ui: Ui, path: String) = Ask(
    "Cancel this print?", "${Format.fileTitle(path)} stops for good. It cannot be continued later.", "Cancel print", danger = true, no = "Keep",
) { ui.act("cancel") { ui.model.controls.cancel() } }

/** Under the ring while there is nothing live to show. */
@Composable
private fun ColumnScope.Away(ui: Ui, state: SessionState) {
    val words = LinkText.of(state, ui.model.session.endpoint?.label.orEmpty(), blockedByAndroid(ui, state))
    val now = ticking(ui, 1_000)
    Column(Modifier.fillMaxWidth().padding(horizontal = 4.dp), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Text(words.text, style = if (words.calm) Type.Label else Type.Body, textAlign = TextAlign.Center)
        PrintText.lastSeen(state, now)?.let { Text(it, style = Type.Small, textAlign = TextAlign.Center) }
    }
    Column(Modifier.widthIn(max = 320.dp).align(Alignment.CenterHorizontally), verticalArrangement = Arrangement.spacedBy(10.dp)) { LinkButtons(ui, state, null) }
}
