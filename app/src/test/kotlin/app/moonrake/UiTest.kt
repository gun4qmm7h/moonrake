package app.moonrake

import android.app.Activity
import android.content.pm.PackageManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.LocalActivity
import androidx.compose.ui.test.ComposeTimeoutException
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasScrollAction
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextReplacement
import androidx.test.platform.app.InstrumentationRegistry
import app.moonrake.alerts.Pace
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
import app.moonrake.ui.parts.Access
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
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.util.ReflectionHelpers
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

open class TestApp : MoonrakeApp() {
    protected open val pace = Pace(refreshMs = 400, retryMs = 50)
    protected open val sealer: Sealer = TestSealer
    override fun createGraph() = Graph(
        this, sealer, pace = pace,
        client = Http.client(connectMs = 1_500, readMs = 5_000).newBuilder().socketFactory(LoopbackOnly).build(),
    )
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
    lateinit var activity: ComponentActivity

    @Before fun startMock() {
        InstrumentationRegistry.getInstrumentation().setInTouchMode(true) // Otherwise a tapped row keeps the keyboard focus highlight.
        shadowOf(RuntimeEnvironment.getApplication()).grantPermissions(*Access.entries.map { it.permission }.toTypedArray())
        printer = MockPrinter(pace = 1.0, tickMs = 50)
        mock = MockMoonraker(printer).start()
        printer.tilt(0.0, -0.24, 0.12, 0.31)
    }

    @After fun stopMock() {
        hold?.close()
        graph.scope.cancel()
        mock.close()
    }

    /** Shows the app. With [live] it waits until the values of the mock printer are on screen. [first] is a freshly installed app. */
    fun start(tab: Tab = Tab.Print, page: Page? = null, live: Boolean = true, fontScale: Float = 1f, key: String? = null, first: Boolean = false) {
        if (fontScale != 1f) RuntimeEnvironment.setFontScale(fontScale)
        nav.show(tab)
        page?.let(nav::open)
        if (!first) graph.settings.update { it.copy(endpoint = Endpoint("127.0.0.1", mock.port), alertsOffered = true) }
        graph.vault.write(key)
        hold = graph.session.hold()
        graph.connect()
        compose.setContent { activity = LocalActivity.current as ComponentActivity; Root(graph.model, nav) }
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

    /** Replaces what is in the only text field on screen. */
    fun type(text: String) { compose.onAllNodes(hasSetTextAction()).onFirst().performTextReplacement(text); compose.waitForIdle() }

    /** Takes [access] away again. All are granted by default. */
    fun deny(access: Access) = shadowOf(RuntimeEnvironment.getApplication()).denyPermissions(access.permission)

    /** What Android's permission question is about, if the app has asked. */
    val asked: String? get() = shadowOf(activity).lastRequestedPermission?.requestedPermissions?.single()

    /** Answers Android's permission question. */
    fun answer(yes: Boolean) {
        val question = shadowOf(activity).lastRequestedPermission
        if (yes) shadowOf(RuntimeEnvironment.getApplication()).grantPermissions(*question.requestedPermissions)
        val result = IntArray(question.requestedPermissions.size) { if (yes) PackageManager.PERMISSION_GRANTED else PackageManager.PERMISSION_DENIED }
        compose.runOnUiThread {
            // Android itself resets this before it passes the answer on.
            ReflectionHelpers.setField(Activity::class.java, activity, "mHasCurrentPermissionsRequest", false)
            @Suppress("DEPRECATION") activity.onRequestPermissionsResult(question.requestCode, question.requestedPermissions, result)
        }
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
        compose.mainClock.advanceTimeBy(600) // The highlight of the last tap fades.
        captureScreenRoboImage("../screenshots/$name.png")
    }

    /** The first thing that shows or says [text]. */
    fun text(text: String): SemanticsNodeInteraction = compose.onAllNodes(hasText(text, substring = true) or hasContentDescription(text, substring = true)).onFirst()
}
