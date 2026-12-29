package plymeld.commands

/**
 * Line-preserving edits of a TOML config file: one value set at a dotted
 * path, the rest of the file byte for byte as it was: comments, blank lines, the order of tables and keys, the
 * quoting of other values. A value is always written in quotes (every value in quotes), a keep mark being
 * part of the value (`"!0.08 mm"`).
 *
 * How a path lands: a line already holding the key (under its table header, or as a dotted key) has its value
 * replaced and keeps a comment after it; otherwise the key is added at the end of the longest table whose name
 * prefixes the path (after its last key line, before the blank lines and comments that lead to the next table);
 * with no such table, a new table named by the path's parent is appended. Keys are matched as TOML reads them
 * (bare or quoted segments, `.` outside quotes); array tables (`[[...]]`) are not edited.
 */
object TomlEdit {
    /** What a [set] did: the new text, the 1-based line, and the value the line held before (null when added). */
    class Change(val text: String, val line: Int, val before: String?)

    fun set(text: String, path: String, value: String): Change {
        val target = segments(path)
        val lines = text.split("\n").toMutableList()   // a trailing "" when the text ends with a newline, kept as is
        var table: List<String> = emptyList()
        var tableHeaderAt = -1
        var bestTable: List<String>? = null; var bestHeaderAt = -1; var bestLastKeyAt = -1
        var lastKeyAt = -1
        for ((i, raw) in lines.withIndex()) {
            val t = raw.trim()
            if (t.startsWith("[")) {
                // the previous table closes: remember it when it prefixes the path better than any before
                if (tableHeaderAt >= 0 && prefixes(table, target) && (bestTable?.let { table.size > it.size } != false)) { bestTable = table; bestHeaderAt = tableHeaderAt; bestLastKeyAt = lastKeyAt }
                if (t.startsWith("[[")) { table = listOf("\u0000"); tableHeaderAt = i; lastKeyAt = i; continue }   // an array table: never matched
                table = segments(t.removePrefix("[").removeSuffix("]").trim()); tableHeaderAt = i; lastKeyAt = i
                continue
            }
            if (t.isEmpty() || t.startsWith("#")) continue
            val eq = keyEnd(raw)
            if (eq < 0) continue
            lastKeyAt = i
            val key = table + segments(raw.substring(0, eq).trim())
            if (key == target) {
                val (before, rest) = valueAndRest(raw.substring(eq + 1))
                lines[i] = raw.substring(0, eq + 1) + " " + quote(value) + rest
                return Change(lines.joinToString("\n"), i + 1, before)
            }
        }
        if (tableHeaderAt >= 0 && prefixes(table, target) && (bestTable?.let { table.size > it.size } != false)) { bestTable = table; bestHeaderAt = tableHeaderAt; bestLastKeyAt = lastKeyAt }
        val bt = bestTable
        if (bt != null && bestHeaderAt >= 0) {
            val keyText = target.drop(bt.size).joinToString(".") { bare(it) }
            val at = bestLastKeyAt + 1
            lines.add(at, "$keyText = ${quote(value)}")
            return Change(lines.joinToString("\n"), at + 1, null)
        }
        // no table holds the path: a new one named by its parent, appended
        val parent = target.dropLast(1); val leaf = target.last()
        val out = StringBuilder(text)
        if (out.isNotEmpty() && !out.endsWith("\n")) out.append("\n")
        if (out.isNotEmpty() && !out.endsWith("\n\n")) out.append("\n")
        val header = if (parent.isEmpty()) "" else "[${parent.joinToString(".") { bare(it) }}]\n"
        out.append(header).append("${bare(leaf)} = ${quote(value)}\n")
        // the new key is the last line; its number is the count of line ends
        return Change(out.toString(), out.count { it == '\n' }, null)
    }

    /**
     * [path] set to [value] with [comment] (lines, without their "# ", wrapped as [commentLines] wraps them) directly above it: a line already holding the path
     * goes first, with the comment directly above it ([unset]), so the new comment replaces the old.
     */
    fun setWithComment(text: String, path: String, value: String, comment: List<String>): String {
        val c = set(unset(text, path).first, path, value)
        val lines = c.text.split("\n").toMutableList()
        val at = c.line - 1
        val indent = lines[at].takeWhile { it == ' ' || it == '\t' }
        lines.addAll(at, commentLines(comment, indent))
        return lines.joinToString("\n")
    }

    /** The widest a comment line plymeld writes into a config file runs, in columns (its indent and `# ` counted). */
    const val COMMENT_WIDTH = 120

