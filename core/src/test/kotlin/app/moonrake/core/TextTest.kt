package app.moonrake.core

import app.moonrake.core.console.ConsoleLine
import app.moonrake.core.console.ConsoleLog
import app.moonrake.core.files.FileSort
import app.moonrake.core.files.Files
import app.moonrake.core.files.History
import app.moonrake.core.files.JobResult
import app.moonrake.core.macros.Effect
import app.moonrake.core.macros.Macro
import app.moonrake.core.macros.MacroParam
import app.moonrake.core.macros.Macros
import app.moonrake.core.net.Endpoint
import app.moonrake.core.text.Dates
import app.moonrake.core.text.Format
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Instant
import java.time.ZoneId

class DatesTest {
    private val zone = ZoneId.of("Europe/Berlin")
    private val now = Instant.parse("2026-12-24T10:00:00Z")
    private fun at(text: String) = Instant.parse(text).epochSecond.toDouble()

    @Test fun `days are named by the calendar, not by hours passed`() {
        assertEquals("Today", Dates.day(at("2026-12-23T23:30:00Z"), now, zone))
        assertEquals("Yesterday", Dates.day(at("2026-12-23T22:30:00Z"), now, zone))
        assertEquals("Dec 1", Dates.day(at("2026-12-01T12:00:00Z"), now, zone))
        assertEquals("Dec 24, 2025", Dates.day(at("2025-12-24T12:00:00Z"), now, zone))
        assertEquals("a printer whose clock is ahead", "Dec 25", Dates.day(at("2026-12-25T12:00:00Z"), now, zone))
        assertNull(Dates.day(0.0, now, zone))
        assertNull(Dates.day(Double.NaN, now, zone))
    }

    @Test fun `the time of day follows the phone's setting`() {
        assertEquals("Today, 09:05", Dates.moment(at("2026-12-24T08:05:00Z"), true, now, zone))
        assertEquals("Dec 1, 1:00 PM", Dates.moment(at("2026-12-01T12:00:00Z"), false, now, zone))
    }
}

class FormatTest {
    @Test fun `durations read naturally`() {
        assertEquals("0 min", Format.duration(0.0))
        assertEquals("51 min", Format.duration(51 * 60.0))
        assertEquals("1 h", Format.duration(3_590.0))
        assertEquals("1 h 12 min", Format.duration(4_320.0))
        assertEquals("1 d 3 h", Format.duration(27 * 3600.0))
        assertEquals("Less than a minute left", Format.left(20.0))
        assertEquals("51 min left", Format.left(3_060.0))
        assertEquals("Working out time left", Format.left(null))
    }

    @Test fun `progress never says 100 before the end`() {
        assertEquals(0, Format.progress(0.0099, false))
        assertEquals(45, Format.progress(0.4599, false))
        assertEquals("0.57 * 100 is 56.99… in floating point", 57, Format.progress(0.57, false))
        assertEquals(99, Format.progress(1.0, false))
        assertEquals(100, Format.progress(0.998, true))
    }

    @Test fun `numbers for people`() {
        assertEquals("\u22120.05", Format.fixed(-0.05, 2))
        assertEquals("0.00", Format.fixed(-0.001, 2))
        assertEquals("+0.05", Format.signed(0.05, 2))
        assertEquals("0.00", Format.signed(0.0, 2))
        assertEquals("210\u00B0", Format.degrees(209.6))
        assertEquals("\u2013", Format.degrees(null))
        assertEquals("4.8 MB", Format.bytes(4_812_300))
        assertEquals("923 kB", Format.bytes(923_155))
        assertEquals("2.5 m", Format.metres(2_526.6))
        assertEquals("part_v1", Format.fileTitle("sub/part_v1.gcode"))
        assertEquals("v1.2 final", Format.fileTitle("v1.2 final.gcode"))
        assertEquals(".gcode", Format.fileTitle(".gcode"))
        assertEquals("notes.txt", Format.fileTitle("notes.txt"))
    }
}

