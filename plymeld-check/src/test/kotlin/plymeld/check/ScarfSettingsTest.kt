package plymeld.check

import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import plymeld.config.Config
import plymeld.config.ConfigFiles
import plymeld.config.ConfigSetup
import plymeld.config.ConfigStack
import plymeld.config.ModelObject
import plymeld.core.Feature
import plymeld.core.Scarf
import plymeld.core.ToolPath
import plymeld.gcode.KlipperWriter
import plymeld.model.SliceSettings
import plymeld.program.LayerStart
import plymeld.program.PrintProgram
import java.io.StringWriter

/**
 * A scarf seam's own values (plan.technique.scarf_seam.speed, .ramp, .step, .flow), read from the g-code of one scarfed
 * loop (a 40 mm square, a 10 mm ramp from a quarter of the layer, the visible lines at 100 mm/s, the scarf at 50, the
 * machine's print speed 120 mm/s, or 300 where nothing is to hold the ramp back): the closing pass at the scarf's speed, the
 * ramp at it throughout (constant_speed) or each step at the full-height line's flow at that speed (constant_flow), the rest
 * of the loop at the wall's; a step the machine's print speed holds back laid at it, the seams' facts saying so and the
 * pre-print check passing; the ramp slowed for the layer's minimum time at one flow still; the ramp in steps no longer than
 * .step (twice the steps at half the step); the ramp's and the closing pass's plastic times .flow, the rest's not. Controls:
 * the ramp at one speed starts at its bead's share of the flow; a scarf speed over the wall's leaves the scarf at the
 * wall's; at 100 % the plastic is the plain bead's.
 */
