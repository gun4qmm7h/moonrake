package app.moonrake.core

import app.moonrake.core.model.MoonJson
import app.moonrake.core.model.PrintState
import app.moonrake.core.model.PrinterInfo
import app.moonrake.core.model.Point
import app.moonrake.core.model.StatusTree
import app.moonrake.core.model.obj
import kotlinx.serialization.json.JsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

internal fun json(text: String): JsonObject = MoonJson.parseToJsonElement(text).obj()!!

class StatusTest {
    private val full = json(
        """{"print_stats":{"filename":"a.gcode","total_duration":10.5,"print_duration":4,"filament_used":12.5,"state":"printing","message":"","info":{"total_layer":null,"current_layer":null}},
        "extruder":{"temperature":210.1,"target":210,"power":0.5,"can_extrude":true},"heater_bed":{"temperature":60,"target":60,"power":0.2},
        "toolhead":{"homed_axes":"xyz","axis_minimum":[0,0,-3,0],"axis_maximum":[235,235,250,0],"position":[1,2,3,4],"extruder":"extruder"},
        "gcode_move":{"speed_factor":1,"extrude_factor":0.95,"homing_origin":[0,0,-0.05,0],"gcode_position":[1,2,1.96,9]},
        "exclude_object":{"objects":[{"name":"A","center":[95,110],"polygon":[[90,105],[99,105],[99,114]]},{"name":"B"}],"excluded_objects":["B"],"current_object":"A"},
        "filament_switch_sensor fs_test":{"filament_detected":false,"enabled":true}}""",
    )

    @Test fun `an update replaces the named fields and keeps the rest`() {
        val t = StatusTree()
        t.reset(full)
        val s = t.merge(json("""{"extruder":{"temperature":211.4},"print_stats":{"print_duration":5}}"""))
        assertEquals(211.4, s.nozzle!!.temperature!!, 0.0)
        assertEquals("the target was not in the update", 210.0, s.nozzle!!.target!!, 0.0)
        assertEquals(true, s.nozzle!!.canExtrude)
        assertEquals(5.0, s.print.printDuration, 0.0)
        assertEquals("a.gcode", s.print.filename)
        assertEquals(PrintState.Printing, s.print.state)
        assertEquals(60.0, s.bed!!.target!!, 0.0)
    }

    @Test fun `lists and nested objects are replaced whole, not mixed`() {
        val t = StatusTree()
        t.reset(full)
        val s = t.merge(json("""{"exclude_object":{"excluded_objects":["A","B"],"current_object":null},"print_stats":{"info":{"total_layer":50,"current_layer":3}}}"""))
        assertEquals(setOf("A", "B"), s.exclude.excluded)
        assertNull(s.exclude.current)
        assertEquals(2, s.exclude.objects.size)
        assertEquals(50, s.print.totalLayer)
    }

    @Test fun `a fresh start forgets everything from before`() {
        val t = StatusTree()
        t.reset(full)
        val s = t.reset(json("""{"print_stats":{"state":"standby"}}"""))
        assertEquals(PrintState.Standby, s.print.state)
        assertEquals("", s.print.filename)
        assertTrue(s.heaters.isEmpty())
        assertTrue(s.sensors.isEmpty())
        assertTrue(s.exclude.objects.isEmpty())
    }

    @Test fun `odd and missing values do not break anything`() {
        val s = StatusTree().reset(
            json(
                """{"extruder":{"temperature":null,"target":"hot"},"toolhead":{"position":[1,null,3]},"virtual_sdcard":{"progress":7},
                "print_stats":{"state":"dancing"},"bed_mesh":{"probed_matrix":[[]]},"unknown":{"x":1},"fan":5,"gcode_move":{"homing_origin":[]}}""",
            ),
        )
        assertNull(s.nozzle!!.temperature)
        assertNull(s.nozzle!!.target)
        assertTrue(s.toolhead.position.isEmpty())
        assertEquals(1.0, s.sd.progress, 0.0)
        assertEquals(PrintState.Standby, s.print.state)
        assertFalse(s.mesh.loaded)
        assertNull(s.move.zOffset)
    }

    @Test fun `values the app shows are read correctly`() {
        val s = StatusTree().reset(full)
        assertEquals(-0.05, s.move.zOffset!!, 0.0)
        assertEquals(1.96, s.move.gcodePosition[2], 0.0)
        assertTrue(s.toolhead.allHomed)
        assertEquals(Point(95.0, 110.0), s.exclude.objects[0].center)
        assertNull(s.exclude.objects[1].center)
        assertEquals("fs_test", s.sensors.single().name)
        assertEquals(false, s.sensors.single().detected)
    }

