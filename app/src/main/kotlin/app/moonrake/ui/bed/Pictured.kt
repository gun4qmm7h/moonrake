package app.moonrake.ui.bed

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import app.moonrake.ui.parts.isShort

/**
 * A picture and what belongs to it, for a `Screen` that scrolls: [above], then the [picture], then [below]. While the phone
 * lies on its side the picture stays on the left, as large as the height allows, and the rest scrolls next to it.
 */
@Composable
internal fun ColumnScope.Pictured(
    picture: @Composable ColumnScope.() -> Unit,
    above: @Composable ColumnScope.() -> Unit = {},
    gap: Dp = 12.dp,
    below: @Composable ColumnScope.() -> Unit,
) {
    // Half of a divided screen is just as short, but too narrow for two columns.
    val wide = isShort() && with(LocalDensity.current) { LocalWindowInfo.current.containerSize.width.toDp() } >= 600.dp
    if (!wide) {
        above()
        Column(Modifier.fillMaxWidth().padding(top = gap), horizontalAlignment = Alignment.CenterHorizontally, content = picture)
        below()
    } else {
        // The weight makes this exactly as high as the visible part, so the page itself has nothing left to scroll.
        Row(Modifier.fillMaxWidth().weight(1f), horizontalArrangement = Arrangement.spacedBy(32.dp)) {
            Column(Modifier.weight(1f).fillMaxHeight(), Arrangement.Center, Alignment.CenterHorizontally, picture)
            BoxWithConstraints(Modifier.weight(1.2f).fillMaxHeight()) {
                Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).heightIn(min = maxHeight), Arrangement.Center) { above(); below() }
            }
        }
    }
}

/**
 * A drawing of the given [aspect], at most [max] on its longer side, with a [caption] below. Where the height is limited the
 * caption keeps what it needs, and the drawing shrinks to what is left. [drawing] starts from the modifier it is given.
 */
@Composable
internal fun Captioned(aspect: Float, max: Dp, modifier: Modifier = Modifier, drawing: @Composable (Modifier) -> Unit, caption: @Composable ColumnScope.() -> Unit) =
    BoxWithConstraints(modifier.fillMaxWidth(), Alignment.TopCenter) {
        val limited = constraints.hasBoundedHeight
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            drawing((if (limited) Modifier.weight(1f, fill = false) else Modifier).widthIn(max = if (aspect >= 1f) max else max * aspect).aspectRatio(aspect))
            caption()
        }
    }
