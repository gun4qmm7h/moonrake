package app.moonrake.ui.move

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import app.moonrake.ui.Ui
import app.moonrake.ui.parts.Live
import app.moonrake.ui.parts.Screen

/** Jogging, homing, extruding and filament. Owner: bed. */
@Composable
fun MoveScreen(ui: Ui) {
    val state by ui.state()
    Screen(ui, "Move") {
        Live(ui, state) { _, _ -> }
    }
}
