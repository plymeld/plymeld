package plymeld.commands

import java.nio.file.Files
import java.nio.file.Path

/**
 * The first-use setup, one implementation for both faces (`plymeld init` in the terminal, the window's setup): the
 * printers, each a machine of a bundled model with its tools, build plate, and network address; the filaments, each
 * starting from plymeld's values for its material; and which filament is loaded in which tool. [printerAsks], [toolAsks]
 * and [connectionAsks] list what to ask, each with the default offered and where that default comes from, and whether it
 * is asked first or is one of [MODEL_VALUES], offered together ([Ask.first]); [worked] says what a formula answer works
 * out to with the answers so far; [files] renders the answers as the
 * config folder's files; [check] slices a test cube with them, as `plymeld slice` would, so a setup that comes out of it
 * plans, slices, and prints.
 */
object FirstUse {
    /** A bundled printer model, as the setup offers it; [arcs] and [excludeObject]: whether its command list has G2 / G3 and EXCLUDE_OBJECT_DEFINE. */
    class Model(val id: String, val name: String, val toolheads: Int, val dialect: String, val limits: Map<String, Double>,
                val arcs: Boolean, val excludeObject: Boolean, val accepts: Set<String>,
                /** What the model gives a machine to start from (hardware.model.<key>.build.*, gcode.*), with its evidence. */
                val build: Map<String, String> = emptyMap(), val buildWhy: String? = null,
                val start: String? = null, val end: String? = null, val gcodeWhy: String? = null,
                val pause: String? = null, val pictures: String? = null,
                /** The maker's top print speed (hardware.model.<key>.motion.print.speed) and its evidence. */
                val printSpeed: String? = null, val printSpeedWhy: String? = null,
                /** The hottest the maker lets the first toolhead's nozzle be set (toolhead.0.temperature.max) and the toolhead's evidence. */
                val nozzleMax: String? = null, val nozzleMaxWhy: String? = null) {
        /**
         * The evidence line of g-code value [path] (gcode.start, gcode.pause, ...): the line naming it (`kind: gcode.end: ...`);
         * null when none does, so one value never shows another's evidence.
         */
        fun gcodeWhy(path: String): String? = gcodeWhy?.lines()?.firstOrNull { "$path:" in it }
    }

    /** A bundled filament the setup offers to start from (its key, its kind: PLA, PETG, ...). */
    class Base(val key: String, val kind: String) {
        /** What a filament made from it starts from, in words, its key last (`like` names it in the file). */
        val startsFrom: String get() = "plymeld's values for $kind ($key)"
    }

    /** What a filament of the setup is, said where the filaments are asked (the window's and init's words). */
    const val FILAMENTS_INTRO = "Add one for each spool you print with. Each starts from plymeld's values for its material " +
        "(PLA, PETG, and so on), which you can change later."

    /**
     * What the bundled config offers: printer models, build plates, filaments; every key it already uses; and the filament
     * kinds each plate has a bed temperature for (a kind with none cannot print on it).
     */
    class Choices(val models: List<Model>, val plates: List<String>, val filaments: List<Base>, val taken: Set<String>,
                  val plateKinds: Map<String, Set<String>>) {
        fun suits(plate: String, kind: String) = kind in plateKinds[plate].orEmpty()
    }

    /**
     * One value to ask for: the config path it sets under its entry, the question, the default offered (null: none, the
     * answer is required unless [optional]) and where that default comes from; [choices] for a value of a fixed set,
     * [secret] for one that goes in a secrets file, not the config. [first]: asked before the model's values, as a value
     * with no answer of its own (no default, and required: the generic printer's build area), or one only the user knows
     * (the nozzle fitted); every other value is one of the model's values, offered together and taken at once or one by one.
     * [lines]: commands, one per line, kept as one value with `\n` between them (each side shows it its own way: lines in the
     * window, one line in the terminal).
     */
    class Ask(val path: String, val question: String, val default: String?, val why: String,
              val choices: List<String> = emptyList(), val optional: Boolean = false, val secret: Boolean = false,
              val first: Boolean = default == null && !optional, val lines: Boolean = false)

    /** A [lines] value's commands as lines (its `\n` as line breaks), to edit as text of several lines. */
    fun asLines(value: String): String = value.replace("\\n", "\n")
    /** Text of several lines back as a [lines] value: one line, `\n` between the commands, as the setup keeps it. */
    fun fromLines(text: String): String = text.replace("\r\n", "\n").replace("\n", "\\n")