    @Test fun `the mesh keeps front to back and left to right`() {
        val s = StatusTree().reset(json("""{"bed_mesh":{"profile_name":"default","mesh_min":[15,15],"mesh_max":[190,215],"probed_matrix":[[1,2,3],[4,5,6]],"profiles":{"default":{},"pei":{}}}}"""))
        assertEquals(2.0, s.mesh.probed[0][1], 0.0)
        assertEquals(4.0, s.mesh.probed[1][0], 0.0)
        assertEquals(listOf("default", "pei"), s.mesh.profiles)
        val uneven = StatusTree().reset(json("""{"bed_mesh":{"probed_matrix":[[1,2,3],[4,5]]}}"""))
        assertFalse(uneven.mesh.loaded)
    }

    @Test fun `busy means G-code outside a print`() {
        fun busy(idle: String, print: String) = StatusTree().reset(json("""{"idle_timeout":{"state":"$idle"},"print_stats":{"state":"$print"}}""")).busy
        assertTrue(busy("Printing", "standby"))
        assertTrue(busy("Printing", "complete"))
        assertFalse(busy("Printing", "printing"))
        assertFalse(busy("Ready", "standby"))
        assertFalse(busy("Idle", "standby"))
    }

    @Test fun `limits and abilities come from the printer`() {
        val info = PrinterInfo.read(
            listOf("extruder", "heater_bed", "fan", "bltouch", "bed_mesh", "screws_tilt_adjust", "filament_switch_sensor fs_test"),
            json(
                """{"extruder":{"max_temp":260,"min_extrude_temp":170,"max_extrude_only_distance":100,"max_extrude_only_velocity":53.2},"heater_bed":{"max_temp":110},
                "printer":{"max_velocity":200,"max_z_velocity":5},"bltouch":{"x_offset":-41.5,"y_offset":-7,"z_offset":0.43},
                "bed_mesh":{"mesh_min":[15,15],"mesh_max":[190,215],"probe_count":[7,7]},
                "screws_tilt_adjust":{"screw1":[73,38.5],"screw1_name":"front left","screw2":[235,38.5],"screw3":[235,208.5],"screw4":[73,208.5],"screw_thread":"CW-M4"}}""",
            ),
            emptyMap(),
        )
        assertEquals(260.0, info.nozzleMax!!, 0.0)
        assertEquals(110.0, info.bedMax!!, 0.0)
        assertEquals(170.0, info.minExtrudeTemp, 0.0)
        assertEquals(Point(-41.5, -7.0), info.probeOffset)
        assertEquals("bltouch", info.probe)
        assertEquals(4, info.screws!!.screws.size)
        assertEquals("CW-M4", info.screws.thread)
        assertEquals(7, info.meshConfig!!.countX)
        assertTrue(info.hasScrews && info.hasMesh && info.hasFan)
        assertFalse(info.hasExclude)
    }

    @Test fun `what is absent is hidden`() {
        val info = PrinterInfo.read(listOf("extruder"), json("""{"extruder":{"max_temp":300}}"""), emptyMap())
        assertFalse(info.hasScrews || info.hasMesh || info.hasFan || info.hasBed || info.hasExclude)
        assertNull(info.bedMax)
        val two = PrinterInfo.read(emptyList(), json("""{"screws_tilt_adjust":{"screw1":[1,1],"screw2":[9,1]}}"""), emptyMap())
        assertFalse("Klipper needs at least three screws", two.hasScrews)
    }

    @Test fun `coordinates from older versions are text`() {
        val info = PrinterInfo.read(emptyList(), json("""{"screws_tilt_adjust":{"screw1":"73, 38.5","screw2":"235,38.5","screw3":"235,208.5"}}"""), emptyMap())
        assertEquals(Point(73.0, 38.5), info.screws!!.screws[0].nozzle)
        assertEquals("CW-M3", info.screws.thread)
    }

    @Test fun `only an unsaved mesh counts as unsaved`() {
        val mesh = """"bed_mesh":{"profile_name":"default","probed_matrix":[[1,2],[3,4]]}"""
        fun unsaved(config: String) = StatusTree().reset(json("""{$mesh,"configfile":{$config}}""")).meshUnsaved
        assertTrue(unsaved(""""save_config_pending":true,"save_config_pending_items":{"bed_mesh default":{"version":"1"}}"""))
        assertFalse(unsaved(""""save_config_pending":true,"save_config_pending_items":{"extruder":{"control":"pid"},"bed_mesh other":{}}"""))
        assertFalse(unsaved(""""save_config_pending":false,"save_config_pending_items":{}"""))
        assertTrue("an older Klipper that does not list them", unsaved(""""save_config_pending":true"""))
    }
}
