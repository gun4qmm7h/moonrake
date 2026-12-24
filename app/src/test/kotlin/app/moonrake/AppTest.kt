package app.moonrake

import android.Manifest
import android.app.Notification
import android.app.NotificationManager
import android.app.Service
import android.content.Context
import android.os.Looper
import app.moonrake.core.net.Endpoint
import app.moonrake.mock.MockMoonraker
import app.moonrake.mock.MockPrinter
import kotlinx.coroutines.cancel
import org.junit.After
import org.junit.Before
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/** The app without its screens: alerts, background work and storage, against a mock printer on this machine. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [37], application = TestApp::class)
abstract class AppTest {
    val app: TestApp get() = RuntimeEnvironment.getApplication() as TestApp
    val graph: Graph get() = app.graph
    lateinit var printer: MockPrinter
    lateinit var mock: MockMoonraker

    @Before fun startMock() {
        printer = MockPrinter(pace = 1.0, tickMs = 50)
        mock = MockMoonraker(printer).start()
        shadowOf(app).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
        graph.settings.update { it.copy(endpoint = Endpoint("127.0.0.1", mock.port), alerts = true, alertsOffered = true) }
    }

    @After fun stopMock() {
        graph.scope.cancel()
        mock.close()
    }

    /** Waits in real time and lets the main thread do its work meanwhile. */
    fun until(what: String, seconds: Int = 10, test: () -> Boolean) {
        val end = System.nanoTime() + seconds * 1_000_000_000L
        while (!test()) {
            if (System.nanoTime() > end) throw AssertionError("Timed out waiting until $what. Notifications: ${notices()}")
            shadowOf(Looper.getMainLooper()).idle()
            Thread.sleep(10)
        }
    }

    fun rest(ms: Long) { val end = System.nanoTime() + ms * 1_000_000; until("$ms ms have passed", 60) { System.nanoTime() > end } }

    val manager: NotificationManager get() = app.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
    fun notice(id: Int): Notification? = shadowOf(manager).getNotification(id)
    fun title(id: Int): String? = notice(id)?.extras?.getCharSequence(Notification.EXTRA_TITLE)?.toString()
    fun text(id: Int): String? = notice(id)?.extras?.getCharSequence(Notification.EXTRA_TEXT)?.toString()
    fun notices(): List<String> = shadowOf(manager).allNotifications.map { "${it.extras.getCharSequence(Notification.EXTRA_TITLE)}: ${it.extras.getCharSequence(Notification.EXTRA_TEXT)}" }
    val Service.gone: Boolean get() = shadowOf(this).isStoppedBySelf
}