    class Tool(val key: String, val index: Int, val values: Map<String, String>, val filament: String?)
    class Printer(val key: String, val model: String, val values: Map<String, String>, val tools: List<Tool>, val plate: String,
                  val secrets: Map<String, String>)
    class Filament(val key: String, val like: String, val color: String?)
    class Answers(val printers: List<Printer>, val filaments: List<Filament>)

    fun choices(): Choices {
        val c = plymeld.config.Config(plymeld.config.ConfigStack(plymeld.config.ConfigFiles.bundled()), emptyList())
        val models = plymeld.config.Models.library(c).all.map { d ->
            fun text(vararg rest: String) = c.entry(listOf("hardware", "model", d.id) + rest)?.value as? String
            Model(d.id, d.name, maxOf(1, d.toolheads.size), d.dialect, d.motion.mapValues { it.value.value },
                d.supports("G2") && d.supports("G3"), d.supports("EXCLUDE_OBJECT_DEFINE"),
                listOf("M140", "G28", "M190", "G90", "T0", "M109", "M104", "M106", "G1").filter(d::supports).toSet(),
                listOf("x", "y", "z").mapNotNull { a -> text("build", a)?.let { a to it } }.toMap(), text("evidence", "build"),
                text("gcode", "start"), text("gcode", "end"), text("evidence", "gcode"),
                text("gcode", "pause"), text("gcode", "pictures"),
                text("motion", "print", "speed"), text("evidence", "motion", "print", "speed"),
                text("toolhead", "0", "temperature", "max"), text("toolhead", "0", "evidence")?.lines()?.firstOrNull { "temperature" in it })
        }
        val filaments = c.keysOf("filament").map { k -> Base(k, (c.entry(listOf("hardware", "filament", k, "kind"))?.value as? String) ?: "") }
        val plates = c.keysOf("plate")
        val kinds = plates.associateWith { p ->
            c.values.values.filter { it.path.size == 7 && it.path.subList(0, 4) == listOf("hardware", "plate", p, "bed") && it.path.subList(5, 7) == listOf("temperature", "print") }
                .map { it.path[4] }.toSet()
        }
        return Choices(models, plates, filaments, c.keys.keys.toSet(), kinds)
    }

    /** The protocol `plymeld printer` speaks to a model's machines, by its g-code dialect; null: not one plymeld knows. */
    fun api(m: Model): String? = when (m.dialect) { "flashforge" -> "flashforge-http"; "qidi", "klipper" -> "moonraker"; else -> null }

