package plymeld.commands

import com.github.ajalt.clikt.core.UsageError
import com.github.ajalt.clikt.core.parse
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.string.shouldNotContain
import plymeld.config.Config
import plymeld.config.ConfigStack
import plymeld.config.Dimension
import plymeld.config.Site
import plymeld.printer.Capability
import plymeld.printer.Heater
import plymeld.printer.HeatSample
import plymeld.printer.HeatTrace
import plymeld.printer.Printer
import plymeld.printer.PrinterState
import plymeld.printer.Protocol
import plymeld.printer.Reported
import plymeld.printer.Status
import java.nio.file.Files
import java.nio.file.Path

/**
 * `plymeld printer heat` on a copy of the repo's sample config (its machine of the bundled generic-klipper model):
 *  - by default a saved trace of tool 1 fitted and written to the machine model's toolheads, in the file that defines the
 *    machine, so a tool that sets no heat values of its own reads them through the config; a tool that sets its own keeps
 *    them; --dry-run writes nothing; undo restores the file; the loss read against the room's default (23 C);
 *  - control: --per-tool writes the tool's own heat.rate, heat.lag, and heat.loss, and no toolhead's; --ambient another
 *    room, another loss;
 *  - a simulated printer driven through the command (floor, up, halfway, up); one that cannot set a temperature pointed to
 *    --gcode. No printer is contacted.
 */
