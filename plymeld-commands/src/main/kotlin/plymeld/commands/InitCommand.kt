package plymeld.commands

import com.github.ajalt.clikt.core.CliktCommand
import com.github.ajalt.clikt.core.UsageError
import com.github.ajalt.clikt.core.terminal
import com.github.ajalt.clikt.parameters.options.option
import com.github.ajalt.clikt.parameters.types.path
import com.github.ajalt.mordant.input.interactiveSelectList
import com.github.ajalt.mordant.terminal.Terminal
import com.github.ajalt.mordant.terminal.YesNoPrompt
import com.github.ajalt.mordant.terminal.prompt
import java.nio.file.Files
import java.nio.file.Path

/** `plymeld init`: the first-use setup in the terminal ([InitFlow]); the window has its own face on [FirstUse]. */
class InitCommand : CliktCommand(name = "init") {
    override fun help(context: com.github.ajalt.clikt.core.Context) =
        "Set up plymeld: your printers (each a model plymeld ships), their tools and build plates, your filaments, and what is loaded " +
            "where, written to plymeld's config folder; it ends by slicing a test cube with them. It asks first what has no answer " +
            "of its own (the nozzle fitted, and the build area and speeds of a model that names none), then lists the model's " +
            "values (its speeds, g-code and limits) to take at once or one by one. Arrow keys choose, Enter confirms, " +
            "Ctrl+C stops without writing anything. A command run in a terminal with no -cf and an empty config folder starts it too."

    private val folder by option("--folder", metavar = "DIR",
        help = "write the setup here instead of plymeld's config folder (a folder holding no .toml file)").path()

    override fun run() {
        InitFlow(terminal, ::echo).run(folder ?: plymeld.config.UserDirs.current().config)
    }
}

/**
 * The questions of [FirstUse], asked in a terminal: arrow-key lists for every choice, a line for every value, each with its
 * default and why; per printer, what is asked first ([FirstUse.Ask.first]), then the model's values listed and taken at once
 * or asked one by one. Ctrl+C at any question stops it and nothing is written (a list stops cleanly; a line prompt ends the
 * program, before anything was written). Esc does not: the terminal library's lists and prompts take no Esc. Ends with the
 * files written and a test cube sliced.
 */
class InitFlow(terminal: Terminal, private val say: (String) -> Unit) {
    private class Stopped : RuntimeException()

    /**
     * The terminal asked on: [terminal] itself, or, where it reports no width (a pseudo-terminal whose size was never set),
     * the same terminal at [FALLBACK_WIDTH] columns, as a list drawn at width 0 shows every entry blank.
     */
    private val t: Terminal = sized(terminal)

    companion object {
        /** 80 x 24: the classic terminal size (plymeld's choice), for a terminal that reports none. */
        const val FALLBACK_WIDTH = 80
        const val FALLBACK_HEIGHT = 24

        /** [terminal], or the same terminal at [FALLBACK_WIDTH] columns where it reports no width. */
        internal fun sized(terminal: Terminal): Terminal = if (terminal.size.width > 0) terminal else Terminal(width = FALLBACK_WIDTH,
            height = terminal.size.height.takeIf { it > 0 } ?: FALLBACK_HEIGHT, terminalInterface = terminal.terminalInterface)

        /**
         * How the files in [dir] are read: by themselves when [dir] is plymeld's own config folder ([own]), else only when
         * named with -cf.
         */
        internal fun readAdvice(dir: Path, own: Path = plymeld.config.UserDirs.current().config): String =
            if (dir.toAbsolutePath().normalize() == own.toAbsolutePath().normalize()) "no -cf needed"
            else "passing the files with -cf '${dir.resolve("*.toml")}' (plymeld reads them by itself only from its own config folder)"
    }

    /** Whether a terminal can ask: input and output both interactive. */
    val canAsk: Boolean get() = t.terminalInfo.inputInteractive && t.terminalInfo.outputInteractive

