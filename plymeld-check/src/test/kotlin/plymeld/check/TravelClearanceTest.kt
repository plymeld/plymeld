package plymeld.check

import io.kotest.assertions.withClue
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.doubles.plusOrMinus
import io.kotest.matchers.shouldBe
import plymeld.config.Config
import plymeld.config.ConfigFiles
import plymeld.config.ConfigSetup
import plymeld.config.ConfigStack
import plymeld.config.ModelObject
import plymeld.gcode.KlipperWriter
import plymeld.model.SliceSettings
import plymeld.program.Extrude
import plymeld.program.LayerStart
import plymeld.program.PrintProgram
import java.io.StringWriter

/**
 * Travels clear what is printed (Clearance: the bed may move down to get the head around
 * trickier spots). Synthetic programs: a tall line printed first (standing in for a finished object, a support's top, a
 * curved layer's high side), then two short lines at 0.4 mm, and the travel between those two is read from the g-code: the
 * lowest the nozzle is while it moves sideways. Expected heights worked from the rules: the tip over a line it crosses; the
 * cone (45 deg, from the bore's edge) over a line beside it; the head (4 mm above the tip, reaching 70 / 20 / 40 / 35 mm towards
 * -X / +X / -Y / +Y) over a line under it; plus the tool's z-hop (0.2 mm), and a rise straight up before moving. Each with a
 * control that must rise by the hop alone: the same travel clear of the line, or without the head value that rule needs.
 */
