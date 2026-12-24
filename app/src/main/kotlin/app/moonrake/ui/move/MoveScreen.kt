package app.moonrake.ui.move

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableDoubleStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import app.moonrake.core.control.Act
import app.moonrake.core.model.PrintState
import app.moonrake.core.model.PrinterInfo
import app.moonrake.core.model.Status
import app.moonrake.core.text.Format
import app.moonrake.ui.Page
import app.moonrake.ui.Ui
import app.moonrake.ui.bed.KeepAwake
import app.moonrake.ui.bed.Pictured
import app.moonrake.ui.parts.Ask
import app.moonrake.ui.parts.Asks
import app.moonrake.ui.parts.Choice
import app.moonrake.ui.parts.FigureBand
import app.moonrake.ui.parts.Hairline
import app.moonrake.ui.parts.ListRow
import app.moonrake.ui.parts.Live
import app.moonrake.ui.parts.Pill
import app.moonrake.ui.parts.PillButton
import app.moonrake.ui.parts.Screen
import app.moonrake.ui.parts.ticking
import app.moonrake.ui.theme.Glyphs
import app.moonrake.ui.theme.Ink
import app.moonrake.ui.theme.Type

/** Distances for one tap on an arrow, in millimetres. */
private val STEPS = listOf(0.1, 1.0, 10.0, 50.0)

/** Jogging, homing, filament, and the way to the bed tools. */
@Composable
fun MoveScreen(ui: Ui) {
    val state by ui.state()
    // Leaving this screen, another app in front, or the display going dark all take the permission to move away.
    DisposableEffect(Unit) { onDispose { ui.model.controls.lockMovement() } }
    LifecycleEventEffect(Lifecycle.Event.ON_STOP) { ui.model.controls.lockMovement() }
    Screen(ui, "Move") {
        Live(ui, state) { status, info ->
            val left = secondsLeft(ui)
            var step by remember { mutableDoubleStateOf(10.0) }
            KeepAwake(left > 0)
            Pictured({ Pad(ui, status, step, left) }, above = { Position(ui, status) }, gap = 16.dp) {
                Axes(ui, status, step, { step = it }, left)
                Filament(ui, state, status, info, left)
                Hairline(Modifier.padding(top = 18.dp, bottom = 4.dp))
                Others(ui, info)
            }
        }
    }
}

/** Seconds until movement locks itself again, or 0 while it is locked. */
@Composable
private fun secondsLeft(ui: Ui): Int {
    val lock by ui.lock()
    // The ticking only redraws. Its own value can be older than the unlocking, which would then not count yet.
    ticking(ui)
    return lock.secondsLeft(ui.model.now())
}

/** The one question before anything here moves. During a pause it is only about filament. */
internal fun unlock(ui: Ui, status: Status): Ask {
    val c = ui.model.controls
    return if (status.print.state == PrintState.Paused) Ask(
        "Unlock the extruder?", "Every tap on Extrude or Retract then moves filament right away. It locks again a minute after the last one, or when you leave this screen.", "Unlock now",
    ) { c.unlockForFilament() } else Ask(
        "Unlock movement?", "Every tap then moves the printer right away. It locks again a minute after the last one, or when you leave this screen. Keep your hands clear, and make sure nothing is in the way.", "Unlock now",
    ) { c.unlockMovement() }
}

@Composable
private fun Position(ui: Ui, status: Status) {
    val pending by ui.pending()
    val enabled = ui.model.controls.block(Act.Home) == null && "home" !in pending
    FigureBand(Modifier.padding(top = 6.dp)) { for (axis in "xyz") AxisCell(axis, status, enabled) { ui.ask(Asks.home(ui, "$axis")) } }
}

@Composable
private fun Pad(ui: Ui, status: Status, step: Double, left: Int) {
    val c = ui.model.controls
    val ask = { ui.ask(unlock(ui, status)) }
    JogPad(status, step, left, c.block(Act.Jog) == null, { axis, mm -> if (left > 0) ui.act(null) { c.jog(axis, mm) } else ask() }) { if (left > 0) c.lockMovement() else ask() }
}

