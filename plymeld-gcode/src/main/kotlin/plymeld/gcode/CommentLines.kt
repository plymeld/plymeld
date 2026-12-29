package plymeld.gcode

/**
 * The longest comment line a g-code file may hold, and how plymeld keeps its own comments within it
 * (hardware.machine.<key>.gcode.comment.max; docs/gcode-format.md, "Long comments").
 *
 * Some printers' firmware reads a file's lines into a buffer of fixed size, and a comment longer than it may stop the
 * print or be misread. plymeld's comments are the one thing it writes that can grow long (the source block's values, a
 * calibration plate's conditions, a long model name in an object marker), so every file it writes keeps each comment line
 * within the machine's cap ([wrap]): a longer one is continued on the lines after it, each starting [CONTINUATION]
 * (`;+`), a comment to any firmware. The continuation holds the characters that follow exactly as they were, the space it
 * broke at first, so a reader joins a line back by appending each continuation after its first two characters ([join]):
 * the line as it was, byte for byte. A file with no continuation reads as it is (every file written before the cap).
 *
 * A comment is broken before a space, the last one that leaves the line within the cap, never in the leading `;` and the
 * spaces after it (so a `; key = value` line's key stays whole); a word longer than the cap is cut where the cap falls,
 * and is joined back the same. A command line is never broken: what follows its `;` is the command's own comment.
 */
object CommentLines {
    /** A line's start that says it continues the line before it. */
    const val CONTINUATION = ";+"

    /** Whether [line] is a comment of its own: its first character other than a space or a tab is `;`. */
    fun isComment(line: String): Boolean {
        for (c in line) { if (c == ' ' || c == '\t') continue; return c == ';' }
        return false
    }

    /**
     * [line] as the lines that hold it within [max] characters each: itself when it fits or is not a comment ([isComment]),
     * else its first stretch and then continuations ([CONTINUATION] and the characters that follow, exactly). Joined
     * ([join]) they are [line] again.
     */
    fun wrapLine(line: String, max: Int): List<String> {
        require(max > CONTINUATION.length + 1) { "a comment line's cap must leave room for a continuation: $max" }
        if (line.length <= max || !isComment(line)) return listOf(line)
        val out = ArrayList<String>()
        var p = 0
        var first = true
        while (true) {
            val room = if (first) max else max - CONTINUATION.length
            val prefix = if (first) "" else CONTINUATION
            if (line.length - p <= room) { out += prefix + line.substring(p); break }
            // the earliest a stretch may end: after the comment's `;` (the first stretch) and the spaces that follow
            var q = if (first) line.indexOf(';') + 1 else p
            while (q < line.length && line[q] == ' ') q++
            // the last space within the room that ends a word (not one of a run of spaces)
            var b = -1
            var k = p + room
            while (k > q) { if (line[k] == ' ' && line[k - 1] != ' ') { b = k; break }; k-- }
            if (b < 0) {
                // no space to break at: the word is cut where the room ends, never between a surrogate pair's halves
                b = p + room
                if (Character.isHighSurrogate(line[b - 1]) && b - 1 > p) b--
            }
            out += prefix + line.substring(p, b)
            p = b
            first = false
        }
        return out
    }

    /** [text] with every comment line longer than [max] continued on the lines after it ([wrapLine]); every other line as it is. */
    fun wrap(text: String, max: Int): String {
        if (text.isEmpty()) return text
        // a cheap pass first: most files hold no line over the cap, and are returned as they are
        var start = 0; var any = false
        while (start < text.length) {
            val end = text.indexOf('\n', start).let { if (it < 0) text.length else it }
            if (end - start > max && isComment(text.substring(start, end))) { any = true; break }
            start = end + 1
        }
        if (!any) return text
        val b = StringBuilder(text.length + text.length / 50)
        start = 0
        while (start < text.length) {
            val nl = text.indexOf('\n', start)
            val end = if (nl < 0) text.length else nl
            val line = text.substring(start, end)
            val pieces = wrapLine(line, max)
            for ((i, piece) in pieces.withIndex()) { if (i > 0) b.append('\n'); b.append(piece) }
            if (nl >= 0) b.append('\n')
            start = end + 1
        }
        return b.toString()
    }

