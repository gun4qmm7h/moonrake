package app.moonrake

import app.moonrake.core.rpc.LinkError
import app.moonrake.core.session.Link
import app.moonrake.core.session.SessionState
import app.moonrake.ui.Tab
import app.moonrake.ui.parts.LinkText
import kotlinx.coroutines.launch
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Mistakes in the app itself are shown and do not end it. */
class FaultTest : LibraryTest() {
    @Test fun `an error in the background is shown, and the app goes on`() {
        start()
        graph.scope.launch { throw ExceptionInInitializerError(IllegalStateException("test")) }
        see("Moonrake failed to finish something in the background. That is a mistake in the app (IllegalStateException).")
        printer.nozzleTarget = 215.0
        until("new values still come in") { graph.session.state.value.status?.nozzle?.target == 215.0 }
    }

    @Test fun `it is still there to be read when the app is opened later`() {
        graph.faults.note("look at the print", NoClassDefFoundError("test"))
        start()
        see("Moonrake failed to look at the print.")
    }

    @Test fun `an action that breaks inside the app says so, and can be tried again`() {
        start()
        compose.runOnIdle { graph.model.act("test") { throw NoClassDefFoundError("test") } }
        see("Check the printer before trying again.")
        assertTrue(graph.model.pending.value.isEmpty())
    }

    @Test fun `a macro that cannot be read says so, and can still be run`() {
        val odd = "{params.A" + "|int".repeat(50_000) + "}" // Too much for the pattern engine of this machine.
        mock.canned["printer.objects.list"] = mapOf("objects" to printer.objectNames() + "gcode_macro ODD")
        mock.canned["printer.objects.query"] = mapOf("status" to mapOf("configfile" to mapOf("settings" to mapOf("gcode_macro odd" to mapOf("gcode" to odd)))))
        start(Tab.Macros)
        press("ODD")
        see("Moonrake failed to read this macro. It may move the printer or heat it up.")
        shoot("macros_unread")
        tapTop("Run")
        untilSent("ODD")
    }

    @Test fun `a connection that breaks inside the app is not blamed on the network`() {
        val words = LinkText.of(SessionState(Link.Waiting(LinkError.Other, 0, 1, "PatternSyntaxException")), "printer.local:7125", blocked = true)
        assertEquals("Something went wrong", words.title)
        assertEquals("Moonrake cannot use the connection to printer.local:7125. That is a mistake in the app, not in the printer. It keeps trying. (PatternSyntaxException)", words.text)
    }
}
