package app.moonrake.ui.camera

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import app.moonrake.ui.Ui
import app.moonrake.ui.parts.Live
import app.moonrake.ui.parts.Screen

/** Live picture. Owner: lead. */
@Composable
fun CameraScreen(ui: Ui) {
    val state by ui.state()
    Screen(ui, "Camera", page = true) {
        Live(ui, state) { _, _ -> }
    }
}
