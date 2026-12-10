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
 * `plymeld printer heat`: each tool's heat-up and cool-down measured on the printer and written as the tool's
 * `hardware.tool.<key>.heat.rate`, `heat.lag` and `cool.rate` (HeatFit), the values the g-code writer plans a parked
 * tool's temperature and its reheat by. Three ways to a trace: driven (a printer plymeld can set a nozzle's temperature
 * on: Moonraker), read while the printer runs the heat program `--gcode` writes (`--watch`: a printer plymeld can read but
 * not set, such as the Creator 5's HTTP API), or a saved trace (`--from-trace`, nothing sent). [open], [now] and [sleep]
 * are the connection and the clock, given by a test.
 */
class PrinterHeatCommand(
    private val open: (Config, String) -> Printer = Printers::open,
    private val now: () -> Double = { System.nanoTime() / 1e9 },
    private val sleep: (Double) -> Unit = { Thread.sleep((it * 1000).toLong()) },
) : PrinterConfigCommand("heat") {
    private val toolOpt by option("--tool", metavar = "N", help = "a tool to measure, by its index from 1; repeatable; default: every tool of the machine").int().multiple()
    private val fromOpt by option("--from", metavar = "C", help = "the low temperature, where a parked tool may cool to; default: the filament on the first tool measured, its temperature.idle").int()
    private val toOpt by option("--to", metavar = "C", help = "the high temperature, where a tool prints; default: the filament on the first tool measured, its temperature.print").int()
    private val within by option("--within", metavar = "C", help = "how close to a target counts as there (default 1 C, plymeld's choice)").double().default(1.0)
    private val every by option("--every", metavar = "SECONDS", help = "how often the printer's state is read (default 1 s, plymeld's choice)").double().default(1.0)
    private val settle by option("--settle", metavar = "SECONDS", help = "how long a tool is held at a target once there, before the next (default 5 s, plymeld's choice)").double().default(5.0)
    private val coolTime by option("--cool-time", metavar = "SECONDS", help = "with --gcode: how long the heat program lets each tool cool (default 300 s, plymeld's choice: a dwell, as not every firmware's M109 waits for a fall)").double().default(300.0)
    private val timeoutS by option("--timeout", metavar = "SECONDS", help = "the most a step may take, or --watch may wait for the program to start (default 900 s, plymeld's choice)").double().default(900.0)
    private val trace by option("--trace", metavar = "FILE", help = "also write the readings to this CSV file (t_s,tool,actual_c,target_c)").path()
    private val fromTrace by option("--from-trace", metavar = "FILE", help = "fit a saved trace (CSV, as --trace writes) instead of reading the printer; nothing is sent").path(mustExist = true)
    private val watch by option("--watch", help = "read the printer while it runs the heat program --gcode wrote (sent and started by you), for a printer plymeld cannot set a temperature on; nothing is sent").flag()
    private val gcode by option("--gcode", metavar = "FILE", help = "write the heat program (heat, cool, heat each tool; no move, no extrusion) to this file and stop; nothing is sent").path()
    private val dryRun by option("--dry-run", help = "print the values and the change to the config; write nothing").flag()
    private val journalOpt by option("--journal", metavar = "JOURNAL", help = "record the change in this journal file; default: the config journal in plymeld's state folder (${FilamentValuesCommand.JOURNAL})").path(canBeDir = false)

    override fun help(context: com.github.ajalt.clikt.core.Context) =
        "Measure each tool's heat-up and cool-down and write them to the tool (hardware.tool.<key>.heat.rate, heat.lag and cool.rate, in the config file that defines it; recorded in the config journal): " +
            "the values a parked tool's temperature and its reheat before the next pickup are planned by. " +
            "On a printer plymeld can set a nozzle's temperature on (moonraker; its state reads the first extruder only), each tool is heated to --to, cooled to --from, and heated again, " +
            "reading the state every --every seconds; refused while it prints; each tool's target is set back at the end. " +
            "Otherwise (flashforge-http): --gcode FILE writes a heat program; send and start it on the printer, and read it with --watch. --from-trace fits a saved trace. " +
            "Sends M104 T<index> S<temperature> for each step when it drives the heaters (moonraker: POST /printer/gcode/script) and one state request a reading (GET /printer/objects/query); " +
            "with --watch, the state requests alone (flashforge-http: POST /detail); with --gcode or --from-trace, nothing. " +
            "A tool's rise is the straight run of its heat, its lag the most any heat ran behind that line (so the time to a target is never short), its cool the fall over its time."

    override fun run() {
        val c = config()
        val key = machine(c)
        val tools = c.keysOf("tool").filter { c.entry(listOf("hardware", "tool", it, "machine"))?.value == key }
            .groupBy { tk -> c.entry(listOf("hardware", "tool", tk, "index"))?.let { c.quantity(it, Dimension.COUNT, Site(tool = tk)).toInt() } ?: 1 }
            .mapValues { it.value.first() }.toSortedMap()   // two tools of one index (a nozzle and its alternative): the first, as the values commands take
        if (tools.isEmpty()) throw UsageError("machine '$key' has no tool in the config (hardware.tool.<key>.machine = \"$key\")")
        val measured = toolOpt.ifEmpty { tools.keys.toList() }
        measured.firstOrNull { it !in tools }?.let { throw UsageError("machine '$key' has no tool $it (its tools: ${tools.keys.joinToString()})") }
        val say: (String) -> Unit = { echo(it) }

        val samples = when {
            fromTrace != null -> HeatTrace.fromCsv(java.nio.file.Files.readString(fromTrace!!), fromTrace.toString()).filter { it.tool in measured }
            gcode != null -> {
                val (lo, hi) = range(c, key, tools.getValue(measured.first()))
                val out = gcode!!
                out.parent?.let { java.nio.file.Files.createDirectories(it) }
                java.nio.file.Files.writeString(out, HeatMeasure.program(measured, lo, hi, settle, coolTime))
                echo("heat program for tool(s) ${measured.joinToString()} ($lo C to $hi C) written to $out; send and start it on the printer, then run plymeld printer heat --watch")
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
        val fits = HeatFit.fit(samples, within)
        fits.forEach { echo(it.words()) }
        write(c, key, fits.associateWith { tools[it.tool] ?: throw UsageError("the trace's tool ${it.tool} is not a tool of machine '$key'") })
    }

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
        if (lo >= hi) throw UsageError("--from ($lo C) is below --to ($hi C): a heat is measured upward")
        return lo to hi
    }

    /** Each fit written to its tool, in the file that defines the tool: checked to read back, printed, and journaled. */
    private fun write(c: Config, machine: String, fits: Map<HeatFit.Fit, String>) {
        val fileArgs = files()
        val own = ConfigFiles.readFiles(fileArgs)
        val byFile = fits.entries.groupBy { (_, tool) ->
            own.firstOrNull { it.path.size > 2 && it.path[0] == "hardware" && it.path[1] == "tool" && it.path[2] == tool }
                ?.source?.substringBeforeLast(':')?.let { java.nio.file.Path.of(it) }
                ?.also { if (!it.fileName.toString().endsWith(".toml")) throw UsageError("$it defines tool '$tool' but is not TOML: plymeld writes TOML files only") }
                ?: throw UsageError("tool '$tool' is not defined in your config files: nothing to write its values into")
        }
        for ((file, entries) in byFile) {
            val before = java.nio.file.Files.readString(file)
            var after = before
            val shown = ArrayList<String>()
            for ((fit, tool) in entries) {
                val t = ConfigFiles.pathText(listOf(tool))
                val comment = listOf("measured by plymeld printer heat (${java.time.LocalDate.now()}): tool ${fit.tool} of machine '$machine', ${fit.heats} heat(s) and ${fit.cools} cool(s) read; " +
                    "the rise rounded down, the lag up")
                val values = listOf("heat.rate" to "${down(fit.riseCps)} C/s", "heat.lag" to "${up(fit.lagS)} s", "cool.rate" to "${down(fit.coolCps)} C/s")
                for ((i, v) in values.withIndex()) {
                    val path = "hardware.tool.$t.${v.first}"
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
            Journal.read(journal).append(Journal.Entry(Journal.now(), "plymeld printer heat: tool(s) ${entries.joinToString { it.key.tool.toString() }} of $machine", file.toAbsolutePath().toString(), before, after))
            echo("written; recorded in $journal (undo: plymeld journal '$journal' --undo)")
        }
    }

    private fun down(v: Double) = BigDecimal(v).setScale(2, RoundingMode.FLOOR).stripTrailingZeros().toPlainString()
    private fun up(v: Double) = BigDecimal(v).setScale(1, RoundingMode.CEILING).stripTrailingZeros().toPlainString()
}
