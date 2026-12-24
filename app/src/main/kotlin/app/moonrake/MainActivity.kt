package app.moonrake

import android.net.ConnectivityManager
import android.net.Network
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.core.content.getSystemService
import app.moonrake.core.session.PrinterSession
import app.moonrake.ui.Root

class MainActivity : ComponentActivity() {
    private var hold: PrinterSession.Hold? = null
    private val network = object : ConnectivityManager.NetworkCallback() {
        override fun onAvailable(network: Network) = graph.session.checkNow()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge(SystemBarStyle.dark(android.graphics.Color.TRANSPARENT), SystemBarStyle.dark(android.graphics.Color.TRANSPARENT))
        super.onCreate(savedInstanceState)
        setContent { Root(graph.model) }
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
