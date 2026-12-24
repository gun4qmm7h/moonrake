package app.moonrake.ui.move

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.absoluteOffset
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.disabled
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.coerceAtLeast
import androidx.compose.ui.unit.dp
import app.moonrake.core.control.MotionLock
import app.moonrake.core.model.Status
import app.moonrake.core.text.Format
import app.moonrake.ui.parts.RoundTap
import app.moonrake.ui.print.Ring
import app.moonrake.ui.theme.Glyphs
import app.moonrake.ui.theme.Ink
import app.moonrake.ui.theme.Type

/** Z is slow and close to the bed, so one tap never moves it further than this. */
private const val Z_MOST = 10.0

/**
 * How far one tap lowers the nozzle from [at]. A large step ends 1 mm above the bed, because a bed that is not level yet can
 * reach higher than 0 somewhere. Another tap goes on from there.
 */
internal fun down(step: Double, at: Double?): Double = if (step > 1 && at != null) minOf(step, if (at > 1.005) at - 1 else 1.0) else step

/** An arrow of the pad. Up is toward the back, as on the bed maps. */
private enum class Arrow(val axis: Char, val sign: Int, val x: Int, val y: Int, val icon: ImageVector, val words: String) {
    Back('y', 1, 0, -1, Glyphs.Up, "to the back"), Front('y', -1, 0, 1, Glyphs.Down, "to the front"),
    Left('x', -1, -1, 0, Glyphs.Left, "to the left"), Right('x', 1, 1, 0, Glyphs.Right, "to the right"),
}

/**
 * The arrows inside the ring, which runs down while movement is unlocked. [left] is the time in seconds, 0 while locked.
 * [onMove] is called in both cases and decides what a tap does.
 */
@Composable
internal fun ColumnScope.JogPad(status: Status, step: Double, left: Int, allowed: Boolean, onMove: (axis: Char, mm: Double) -> Unit, onLock: () -> Unit) {
    val open = left > 0
    val ink = if (open) Ink.Text else Ink.Dim
    val z = minOf(step, Z_MOST)
    val lower = down(z, status.toolhead.position.getOrNull(2))
    // Directions on the printer do not turn around in right-to-left languages, so everything here is placed absolutely.
    Row(
        Modifier.align(Alignment.CenterHorizontally).widthIn(max = 364.dp).fillMaxWidth().padding(top = 16.dp),
        horizontalArrangement = Arrangement.spacedBy(18.dp), verticalAlignment = Alignment.CenterVertically,
    ) {
        Ring(if (open) left * 1000f / MotionLock.HOLD_MS else null, if (left in 1..10) Ink.Amber else Ink.Silver, Modifier.weight(1f)) { scale ->
            for (a in Arrow.entries) RoundTap(
                a.icon, "Nozzle ${mm(step)} ${a.words}", { onMove(a.axis, a.sign * step) }, Modifier.align(Alignment.Center).absoluteOffset((a.x * 83 * scale).dp, (a.y * 83 * scale).dp),
                enabled = allowed && status.toolhead.homed(a.axis), size = (62.dp * scale).coerceAtLeast(48.dp), iconSize = 22.dp, tint = ink, caption = "${a.axis.uppercase()}${sign(a.sign)}",
            )
            Middle(left, allowed || open, Modifier.align(Alignment.Center).size(88.dp * scale), onLock)
        }
        val canZ = allowed && status.toolhead.homed('z')
        Column(Modifier.clip(RoundedCornerShape(32.dp)).background(if (canZ) Ink.Raised else Ink.Surface), horizontalAlignment = Alignment.CenterHorizontally) {
            RoundTap(Glyphs.Up, "Nozzle ${mm(z)} up", { onMove('z', z) }, enabled = canZ, iconSize = 22.dp, tint = ink, caption = "Z+")
            Text(mm(z), Modifier.widthIn(max = 60.dp).padding(vertical = 18.dp), style = Type.Small, color = if (canZ) Ink.Dim else Ink.Off, textAlign = TextAlign.Center)
            RoundTap(Glyphs.Down, "Nozzle ${mm(lower)} down", { onMove('z', -lower) }, enabled = canZ, iconSize = 22.dp, tint = ink, caption = "Z${Format.MINUS}")
        }
    }
}

private fun sign(s: Int) = if (s > 0) "+" else Format.MINUS

/** Says whether a tap on an arrow moves anything, and for how much longer. */
@Composable
private fun Middle(left: Int, enabled: Boolean, modifier: Modifier, onClick: () -> Unit) = Column(
    modifier.clip(CircleShape).clickable(enabled = enabled, onClick = onClick).clearAndSetSemantics {
        contentDescription = if (left > 0) "Movement is unlocked for $left seconds" else "Movement is locked"
        role = Role.Button
        if (enabled) onClick(if (left > 0) "Lock" else "Unlock") { onClick(); true } else disabled()
    },
    verticalArrangement = Arrangement.Center, horizontalAlignment = Alignment.CenterHorizontally,
) {
    if (left > 0) {
        Text("$left", style = Type.Figure, color = if (left <= 10) Ink.Amber else Ink.Text, maxLines = 1)
        Text("seconds", style = Type.Small, maxLines = 1)
    } else {
        Icon(Glyphs.Lock, null, Modifier.size(26.dp), tint = if (enabled) Ink.Dim else Ink.Off)
        Text("Locked", Modifier.padding(top = 4.dp), style = Type.Small, color = if (enabled) Ink.Dim else Ink.Off, maxLines = 1)
    }
}
