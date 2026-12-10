package plymeld.check

import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import plymeld.config.Config
import plymeld.config.ConfigFiles
import plymeld.config.ConfigSetup
import plymeld.config.ConfigStack
import plymeld.config.ModelObject
import plymeld.core.check.ToolHeatCheck
import plymeld.gcode.KlipperWriter
import plymeld.gcode.ToolHeat
import plymeld.machine.NozzleHeat
import plymeld.model.Context
import plymeld.model.SliceSettings
import plymeld.program.Extrude
import plymeld.program.LayerStart
import plymeld.program.ObjectEnd
import plymeld.program.ObjectStart
import plymeld.program.PrintProgram
import plymeld.program.Step
import plymeld.program.ToolChange
import java.io.StringWriter

/**
 * The writer's parked tools and their reheats (KlipperWriter with ToolHeat), read back from its g-code by the pre-print
 * check's own reader (ToolHeatCheck: its time estimate is each move's length over its feed rate, travel included,
 * independent of the writer's). A program of two tools taking turns, layers short and long, so the parks are short
 * (kept hot), long (to the floor), and between:
 *  - every lowered park is between the floor and the printing temperature, and the tool is reheated before its pickup;
 *  - every reheat starts at least the heater's time plus the hold before its pickup (the reader's hold, its least printed);
 *  - with the nozzle's cooling known, no park is set lower than without it and one is set higher, each still in time;
 *  - control: the reheat moved to just before its pickup is refused as late; the same print written without the plan
 *    (each park at the floor, no reheat) is refused as not reheated.
 */