    /** What to ask for a printer of model [m] (paths under hardware.machine.<key>). */
    fun printerAsks(m: Model): List<Ask> {
        fun limit(name: String, unit: String) = m.limits[name]?.let { "${num(it)} $unit" }
        val buildWhy = if (m.build.isEmpty()) "the printable area's size: from your printer's specifications"
            else "the model's build area (${m.buildWhy ?: m.name}); check yours"
        return listOf(
            Ask("build.x", "the build area's width (x)", m.build["x"], buildWhy),
            Ask("build.y", "the build area's depth (y)", m.build["y"], if (m.build.isEmpty()) buildWhy else "the model's, as above"),
            Ask("build.z", "the build height (z)", m.build["z"], if (m.build.isEmpty()) buildWhy else "the model's, as above"),
            // asked with the build area where the model gives none (a printer whose size is typed is one whose corner is too)
            Ask("build.origin", "where x 0, y 0 is", "front-left", "most printers: the bed's front-left corner", listOf("front-left", "center"), first = m.build.isEmpty()),
            // the top speed and acceleration: the model's limits as written (unset, the machine takes its model's); the speeds and
            // accelerations below are formulas of them, so a changed limit carries through. A model that gives no acceleration
            // has it typed first (the travel acceleration below is worked out from it, so it cannot stand in); one that gives no
            // top speed leaves it unset, its travel speed standing in
            Ask("motion.speed.max", "its top speed (the axes' fastest)", limit("max_velocity", "mm/s"),
                if (m.limits["max_velocity"] != null) "the model's firmware limit (${m.name})" else "the model names none; empty: its travel speed stands in", optional = true),
            Ask("motion.acceleration.max", "its highest acceleration", limit("max_accel", "mm/s2"),
                if (m.limits["max_accel"] != null) "the model's firmware limit (${m.name})" else "the model names none: your printer's firmware limit (Klipper's max_accel)"),
            // the maker's print speed, else the top speed as a formula; a model that gives neither has it typed first
            Ask("motion.print.speed", "the fastest it prints", m.printSpeed ?: "= machine.motion.speed.max".takeIf { m.limits["max_velocity"] != null },
                (if (m.printSpeed != null) "the maker's top print speed (${m.printSpeedWhy ?: m.name})"
                    else if (m.limits["max_velocity"] != null) "its top speed (the model names no print speed)"
                    else "the model names none: your printer's top speed (Klipper's max_velocity)") + "; a slower print is a lower number"),
            Ask("motion.print.acceleration", "the acceleration it prints at", "= machine.motion.acceleration.max / 2", "half its highest: plymeld's stand-in until a motion plate measures it"),
            // travel prints nothing, so it goes at the top speed where the model gives one, not at the print speed (where it gives
            // none, the top speed is the travel speed: a formula of it would go round)
            Ask("motion.travel.speed", "the speed it travels at (moves that do not print)", if (m.limits["max_velocity"] != null) "= machine.motion.speed.max" else "= machine.motion.print.speed",
                if (m.limits["max_velocity"] != null) "its top speed: a travel prints nothing" else "as fast as it prints"),
            Ask("motion.travel.acceleration", "the acceleration it travels at", "= machine.motion.acceleration.max", "its highest"),
            Ask("firmware.arcs", "whether its firmware takes arcs (G2 / G3)", m.arcs.toString(),
                if (m.arcs) "the model's command list has G2 and G3" else "the model's command list has no G2 / G3", listOf("true", "false")),
            Ask("firmware.exclude_object", "whether its firmware can cancel one object mid-print", m.excludeObject.toString(),
                if (m.excludeObject) "the model's command list has EXCLUDE_OBJECT_DEFINE" else "the model's command list has no EXCLUDE_OBJECT_DEFINE", listOf("true", "false")),
            Ask("gcode.start", "the g-code before every print", m.start?.replace("\n", "\\n") ?: start(m),
                if (m.start != null) "the model's own sequence (${m.gcodeWhy("gcode.start") ?: m.name})"
                else "plymeld's generic start, from the commands the model is known to accept: ${startSteps(m)}; your printer may have its own sequence", lines = true),
            Ask("gcode.end", "the g-code after every print", m.end?.replace("\n", "\\n") ?: end(m),
                if (m.end != null) "the model's own sequence (${m.gcodeWhy("gcode.end") ?: m.name})" else "plymeld's generic end: ${endSteps(m)}", lines = true),
            Ask("gcode.pause", "the g-code that pauses a print for you (a pause at a height, a planned insert)", m.pause?.replace("\n", "\\n"),
                if (m.pause != null) "the model's (${m.gcodeWhy("gcode.pause") ?: m.name})" else "the model names none; empty: plymeld cannot pause a print on it", optional = true, lines = true),
            Ask("gcode.pictures", "the preview pictures its screen shows, as WIDTHxHEIGHT sizes (commas between)", m.pictures,
                if (m.pictures != null) "the model's screen (${m.gcodeWhy("gcode.pictures") ?: m.name})" else "the model names none; empty: no picture", optional = true))
    }

    /** What to ask for one tool of model [m] (paths under hardware.tool.<key>). */
    fun toolAsks(m: Model): List<Ask> = listOf(
        // no model knows the nozzle fitted: asked first, its default only the most common one
        Ask("bore", "the nozzle's bore (its opening)", "0.4 mm", "the most common nozzle; check the one fitted", first = true),
        Ask("layer.height.min", "the thinnest layer it lays", "= tool.bore / 5", "a fifth of the bore: plymeld's stand-in"),
        Ask("layer.height.max", "the thickest layer it lays", "= tool.bore * 0.75", "three quarters of the bore: plymeld's stand-in"),
        Ask("temperature.max", "the hottest its nozzle may be set", m.nozzleMax,
            if (m.nozzleMax != null) "the maker's limit (${m.nozzleMaxWhy ?: m.name})" else "the model names none; empty: no limit, so no warning above one", optional = true))