class EndpointTest {
    @Test fun `accepts what people type or paste`() {
        assertEquals(Endpoint("192.168.1.20", 7125), Endpoint.parse("192.168.1.20"))
        assertEquals(Endpoint("192.168.1.20", 80), Endpoint.parse(" 192.168.1.20:80 "))
        assertEquals(Endpoint("printer.local", 7125), Endpoint.parse("http://printer.local/"))
        assertEquals(Endpoint("printer.tail1234.ts.net", 7125), Endpoint.parse("printer.tail1234.ts.net"))
        assertEquals(Endpoint("100.101.102.103", 7130), Endpoint.parse("100.101.102.103", 7130))
        assertEquals("a port in the text wins", 7126, Endpoint.parse("printer:7126", 7130)!!.port)
        assertEquals(Endpoint("printer", 443, tls = true), Endpoint.parse("https://printer"))
        assertEquals("fd7a:115c::1", Endpoint.parse("[fd7a:115c::1]:7125")!!.host)
        assertEquals("[fd7a:115c::1]:7125", Endpoint.parse("fd7a:115c::1")!!.label)
    }

    @Test fun `refuses what cannot be an address`() {
        for (bad in listOf("", "  ", "a b", "ftp://printer", "user@printer", "printer:99999", "http://", "pri\nnter", "file:///etc")) assertNull(bad, Endpoint.parse(bad))
    }

    @Test fun `home addresses are told from ones that work anywhere`() {
        for (h in listOf("192.168.1.20", "10.0.0.5", "172.20.1.1", "printer.local", "printer", "fe80::1")) assertTrue(h, Endpoint(h).isLocal)
        for (h in listOf("100.101.102.103", "172.40.0.1", "printer.tail1234.ts.net", "fd7a:115c::1", "11.0.0.1")) assertFalse(h, Endpoint(h).isLocal)
    }

    @Test fun `addresses are built from it`() {
        val e = Endpoint("192.168.1.20")
        assertEquals("http://192.168.1.20:7125/websocket", e.websocket().toString())
        assertEquals("http://192.168.1.20:7125/klippysocket", e.bridge().toString())
        assertEquals("the web server's port, not Moonraker's", "http://192.168.1.20/webcam/?action=stream", e.webcam("/webcam/?action=stream").toString())
        assertEquals("http://192.168.1.20/webcam/", e.webcam("webcam/").toString())
        assertEquals("http://10.0.0.9:8080/video", e.webcam("http://10.0.0.9:8080/video").toString())
        assertNull(e.webcam("rtsp://10.0.0.9/x"))
        assertNull(e.webcam(""))
        assertEquals("http://192.168.1.20:7125/server/files/gcodes/a%20b/c%23%3F.png", e.file("gcodes", "a b/c#?.png").toString())
    }
}

class ConsoleTest {
    @Test fun `temperature reports are recognised, other lines are not`() {
        for (t in listOf("B:60.2 /60.0 T0:215.4 /215.0", "ok B:22.8 /0.0 T0:22.4 /0.0", "T0:24.1 /0.0", "B:60.3 /60.0 T0:215.8 /215.0 T1:20.0 /0.0", "T:0")) assertTrue(t, ConsoleLog.isTemperature(t))
        for (t in listOf("// probe at 1,2 is z=3", "Bed: 60", "echo: B:60", "TEMP: 200", "!! T0: heater error", "BED_MESH_CALIBRATE")) assertFalse(t, ConsoleLog.isTemperature(t))
    }

    @Test fun `markers are removed and errors kept apart`() {
        val log = ConsoleLog()
        log.add("// probe at 1.000,2.000 is z=0.1")
        log.add("!! Must home axis first")
        log.add("G28", sent = true)
        log.add("   ")
        log.add("// Unknown command:\"G29\"")
        assertEquals(listOf("probe at 1.000,2.000 is z=0.1", "Must home axis first", "G28", "Unknown command:\"G29\""), log.snapshot.map { it.text })
        assertEquals(listOf(ConsoleLine.Kind.Output, ConsoleLine.Kind.Error, ConsoleLine.Kind.Sent, ConsoleLine.Kind.Error), log.snapshot.map { it.kind })
    }

    @Test fun `commands are remembered once, the latest first`() {
        val log = ConsoleLog()
        for (c in listOf("G28", "STATUS", "g28", "SAVE_GCODE_STATE NAME=_moonrake\nG91\nG1 X10 F6000\nRESTORE_GCODE_STATE NAME=_moonrake", "M117 a\nM117 b")) log.add(c, sent = true)
        assertEquals(listOf("G1 X10 F6000", "g28", "STATUS"), log.recent)
        assertEquals("the wrapping of a move is not shown", "G1 X10 F6000", log.snapshot[3].text)
        assertEquals("M117 a\nM117 b", log.snapshot[4].text)
    }

