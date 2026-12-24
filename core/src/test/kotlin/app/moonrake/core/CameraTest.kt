package app.moonrake.core

import app.moonrake.core.camera.MjpegReader
import app.moonrake.core.camera.Webcams
import app.moonrake.core.model.MoonJson
import app.moonrake.core.net.Endpoint
import okio.Buffer
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Test
import java.io.IOException

class CameraTest {
    private val at = Endpoint("192.0.2.7", 7125)
    private fun read(json: String) = Webcams.read(MoonJson.parseToJsonElement("""{"webcams": [$json]}"""), at)

    @Test fun `relative addresses belong to the web server, not to Moonraker's port`() {
        val c = read("""{"name": "printer", "enabled": true, "service": "mjpegstreamer", "stream_url": "/webcam/?action=stream", "snapshot_url": "/webcam/?action=snapshot", "aspect_ratio": "16:9", "rotation": -90, "flip_vertical": true, "target_fps": 15}""").single()
        assertEquals("http://192.0.2.7/webcam/?action=stream", c.stream.toString())
        assertEquals("http://192.0.2.7/webcam/?action=snapshot", c.snapshot.toString())
        assertEquals(16f / 9f, c.aspect, 0.001f)
        assertEquals(270, c.rotation)
        assertEquals(true, c.flipVertical)
    }

    @Test fun `other kinds of stream fall back to single pictures`() {
        val c = read("""{"name": "c", "service": "webrtc-camerastreamer", "stream_url": "/webcam/webrtc", "snapshot_url": "http://cam.lan/snap.jpg"}""").single()
        assertNull(c.stream)
        assertEquals("http://cam.lan/snap.jpg", c.snapshot.toString())
        assertEquals(4f / 3f, c.aspect, 0.001f)
    }

    @Test fun `cameras that are off or have no address are left out`() {
        assertEquals(0, read("""{"name": "off", "enabled": false, "service": "mjpegstreamer", "stream_url": "/a", "snapshot_url": "/b"}""").size)
        assertEquals(0, read("""{"name": "none", "service": "iframe", "stream_url": "/a", "snapshot_url": ""}""").size)
        assertEquals(0, Webcams.read(MoonJson.parseToJsonElement("[]"), at).size)
    }

    private fun jpeg(vararg inner: Int) = byteArrayOf(0xFF.toByte(), 0xD8.toByte()) + inner.map { it.toByte() } + byteArrayOf(0xFF.toByte(), 0xD9.toByte())

    @Test fun `a stream with lengths is split by them`() {
        // The first picture holds an end marker of its own, as an embedded preview does.
        val a = jpeg(1, 0xFF, 0xD9, 2)
        val b = jpeg(3, 4, 5)
        val s = Buffer()
        for (p in listOf(a, b)) s.writeUtf8("--x\r\nContent-Type: image/jpeg\r\nContent-Length: ${p.size}\r\nX-Timestamp: 1.0\r\n\r\n").write(p).writeUtf8("\r\n")
        val r = MjpegReader(s)
        assertArrayEquals(a, r.next())
        assertArrayEquals(b, r.next())
        assertNull(r.next())
    }

    @Test fun `a stream without lengths is split by the markers`() {
        val a = jpeg(1, 2)
        val b = jpeg(3)
        val s = Buffer().writeUtf8("--x\r\nContent-Type: image/jpeg\r\n\r\n").write(a).writeUtf8("\r\n--x\r\nContent-Type: image/jpeg\r\n\r\n").write(b).writeUtf8("\r\n")
        val r = MjpegReader(s)
        assertArrayEquals(a, r.next())
        assertArrayEquals(b, r.next())
        assertNull(r.next())
    }

    @Test fun `a cut-off picture is dropped and an absurd size is refused`() {
        assertNull(MjpegReader(Buffer().writeUtf8("--x\r\nContent-Length: 100\r\n\r\n").write(jpeg(1))).next())
        assertThrows(IOException::class.java) { MjpegReader(Buffer().writeUtf8("--x\r\nContent-Length: 99999999999\r\n\r\n")).next() }
    }
}