    /** How `plymeld printer` reaches a printer of model [m] (paths under hardware.machine.<key>.connection; secrets by name). */
    fun connectionAsks(m: Model): List<Ask> = listOf(Ask("host", "its address on your network (a host name or an IP address)", null,
        "shown on the printer's screen or your router's list; empty: no connection, plymeld writes files you copy over", optional = true, first = true)) +
        when (api(m)) {
            "flashforge-http" -> listOf(
                // not a secret (it is on the printer's screen and its box): shown as typed; it is still kept in the secrets file
                Ask("serial_number", "its serial number", null, "on the printer's screen (About)"),
                Ask("check_code", "its check code", null, "on the printer's screen, with the serial number", secret = true))
            "moonraker" -> listOf(Ask("api_key", "Moonraker's API key", null, "only if you set one; empty: none", optional = true, secret = true, first = true))
            else -> emptyList()
        }

    /** The name the setup gives the group of every value that is not asked first ([Ask.first]), the window's and init's. */
    const val MODEL_VALUES = "The model's values"

    /**
     * [MODEL_VALUES] of a printer of [m] whose tools [ownTools] (by index from 0) have values of their own: the printer's
     * questions not asked first (tool null), then each such tool's. The one list the window's group and init's show.
     */
    fun modelValues(m: Model, ownTools: List<Int>): List<Pair<Int?, Ask>> =
        printerAsks(m).filterNot { it.first }.map { null to it } + ownTools.flatMap { t -> toolAsks(m).filterNot { it.first }.map { t to it } }

    /** What a formula answer works out to: [value] in the setting's unit, or the [problem] that stops it. */
    class Worked(val value: String?, val problem: String?)

    /**
     * What [text], the answer for [path] under [entry] (`machine` or `tool`), works out to with the answers so far, by the
     * config's own formula evaluator ([plymeld.config.Formula]): null when it is no formula. A reference to `machine.<path>`
     * reads [machine]'s answer, one to `tool.<path>` [tool]'s, each worked out in turn where it is a formula itself; one to
     * anything else names no answer of the setup's.
     */
    fun worked(entry: String, path: String, text: String, machine: Map<String, String>, tool: Map<String, String> = emptyMap()): Worked? {
        if (!plymeld.config.Formula.isFormula(text)) return null
        return try {
            Worked(when (val v = valueOf(entry, path, text, machine, tool, emptyList())) {
                is plymeld.config.Formula.Q -> plymeld.config.Units.show(v.value, (typeOf(entry, path) as plymeld.config.Schema.Type.Quantity).dim)
                is plymeld.config.Formula.B -> v.value.toString()
                is plymeld.config.Formula.T -> v.value
            }, null)
        } catch (e: IllegalArgumentException) { Worked(null, e.message) }
    }

    /** [text] with what it works out to beside it, where it is a formula that does: `= … (15000 mm/s2)`. */
    fun withWorked(entry: String, path: String, text: String, machine: Map<String, String>, tool: Map<String, String> = emptyMap()): String =
        worked(entry, path, text, machine, tool)?.value?.let { "$text ($it)" } ?: text

    private fun typeOf(entry: String, path: String) =
        plymeld.config.Schema.find(listOf("hardware", entry, "answer") + path.split('.'))?.type ?: throw IllegalArgumentException("'$entry.$path' is not a setting")

    private fun valueOf(entry: String, path: String, text: String, machine: Map<String, String>, tool: Map<String, String>, chain: List<String>): plymeld.config.Formula.V {
        val type = typeOf(entry, path)
        val what = "$entry.$path"
        if (plymeld.config.Formula.isFormula(text)) {
            if (what in chain) throw IllegalArgumentException("formulas form a loop: ${(chain.dropWhile { it != what } + what).joinToString(" -> ")}")
            val look: (List<String>) -> plymeld.config.Formula.V = { p ->
                val answers = when (p[0]) { "machine" -> machine; "tool" -> tool; else -> null }
                    ?: throw IllegalArgumentException("${p.joinToString(".")}: not one of the setup's answers (machine.… or tool.…)")
                val rest = p.drop(1).joinToString(".")
                val v = answers[rest]?.takeIf { it.isNotBlank() } ?: throw IllegalArgumentException("${p.joinToString(".")} has no value yet")
                valueOf(p[0], rest, v, machine, tool, chain + what)
            }
            return when (type) {
                is plymeld.config.Schema.Type.Quantity -> plymeld.config.Formula.Q(plymeld.config.Formula.evaluate(text, type.dim, what, look), plymeld.config.Formula.dimsOf(type.dim))
                is plymeld.config.Schema.Type.Bool -> plymeld.config.Formula.B(plymeld.config.Formula.evaluateSwitch(text, what, look))
                else -> plymeld.config.Formula.evaluate(text, what, look)
            }
        }
        return when (type) {
            is plymeld.config.Schema.Type.Quantity -> plymeld.config.Formula.Q(plymeld.config.Units.parse(text.trim(), type.dim, what).value, plymeld.config.Formula.dimsOf(type.dim))
            is plymeld.config.Schema.Type.Bool -> plymeld.config.Formula.B(when (text.trim()) { "true" -> true; "false" -> false; else -> throw IllegalArgumentException("$what: '$text' is not true or false") })
            else -> plymeld.config.Formula.T(text.trim())
        }
    }