    /** Sets up [dir]; true when written and checked, false when stopped (nothing written). */
    fun run(dir: Path): Boolean {
        if (!canAsk) throw UsageError("plymeld init asks its questions in a terminal: run it in one")
        FirstUse.folderProblem(dir)?.let { throw UsageError("$it, or give plymeld init another folder with --folder") }
        val c = FirstUse.choices()
        val taken = c.taken.toMutableSet()
        return try {
            say("plymeld init: your printers, then your filaments, then what is loaded where. Ctrl+C stops; nothing is written until the end.")
            val printers = ArrayList<FirstUse.Printer>()
            while (true) {
                val done = "done: no more printers"
                val other = "my printer is not listed"
                val pick = select(if (printers.isEmpty()) "Which printer do you have?" else "Another printer?",
                    c.models.map { "${it.name} (${it.id})" } + (if (printers.isEmpty()) listOf(other) else listOf(done, other)))
                if (pick == done) break
                if (pick == other) {
                    say("plymeld ships ${c.models.joinToString { it.name }}. Another printer is described in its own config first " +
                        ", then set up with plymeld edit.")
                    if (printers.isEmpty()) throw Stopped() else break
                }
                val m = c.models.first { "${it.name} (${it.id})" == pick }
                val key = key("A name for this printer", m.id.substringAfterLast('-'), taken)
                // first what has no answer of its own (FirstUse.Ask.first), then the model's values in one go
                val values = LinkedHashMap<String, String>()
                for (a in FirstUse.printerAsks(m).filter { it.first }) answer(a, values)?.let { values[a.path] = it }
                val secrets = LinkedHashMap<String, String>()
                val conn = FirstUse.connectionAsks(m)
                val host = answer(conn.first(), values)
                if (host != null) {
                    values["connection.host"] = host
                    FirstUse.api(m)?.let { values["connection.api"] = it }
                    for (a in conn.drop(1)) answer(a, values)?.let { secrets[a.path] = it }
                }
                // a tool with the same nozzle as tool 1 shares its values (one map), so the model's values below fill both
                val ts = ArrayList<FirstUse.Tool>()
                val own = ArrayList<Pair<String, LinkedHashMap<String, String>>>()   // each tool with values of its own
                for (i in 1..m.toolheads) {
                    val tk = key("A name for tool $i of $key", "$key-t$i", taken)
                    val same = i > 1 && yes("The same nozzle as tool 1?")
                    val tv = if (same) own.first().second else LinkedHashMap<String, String>().also { v ->
                        for (a in FirstUse.toolAsks(m).filter { it.first }) answer(a, values, v)?.let { v[a.path] = it }
                        own += tk to v
                    }
                    ts += FirstUse.Tool(tk, i, tv, null)
                }
                modelValues(key, FirstUse.modelValues(m, own.indices.toList()).map { (t, a) ->
                    if (t == null) Later(a, "machine", "", values, values)
                    else Later(a, "tool", if (m.toolheads > 1) "${own[t].first}: " else "", values, own[t].second)
                })
                val plate = select("Which build plate is on $key?", c.plates)
                printers += FirstUse.Printer(key, m.id, values, ts, plate, secrets)
            }
            val filaments = ArrayList<FirstUse.Filament>()
            say("Your filaments. ${FirstUse.FILAMENTS_INTRO}")
            while (true) {
                val done = "done: no more filaments"
                fun label(b: FirstUse.Base) = "${b.kind}, starting from ${b.startsFrom}"
                val pick = select(if (filaments.isEmpty()) "What material is a filament you print with?" else "Another filament?",
                    c.filaments.map(::label) + (if (filaments.isEmpty()) emptyList() else listOf(done)))
                if (pick == done) break
                val base = c.filaments.first { label(it) == pick }
                val key = key("A name for this filament", base.kind.lowercase(), taken)
                val color = text("Its color (#RRGGBB, for the pictures; empty: none)", null, optional = true)
                filaments += FirstUse.Filament(key, base.key, color)
            }
            // what is loaded: the first tool of each printer gets a filament (a print needs one), the others may stay empty;
            // only filaments the printer's plate has a bed temperature for (another kind cannot print on it)
            val kindOf = filaments.associate { f -> f.key to c.filaments.first { it.key == f.like }.kind }
            val loaded = printers.map { p ->
                var plate = p.plate
                while (filaments.none { c.suits(plate, kindOf.getValue(it.key)) }) {
                    say("None of your filaments prints on $plate (it has no bed temperature for ${filaments.joinToString { kindOf.getValue(it.key) }}).")
                    plate = select("Which build plate is on ${p.key}?", c.plates.filter { pl -> filaments.any { c.suits(pl, kindOf.getValue(it.key)) } })
                }
                val fits = filaments.filter { c.suits(plate, kindOf.getValue(it.key)) }.map { it.key }
                val ts = p.tools.mapIndexed { i, tool ->
                    val none = "nothing loaded"
                    val pick = select("Which filament is in ${tool.key}? (those that print on $plate)", fits + (if (i == 0) emptyList() else listOf(none)))
                    FirstUse.Tool(tool.key, tool.index, tool.values, pick.takeUnless { it == none })
                }
                FirstUse.Printer(p.key, p.model, p.values, ts, plate, p.secrets)
            }
            val answers = FirstUse.Answers(loaded, filaments)
            val files = FirstUse.files(answers, dir)
            // checked before anything is written: a test cube sliced on each printer
            val ok = FirstUse.trial(files, loaded.map { it.key }, say)
            if (!ok && !yes("The test cube did not slice with these answers (above). Write the files anyway, to fix with plymeld edit?", default = false)) throw Stopped()
            say("These files go in $dir: ${files.keys.joinToString()}")
            if (!yes("Write them?")) throw Stopped()
            for (p in FirstUse.write(files, dir)) say("  wrote $p")
            // printing needs the printer reached: its address and credentials asked, now that they are written
            val unreached = ArrayList<String>()
            for (p in FirstUse.connected(answers)) {
                if (!yes("Ask $p for its state now (it must be switched on)?")) { unreached += p; continue }
                if (FirstUse.reach(dir, p, say)) say("$p answered: plymeld printer send can reach it")
                else {
                    unreached += p
                    say("$p did not answer (above): check it is on, and its address (${dir.resolve("10_printers.toml")})" +
                        (if (loaded.first { it.key == p }.secrets.isNotEmpty()) " and credentials (${dir.resolve("secrets/$p.toml")})" else "") +
                        "; plymeld printer status --machine $p asks again")
                }
            }
            // plymeld reads its own config folder by itself; files written anywhere else are read only when named
            val cf = readAdvice(dir)
            if (ok) say((if (unreached.isEmpty()) "Set up: plan, slice, and print with plymeld plan / slice / printer send, $cf."
                else "Set up: plan and slice with plymeld plan / slice, $cf; printing waits on reaching ${unreached.joinToString()}.") +
                (if (loaded.size > 1) " The first printer prints unless --machine names another (job.machine, 40_job.toml)." else ""))
            ok
        } catch (e: Stopped) {
            say("plymeld init stopped: nothing written.")
            false
        }
    }

