package app.moonrake.core.obico

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ObicoTest {
    @Test fun `reads the relay's answer`() {
        val s = ObicoStatus.parse("""{"watching":true,"reason":null,"level":0.2,"alert":{"id":"1:5","file":"a.gcode","open":true,"test":false}}""")!!
        assertTrue(s.watching && s.failing)
        assertEquals(ObicoAlert("1:5", "a.gcode", open = true, test = false), s.alert)
        assertEquals("Obico: possible failure", s.line)
        assertNull(s.reason)
    }

    @Test fun `says why it is not watching`() {
        val s = ObicoStatus.parse("""{"watching":false,"reason":"Printer is not actively printing","alert":null}""")!!
        assertEquals("Obico: printer is not actively printing", s.line)
    }

    @Test fun `rejects what is not an answer`() {
        assertNull(ObicoStatus.parse("<html>502</html>"))
        assertNull(ObicoStatus.parse("{}"))
    }
}
