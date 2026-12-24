package app.moonrake.ui.print

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import app.moonrake.ui.Ui
import app.moonrake.ui.parts.Live
import app.moonrake.ui.parts.Screen

/** The main screen. Owner: lead. */
@Composable
fun PrintScreen(ui: Ui) {
    val state by ui.state()
    Screen(ui, "Moonrake") {
        Live(ui, state) { _, _ -> }
    }
}