class PrinterHeatCommandTest : StringSpec({
    val samples = Path.of("..", "test-models", "config").toAbsolutePath().normalize()
    /** A copy of the sample config; [ownHeat] false: its tools' own heat values taken out, so they read their toolhead's. */
    fun copy(ownHeat: Boolean = true): Path {
        val d = Files.createTempDirectory("plymeld-printer-heat")
        Files.list(samples).use { s -> s.forEach { Files.copy(it, d.resolve(it.fileName)) } }
        if (!ownHeat) d.resolve("01_TOOLS.toml").let { f -> Files.writeString(f, Files.readString(f).lines().filterNot { it.startsWith("heat.") }.joinToString("\n")) }
        return d
    }
    /**
     * The test's own trace of tool 1: 3 C/s after 4 s up from 120 to 220, down toward 170 losing 0.6 % of its temperature
     * above a 23 C room a second, up again; read every second.
     */
    fun trace(): List<HeatSample> {
        val out = ArrayList<HeatSample>(); var c = 120.0; var target = 120.0; var setAt = 0.0
        for (t in 0..400) {
            val want = when { t < 1 -> 120.0; t < 150 -> 220.0; t < 300 -> 170.0; else -> 220.0 }
            if (want != target) { target = want; setAt = t.toDouble() - 1 }
            out += HeatSample(t.toDouble(), 1, c, target)
            if (target > c && t - setAt >= 4) c = minOf(target, c + 3.0) else if (target < c) c = maxOf(target, 23.0 + (c - 23.0) * Math.exp(-0.006))
        }
        return out
    }
    fun config(dir: Path) = Config(ConfigStack.load(listOf(dir.resolve("0*.toml").toString(), dir.resolve("1*.toml").toString()), emptyList()), emptyList())
    fun value(dir: Path, path: List<String>, dim: Dimension) = config(dir).let { c -> c.entry(path)?.let { c.quantity(it, dim, Site(tool = "t1")) } }
    fun dim(rest: String) = when (rest) { "heat.rate" -> Dimension.TEMPERATURE_RATE; "heat.loss" -> Dimension.SHARE_RATE; else -> Dimension.TIME }
    fun tool(dir: Path, rest: String) = value(dir, listOf("hardware", "tool", "t1") + rest.split('.'), dim(rest))
    fun head(dir: Path, rest: String) = value(dir, listOf("hardware", "model", "generic-klipper", "toolhead", "0") + rest.split('.'), dim(rest))
    fun args(dir: Path, vararg more: String) = listOf("-cf", dir.resolve("0*.toml").toString(), "-cf", dir.resolve("1*.toml").toString(), "--journal", dir.resolve("journal.json").toString()) + more

    "a saved trace fitted and written to the machine model's toolheads, which a tool setting none reads; --dry-run writes nothing; undo restores" {
        val dir = copy(ownHeat = false); val f = dir.resolve("01_MACHINE.toml"); val original = Files.readString(f)
        Files.writeString(dir.resolve("trace.csv"), HeatTrace.toCsv(trace()))
        tool(dir, "heat.rate") shouldBe null                                     // control: nothing to read before
        PrinterHeatCommand().parse(args(dir, "--from-trace", dir.resolve("trace.csv").toString(), "--dry-run"))
        Files.readString(f) shouldBe original
        PrinterHeatCommand().parse(args(dir, "--from-trace", dir.resolve("trace.csv").toString()))
        val written = Files.readString(f)
        written shouldContain "measured by plymeld printer heat"
        written shouldContain "toolhead.0"
        println("  the tool reads: rise ${tool(dir, "heat.rate")} C/s, lag ${tool(dir, "heat.lag")} s (the trace's heater: 3 C/s after 4 s)")
        (Math.abs(tool(dir, "heat.rate")!! - 3.0) <= 0.05) shouldBe true
        (tool(dir, "heat.lag")!! >= 4.0 && tool(dir, "heat.lag")!! <= 6.0) shouldBe true
        // the loss, read against the room's default (the sample machine sets none): the trace's 0.6 %/s
        println("  the tool reads: loss ${tool(dir, "heat.loss")} /s (the trace's: 0.006 /s toward 23 C)")
        (Math.abs(tool(dir, "heat.loss")!! - 0.006) <= 0.0001) shouldBe true
        config(dir).entry(listOf("hardware", "tool", "t1", "heat", "rate"))!!.source shouldContain "via the machine's model generic-klipper, toolhead 0"
        Files.readString(dir.resolve("01_TOOLS.toml")) shouldNotContain "heat.rate"
        JournalCommand().parse(listOf(dir.resolve("journal.json").toString(), "--undo"))
        Files.readString(f) shouldBe original
    }

    "a tool that sets its own heat values keeps them over the toolhead's; control: --per-tool writes the tool's own, and no toolhead's" {
        val dir = copy(); val machine = dir.resolve("01_MACHINE.toml"); val machineText = Files.readString(machine)
        Files.writeString(dir.resolve("trace.csv"), HeatTrace.toCsv(trace()))
        PrinterHeatCommand().parse(args(dir, "--from-trace", dir.resolve("trace.csv").toString(), "--tool", "1"))
        (Math.abs(head(dir, "heat.rate")!! - 3.0) <= 0.05) shouldBe true
        tool(dir, "heat.rate") shouldBe 2.0                                      // the sample tool's own
        val other = copy()
        PrinterHeatCommand().parse(args(other, "--from-trace", dir.resolve("trace.csv").toString(), "--per-tool", "--tool", "1"))
        (Math.abs(tool(other, "heat.rate")!! - 3.0) <= 0.05) shouldBe true
        (Math.abs(tool(other, "heat.loss")!! - 0.006) <= 0.0001) shouldBe true
        // control: the same trace read against a warmer room (--ambient) gives another loss
        val warm = copy()
        PrinterHeatCommand().parse(args(warm, "--from-trace", dir.resolve("trace.csv").toString(), "--per-tool", "--tool", "1", "--ambient", "60"))
        (Math.abs(tool(warm, "heat.loss")!! - 0.006) > 0.0005) shouldBe true
        Files.readString(other.resolve("01_TOOLS.toml")) shouldContain "measured by plymeld printer heat"
        Files.readString(other.resolve("01_MACHINE.toml")) shouldBe machineText
        head(other, "heat.rate") shouldBe null
        // one toolhead is measured at a time
        shouldThrow<UsageError> { PrinterHeatCommand().parse(args(other, "--from-trace", dir.resolve("trace.csv").toString(), "--tool", "1", "--tool", "2")) }.message!! shouldContain "--per-tool"
    }

    "a simulated printer driven to the floor, up, halfway and up through the command, written; one that cannot set a temperature is pointed to --gcode" {
        val dir = copy(ownHeat = false)
        var now = 0.0; var c = 30.0; var target = 0.0; var setAt = 0.0; var simAt = 0.0
        val sent = ArrayList<String>()
        fun advance() { while (simAt + 0.05 <= now) { simAt += 0.05; if (target > c) { if (simAt - setAt >= 6) c = minOf(target, c + 2.5 * 0.05) } else if (target < c) c = maxOf(target, c - 0.005 * (c - 23.0) * 0.05) } }
        val sim = object : Printer {
            override val key = "example-corexy"; override val protocol = Protocol.MOONRAKER
            override val capabilities = setOf(Capability.STATE, Capability.SET_NOZZLE_TEMPERATURE)
            override fun state(): PrinterState { advance(); val n = Reported.NotReported("x")
                return PrinterState(key, "sim", Status.IDLE, "standby", n, n, n, n, n, n, n, listOf(Heater("T1", Reported.Value(c), Reported.Value(target))), n, n, n, null, emptyList()) }
            override fun setNozzleTemperature(tool: Int, celsius: Int): String { advance(); target = celsius.toDouble(); setAt = now; sent += "T$tool $celsius"; return "M104 T${tool - 1} S$celsius" }
        }
        PrinterHeatCommand({ _, _ -> sim }, { now }, { now += it }).parse(args(dir, "--from", "120", "--to", "220", "--trace", dir.resolve("t.csv").toString()))
        sent shouldContainExactly listOf("T1 120", "T1 220", "T1 170", "T1 220", "T1 0")
        println("  the tool reads: rise ${tool(dir, "heat.rate")} C/s, lag ${tool(dir, "heat.lag")} s (the simulated heater: 2.5 C/s after 6 s)")
        (Math.abs(tool(dir, "heat.rate")!! - 2.5) <= 0.05) shouldBe true
        (tool(dir, "heat.lag")!! >= 6.0) shouldBe true
        println("  the tool reads: loss ${tool(dir, "heat.loss")} /s (the simulated heater: 0.005 /s toward 23 C)")
        (Math.abs(tool(dir, "heat.loss")!! - 0.005) <= 0.0003) shouldBe true
        target shouldBe 0.0                                                     // set back as found
        Files.readString(dir.resolve("t.csv")) shouldContain HeatTrace.HEADER
        // control: a printer that can read but not set
        val reader = object : Printer {
            override val key = "example-corexy"; override val protocol = Protocol.FLASHFORGE_HTTP
            override val capabilities = setOf(Capability.STATE)
        }
        shouldThrow<UsageError> { PrinterHeatCommand({ _, _ -> reader }, { now }, { now += it }).parse(args(dir, "--from", "120", "--to", "220")) }.message!! shouldContain "--gcode"
    }
})