class ScarfSettingsTest : StringSpec({
    val machine = listOf(
        "hardware.machine.m.model" to "flashforge-c5", "hardware.machine.m.build.x" to "250 mm", "hardware.machine.m.build.y" to "250 mm",
        "hardware.machine.m.build.z" to "250 mm", "hardware.machine.m.motion.travel.speed" to "300 mm/s", "hardware.machine.m.motion.print.speed" to "120 mm/s",
        "hardware.machine.m.motion.print.acceleration" to "5000 mm/s2", "hardware.machine.m.motion.travel.acceleration" to "= machine.motion.print.acceleration",
        "hardware.machine.m.firmware.flavor" to "klipper", "hardware.machine.m.firmware.arcs" to false, "hardware.machine.m.firmware.exclude_object" to false,
        "hardware.machine.m.gcode.start" to "M83", "hardware.machine.m.gcode.end" to "M104 S0",
        "hardware.tool.t1.machine" to "m", "hardware.tool.t1.index" to 1L, "hardware.tool.t1.bore" to "0.4 mm",
        "hardware.tool.t1.layer.height.min" to "= tool.bore / 5", "hardware.tool.t1.layer.height.max" to "= tool.bore * 0.75",
        "hardware.machine.m.loadout.plate" to "pei", "hardware.machine.m.loadout.tool.t1.filament" to "pla-generic",
        "plan.mechanism.adhesion.prime.enabled" to false, "hardware.filament.pla-generic.cooling.slowdown.enabled" to false,
        "plan.mechanism.motion.visible.speed" to "100 mm/s")
    val box = ModelObject("box", listOf("box"), listOf(1), "box.3mf")
    val loopXy = longArrayOf(100_000, 100_000, 140_000, 100_000, 140_000, 140_000, 100_000, 140_000)

    /** Per run (ramp, rest, closing pass): its moves' feeds (mm/s) and filament per mm, with [extra] settings. */
    class Run(val feeds: List<Double>, val ePerMm: List<Double>, val moves: Int, val e: Double, val len: Double, val moveMm: List<Double>)
    class Laid(val s: SliceSettings, val runs: List<Run>, val gcode: String)
    fun lay(vararg extra: Pair<String, Any>): Laid {
        val all = ConfigFiles.bundled() + (machine + extra).map { (k, v) -> ConfigFiles.Entry(k.split('.'), v, "test") }
        val setup = ConfigSetup.setup(Config(ConfigStack(all), listOf(box))).setup
        val s = SliceSettings.of(setup)
        val p = ToolPath(Feature.OUTER_WALL, loopXy, true, 440, 200, scarfUm = 10_000, scarfStart = 0.25, scarfStepUm = s.scarfStepUm)
        val ex = Scarf.extrudes(p, 400, 0)
        ex.size shouldBe 3
        val g = StringWriter().also { KlipperWriter(s, setup.foreignTemplateVars, "test").write(PrintProgram(listOf(LayerStart(0, 200, 200, 0), LayerStart(1, 400, 200, 1)) + ex, emptyList()), it) }.toString()
        // the runs follow one another with no travel: split them where each one ends (its last vertex, as laid)
        val ends = ex.map { e -> e.xy[e.xy.size - 2] / 1000.0 to e.xy[e.xy.size - 1] / 1000.0 }
        val out = ArrayList<Run>(); var feeds = ArrayList<Double>(); var es = ArrayList<Double>(); var ls = ArrayList<Double>()
        var f = 0.0; var x = Double.NaN; var y = Double.NaN; var r = 0; var eSum = 0.0; var lSum = 0.0
        for (raw in g.lines()) {
            val c = raw.substringBefore(';').trim()
            if (!c.startsWith("G1 ")) continue
            val w = c.split(' ').associate { it.take(1) to it.drop(1) }
            w["F"]?.toDoubleOrNull()?.let { f = it / 60 }
            val nx = w["X"]?.toDouble() ?: x; val ny = w["Y"]?.toDouble() ?: y
            val e = w["E"]?.toDoubleOrNull() ?: 0.0
            val len = Math.hypot(nx - x, ny - y)
            if (e > 0 && len > 0 && r < ex.size) {
                feeds += f; es += e / len; ls += len; eSum += e; lSum += len
                if (Math.abs(nx - ends[r].first) < 1e-3 && Math.abs(ny - ends[r].second) < 1e-3) {
                    out += Run(feeds, es, feeds.size, eSum, lSum, ls); feeds = ArrayList(); es = ArrayList(); ls = ArrayList(); eSum = 0.0; lSum = 0.0; r++
                }
            }
            x = nx; y = ny
        }
        return Laid(s, out, g)
    }
    fun runs(vararg extra: Pair<String, Any>): List<Run> = lay(*extra).runs
    val constantSpeed = "plan.technique.scarf_seam.ramp" to "constant_speed"
    val free = "hardware.machine.m.motion.print.speed" to "300 mm/s"
    /** The filament a second (mm/s) of each of [r]'s moves, over that of the full-height line [full] at the scarf's 50 mm/s. */
    fun flows(r: Run, full: Run): List<Double> = r.feeds.indices.map { r.feeds[it] * r.ePerMm[it] / (50.0 * full.e / full.len) }
    fun said(v: List<Double>) = v.joinToString(" ") { "%.3f".format(java.util.Locale.ROOT, it) }

    "constant_flow (bundled): every step of the ramp carries the full-height line's flow at the scarf's speed, the first no less; control: constant_speed starts at its bead's share of it" {
        val r = runs(free); val one = runs(free, constantSpeed)
        val a = flows(r[0], r[1]); val b = flows(one[0], one[1])
        println("constant_flow: feeds ${said(r[0].feeds)}; flow over the full line's ${said(a)}")
        println("constant_speed: feeds ${said(one[0].feeds)}; flow over the full line's ${said(b)}")
        a.size shouldBe 10
        // (a 1 mm step's plastic is written to 0.00001 mm, about a thousandth of the thinnest step's)
        a.all { Math.abs(it - 1) < 0.005 } shouldBe true
        (r[0].feeds.zipWithNext().all { (x, y) -> x > y }) shouldBe true
        // the first 1 mm step's mean thickness, from start = 0.25 over a 10 mm ramp: 0.25 + 0.75 * 0.5 / 10 of the layer
        (Math.abs(b.first() - 0.2875) < 0.005) shouldBe true
        (Math.abs(r[0].feeds.first() - 50 / 0.2875) < 1.0) shouldBe true
        // the shape is the same: the same steps with the same plastic
        r[0].ePerMm shouldBe one[0].ePerMm
        r[2].feeds shouldBe one[2].feeds
    }
    "the machine's print speed holds the thinnest steps: laid at it with less flow, the later ones at constant flow; the facts say so and the pre-print check passes; controls: no step held on a faster machine, a check of a slower one refuses" {
        val laid = lay(); val r = laid.runs; val f = flows(r[0], r[1])
        println("held to 120 mm/s: feeds ${said(r[0].feeds)}; flow ${said(f)}")
        // 50 / 120 = 0.417 of the layer: the steps of 0.2875 and 0.3625, not the third (0.4375)
        r[0].feeds.take(2) shouldBe listOf(120.0, 120.0)
        (Math.abs(f[0] - 120 * 0.2875 / 50) < 0.005 && Math.abs(f[1] - 120 * 0.3625 / 50) < 0.005) shouldBe true
        r[0].feeds.drop(2).all { it < 120 } shouldBe true
        f.drop(2).all { Math.abs(it - 1) < 0.005 } shouldBe true
        val fact = plymeld.core.decide.SeamDecision.rampFact(laid.s)!!
        println(fact)
        fact shouldContain "its first 2 of 10 steps are held to 120 mm/s by the machine's print speed (hardware.machine.<key>.motion.print.speed)"
        fact shouldContain "69 % of the full-height line's at the first"
        plymeld.core.decide.SeamDecision.rampFact(lay(free).s)!! shouldContain "no limit holds a step back"
        plymeld.core.decide.SeamDecision.rampFact(lay(constantSpeed).s)!! shouldContain "at one speed, 50 mm/s"
        fun check(most: Double) = plymeld.core.check.GcodeCheck.check(laid.gcode, plymeld.core.check.GcodeCheck.Expect(0.0, 0.0, 250.0, 250.0, 250.0, maxPrintSpeed = most, maxTravelSpeed = 300.0, maxAccel = 5000.0,
            retractLengths = setOf(laid.s.retractMm), startTemplate = "M83", endTemplate = "M104 S0", scarfStart = 0.25))
        val at = check(120.0); val under = check(110.0)
        println("the check at 120 mm/s: $at; at 110: $under")
        at.none { it.contains("mm/s") } shouldBe true
        under.any { it.contains("mm/s") } shouldBe true
    }
    "the object's own cap holds the thin steps as the machine's does" {
        val laid = lay(free, "plan.mechanism.motion.speed.max" to "90 mm/s")
        laid.runs[0].feeds.max() shouldBe 90.0
        plymeld.core.decide.SeamDecision.rampFact(laid.s)!! shouldContain "held to 90 mm/s by the fastest any line prints (plan.mechanism.motion.speed.max)"
    }
    "slowed for the layer's minimum time, the ramp keeps one flow along it, lower; the same input gives the same g-code" {
        // (every line by one factor: the loop here belongs to no object, whose lines hidden_first leaves to the objects')
        val slow = arrayOf<Pair<String, Any>>(free, "plan.mechanism.cooling.slowdown.style" to "even", "hardware.filament.pla-generic.cooling.slowdown.enabled" to true, "hardware.filament.pla-generic.cooling.layer.time.min" to "4 s")
        val laid = lay(*slow); val r = laid.runs; val f = flows(r[0], r[1])
        println("slowed: feeds ${said(r[0].feeds)}; flow ${said(f)}; rest ${r[1].feeds.distinct()}")
        (f.first() < 0.9) shouldBe true                                                  // the slow-down had an effect
        f.all { Math.abs(it / f.last() - 1) < 0.01 } shouldBe true
        // the layer takes its minimum time by the feeds written (to their rounding; no line is at the filament's minimum speed)
        val seconds = r.sumOf { run -> run.feeds.indices.sumOf { run.moveMm[it] / run.feeds[it] } }
        println("seconds in the loop: $seconds")
        (Math.abs(seconds - 4.0) < 0.01) shouldBe true
        (lay(*slow).gcode == laid.gcode) shouldBe true
    }
    "constant_speed: the ramp and its closing pass at the scarf's speed, the rest at the wall's; control: a scarf speed over the wall's changes nothing" {
        val half = runs(constantSpeed)                                                 // bundled: half the visible speed
        val over = runs(constantSpeed, "plan.technique.scarf_seam.speed" to "200 mm/s")
        println("feeds, bundled: ${half.map { it.feeds.distinct() }}; at 200 mm/s: ${over.map { it.feeds.distinct() }}")
        half[0].feeds.all { it == 50.0 } shouldBe true
        half[2].feeds.all { it == 50.0 } shouldBe true
        half[1].feeds.all { it == 100.0 } shouldBe true
        over.all { r -> r.feeds.all { it == 100.0 } } shouldBe true
    }
    "the ramp in steps no longer than .step: twice the steps at half the step" {
        val one = runs()[0].moves
        val half = runs("plan.technique.scarf_seam.step" to "0.5 mm")[0].moves
        println("ramp moves at 1 mm: $one; at 0.5 mm: $half")
        one shouldBe 10
        half shouldBe 20
    }
    "the ramp's and the closing pass's plastic times .flow, the rest's not; control: at 100 % the plain bead's" {
        val plain = runs()
        val less = runs("plan.technique.scarf_seam.flow" to "80%")
        fun total(r: Run) = r.ePerMm.sum()
        println("ramp e/mm sums: ${total(plain[0])} -> ${total(less[0])}; rest ${plain[1].ePerMm.first()} -> ${less[1].ePerMm.first()}")
        (Math.abs(total(less[0]) / total(plain[0]) - 0.8) < 0.01) shouldBe true
        (Math.abs(total(less[2]) / total(plain[2]) - 0.8) < 0.01) shouldBe true
        (Math.abs(less[1].ePerMm.first() - plain[1].ePerMm.first()) < 1e-9) shouldBe true
        // the control, absolute: at 100 % the ramp and its closing pass together lay one bead over the ramp's length (the
        // rest's plastic per mm), within the bead model's rounding
        val oneBead = plain[1].e / plain[1].len * plain[0].len
        println("ramp + closing pass %.4f mm of filament against one bead's %.4f".format(java.util.Locale.ROOT, plain[0].e + plain[2].e, oneBead))
        (Math.abs((plain[0].e + plain[2].e) / oneBead - 1) < 0.02) shouldBe true
    }
})
