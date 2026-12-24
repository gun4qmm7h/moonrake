package app.moonrake.ui.parts

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import app.moonrake.ui.theme.Ink
import app.moonrake.ui.theme.Type

/** At most one [Primary] per screen. [Danger] is for the button inside a dialog that stops or destroys something. */
enum class Pill(val fill: Color, val ink: Color) {
    Primary(Ink.Silver, Ink.Night), Quiet(Ink.Raised, Ink.Text), Danger(Ink.Red, Ink.Night)
}

/** The round-ended button of the design. [busy] shows that the printer has not answered yet and blocks more taps. */
@Composable
fun PillButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    kind: Pill = Pill.Quiet,
    icon: ImageVector? = null,
    enabled: Boolean = true,
    busy: Boolean = false,
    height: Dp = 58.dp,
    /** Space on both sides of the text. */
    inset: Dp = 18.dp,
) {
    val usable = enabled && !busy
    val ink = if (enabled) kind.ink else Ink.Off
    Row(
        modifier.clip(RoundedCornerShape(height / 2)).background(if (enabled) kind.fill else Ink.Surface)
            .clickable(enabled = usable, role = Role.Button, onClick = onClick)
            .heightIn(min = height).padding(PaddingValues(horizontal = inset, vertical = 8.dp)),
        horizontalArrangement = Arrangement.spacedBy(10.dp, Alignment.CenterHorizontally),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (busy) CircularProgressIndicator(Modifier.size(18.dp), color = ink, strokeWidth = 1.5.dp, trackColor = Color.Transparent, strokeCap = StrokeCap.Round)
        else if (icon != null) Icon(icon, null, Modifier.size(20.dp), tint = ink)
        Text(text, style = Type.Button, color = ink, textAlign = TextAlign.Center)
    }
}

/** An icon with a full-size touch target. [label] is what a screen reader says. */
@Composable
fun IconTap(icon: ImageVector, label: String, onClick: () -> Unit, modifier: Modifier = Modifier, tint: Color = Ink.Dim, size: Dp = 24.dp, enabled: Boolean = true) {
    Box(
        modifier.defaultMinSize(48.dp, 48.dp).clip(CircleShape).clickable(enabled = enabled, role = Role.Button, onClick = onClick),
        contentAlignment = Alignment.Center,
    ) { Icon(icon, label, Modifier.size(size), tint = if (enabled) tint else Ink.Off) }
}

/** A round button on a raised surface, for example an arrow of the jog pad. [caption] is a short text under the icon. */
@Composable
fun RoundTap(
    icon: ImageVector, label: String, onClick: () -> Unit, modifier: Modifier = Modifier, enabled: Boolean = true, size: Dp = 64.dp, iconSize: Dp = 24.dp, tint: Color = Ink.Text, caption: String? = null,
) {
    Column(
        modifier.size(size).clip(CircleShape).background(if (enabled) Ink.Raised else Ink.Surface).clickable(enabled = enabled, role = Role.Button, onClick = onClick),
        verticalArrangement = Arrangement.Center, horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Icon(icon, label, Modifier.size(iconSize), tint = if (enabled) tint else Ink.Off)
        if (caption != null) Text(caption, Modifier.clearAndSetSemantics { }, style = Type.Tab, color = if (enabled) tint else Ink.Off, maxLines = 1)
    }
}

/** Plain text that can be tapped, for less important actions. */
@Composable
fun TextTap(text: String, onClick: () -> Unit, modifier: Modifier = Modifier, enabled: Boolean = true, color: Color = Ink.Text) {
    Box(
        modifier.clip(RoundedCornerShape(24.dp)).clickable(enabled = enabled, role = Role.Button, onClick = onClick).defaultMinSize(48.dp, 48.dp).padding(horizontal = 12.dp),
        contentAlignment = Alignment.Center,
    ) { Text(text, style = Type.Button, color = if (enabled) color else Ink.Off, textAlign = TextAlign.Center) }
}