class TravelClearanceTest : StringSpec({
    val machine = listOf(
        "hardware.machine.m.model" to "flashforge-c5", "hardware.machine.m.build.x" to "250 mm", "hardware.machine.m.build.y" to "250 mm",
        "hardware.machine.m.build.z" to "250 mm", "hardware.machine.m.motion.travel.speed" to "300 mm/s", "hardware.machine.m.motion.print.speed" to "300 mm/s",
        "hardware.machine.m.motion.print.acceleration" to "5000 mm/s2", "hardware.machine.m.motion.travel.acceleration" to "= machine.motion.print.acceleration",
        "hardware.machine.m.firmware.flavor" to "klipper", "hardware.machine.m.firmware.arcs" to false, "hardware.machine.m.firmware.exclude_object" to false,
        "hardware.machine.m.gcode.start" to "M83\nT{initial_tool}\nM109 S{first_layer_nozzle_temperature} T{initial_tool}", "hardware.machine.m.gcode.end" to "M104 S0",
        "hardware.tool.t1.machine" to "m", "hardware.tool.t1.index" to 1L, "hardware.tool.t1.bore" to "0.4 mm",
        "hardware.tool.t1.layer.height.min" to "= tool.bore / 5", "hardware.tool.t1.layer.height.max" to "= tool.bore * 0.75",
        "hardware.machine.m.loadout.plate" to "pei", "hardware.machine.m.loadout.tool.t1.filament" to "pla-generic",
        "plan.mechanism.adhesion.prime.enabled" to false)
    val head = listOf("hardware.tool.t1.head.nozzle.angle" to "45 deg", "hardware.tool.t1.head.nozzle.height" to "4 mm",
        "hardware.tool.t1.head.size.x" to "90 mm", "hardware.tool.t1.head.size.y" to "75 mm", "hardware.tool.t1.head.nozzle.x" to "70 mm", "hardware.tool.t1.head.nozzle.y" to "40 mm")
    /** [machine] on a model whose toolhead gives no cone and no outline (the Q2's), so only the tool's own values count. */
    val bareModel = machine.map { if (it.first == "hardware.machine.m.model") it.first to "qidi-q2" else it }
    /** The tip and its cone alone (no outline: the head's body not counted, on [bareModel]), to judge those rules apart from it. */
    val cone = head.filter { !it.first.contains("head.size") && !it.first.contains("head.nozzle.x") && !it.first.contains("head.nozzle.y") }
    val box = ModelObject("box", listOf("box"), listOf(1), "box.3mf")
    fun write(entries: List<Pair<String, Any>>, steps: List<plymeld.program.Step>): String {
        val all = ConfigFiles.bundled() + entries.map { (k, v) -> ConfigFiles.Entry(k.split('.'), v, "test") }
        val setup = ConfigSetup.setup(Config(ConfigStack(all), listOf(box))).setup
        val s = SliceSettings.of(setup)
        return StringWriter().also { KlipperWriter(s, setup.foreignTemplateVars, "test").write(PrintProgram(steps, emptyList()), it) }.toString()
    }
    fun line(x0: Double, y0: Double, x1: Double, y1: Double, zMm: Double) =
        Extrude("Outer wall", longArrayOf(Math.round(x0 * 1000), Math.round(y0 * 1000), Math.round(x1 * 1000), Math.round(y1 * 1000)), false, Math.round(zMm * 1000), 440, 200)
    /** A tall line, then a short line ending at [from], then one starting at [to]: the program for one travel, [from] -> [to]. */
    fun program(tall: Extrude, from: Pair<Double, Double>, to: Pair<Double, Double>) = listOf(
        LayerStart(0, 400, 200), tall,
        line(from.first - 1, from.second, from.first, from.second, 0.4), line(to.first, to.second, to.first + 1, to.second, 0.4))
    /** The lowest Z of any sideways move from the last print at [from] to [to] (the travel), and whether it rose before moving. */
    fun travelLow(g: String, from: Pair<Double, Double>, to: Pair<Double, Double>): Double {
        var x = Double.NaN; var y = Double.NaN; var z = Double.NaN
        var inTravel = false; var low = Double.POSITIVE_INFINITY
        val w = Regex("([XYZE])(-?[0-9.]+)")
        for (raw in g.lines()) {
            val c = raw.substringBefore(';').trim()
            if (!c.startsWith("G1 ")) continue
            val m = w.findAll(c).associate { it.groupValues[1] to it.groupValues[2].toDouble() }
            val nx = m["X"] ?: x; val ny = m["Y"] ?: y; val nz = m["Z"] ?: z; val e = m["E"] ?: 0.0
            if (e > 0 && Math.abs(nx - from.first) < 1e-3 && Math.abs(ny - from.second) < 1e-3) { inTravel = true; low = Double.POSITIVE_INFINITY }
            // a wipe (a move that retracts, E < 0) retraces the line just laid at its height: not the travel
            else if (inTravel && e >= 0 && (nx != x || ny != y)) {
                low = minOf(low, z, nz)                                       // the move starts at z and ends at nz
                if (Math.abs(nx - to.first) < 1e-3 && Math.abs(ny - to.second) < 1e-3) return low
            }
            x = nx; y = ny; z = nz
        }
        error("no travel from $from to $to")
    }

    "the tip: a travel crossing a 5 mm line rises over it first (5 + 0.2 hop); control: 10 mm clear of it, the hop alone (0.4 + 0.2)" {
        val tall = line(100.0, 110.0, 120.0, 110.0, 5.0)
        val g = write(bareModel + cone, program(tall, 110.0 to 100.0, 110.0 to 120.0))
        travelLow(g, 110.0 to 100.0, 110.0 to 120.0) shouldBe (5.2 plusOrMinus 1e-6)
        val c = write(bareModel + cone, program(tall, 110.0 to 100.0, 130.0 to 100.0))
        travelLow(c, 110.0 to 100.0, 130.0 to 100.0) shouldBe (0.6 plusOrMinus 1e-6)
    }
    "the cone: a travel 4 mm beside a 5 mm line rises to at least 5 - (4 - 0.2) + 0.2 = 1.4; control: without a nozzle angle (the tool's or its model's), only the hop (0.6)" {
        val tall = line(100.0, 110.0, 120.0, 110.0, 5.0)
        val g = write(machine + cone, program(tall, 90.0 to 106.0, 130.0 to 106.0))
        val low = travelLow(g, 90.0 to 106.0, 130.0 to 106.0)
        // at least the cone's own height there; at most a cell's diagonal (0.71 mm) higher, the grid counting a cell at its closest
        withClue("travel at $low") { (low >= 1.4 - 1e-6 && low <= 1.4 + 0.71 + 1e-6) shouldBe true }
        val noAngle = cone.filter { it.first != "hardware.tool.t1.head.nozzle.angle" }
        travelLow(write(bareModel + noAngle, program(tall, 90.0 to 106.0, 130.0 to 106.0)), 90.0 to 106.0, 130.0 to 106.0) shouldBe (0.6 plusOrMinus 1e-6)
    }
    "the cone where the tool sets none is its machine model's toolhead's (the Creator 5's 45 deg, 4 mm): the same travel lifts as with the tool's own; control: the tool's own 80 deg cone wins, and lifts less" {
        val tall = line(100.0, 110.0, 120.0, 110.0, 5.0)
        // the tool's own outline a 1 mm square round the nozzle, so the head's body (the model's outline otherwise) never reaches the line
        val tiny = listOf("hardware.tool.t1.head.size.x" to "1 mm", "hardware.tool.t1.head.size.y" to "1 mm", "hardware.tool.t1.head.nozzle.x" to "0.5 mm", "hardware.tool.t1.head.nozzle.y" to "0.5 mm")
        val own = travelLow(write(machine + tiny + cone, program(tall, 90.0 to 106.0, 130.0 to 106.0)), 90.0 to 106.0, 130.0 to 106.0)
        val model = travelLow(write(machine + tiny, program(tall, 90.0 to 106.0, 130.0 to 106.0)), 90.0 to 106.0, 130.0 to 106.0)
        withClue("tool's own $own, model's $model") { model shouldBe (own plusOrMinus 1e-6); (model > 0.4 + 1e-6) shouldBe true }
        // an 80 deg cone, 4 mm high, reaches about 0.7 mm out from the bore's edge: 4 mm beside the line it clears it, only the hop
        val steep = travelLow(write(machine + tiny + listOf("hardware.tool.t1.head.nozzle.angle" to "80 deg"), program(tall, 90.0 to 106.0, 130.0 to 106.0)), 90.0 to 106.0, 130.0 to 106.0)
        steep shouldBe (0.6 plusOrMinus 1e-6)
    }
    "the head: a 10 mm line 20 mm towards +Y (the head reaches 35) lifts the travel to 10 - 4 + 0.2 = 6.2; control: 40 mm away, only the hop (0.6)" {
        val near = line(100.0, 110.0, 120.0, 110.0, 10.0)
        travelLow(write(machine + head, program(near, 90.0 to 90.0, 130.0 to 90.0)), 90.0 to 90.0, 130.0 to 90.0) shouldBe (6.2 plusOrMinus 1e-6)
        val far = line(100.0, 130.0, 120.0, 130.0, 10.0)
        travelLow(write(machine + head, program(far, 90.0 to 90.0, 130.0 to 90.0)), 90.0 to 90.0, 130.0 to 90.0) shouldBe (0.6 plusOrMinus 1e-6)
    }
    "a tool that sets no outline takes its machine model's toolhead's (the Creator 5's); control: on a model that gives none, the body is not counted (the 10 mm line 20 mm away: only the hop, 0.6)" {
        val near = line(100.0, 110.0, 120.0, 110.0, 10.0)
        val noOutline = head.filter { !it.first.contains("head.size") && !it.first.contains("head.nozzle.x") && !it.first.contains("head.nozzle.y") }
        travelLow(write(machine + noOutline, program(near, 90.0 to 90.0, 130.0 to 90.0)), 90.0 to 90.0, 130.0 to 90.0) shouldBe (6.2 plusOrMinus 1e-6)
        travelLow(write(bareModel + noOutline, program(near, 90.0 to 90.0, 130.0 to 90.0)), 90.0 to 90.0, 130.0 to 90.0) shouldBe (0.6 plusOrMinus 1e-6)
    }
    "the lift is straight up: leaving a top laid on this layer (a 2 mm square of lines at 0.4 mm), every sideways move of the travel is a whole hop over it; control: the reader sees a lift made on the way, at the layer's height" {
        // a top: five lines 0.4 mm apart across a 2 mm square, the last ending at (102, 101.6); the travel leaves it across the others
        val top = (0 until 5).map { k -> val yy = 100.0 + 0.4 * k; if (k % 2 == 0) line(100.0, yy, 102.0, yy, 0.4) else line(102.0, yy, 100.0, yy, 0.4) }
        val steps = listOf(LayerStart(0, 400, 200)) + top + line(90.0, 98.0, 89.0, 98.0, 0.4)
        val g = write(bareModel, steps)
        withClue(g.lines().dropWhile { !it.contains("X102 Y101.6") }.take(6).joinToString("\n")) {
            travelLow(g, 102.0 to 101.6, 90.0 to 98.0) shouldBe (0.6 plusOrMinus 1e-6)
        }
        // control: the same travel with its lift on its sideways move, as a ramp, leaves at 0.4: the reader must say so
        val ramp = "G1 Z0.4\nG1 X102 Y101.6 E0.1\nG1 E-0.8 F2400\nG1 X90 Y98 Z0.6 F18000\nG1 Z0.4\nG1 E0.8\nG1 X89 Y98 E0.1\n"
        travelLow(ramp, 102.0 to 101.6, 90.0 to 98.0) shouldBe (0.4 plusOrMinus 1e-6)
    }
})

