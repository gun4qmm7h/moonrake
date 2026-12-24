package app.moonrake.core.gcode

import app.moonrake.core.model.Status

/**
 * Remembers how far a print had come when each of its objects was left out, because Klipper only tells which ones are.
 * Everything before that place has been printed.
 */
class Skips {
    private var file = ""
    private var position = 0L
    private var since: Map<String, Long> = emptyMap()

    /** False when something may have happened unseen since the last look. */
    private var watching = false

    /** Name in capitals to the position in the file, or -1 when nobody saw it happen. */
    val all: Map<String, Long> get() = since

    /** [status] is null while the printer cannot be seen. */
    fun update(status: Status?) {
        if (status == null || !status.print.state.active) { watching = false; return }
        if (status.print.filename != file || status.sd.position < position) { since = emptyMap(); watching = false }
        file = status.print.filename
        position = status.sd.position
        since = status.exclude.excluded.associate { name -> name.uppercase().let { it to (since[it] ?: if (watching) position else -1) } }
        watching = true
    }
}
