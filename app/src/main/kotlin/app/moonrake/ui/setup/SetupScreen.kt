package app.moonrake.ui.setup

import androidx.compose.runtime.Composable
import app.moonrake.ui.Ui
import app.moonrake.ui.parts.Notice
import app.moonrake.ui.parts.Screen

/** First start: where is the printer? Owner: lead. */
@Composable
fun SetupScreen(ui: Ui) {
    Screen(ui, "Moonrake") { Notice("No printer yet", null) }
}