/** What goes with the pad: the distance of one tap, homing, the lock, and why something is not possible. */
@Composable
private fun Axes(ui: Ui, status: Status, step: Double, onStep: (Double) -> Unit, left: Int) {
    val c = ui.model.controls
    val pending by ui.pending()
    val blocked = c.block(Act.Jog)
    val homeBlocked = c.block(Act.Home)
    val homing = "home" in pending
    Choice(STEPS, step, onStep, ::mm, Modifier.padding(top = 14.dp), enabled = blocked == null)

    val homed = status.toolhead.allHomed
    Row(Modifier.fillMaxWidth().padding(top = 12.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        PillButton(if (homing) "Homing" else "Home all", { ui.ask(Asks.home(ui)) }, Modifier.weight(1f), if (homed) Pill.Quiet else Pill.Primary, Glyphs.Home, enabled = homeBlocked == null || homing, busy = homing)
        if (left > 0) PillButton("Lock", c::lockMovement, Modifier.weight(1f), icon = Glyphs.Lock)
        else PillButton("Unlock", { ui.ask(unlock(ui, status)) }, Modifier.weight(1f), if (homed) Pill.Primary else Pill.Quiet, Glyphs.Unlock, enabled = blocked == null)
    }
    val reason = when {
        status.print.state == PrintState.Printing -> "Movement is off while a print is running."
        status.print.state == PrintState.Paused -> "The print is paused. Moving the axes would shift the rest of it, so only filament can be changed now."
        homing -> "Keep your hands clear."
        blocked != null -> "$blocked."
        !homed -> "Home the printer first, so that it knows where the nozzle is."
        else -> null
    }
    if (reason != null) Text(reason, Modifier.fillMaxWidth().padding(top = 10.dp), style = Type.Label, textAlign = TextAlign.Center)
}

internal fun mm(v: Double): String = (if (v % 1.0 == 0.0) Format.fixed(v, 0) else Format.fixed(v, 1)) + " mm"

/** Where an axis stands. Tapping it homes that axis, after a question. */
@Composable
private fun RowScope.AxisCell(axis: Char, status: Status, enabled: Boolean, onHome: () -> Unit) {
    val name = axis.uppercase()
    val i = "xyz".indexOf(axis)
    val at = if (status.toolhead.homed(axis)) status.move.gcodePosition.getOrNull(i) ?: status.toolhead.position.getOrNull(i) else null
    Row(
        Modifier.weight(1f).clip(RoundedCornerShape(12.dp)).clickable(enabled = enabled, role = Role.Button, onClick = onHome).heightIn(min = 66.dp).padding(vertical = 6.dp),
        horizontalArrangement = Arrangement.spacedBy(10.dp, Alignment.CenterHorizontally), verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f, fill = false)) {
            Text(at?.let { Format.fixed(it, if (axis == 'z') 2 else 1) } ?: Format.NONE, style = Type.Value, maxLines = 1)
            Text(if (at == null) "$name, not homed" else name, style = Type.Small)
        }
        Icon(Glyphs.Home, "Home $name", Modifier.size(18.dp), tint = if (enabled) Ink.Dim else Ink.Off)
    }
}

@Composable
private fun Others(ui: Ui, info: PrinterInfo) = Column {
    val next: @Composable () -> Unit = { Icon(Glyphs.Next, null, Modifier.size(20.dp), tint = Ink.Dim) }
    ListRow("Level the bed", detail = if (info.hasScrews) "Which knobs to turn, and how far" else "Not set up in Klipper yet", icon = Glyphs.Level, onClick = { ui.nav.open(Page.Level) }, trailing = next)
    if (info.hasMesh) ListRow("Bed mesh", detail = "How uneven the bed is", icon = Glyphs.Mesh, onClick = { ui.nav.open(Page.Bed) }, trailing = next)
    ListRow("Turn the motors off", detail = "The axes can then be moved by hand", icon = Glyphs.Power, enabled = ui.model.controls.block(Act.MotorsOff) == null, onClick = { ui.ask(motorsOff(ui)) })
}

private fun motorsOff(ui: Ui) = Ask(
    "Turn the motors off?", "The printer forgets where the axes are and has to home again. On some printers the Z axis sinks without its motor.", "Motors off",
) { ui.act("motors", { if (it.ok) ui.model.controls.lockMovement() }) { ui.model.controls.motorsOff() } }
