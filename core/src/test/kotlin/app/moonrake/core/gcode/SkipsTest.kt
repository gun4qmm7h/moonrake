package app.moonrake.core.gcode

import app.moonrake.core.model.ExcludeObjects
import app.moonrake.core.model.PrintState
import app.moonrake.core.model.PrintStats
import app.moonrake.core.model.Status
import app.moonrake.core.model.VirtualSd
import org.junit.Assert.assertEquals
import org.junit.Test

class SkipsTest {
    private fun at(position: Long, vararg out: String, file: String = "a") =
        Status(print = PrintStats(PrintState.Printing, file), sd = VirtualSd(0.5, position, 1000), exclude = ExcludeObjects(excluded = out.toSet()))

    @Test fun `remembers where an object was left out, if that was seen`() {
        val s = Skips()
        s.update(at(100, "Early"))
        assertEquals(mapOf("EARLY" to -1L), s.all)
        s.update(at(200, "Early", "Now")); s.update(at(300, "Early", "Now"))
        assertEquals(mapOf("EARLY" to -1L, "NOW" to 200L), s.all)
        s.update(null)
        s.update(at(400, "Early", "Now", "Away"))
        assertEquals(mapOf("EARLY" to -1L, "NOW" to 200L, "AWAY" to -1L), s.all)
        s.update(at(10)); s.update(at(20, "Now"))
        assertEquals("the same file once more", mapOf("NOW" to 20L), s.all)
        s.update(at(30, file = "b"))
        assertEquals(emptyMap<String, Long>(), s.all)
    }
}
