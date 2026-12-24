package app.moonrake.ui.bed

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import app.moonrake.ui.Ui
import app.moonrake.ui.parts.Live
import app.moonrake.ui.parts.Screen

/** Guided leveling: which knobs to turn, which way and how far. Owner: bed. */
@Composable
fun LevelScreen(ui: Ui) {
    val state by ui.state()
    Screen(ui, "Level the bed", page = true) {
        Live(ui, state) { _, _ -> }
    }
}
