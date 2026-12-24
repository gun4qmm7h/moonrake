package app.moonrake.data

import android.content.SharedPreferences
import androidx.core.content.edit
import app.moonrake.core.alerts.AlertKind
import app.moonrake.core.net.Endpoint
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

data class Settings(
    /** Null until the user has set up a printer. */
    val endpoint: Endpoint? = null,
    val alerts: Boolean = false,
    /** The user has been asked about alerts once. */
    val alertsOffered: Boolean = false,
    val alertFinished: Boolean = true,
    val alertAttention: Boolean = true,
    val alertFailed: Boolean = true,
    /** Looks for prints started elsewhere about every 15 minutes. */
    val backgroundCheck: Boolean = false,
    val favorites: Set<String> = emptySet(),
    val hideTemperatures: Boolean = true,
) {
    fun wants(kind: AlertKind): Boolean = alerts && when (kind) {
        AlertKind.Finished -> alertFinished
        AlertKind.Paused, AlertKind.Runout -> alertAttention
        AlertKind.Failed, AlertKind.Cancelled -> alertFailed
        AlertKind.Started -> backgroundCheck
    }

    companion object {
        /** Filled in on the first start. It can be changed there and in the settings. */
        const val SUGGESTED_ADDRESS = "192.168.1.20:7125"
    }
}

class SettingsStore(private val prefs: SharedPreferences) {
    private val _flow = MutableStateFlow(read())
    val flow: StateFlow<Settings> = _flow.asStateFlow()
    val now: Settings get() = _flow.value

    private fun read() = Settings(
        endpoint = prefs.getString("host", null)?.let { Endpoint(it, prefs.getInt("port", Endpoint.DEFAULT_PORT), prefs.getBoolean("tls", false)) },
        alerts = prefs.getBoolean("alerts", false),
        alertsOffered = prefs.getBoolean("alerts_offered", false),
        alertFinished = prefs.getBoolean("alert_finished", true),
        alertAttention = prefs.getBoolean("alert_attention", true),
        alertFailed = prefs.getBoolean("alert_failed", true),
        backgroundCheck = prefs.getBoolean("background_check", false),
        favorites = prefs.getStringSet("favorites", null)?.toSet().orEmpty(),
        hideTemperatures = prefs.getBoolean("hide_temperatures", true),
    )

    @Synchronized fun update(change: (Settings) -> Settings) {
        val s = change(_flow.value)
        prefs.edit {
            if (s.endpoint == null) remove("host") else putString("host", s.endpoint.host).putInt("port", s.endpoint.port).putBoolean("tls", s.endpoint.tls)
            putBoolean("alerts", s.alerts)
            putBoolean("alerts_offered", s.alertsOffered)
            putBoolean("alert_finished", s.alertFinished)
            putBoolean("alert_attention", s.alertAttention)
            putBoolean("alert_failed", s.alertFailed)
            putBoolean("background_check", s.backgroundCheck)
            putStringSet("favorites", s.favorites)
            putBoolean("hide_temperatures", s.hideTemperatures)
        }
        _flow.value = s
    }
}
