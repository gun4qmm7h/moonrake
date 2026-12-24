package app.moonrake.ui.parts

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.PointerInputScope
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.disabled
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.setProgress
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import app.moonrake.ui.theme.Glyphs
import app.moonrake.ui.theme.Ink
import app.moonrake.ui.theme.Type
import kotlin.math.roundToInt

/** A text field. [label] is read out and, when [showLabel] is set, printed above. */
@Composable
fun Field(
    value: String,
    onChange: (String) -> Unit,
    label: String,
    modifier: Modifier = Modifier,
    showLabel: Boolean = true,
    placeholder: String = "",
    icon: ImageVector? = null,
    error: String? = null,
    style: TextStyle = Type.Body,
    keyboard: KeyboardOptions = KeyboardOptions.Default,
    actions: KeyboardActions = KeyboardActions.Default,
    visual: VisualTransformation = VisualTransformation.None,
    trailing: (@Composable () -> Unit)? = null,
) = Column(modifier, verticalArrangement = Arrangement.spacedBy(6.dp)) {
    if (showLabel) Text(label, style = Type.Label)
    val source = remember { MutableInteractionSource() }
    BasicTextField(
        value, onChange, Modifier.fillMaxWidth().semantics { contentDescription = label }, textStyle = style, singleLine = true, keyboardOptions = keyboard, keyboardActions = actions,
        visualTransformation = visual, interactionSource = source, cursorBrush = SolidColor(Ink.Silver),
        decorationBox = { FieldFrame(it, source, value.isEmpty(), placeholder, icon, error != null, style, trailing) },
    )
    if (error != null) Text(error, style = Type.Small, color = Ink.Red)
}

/** The same without a visible label, for when the screen also decides where the cursor is. */
@Composable
fun Field(
    value: TextFieldValue,
    onChange: (TextFieldValue) -> Unit,
    label: String,
    modifier: Modifier = Modifier,
    placeholder: String = "",
    style: TextStyle = Type.Body,
    keyboard: KeyboardOptions = KeyboardOptions.Default,
    actions: KeyboardActions = KeyboardActions.Default,
    trailing: (@Composable () -> Unit)? = null,
) {
    val source = remember { MutableInteractionSource() }
    BasicTextField(
        value, onChange, modifier.fillMaxWidth().semantics { contentDescription = label }, textStyle = style, singleLine = true, keyboardOptions = keyboard, keyboardActions = actions,
        interactionSource = source, cursorBrush = SolidColor(Ink.Silver),
        decorationBox = { FieldFrame(it, source, value.text.isEmpty(), placeholder, null, false, style, trailing) },
    )
}

/** Everything around the text itself. */
@Composable
private fun FieldFrame(
    text: @Composable () -> Unit, source: MutableInteractionSource, empty: Boolean, placeholder: String, icon: ImageVector?, wrong: Boolean, style: TextStyle, trailing: (@Composable () -> Unit)?,
) {
    val focused by source.collectIsFocusedAsState()
    Row(
        Modifier.clip(RoundedCornerShape(16.dp)).background(Ink.Raised)
            .border(1.dp, if (wrong) Ink.Red else if (focused) Ink.Dim else Color.Transparent, RoundedCornerShape(16.dp))
            .heightIn(min = 52.dp).padding(start = 16.dp, end = if (trailing == null) 16.dp else 4.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically,
    ) {
        if (icon != null) Icon(icon, null, Modifier.size(20.dp), tint = Ink.Dim)
        Box(Modifier.weight(1f).padding(vertical = 10.dp)) {
            if (empty) Text(placeholder, style = style, color = Ink.Dim, maxLines = 1)
            text()
        }
        if (trailing != null) trailing()
    }
}

/** One of a few options, for example the step size. */
@Composable
fun <T> Choice(options: List<T>, selected: T, onSelect: (T) -> Unit, label: (T) -> String, modifier: Modifier = Modifier, enabled: Boolean = true) = Row(
    modifier.selectableGroup(), horizontalArrangement = Arrangement.spacedBy(6.dp),
) {
    for (o in options) {
        val on = o == selected
        Box(
            Modifier.weight(1f).clip(RoundedCornerShape(24.dp)).background(if (on) Ink.Raised else Color.Transparent)
                .selectable(on, enabled = enabled, role = Role.RadioButton) { onSelect(o) }.heightIn(min = 48.dp).padding(horizontal = 6.dp, vertical = 6.dp),
            contentAlignment = Alignment.Center,
        ) { Text(label(o), style = if (on) Type.Button else Type.Row, color = if (!enabled) Ink.Off else if (on) Ink.Text else Ink.Dim, textAlign = TextAlign.Center) }
    }
}

/**
 * Picks a number with a slider for the rough value and buttons for the exact one. Nothing is sent by this: the sheet
 * around it has a button for that.
 */
@Composable
fun Amount(value: Int, onChange: (Int) -> Unit, range: IntRange, label: String, modifier: Modifier = Modifier, step: Int = 1, enabled: Boolean = true, text: (Int) -> String) = Column(modifier) {
    fun set(v: Int) = onChange(v.coerceIn(range))
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
        RoundTap(Glyphs.Minus, "$label, less", { set(value - step) }, size = 52.dp, iconSize = 22.dp, enabled = enabled && value > range.first)
        Text(text(value), Modifier.weight(1f), style = Type.Figure, color = if (enabled) Ink.Text else Ink.Off, textAlign = TextAlign.Center)
        RoundTap(Glyphs.Plus, "$label, more", { set(value + step) }, size = 52.dp, iconSize = 22.dp, enabled = enabled && value < range.last)
    }
    Track(value.toFloat(), { set((it / step).roundToInt() * step) }, range.first.toFloat()..range.last.toFloat(), label, enabled, Modifier.padding(top = 4.dp))
}

/** A thin slider. Moves on a tap or a sideways drag, so scrolling past it does not change anything. */
@Composable
private fun Track(value: Float, onChange: (Float) -> Unit, range: ClosedFloatingPointRange<Float>, label: String, enabled: Boolean, modifier: Modifier = Modifier) {
    val change by rememberUpdatedState(onChange)
    val span = range.endInclusive - range.start
    fun PointerInputScope.move(x: Float) {
        val edge = 12.dp.toPx()
        change(range.start + ((x - edge) / (size.width - 2 * edge)).coerceIn(0f, 1f) * span)
    }
    val touch = if (!enabled) Modifier else Modifier
        .pointerInput(range) { detectTapGestures { move(it.x) } }
        .pointerInput(range) { detectHorizontalDragGestures { c, _ -> c.consume(); move(c.position.x) } }
    Canvas(
        modifier.fillMaxWidth().height(48.dp).then(touch).semantics {
            contentDescription = label
            progressBarRangeInfo = ProgressBarRangeInfo(value, range)
            if (enabled) setProgress { change(it.coerceIn(range)); true } else disabled()
        },
    ) {
        val edge = 12.dp.toPx()
        val from = Offset(edge, center.y)
        val to = Offset(size.width - edge, center.y)
        val at = Offset(edge + (size.width - 2 * edge) * ((value - range.start) / span).coerceIn(0f, 1f), center.y)
        drawLine(Ink.Line, from, to, 4.dp.toPx(), StrokeCap.Round)
        drawLine(if (enabled) Ink.Silver else Ink.Off, from, at, 4.dp.toPx(), StrokeCap.Round)
        drawCircle(if (enabled) Ink.Silver else Ink.Off, 12.dp.toPx(), at)
    }
}