    /** A key the user may give an entry: lower-case letters, digits, and '-', not one the bundled config or the answers use. */
    fun keyProblem(key: String, taken: Collection<String>): String? = when {
        !Regex("[a-z0-9][a-z0-9-]*").matches(key) -> "use lower-case letters, digits, and '-' (e.g. my-q2)"
        key in taken -> "'$key' is already a key (each key names one thing)"
        else -> null
    }

    /** The config folder's files for [a], by file name; secrets files under `secrets/` (never read as config). */
    fun files(a: Answers, dir: Path): Map<String, String> {
        val out = LinkedHashMap<String, String>()
        val printers = StringBuilder(HEADER + "# Your printers and their tools (written by plymeld init; edit freely).\n")
        for (p in a.printers) {
            // the firmware family: Klipper, the only one plymeld writes for
            printers.append("\n[hardware.machine.${p.key}]\nmodel = ${q(p.model)}\nfirmware.flavor = \"klipper\"\n")
            for ((k, v) in p.values) if (!k.startsWith("connection.")) printers.append("$k = ${q(v)}\n")
            for ((k, v) in p.values) if (k.startsWith("connection.")) printers.append("$k = ${q(v)}\n")
            if (p.secrets.isNotEmpty()) {
                val file = dir.resolve("secrets").resolve("${p.key}.toml")
                for (name in p.secrets.keys) printers.append("connection.credential.$name.file = ${q(file.toString())}\n")
                out["secrets/${p.key}.toml"] = "# ${p.key}'s credentials (written by plymeld init): keep this file to yourself, never commit it\n" +
                    p.secrets.entries.joinToString("") { (k, v) -> "$k = ${q(v)}\n" }
            }
            for (t in p.tools) {
                printers.append("\n[hardware.tool.${t.key}]\nmachine = ${q(p.key)}\nindex = ${q(t.index.toString())}\n")
                for ((k, v) in t.values) printers.append("$k = ${q(v)}\n")
            }
        }
        out["10_printers.toml"] = printers.toString()
        out["20_filaments.toml"] = HEADER + "# Your filaments (written by plymeld init): each starts from plymeld's values for its material (`like` names them) and may set its own.\n" +
            a.filaments.joinToString("") { f -> "\n[hardware.filament.${f.key}]\nlike = ${q(f.like)}\n" + (f.color?.let { "color = ${q(it)}\n" } ?: "") }
        out["30_loadout.toml"] = HEADER + "# What is on each printer now: its build plate and the filament in each tool. Changes with every spool swap.\n" +
            a.printers.joinToString("") { p ->
                "\n[hardware.machine.${p.key}.loadout]\nplate = ${q(p.plate)}\n" + p.tools.filter { it.filament != null }.joinToString("") { "tool.${it.key}.filament = ${q(it.filament!!)}\n" }
            }
        if (a.printers.size > 1)
            out["40_job.toml"] = HEADER + "# The printer a command uses unless --machine names another.\n\n[job]\nmachine = ${q(a.printers.first().key)}\n"
        return out
    }

    /** Writes [files] into [dir] (secrets files readable by their owner only, where the system allows); the paths written. */
    fun write(files: Map<String, String>, dir: Path): List<Path> = files.map { (name, text) ->
        val p = dir.resolve(name)
        Files.createDirectories(p.parent)
        Files.writeString(p, text)
        if (name.startsWith("secrets/")) runCatching {
            Files.setPosixFilePermissions(p, java.nio.file.attribute.PosixFilePermissions.fromString("rw-------"))
        }
        p
    }

