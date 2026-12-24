package app.moonrake.core.level

import app.moonrake.core.control.Act
import app.moonrake.core.control.Controls
import app.moonrake.core.control.Gcode
import app.moonrake.core.control.Rules
import app.moonrake.core.model.ScrewReading
import app.moonrake.core.model.ScrewsStatus
import app.moonrake.core.model.StatusTree
import app.moonrake.core.model.obj
import app.moonrake.core.model.str
import app.moonrake.core.rpc.RpcException
import app.moonrake.core.session.Outcome
import app.moonrake.core.session.PrinterSession
import app.moonrake.core.session.SessionEvent
import app.moonrake.core.session.SessionState
import app.moonrake.core.sparing
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlin.math.abs

/** Where the guide stands. */
sealed interface LevelStep {
    data object Prepare : LevelStep

    /** Waiting for the bed to warm up. Nothing has moved yet, so this can be stopped. */
    data class Heating(val target: Double) : LevelStep
    data object Homing : LevelStep
    data class Probing(val done: Int, val total: Int) : LevelStep

    /** [LevelState.current] holds what was just measured. */
    data object Results : LevelStep
    data class Failed(val failure: LevelFailure) : LevelStep
}

data class LevelFailure(val title: String, val advice: String, /** Klipper's own words. */ val detail: String? = null)

data class LevelState(
    val step: LevelStep = LevelStep.Prepare,
    /** From this run only. Null while measuring and after a failure: old numbers do not describe a bed whose knobs were turned. */
    val current: Measurement? = null,
    /** The measurement before, for comparison only. */
    val previous: Measurement? = null,
    /** Knobs ticked off since [current] was taken. */
    val turned: Set<String> = emptySet(),
    val trend: Trend = Trend.First,
) {
    val running: Boolean get() = step is LevelStep.Heating || step is LevelStep.Homing || step is LevelStep.Probing

    /** Knobs still to be turned. */
    val open: List<KnobReading> get() = current?.ordered.orEmpty().filter { !it.levelEnough && it.key !in turned }
}

