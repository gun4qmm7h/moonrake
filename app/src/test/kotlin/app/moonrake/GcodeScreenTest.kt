package app.moonrake

import android.net.ConnectivityManager
import android.net.NetworkInfo
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeLeft
import androidx.compose.ui.test.swipeRight
import app.moonrake.mock.Flavor
import app.moonrake.mock.Slicer
import app.moonrake.ui.Nav
import app.moonrake.ui.Page
import app.moonrake.ui.Tab
import app.moonrake.ui.gcode.Shown
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowNetworkInfo

/** The G-code view of the Print tab. There is no graphics chip here, so the pictures show the flat view. PainterTest draws in 3D. */
class GcodeScreenTest : UiTest() {
    private val made = Slicer().slice(Slicer.bracket())
    private val model get() = graph.model.gcode
    private fun flat() = compose.runOnIdle { model.flat = "The graphics chip could not start." }
    private fun loaded(file: String) = until("$file is loaded") { (model.shown.value as? Shown.Ready)?.file == file }

    /** Otherwise the phone of the tests is on mobile data. */
    @Before fun wifi() = network(ConnectivityManager.TYPE_WIFI)

    private fun network(type: Int) {
        val c = RuntimeEnvironment.getApplication().getSystemService(ConnectivityManager::class.java)
        @Suppress("DEPRECATION") shadowOf(c).setActiveNetworkInfo(ShadowNetworkInfo.newInstance(NetworkInfo.DetailedState.CONNECTED, type, 0, true, NetworkInfo.State.CONNECTED))
    }

    @Test fun `follows the print, and shows any layer`() {
        printer.give("bracket_v4.gcode", made)
        printer.printing("bracket_v4.gcode", 0.45)
        start(); tap("G-code")
        loaded("bracket_v4.gcode")
        see("at the nozzle")
        shoot("gcode_live")
        val layer = made.steps[made.at(0.45 * made.seconds)].layer
        until("the layer at the nozzle, about $layer of ${made.layers}") { (layer - 1..layer + 2).any { shows("$it / ${made.layers}") } }
        flat()
        see("one layer from above")
        shoot("gcode_flat")
        tap("Layer, less")
        gone("at the nozzle")
        tap("Live")
        see("at the nozzle")
        tap("Ghost"); assertEquals(false, model.rest)
        nothingSent()
    }

    @Test fun `a preview from the file list, and back to the print`() {
        printer.give("bracket_v4.gcode", made)
        printer.give("cable_clip.gcode", Slicer(Flavor.Cura).slice(Slicer.bracket(6.0)))
        printer.printing("bracket_v4.gcode", 0.2)
        start(Tab.Files)
        tap("cable_clip"); see("Print time")
        shoot("files_detail")
        tap("Preview")
        assertEquals(Tab.Gcode, nav.tab)
        tap("Status"); assertEquals(Tab.Print, nav.tab)
        tap("G-code"); assertEquals(Tab.Gcode, nav.tab)
        loaded("cable_clip.gcode")
        see("30 / 30"); flat()
        shoot("gcode_preview")
        tap("Show the print")
        loaded("bracket_v4.gcode"); see("at the nozzle")
        nothingSent()
    }

    @Test fun `a swipe switches between the views, but not on the picture or the slider`() {
        printer.give("bracket_v4.gcode", made); printer.printing("bracket_v4.gcode", 0.45)
        start()
        text("Nozzle").performTouchInput { swipeLeft() }
        until("the G-code view is shown") { nav.tab == Tab.Gcode }
        loaded("bracket_v4.gcode")
        text("The print in 3D").performTouchInput { swipeRight() }
        compose.waitForIdle(); assertEquals(Tab.Gcode, nav.tab)
        compose.onNode(hasContentDescription("Layer")).performTouchInput { swipeRight() }
        compose.waitForIdle(); assertEquals(Tab.Gcode, nav.tab)
        see("100 / 100")
        text("mm high").performTouchInput { swipeRight(startX = 0f, endX = 900f) }
        until("the status is shown") { nav.tab == Tab.Print }
        see("Nozzle"); gone("mm high")
        nothingSent()
    }

    @Test fun `says what is wrong`() {
        start(Tab.Gcode)
        see("Nothing to show yet")
        shoot("gcode_empty")
        compose.runOnIdle { model.pick("old_test.gcode") }
        see("no longer on the printer")
        shoot("gcode_missing")
        printer.give("old_test.gcode", made)
        tap("Try again")
        loaded("old_test.gcode")
    }

    @Test fun `asks before it loads something huge`() {
        printer.files.add(0, app.moonrake.mock.MockFile("huge.gcode", 90_000_000, meta = mapOf("size" to 90_000_000)))
        start(Tab.Gcode)
        compose.runOnIdle { model.pick("huge.gcode") }
        see("Load this file?")
        shoot("gcode_ask")
        printer.files.add(0, app.moonrake.mock.MockFile("vast.gcode", 900_000_000, meta = mapOf("size" to 900_000_000)))
        compose.runOnIdle { model.pick("vast.gcode") }
        see("too much for a phone")
    }

    @Test fun `asks before it uses mobile data`() {
        network(ConnectivityManager.TYPE_MOBILE)
        printer.give("bracket_v4.gcode", made); printer.printing("bracket_v4.gcode", 0.45)
        start(Tab.Gcode)
        see("may cost money")
        tap("Load"); loaded("bracket_v4.gcode")
    }

    @Config(qualifiers = "w914dp-h411dp-land-420dpi")
    @Test fun landscape() {
        printer.give("bracket_v4.gcode", made); printer.printing("bracket_v4.gcode", 0.45)
        start(Tab.Gcode); loaded("bracket_v4.gcode"); flat()
        see("at the nozzle"); shoot("gcode_landscape")
    }

    @Test fun `large text`() {
        printer.give("bracket_v4.gcode", made); printer.printing("bracket_v4.gcode", 0.45)
        start(Tab.Gcode, fontScale = 1.6f); loaded("bracket_v4.gcode"); flat()
        see("at the nozzle"); shoot("gcode_large_text")
    }

    @Test fun `errors in the console are marked until it has been opened`() {
        start()
        printer.onResponse("!! Must home axis first")
        tap("More, new errors in the console")
        see("New errors"); shoot("more_new_errors")
        tap("Console")
        assertEquals(Page.Console, nav.page)
        see("Must home axis first")
        tap("Back")
        button("More")
    }

    @Test fun `a saved tab that is gone leads to the first one`() {
        val nav = Nav.Saver.restore(listOf("Console", "History", "Gone"))!!
        assertEquals(Tab.Print, nav.tab)
        assertTrue(nav.page == Page.History)
    }
}
