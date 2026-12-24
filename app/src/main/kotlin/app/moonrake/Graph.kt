package app.moonrake

import android.app.Application
import android.content.Context
import android.os.SystemClock
import app.moonrake.alerts.AlertCenter
import app.moonrake.alerts.CheckJob
import app.moonrake.alerts.Pace
import app.moonrake.alerts.PrintMonitor
import app.moonrake.core.control.Controls
import app.moonrake.core.level.LevelGuide
import app.moonrake.core.net.Endpoint
import app.moonrake.core.rpc.Http
import app.moonrake.core.rpc.OkHttpConnector
import app.moonrake.core.session.PrinterSession
import app.moonrake.core.session.Target
import app.moonrake.core.session.Timings
import app.moonrake.data.KeyVault
import app.moonrake.data.KeystoreSealer
import app.moonrake.data.Sealer
import app.moonrake.data.SettingsStore
import app.moonrake.ui.AppModel
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import okhttp3.OkHttpClient
import java.io.File

/** The app's long-lived parts, put together by hand. */
class Graph(context: Context, sealer: Sealer = KeystoreSealer(), timings: Timings = Timings(), val pace: Pace = Pace(), val client: OkHttpClient = Http.client()) {
    val context: Context = context.applicationContext
    val faults = FaultLog()
    val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default + faults.handler)
    val settings = SettingsStore(this.context.getSharedPreferences("settings", Context.MODE_PRIVATE))
    val vault = KeyVault(File(this.context.noBackupFilesDir, "api-key"), sealer)
    val connector = OkHttpConnector(client)
    private val clock = { SystemClock.elapsedRealtime() }
    val alerts = AlertCenter(this)
    val session = PrinterSession(connector, scope, timings, clientVersion = BuildConfig.VERSION_NAME, now = clock, faults = faults)
    val controls = Controls(session, scope, clock, alerts::noteOwn)
    val guide = LevelGuide(session, controls, scope, clock)

    val model by lazy { AppModel(this) }

    val target: Target? get() = settings.now.endpoint?.let { Target(it, vault.read()) }

    /** Points the app at the stored printer. */
    fun connect() = target.let { session.connectTo(it?.endpoint, it?.apiKey) }

    /** Another printer: nothing remembered about the old one applies any more. */
    fun use(endpoint: Endpoint) {
        if (endpoint != settings.now.endpoint) {
            PrintMonitor.stop(context)
            alerts.forget()
            settings.update { it.copy(endpoint = endpoint) }
        }
        connect()
    }

    /** Null or blank removes the key. Returns false if it could not be stored. */
    fun useKey(key: String?): Boolean = vault.write(key).also { connect() }

    /** Keeps the background work in line with the settings, from the start of the app on. */
    fun followSettings() = scope.launch {
        settings.flow.collect { s ->
            CheckJob.plan(context, s)
            if (!s.alerts) PrintMonitor.stop(context)
        }
    }
}

open class MoonrakeApp : Application() {
    val graph: Graph by lazy { createGraph() }
    protected open fun createGraph() = Graph(this)

    override fun onCreate() {
        super.onCreate()
        graph.followSettings()
    }
}

val Context.graph: Graph get() = (applicationContext as MoonrakeApp).graph
