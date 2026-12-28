package plymeld.commands

import com.github.ajalt.clikt.core.UsageError
import com.github.ajalt.clikt.parameters.options.default
import com.github.ajalt.clikt.parameters.options.flag
import com.github.ajalt.clikt.parameters.options.multiple
import com.github.ajalt.clikt.parameters.options.option
import com.github.ajalt.clikt.parameters.types.double
import com.github.ajalt.clikt.parameters.types.int
import com.github.ajalt.clikt.parameters.types.path
import plymeld.config.Config
import plymeld.config.ConfigFiles
import plymeld.config.Dimension
import plymeld.config.Site
import plymeld.printer.Capability
import plymeld.printer.HeatFit
import plymeld.printer.HeatMeasure
import plymeld.printer.HeatTrace
import plymeld.printer.Printer
import plymeld.printer.Printers
import java.math.BigDecimal
import java.math.RoundingMode

/**
 * `plymeld printer heat`: a toolhead's heat-up and cooling measured on the printer and written as `heat.rate`,
 * `heat.lag`, and `heat.loss` (HeatFit; the cooling read against the machine's room, hardware.machine.<key>.room.temperature,
 * or `--ambient`), the values the g-code writer plans a parked tool's temperature and its reheat by. By default one tool is
 * measured and its values written to every toolhead of the machine's model, in the user's config (the values a tool takes where it sets
 * none: the toolheads of one model are alike); `--per-tool` writes each measured tool's own instead, for heads that differ.
 * Three ways to a trace: driven (a printer plymeld can set a nozzle's temperature on: Moonraker), read while the printer runs
 * the heat program `--gcode` writes (`--watch`: a printer plymeld can read but not set, such as the Creator 5's HTTP API),
 * or a saved trace (`--from-trace`, nothing sent). [open], [now] and [sleep] are the connection and the clock, given by a
 * test.
 */