    /**
     * Slices a 20 mm test cube with the config files in [dir] on each printer, as `plymeld slice` would: what each printed
     * line said, and whether it sliced. A setup that passes plans and slices; printing it is `plymeld printer send`.
     */
    fun check(dir: Path, printers: List<String>, say: (String) -> Unit): Boolean {
        // the files are checked in their folder as written; a credential's file is not read by a slice
        val work = Files.createTempDirectory("plymeld-init-")
        try {
            val cube = work.resolve("test-cube.stl")
            Files.writeString(cube, CUBE_STL)
            var ok = true
            val configs = Files.list(dir).use { s -> s.filter { it.toString().endsWith(".toml") }.map { it.toString() }.sorted().toList() }
            for (p in printers) {
                val args = configs.flatMap { listOf("-cf", it) } + listOf("--machine", p, "-m", cube.toString(), "-o", work.resolve("$p.gcode").toString())
                val status = Commands.invoke(listOf("slice") + args, { }, say)
                if (status == 0) say("$p: a 20 mm test cube sliced with this setup") else ok = false
            }
            return ok
        } finally {
            runCatching { Files.walk(work).sorted(Comparator.reverseOrder()).forEach(Files::delete) }
        }
    }

    /** The printers in [a] given a network address: the ones [reach] can ask. */
    fun connected(a: Answers): List<String> = a.printers.filter { it.values["connection.host"] != null }.map { it.key }

    /**
     * Asks [printer] for its state with the config files in [dir], as `plymeld printer status` would: whether its address and
     * credentials reach it. What it said goes to [say]; true when it answered.
     */
    fun reach(dir: Path, printer: String, say: (String) -> Unit): Boolean {
        val configs = Files.list(dir).use { s -> s.filter { it.toString().endsWith(".toml") }.map { it.toString() }.sorted().toList() }
        return Commands.invoke(listOf("printer", "status") + configs.flatMap { listOf("-cf", it) } + listOf("--machine", printer), say, say) == 0
    }

    /**
     * [files] checked before anything is written: written to a folder of their own (credentials left out: a slice does not
     * read them) and a test cube sliced on each of [printers] ([check]); the folder removed after. True when every one sliced.
     */
    fun trial(files: Map<String, String>, printers: List<String>, say: (String) -> Unit): Boolean {
        val dir = Files.createTempDirectory("plymeld-setup-check-")
        return try {
            write(files.filterKeys { !it.startsWith("secrets/") }, dir)
            check(dir, printers, say)
        } finally { runCatching { Files.walk(dir).sorted(Comparator.reverseOrder()).forEach(Files::delete) } }
    }

    /** Whether [dir] can take a first-use setup: null when it holds no .toml file, else why not. */
    fun folderProblem(dir: Path): String? {
        val existing = if (Files.isDirectory(dir)) Files.list(dir).use { s -> s.filter { it.toString().endsWith(".toml") }.toList() } else emptyList()
        return if (existing.isEmpty()) null else "$dir already holds config files (${existing.joinToString { it.fileName.toString() }}): the first-use " +
            "setup writes an empty folder only; change values with plymeld edit"
    }

    /** Whether [m] selects tools by T<n> (it accepts T0): the start then selects the print's first tool and heats that one. */
    private fun selectsTools(m: Model) = "T0" in m.accepts

    /**
     * plymeld's generic start for [m]: the bed heated, the head homed, the bed waited for, absolute positioning, the print's
     * first tool selected, and its nozzle waited for, each step only with a command the model is known to accept (a printer
     * that homes by itself lists no G28); template variables for the temperatures and the tool. Lines joined by a written
     * \\n, as the setup keeps a value of several lines ([Ask.lines]).
     */
    fun start(m: Model): String {
        val tool = if (selectsTools(m)) " T{initial_tool}" else ""
        return listOfNotNull(
            "M140 S{first_layer_bed_temperature}".takeIf { "M140" in m.accepts }, "G28".takeIf { "G28" in m.accepts },
            "M190 S{first_layer_bed_temperature}".takeIf { "M190" in m.accepts }, "G90".takeIf { "G90" in m.accepts },
            "T{initial_tool}".takeIf { selectsTools(m) },
            "M109 S{first_layer_nozzle_temperature}$tool".takeIf { "M109" in m.accepts }).joinToString("\\n")
    }

