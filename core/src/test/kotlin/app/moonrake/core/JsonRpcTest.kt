package app.moonrake.core

import app.moonrake.core.rpc.Incoming
import app.moonrake.core.rpc.JsonRpc
import app.moonrake.core.rpc.Notification
import app.moonrake.core.rpc.RpcClient
import app.moonrake.core.rpc.RpcException
import app.moonrake.core.rpc.Wire
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.util.concurrent.CyclicBarrier
import java.util.concurrent.Executors

@OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
class JsonRpcTest {
    private class FakeWire(var up: Boolean = true) : Wire {
        val sent = ArrayList<String>()
        override fun send(text: String): Boolean { if (up) sent += text; return up }
    }

    @Test fun `requests are valid JSON-RPC and escape their contents`() {
        val text = JsonRpc.request(7, "printer.gcode.script", buildJsonObject { put("script", "M117 \"hi\"\nG28") })
        assertEquals("""{"jsonrpc":"2.0","method":"printer.gcode.script","params":{"script":"M117 \"hi\"\nG28"},"id":7}""", text)
        assertFalse("params" in JsonRpc.request(1, "server.info"))
    }

    @Test fun `answers, errors and notifications are told apart`() {
        assertEquals(Incoming.Result(3, JsonPrimitive("ok")), JsonRpc.decode("""{"jsonrpc":"2.0","result":"ok","id":3}"""))
        assertEquals(Incoming.Failure(4, 400, "Must home axis first"), JsonRpc.decode("""{"jsonrpc":"2.0","error":{"code":400,"message":"Must home axis first"},"id":4}"""))
        val push = JsonRpc.decode("""{"jsonrpc":"2.0","method":"notify_status_update","params":[{"fan":{"speed":1}},12.5]}""") as Incoming.Push
        assertEquals("notify_status_update", push.notification.method)
        assertEquals(2, push.notification.params.size)
        assertEquals(0, (JsonRpc.decode("""{"jsonrpc":"2.0","method":"notify_klippy_ready"}""") as Incoming.Push).notification.params.size)
    }

    @Test fun `broken frames are ignored`() {
        for (t in listOf("", "null", "[]", "{", "\u0000", """{"id":1}""", """{"result":1}""", """{"id":"x","result":1}""")) assertEquals(t, Incoming.Ignored, JsonRpc.decode(t))
    }

    @Test fun `Klipper errors lose their Python wrapping`() {
        assertEquals("Must home axis first: 1.0", JsonRpc.cleanError("{'error': 'WebRequestError', 'message': 'Must home axis first: 1.0'}"))
        assertEquals("Can't do that", JsonRpc.cleanError("""{'error': 'WebRequestError', 'message': "Can't do that"}"""))
        assertEquals("Extrude below minimum temp See the 'min_extrude_temp' config option", JsonRpc.cleanError("""{'error': 'x', 'message': "Extrude below minimum temp\nSee the 'min_extrude_temp' config option"}"""))
        assertEquals("Klippy Disconnected", JsonRpc.cleanError("Klippy Disconnected"))
        assertEquals("Unknown error", JsonRpc.cleanError(null))
    }

    @Test fun `each answer goes to its own request, whatever the order`() = runTest {
        val wire = FakeWire()
        val rpc = RpcClient(wire) { }
        val a = async(start = CoroutineStart.UNDISPATCHED) { rpc.call("a") }
        val b = async(start = CoroutineStart.UNDISPATCHED) { rpc.call("b") }
        rpc.onFrame("""{"jsonrpc":"2.0","result":"for b","id":2}""")
        rpc.onFrame("""{"jsonrpc":"2.0","result":"for a","id":1}""")
        rpc.onFrame("""{"jsonrpc":"2.0","result":"nobody asked","id":99}""")
        assertEquals(JsonPrimitive("for a"), a.await())
        assertEquals(JsonPrimitive("for b"), b.await())
        assertEquals(0, rpc.waiting)
    }

    @Test fun `refused, not sent and no answer are different things`() = runTest {
        val wire = FakeWire()
        val rpc = RpcClient(wire) { }
        val refused = async(start = CoroutineStart.UNDISPATCHED) { runCatching { rpc.call("x") } }
        rpc.onFrame("""{"jsonrpc":"2.0","error":{"code":400,"message":"no"},"id":1}""")
        assertTrue(refused.await().exceptionOrNull() is RpcException.Refused)

        val lost = async(start = CoroutineStart.UNDISPATCHED) { runCatching { rpc.call("x", timeoutMs = null) } }
        rpc.close()
        assertTrue(lost.await().exceptionOrNull() is RpcException.NoAnswer)

        wire.sent.clear()
        assertTrue(runCatching { rpc.call("x") }.exceptionOrNull() is RpcException.NotSent)
        assertTrue("nothing may go out after closing", wire.sent.isEmpty())

        val down = RpcClient(FakeWire(up = false)) { }
        assertTrue(runCatching { down.call("x") }.exceptionOrNull() is RpcException.NotSent)
    }

    @Test fun `a call gives up after its timeout and a late answer is dropped`() = runTest {
        val rpc = RpcClient(FakeWire()) { }
        val r = async(start = CoroutineStart.UNDISPATCHED) { runCatching { rpc.call("x", timeoutMs = 500) } }
        advanceTimeBy(600)
        assertTrue(r.await().exceptionOrNull() is RpcException.NoAnswer)
        rpc.onFrame("""{"jsonrpc":"2.0","result":"late","id":1}""")
        assertEquals(0, rpc.waiting)
    }

    @Test fun `the first status is stored before the updates that follow it`() = runTest {
        val order = ArrayList<String>()
        val rpc = RpcClient(FakeWire()) { n: Notification -> order += n.method }
        val r = async(start = CoroutineStart.UNDISPATCHED) { rpc.call("subscribe") { order += "full" } }
        rpc.onFrame("""{"jsonrpc":"2.0","result":{},"id":1}""")
        rpc.onFrame("""{"jsonrpc":"2.0","method":"update","params":[]}""")
        r.await()
        assertEquals(listOf("full", "update"), order)
    }

    /** Once ended the app: a connection that closed at the very moment when its last call was answered. */
    @Test fun `closing while the last answer arrives is safe and leaves nobody waiting`() {
        val pool = Executors.newFixedThreadPool(2)
        val scope = CoroutineScope(Dispatchers.Unconfined + SupervisorJob())
        try {
            repeat(40_000) { i ->
                val rpc = RpcClient(FakeWire()) { }
                val call = scope.async { runCatching { rpc.call("x", timeoutMs = null) } }
                val start = CyclicBarrier(2)
                val answer = pool.submit { start.await(); repeat(i % 40) { Thread.onSpinWait() }; rpc.onFrame("""{"jsonrpc":"2.0","result":{},"id":1}""") }
                val close = pool.submit { start.await(); repeat(i / 40 % 40) { Thread.onSpinWait() }; rpc.close() }
                answer.get(); close.get()
                assertTrue("round $i", call.isCompleted)
                assertEquals(0, rpc.waiting)
            }
        } finally {
            pool.shutdownNow()
            scope.cancel()
        }
    }

    @Test fun `cancelling a call forgets it`() = runTest {
        val rpc = RpcClient(FakeWire()) { }
        val r = async(start = CoroutineStart.UNDISPATCHED) { rpc.call("x", timeoutMs = null) }
        assertEquals(1, rpc.waiting)
        r.cancel()
        try { r.await(); fail() } catch (_: kotlinx.coroutines.CancellationException) { }
        assertEquals(0, rpc.waiting)
    }
}