/** Measures the bed at its screws and walks the user through turning the knobs until it is level enough. */
class LevelGuide(
    private val session: PrinterSession,
    private val controls: Controls,
    private val scope: CoroutineScope,
    private val now: () -> Long,
) {
    private val _state = MutableStateFlow(LevelState())
    val state: StateFlow<LevelState> = _state.asStateFlow()

    /** Guards everything below and every change of [_state]. The screen and the connection come from different threads. */
    private val lock = Any()
    private var run: Job? = null

    /** Marks the current run. A cancelled one may still be finishing and must not write any more. */
    private var ticket = Any()

    /** The running print has cleared the readings already. */
    private var printNoted = false

    /** The heights the printer reported last, whoever asked for them. */
    private var reported: Map<String, ScrewReading> = emptyMap()

    init {
        scope.launch { session.state.collect { notePrint(it); noteResults(it) } }
    }

    /**
     * Once something is printing, earlier knob readings are history. The connection reports that on another thread, so it
     * could arrive after a tap on "Measure" and wipe the refusal off the screen. That is why [measure] looks first, and
     * the report that follows finds the work done.
     */
    private fun notePrint(s: SessionState) = synchronized(lock) {
        val active = s.status?.print?.state?.active ?: return@synchronized
        if (active && !printNoted) clear()
        printNoted = active
    }

    /** Another app, or the console, can measure as well. Then these numbers are not the latest any more. */
    private fun noteResults(s: SessionState) = synchronized(lock) {
        val results = s.status?.screws?.results.orEmpty()
        if (results.isEmpty() || results == reported) return@synchronized
        reported = results
        val shown = _state.value.current?.takeIf { !it.fromConsole } ?: return@synchronized
        if (results.mapValues { it.value.z } == shown.knobs.associate { it.key to it.z }) return@synchronized
        clear()
        _state.value = LevelState(LevelStep.Failed(LevelFailures.superseded))
    }

    fun reset() = synchronized(lock) { clear() }

    /** For opening the guide: after [KEEP_MS] nobody can say what has happened to the bed since. */
    fun forgetOld() = synchronized(lock) {
        val taken = _state.value.current?.takenAt ?: return@synchronized
        if (now() - taken > KEEP_MS) clear()
    }

    private fun clear() {
        stop()
        _state.value = LevelState()
    }

    private fun stop() {
        ticket = Any()
        run?.cancel()
    }

    fun toggle(key: String) = synchronized(lock) {
        val s = _state.value
        val knob = s.current?.knobs?.firstOrNull { it.key == key }
        if (s.step != LevelStep.Results || knob == null || knob.isBase) return@synchronized
        _state.value = s.copy(turned = if (key in s.turned) s.turned - key else s.turned + key)
    }

    /** Gives up waiting for the bed. The heater stays as it is. */
    fun stopHeating() = synchronized(lock) {
        if (_state.value.step !is LevelStep.Heating) return@synchronized
        stop()
        _state.value = _state.value.copy(step = LevelStep.Prepare)
    }

    /**
     * Homes if needed and probes every screw. Call only after the user has confirmed: this moves the printer.
     * [heatTo] warms the bed first and waits for it.
     */
    fun measure(heatTo: Double? = null) = synchronized(lock) {
        val s = session.state.value
        notePrint(s)
        val before = _state.value
        if (before.running) return@synchronized
        val compare = before.current ?: before.previous
        val turned = before.turned
        val mine = Any()
        ticket = mine
        fun set(next: LevelState) = synchronized(lock) { if (ticket === mine) _state.value = next }
        fun show(step: LevelStep) = set(LevelState(step, null, compare, turned))
        // At once, so the old numbers are gone from the screen before anything moves.
        show(
            when {
                heatTo != null -> LevelStep.Heating(heatTo)
                s.status?.toolhead?.allHomed != true -> LevelStep.Homing
                else -> LevelStep.Probing(0, s.info?.screws?.screws?.size ?: 0)
            },
        )
        run = scope.launch {
            session.faults.sparing("follow the measurement", { show(LevelStep.Failed(LevelFailures.mistake)) }) {
                try {
                    if (heatTo != null) warm(heatTo)
                    val m = probe(::show)
                    set(LevelState(LevelStep.Results, m, compare, emptySet(), Trends.of(compare, m, turned)))
                } catch (e: Stopped) {
                    show(LevelStep.Failed(e.failure))
                }
            }
        }
    }

    private class Stopped(val failure: LevelFailure) : Exception()

    private fun check(o: Outcome) {
        when (o) {
            Outcome.Done -> Unit
            is Outcome.Refused -> throw Stopped(LevelFailures.of(o.message))
            is Outcome.NotSent -> throw Stopped(LevelFailures.notSent(o.message))
            is Outcome.Unsure -> throw Stopped(LevelFailures.lost)
        }
    }

    private suspend fun warm(target: Double) {
        check(controls.heatBed(target))
        // The heater needs a moment to report its new target. After that, a lower one means somebody changed it.
        withTimeoutOrNull(3_000) { session.state.first { !it.live || (it.status?.bed?.target ?: 0.0) >= target - 0.5 } }
        val s = session.state.first { s ->
            val bed = s.status?.bed
            !s.live || (bed?.temperature ?: 0.0) >= target - 1.0 || (bed?.target ?: 0.0) < target - 0.5
        }
        if (!s.live) throw Stopped(LevelFailures.lost)
        if ((s.status?.bed?.temperature ?: 0.0) < target - 1.0) {
            throw Stopped(LevelFailure("Heating was stopped", "The bed heater was switched off or set lower. Start again when you are ready."))
        }
        settle()
    }

    /**
     * Klipper counts as busy for about a second after every command, also after the one that set the heater. On a bed that
     * is already warm that would look like somebody else using the printer. Asking directly makes sure that no status
     * update from before that command is mistaken for the current one.
     */
    private suspend fun settle() {
        withTimeoutOrNull(6_000) {
            while (query("idle_timeout")?.str("state") == "Printing") delay(200)
            session.state.first { !it.live || it.status?.busy != true }
        }
    }

    private suspend fun probe(show: (LevelStep) -> Unit): Measurement {
        val s = session.state.value
        if (!s.live) throw Stopped(LevelFailures.notSent("Not connected. Nothing was sent."))
        Rules.block(Act.LevelBed, s.status, s.info)?.let { throw Stopped(LevelFailure("Cannot measure now", "$it.")) }
        val config = s.info?.screws ?: throw Stopped(LevelFailures.notConfigured)
        val before = results()

        if (s.status?.toolhead?.allHomed != true) {
            show(LevelStep.Homing)
            check(controls.home())
        }

        show(LevelStep.Probing(0, config.screws.size))
        return coroutineScope {
            val lines = MutableStateFlow(emptyList<String>())
            // Listening starts before the command goes out, so no line of this run is missed.
            val listener = launch(start = CoroutineStart.UNDISPATCHED) {
                session.events.collect { e ->
                    if (e !is SessionEvent.Console || e.sent) return@collect
                    lines.update { it + e.text }
                    val done = lines.value.mapNotNull { Knobs.probedAt(it) }.distinct().size
                    if (_state.value.step is LevelStep.Probing) show(LevelStep.Probing(done.coerceAtMost(config.screws.size), config.screws.size))
                }
            }
            try {
                controls.refuseIfPrinting()?.let { check(it) }
                val outcome = session.gcode(Gcode.SCREWS)
                val after = if (outcome is Outcome.Done || outcome is Outcome.Refused) results() else null
                // Started with a limit (MAX_DEVIATION, from a macro) the command reports an error although every screw was measured.
                val overLimit = outcome is Outcome.Refused && after != null && after.error && after.results.isNotEmpty() && after.results != before.results
                if (!overLimit) check(outcome)
                // Klipper prints the values before it answers, but the last lines may still be on their way to us.
                withTimeoutOrNull(1_500) { lines.first { Knobs.fromConsole(it, config).size == config.screws.size } }
                read(before.results, after?.results.orEmpty(), Knobs.fromConsole(lines.value, config))
            } finally {
                listener.cancel()
            }
        }
    }

    /**
     * Klipper keeps the last results until the next successful run, and other programs can start one too. Results count
     * only if they changed during this run, or if this run's console output shows the very same heights.
     */
    private fun read(before: Map<String, ScrewReading>, after: Map<String, ScrewReading>, printed: Map<String, ScrewReading>): Measurement {
        val info = session.state.value.info
        val config = info?.screws ?: throw Stopped(LevelFailures.lost)
        val confirmed = printed.keys == after.keys && after.all { (k, r) -> abs(r.z - printed.getValue(k).z) < 2e-5 }
        val fresh = after.isNotEmpty() && (after != before || confirmed)
        val m = if (fresh) Knobs.read(after, config, info, now()) else Knobs.read(printed, config, info, now(), fromConsole = true)
        if (m == null) throw Stopped(LevelFailures.nothingNew)
        if (!Knobs.consistent(m, config.thread)) throw Stopped(LevelFailures.contradiction)
        return m
    }

    /** Empty for an older Klipper without this status object. The console has the numbers then. */
    private suspend fun results(): ScrewsStatus = query("screws_tilt_adjust")?.let { StatusTree.screws(it) } ?: ScrewsStatus()

    private suspend fun query(name: String): JsonObject? = try {
        session.query(JsonObject(mapOf(name to JsonNull))).obj(name)
    } catch (_: RpcException.Refused) {
        null
    } catch (_: RpcException) {
        throw Stopped(LevelFailures.lost)
    }

    companion object {
        const val KEEP_MS = 30 * 60_000L
    }
}

