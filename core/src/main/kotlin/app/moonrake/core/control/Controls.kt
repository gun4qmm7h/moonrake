package app.moonrake.core.control

import app.moonrake.core.alerts.KlippyState
import app.moonrake.core.alerts.OwnAct
import app.moonrake.core.files.Files
import app.moonrake.core.macros.Macro
import app.moonrake.core.model.PrintState
import app.moonrake.core.model.bool
import app.moonrake.core.model.obj
import app.moonrake.core.model.str
import app.moonrake.core.rpc.RpcException
import app.moonrake.core.session.Outcome
import app.moonrake.core.session.PrinterSession
import app.moonrake.core.session.SessionState
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.serialization.json.add
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray

/**
 * Everything the app can make the printer do. Each action checks [Rules] again right before sending, and movement also
 * needs an open [MotionLock], so a stale button cannot cause something the current state forbids.
 */
class Controls(
    private val session: PrinterSession,
    scope: CoroutineScope,
    private val now: () -> Long,
    private val onOwnAct: (OwnAct) -> Unit = {},
) {
    private val ownMoves = OwnMoves()
    private val _lock = MutableStateFlow(MotionLock())
    val lock: StateFlow<MotionLock> = _lock.asStateFlow()

    init {
        // Shows the lock closing. This can run late, after the next unlock even, so it only takes back what belongs to an earlier
        // situation. And it can miss a change that did not last, so it is [locked] that decides whether something may move.
        scope.launch { session.state.map { it.era }.distinctUntilChanged().collect { era -> _lock.update { if (it.era < era) MotionLock() else it } } }
        scope.launch { session.state.map { it.status?.busy == true }.distinctUntilChanged().collect { ownMoves.busyChanged(it, now()) } }
    }

    private val s get() = session.state.value

    /** Why this is not possible right now, or null when it is. */
    fun block(act: Act): String? = block(act, s)

    private fun block(act: Act, st: SessionState): String? = Rules.block(act, st.status, st.info, ownMoves.only(st.status?.busy == true, now()))

    private fun refuse(act: Act, st: SessionState = s): Outcome? = when {
        !st.live -> Outcome.NotSent("Not connected. Nothing was sent.")
        else -> block(act, st)?.let { Outcome.Refused(it) }
    }

    private suspend fun send(build: () -> String): Outcome {
        val script = try { build() } catch (e: UnsafeInput) { return Outcome.Refused(e.message ?: "That cannot be sent.") }
        return session.gcode(script)
    }

    private suspend fun live(build: () -> String): Outcome = if (!s.live) Outcome.NotSent("Not connected. Nothing was sent.") else send(build)

    // Print

    suspend fun pause(): Outcome = refuse(Act.Pause) ?: run { onOwnAct(OwnAct.Pause); session.control("printer.print.pause") }
    suspend fun resume(): Outcome = refuse(Act.Resume) ?: session.control("printer.print.resume")
    suspend fun cancel(): Outcome = refuse(Act.Cancel) ?: run { onOwnAct(OwnAct.Cancel); session.control("printer.print.cancel") }

    /** Allowed in every state, connected or not. */
    suspend fun emergencyStop(): Outcome { onOwnAct(OwnAct.Stop); return session.emergencyStop() }

    suspend fun startPrint(path: String): Outcome {
        refuse(Act.StartPrint)?.let { return it }
        val name = try { Gcode.filePath(path) } catch (e: UnsafeInput) { return Outcome.Refused(e.message.orEmpty()) }
        return session.control("printer.print.start", buildJsonObject { put("filename", name) })
    }

    suspend fun setHeater(name: String, target: Double): Outcome =
        live { Gcode.heater(name, target, if (name == "heater_bed") s.info?.bedMax else s.info?.nozzleMax) }

    suspend fun setFan(fraction: Double): Outcome = live { Gcode.fan(fraction) }
    suspend fun setSpeed(percent: Int): Outcome = live { Gcode.speed(percent) }
    suspend fun setFlow(percent: Int): Outcome = live { Gcode.flow(percent) }

    suspend fun adjustZ(step: Double): Outcome =
        live { Gcode.zAdjust(step, s.status?.move?.zOffset ?: 0.0, s.status?.toolhead?.allHomed == true) }

    suspend fun resetZ(): Outcome = live { Gcode.zReset(s.status?.toolhead?.allHomed == true) }

    suspend fun exclude(objectName: String): Outcome {
        val known = s.status?.exclude ?: return Outcome.NotSent("Not connected. Nothing was sent.")
        if (s.status?.print?.state?.active != true) return Outcome.Refused("Nothing is printing")
        if (known.objects.none { it.name == objectName }) return Outcome.Refused("That object is not part of this print")
        if (objectName in known.excluded) return Outcome.Refused("Already skipped")
        return send { Gcode.exclude(objectName) }
    }

    // Movement

    /** Called once the user has confirmed. */
    fun unlockMovement() = unlock(Act.Jog)
    fun unlockForFilament() = unlock(Act.Extrude)
    fun lockMovement() { _lock.value = MotionLock() }

    private fun unlock(act: Act) {
        val st = s
        if (refuse(act, st) == null) _lock.value = MotionLock().open(now(), st.era)
    }

    private fun locked(st: SessionState): Outcome? =
        if (_lock.value.let { it.isOpen(now()) && it.era == st.era }) null else Outcome.Refused("Movement is locked")

    suspend fun jog(axis: Char, distance: Double): Outcome {
        val st = s
        locked(st)?.let { return it }
        refuse(Act.Jog, st)?.let { return it }
        val status = st.status ?: return Outcome.NotSent("Not connected. Nothing was sent.")
        if (!status.toolhead.homed(axis)) return Outcome.Refused("Home ${axis.uppercaseChar()} first")
        val name = axis.uppercaseChar()
        val i = "XYZ".indexOf(name)
        val min = status.toolhead.min.getOrNull(i)
        val max = status.toolhead.max.getOrNull(i)
        val at = ownMoves.expected(name, now()) ?: status.toolhead.position.getOrNull(i)
        if (i < 0 || min == null || max == null || at == null) return Outcome.Refused("The printer did not report its limits")
        val d = Gcode.jogDistance(axis, distance, at, min, max)
        if (d == 0.0) return Outcome.Refused("$name is already at its limit")
        val speed = if (i == 2) minOf(s.info?.maxZVelocity ?: 5.0, 10.0) else minOf(s.info?.maxVelocity ?: 100.0, 100.0)
        _lock.update { it.moved(now()) }
        return move(name, at + d) { Gcode.jog(axis, d, speed) }
    }

    private suspend fun move(axis: Char?, target: Double, build: () -> String): Outcome {
        val ticket = ownMoves.begin(axis, target, now()) ?: return Outcome.Refused("The printer is busy")
        var done: Outcome? = null
        try {
            return send(build).also { done = it }
        } finally {
            ownMoves.end(ticket, done?.ok == true, now())
        }
    }

    /** Confirmed one by one by the user, so it does not need the lock. */
    suspend fun home(axes: String = ""): Outcome = refuse(Act.Home) ?: send { Gcode.home(axes) }

    suspend fun extrude(mm: Double, mmPerSecond: Double): Outcome {
        val st = s
        locked(st)?.let { return it }
        refuse(Act.Extrude, st)?.let { return it }
        _lock.update { it.moved(now()) }
        return move(null, 0.0) { Gcode.extrude(mm, mmPerSecond, s.info?.maxExtrudeDistance ?: 50.0, s.info?.maxExtrudeSpeed) }
    }

    suspend fun motorsOff(): Outcome = refuse(Act.MotorsOff) ?: send { Gcode.MOTORS_OFF }

    // Files

    suspend fun deleteFile(path: String): Outcome {
        if (!s.online) return Outcome.NotSent("Not connected. Nothing was sent.")
        val p = s.status?.print
        if (p != null && p.state.active && p.filename == path) return Outcome.Refused("This file is being printed")
        if (path.isBlank() || path.split('/').any { it == ".." }) return Outcome.Refused("Not a valid file path")
        return session.control("server.files.delete_file", buildJsonObject { put("path", "${Files.ROOT}/${path.trimStart('/')}") })
    }

    // Macros and console

    suspend fun runMacro(macro: Macro, values: Map<String, String> = emptyMap()): Outcome {
        val line = try { Gcode.macro(macro.name, values, macro.params) } catch (e: UnsafeInput) { return Outcome.Refused(e.message.orEmpty()) }
        return console(line)
    }

    /** For the macros that load and unload filament. Allowed during a pause, which is when filament gets changed. */
    suspend fun filament(macro: Macro, values: Map<String, String> = emptyMap()): Outcome = refuse(Act.Filament) ?: runMacro(macro, values)

    suspend fun console(text: String): Outcome {
        val line = try { Gcode.console(text) } catch (e: UnsafeInput) { return Outcome.Refused(e.message.orEmpty()) }
        // Sent as G-code, a stop would wait in line behind whatever is running.
        if (Commands.isEmergencyStop(line)) { session.echo(line); return emergencyStop() }
        if (!s.online) return Outcome.NotSent("Not connected. Nothing was sent.")
        noteOwn(line)
        session.echo(line)
        return session.gcode(line).let { if (Commands.restarts(line)) restarting(it) else it }
    }

    private fun noteOwn(line: String) {
        when (Commands.word(line)) {
            "PAUSE", "M600", "M25", "M0", "M1" -> onOwnAct(OwnAct.Pause)
            "CANCEL_PRINT" -> onOwnAct(OwnAct.Cancel)
        }
    }

    // Bed

    suspend fun heatBed(target: Double): Outcome = refuse(Act.HeatBedForLevel) ?: setHeater("heater_bed", target)

    suspend fun calibrateMesh(): Outcome {
        refuse(Act.MeshCalibrate)?.let { return it }
        if (s.status?.toolhead?.allHomed != true) home().let { if (!it.ok) return it }
        return refuseIfPrinting() ?: send { Gcode.MESH }
    }

    /**
     * Null while nothing is printing, asked from Klipper itself right before a step that would ruin a print. Its regular
     * reports come four times a second, which is too slow after homing: a print that somebody else started in the meantime
     * had to wait for the homing and begins at the very moment it is over. The next command would then run in the middle
     * of that print.
     */
    suspend fun refuseIfPrinting(): Outcome? {
        val now = try {
            session.query(PRINT)
        } catch (e: RpcException.Refused) {
            return Outcome.Refused(e.message ?: "The printer refused.")
        } catch (_: RpcException) {
            return Outcome.NotSent("The printer is not answering. Nothing more was sent.")
        }
        // The file counts as active a moment before the print says so.
        val active = now.obj("virtual_sdcard")?.bool("is_active") == true || PrintState.of(now.obj("print_stats")?.str("state")).active
        return if (active) Outcome.Refused(Rules.PRINTING) else null
    }

    suspend fun loadMesh(profile: String): Outcome = refuse(Act.MeshLoad) ?: send { Gcode.meshLoad(profile) }
    suspend fun clearMesh(): Outcome = refuse(Act.MeshLoad) ?: send { Gcode.MESH_CLEAR }

    /** Klipper writes its config and restarts, which cuts the answer off. That counts as done. */
    suspend fun saveConfig(): Outcome = refuse(Act.SaveConfig) ?: refuseIfPrinting() ?: restarting(send { Gcode.SAVE_CONFIG })

    suspend fun restart(firmware: Boolean): Outcome {
        if (!s.online) return Outcome.NotSent("Not connected. Nothing was sent.")
        if (s.status?.print?.state?.active == true) return Outcome.Refused(Rules.PRINTING)
        return restarting(session.control(if (firmware) "printer.firmware_restart" else "printer.restart"))
    }

    /** For when Klipper is not running at all. Moonraker can start its service. */
    suspend fun startKlipper(): Outcome = when {
        !s.online -> Outcome.NotSent("Not connected. Nothing was sent.")
        s.klippy != KlippyState.Disconnected -> Outcome.Refused("Klipper is already running")
        else -> session.control("machine.services.restart", buildJsonObject { put("service", "klipper") })
    }

    /** Klipper goes away before it can answer. */
    private fun restarting(o: Outcome): Outcome =
        if (o is Outcome.Refused && o.message.contains("disconnected", ignoreCase = true)) Outcome.Done else o

    private companion object {
        val PRINT = buildJsonObject {
            putJsonArray("print_stats") { add("state") }
            putJsonArray("virtual_sdcard") { add("is_active") }
        }
    }
}
