package app.moonrake.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * Android runs patterns with ICU, these tests with Java's own engine. ICU refuses some that Java takes, and the app then
 * fails the first time it uses one. No test on this machine could notice, so this one reads the source code instead.
 */
class PatternsTest {
    private class Found(val place: String, val text: String?)

    @Test fun `every pattern in the app works on Android too`() {
        val found = listOf("../core/src/main", "../app/src/main").flatMap { File(it).walk() }.filter { it.extension == "kt" }.flatMap(::patterns)
        assertTrue("the scan finds them: ${found.size}", found.size >= 25)
        val wrong = found.mapNotNull { f -> (if (f.text == null) "write it out as Regex(\"...\"), so that it can be checked" else problem(f.text))?.let { "${f.place}: $it" } }
        assertEquals("", wrong.joinToString("\n"))
    }

    /** Both lists were checked against ICU 76 itself. */
    @Test fun `it knows what Android refuses or may read differently`() {
        val refused = listOf("""\{%.*?%}""", """\{#.*?#}|x""", "a}", "{a}", "a{,3}", "a{x}", "x{1", "[a[b]", "(?U)a", "(?<=a+)b", """\y""")
        for (p in refused) assertNotNull(p, problem(p))
        val doubtful = listOf("a]", """\d+""", """\w""", """\W""", """\D""", "[a--b]", "[a&&[b]]", "[a}]", "[]a]", """\p{javaLowerCase}""", "(?u)a")
        for (p in doubtful) assertNotNull(p, problem(p))
        val fine = listOf(
            """\{%.*?%\}|\{#.*?#\}""", "a{2}b{1,3}c{4,}", """[^\]\[\{\}()]*""", """(?:a|b)(?=c)(?!d)(?i)e(?<!f)""", """^\s*([0-9]{1,3}):\1\b.$""", """['"][A-Za-z0-9_.,:+/-]+""", "(?<name>x)",
        )
        for (p in fine) assertNull("$p: ${problem(p)}", problem(p))
        val code = """x = Regex("a\\d\"b"); Regex(name); Regex("a${'$'}b"); s.toRegex(); Regex("one " +  "two", X); Regex.escape("}")"""
        assertEquals(listOf("a\\d\"b", null, null, null, "one two"), patterns(code, "a").map { it.text })
    }

    private fun patterns(f: File) = patterns(f.readText(), f.name)

    private fun patterns(code: String, name: String): List<Found> = MADE.findAll(code).map { m ->
        Found("$name:${code.substring(0, m.range.first).count { it == '\n' } + 1}", if (m.value == "Regex(") literal(code, m.range.last + 1) else null)
    }.toList()

    /** The text of the literal that starts at [from], also when it is put together with "+". Null when it is anything else. */
    private fun literal(code: String, from: Int): String? {
        val out = StringBuilder()
        var i = from
        while (true) {
            while (code[i].isWhitespace()) i++
            val raw = code.startsWith(QUOTES, i)
            if (!raw && code[i] != '"') return null
            i += if (raw) 3 else 1
            while (if (raw) !code.startsWith(QUOTES, i) else code[i] != '"') {
                if (code[i] == '$' && (code[i + 1] == '{' || code[i + 1].isLetter())) return null
                if (!raw && code[i] == '\\') i++
                out.append(code[i++])
            }
            i += if (raw) 3 else 1
            while (code[i].isWhitespace()) i++
            if (code[i] != '+') return out.toString()
            i++
        }
    }

    /** Why [p] does not work on Android as it does here, or null. Stricter than need be, which costs no more than a backslash. */
    private fun problem(p: String): String? {
        var i = 0
        var set = false
        while (i < p.length) {
            val c = p[i]
            when {
                c == '\\' -> {
                    val next = p.getOrNull(i + 1) ?: return "it ends in a backslash"
                    if (next in "dDwW") return "\\$next takes in every script on Android, but not in the tests. Write [0-9] or [A-Za-z0-9_]"
                    if (next.isLetterOrDigit() && next !in "123456789bstnrBS") return "\\$next is not known to mean the same on Android"
                    i++
                }
                c == '{' && !set -> i += (COUNT.matchAt(p, i) ?: return "{ needs a backslash").value.length - 1
                c in "{}" -> return "$c needs a backslash"
                set && c == ']' -> set = false
                set && (c == '[' || p.startsWith("&&", i) || p.startsWith("--", i)) -> return "sets inside sets work differently on Android"
                set -> Unit
                c == '[' -> { set = true; if (p.getOrNull(i + 1) == '^') i++; if (p.getOrNull(i + 1) in listOf(']', '-')) return "${p[i + 1]} needs a backslash" }
                c == ']' -> return "] needs a backslash"
                p.startsWith("(?", i) -> {
                    GROUP.matchAt(p, i) ?: return "this kind of group is not known to work on Android"
                    if (p.startsWith("(?<=", i) || p.startsWith("(?<!", i)) if (p.substring(i, p.indexOf(')', i)).any { it in "*+{" }) return "looking back needs a fixed length"
                }
            }
            i++
        }
        return if (set) "a set is not closed" else null
    }

    private companion object {
        const val QUOTES = "\"\"\""
        val MADE = Regex("""(?<![A-Za-z.])Regex\(|\.toRegex\(|\.toPattern\(|Pattern\.compile\(|\.matches\("|Regex\.(?!escape)[a-zA-Z]+\(""")
        val COUNT = Regex("""\{[0-9]+(,[0-9]*)?\}""")
        val GROUP = Regex("""\(\?([:=!>]|<=|<!|<[A-Za-z][A-Za-z0-9]*>|[imsx]+[:)])""")
    }
}
