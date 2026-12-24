package app.moonrake.ui.macros

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import app.moonrake.ui.Ui
import app.moonrake.ui.parts.Live
import app.moonrake.ui.parts.Screen

/** Macros with favorites and parameters. Owner: library. */
@Composable
fun MacrosScreen(ui: Ui) {
    val state by ui.state()
    Screen(ui, "Macros") {
        Live(ui, state) { _, _ -> }
    }
}
