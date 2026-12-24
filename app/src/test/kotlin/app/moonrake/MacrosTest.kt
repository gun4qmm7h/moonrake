package app.moonrake

import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.hasScrollToIndexAction
import androidx.compose.ui.test.hasScrollToNodeAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.performScrollToIndex
import androidx.compose.ui.test.performScrollToNode
import app.moonrake.data.SettingsStore
import app.moonrake.ui.Tab
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class MacrosTest : LibraryTest() {
    private val hints = listOf("Moves the printer", "Heats up", "This would run", "This runs once")

    @Test fun `helpers stay hidden, search looks at names and descriptions`() {
        start(Tab.Macros)
        see("LOAD_FILAMENT"); see("Heat and feed filament")
        assertFalse(shows("_CLIENT_EXTRUDE"))
        shoot("macros_list")
        type("Search macros", "fil load")
        see("LOAD_FILAMENT"); see("UNLOAD_FILAMENT"); gone("PRINT_START")
        type("Search macros", "purge")
        see("LINE_PURGE"); see("PRINT_START")
        type("Search macros", "no such")
        see("No match")
        tap("Clear the search")
        see("CANCEL_PRINT")
        nothingSent()
    }

    @Test fun `favorites come first and are remembered`() {
        start(Tab.Macros)
        tapRow("SMART_PARK"); tapTop("Favorite"); back()
        tapRow("LOAD_FILAMENT"); tapTop("Favorite"); back()
        compose.onNode(hasScrollToIndexAction()).performScrollToIndex(0)
        see("Favorites"); see("Other macros")
        shoot("macros_favorites")
        assertEquals(setOf("SMART_PARK", "LOAD_FILAMENT"), graph.settings.now.favorites)
        assertEquals("written to the phone", graph.settings.now.favorites, SettingsStore(graph.context.getSharedPreferences("settings", 0)).now.favorites)
        tapRow("SMART_PARK"); tapTop("Favorite"); back()
        assertEquals(setOf("LOAD_FILAMENT"), graph.settings.now.favorites)
        nothingSent()
    }

    @Test fun `a tap opens the macro, and only Run sends it`() {
        printer.nozzleTemp = 209.0; printer.pace = 5.0
        start(Tab.Macros)
        tapRow("LOAD_FILAMENT")
        see("Default 200"); see("Heats up")
        nothingSent()
        type("TEMP", "210")
        see("LOAD_FILAMENT TEMP=210")
        shoot("macros_parameters")
        tapTop("Run")
        untilSent("LOAD_FILAMENT TEMP=210")
        see("Running")
        see("LOAD_FILAMENT is done")
        gone("Running")
        assertEquals(listOf("LOAD_FILAMENT TEMP=210"), sent)
    }

    @Test fun `defaults are left to the macro, and text that would not survive is refused`() {
        start(Tab.Macros)
        tapRow("SET_PAUSE_NEXT_LAYER")
        see("Default 1"); see("Default PAUSE")
        type("MACRO", "M600; M112")
        see("Klipper cannot take text with")
        top("Run").assertIsNotEnabled()
        type("MACRO", "my macro")
        see("SET_PAUSE_NEXT_LAYER MACRO=\"my macro\"")
        type("MACRO", "")
        tapTop("Run")
        untilSent("SET_PAUSE_NEXT_LAYER")
        assertEquals(1, sent.size)
    }

    @Test fun `it says when a macro moves the printer`() {
        start(Tab.Macros)
        tapRow("ZPROBE")
        see("Moves the printer. Keep your hands clear.")
        back()
        tapRow("TIMELAPSE_RENDER")
        see("Render the timelapse video")
        assertTrue(hints.none { shows(it) })
        nothingSent()
    }

    @Test fun `during a print it asks first`() {
        printer.printing("bracket_v4.gcode", 0.45)
        start(Tab.Macros)
        tapRow("SMART_PARK")
        see("This would run in the middle of the print.")
        shoot("macros_printing")
        tapTop("Run")
        see("Run it during the print?"); see("can spoil it")
        shoot("macros_confirm")
        nothingSent()
        tapTop("Back")
        gone("Run it during the print?")
        nothingSent()
        tapTop("Run"); tapTop("Run")
        untilSent("SMART_PARK")
        printer.pauseNow()
        tapRow("LINE_PURGE") // Not the same one: the note that it is done covers the end of the list.
        see("This would run while the print is paused.")
        tapTop("Run")
        see("Run it during the pause?")
        assertEquals(listOf("SMART_PARK"), sent)
    }

    @Test fun `Klipper's reason is shown when it refuses`() {
        start(Tab.Macros)
        printer.nextError = "Must home axis first"
        tapRow("LINE_PURGE")
        tapTop("Run")
        see("Must home axis first")
        assertFalse(shows("is done"))
    }

    @Test fun `without a connection nothing is sent, not even later`() {
        printer.printing("bracket_v4.gcode", 0.45)
        start(Tab.Macros)
        tapRow("LOAD_FILAMENT")
        type("TEMP", "215")
        tapTop("Run")
        see("Run it during the print?")
        mock.down()
        see("Offline")
        tapTop("Run")
        see("Nothing was sent")
        mock.up()
        reconnected()
        see("LOAD_FILAMENT")
        nothingSent()
        nothingChanged()
    }

    @Test fun `what was typed survives a short loss of the connection`() {
        start(Tab.Macros)
        tapRow("LOAD_FILAMENT")
        type("TEMP", "215")
        mock.down()
        see("Offline")
        mock.up()
        reconnected()
        see("LOAD_FILAMENT TEMP=215")
        nothingSent()
    }

    @Test fun `a short loss of the connection keeps the search and the place in the list`() {
        start(Tab.Macros)
        see("CANCEL_PRINT")
        compose.onNode(hasScrollToNodeAction()).performScrollToNode(hasText("ZPROBE"))
        compose.waitForIdle()
        fun drop() { mock.down(); see("Offline"); mock.up(); reconnected() }
        drop()
        see("ZPROBE")
        assertFalse("the top is out of sight", shows("CANCEL_PRINT"))
        type("Search macros", "print")
        see("CANCEL_PRINT"); gone("ZPROBE")
        drop()
        see("CANCEL_PRINT")
        assertFalse(shows("ZPROBE"))
        tap("Clear the search")
        see("ZPROBE")
        assertFalse("where it was before the search", shows("CANCEL_PRINT"))
    }

    @Test fun `no macros at all`() {
        mock.canned["printer.objects.list"] = mapOf("objects" to printer.objectNames().filterNot { it.startsWith("gcode_macro") })
        start(Tab.Macros)
        see("No macros")
        shoot("macros_none")
    }

    @Test fun `large text`() {
        graph.settings.update { it.copy(favorites = setOf("LOAD_FILAMENT")) }
        start(Tab.Macros, fontScale = 1.6f)
        see("Favorites")
        shoot("macros_large_text")
        tapRow("SET_PAUSE_AT_LAYER")
        see("Not set")
        shoot("macros_parameters_large_text")
    }
}
