package app.moonrake.ui

import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch

/** Calls [forget] when the app is pointed at another printer, so that nothing of the old one is shown for the new one. */
fun AppModel.onNewPrinter(forget: () -> Unit) {
    scope.launch { settings.map { it.endpoint }.distinctUntilChanged().drop(1).collect { forget() } }
}
