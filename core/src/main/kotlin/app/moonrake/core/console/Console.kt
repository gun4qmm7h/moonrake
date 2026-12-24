package app.moonrake.core.console

import app.moonrake.core.model.arr
import app.moonrake.core.model.num
import app.moonrake.core.model.str
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject

data class ConsoleLine(val id: Long, val text: String, val kind: Kind, val time: Double?) {
    enum class Kind { Sent, Output, Error }
}

/** Console text. Oldest lines are dropped beyond [LIMIT] so a long print cannot fill the phone's memory. */
class ConsoleLog(private val limit: Int = LIMIT) {
    private val lines = ArrayDeque<ConsoleLine>()
    private var next = 1L

    val snapshot: List<ConsoleLine> get() = lines.toList()

    fun add(text: String, sent: Boolean = false, time: Double? = null) {
        val t = text.trimEnd()
        if (t.isBlank()) return
        val kind = when {
            sent -> ConsoleLine.Kind.Sent
            t.startsWith("!!") -> ConsoleLine.Kind.Error
            else -> ConsoleLine.Kind.Output
        }
        val shown = if (sent) t else clean(t)
        if (shown.isBlank()) return
        lines.addLast(ConsoleLine(next++, shown, kind, time))
        while (lines.size > limit) lines.removeFirst()
    }

    /** Replaces everything with the server's stored log, which already includes what other clients sent. */
    fun load(store: JsonElement) {
        lines.clear()
        ((store as? JsonObject)?.arr("gcode_store") ?: return).forEach { e ->
            val o = e as? JsonObject ?: return@forEach
            add(o.str("message").orEmpty(), o.str("type") == "command", o.num("time"))
        }
    }

    fun clear() = lines.clear()

    companion object {
        const val LIMIT = 500
        private val TEMPERATURE = Regex("""^(?:ok\s+)?(?:[BCT][0-9]*|@[0-9B]*):\s*-?[0-9.]+(?:\s*/\s*-?[0-9.]+)?(?:\s.*)?$""")

        /** Klipper marks information with "// " and errors with "!! ". */
        fun clean(text: String): String = text.lines().joinToString("\n") { it.removePrefix("// ").removePrefix("//").removePrefix("!! ").removePrefix("!!") }.trimEnd()

        /** Heating commands repeat "B:60.2 /60.0 T0:215.4 /215.0" every second. */
        fun isTemperature(text: String): Boolean = TEMPERATURE.matches(text.trim())
    }
}
