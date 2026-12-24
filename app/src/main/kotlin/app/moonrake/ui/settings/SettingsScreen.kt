package app.moonrake.ui.settings

import androidx.compose.runtime.Composable
import app.moonrake.ui.Ui
import app.moonrake.ui.parts.Screen

/** Printer address, API key and alerts. Owner: lead. */
@Composable
fun SettingsScreen(ui: Ui) {
    Screen(ui, "Settings", page = true) { }
}