    /**
     * [comment] (lines, without their "# ") as the comment lines plymeld writes: each at [indent], starting `# `, wrapped
     * between words to at most [COMMENT_WIDTH] columns; a word longer than that (a path) stays whole, on a line of its own.
     */
    fun commentLines(comment: List<String>, indent: String = ""): List<String> = comment.flatMap { wrapped(it, "$indent# ", "$indent# ") }

    /**
     * A file's [lines] with each note in its comments wrapped as [commentLines] wraps one, the other lines as they are. A
     * note is a comment line and the ones after it that go on with its sentence: the same lead (`#` and one space), not
     * blank, the line before not ending a sentence or a clause (`.`, `:`, `;`); a line further in is an item, a note of its
     * own. A note on one line within [COMMENT_WIDTH] stays as it is; any other is joined and wrapped between words, its
     * continuations under the same lead (an item's two spaces further in, so it reads as one).
     */
    fun wrapComments(lines: List<String>): List<String> {
        val re = Regex("""^(\s*#)( +)(.*)$""")
        val out = ArrayList<String>(); var i = 0
        while (i < lines.size) {
            val m = re.matchEntire(lines[i])
            if (m == null) { out += lines[i]; i++; continue }
            val lead = m.groupValues[1] + m.groupValues[2]
            val text = StringBuilder(m.groupValues[3].trim()); var j = i + 1
            while (j < lines.size) {
                val n = re.matchEntire(lines[j]) ?: break
                if (m.groupValues[2].length > 1 || n.groupValues[1] + n.groupValues[2] != lead || n.groupValues[3].isBlank() || text.isEmpty() || text.last() in ".:;") break
                text.append(' ').append(n.groupValues[3].trim()); j++
            }
            if (j == i + 1 && lines[i].length <= COMMENT_WIDTH) out += lines[i]
            else out += wrapped(text.toString(), lead, if (m.groupValues[2].length > 1) "$lead  " else lead)
            i = j
        }
        return out
    }

    /** [text] wrapped between words to [COMMENT_WIDTH] columns: its first line after [first], the rest after [more]. */
    private fun wrapped(text: String, first: String, more: String): List<String> {
        val out = ArrayList<String>(); val cur = StringBuilder()
        for (word in text.split(' ').filter { it.isNotEmpty() }) {
            if (cur.isNotEmpty() && (if (out.isEmpty()) first else more).length + cur.length + 1 + word.length > COMMENT_WIDTH) { out += (if (out.isEmpty()) first else more) + cur; cur.clear() }
            if (cur.isNotEmpty()) cur.append(' ')
            cur.append(word)
        }
        out += (if (out.isEmpty()) first else more) + cur
        return out
    }

    /**
     * The lines holding [path], or every key under it when [under] (`plan.object.boat.band` takes `band.1.technique`
     * and the rest), removed; a comment line directly above a removed line goes with it (it described that line). The
     * new text and the keys removed, in file order.
     */
    fun unset(text: String, path: String, under: Boolean = false): Pair<String, List<String>> {
        val target = segments(path)
        val lines = text.split("\n")
        val keep = BooleanArray(lines.size) { true }
        val removed = ArrayList<String>()
        var table: List<String> = emptyList()
        for ((i, raw) in lines.withIndex()) {
            val t = raw.trim()
            if (t.startsWith("[[")) { table = listOf("\u0000"); continue }
            if (t.startsWith("[")) { table = segments(t.removePrefix("[").removeSuffix("]").trim()); continue }
            if (t.isEmpty() || t.startsWith("#")) continue
            val eq = keyEnd(raw); if (eq < 0) continue
            val key = table + segments(raw.substring(0, eq).trim())
            val hit = if (under) key.size > target.size && key.subList(0, target.size) == target else key == target
            if (!hit) continue
            keep[i] = false; removed += key.joinToString(".")
            var k = i - 1
            while (k >= 0 && keep[k] && lines[k].trim().startsWith("#") && !lines[k].trim().startsWith("# Written")) { keep[k] = false; k-- }
        }
        return lines.filterIndexed { i, _ -> keep[i] }.joinToString("\n") to removed
    }

    /** [rename] to one path. */
    fun rename(text: String, oldPath: String, newPath: String, value: String): String = rename(text, oldPath, listOf(newPath to value))