    private fun select(title: String, entries: List<String>): String =
        t.interactiveSelectList(entries, title = title) ?: throw Stopped()

    private fun yes(question: String, default: Boolean = true): Boolean = YesNoPrompt(question, t, default = default).ask() ?: throw Stopped()

    /** A line of text; null = left empty where [optional]. The end of input stops. */
    private fun text(question: String, default: String?, optional: Boolean = false, hide: Boolean = false): String? {
        while (true) {
            // hidden input shows nothing as it is typed: said, so a user does not take it for a frozen prompt
            val v = t.prompt(if (hide) "$question (typing is hidden)" else question, default = default, hideInput = hide) ?: throw Stopped()
            if (v.isNotBlank()) return v.trim()
            if (optional) return null
            say("  an answer is needed here")
        }
    }

    /**
     * [a] asked: its source said, then a list for a choice, else a line. A default that is a formula is shown with what it
     * works out to with the answers so far ([machine], the printer's; [tool], this tool's). A value of several commands is
     * typed on one line here, `\n` between them.
     */
    private fun answer(a: FirstUse.Ask, machine: Map<String, String>, tool: Map<String, String>? = null): String? {
        say("  ${a.why}")
        val entry = if (tool == null) "machine" else "tool"
        a.default?.let { d -> FirstUse.worked(entry, a.path, d, machine, tool.orEmpty())?.let { w -> say("  $d works out to ${w.value ?: "nothing yet (${w.problem})"}") } }
        val question = a.question.replaceFirstChar { it.uppercase() } + (if (a.lines) " (one line; \\n between commands)" else "")
        return if (a.choices.isNotEmpty()) select("$question?", a.choices.sortedByDescending { it == a.default })
        else text(question, a.default, a.optional, a.secret)
    }

    /** One of the model's values: its question, its entry (`machine` or `tool`), a label before it (the tool's key), and the answers it goes in. */
    private class Later(val ask: FirstUse.Ask, val entry: String, val label: String, val machine: Map<String, String>, val into: MutableMap<String, String>)

    /**
     * The model's values of printer [key] ([FirstUse.MODEL_VALUES]: every value not asked first), listed by question and
     * value, a formula with what it works out to; taken all at once (the default), or asked one by one.
     */
    private fun modelValues(key: String, later: List<Later>) {
        if (later.isEmpty()) return
        // worked out with every default in place, as taking them all would leave them
        fun withDefaults(answers: Map<String, String>) = answers + later.filter { it.into === answers && it.ask.default != null && it.ask.path !in answers }.associate { it.ask.path to it.ask.default!! }
        say("${FirstUse.MODEL_VALUES} for $key (each with where it comes from; change any later with plymeld edit):")
        for (l in later) {
            val shown = l.ask.default?.let { d ->
                if (l.entry == "machine") FirstUse.withWorked("machine", l.ask.path, d, withDefaults(l.into))
                else FirstUse.withWorked("tool", l.ask.path, d, withDefaults(l.machine), withDefaults(l.into))
            } ?: "none"
            say("  ${l.label}${l.ask.question}: $shown  [${l.ask.why}]")
        }
        if (yes("Use the model's values for these ${later.size}?")) {
            for (l in later) l.ask.default?.let { l.into[l.ask.path] = it }
            return
        }
        for (l in later) {
            if (l.label.isNotEmpty()) say("${l.label.removeSuffix(": ")}:")
            (if (l.entry == "machine") answer(l.ask, l.into) else answer(l.ask, l.machine, l.into))?.let { l.into[l.ask.path] = it }
        }
    }

    private fun key(question: String, default: String, taken: MutableSet<String>): String {
        var d = default
        var n = 2
        while (FirstUse.keyProblem(d, taken) != null) d = "$default-${n++}"
        while (true) {
            val k = text(question, d)!!
            val problem = FirstUse.keyProblem(k, taken)
            if (problem == null) { taken += k; return k }
            say("  $problem")
        }
    }
}
