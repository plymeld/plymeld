package plymeld.commands

import com.github.ajalt.clikt.core.UsageError
import com.github.ajalt.clikt.core.parse
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.StringSpec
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
 * `plymeld printer heat` on a copy of the repo's sample config: a saved trace fitted and written as the tool's heat.rate,
 * heat.lag and cool.rate in the file that defines it, reading back through the config; --dry-run writing nothing; undo; a
 * simulated printer driven through the command; one that cannot set a temperature pointed to --gcode. No printer is
 * contacted.
 */
class PrinterHeatCommandTest : StringSpec({
    val samples = Path.of("..", "test-models", "config").toAbsolutePath().normalize()
    fun copy(): Path {
        val d = Files.createTempDirectory("plymeld-printer-heat")
        Files.list(samples).use { s -> s.forEach { Files.copy(it, d.resolve(it.fileName)) } }
        return d
    }
    /** The test's own trace of tool 1: 3 C/s after 4 s up from 120 to 220, 1.25 C/s down, up again; read every second. */
    fun trace(): List<HeatSample> {
        val out = ArrayList<HeatSample>(); var c = 120.0; var target = 120.0; var setAt = 0.0
        for (t in 0..400) {
            val want = when { t < 1 -> 120.0; t < 150 -> 220.0; t < 300 -> 120.0; else -> 220.0 }
            if (want != target) { target = want; setAt = t.toDouble() - 1 }
            out += HeatSample(t.toDouble(), 1, c, target)
            if (target > c && t - setAt >= 4) c = minOf(target, c + 3.0) else if (target < c) c = maxOf(target, c - 1.25)
        }
        return out
    }
    fun config(dir: Path) = Config(ConfigStack.load(listOf(dir.resolve("0*.toml").toString(), dir.resolve("1*.toml").toString()), emptyList()), emptyList())
    fun tool(dir: Path, rest: String) = config(dir).let { c -> c.quantity(c.entry(listOf("hardware", "tool", "t1") + rest.split('.'))!!, Dimension.TEMPERATURE_RATE.takeIf { "rate" in rest } ?: Dimension.TIME, Site(tool = "t1")) }
    fun args(dir: Path, vararg more: String) = listOf("-cf", dir.resolve("0*.toml").toString(), "-cf", dir.resolve("1*.toml").toString(), "--journal", dir.resolve("journal.json").toString()) + more

    "a saved trace fitted and written to the tool, reading back through the config; --dry-run writes nothing; undo restores the file" {
        val dir = copy(); val f = dir.resolve("01_TOOLS.toml"); val original = Files.readString(f)
        Files.writeString(dir.resolve("trace.csv"), HeatTrace.toCsv(trace()))
        // control: the sample's own values
        tool(dir, "heat.rate") shouldBe 2.0
        PrinterHeatCommand().parse(args(dir, "--from-trace", dir.resolve("trace.csv").toString(), "--tool", "1", "--dry-run"))
        Files.readString(f) shouldBe original
        PrinterHeatCommand().parse(args(dir, "--from-trace", dir.resolve("trace.csv").toString(), "--tool", "1"))
        val written = Files.readString(f)
        written shouldContain "measured by plymeld printer heat"
        println("  written: rise ${tool(dir, "heat.rate")} C/s, lag ${tool(dir, "heat.lag")} s, cool ${tool(dir, "cool.rate")} C/s (the trace's heater: 3 C/s after 4 s, 1.25 C/s down)")
        (Math.abs(tool(dir, "heat.rate") - 3.0) <= 0.05) shouldBe true
        (tool(dir, "heat.lag") >= 4.0 && tool(dir, "heat.lag") <= 6.0) shouldBe true
        (Math.abs(tool(dir, "cool.rate") - 1.25) <= 0.05) shouldBe true
        written shouldNotContain "heat.rate = \"2 C/s\""
        JournalCommand().parse(listOf(dir.resolve("journal.json").toString(), "--undo"))
        Files.readString(f) shouldBe original
    }

    "a simulated printer driven up, down and up through the command, written; one that cannot set a temperature is pointed to --gcode" {
        val dir = copy()
        var now = 0.0; var c = 30.0; var target = 0.0; var setAt = 0.0; var simAt = 0.0
        fun advance() { while (simAt + 0.05 <= now) { simAt += 0.05; if (target > c) { if (simAt - setAt >= 6) c = minOf(target, c + 2.5 * 0.05) } else if (target < c) c = maxOf(target, c - 0.9 * 0.05) } }
        val sim = object : Printer {
            override val key = "example-corexy"; override val protocol = Protocol.MOONRAKER
            override val capabilities = setOf(Capability.STATE, Capability.SET_NOZZLE_TEMPERATURE)
            override fun state(): PrinterState { advance(); val n = Reported.NotReported("x")
                return PrinterState(key, "sim", Status.IDLE, "standby", n, n, n, n, n, n, n, listOf(Heater("T1", Reported.Value(c), Reported.Value(target))), n, n, n, null, emptyList()) }
            override fun setNozzleTemperature(tool: Int, celsius: Int): String { advance(); target = celsius.toDouble(); setAt = now; return "M104 T${tool - 1} S$celsius" }
        }
        PrinterHeatCommand({ _, _ -> sim }, { now }, { now += it }).parse(args(dir, "--tool", "1", "--from", "120", "--to", "220", "--trace", dir.resolve("t.csv").toString()))
        println("  written: rise ${tool(dir, "heat.rate")} C/s, lag ${tool(dir, "heat.lag")} s, cool ${tool(dir, "cool.rate")} C/s (the simulated heater: 2.5 C/s after 6 s, 0.9 C/s down)")
        (Math.abs(tool(dir, "heat.rate") - 2.5) <= 0.05) shouldBe true
        (tool(dir, "heat.lag") >= 6.0) shouldBe true
        (Math.abs(tool(dir, "cool.rate") - 0.9) <= 0.05) shouldBe true
        target shouldBe 0.0                                                      // set back as found
        Files.readString(dir.resolve("t.csv")) shouldContain HeatTrace.HEADER
        // control: a printer that can read but not set
        val reader = object : Printer {
            override val key = "example-corexy"; override val protocol = Protocol.FLASHFORGE_HTTP
            override val capabilities = setOf(Capability.STATE)
        }
        shouldThrow<UsageError> { PrinterHeatCommand({ _, _ -> reader }, { now }, { now += it }).parse(args(dir, "--from", "120", "--to", "220")) }.message!! shouldContain "--gcode"
    }
})