    @Test fun `endless lines are cut and temperatures can be left out`() {
        val log = ConsoleLog()
        log.add("x".repeat(100_000))
        assertTrue(log.snapshot.single().text.length < 5_000)
        log.skipTemperatures = true
        log.add("B:60.2 /60.0 T0:215.4 /215.0")
        log.add("!! T0: broken")
        log.add("T:0", sent = true)
        assertEquals(listOf("T0: broken", "T:0"), log.snapshot.drop(1).map { it.text })
    }

    @Test fun `old lines are dropped`() {
        val log = ConsoleLog(limit = 3)
        repeat(5) { log.add("line $it") }
        assertEquals(listOf("line 2", "line 3", "line 4"), log.snapshot.map { it.text })
        assertEquals("ids stay unique", 3, log.snapshot.map { it.id }.toSet().size)
    }
}

class FilesTest {
    @Test fun `metadata is optional`() {
        val f = Files.meta(json("""{"size":100,"modified":5.5}"""), "a/b.gcode")
        assertEquals("b.gcode", f.name)
        assertEquals("a", f.folder)
        assertNull(f.estimatedTime)
        assertNull(f.thumbnailPath(100))
    }

    @Test fun `picks a thumbnail that is large enough`() {
        val f = Files.meta(json("""{"thumbnails":[{"width":32,"height":32,"relative_path":".thumbs/b-32.png"},{"width":300,"height":300,"relative_path":".thumbs/b-300.png"},{"width":64}]}"""), "a/b.gcode")
        assertEquals("a/.thumbs/b-32.png", f.thumbnailPath(20))
        assertEquals("a/.thumbs/b-300.png", f.thumbnailPath(100))
        assertEquals("a/.thumbs/b-300.png", f.thumbnailPath(900))
    }

    @Test fun `listing hides system folders and other file types`() {
        val l = Files.listing(json("""{"dirs":[{"dirname":".thumbs"},{"dirname":"parts","modified":1}],"files":[{"filename":"x.gcode","size":5},{"filename":"readme.txt"},{"filename":"Y.GCO"}],"disk_usage":{"free":7}}"""), "sub")
        assertEquals(listOf("sub/parts"), l.folders.map { it.path })
        assertEquals(listOf("sub/x.gcode", "sub/Y.GCO"), l.files.map { it.path })
        assertEquals(7L, l.freeBytes)
    }

    @Test fun `search needs every word, sort keeps unknown times last`() {
        val files = listOf("brackets/corner_left.gcode", "corner_v2.gcode", "Left.gcode").map { Files.meta(json("{}"), it) }
        assertEquals(listOf("brackets/corner_left.gcode"), Files.search(files, "LEFT corner").map { it.path })
        assertEquals(3, Files.search(files, "  ").size)
        val timed = listOf(Files.meta(json("{}"), "none.gcode"), Files.meta(json("""{"estimated_time":50}"""), "short.gcode"), Files.meta(json("""{"estimated_time":500}"""), "long.gcode"))
        assertEquals(listOf("long.gcode", "short.gcode", "none.gcode"), Files.sort(timed, FileSort.Time).map { it.path })
        assertEquals(listOf("long.gcode", "none.gcode", "short.gcode"), Files.sort(timed, FileSort.Name).map { it.path })
    }

    @Test fun `history statuses`() {
        assertEquals(JobResult.InProgress, JobResult.of("in_progress"))
        assertEquals(JobResult.Interrupted, JobResult.of("klippy_shutdown"))
        assertEquals(JobResult.Interrupted, JobResult.of("server_exit"))
        assertEquals(JobResult.Unknown, JobResult.of("something new"))
        val jobs = History.jobs(json("""{"jobs":[{"job_id":"1","filename":"a.gcode","status":"completed","start_time":5,"total_duration":60,"exists":false},{"status":"completed"},{"job_id":"2","filename":"b.gcode","status":"error","end_time":null}]}"""))
        assertEquals(2, jobs.size)
        assertFalse(jobs[0].exists)
        assertNull(jobs[1].endTime)
        assertEquals(81, History.totals(json("""{"job_totals":{"total_jobs":81.0,"total_print_time":3.5}}"""))!!.jobs)
    }
}