/** Klipper's errors in words that say what to look at. */
object LevelFailures {
    val lost = LevelFailure(
        "Connection lost while measuring",
        "The printer may have carried on. Its numbers were not received in full, so nothing is shown. Measure again once it is back.",
    )
    val notConfigured = LevelFailure("No knob positions configured", "Add [screws_tilt_adjust] to the printer's config to use this guide.")
    val nothingNew = LevelFailure(
        "No new results",
        "The printer finished without reporting heights for every knob. The last results are from an earlier run, so they are not shown.",
    )
    val contradiction = LevelFailure(
        "Directions do not add up",
        "Klipper's turn directions do not match the heights and the screw thread in its config. They are not shown, so no knob gets turned the wrong way.",
    )

    val mistake = LevelFailure(
        "Something went wrong in Moonrake",
        "The printer may have carried on. Its numbers are not shown. Wait until it is still, then measure again.",
    )

    val superseded = LevelFailure(
        "The bed was measured again",
        "These instructions came from an earlier measurement, so they are no longer shown. Measure here to get new ones.",
    )

    fun notSent(message: String) = LevelFailure("Nothing was measured", message)

    /** The app's own answer. Klipper has not said anything that could be quoted. */
    val printing = LevelFailure("Cannot measure now", "${Rules.PRINTING}.")

