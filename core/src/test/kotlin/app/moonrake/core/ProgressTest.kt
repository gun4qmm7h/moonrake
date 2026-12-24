package app.moonrake.core

import app.moonrake.core.files.FileMeta
import app.moonrake.core.model.GcodeMove
import app.moonrake.core.model.PrintState
import app.moonrake.core.model.PrintStats
import app.moonrake.core.model.Status
import app.moonrake.core.model.VirtualSd
import app.moonrake.core.print.Estimate
import app.moonrake.core.print.Layers
import app.moonrake.core.print.Progress
import app.moonrake.core.print.RingColor
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ProgressTest {
    // A small print, about a quarter done.
    private val meta = FileMeta(
        "part.gcode", size = 900_000, estimatedTime = 1700.0, layerHeight = 0.16, firstLayerHeight = 0.2, objectHeight = 8.04,
        filamentTotal = 750.0, gcodeStart = 900, gcodeEnd = 885_000,
    )
    private val status = Status(
        print = PrintStats(PrintState.Printing, "part.gcode", printDuration = 430.0, totalDuration = 650.0, filamentUsed = 177.0),
        sd = VirtualSd(0.229, 206_100, 900_000),
        move = GcodeMove(gcodePosition = listOf(110.0, 112.0, 1.96, 9.0)),
    )

    @Test fun `percent matches Mainsail's file-relative figure`() {
        // Mainsail: (file_position - gcode_start_byte) / (gcode_end_byte - gcode_start_byte)
        assertEquals((206_100.0 - 900) / (885_000 - 900), Progress.fraction(status, meta), 1e-12)
        assertEquals("without metadata, Klipper's own figure", 0.229, Progress.fraction(status, null), 1e-12)
        assertEquals("metadata of another file does not count", 0.229, Progress.fraction(status, meta.copy(path = "other.gcode")), 1e-12)
        assertEquals(0.0, Progress.fraction(status.copy(sd = VirtualSd(0.0005, 500, 900_000)), meta), 0.0)
        assertEquals(1.0, Progress.fraction(status.copy(sd = VirtualSd(0.99, 891_000, 900_000)), meta), 0.0)
    }

    @Test fun `time left lies within Mainsail's own two estimates`() {
        val f = Progress.fraction(status, meta)
        val byFile = 430.0 / f - 430.0
        val bySlicer = 1700.0 - 430.0
        val mine = Progress.of(status, meta).remaining!!
        val low = minOf(byFile, bySlicer) * 0.95
        val high = maxOf(byFile, bySlicer) * 1.05
        assertTrue("$mine should be between $low and $high", mine in low..high)
    }

    @Test fun `layer from the height, unless the slicer reports it`() {
        val p = Progress.of(status, meta)
        assertEquals("(1.96 - 0.2) / 0.16 + 1", 12, p.layer)
        assertEquals(50, p.layers)
        assertEquals(1.96, p.height!!, 0.0)
        val told = status.copy(print = status.print.copy(currentLayer = 7, totalLayer = 40))
        assertEquals(7, Progress.of(told, meta).layer)
        assertEquals(40, Progress.of(told, meta).layers)
        assertNull(Progress.of(status, null).layer)
        assertNull("nothing has been laid down yet", Progress.of(status.copy(print = status.print.copy(printDuration = 0.0)), meta).layer)
        assertEquals("a hop above the last layer", 50, Progress.of(status.copy(move = GcodeMove(gcodePosition = listOf(0.0, 0.0, 18.0))), meta).layer)
    }

    @Test fun `floating point does not push the layer up by one`() {
        for (n in 1..400) assertEquals("layer $n", n, Layers.number(0.2 + 0.16 * (n - 1), 0.2, 0.16))
        for (n in 1..400) assertEquals("layer $n", n, Layers.number(0.3 + 0.12 * (n - 1), 0.3, 0.12))
    }

    @Test fun `the slicer leads early and the measured pace takes over`() {
        assertEquals("nothing printed yet: the slicer's time", 1000.0, Estimate.remaining(0.0, 0.0, 1000.0)!!, 0.0)
        assertEquals(990.0, Estimate.remaining(500.0, 0.01, 1000.0)!!, 1.0)
        assertEquals("from halfway only the pace counts", 600.0, Estimate.remaining(600.0, 0.5, 1000.0)!!, 1e-9)
        val quarter = Estimate.remaining(300.0, 0.25, 1000.0)!!
        assertTrue("$quarter", quarter > 750 && quarter < 900)
        assertEquals(0.0, Estimate.remaining(900.0, 1.0, 1000.0)!!, 0.0)
    }

    @Test fun `without a slicer time it waits for a meaningful pace`() {
        assertNull(Estimate.remaining(0.0, 0.0, null))
        assertNull(Estimate.remaining(30.0, 0.02, null))
        assertNull(Estimate.remaining(100.0, 0.02, null))
        assertEquals(1900.0, Estimate.remaining(100.0, 0.05, null)!!, 1e-6)
        assertNull("a slicer time of zero is no time", Estimate.remaining(0.0, 0.0, 0.0))
    }

    @Test fun `the estimate counts down smoothly for a steady print`() {
        // Twice as slow as the slicer thought: the estimate should close in on the truth and never jump.
        var last = Double.MAX_VALUE
        for (i in 1..100) {
            val w = i / 100.0
            val r = Estimate.remaining(2000 * w, w, 1000.0)!!
            if (i > 60) assertTrue("at $i%: $r after $last", r <= last)
            if (i >= 50) assertEquals(2000 * (1 - w), r, 1e-6)
            last = r
        }
    }
}

class RingColorTest {
    @Test fun `silver, then amber, then green`() {
        for (f in listOf(0.0, 0.45, 0.79, 0.80)) assertEquals("$f", RingColor.SILVER, RingColor.of(PrintState.Printing, f))
        for (f in listOf(0.90, 0.92, 0.999, 1.0)) assertEquals("$f", RingColor.AMBER, RingColor.of(PrintState.Printing, f))
        assertEquals(RingColor.GREEN, RingColor.of(PrintState.Complete, 0.2))
        assertEquals(RingColor.RED, RingColor.of(PrintState.Error, 0.5))
        assertEquals(RingColor.SILVER, RingColor.of(PrintState.Standby, 0.95))
        assertEquals("a pause keeps the color it had", RingColor.AMBER, RingColor.of(PrintState.Paused, 0.95))
    }

    @Test fun `the fade has no visible step`() {
        var before = RingColor.progress(0.795)
        for (i in 0..1100) {
            val c = RingColor.progress(0.795 + i / 10_000.0)
            for (s in listOf(0, 8, 16)) assertTrue("step at $i", kotlin.math.abs((c ushr s and 255) - (before ushr s and 255)) <= 3)
            assertEquals("always opaque", 255, c ushr 24)
            before = c
        }
        val mid = RingColor.progress(0.85)
        assertNotEquals(RingColor.SILVER, mid)
        assertNotEquals(RingColor.AMBER, mid)
        assertEquals(RingColor.SILVER, RingColor.progress(Double.NaN))
    }
}