class MacrosTest {
    @Test fun `finds parameters and plain defaults`() {
        val p = Macros.params(
            """{% set BED = params.BED|default(60)|float %} {% set E = params.EXTRUDER | default("210") | float %}
            {% set t = params.TEMP|default(printer.extruder.target)|int %} {% if params.MODE is defined %}{% endif %} {% set n = params['NAME']|default('pla') %}
            {% if 'FAST' in params %}x{% endif %} {% for k in params.keys() %}{% endfor %} {% set again = params.BED %}""",
        )
        assertEquals(
            listOf(MacroParam("BED", "60"), MacroParam("EXTRUDER", "210"), MacroParam("TEMP", null), MacroParam("MODE", null), MacroParam("NAME", "pla"), MacroParam("FAST", null)),
            p,
        )
    }

    @Test fun `what a macro does is found through the macros it calls`() {
        val gcode = mapOf(
            "pause" to "PAUSE_BASE\n_PARK", "_park" to "{% if printer.toolhead %}\n  G1 X{x} F6000 ; aside\n{% endif %}", "load" to "M109 S{params.TEMP|default(200)}\nG1 E50",
            "print_end" to "M104 S0\nM140 S0 ; off\nSET_HEATER_TEMPERATURE HEATER=extruder TARGET=0\nM84", "loop_a" to "LOOP_B", "loop_b" to "LOOP_A\nG28", "note" to "M117 G28 soon\n{# G28 #}",
            "warm" to "{% set t = params.T|default(60)|int %} SET_HEATER_TEMPERATURE HEATER=heater_bed TARGET={t}", "zprobe" to "_UNKNOWN",
        )
        val settings = JsonObject(gcode.map { (k, v) -> "gcode_macro $k" to JsonObject(mapOf("gcode" to JsonPrimitive(v))) }.toMap())
        val m = Macros.read(gcode.keys.map { "gcode_macro ${it.uppercase()}" }, settings, emptyMap()).associate { it.name to it.effects }
        assertEquals("through a helper", setOf(Effect.Moves), m["PAUSE"])
        assertEquals(setOf(Effect.Moves, Effect.Heats), m["LOAD"])
        assertEquals("switching off is not heating", emptySet<Effect>(), m["PRINT_END"])
        assertEquals("macros that call each other", setOf(Effect.Moves), m["LOOP_A"])
        assertEquals("text and comments do nothing", emptySet<Effect>(), m["NOTE"])
        assertEquals(setOf(Effect.Heats), m["WARM"])
        assertEquals("known by its name", setOf(Effect.Moves), m["ZPROBE"])
    }

    @Test fun `search takes words from the name and the description`() {
        val all = listOf(Macro("LOAD_FILAMENT", "Heat and feed", emptyList()), Macro("UNLOAD_FILAMENT", null, emptyList()), Macro("PARK", "Out of the way", emptyList()))
        fun found(q: String) = Macros.search(all, q).map { it.name }
        assertEquals(listOf("LOAD_FILAMENT", "UNLOAD_FILAMENT"), found("load fil"))
        assertEquals(listOf("LOAD_FILAMENT"), found("filament HEAT"))
        assertEquals(listOf("LOAD_FILAMENT", "UNLOAD_FILAMENT"), found("load_filament"))
        assertEquals(3, found("  ").size)
        assertEquals(emptyList<String>(), found("nothing"))
    }

    @Test fun `helpers starting with an underscore stay hidden`() {
        val m = Macros.read(
            listOf("gcode_macro PAUSE", "gcode_macro _HELPER", "gcode_macro zProbe", "extruder", "gcode_macro LOAD_FILAMENT"),
            json("""{"gcode_macro load_filament":{"gcode":"M109 S{params.TEMP|default(200)}"},"gcode_macro zprobe":{"gcode":"G28"}}"""),
            mapOf("PAUSE" to "Pause the print", "ZPROBE" to "G-Code macro"),
        )
        assertEquals(listOf("LOAD_FILAMENT", "PAUSE", "zProbe"), m.map { it.name })
        assertEquals("Pause the print", m[1].description)
        assertNull("the placeholder text says nothing", m[2].description)
        assertEquals(listOf(MacroParam("TEMP", "200")), m[0].params)
    }
}
