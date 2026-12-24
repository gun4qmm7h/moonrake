package app.moonrake.ui.history

import androidx.compose.runtime.Composable
import app.moonrake.ui.Ui
import app.moonrake.ui.parts.Screen

/** Past prints and totals. Owner: library. */
@Composable
fun HistoryScreen(ui: Ui) {
    Screen(ui, "History", page = true, scroll = false) { }
}