class PrinterHeatCommand(
    private val open: (Config, String) -> Printer = Printers::open,
    private val now: () -> Double = { System.nanoTime() / 1e9 },
    private val sleep: (Double) -> Unit = { Thread.sleep((it * 1000).toLong()) },
) : PrinterConfigCommand("heat") {
    private val toolOpt by option("--tool", metavar = "N", help = "the tool to measure, by its index from 1 (default 1); with --per-tool repeatable, and every tool of the machine by default").int().multiple()
    private val perTool by option("--per-tool", help = "write each measured tool's own heat.rate, heat.lag, and heat.loss (hardware.tool.<key>.*) instead of its machine model's toolheads': for heads that heat or cool differently").flag()
    private val ambientOpt by option("--ambient", metavar = "C", help = "the temperature of the air around the printer while it is measured, which a nozzle cools toward; default: the machine's room (hardware.machine.<key>.room.temperature), else plymeld's default for a room").double()
    private val fromOpt by option("--from", metavar = "C", help = "the floor, the low temperature a parked tool may be set to; default: the filament on the first tool measured, its temperature.idle").int()
    private val toOpt by option("--to", metavar = "C", help = "the printing temperature, where each heat ends; default: the filament on the first tool measured, its temperature.print").int()
    private val within by option("--within", metavar = "C", help = "how close to a target counts as there (default 1 C, plymeld's choice)").double().default(1.0)
    private val every by option("--every", metavar = "SECONDS", help = "how often the printer's state is read (default 1 s, plymeld's choice)").double().default(1.0)
    private val settle by option("--settle", metavar = "SECONDS", help = "how long a tool is held at a target once there, before the next (default 5 s, plymeld's choice)").double().default(5.0)
    private val coolTime by option("--cool-time", metavar = "SECONDS", help = "with --gcode: how long the heat program lets each tool cool toward halfway before its second heat (default 300 s, plymeld's choice: a dwell, as not every firmware's M109 waits for a fall)").double().default(300.0)
    private val timeoutS by option("--timeout", metavar = "SECONDS", help = "the most a step may take, or --watch may wait for the program to start (default 900 s, plymeld's choice)").double().default(900.0)
    private val trace by option("--trace", metavar = "FILE", help = "also write the readings to this CSV file (t_s,tool,actual_c,target_c)").path()
    private val fromTrace by option("--from-trace", metavar = "FILE", help = "fit a saved trace (CSV, as --trace writes) instead of reading the printer; nothing is sent").path(mustExist = true)
    private val watch by option("--watch", help = "read the printer while it runs the heat program --gcode wrote (sent and started by you), for a printer plymeld cannot set a temperature on; nothing is sent").flag()
    private val gcode by option("--gcode", metavar = "FILE", help = "write the heat program (each measured tool to the floor, heated, let cool toward halfway, heated again; no move, no extrusion) to this file and stop; nothing is sent").path()
    private val dryRun by option("--dry-run", help = "print the values and the change to the config; write nothing").flag()
    private val journalOpt by option("--journal", metavar = "JOURNAL", help = "record the change in this journal file; default: the config journal in plymeld's state folder (${FilamentValuesCommand.JOURNAL})").path(canBeDir = false)

    override fun help(context: com.github.ajalt.clikt.core.Context) =
        "Measure how a toolhead heats and cools and write it to the config (heat.rate, heat.lag, and heat.loss; recorded in the config journal): the values a parked tool's temperature and its reheat before the next pickup are planned by. " +
            "One tool is measured (--tool, default 1) and its values written to every toolhead of the machine's model, in the config file that defines the model or else the machine, " +
            "so every tool that sets none of its own takes them; --per-tool writes each measured tool's own instead, for heads that heat or cool differently. " +
            "Each tool is brought to the floor (--from), heated to the printing temperature (--to), let cool toward halfway, and heated again: the second heat checks that one line fits, and each heat is shown beside the model's time for it. " +
            "On a printer plymeld can set a nozzle's temperature on (moonraker; its state reads the first extruder only), it drives these steps, reading the state every --every seconds; refused while it prints; each tool's target is set back at the end. " +
            "Otherwise (flashforge-http): --gcode FILE writes a heat program; send and start it on the printer, and read it with --watch. --from-trace fits a saved trace. " +
            "Sends M104 T<index> S<temperature> for each step when it drives the heaters (moonraker: POST /printer/gcode/script) and one state request a reading (GET /printer/objects/query); " +
            "with --watch, the state requests alone (flashforge-http: POST /detail); with --gcode or --from-trace, nothing. " +
            "A tool's rise is the slowest straight run of its heats to the printing temperature, its lag the most any heat ran behind that line (so the time to a target is never short). " +
            "Its loss is read from its cool toward halfway, by Newton's law against the air around the printer (--ambient, else the machine's room.temperature): the share of its temperature above the room it loses each second. " +
            "The loss only picks how low a parked tool is set; its reheat is planned from the temperature set, which the heater holds the nozzle at or above, so a wrong loss is never a late pickup."

    override fun run() {
        val c = config()
        val key = machine(c)
        val tools = c.keysOf("tool").filter { c.entry(listOf("hardware", "tool", it, "machine"))?.value == key }
            .groupBy { tk -> c.entry(listOf("hardware", "tool", tk, "index"))?.let { c.quantity(it, Dimension.COUNT, Site(tool = tk)).toInt() } ?: 1 }
            .mapValues { it.value.first() }.toSortedMap()   // two tools of one index (a nozzle and its alternative): the first, as the values commands take
        if (tools.isEmpty()) throw UsageError("machine '$key' has no tool in the config (hardware.tool.<key>.machine = \"$key\")")
        if (!perTool && toolOpt.size > 1) throw UsageError("one tool is measured for its machine model's toolheads: give one --tool, or --per-tool to measure several and write each its own")
        val measured = toolOpt.ifEmpty { if (perTool) tools.keys.toList() else listOf(1) }
        measured.firstOrNull { it !in tools }?.let { throw UsageError("machine '$key' has no tool $it (its tools: ${tools.keys.joinToString()})") }
        val model = if (perTool) null else (c.entry(listOf("hardware", "machine", key, "model"))?.value as String?)?.takeIf { it.isNotEmpty() }
            ?: throw UsageError("machine '$key' names no model (hardware.machine.$key.model) whose toolheads could take the values: give --per-tool to write them to the tool")
        val say: (String) -> Unit = { echo(it) }

        val samples = when {
            fromTrace != null -> HeatTrace.fromCsv(java.nio.file.Files.readString(fromTrace!!), fromTrace.toString()).filter { it.tool in measured }
            gcode != null -> {
                val (lo, hi) = range(c, key, tools.getValue(measured.first()))
                val out = gcode!!
                out.parent?.let { java.nio.file.Files.createDirectories(it) }
                // written as every g-code file plymeld writes: each comment line within the machine's cap (CommentLines)
                java.nio.file.Files.writeString(out, plymeld.gcode.CommentLines.wrap(HeatMeasure.program(measured, lo, hi, settle, coolTime), commentMax(c, key)))
                echo("heat program for tool(s) ${measured.joinToString()} ($lo C to $hi C, then from ${HeatMeasure.halfway(lo, hi)} C) written to $out; send and start it on the printer, then run plymeld printer heat --watch")
                return
            }
            watch -> HeatMeasure.watch(open(c, key), every, timeoutS, now, sleep, say).filter { it.tool in measured }
            else -> {
                val (lo, hi) = range(c, key, tools.getValue(measured.first()))
                val p = open(c, key)
                if (!p.can(Capability.SET_NOZZLE_TEMPERATURE))
                    throw UsageError("printer '$key' (${p.protocol.id}) cannot have a nozzle's temperature set by plymeld: write a heat program with --gcode FILE, send and start it, and read it with --watch")
                HeatMeasure(p, lo, hi, within, every, settle, timeoutS, now, sleep, say).run(measured)
            }
        }
        trace?.let { out -> out.parent?.let { java.nio.file.Files.createDirectories(it) }; java.nio.file.Files.writeString(out, HeatTrace.toCsv(samples)); echo("trace (${samples.size} readings) written to $out") }
        val (ambient, ambientFrom) = ambient(c, key)
        echo("the cooling is read against a ${"%.1f".format(java.util.Locale.ROOT, ambient)} C room ($ambientFrom)")
        val fits = HeatFit.fit(samples, within, ambient)
        fits.forEach { echo(it.words()) }
        fits.filter { it.cooling == null }.forEach { echo("note: tool ${it.tool}'s trace has no cool to read (its target lowered, the nozzle falling): its heat.loss is not written") }
        fits.firstOrNull { it.tool !in tools }?.let { throw UsageError("the trace's tool ${it.tool} is not a tool of machine '$key'") }
        if (model == null) write(key, fits.map { fit -> Target(fit, "hardware.tool.${ConfigFiles.pathText(listOf(tools.getValue(fit.tool)))}", fileOfTool(tools.getValue(fit.tool)), "tool ${fit.tool}") })
        else writeToolheads(c, key, model, fits.single(), tools)
    }

    /** One fit and where it goes: the table path its heat values are written under, the file, and what it is for messages. */
    private class Target(val fit: HeatFit.Fit, val table: String, val file: java.nio.file.Path, val what: String)

    /** The air the nozzles cooled in, and where it comes from: --ambient, else the machine's room.temperature, else the setting's default. */
    private fun ambient(c: Config, machine: String): Pair<Double, String> {
        ambientOpt?.let { return it to "--ambient" }
        c.entry(listOf("hardware", "machine", machine, "room", "temperature"))?.let { e ->
            return c.quantity(e, Dimension.TEMPERATURE, Site(machine = machine)) to "hardware.machine.$machine.room.temperature: ${e.source}"
        }
        val s = plymeld.model.Catalog["hardware.machine.room.temperature"]
        return (s.default as Number).toDouble() to "hardware.machine.$machine.room.temperature unset: plymeld's default for a room; --ambient gives the printer's own"
    }

    /** The machine's longest comment line (hardware.machine.<key>.gcode.comment.max), else the setting's default. */
    private fun commentMax(c: Config, machine: String): Int =
        c.entry(listOf("hardware", "machine", machine, "gcode", "comment", "max"))?.let { c.quantity(it, Dimension.COUNT, Site(machine = machine)).toInt() }
            ?: (plymeld.model.Catalog["hardware.machine.gcode.comment.max"].default as Number).toInt()

    /** The temperatures to measure between: --from and --to, else the filament on [tool] (its temperature.idle and .print). */
    private fun range(c: Config, machine: String, tool: String): Pair<Int, Int> {
        fun filamentC(what: String): Int {
            val f = (c.loadout("tool", tool, "filament")?.value as String?)?.takeIf { it.isNotEmpty() }
                ?: throw UsageError("no filament is loaded on tool '$tool' in the config: give --from and --to")
            val e = c.filamentEntry(f, listOf("temperature", what), machine, tool)
                ?: throw UsageError("filament '$f' has no temperature.$what: give --${if (what == "print") "to" else "from"}")
            return Math.round(c.quantity(e, Dimension.TEMPERATURE, Site(machine = machine, tool = tool, filament = f))).toInt()
        }
        val hi = toOpt ?: filamentC("print"); val lo = fromOpt ?: filamentC("idle")
        if (lo >= hi) throw UsageError("--from ($lo C) is not below --to ($hi C): a heat is measured upward")
        return lo to hi
    }

    private fun ownEntries() = ConfigFiles.readFiles(files())

    /** The TOML file of the user's config whose entries start with [prefix], or null. */
    private fun fileDefining(prefix: List<String>): java.nio.file.Path? =
        ownEntries().firstOrNull { it.path.size > prefix.size && it.path.subList(0, prefix.size) == prefix }
            ?.source?.substringBeforeLast(':')?.let { java.nio.file.Path.of(it) }
            ?.also { if (!it.fileName.toString().endsWith(".toml")) throw UsageError("$it defines ${prefix.joinToString(".")} but is not TOML: plymeld writes TOML files only") }

    private fun fileOfTool(tool: String) = fileDefining(listOf("hardware", "tool", tool))
        ?: throw UsageError("tool '$tool' is not defined in your config files: nothing to write its values into")

    /**
     * [fit] written to every toolhead of [model] (those the model describes and those the machine's tools sit on), in the file
     * of the user's config that defines the model, else the machine; each tool of the machine that sets its own heat value
     * named, as its own wins over the toolhead's.
     */
    private fun writeToolheads(c: Config, machine: String, model: String, fit: HeatFit.Fit, tools: Map<Int, String>) {
        val head = listOf("hardware", "model", model, "toolhead")
        val described = c.values.values.filter { it.path.size > head.size + 1 && it.path.subList(0, head.size) == head }.mapNotNull { it.path[head.size].toIntOrNull() }
        val indices = (described + tools.keys.map { it - 1 }).toSortedSet()
        val file = fileDefining(listOf("hardware", "model", model)) ?: fileDefining(listOf("hardware", "machine", machine))
            ?: throw UsageError("machine '$machine' is not defined in your config files: nothing to write its model's toolheads into")
        val m = ConfigFiles.pathText(listOf(model))
        write(machine, indices.map { i -> Target(fit, "hardware.model.$m.toolhead.$i", file, "toolhead $i of model '$model'") })
        val own = ownEntries()
        for (tk in tools.values.distinct()) {
            val set = listOf("heat.rate", "heat.lag", "heat.loss").filter { k -> own.any { it.path == listOf("hardware", "tool", tk) + k.split('.') } }
            if (set.isNotEmpty()) echo("note: tool '$tk' sets its own ${set.joinToString(", ")}, which wins over its toolhead's: remove it to take the measured values, or measure it with --per-tool")
        }
    }

    /** Each target's values written in its file: checked to read back, printed, and journaled. */
    private fun write(machine: String, targets: List<Target>) {
        for ((file, entries) in targets.groupBy { it.file }) {
            val before = java.nio.file.Files.readString(file)
            var after = before
            val shown = ArrayList<String>()
            for (t in entries) {
                val fit = t.fit
                val comment = listOf("measured by plymeld printer heat (${java.time.LocalDate.now()}) on tool ${fit.tool} of machine '$machine', for ${t.what}: " +
                    "${fit.heats.size} heat(s) read, the model at most ${"%.1f".format(java.util.Locale.ROOT, fit.overS)} s over one; the rise rounded down, the lag up" +
                    (fit.cooling?.let { k -> "; the loss read over ${k.readings} readings toward a ${"%.1f".format(java.util.Locale.ROOT, k.ambientC)} C room, the model at most ${"%.1f".format(java.util.Locale.ROOT, k.offC)} C off one" } ?: ""))
                val values = listOf("heat.rate" to "${down(fit.riseCps)} C/s", "heat.lag" to "${up(fit.lagS)} s") +
                    listOfNotNull(fit.cooling?.let { "heat.loss" to "${share(it.lossPerS)} %/s" })
                for ((i, v) in values.withIndex()) {
                    val path = "${t.table}.${v.first}"
                    after = TomlEdit.setWithComment(after, path, v.second, if (i == 0) comment else emptyList())
                    if (i == 0) shown += TomlEdit.commentLines(comment)
                    shown += "$path = \"${v.second}\"" + (TomlEdit.get(before, path)?.let { " (was \"$it\")" } ?: "")
                }
            }
            try { ConfigFiles.readToml(after, file.toString()) } catch (e: IllegalArgumentException) { error("the change would leave $file unreadable (${e.message}); nothing written") }
            echo("$file:")
            shown.forEach { echo("  $it") }
            if (dryRun) { echo("--dry-run: nothing written"); continue }
            java.nio.file.Files.writeString(file, after)
            val journal = journalOpt ?: plymeld.config.UserDirs.current().state.resolve(FilamentValuesCommand.JOURNAL)
            journal.parent?.let { java.nio.file.Files.createDirectories(it) }
            Journal.read(journal).append(Journal.Entry(Journal.now(), "plymeld printer heat: ${entries.joinToString { it.what }} of $machine", file.toAbsolutePath().toString(), before, after))
            echo("written; recorded in $journal (undo: plymeld journal '$journal' --undo)")
        }
    }

    private fun down(v: Double) = BigDecimal(v).setScale(2, RoundingMode.FLOOR).stripTrailingZeros().toPlainString()
    private fun up(v: Double) = BigDecimal(v).setScale(1, RoundingMode.CEILING).stripTrailingZeros().toPlainString()
    /** A share a second as %/s, three decimals (the loss only picks a parked tool's temperature: rounded either way). */
    private fun share(v: Double) = BigDecimal(v * 100).setScale(3, RoundingMode.HALF_UP).stripTrailingZeros().toPlainString()
}
