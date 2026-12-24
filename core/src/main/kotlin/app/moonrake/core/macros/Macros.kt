package app.moonrake.core.macros

import app.moonrake.core.Faults
import app.moonrake.core.control.Commands
import app.moonrake.core.model.obj
import app.moonrake.core.model.str
import app.moonrake.core.sparing
import kotlinx.serialization.json.JsonObject

data class MacroParam(val name: String, val default: String?)

/** Something a macro does that calls for clear hands. */
enum class Effect { Moves, Heats }

data class Macro(
    val name: String,
    val description: String?,
    val params: List<MacroParam>,
    /** What its G-code shows it to do, also through other macros. An empty set does not mean it is harmless. */
    val effects: Set<Effect> = emptySet(),
    /** The app failed to read its G-code, so [params] and [effects] say nothing about it. It can still be run. */
    val unread: Boolean = false,
)

object Macros {
    private const val PREFIX = "gcode_macro "

    private val METHODS = setOf("items", "keys", "values", "get")
    private val HEATING = setOf("M104", "M109", "M140", "M190", "SET_HEATER_TEMPERATURE")

    /** Kept apart, so that a pattern which does not work costs what it finds and not the whole list. */
    private object Find {
        // {params.TEMP|default(200)|int}, params.BED|default("60")|float, params['X']
        val DOTTED = Regex("""params\.([A-Za-z_][A-Za-z0-9_]*)((?:\s*\|\s*[a-z_]+(?:\s*\([^()]*\))?)*)""")
        val INDEXED = Regex("""params\[\s*['"]([A-Za-z_][A-Za-z0-9_]*)['"]\s*\]((?:\s*\|\s*[a-z_]+(?:\s*\([^()]*\))?)*)""")
        val MEMBER = Regex("""['"]([A-Za-z_][A-Za-z0-9_]*)['"]\s+(?:not\s+)?in\s+params\b""")
        val DEFAULT = Regex("""\|\s*default\s*\(\s*(.*?)\s*(?:,\s*(?:true|false|boolean\s*=\s*[A-Za-z0-9_]+)\s*)?\)""", RegexOption.IGNORE_CASE)
        val LITERAL = Regex("""-?[0-9]+(?:\.[0-9]+)?""")
        val TEMPLATE = Regex("""\{%.*?%\}|\{#.*?#\}""", RegexOption.DOT_MATCHES_ALL)
        val HEAT_OFF = Regex("""(?:\bS|TARGET=)\s*0+(?:\.0*)?(?:\s|;|$)""", RegexOption.IGNORE_CASE)
    }

    /** Macros whose name starts with "_" are helpers by Klipper convention and stay hidden. */
    fun read(objects: Collection<String>, settings: JsonObject, commands: Map<String, String>, faults: Faults = Faults.None): List<Macro> {
        val help = commands.entries.associate { it.key.uppercase() to it.value }
        val bodies = settings.entries.filter { it.key.startsWith(PREFIX, ignoreCase = true) }
            .associate { it.key.substring(PREFIX.length).trim().uppercase() to (it.value as? JsonObject)?.str("gcode").orEmpty() }
        return objects.asSequence()
            .filter { it.startsWith(PREFIX, ignoreCase = true) }
            .map { it.substring(PREFIX.length).trim() }
            .filter { it.isNotEmpty() && !it.startsWith("_") }
            .distinctBy { it.uppercase() }
            .map { name ->
                val text = help[name.uppercase()]?.takeUnless { it.isBlank() || it == "G-Code macro" }
                faults.sparing("read the macro $name", { Macro(name, text, emptyList(), unread = true) }) {
                    // Section names in `settings` are lower-cased, object names are not.
                    val section = settings.obj(PREFIX + name.lowercase()) ?: settings.obj(PREFIX + name)
                    Macro(name, text, params(section?.str("gcode").orEmpty()), effects(name.uppercase(), bodies))
                }
            }
            .sortedBy { it.name.lowercase() }
            .toList()
    }

    /** Every word must be in the name or the description. "load fil" finds LOAD_FILAMENT. */
    fun search(macros: List<Macro>, query: String): List<Macro> {
        val words = query.lowercase().split(Regex("[\\s_]+")).filter { it.isNotEmpty() }
        return if (words.isEmpty()) macros else macros.filter { m -> "${m.name} ${m.description.orEmpty()}".lowercase().replace('_', ' ').let { t -> words.all { it in t } } }
    }

    /** Finds parameters a macro reads, with the default when it is a plain number or text. */
    fun params(gcode: String): List<MacroParam> {
        val found = LinkedHashMap<String, String?>()
        val hits = (Find.DOTTED.findAll(gcode) + Find.INDEXED.findAll(gcode)).sortedBy { it.range.first }
        for (m in hits) {
            val name = m.groupValues[1]
            if (name.lowercase() in METHODS) continue
            val d = Find.DEFAULT.find(m.groupValues[2])?.groupValues?.get(1)?.let { literal(it) }
            if (found[name] == null) found[name] = d
        }
        Find.MEMBER.findAll(gcode).forEach { m -> if (m.groupValues[1] !in found) found[m.groupValues[1]] = null }
        return found.map { (k, v) -> MacroParam(k, v) }
    }

    /** Looks through the G-code of a macro and of the macros it calls. Conditions are not weighed: what might happen counts. */
    private fun effects(name: String, bodies: Map<String, String>, seen: MutableSet<String> = HashSet()): Set<Effect> {
        val found = LinkedHashSet<Effect>()
        if (Commands.moves(name)) found += Effect.Moves
        if (!seen.add(name)) return found
        for (raw in bodies[name].orEmpty().replace(Find.TEMPLATE, " ").lines()) {
            val line = raw.trim()
            val word = Commands.word(line)
            if (word in HEATING && !Find.HEAT_OFF.containsMatchIn(line)) found += Effect.Heats
            if (word in bodies || Commands.moves(word)) found += effects(word, bodies, seen)
        }
        return found
    }

    private fun literal(raw: String): String? {
        val t = raw.trim()
        if (Find.LITERAL.matches(t)) return t
        if (t.length >= 2 && (t.first() == '"' || t.first() == '\'') && t.last() == t.first()) {
            return t.substring(1, t.length - 1).takeIf { it.isNotEmpty() && it.none { c -> c == '\'' || c == '"' } }
        }
        return null // An expression such as printer.extruder.target: only the printer can work it out.
    }
}
