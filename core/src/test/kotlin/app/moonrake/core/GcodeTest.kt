package app.moonrake.core

import app.moonrake.core.control.Gcode
import app.moonrake.core.control.UnsafeInput
import app.moonrake.core.macros.MacroParam
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test
import java.util.Locale

class GcodeTest {
    private val original: Locale = Locale.getDefault()

    @After fun restore() = Locale.setDefault(original)

    @Test fun `numbers look the same in every language`() {
        for (tag in listOf("en-US", "de-DE", "fr-FR", "ar-EG", "fa-IR", "hi-IN-u-nu-deva", "tr-TR")) {
            Locale.setDefault(Locale.forLanguageTag(tag))
            assertEquals(tag, "SET_GCODE_OFFSET Z_ADJUST=-0.025 MOVE=1", Gcode.zAdjust(-0.025, 0.0, true))
            assertEquals(tag, "SAVE_GCODE_STATE NAME=_moonrake\nG91\nG1 X-0.1 F6000\nRESTORE_GCODE_STATE NAME=_moonrake", Gcode.jog('x', -0.1, 100.0))
            assertEquals(tag, "SAVE_GCODE_STATE NAME=_moonrake\nM83\nG1 E12.5 F300\nRESTORE_GCODE_STATE NAME=_moonrake", Gcode.extrude(12.5, 5.0, 100.0, 53.2))
            assertEquals(tag, "SET_HEATER_TEMPERATURE HEATER=heater_bed TARGET=60", Gcode.heater("heater_bed", 60.0, 110.0))
            assertEquals(tag, "G28 X Y", Gcode.home("xy"))
        }
    }

    @Test fun `no exponents and no negative zero`() {
        assertEquals("0.0000001", Gcode.decimal(1e-7, 7))
        assertEquals("100000", Gcode.decimal(1e5, 2))
        assertEquals("0", Gcode.decimal(-0.0004, 3))
        assertEquals("0.05", Gcode.decimal(0.05, 3))
        assertEquals("-0.05", Gcode.decimal(-0.05, 2))
    }

    @Test fun `values are kept within the printer's limits`() {
        assertEquals("SET_HEATER_TEMPERATURE HEATER=extruder TARGET=260", Gcode.heater("extruder", 999.0, 260.0))
        assertEquals("SET_HEATER_TEMPERATURE HEATER=extruder TARGET=0", Gcode.heater("extruder", -5.0, 260.0))
        assertEquals("M106 S255", Gcode.fan(3.0))
        assertEquals("M106 S0", Gcode.fan(-1.0))
        assertEquals("M106 S128", Gcode.fan(0.5))
        assertEquals("M220 S300", Gcode.speed(9999))
        assertEquals("M220 S10", Gcode.speed(0))
        assertEquals("M221 S150", Gcode.flow(400))
        assertEquals("a step is at most 0.1 mm", "SET_GCODE_OFFSET Z_ADJUST=0.1 MOVE=1", Gcode.zAdjust(5.0, 0.0, true))
        assertEquals("the total stays within 2 mm", "SET_GCODE_OFFSET Z_ADJUST=0.02 MOVE=1", Gcode.zAdjust(0.05, 1.98, true))
        assertEquals("not homed: change it without moving", "SET_GCODE_OFFSET Z_ADJUST=0.05 MOVE=0", Gcode.zAdjust(0.05, 0.0, false))
    }

    @Test fun `without a known limit no heater is switched on`() {
        assertThrows(UnsafeInput::class.java) { Gcode.heater("extruder", 200.0, null) }
        assertThrows(UnsafeInput::class.java) { Gcode.heater("extruder", Double.NaN, 260.0) }
        assertThrows(UnsafeInput::class.java) { Gcode.heater("extruder TARGET=300", 200.0, 260.0) }
        assertThrows(UnsafeInput::class.java) { Gcode.fan(Double.POSITIVE_INFINITY) }
    }

    @Test fun `extrusion respects length and speed limits`() {
        assertEquals("SAVE_GCODE_STATE NAME=_moonrake\nM83\nG1 E-100 F3192\nRESTORE_GCODE_STATE NAME=_moonrake", Gcode.extrude(-500.0, 100.0, 100.0, 53.2))
    }