    /** What [start] does for [m], in words. */
    private fun startSteps(m: Model): String = listOfNotNull("heat the bed".takeIf { "M140" in m.accepts }, "home".takeIf { "G28" in m.accepts },
        "wait for the bed".takeIf { "M190" in m.accepts }, "absolute positioning".takeIf { "G90" in m.accepts },
        "select the print's first tool".takeIf { selectsTools(m) },
        "wait for the nozzle".takeIf { "M109" in m.accepts }).joinToString(", ").ifEmpty { "nothing it accepts" } +
        (if ("G28" !in m.accepts) " (the model lists no G28: it homes by itself, or the start needs its own homing)" else "")

    /**
     * The lift clear of the print at its end: 10 mm above its last layer (plymeld's choice), at most to the top of the build
     * area. In the end g-code the setup writes, where it can be changed like the rest.
     */
    const val END_LIFT = "{if max_layer_z < max_print_height - 10}G1 Z{max_layer_z + 10}{else}G1 Z{max_print_height}{endif}"

    /**
     * plymeld's generic end for [m]: the head lifted clear of the print ([END_LIFT]), the fans and the heaters off (every
     * tool's, by its T, on a machine that selects tools), with the commands the model accepts.
     */
    fun end(m: Model): String {
        val nozzles = if (selectsTools(m) && m.toolheads > 1) (0 until m.toolheads).map { "M104 S0 T$it" } else listOf("M104 S0")
        return (listOfNotNull(END_LIFT.takeIf { "G1" in m.accepts }, "M106 S0".takeIf { "M106" in m.accepts }) +
            nozzles.takeIf { "M104" in m.accepts }.orEmpty() + listOfNotNull("M140 S0".takeIf { "M140" in m.accepts })).joinToString("\\n")
    }

    /** What [end] does for [m], in words. */
    private fun endSteps(m: Model): String = listOfNotNull("lift 10 mm clear of the print (within the build height)".takeIf { "G1" in m.accepts },
        "fans off".takeIf { "M106" in m.accepts }, "heaters off".takeIf { "M104" in m.accepts || "M140" in m.accepts }).joinToString(", ").ifEmpty { "nothing it accepts" }

    private const val HEADER = ""

    /** [v] as a TOML string: a multi-line value (its \n written as lines) as a literal block, else a basic string. */
    private fun q(v: String): String {
        val text = v.replace("\\n", "\n")
        return if ('\n' in text) "\"\"\"\n" + text.replace("\\", "\\\\").replace("\"\"\"", "\\\"\\\"\\\"") + "\n\"\"\""
        else "\"" + text.replace("\\", "\\\\").replace("\"", "\\\"") + "\""
    }

    private fun num(v: Double) = if (v == Math.floor(v)) v.toLong().toString() else v.toString()

    /** A 20 mm cube, ASCII STL, its corner at the origin (the slice centers it on the plate). */
    private val CUBE_STL: String = run {
        val s = 20.0
        val v = listOf(doubleArrayOf(0.0, 0.0, 0.0), doubleArrayOf(s, 0.0, 0.0), doubleArrayOf(s, s, 0.0), doubleArrayOf(0.0, s, 0.0),
            doubleArrayOf(0.0, 0.0, s), doubleArrayOf(s, 0.0, s), doubleArrayOf(s, s, s), doubleArrayOf(0.0, s, s))
        val f = listOf(intArrayOf(0, 2, 1), intArrayOf(0, 3, 2), intArrayOf(4, 5, 6), intArrayOf(4, 6, 7), intArrayOf(0, 1, 5), intArrayOf(0, 5, 4),
            intArrayOf(1, 2, 6), intArrayOf(1, 6, 5), intArrayOf(2, 3, 7), intArrayOf(2, 7, 6), intArrayOf(3, 0, 4), intArrayOf(3, 4, 7))
        buildString {
            append("solid cube\n")
            for (t in f) {
                append(" facet normal 0 0 0\n  outer loop\n")
                for (i in t) append("   vertex ${v[i][0]} ${v[i][1]} ${v[i][2]}\n")
                append("  endloop\n endfacet\n")
            }
            append("endsolid cube\n")
        }
    }
}
