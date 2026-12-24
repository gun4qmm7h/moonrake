package app.moonrake.ui.parts

import android.Manifest
import android.annotation.SuppressLint
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.SystemClock
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.LifecycleResumeEffect

/** The two permissions Android asks the user about. Neither is ever required to go on. */
@SuppressLint("InlinedApi") // Only names. Before [since] they mean nothing to Android and count as granted.
enum class Access(val permission: String, val since: Int) {
    /** From Android 17 on, apps need this to reach devices on the same network. */
    LocalNetwork(Manifest.permission.ACCESS_LOCAL_NETWORK, 37),
    Notifications(Manifest.permission.POST_NOTIFICATIONS, 33);

    fun granted(context: Context): Boolean = Build.VERSION.SDK_INT < since || ContextCompat.checkSelfPermission(context, permission) == PackageManager.PERMISSION_GRANTED
}

/** Whether [access] is granted, kept up to date when the user comes back from Android's settings. */
@Composable
fun hasAccess(access: Access): Boolean {
    val context = LocalContext.current
    var ok by remember { mutableStateOf(access.granted(context)) }
    LifecycleResumeEffect(access) { ok = access.granted(context); onPauseOrDispose { } }
    return ok
}

/**
 * Returns a function that asks for [access] and then calls [then] with the answer. If it is granted already, it does not ask.
 *
 * After a second "no" Android refuses without showing its question. With [orSettings] its settings page opens in that case,
 * so the button never seems dead. An answer that comes back at once is the only sign of it that Android gives.
 */
@Composable
fun rememberRequest(access: Access, orSettings: Boolean = false, then: (Boolean) -> Unit): () -> Unit {
    val context = LocalContext.current
    val answer by rememberUpdatedState(then)
    var asked by remember { mutableLongStateOf(0L) }
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { ok ->
        if (!ok && orSettings && SystemClock.uptimeMillis() - asked < 400) openAppSettings(context)
        answer(ok)
    }
    return { if (access.granted(context)) answer(true) else { asked = SystemClock.uptimeMillis(); launcher.launch(access.permission) } }
}

/** Android's page about this app, where permissions can be changed at any time. */
fun openAppSettings(context: Context) {
    try {
        context.startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", context.packageName, null)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    } catch (_: ActivityNotFoundException) { }
}
