package app.moonrake

import android.net.ConnectivityManager
import android.net.Network
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.core.content.getSystemService
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import app.moonrake.alerts.PrintMonitor
import app.moonrake.core.session.PrinterSession
import app.moonrake.ui.Root
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.launch

class MainActivity : ComponentActivity() {
    private var hold: PrinterSession.Hold? = null
    private val network = object : ConnectivityManager.NetworkCallback() {
        override fun onAvailable(network: Network) = graph.session.checkNow()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge(SystemBarStyle.dark(android.graphics.Color.TRANSPARENT), SystemBarStyle.dark(android.graphics.Color.TRANSPARENT))
        super.onCreate(savedInstanceState)
        setContent { Root(graph.model) }
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                // Null while it is unknown whether something is printing, or nobody wants to be told.
                combine(graph.session.state, graph.settings.flow) { state, settings -> state.status?.print?.state?.active.takeIf { state.live && settings.alerts } }
                    .distinctUntilChanged().collect { printing ->
                        // Alerts need the monitor, and Android allows starting it only from here, while the app is on screen.
                        if (printing == true && graph.alerts.active) PrintMonitor.start(this@MainActivity)
                        // How the last print ended is on screen now. A notification about it would only come late.
                        if (printing == false && PrintMonitor.running == null) graph.alerts.forget()
                    }
            }
        }
    }

    /** The connection exists only while the app is on screen. */
    override fun onStart() {
        super.onStart()
        hold = graph.session.hold()
        graph.connect()
        graph.session.checkNow()
        try { getSystemService<ConnectivityManager>()?.registerDefaultNetworkCallback(network) } catch (_: RuntimeException) { }
    }

    override fun onStop() {
        try { getSystemService<ConnectivityManager>()?.unregisterNetworkCallback(network) } catch (_: RuntimeException) { }
        hold?.close()
        hold = null
        super.onStop()
    }
}
