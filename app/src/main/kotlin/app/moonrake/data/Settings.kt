package app.moonrake.data

import android.content.SharedPreferences
import androidx.core.content.edit
import app.moonrake.BuildConfig
import app.moonrake.core.alerts.AlertKind
import app.moonrake.core.net.Endpoint
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Colors the camera picture can be shown in, as factors for red, green and blue. [mono] makes them from brightness alone.
 * Measured on a night camera, whose picture is pink: Clear takes the pink out and shows the most detail.
 */
enum class CameraTint(val label: String, val red: Float, val green: Float, val blue: Float, val mono: Boolean = true) {
    Clear("Clear", 0.95f, 1.65f, 1.1f, mono = false),
    Gray("Gray", 1.3f, 1.3f, 1.3f),
    Green("Green", 0.6f, 1.3f, 0.6f),
    Amber("Amber", 1.3f, 1f, 0.52f),
    Blue("Blue", 0.65f, 1.05f, 1.3f),
}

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
    /** A notification when Obico sees a possible failure. Only with [alerts] on. */
    val obicoAlerts: Boolean = true,
    /** The Moonrake relay beside Obico as "host:port", or empty without one. */
    val obico: String = "",
    val favorites: Set<String> = emptySet(),
    val hideTemperatures: Boolean = true,
    /** Null shows the camera picture in its own colors. */
    val cameraTint: CameraTint? = null,
) {
    fun wants(kind: AlertKind): Boolean = alerts && when (kind) {
        AlertKind.Finished -> alertFinished
        AlertKind.Paused, AlertKind.Runout -> alertAttention
        AlertKind.Failed, AlertKind.Cancelled -> alertFailed
        AlertKind.Started -> backgroundCheck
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
        obicoAlerts = prefs.getBoolean("obico_alerts", true),
        obico = prefs.getString("obico", null) ?: BuildConfig.SUGGESTED_OBICO,
        favorites = prefs.getStringSet("favorites", null)?.toSet().orEmpty(),
        hideTemperatures = prefs.getBoolean("hide_temperatures", true),
        cameraTint = prefs.getString("camera_tint", null)?.let { name -> CameraTint.entries.find { it.name == name } },
    )

    @Synchronized fun update(change: (Settings) -> Settings) {
        val s = change(_flow.value)
        prefs.edit {
            if (s.endpoint == null) remove("host") else putString("host", s.endpoint.host).putInt("port", s.endpoint.port).putBoolean("tls", s.endpoint.tls)
            putBoolean("alerts", s.alerts)
            putBoolean("alerts_offered", s.alertsOffered)
            putBoolean("obico_alerts", s.obicoAlerts)
            putString("obico", s.obico)
            putBoolean("alert_finished", s.alertFinished)
            putBoolean("alert_attention", s.alertAttention)
            putBoolean("alert_failed", s.alertFailed)
            putBoolean("background_check", s.backgroundCheck)
            putStringSet("favorites", s.favorites)
            putBoolean("hide_temperatures", s.hideTemperatures)
            putString("camera_tint", s.cameraTint?.name)
        }
        _flow.value = s
    }
}
