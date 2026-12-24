package app.moonrake.ui.console

import androidx.compose.runtime.Composable
import app.moonrake.ui.Ui
import app.moonrake.ui.parts.Screen

/** Live G-code console with command entry. Owner: library. */
@Composable
fun ConsoleScreen(ui: Ui) {
    Screen(ui, "Console", scroll = false) { }
}
