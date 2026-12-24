package app.moonrake.core.console

import app.moonrake.core.control.Commands
import app.moonrake.core.model.arr
import app.moonrake.core.model.num
import app.moonrake.core.model.str
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject

data class ConsoleLine(val id: Long, val text: String, val kind: Kind, val time: Double?) {
    enum class Kind { Sent, Output, Error }
}

/**
 * Console text. Oldest lines are dropped beyond [LIMIT], and endless ones are cut, so a long print cannot fill the
 * phone's memory.
 */
class ConsoleLog(private val limit: Int = LIMIT) {
    private val lines = ArrayDeque<ConsoleLine>()
    private val commands = ArrayDeque<String>()
    private var next = 1L

    /**
     * Leaves out the temperatures that heating commands repeat every second. They would push out everything else. An
     * M105 still gets its answer.
     */
    @Volatile var skipTemperatures = false
    private var asked = false

    val snapshot: List<ConsoleLine> get() = lines.toList()

    /** Single commands sent before, newest first, each once. */
    val recent: List<String> get() = commands.toList()

    fun add(text: String, sent: Boolean = false, time: Double? = null) {
        val t = text.trimEnd()
        if (t.isBlank()) return
        val kind = when {
            sent -> ConsoleLine.Kind.Sent
            // Klipper reports a mistyped command as mere information.
            t.startsWith("!!") || t.startsWith("// Unknown command") -> ConsoleLine.Kind.Error
            else -> ConsoleLine.Kind.Output
        }
        if (sent) asked = Commands.word(t) == "M105"
        if (kind == ConsoleLine.Kind.Output && isTemperature(t)) {
            if (skipTemperatures && !asked) return
            asked = false
        }
        val shown = if (sent) command(t) else clean(t)
        if (shown.isBlank()) return
        if (sent) remember(shown)
        lines.addLast(ConsoleLine(next++, if (shown.length <= LONGEST) shown else shown.take(LONGEST) + "\u2026", kind, time))
        while (lines.size > limit) lines.removeFirst()
    }

    private fun remember(line: String) {
        if (line.length > 200 || '\n' in line) return
        commands.removeAll { it.equals(line, ignoreCase = true) }
        commands.addFirst(line)
        while (commands.size > RECENT) commands.removeLast()
    }

    /**
     * Replaces everything with the server's stored log, which already includes what other clients sent. Lines that were
     * here before keep their id, so somebody who is reading keeps their place.
     */
    fun load(store: JsonElement) {
        val old = lines.toList()
        lines.clear()
        commands.clear()
        asked = false
        ((store as? JsonObject)?.arr("gcode_store") ?: return).forEach { e ->
            val o = e as? JsonObject ?: return@forEach
            add(o.str("message").orEmpty(), o.str("type") == "command", o.num("time"))
        }
        keepIds(old)
    }

    private fun keepIds(old: List<ConsoleLine>) {
        if (old.isEmpty()) return
        val new = lines.toList()
        // Looks for the last old line. Many lines repeat, so a few before it have to match as well.
        val end = new.indices.reversed().firstOrNull { e ->
            (0..minOf(e, old.lastIndex, 5)).all { new[e - it].text == old[old.lastIndex - it].text && new[e - it].kind == old[old.lastIndex - it].kind }
        } ?: return
        for (i in 0..end) {
            val was = old.lastIndex - (end - i)
            // Lines from before the first old one count backwards.
            lines[i] = new[i].copy(id = if (was >= 0) old[was].id else old[0].id + was)
        }
    }

    fun clear() { lines.clear(); commands.clear() }

    companion object {
        const val LIMIT = 500
        const val RECENT = 40
        private const val LONGEST = 4_000
        private val TEMPERATURE = Regex("""^(?:ok\s+)?(?:[BCT][0-9]*|@[0-9B]*):\s*-?[0-9.]+(?:\s*/\s*-?[0-9.]+)?(?:\s.*)?$""")

        /** Klipper marks information with "// " and errors with "!! ". */
        fun clean(text: String): String = text.lines().joinToString("\n") { it.removePrefix("// ").removePrefix("//").removePrefix("!! ").removePrefix("!!") }.trimEnd()

        /** Heating commands repeat "B:60.2 /60.0 T0:215.4 /215.0" every second. */
        fun isTemperature(text: String): Boolean = TEMPERATURE.matches(text.trim())

        /** A move from this app is wrapped in lines that save and restore the G-code state. Only the move itself is of interest. */
        fun command(text: String): String {
            val l = text.lines()
            return if (l.size == 4 && l[0].startsWith("SAVE_GCODE_STATE") && l[3].startsWith("RESTORE_GCODE_STATE")) l[2] else text
        }
    }
}