    /** [section] is the part of the config that the command belongs to. */
    fun of(message: String, section: String = "screws_tilt_adjust"): LevelFailure {
        if (message == Rules.PRINTING) return printing
        fun has(vararg s: String) = s.any { message.contains(it, ignoreCase = true) }
        val (title, advice) = when {
            has("No trigger on probe") ->
                "The probe did not touch the bed" to "The bed may be far too low at one corner, or the probe pin does not come down. Raise the lowest corner a little, check the probe, then try again."
            has("Probe triggered prior to movement") ->
                "The probe was already pressed" to "The bed may be too high at one corner, or the pin is stuck or dirty. Lower that corner a little, check the pin, then try again."
            has("BLTouch failed") ->
                "The BLTouch pin did not respond" to "Check that the pin moves freely and that its cable is firmly plugged in, then try again."
            has("samples_tolerance") ->
                "The readings did not agree" to "The probe measured different heights at the same spot. Check that the probe and the bed are not loose, then try again."
            has("Must home") ->
                "The printer lost its position" to "It has to home again before it can measure. Try again and it will."
            has("out of range") ->
                "A measuring point is out of reach" to "One of the positions in [$section] lies outside the printer's limits. Correct it in the config."
            has("still triggered after retract", "after full movement", "during endstop homing", "during homing", "Homing failed") ->
                "Homing failed" to "Check that nothing blocks the axes and that the endstops work, then try again."
            has("shutdown", "Lost communication", "Timer too close", "disconnected") ->
                "Klipper stopped" to "Klipper shut down while measuring. Restart it, then try again."
            has("Unknown command") ->
                "The printer does not know this command" to "Add [$section] to the printer's config to use it."
            else -> "Measuring failed" to "The printer stopped with an error. Fix the cause, then try again."
        }
        return LevelFailure(title, advice, message)
    }
}

/** What to tell the user after measuring. */
object LevelText {
    data class Verdict(val title: String, val text: String)

    fun verdict(s: LevelState): Verdict? {
        val m = s.current ?: return null
        val now = mm(m.spread)
        val change = s.previous?.let { "${mm(it.spread)} to $now" }
        return when (s.trend) {
            Trend.LevelEnough -> Verdict("Level enough", "Every knob is within ${mm(Knobs.TOLERANCE_MM)} of the reference. No more turning needed.")
            Trend.First -> {
                val n = m.knobs.count { !it.levelEnough }
                Verdict(if (n == 1) "One knob to turn" else "$n knobs to turn", "Start with the largest correction. Tick off each knob once you have turned it.")
            }
            Trend.Better -> Verdict("Getting better: $change", "One more round should bring it closer.")
            Trend.NoChange -> Verdict(
                "No real change: $change",
                "Check that turning a knob really moves its corner, and that the bed and the probe are not loose.",
            )
            Trend.Worse -> Verdict(
                "Worse than before: $change",
                "The knobs may work the other way round on this printer, or the bed is loose. Turn one knob by an eighth of a turn and measure again to find out.",
            )
            Trend.WrongWay -> Verdict(
                "Turned the wrong way: $change",
                "The corners you turned moved away from level. Look from above when judging clockwise, or go by \u201Craises\u201D and \u201Clowers\u201D. If you did, the knobs work the other way round here: swap CW and CCW in screw_thread in the printer\u2019s config.",
            )
        }
    }

    /**
     * Where to look from, shown with every result. Knobs under a bed can hardly be seen from above, so it describes the
     * same turn by what the near side does. That holds from every side of the printer, whether one looks down on the knob
     * or up at it.
     */
    const val VIEWPOINT = "Seen from above, clockwise moves the side of the knob that faces you to the left, counterclockwise to the right."

    private fun mm(v: Double) = app.moonrake.core.text.Format.fixed(v, 2) + " mm"
}
