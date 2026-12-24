package app.moonrake.core.console

import app.moonrake.core.control.Commands
import app.moonrake.core.model.PrinterInfo

/** Something to tap instead of typing it. Picking one only fills in the line, it sends nothing. */
data class Suggestion(
    val label: String,
    /** What the line becomes. */
    val line: String,
    val help: String? = null,
    /** Sent before, as opposed to taken from the printer's list of commands. */
    val recent: Boolean = false,
)

object Completion {
    /**
     * For an empty line the last commands. For the first word, earlier commands and then the printer's own list, with
     * names that start the same way before names that merely contain it. After a macro's name, its parameters.
     */
    fun of(typed: String, info: PrinterInfo?, recent: List<String>, limit: Int = 5): List<Suggestion> {
        val t = typed.trimStart()
        val before = recent.filter { it.startsWith(t, ignoreCase = true) && !it.equals(t.trimEnd(), ignoreCase = true) }.map { Suggestion(it, it, recent = true) }
        if (t.isEmpty()) return before.take(limit)
        val words = t.split(Regex("\\s+"))
        val rest = if (words.size == 1) names(t, info) else parameters(t, words, info)
        return (before.take(2) + rest).distinctBy { it.line.trimEnd().uppercase() }.take(limit)
    }

    private fun names(t: String, info: PrinterInfo?): List<Suggestion> {
        val all = info?.commands.orEmpty().filterKeys { !it.equals(t, ignoreCase = true) && (t.startsWith("_") || !it.startsWith("_")) }.toSortedMap()
        val (first, others) = all.entries.partition { it.key.startsWith(t, ignoreCase = true) }
        val inside = if (t.length < 2) emptyList() else others.filter { it.key.contains(t, ignoreCase = true) }
        return (first + inside).map { (name, help) -> Suggestion(name, "$name ", help.takeUnless { it.isBlank() || it == "G-Code macro" }) }
    }

    private fun parameters(t: String, words: List<String>, info: PrinterInfo?): List<Suggestion> {
        val last = words.last()
        if ('=' in last) return emptyList()
        val macro = info?.macro(Commands.word(t)) ?: return emptyList()
        return macro.params.filter { p -> p.name.startsWith(last, ignoreCase = true) && words.drop(1).none { it.startsWith(p.name + "=", ignoreCase = true) } }
            .map { p -> Suggestion("${p.name}=", t.dropLast(last.length) + p.name + "=", p.default?.let { "Default $it" }) }
    }
}
