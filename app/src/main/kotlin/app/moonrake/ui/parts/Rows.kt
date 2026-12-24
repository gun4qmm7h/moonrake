package app.moonrake.ui.parts

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.layout
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.offset
import app.moonrake.ui.theme.Ink
import app.moonrake.ui.theme.Type

@Composable
fun Hairline(modifier: Modifier = Modifier) = Box(modifier.fillMaxWidth().height(1.dp).background(Ink.Line))

/** Small heading above a group of rows. */
@Composable
fun GroupTitle(text: String, modifier: Modifier = Modifier) =
    Text(text, modifier.padding(top = 20.dp, bottom = 6.dp).semantics { heading() }, style = Type.Label)

/** Two or three large figures side by side between hairlines, like the temperatures on the Print tab. */
@Composable
fun FigureBand(modifier: Modifier = Modifier, content: @Composable RowScope.() -> Unit) = Column(modifier) {
    Hairline()
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, content = content)
    Hairline()
}

/** One figure of a [FigureBand]: "210° Nozzle", with an optional third line such as "of 215°". */
@Composable
fun RowScope.Figure(value: String, label: String, note: String? = null, onClick: (() -> Unit)? = null) {
    val tap = if (onClick != null) Modifier.clip(RoundedCornerShape(12.dp)).clickable(role = Role.Button, onClick = onClick) else Modifier
    Row(
        Modifier.weight(1f).then(tap).heightIn(min = 80.dp).semantics(mergeDescendants = true) {}.padding(vertical = 6.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp, Alignment.CenterHorizontally), verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(value, style = Type.Figure, maxLines = 1)
        Column {
            Text(label, style = Type.Label, maxLines = 1)
            if (note != null) Text(note, style = Type.Small, maxLines = 1)
        }
    }
}

/** A small value above its label, as in the Fan, Speed, Flow and Z offset row. */
@Composable
fun ValueCell(value: String, label: String, modifier: Modifier = Modifier, onClick: (() -> Unit)? = null) {
    val tap = if (onClick != null) Modifier.clip(RoundedCornerShape(8.dp)).clickable(role = Role.Button, onClick = onClick) else Modifier
    Column(
        modifier.then(tap).heightIn(min = 52.dp).widthIn(min = 48.dp).semantics(mergeDescendants = true) {},
        verticalArrangement = Arrangement.spacedBy(3.dp, Alignment.CenterVertically),
    ) {
        Text(value, style = Type.Value, maxLines = 1)
        Text(label, style = Type.Small, maxLines = 1)
    }
}

private val REACH = 12.dp

/**
 * For a row that can be tapped: lets its highlight reach a little into the margins of the screen, while the text stays in
 * line with everything around it. [tap] is the clickable or toggleable.
 */
fun Modifier.tapRow(tap: Modifier): Modifier = layout { measurable, constraints ->
    val extra = 2 * REACH.roundToPx()
    val placeable = measurable.measure(constraints.offset(horizontal = extra))
    layout((placeable.width - extra).coerceAtLeast(0), placeable.height) { placeable.place(-extra / 2, 0) }
}.clip(RoundedCornerShape(14.dp)).then(tap).padding(horizontal = REACH)

/** A list entry: optional icon, main line, detail lines, and something at the end. */
@Composable
fun ListRow(
    title: String,
    modifier: Modifier = Modifier,
    detail: String? = null,
    icon: ImageVector? = null,
    iconTint: Color = Ink.Dim,
    enabled: Boolean = true,
    onClick: (() -> Unit)? = null,
    titleLines: Int = 2,
    leading: (@Composable () -> Unit)? = null,
    trailing: (@Composable () -> Unit)? = null,
    below: (@Composable ColumnScope.() -> Unit)? = null,
) {
    val tap = if (onClick != null) Modifier.tapRow(Modifier.clickable(enabled = enabled, role = Role.Button, onClick = onClick)) else Modifier
    Row(
        modifier.fillMaxWidth().then(tap).heightIn(min = 60.dp).padding(vertical = 8.dp),
        horizontalArrangement = Arrangement.spacedBy(16.dp), verticalAlignment = Alignment.CenterVertically,
    ) {
        if (leading != null) leading() else if (icon != null) Icon(icon, null, Modifier.size(24.dp), tint = if (enabled) iconTint else Ink.Off)
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(title, style = Type.Row, color = if (enabled) Ink.Text else Ink.Off, maxLines = titleLines, overflow = TextOverflow.Ellipsis)
            if (detail != null) Text(detail, style = Type.Small, color = if (enabled) Ink.Dim else Ink.Off)
            if (below != null) below()
        }
        if (trailing != null) trailing()
    }
}

/** A list entry with a switch. The whole row can be tapped. */
@Composable
fun ToggleRow(title: String, checked: Boolean, onChange: (Boolean) -> Unit, modifier: Modifier = Modifier, detail: String? = null, enabled: Boolean = true) {
    Row(
        modifier.fillMaxWidth().tapRow(Modifier.toggleable(checked, enabled = enabled, role = Role.Switch, onValueChange = onChange)).heightIn(min = 60.dp).padding(vertical = 8.dp),
        horizontalArrangement = Arrangement.spacedBy(16.dp), verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(title, style = Type.Row, color = if (enabled) Ink.Text else Ink.Off)
            if (detail != null) Text(detail, style = Type.Small, color = if (enabled) Ink.Dim else Ink.Off)
        }
        Switch(
            checked, null, enabled = enabled,
            colors = SwitchDefaults.colors(
                checkedThumbColor = Ink.Night, checkedTrackColor = Ink.Silver, checkedBorderColor = Ink.Silver,
                uncheckedThumbColor = Ink.Dim, uncheckedTrackColor = Ink.Night, uncheckedBorderColor = Ink.Dim,
                disabledUncheckedThumbColor = Ink.Off, disabledUncheckedTrackColor = Ink.Night, disabledUncheckedBorderColor = Ink.Line,
                disabledCheckedThumbColor = Ink.Night, disabledCheckedTrackColor = Ink.Off, disabledCheckedBorderColor = Ink.Off,
            ),
        )
    }
}

/** Name and value on one line, for details. */
@Composable
fun FactRow(name: String, value: String, modifier: Modifier = Modifier) = Row(
    modifier.fillMaxWidth().padding(vertical = 7.dp).semantics(mergeDescendants = true) {}, horizontalArrangement = Arrangement.spacedBy(16.dp), verticalAlignment = Alignment.CenterVertically,
) {
    Text(name, Modifier.weight(1f), style = Type.Label)
    Text(value, Modifier.weight(1.4f, fill = false), style = Type.Body)
}