    /**
     * The line holding [oldPath] rewritten in place as a line for each of [to] (a path and its value), its comments (after it,
     * on the first; and above it) kept, when the table the line is under also prefixes every new path; else [oldPath] unset
     * and each new one set ([unset], [set]). The text unchanged when the file has no such key.
     */
    fun rename(text: String, oldPath: String, to: List<Pair<String, String>>): String {
        val target = segments(oldPath); val paths = to.map { segments(it.first) }
        val lines = text.split("\n").toMutableList()
        var table: List<String> = emptyList()
        for ((i, raw) in lines.withIndex()) {
            val t = raw.trim()
            if (t.startsWith("[[")) { table = listOf("\u0000"); continue }
            if (t.startsWith("[")) { table = segments(t.removePrefix("[").removeSuffix("]").trim()); continue }
            if (t.isEmpty() || t.startsWith("#")) continue
            val eq = keyEnd(raw); if (eq < 0) continue
            if (table + segments(raw.substring(0, eq).trim()) != target) continue
            if (paths.all { table.size < it.size && it.subList(0, table.size) == table }) {
                val indent = raw.takeWhile { it == ' ' || it == '\t' }
                val (_, rest) = valueAndRest(raw.substring(eq + 1))
                val end = if (raw.endsWith("\r")) "\r" else ""
                lines[i] = paths.indices.joinToString("\n") { k ->
                    indent + paths[k].drop(table.size).joinToString(".") { bare(it) } + " = " + quote(to[k].second) + (if (k == 0) rest else end) }
                return lines.joinToString("\n")
            }
            return to.fold(unset(text, oldPath).first) { t, (path, value) -> set(t, path, value).text }
        }
        return text
    }

    /** The value a key line holds (unquoted), or null when the file has no such key. */
    fun get(text: String, path: String): String? {
        val target = segments(path)
        var table: List<String> = emptyList()
        for (raw in text.split("\n")) {
            val t = raw.trim()
            if (t.startsWith("[[")) { table = listOf("\u0000"); continue }
            if (t.startsWith("[")) { table = segments(t.removePrefix("[").removeSuffix("]").trim()); continue }
            if (t.isEmpty() || t.startsWith("#")) continue
            val eq = keyEnd(raw); if (eq < 0) continue
            if (table + segments(raw.substring(0, eq).trim()) == target) return valueAndRest(raw.substring(eq + 1)).first
        }
        return null
    }

    private fun prefixes(table: List<String>, target: List<String>) = table.isNotEmpty() && table.size < target.size && target.subList(0, table.size) == table

    /** The index of the `=` that ends a key on [line], or -1 (a `=` inside a quoted key segment does not count). */
    private fun keyEnd(line: String): Int {
        var q: Char? = null
        for ((i, c) in line.withIndex()) {
            when {
                q != null -> if (c == q) q = null
                c == '"' || c == '\'' -> q = c
                c == '=' -> return i
                c == '#' -> return -1
            }
        }
        return -1
    }

    /** A dotted key or table name as TOML segments: bare segments as they are, quoted ones without their quotes. */
    fun segments(key: String): List<String> {
        val out = ArrayList<String>(); val cur = StringBuilder(); var q: Char? = null
        for (c in key) {
            when {
                q != null -> if (c == q) q = null else cur.append(c)
                c == '"' || c == '\'' -> q = c
                c == '.' -> { out += cur.toString().trim(); cur.clear() }
                else -> cur.append(c)
            }
        }
        out += cur.toString().trim()
        return out
    }

    /** The value on a line after its `=`: the unquoted text and the rest of the line (a comment, kept). */
    private fun valueAndRest(after: String): Pair<String, String> {
        val s = after.trimStart()
        if (s.startsWith("\"")) {
            var i = 1; val v = StringBuilder()
            while (i < s.length && s[i] != '"') { if (s[i] == '\\' && i + 1 < s.length) { i++; v.append(when (s[i]) { 'n' -> '\n'; 't' -> '\t'; else -> s[i] }) } else v.append(s[i]); i++ }
            return v.toString() to s.substring(minOf(i + 1, s.length))
        }
        if (s.startsWith("'")) { val end = s.indexOf('\'', 1).let { if (it < 0) s.length else it }; return s.substring(1, end) to s.substring(minOf(end + 1, s.length)) }
        val hash = s.indexOf(" #").let { if (it < 0) s.length else it }
        return s.substring(0, hash).trim() to (if (hash < s.length) s.substring(hash) else "")
    }

    private fun quote(v: String) = "\"" + v.replace("\\", "\\\\").replace("\"", "\\\"") + "\""
    /** A key segment as TOML writes it: bare when it may be, quoted otherwise. */
    private fun bare(s: String) = if (s.matches(Regex("[A-Za-z0-9_-]+"))) s else "\"" + s.replace("\"", "\\\"") + "\""
}
