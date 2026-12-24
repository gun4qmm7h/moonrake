package app.moonrake

import androidx.compose.ui.test.ComposeTimeoutException
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasScrollAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import app.moonrake.core.net.Endpoint
import app.moonrake.core.rpc.Http
import app.moonrake.core.session.PrinterSession
import app.moonrake.data.Sealer
import app.moonrake.mock.MockMoonraker
import app.moonrake.mock.MockPrinter
import app.moonrake.ui.Nav
import app.moonrake.ui.Page
import app.moonrake.ui.Root
import app.moonrake.ui.Tab
import com.github.takahirom.roborazzi.ExperimentalRoborazziApi
import com.github.takahirom.roborazzi.captureScreenRoboImage
import kotlinx.coroutines.cancel
import org.junit.After
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.net.ConnectException
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Socket
import java.net.SocketAddress
import javax.net.SocketFactory

/** Tests can reach this machine and nothing else, whatever address the app is given. The real printer must stay out of reach. */
object LoopbackOnly : SocketFactory() {
    override fun createSocket(): Socket = object : Socket() {
        override fun connect(endpoint: SocketAddress, timeout: Int) {
            val to = endpoint as InetSocketAddress
            if (to.address?.isLoopbackAddress != true || to.port == Endpoint.DEFAULT_PORT) throw ConnectException("Refused by the test: $to")
            super.connect(endpoint, timeout)
        }
    }

    override fun createSocket(host: String?, port: Int): Socket = throw UnsupportedOperationException()
    override fun createSocket(host: String?, port: Int, localHost: InetAddress?, localPort: Int): Socket = throw UnsupportedOperationException()
    override fun createSocket(host: InetAddress?, port: Int): Socket = throw UnsupportedOperationException()
    override fun createSocket(address: InetAddress?, port: Int, localAddress: InetAddress?, localPort: Int): Socket = throw UnsupportedOperationException()
}

/** Robolectric has no Android Keystore. */
object TestSealer : Sealer {
    private fun flip(b: ByteArray) = ByteArray(b.size) { (b[it].toInt() xor 0x5A).toByte() }
    override fun seal(plain: ByteArray) = flip(plain)
    override fun open(sealed: ByteArray) = flip(sealed)
}

class TestApp : MoonrakeApp() {
    override fun createGraph() = Graph(this, TestSealer, client = Http.client(connectMs = 1_500, readMs = 5_000).newBuilder().socketFactory(LoopbackOnly).build())
}

const val PIXEL_8 = "w411dp-h914dp-420dpi"

/**
 * The real app on a Pixel 8 sized screen, talking to a mock printer on this machine. See docs/UI.md.
 * Set up [printer] first, then call [start].
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [37], qualifiers = PIXEL_8, application = TestApp::class)
abstract class UiTest {
    @get:Rule val compose = createComposeRule()

    lateinit var printer: MockPrinter
    lateinit var mock: MockMoonraker
    val nav = Nav()
    val graph: Graph get() = (RuntimeEnvironment.getApplication() as TestApp).graph
    private var hold: PrinterSession.Hold? = null

    @Before fun startMock() {
        printer = MockPrinter(pace = 1.0, tickMs = 50)
        mock = MockMoonraker(printer).start()
        printer.tilt(0.0, -0.24, 0.12, 0.31)
    }

    @After fun stopMock() {
        hold?.close()
        graph.scope.cancel()
        mock.close()
    }

    /** Shows the app. With [live] it waits until the values of the mock printer are on screen. */
    fun start(tab: Tab = Tab.Print, page: Page? = null, live: Boolean = true, fontScale: Float = 1f, key: String? = null) {
        if (fontScale != 1f) RuntimeEnvironment.setFontScale(fontScale)
        nav.show(tab)
        page?.let(nav::open)
        graph.settings.update { it.copy(endpoint = Endpoint("127.0.0.1", mock.port), alertsOffered = true) }
        graph.vault.write(key)
        hold = graph.session.hold()
        graph.connect()
        compose.setContent { Root(graph.model, nav) }
        if (live) until("the connection is live") { graph.session.state.value.live }
    }

    /** Waits in real time, because the mock printer runs in real time. */
    fun until(what: String, test: () -> Boolean) = try {
        compose.waitUntil(10_000) { test() }
    } catch (_: ComposeTimeoutException) {
        throw AssertionError("Timed out waiting until $what. ${graph.session.state.value.copy(info = null)}")
    }

    /** True when [text] is part of something on screen, written or spoken. The ring says "45 percent" for "45%". */
    fun shows(text: String): Boolean = compose.onAllNodes(hasText(text, substring = true) or hasContentDescription(text, substring = true)).fetchSemanticsNodes().isNotEmpty()
    fun see(text: String) = until("\"$text\" is on screen") { shows(text) }
    fun gone(text: String) = until("\"$text\" is gone") { !shows(text) }

    /** A button or row by its text or by its spoken label. */
    fun button(name: String): SemanticsNodeInteraction {
        val match = hasClickAction() and (hasText(name) or hasContentDescription(name))
        until("there is a \"$name\" button") { compose.onAllNodes(match).fetchSemanticsNodes().isNotEmpty() }
        return compose.onAllNodes(match).onFirst()
    }

    fun tap(name: String) {
        val b = button(name)
        if (compose.onAllNodes(hasScrollAction()).fetchSemanticsNodes().isNotEmpty()) runCatching { b.performScrollTo() }
        b.performClick()
        compose.waitForIdle()
    }

    /** Commands that reached the mock printer. */
    val sent: List<String> get() = printer.lines.toList()
    fun untilSent(line: String) = until("\"$line\" was sent, instead of $sent") { line in sent }
    fun nothingSent() = assertTrue("Nothing should have been sent, but was: $sent", sent.isEmpty())

    /** Saves the whole screen, dialogs and sheets included, as screenshots/[name].png. */
    @OptIn(ExperimentalRoborazziApi::class)
    fun shoot(name: String) {
        compose.waitForIdle()
        captureScreenRoboImage("../screenshots/$name.png")
    }

    /** The first thing that shows or says [text]. */
    fun text(text: String): SemanticsNodeInteraction = compose.onAllNodes(hasText(text, substring = true) or hasContentDescription(text, substring = true)).onFirst()
}
