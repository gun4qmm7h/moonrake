package app.moonrake.ui.skip

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import app.moonrake.ui.Ui
import app.moonrake.ui.parts.Live
import app.moonrake.ui.parts.Screen

/** Bed map of the objects in the running print. Owner: bed. */
@Composable
fun SkipScreen(ui: Ui) {
    val state by ui.state()
    Screen(ui, "Skip an object", page = true) {
        Live(ui, state) { _, _ -> }
    }
}