    /** [text] with every continuation joined back onto the line before it: each line break followed by `;+` taken out. */
    fun join(text: String): String {
        if (!text.contains("\n" + CONTINUATION)) return text
        val b = StringBuilder(text.length)
        var i = 0
        while (i < text.length) {
            val c = text[i]
            if (c == '\n' && text.startsWith(CONTINUATION, i + 1)) {
                // a line ended "\r\n" loses its "\r" with the break
                if (b.isNotEmpty() && b[b.length - 1] == '\r') b.setLength(b.length - 1)
                i += 1 + CONTINUATION.length
                continue
            }
            b.append(c); i++
        }
        return b.toString()
    }

    /** [lines] with each continuation joined onto the line before it: one line for every line a writer meant. */
    fun join(lines: Sequence<String>): Sequence<String> = sequence {
        var held: StringBuilder? = null
        for (l in lines) {
            if (held != null && l.startsWith(CONTINUATION)) { held.append(l, CONTINUATION.length, l.length); continue }
            held?.let { yield(it.toString()) }
            held = StringBuilder(l)
        }
        held?.let { yield(it.toString()) }
    }

    /** Line [i] of [lines] joined with the continuations after it ([join]), for a reader that walks a file's lines by index. */
    fun at(lines: List<String>, i: Int): String {
        if (i + 1 >= lines.size || !lines[i + 1].startsWith(CONTINUATION)) return lines[i]
        val b = StringBuilder(lines[i])
        var k = i + 1
        while (k < lines.size && lines[k].startsWith(CONTINUATION)) { b.append(lines[k], CONTINUATION.length, lines[k].length); k++ }
        return b.toString()
    }

    /** The lines of [text], each continuation joined back ([join]). */
    fun lines(text: String): List<String> = join(text).lines()

    /**
     * [lines] with each line joined to its continuations ([join]) where it starts, and an empty line in place of each
     * continuation: as many lines as the file has, each at its own number, for a reader that names lines by number.
     */
    fun joinInPlace(lines: Sequence<String>): Sequence<String> = sequence {
        var held: StringBuilder? = null
        var continued = 0
        for (l in lines) {
            if (held != null && l.startsWith(CONTINUATION)) { held.append(l, CONTINUATION.length, l.length); continued++; continue }
            held?.let { yield(it.toString()); repeat(continued) { yield("") } }
            held = StringBuilder(l); continued = 0
        }
        held?.let { yield(it.toString()); repeat(continued) { yield("") } }
    }

    /**
     * The comment lines of [lines] longer than [max] characters: (1-based line number, its length) for each, up to
     * [limit]. Commands are not judged (a command's own comment counts with its command).
     */
    fun tooLong(lines: Sequence<String>, max: Int, limit: Int = Int.MAX_VALUE): List<Pair<Int, Int>> {
        val out = ArrayList<Pair<Int, Int>>()
        for ((i, l) in lines.withIndex()) if (l.length > max && isComment(l)) { out += (i + 1) to l.length; if (out.size >= limit) break }
        return out
    }

    /**
     * A writer that passes g-code on to [target] with every comment line longer than [max] continued on the lines after
     * it ([wrap]), as it streams: each line is held until its end. [close] passes on a last line that has no line end.
     */
    class Wrapping(private val target: java.io.Writer, private val max: Int) : java.io.Writer() {
        private val line = StringBuilder()
        override fun write(cbuf: CharArray, off: Int, len: Int) {
            for (i in off until off + len) {
                val c = cbuf[i]
                if (c != '\n') { line.append(c); continue }
                val pieces = wrapLine(line.toString(), max)
                for (p in pieces) { target.write(p); target.write("\n") }
                line.setLength(0)
            }
        }
        override fun flush() = target.flush()
        override fun close() {
            if (line.isNotEmpty()) { val pieces = wrapLine(line.toString(), max); target.write(pieces.joinToString("\n")); line.setLength(0) }
            target.close()
        }
    }

    /** The words a refusal says a line over the cap in: its length, the cap, the setting, and why it matters. */
    fun tooLongWords(length: Int, max: Int): String =
        "a comment line $length characters long, over the machine's cap of $max (hardware.machine.<key>.gcode.comment.max): " +
            "a printer's firmware may read lines into a buffer of fixed size, and stop at or misread a longer one"
}
