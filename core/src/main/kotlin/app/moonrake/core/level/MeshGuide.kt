package app.moonrake.core.level

import app.moonrake.core.control.Act
import app.moonrake.core.control.Controls
import app.moonrake.core.session.Outcome
import app.moonrake.core.session.PrinterSession
import app.moonrake.core.session.SessionEvent
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.mapNotNull
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/** Where measuring a bed mesh stands. The mesh itself comes from the printer's status. */
sealed interface MeshStep {
    data object Idle : MeshStep
    data object Homing : MeshStep

    /** [total] is the number of points in the config, or null if it does not say. Some probes scan without reporting points. */
    data class Probing(val done: Int, val total: Int?) : MeshStep
    data class Failed(val failure: LevelFailure) : MeshStep

    val running: Boolean get() = this is Homing || this is Probing
}

/** Measures a new bed mesh and follows its progress, also while another screen is open. */
class MeshGuide(
    private val session: PrinterSession,
    private val controls: Controls,
    private val scope: CoroutineScope,
    private val now: () -> Long,
) {
    private val _step = MutableStateFlow<MeshStep>(MeshStep.Idle)
    val step: StateFlow<MeshStep> = _step.asStateFlow()

    private val _since = MutableStateFlow(0L)

    /** When the mesh in the printer last changed while the app was watching, or 0 if it was there from the start. */
    val since: StateFlow<Long> = _since.asStateFlow()

    /** Guards [_step], [run] and [ticket]. */
    private val lock = Any()
    private var run: Job? = null

    /** Marks the current run. A cancelled one may still be finishing and must not write any more. */
    private var ticket = Any()

    init {
        scope.launch {
            session.state.mapNotNull { it.status?.mesh?.probed }.distinctUntilChanged().drop(1).collect { _since.value = now() }
        }
    }

    /** Clears a failure. A run in progress goes on. */
    fun dismiss() = synchronized(lock) { if (!_step.value.running) _step.value = MeshStep.Idle }

    /** Homes if needed and probes the bed. Call only after the user has confirmed: this moves the printer. */
    fun measure() = synchronized(lock) {
        if (_step.value.running) return@synchronized
        val mine = Any()
        ticket = mine
        fun show(next: MeshStep) = synchronized(lock) { if (ticket === mine) _step.value = next }
        controls.block(Act.MeshCalibrate)?.let { return@synchronized show(MeshStep.Failed(LevelFailure("Cannot measure now", "$it."))) }
        val s = session.state.value
        val total = s.info?.meshConfig?.let { c -> c.countX?.let { x -> x * (c.countY ?: x) } }
        show(if (s.status?.toolhead?.allHomed == true) MeshStep.Probing(0, total) else MeshStep.Homing)
        run?.cancel()
        run = scope.launch {
            val outcome = follow(total, ::show)
            // The answer can be here a moment before the status with the new mesh.
            if (outcome.ok) withTimeoutOrNull(3_000) { session.state.first { !it.live || it.status?.mesh?.loaded == true } }
            show(
                when (outcome) {
                    Outcome.Done -> MeshStep.Idle
                    is Outcome.Refused -> MeshStep.Failed(
                        if (session.state.value.status?.print?.state?.active == true) LevelFailure("Cannot measure now", "${outcome.message}.") else LevelFailures.of(outcome.message, "bed_mesh"),
                    )
                    is Outcome.NotSent -> MeshStep.Failed(LevelFailures.notSent(outcome.message))
                    is Outcome.Unsure -> MeshStep.Failed(lost)
                },
            )
        }
    }

    private suspend fun follow(total: Int?, show: (MeshStep) -> Unit): Outcome = coroutineScope {
        val spots = HashSet<String>()
        // Listening starts before the command goes out, so no line of this run is missed.
        val lines = launch(start = CoroutineStart.UNDISPATCHED) {
            session.events.collect { e ->
                if (e !is SessionEvent.Console || e.sent) return@collect
                if (e.text.lines().mapNotNull { Knobs.probedAt(it) }.any { spots.add(it) }) {
                    show(MeshStep.Probing(if (total == null) spots.size else spots.size.coerceAtMost(total), total))
                }
            }
        }
        val homed = launch {
            session.state.first { it.status?.toolhead?.allHomed == true }
            if (_step.value == MeshStep.Homing) show(MeshStep.Probing(0, total))
        }
        try {
            controls.calibrateMesh()
        } finally {
            lines.cancel()
            homed.cancel()
        }
    }

    companion object {
        val lost = LevelFailure(
            "Connection lost while measuring",
            "The printer may have carried on. Once it is back, this page shows whatever mesh it has.",
        )
    }
}
