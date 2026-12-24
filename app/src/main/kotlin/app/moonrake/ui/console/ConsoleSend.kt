package app.moonrake.ui.console

import app.moonrake.core.control.Caution
import app.moonrake.core.control.Commands
import app.moonrake.core.control.Gcode
import app.moonrake.core.control.UnsafeInput
import app.moonrake.core.model.PrintState
import app.moonrake.ui.Ui
import app.moonrake.ui.parts.Ask
import app.moonrake.ui.parts.Asks

/** Sends what has been typed, and asks first when it moves, stops or restarts something or a print is running. */
internal fun submit(ui: Ui, onSent: () -> Unit) {
    val model = ui.model.console
    val line = try { Gcode.console(model.draft.text) } catch (e: UnsafeInput) { return model.note(e.message.orEmpty()) }
    // The state can change while the question is on screen. If that calls for a different one, it is asked as well.
    fun go(asked: Caution) {
        val state = ui.model.state.value
        val caution = Commands.caution(line, state.status?.print?.state, state.info)
        if (caution == Caution.None || caution == asked) { model.send(line); onSent() } else ui.ask(question(ui, line, caution, state.status?.print?.state) { go(caution) })
    }
    go(Caution.None)
}

private fun question(ui: Ui, line: String, caution: Caution, print: PrintState?, go: () -> Unit): Ask {
    val short = if (line.length <= 60) line else line.take(60) + "\u2026"
    return when (caution) {
        // The same question as for the button at the top. The line itself still goes through the console.
        Caution.Stops -> Asks.stop(ui).let { Ask(it.title, it.text, it.yes, it.danger, it.no, go) }
        Caution.Restarts -> Ask(
            "Restart Klipper?",
            if (print?.active == true) "$short restarts Klipper. The running print is lost." else "$short restarts Klipper. The heaters switch off, and the printer has to be homed again.",
            "Restart", danger = print?.active == true, onYes = go,
        )
        Caution.WhilePrinting ->
            if (print == PrintState.Paused) Ask("Send it during the pause?", "$short takes effect while the print is paused. Make sure that it leaves the print alone.", "Send", onYes = go)
            else Ask("Send it during the print?", "$short takes effect in the middle of the print and can spoil it.", "Send", danger = true, onYes = go)
        Caution.Moves, Caution.None -> Ask("Send $short?", "The printer moves right away. Keep your hands clear and make sure nothing is in the way.", "Send", onYes = go)
    }
}
