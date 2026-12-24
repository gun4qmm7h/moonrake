package app.moonrake.ui.parts

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import app.moonrake.ui.theme.Glyphs
import app.moonrake.ui.theme.Ink
import app.moonrake.ui.theme.Type
import kotlinx.coroutines.delay

// For screens that show lists read from the printer.

/** Runs [block] while this is on screen and the app is open, for example to keep a list current. */
@Composable
fun WhileShown(block: suspend () -> Unit) {
    val owner = LocalLifecycleOwner.current
    val current by rememberUpdatedState(block)
    LaunchedEffect(owner) { owner.repeatOnLifecycle(Lifecycle.State.STARTED) { current() } }
}

@Composable
fun Spinner(modifier: Modifier = Modifier, size: Dp = 18.dp) =
    CircularProgressIndicator(modifier.size(size), color = Ink.Dim, strokeWidth = 1.5.dp, trackColor = Color.Transparent, strokeCap = StrokeCap.Round)

/** True once [busy] has lasted for a moment. Most answers come at once, and a spinner for those would only flicker. */
@Composable
fun lasting(busy: Boolean): Boolean {
    var long by remember { mutableStateOf(false) }
    LaunchedEffect(busy) { if (busy) delay(400); long = busy }
    return busy && long
}

/** In place of a list that is not here yet. Stays blank for a moment, because most answers come at once. */
@Composable
fun ColumnScope.Loading(text: String) {
    if (lasting(true)) Column(
        Modifier.align(Alignment.CenterHorizontally).padding(top = 72.dp).semantics { liveRegion = LiveRegionMode.Polite },
        horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        Spinner(size = 28.dp)
        Text(text, style = Type.Label)
    }
}

/** Above a list that could not be brought up to date, or below one that could not be continued. */
@Composable
fun Trouble(text: String, again: () -> Unit, modifier: Modifier = Modifier) = Row(
    modifier.fillMaxWidth().semantics { liveRegion = LiveRegionMode.Polite }, horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically,
) {
    Icon(Glyphs.Warning, null, Modifier.size(20.dp), tint = Ink.Amber)
    Text(text, Modifier.weight(1f), style = Type.Small)
    TextTap("Try again", again)
}