    @Test fun `jogs stop at the limits and never go below the bed`() {
        assertEquals(10.0, Gcode.jogDistance('X', 10.0, 100.0, 0.0, 235.0), 1e-9)
        assertEquals(5.0, Gcode.jogDistance('X', 10.0, 230.0, 0.0, 235.0), 1e-9)
        assertEquals(0.0, Gcode.jogDistance('X', 10.0, 235.0, 0.0, 235.0), 1e-9)
        assertEquals("the config allows -3, a jog does not", -2.0, Gcode.jogDistance('Z', -10.0, 2.0, -3.0, 250.0), 1e-9)
        assertEquals("below zero already: only up is allowed", 0.0, Gcode.jogDistance('Z', -1.0, -1.0, -3.0, 250.0), 1e-9)
        assertEquals(0.5, Gcode.jogDistance('Z', 0.5, -1.0, -3.0, 250.0), 1e-9)
        assertEquals(0.0, Gcode.jogDistance('Z', Double.NaN, 1.0, 0.0, 250.0), 1e-9)
        assertEquals(0.0, Gcode.jogDistance('Y', 10.0, 1.0, 0.0, 0.0), 1e-9)
    }

    @Test fun `homing takes only real axes`() {
        assertEquals("G28", Gcode.home())
        assertEquals("G28", Gcode.home("xyz"))
        assertEquals("G28 Z", Gcode.home("z"))
        assertThrows(UnsafeInput::class.java) { Gcode.home("E") }
        assertThrows(UnsafeInput::class.java) { Gcode.home("X\nM112") }
    }

    @Test fun `names cannot smuggle in a second command`() {
        for (bad in listOf("A\nM112", "A\rM112", "A\u2028M112", "A\u0000", "A;M112", "A # b", "A*1", "")) {
            assertThrows(bad, UnsafeInput::class.java) { Gcode.exclude(bad) }
            assertThrows(bad, UnsafeInput::class.java) { Gcode.meshLoad(bad) }
        }
        assertEquals("EXCLUDE_OBJECT NAME=PEG_1", Gcode.exclude("PEG_1"))
        assertEquals("EXCLUDE_OBJECT NAME=\"MY PART\"", Gcode.exclude("MY PART"))
        assertEquals("EXCLUDE_OBJECT NAME=\"A\\\" NAME=B\"", Gcode.exclude("A\" NAME=B"))
        assertEquals("EXCLUDE_OBJECT NAME=\"A\\\\\"", Gcode.exclude("A\\"))
        assertEquals("EXCLUDE_OBJECT NAME=\"IT'S\"", Gcode.exclude("IT'S"))
    }

    @Test fun `file names that could break out of the command are refused`() {
        for (bad in listOf("a\\\" M112=\"b.gcode", "a\nM112.gcode", "a;b.gcode", "a#b.gcode", "a*b.gcode", "a\\b.gcode", "../printer.cfg", "x/../../y.gcode", "", "  ")) {
            assertThrows(bad, UnsafeInput::class.java) { Gcode.filePath(bad) }
        }
        assertEquals("sub folder/M\u00FCller's part (2).gcode", Gcode.filePath("/sub folder/M\u00FCller's part (2).gcode"))
        assertEquals("Moonraker escapes these itself", "the \"best\" part.gcode", Gcode.filePath("the \"best\" part.gcode"))
    }

    @Test fun `the console takes one line at a time`() {
        assertEquals("G28 X", Gcode.console("  G28 X \n"))
        assertThrows(UnsafeInput::class.java) { Gcode.console("G28\nM112") }
        assertThrows(UnsafeInput::class.java) { Gcode.console("   ") }
        assertThrows(UnsafeInput::class.java) { Gcode.console("G28\u0007") }
    }

    @Test fun `macro parameters are quoted, and empty ones left to the macro`() {
        val known = listOf(MacroParam("TEMP", "200"), MacroParam("NAME", null))
        assertEquals("LOAD_FILAMENT", Gcode.macro("LOAD_FILAMENT"))
        assertEquals("LOAD_FILAMENT TEMP=210", Gcode.macro("LOAD_FILAMENT", mapOf("NAME" to " ", "TEMP" to "210"), known))
        assertEquals("LOAD_FILAMENT NAME=\"a b\"", Gcode.macro("LOAD_FILAMENT", mapOf("NAME" to "a b"), known))
        assertThrows(UnsafeInput::class.java) { Gcode.macro("LOAD FILAMENT") }
        assertThrows(UnsafeInput::class.java) { Gcode.macro("X", mapOf("A B" to "1")) }
        assertThrows(UnsafeInput::class.java) { Gcode.macro("X", mapOf("A" to "1\nM112")) }
    }
}
