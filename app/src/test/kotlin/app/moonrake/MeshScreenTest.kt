package app.moonrake

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.click
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTouchInput
import app.moonrake.core.level.LevelStep
import app.moonrake.core.level.MeshStep
import app.moonrake.ui.Page
import app.moonrake.ui.bed.HeatScale
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.robolectric.annotation.Config
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin

class MeshScreenTest : UiTest() {
    private fun grid(n: Int = 7, f: (x: Double, y: Double) -> Double) = (0 until n).map { r -> (0 until n).map { c -> f(c / (n - 1.0), r / (n - 1.0)) } }
    private fun open(fontScale: Float = 1f) = start(page = Page.Bed, fontScale = fontScale)
    private val map get() = compose.onNode(hasContentDescription("Height map of the bed", substring = true))

    /** Leans to the back right, with a slight dent. */
    private val tilted = grid { x, y -> 0.22 * x + 0.17 * y - 0.19 - 0.05 * sin(Math.PI * x) * sin(Math.PI * y) }
    private val warped = grid { x, y -> 0.12 - 0.30 * sin(Math.PI * x) * sin(Math.PI * y) + 0.02 * x }

    @Test fun `every square can be read, and lighter always means higher`() {
        fun contrast(a: Color, b: Color): Float { val x = a.luminance(); val y = b.luminance(); return (max(x, y) + 0.05f) / (min(x, y) + 0.05f) }
        var last = -1f
        for (i in 0..200) {
            val c = HeatScale.color(i / 200f)
            assertTrue("contrast at $i", contrast(HeatScale.ink(c), c) >= 4.5f)
            assertTrue("lightness rises at $i", c.luminance() >= last)
            last = c.luminance()
        }
    }

    @Test fun `a tilted bed leads to the knobs`() {
        printer.setMesh("default", tilted)
        open()
        see("Mostly tilt: ")
        see("\u22120.19")
        see("0.39 mm")
        map.assertExists()
        compose.onNode(hasContentDescription("Lowest \u22120.19 mm, at the front left. Highest +0.20 mm, at the back right.", substring = true)).assertExists()
        shoot("mesh_tilt")
        // A tap on a square gives its exact height and spot.
        map.performTouchInput { click(Offset(width - 5f, 5f)) }
        see("X 190, Y 215: +0.200 mm")
        shoot("mesh_picked")
        map.performTouchInput { click(Offset(width - 5f, 5f)) }
        gone("X 190, Y 215")
        tap("Level the bed")
        assertEquals(Page.Level, nav.page)
        nothingSent()
    }

    @Test fun `warp is told apart from tilt`() {
        printer.setMesh("default", warped)
        open()
        see("The bed is level. What is left is 0.3")
        gone("Level the bed")
        shoot("mesh_warp")
    }

    @Test fun `a flat bed looks flat, and an adaptive mesh says what it covers`() {
        printer.setMesh("adaptive-1", grid(5) { x, y -> 0.01 * x - 0.008 * y })
        open()
        see("The bed is flat to within 0.02 mm. Nothing to fix.")
        see("covers only the area of one print")
        shoot("mesh_flat")
    }

    @Test fun `a fine mesh is still a picture`() {
        printer.setMesh("default", grid(15) { x, y -> 0.2 * x * y - 0.1 * sin(6 * x) })
        open()
        see("Highest")
        shoot("mesh_fine")
    }

    @Test fun `measuring asks first, counts, and saving is a separate question`() {
        printer.pace = 12.0
        open()
        see("No mesh loaded")
        shoot("mesh_none")
        tap("Measure a mesh")
        see("The printer homes and then probes the bed at 49 points")
        see("The bed is cold.")
        nothingSent()
        shoot("mesh_confirm")
        tap("Start measuring")
        until("it is halfway") { (graph.model.mesh.step.value as? MeshStep.Probing)?.let { it.done >= 20 } == true }
        see("of 49 points")
        shoot("mesh_measuring")
        see("Not saved yet")
        shoot("mesh_unsaved")
        assertEquals(listOf("G28", "BED_MESH_CALIBRATE"), sent)
        tap("Save")
        see("Save and restart Klipper?")
        see("the printer has to home again")
        shoot("mesh_save")
        assertEquals("nothing saved without the answer", listOf("G28", "BED_MESH_CALIBRATE"), sent)
        tap("Save and restart")
        untilSent("SAVE_CONFIG")
        see("Klipper does not load a saved mesh by itself")
        shoot("mesh_after_save")
        tap("Load \u201Cdefault\u201D")
        untilSent("BED_MESH_PROFILE LOAD=default")
        see("Lowest")
        gone("Not saved yet")
    }

    @Test fun `look but do not touch while printing`() {
        printer.setMesh("default", tilted)
        printer.saveConfigPending = true
        printer.printing("bracket_v4.gcode", 0.45)
        open()
        see("Mostly tilt")
        see("Not while a print is running")
        button("Save").assertIsNotEnabled()
        button("Measure again").assertIsNotEnabled()
        map.performScrollTo()
        shoot("mesh_printing")
        nothingSent()
    }

    @Test fun `a failing probe is explained`() {
        printer.pace = 60.0
        printer.failProbeIn = 9
        open()
        tap("Measure a mesh"); tap("Start measuring")
        see("The probe did not touch the bed")
        see("No trigger on probe after full movement")
        shoot("mesh_error")
        tap("Not now")
        see("No mesh loaded")
        button("Measure a mesh").assertIsEnabled()
    }

    @Test fun `a mesh from before the knobs were turned does not count any more`() {
        printer.setMesh("default", tilted)
        printer.pace = 100.0
        open()
        see("Mostly tilt")
        fun measure() {
            val before = graph.guide.state.value.current
            until("the printer is ready") { graph.session.state.value.status?.busy == false }
            graph.guide.measure()
            until("knobs are measured") { graph.guide.state.value.let { it.step == LevelStep.Results && it.current !== before } }
        }
        measure()
        see("Mostly tilt")
        printer.tilt(0.0, 0.0, 0.0, 0.0)
        measure()
        see("The bed was leveled after this mesh was measured")
        shoot("mesh_outdated")
        until("the printer is ready") { graph.session.state.value.status?.busy == false }
        tap("Measure a new mesh"); tap("Start measuring")
        gone("The bed was leveled after")
        see("Not saved yet")
    }

    @Test fun `other unsaved settings are not mistaken for this mesh`() {
        printer.setMesh("default", warped)
        printer.saveConfigPending = true
        printer.pendingSections = listOf("extruder")
        open()
        see("The bed is level.")
        button("Measure a new mesh").assertIsEnabled()
        assertTrue(!shows("Not saved yet"))
    }

    @Test fun `large text`() {
        printer.setMesh("default", tilted)
        open(fontScale = 1.6f)
        see("Mostly tilt")
        shoot("mesh_large_text")
    }

    @Config(qualifiers = ON_ITS_SIDE)
    @Test fun `on its side`() {
        printer.setMesh("default", tilted)
        open()
        see("Mostly tilt: ")
        shoot("mesh_landscape")
        button("Measure a new mesh").performScrollTo()
        shoot("mesh_landscape_end")
    }
}
