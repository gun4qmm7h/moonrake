package app.moonrake.alerts

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import app.moonrake.core.sparing
import app.moonrake.graph
import kotlinx.coroutines.launch

/** The buttons of the "possible failure" notification that need no screen: Pause, and Ignore or swiping it away. */
class ObicoAction : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val id = intent.getStringExtra(ID) ?: return
        val file = intent.getStringExtra(FILE).orEmpty()
        val test = intent.getBooleanExtra(TEST, false)
        val pause = intent.action == PAUSE
        val pending = goAsync()
        val graph = context.graph
        graph.scope.launch {
            try {
                graph.faults.sparing("answer Obico", { }) { graph.alerts.answer(id, file, test, pause) }
            } finally {
                pending.finish()
            }
        }
    }

    companion object {
        const val PAUSE = "app.moonrake.obico.PAUSE"
        const val IGNORE = "app.moonrake.obico.IGNORE"
        const val ID = "id"
        const val FILE = "file"
        const val TEST = "test"
    }
}
