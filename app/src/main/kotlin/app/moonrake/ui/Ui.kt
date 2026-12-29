package app.moonrake.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.moonrake.core.control.MotionLock
import app.moonrake.core.level.LevelState
import app.moonrake.core.session.Outcome
import app.moonrake.core.session.SessionState
import app.moonrake.data.Settings
import app.moonrake.ui.parts.Ask

/** Handed to every screen: the model, navigation, and the one confirmation dialog. See docs/UI.md. */
@Stable
class Ui(val model: AppModel, val nav: Nav) {
    /** The question on screen, if any. */
    var asking: Ask? by mutableStateOf(null)
        private set

    /** Shows a confirmation dialog. Everything that moves, heats, deletes or restarts goes through here. */
    fun ask(question: Ask) { asking = question }
    fun answered() { asking = null }

    /** The "More" sheet is open. */
    var more by mutableStateOf(false)

    /** Which camera is showing, in the status and in full screen. */
    var camera by mutableIntStateOf(0)

    fun say(text: String) = model.say(text)

    /** See [AppModel.act]. */
    fun act(key: String?, then: (Outcome) -> Unit = {}, block: suspend () -> Outcome) = model.act(key, then, block)

    @Composable fun state(): State<SessionState> = model.state.collectAsStateWithLifecycle()
    @Composable fun settings(): State<Settings> = model.settings.collectAsStateWithLifecycle()
    @Composable fun lock(): State<MotionLock> = model.lock.collectAsStateWithLifecycle()
    @Composable fun level(): State<LevelState> = model.guide.state.collectAsStateWithLifecycle()

    /** Keys of actions the printer has not answered yet, see [AppModel.pending]. */
    @Composable fun pending(): State<Map<String, Long>> = model.pending.collectAsStateWithLifecycle()
}
