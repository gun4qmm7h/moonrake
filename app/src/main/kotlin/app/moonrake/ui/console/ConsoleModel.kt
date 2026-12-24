package app.moonrake.ui.console

import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.TextFieldValue
import app.moonrake.core.console.ConsoleFeed
import app.moonrake.core.console.ConsoleLine
import app.moonrake.core.console.ConsoleState
import app.moonrake.core.session.Outcome
import app.moonrake.ui.AppModel
import app.moonrake.ui.onNewPrinter
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch

/** Collects console lines while the app is connected, also when another tab is showing. */
@Stable
class ConsoleModel(private val app: AppModel) {
    private val feed = ConsoleFeed(app.session, app.scope)
    val state: StateFlow<ConsoleState> get() = feed.state

    /** Typed but not sent. Survives a visit to another tab. */
    var draft by mutableStateOf(TextFieldValue())

    /** Lines that the printer has not answered yet, oldest first. */
    var running by mutableStateOf(emptyList<String>())
        private set

    /** The last line that was there when the console was closed. */
    var seen by mutableLongStateOf(0)
        private set

    fun read() { seen = newest }

    /** While the console is on screen, it shows by itself what went wrong. Otherwise the bar at the bottom does. */
    @Volatile var onScreen = false

    init {
        app.onNewPrinter { feed.forget(); draft = TextFieldValue() }
        app.scope.launch { app.settings.map { it.hideTemperatures }.distinctUntilChanged().collect(feed::skipTemperatures) }
    }

    /** Runs while the console is on screen. */
    suspend fun follow() = feed.follow()
    fun again() = feed.again()

    /** Puts a line into the field, ready to be changed or sent. */
    fun fill(line: String) { draft = TextFieldValue(line, TextRange(line.length)) }

    /**
     * Sends [line] once and empties the field at the same moment, so a double tap cannot send it twice. A line that did not
     * leave the phone goes back into the field. It is never sent later by itself.
    */
    fun send(line: String) {
        val last = newest
        draft = TextFieldValue()
        running = running + line
        var outcome: Outcome = Outcome.Done
        app.act(null, {
            running = running - line
            if (outcome is Outcome.NotSent && draft.text.isEmpty()) fill(line)
        }) {
            outcome = app.controls.console(line)
            explain(outcome, last)
            if (onScreen) Outcome.Done else outcome
        }
    }

    /** Says in the console that something was not possible. */
    fun note(text: String) = feed.note(text)

    private suspend fun explain(outcome: Outcome, last: Long) {
        val text = outcome.text ?: return
        // Mostly Klipper itself has said why it refuses, on a line of its own that takes a moment to get here.
        if (outcome is Outcome.Refused) {
            delay(150)
            if (state.value.lines.any { it.id > last && it.kind == ConsoleLine.Kind.Error }) return
        }
        note(text)
    }

    private val newest: Long get() = state.value.lines.lastOrNull()?.id ?: 0
}
