package app.moonrake.ui.bed

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import app.moonrake.ui.Ui
import app.moonrake.ui.parts.Live
import app.moonrake.ui.parts.Screen

/** Height map of the bed, calibrating and saving it. Owner: bed. */
@Composable
fun MeshScreen(ui: Ui) {
    val state by ui.state()
    Screen(ui, "Bed mesh", page = true) {
        Live(ui, state) { _, _ -> }
    }
}