class ToolHeatWriteTest : StringSpec({
    val machine = listOf(
        "hardware.machine.m.model" to "flashforge-c5", "hardware.machine.m.build.x" to "250 mm", "hardware.machine.m.build.y" to "250 mm",
        "hardware.machine.m.build.z" to "250 mm", "hardware.machine.m.motion.travel.speed" to "300 mm/s", "hardware.machine.m.motion.print.speed" to "300 mm/s",
        "hardware.machine.m.motion.print.acceleration" to "5000 mm/s2", "hardware.machine.m.motion.travel.acceleration" to "= machine.motion.print.acceleration",
        "hardware.machine.m.firmware.flavor" to "klipper", "hardware.machine.m.firmware.arcs" to false, "hardware.machine.m.firmware.exclude_object" to false,
        "hardware.machine.m.gcode.start" to "M83\nT{initial_tool}\nM109 S{first_layer_nozzle_temperature} T{initial_tool}", "hardware.machine.m.gcode.end" to "M104 S0",
        "hardware.tool.t1.machine" to "m", "hardware.tool.t1.index" to 1L, "hardware.tool.t1.bore" to "0.4 mm",
        "hardware.tool.t1.layer.height.min" to "= tool.bore / 5", "hardware.tool.t1.layer.height.max" to "= tool.bore * 0.75",
        "hardware.tool.t2.like" to "t1", "hardware.tool.t2.index" to 2L,
        "hardware.machine.m.loadout.plate" to "pei", "hardware.machine.m.loadout.tool.t1.filament" to "pla-generic",
        "hardware.machine.m.loadout.tool.t2.filament" to "pla-generic",
        "plan.mechanism.adhesion.prime.enabled" to false, "hardware.filament.pla-generic.cooling.slowdown.enabled" to false)
    val o = ModelObject("o", listOf("o"), listOf(1), "o.3mf")
    fun um(mm: Double) = Math.round(mm * 1000)
    /** Inner walls going back and forth [passes] times over 100 mm at height [z], ten passes a line: a layer as long as the test needs. */
    fun zig(passes: Int, z: Double, tool: Int): List<Extrude> = (0 until passes step 10).map { from ->
        val n = minOf(10, passes - from)
        val xy = LongArray(2 * (n + 1))
        for (i in 0..n) { val k = from + i; xy[2 * i] = um(if (k % 2 == 0) 50.0 else 150.0); xy[2 * i + 1] = um(50.0 + (k % 200) * 0.5) }
        Extrude("Inner wall", xy, false, um(z), 450, 200, tool)
    }
    // the layers: (tool, passes); each change puts the other tool down (printing at 210 C, floor 110 C)
    val layers = listOf(0 to 600, 1 to 2, 0 to 2, 1 to 600, 0 to 150, 1 to 2, 0 to 2)
    val steps: List<Step> = layers.withIndex().flatMap { (i, l) ->
        val (tool, passes) = l; val z = 0.2 * (i + 1)
        val change = if (i > 0 && layers[i - 1].first != tool) listOf<Step>(ToolChange(tool, "spool ${tool + 1}", tempC = 210, fromTool = 1 - tool, fromIdleC = 110)) else emptyList()
        change + listOf<Step>(LayerStart(i, um(z), 200, i), ObjectStart("o")) + zig(passes, z, tool) + ObjectEnd("o")
    }
    // the test's own heater: 2 C/s after 5 s; a 30 s hold, a 10 % margin
    val h = NozzleHeat(2.0, 5.0)
    val plan = ToolHeat(mapOf(0 to h, 1 to h), 30.0, 0.1)
    fun write(heat: ToolHeat?): Pair<List<String>, ToolHeat.Report?> {
        val all = ConfigFiles.bundled() + machine.map { (k, v) -> ConfigFiles.Entry(k.split('.'), v, "test") }
        val setup = ConfigSetup.setup(Config(ConfigStack(all), listOf(o))).setup
        val w = KlipperWriter(SliceSettings.of(setup), setup.foreignTemplateVars, "test", mapOf("o" to SliceSettings.of(setup, Context(0))), toolHeat = heat)
        val text = StringWriter().also { w.write(PrintProgram(steps, emptyList()), it) }.toString()
        return text.lines() to w.heat
    }
    val rule = ToolHeatCheck.Rule(mapOf(0 to h, 1 to h), 30.0)
    fun isLayer(l: String) = l.startsWith(";LAYER_CHANGE") || l.startsWith("; CHANGE_LAYER")
    fun firstLayer(g: List<String>) = g.indexOfFirst(::isLayer)
    fun picks(g: List<String>) = g.indices.filter { it > firstLayer(g) && Regex("T\\d").matches(g[it].trim()) }

    "parks short, long and between: kept hot, to the floor, between; each lowered one reheated before its pickup" {
        val (g, report) = write(plan)
        println("  ${report!!.words()}")
        val parks = picks(g).map { k -> Regex("M104 S(\\d+) T(\\d)").matchEntire(g[k - 1].trim())?.groupValues?.get(1)?.toInt() }
        println("  the parks as written: ${parks.map { it ?: "kept" }}")
        parks.size shouldBe 6
        (null in parks) shouldBe true                                            // a short park keeps the tool hot
        (110 in parks) shouldBe true                                             // a long one goes to the floor
        parks.any { it != null && it in 111..209 } shouldBe true                 // one between
        parks.filterNotNull().all { it in 110..209 } shouldBe true
        // a tool parked lower is reheated to 210 C after its park and before its pickup
        val ks = picks(g)
        for ((n, k) in ks.withIndex()) {
            val tool = g[k].trim().substring(1).toInt()
            val parkedAt = ks.take(n).lastOrNull { j -> Regex("M104 S\\d+ T$tool").matches(g[j - 1].trim()) } ?: continue
            (parkedAt + 1 until k).any { g[it].startsWith("M104 S210 T$tool ; reheat") } shouldBe true
        }
    }

    "with the nozzle's cooling known (0.5 %/s toward 23 C): no park set lower than without it, one set higher, each still in time by the check's reading" {
        fun parks(g: List<String>) = picks(g).map { k -> Regex("M104 S(\\d+) T(\\d)").matchEntire(g[k - 1].trim())?.groupValues?.get(1)?.toInt() }
        val hc = NozzleHeat(2.0, 5.0, 0.005)
        val (g, report) = write(ToolHeat(mapOf(0 to hc, 1 to hc), 30.0, 0.1, 23.0))
        println("  ${report!!.words()}")
        val with = parks(g); val without = parks(write(plan).first)
        println("  the parks as written: ${with.map { it ?: "kept" }} (without the cooling: ${without.map { it ?: "kept" }})")
        with.size shouldBe without.size
        with.zip(without).all { (a, b) -> a == null || (b != null && a >= b) } shouldBe true
        with.zip(without).any { (a, b) -> a != null && b != null && a > b } shouldBe true
        report.words()!! shouldContain "when its reheat starts"
        val read = ToolHeatCheck.check(g.asSequence(), rule, ::isLayer)
        read.problems.map { it.text }.shouldBeEmpty()
        read.holds.all { it >= 30.0 } shouldBe true
    }

    "every reheat starts its heat and the hold before its pickup, by the check's own reading; control: late, or none, refused" {
        val (g, _) = write(plan)
        val read = ToolHeatCheck.check(g.asSequence(), rule, ::isLayer)
        println("  holds before the pickups, by the reader: ${read.holds.map { "%.0f".format(java.util.Locale.ROOT, it) }} s; first pickups ${read.firstPickups}")
        read.problems.map { it.text }.shouldBeEmpty()
        (read.holds.size >= 2) shouldBe true                                     // reheats are there to judge
        read.holds.all { it >= 30.0 } shouldBe true
        // control: the first reheat moved to just before its pickup
        val at = g.indexOfFirst { "; reheat" in it }
        val tool = Regex("T(\\d)").find(g[at].substringBefore(';'))!!.groupValues[1]
        val k = (at + 1 until g.size).first { g[it].trim() == "T$tool" }
        val late = g.toMutableList().also { val line = it.removeAt(at); it.add(k - 2, line) }
        val lateRead = ToolHeatCheck.check(late.asSequence(), rule, ::isLayer)
        lateRead.problems.size shouldBe 1
        lateRead.problems[0].text shouldContain "started too late"
        // control: no plan, each park at the floor and no reheat
        val none = ToolHeatCheck.check(write(null).first.asSequence(), rule, ::isLayer)
        (none.problems.isNotEmpty()) shouldBe true
        none.problems[0].text shouldContain "not reheated before the change"
    }
})
