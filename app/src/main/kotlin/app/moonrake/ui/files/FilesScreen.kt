package app.moonrake.ui.files

import androidx.compose.runtime.Composable
import app.moonrake.ui.Ui
import app.moonrake.ui.parts.Screen

/** Folders and files on the printer. Works whenever Moonraker is online, even if Klipper is not. Owner: library. */
@Composable
fun FilesScreen(ui: Ui) {
    Screen(ui, "Files", scroll = false) { }
}
