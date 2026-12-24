package app.moonrake.ui.history

import app.moonrake.core.files.HistoryPager
import app.moonrake.core.files.HistoryState
import app.moonrake.ui.AppModel
import app.moonrake.ui.onNewPrinter
import kotlinx.coroutines.flow.StateFlow

/** Past prints and totals. Owner: library. */
class HistoryModel(app: AppModel) {
    private val pager = HistoryPager(app.session, app.scope)
    val state: StateFlow<HistoryState> get() = pager.state

    init { app.onNewPrinter(pager::forget) }

    /** Runs while the list is on screen. */
    suspend fun follow() = pager.follow()
    fun more() = pager.more()
    fun again() = pager.again()
}
