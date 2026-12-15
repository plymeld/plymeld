package plymeld.check

import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.doubles.plusOrMinus
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import plymeld.config.ModelObject
import plymeld.core.Job
import plymeld.core.decide.ObjectOrder
import plymeld.core.decide.Plan
import plymeld.core.decide.Pose
import plymeld.gcode.KlipperWriter
import plymeld.model.Context
import plymeld.model.SliceSettings
import plymeld.program.Extrude
import plymeld.program.LayerStart
import plymeld.program.ObjectEnd
import plymeld.program.ObjectStart
import plymeld.program.PrintProgram
import java.io.StringWriter

/**
 * The g-code writer of a plate of several objects reads each value from the line it applies to, or from the plate, never the
 * first object's for every object. Written through Job:
 *  - two objects of two filaments each (a 20 mm part in test-pla on tool 1 beside a 10 mm part in test-pla-2 on tool 2, on a
 *    machine of the bundled tool-changer model): the part fan and its fan-off layers, the shortest travel that retracts, and,
 *    in the writer's stringing measure, the short hop and the restart lag, are each line's filament's;
 *  - two objects in one filament, with values of their own: the slow-down's style and the cooling dwell are each object's;
 *    printed one at a time (the shorter first, the setup's second), the start template heats to the first line's
 *    temperature, and the prime line is laid at the first-printed object's first-layer width;
 *  - and (the writer alone) a travel clears what is printed by the widest bore of the plate's tools.
 * Each with a control that reads the way the first object's value would: the other filament, or object, given the first
 * one's value, so the check can fail.
 */
class PlateFirstObjectTest : StringSpec({
    /** One g-code line as read: its layer (0-based), object ("" outside one), feature, tool in hand, and the part fan (%) in force. */
    class Line(val text: String, val layer: Int, val obj: String, val feature: String, val tool: String, val fan: Double)
    fun lines(g: String): List<Line> {
        var layer = -1; var obj = ""; var feature = ""; var tool = ""; var fan = 0.0
        val out = ArrayList<Line>()
        for (raw in g.lineSequence()) {
            val l = raw.trim()
            when {
                l.startsWith("; CHANGE_LAYER") || l.startsWith(";LAYER_CHANGE") -> layer++
                l.startsWith(KlipperWriter.OBJECT_START) -> obj = l.removePrefix(KlipperWriter.OBJECT_START).trim()
                l.startsWith(KlipperWriter.OBJECT_END) -> obj = ""
                l.startsWith("; FEATURE:") || l.startsWith(";TYPE:") -> feature = l.substringAfter(':').trim()
                Regex("^T\\d+$").matches(l) -> tool = l
                l.startsWith("M106 S") -> fan = l.removePrefix("M106 S").substringBefore(' ').toDouble() * 100 / 255
                l.startsWith("M107") -> fan = 0.0
            }
            out += Line(l, layer, obj, feature, tool, fan)
        }
        return out
    }
    val eWord = Regex(" E([0-9.]+)")
    fun extrudes(l: Line) = l.text.startsWith("G1 ") && " X" in l.text && eWord.find(l.text)?.groupValues?.get(1)?.toDouble()?.let { it > 0 } == true
    fun retracts(l: Line) = l.text.startsWith("G1 E-")

    class Written(val g: String, val job: Job, val setup: plymeld.model.Setup)
    fun write(setup: plymeld.model.Setup, objs: List<Pair<String, List<plymeld.mesh.TriangleSoup>>>, order: ObjectOrder): Written {
        val plan = Plan.makeFor(objs, setup, Plan.Companion.Overrides(pose = Pose.asGiven(), order = order))
        val job = Job(plan.layout, setup, "test")
        return Written(StringWriter().also { job.write(it) }.toString(), job, setup)
    }

    // ---- two objects of two filaments each (per filament)
    val names = listOf("o0", "o1")
    val toolChanger = arrayOf<Pair<String, Any>>(
        "hardware.machine.tm.model" to "flashforge-c5", "hardware.machine.tm.build.x" to "256 mm", "hardware.machine.tm.build.y" to "256 mm",
        "hardware.machine.tm.build.z" to "256 mm", "hardware.machine.tm.gcode.start" to "M83\nT{initial_tool}\nM109 S{first_layer_nozzle_temperature} T{initial_tool}",
        "hardware.machine.tm.firmware.exclude_object" to false,
        "hardware.tool.t2.machine" to "tm", "hardware.tool.t2.index" to 2L, "hardware.tool.t2.bore" to "0.4 mm",
        "hardware.tool.t2.layer.height.min" to "0.08 mm", "hardware.tool.t2.layer.height.max" to "0.28 mm",
        "hardware.machine.tm.loadout.tool.t2.filament" to "test-pla-2",
        "plan.mechanism.adhesion.prime.enabled" to false)
    fun twoFilamentSetup(vararg extra: Pair<String, Any>) = testSetup(*toolChanger, *extra,
        models = names.map { ModelObject(it, listOf("A", "B"), listOf(1, 2), "$it.3mf") })
    /** Each object 60 mm apart: part A a 20 mm box on tool 1, part B a 10 mm box beside it on tool 2, 3 mm tall. */
    fun twoFilaments(vararg extra: Pair<String, Any>): Written = write(twoFilamentSetup(*extra),
        names.mapIndexed { k, name -> val x = 40f + 60f * k; name to listOf(testBox(x, 100f, 0f, x + 20f, 120f, 3f), testBox(x + 20f, 100f, 0f, x + 30f, 120f, 3f)) },
        ObjectOrder.TOGETHER)

    "the part fan and its fan-off layers are each line's filament's: tool 2's lines off for its own 3 layers, then at its own 100%; control: its filament given the first's fan-off layers, on from layer 1" {
        val fans = arrayOf<Pair<String, Any>>("hardware.filament.test-pla.cooling.fan" to "40%", "hardware.filament.test-pla.cooling.fan_off_layers" to "1",
            "hardware.filament.test-pla-2.cooling.fan" to "100%")
        /** The part fan (%, whole) at each tool's first line of each layer, by tool, then layer. */
        fun read(g: String): Map<String, Map<Int, Long>> = lines(g).filter { it.obj.isNotEmpty() && extrudes(it) }
            .groupBy { it.tool }.mapValues { (_, ls) -> ls.groupBy { it.layer }.mapValues { Math.round(it.value.first().fan) } }
        val own = read(twoFilaments(*fans, "hardware.filament.test-pla-2.cooling.fan_off_layers" to "3").g)
        val first = read(twoFilaments(*fans, "hardware.filament.test-pla-2.cooling.fan_off_layers" to "1").g)
        println("fans by tool and layer, own: $own\nwith the first filament's fan-off layers: $first")
        for (layer in 0..5) {
            own.getValue("T0").getValue(layer) shouldBe (if (layer >= 1) 40L else 0L)
            own.getValue("T1").getValue(layer) shouldBe (if (layer >= 3) 100L else 0L)
            first.getValue("T1").getValue(layer) shouldBe (if (layer >= 1) 100L else 0L)
        }
    }

    "the shortest travel that retracts is each line's filament's: tool 2's (50 mm) retracts only once a part a layer, for the travel into it; control: its filament given the first's 1 mm retracts inside the parts too" {
        val base = arrayOf<Pair<String, Any>>("plan.mechanism.motion.no_retract_in_island" to "false",
            "hardware.filament.test-pla.retract.wipe.enabled" to "false", "hardware.filament.test-pla-2.retract.wipe.enabled" to "false",
            "hardware.filament.test-pla.retract.travel.min" to "1 mm")
        /** Retractions in the objects by tool, and the (layer, object) blocks of each tool's lines. */
        fun read(g: String): Pair<Map<String, Int>, Map<String, Int>> {
            val ls = lines(g).filter { it.obj.isNotEmpty() }
            return ls.filter(::retracts).groupingBy { it.tool }.eachCount() to
                ls.filter(::extrudes).map { Triple(it.tool, it.layer, it.obj) }.distinct().groupingBy { it.first }.eachCount()
        }
        val (own, blocks) = read(twoFilaments(*base, "hardware.filament.test-pla-2.retract.travel.min" to "50 mm").g)
        val (first, _) = read(twoFilaments(*base, "hardware.filament.test-pla-2.retract.travel.min" to "1 mm").g)
        println("retractions in the objects by tool, own: $own; with the first filament's: $first; blocks of lines by tool: $blocks")
        own.getValue("T0") shouldBe first.getValue("T0")
        own.getValue("T1") shouldBe blocks.getValue("T1")
        (first.getValue("T1") > blocks.getValue("T1")) shouldBe true
    }

    "the stringing measure counts tool 2's short hops by its own filament, as the g-code lays them; control: with the first filament's (none), none in either" {
        val base = arrayOf<Pair<String, Any>>("plan.mechanism.motion.no_retract_in_island" to "false",
            "hardware.filament.test-pla.retract.wipe.enabled" to "false", "hardware.filament.test-pla-2.retract.wipe.enabled" to "false")
        fun shortHops(g: String) = g.lineSequence().count { it.startsWith("G1 E-0.3 F") }
        val own = twoFilaments(*base, "hardware.filament.test-pla-2.retract.short.travel.max" to "10 mm", "hardware.filament.test-pla-2.retract.short.length" to "0.3 mm")
        val first = twoFilaments(*base)
        println("short hops: g-code ${shortHops(own.g)}, measure ${own.job.strings!!.shortRetractions}; the first filament's: g-code ${shortHops(first.g)}, measure ${first.job.strings!!.shortRetractions}")
        (shortHops(own.g) > 0) shouldBe true
        own.job.strings!!.shortRetractions shouldBe shortHops(own.g)
        shortHops(first.g) shouldBe 0
        first.job.strings!!.shortRetractions shouldBe 0
    }

    "the restart lag in the stringing measure is each restart's filament's: 5 mm and 50 mm, a whole number of restarts at 45 mm more; control: all at the first filament's 5 mm, restarts x 5" {
        fun read(lag2: String) = twoFilaments("hardware.filament.test-pla.retract.restart_lag" to "5 mm", "hardware.filament.test-pla-2.retract.restart_lag" to lag2).job.strings!!
        val own = read("50 mm"); val first = read("5 mm")
        println("restarts ${own.visibleRestarts}, starved ${own.restartStarvedMm} mm; all at 5 mm: ${first.restartStarvedMm} mm")
        own.visibleRestarts shouldBe first.visibleRestarts
        first.restartStarvedMm shouldBe (first.visibleRestarts * 5.0 plusOrMinus 1e-9)
        val ofTool2 = (own.restartStarvedMm - first.restartStarvedMm) / 45.0
        ofTool2 shouldBe (Math.rint(ofTool2) plusOrMinus 1e-9)
        (ofTool2 >= 1 && ofTool2 < own.visibleRestarts) shouldBe true
    }

    "at the end of the file the head retracts by the filament it last laid (tool 2's 1.7 mm); control: its filament given the first's length, that" {
        fun end(length2: String): Pair<String, String> {
            val ls = lines(twoFilaments("hardware.filament.test-pla-2.retract.length" to length2, "hardware.filament.test-pla.retract.length" to "0.8 mm").g)
            val last = ls.indexOfLast { extrudes(it) }
            return ls[last].tool to ls.subList(last, ls.size).last(::retracts).text.substringBefore(" F")
        }
        val own = end("1.7 mm"); val first = end("0.8 mm")
        println("the last line's tool and the file's last retraction: own $own; the first filament's $first")
        own.first shouldBe "T1"
        own.second shouldBe "G1 E-1.7"
        first.second shouldBe "G1 E-0.8"
    }

    "the bed is one per file: filaments that disagree on its temperature are warned about, naming each and the one used; control: agreeing, no warning" {
        /** The warning, the bed temperatures the file was written with, and its start template's first heating line. */
        fun bed(first2: String, print2: String): Triple<String?, Pair<Int, Int>, String> {
            val wr = twoFilaments("hardware.filament.test-pla.bed.pei.temperature.print" to "55 C", "hardware.filament.test-pla.bed.pei.temperature.first_layer" to "60 C",
                "hardware.filament.test-pla-2.bed.pei.temperature.print" to print2, "hardware.filament.test-pla-2.bed.pei.temperature.first_layer" to first2)
            val used = wr.job.bedC!!
            return Triple(plymeld.core.check.TemperatureLimits.bedWarning(wr.setup, used), used, wr.g)
        }
        val (warned, used, _) = bed("80 C", "75 C")
        val (agreed, _, _) = bed("60 C", "55 C")
        println("disagreeing: $warned (used $used); agreeing: $agreed")
        warned!!
        warned shouldContain "in tool 1 60 C on the first layer, 55 C after"
        warned shouldContain "in tool 2 80 C on the first layer, 75 C after"
        warned shouldContain "heated to ${used.first} C on the first layer, ${used.second} C after"
        (used == (60 to 55) || used == (80 to 75)) shouldBe true
        agreed shouldBe null
    }

    "a travel clears what is printed by the widest bore of the plate's tools: 1 mm beside a 5 mm line, tool 2's 1.4 mm bore lifts it over; control: with tool 2's bore as tool 1's (0.4 mm), only the hop" {
        fun low(bore2: String): Double {
            // no cone and no head outline (the Q2's model): the tip alone
            val s = testSetup(*toolChanger, "hardware.machine.tm.model" to "qidi-q2", "hardware.tool.t2.bore" to bore2,
                models = listOf(ModelObject("o", listOf("A", "B"), listOf(1, 2), "o.3mf")))
            fun line(x0: Double, y0: Double, x1: Double, y1: Double, zMm: Double) =
                Extrude("Outer wall", longArrayOf(Math.round(x0 * 1000), Math.round(y0 * 1000), Math.round(x1 * 1000), Math.round(y1 * 1000)), false, Math.round(zMm * 1000), 440, 200)
            val steps = listOf(LayerStart(0, 400, 200), ObjectStart("o"), line(100.0, 110.0, 120.0, 110.0, 5.0),
                line(94.0, 111.0, 95.0, 111.0, 0.4), line(125.0, 111.0, 126.0, 111.0, 0.4), ObjectEnd("o"))
            // as Job gives them: the object's, and its part's on tool 2
            val g = StringWriter().also {
                KlipperWriter(SliceSettings.of(s), s.foreignTemplateVars, "test", mapOf("o" to SliceSettings.of(s, Context(0))),
                    perObjectTool = mapOf(("o" to 1) to SliceSettings.of(s, Context(0, 1)))).write(PrintProgram(steps, emptyList()), it)
            }.toString()
            // the lowest the nozzle is while it moves sideways from (95, 111) to (125, 111)
            var x = Double.NaN; var z = Double.NaN; var on = false; var lowest = Double.POSITIVE_INFINITY
            val w = Regex("([XYZE])(-?[0-9.]+)")
            for (raw in g.lines()) {
                val c = raw.substringBefore(';').trim()
                if (!c.startsWith("G1 ")) continue
                val m = w.findAll(c).associate { it.groupValues[1] to it.groupValues[2].toDouble() }
                val nx = m["X"] ?: x; val nz = m["Z"] ?: z; val e = m["E"] ?: 0.0
                if (e > 0 && Math.abs(nx - 95.0) < 1e-3) on = true
                else if (on && e >= 0 && nx != x) { lowest = minOf(lowest, z, nz); if (Math.abs(nx - 125.0) < 1e-3) return lowest }
                x = nx; z = nz
            }
            error("no travel from x 95 to x 125")
        }
        val wide = low("1.4 mm"); val same = low("0.4 mm")
        val hop = SliceSettings.of(twoFilamentSetup()).zHopUm / 1000.0
        println("the travel's lowest: tool 2's bore 1.4 mm $wide, 0.4 mm $same (hop $hop)")
        wide shouldBe (5.0 + hop plusOrMinus 1e-6)
        same shouldBe (0.4 + hop plusOrMinus 1e-6)
    }

    // ---- two objects in one filament, with values of their own (per object)
    /** "tall" (the setup's object 0, 20 mm square, [tallMm] high) at x 40 and "short" (3 mm) at x 140, [extra] over the test setup. */
    fun oneFilament(order: ObjectOrder, vararg extra: Pair<String, Any>, tallMm: Float = 6f): Written {
        val setup = testSetup("hardware.machine.tm.gcode.start" to "G28\nM109 S{first_layer_nozzle_temperature}", "plan.mechanism.purge.tower.enabled" to false,
            "plan.mechanism.adhesion.prime.enabled" to false, *extra,
            models = listOf("tall", "short").map { ModelObject(it, listOf(it), listOf(1), "$it.3mf") })
        return write(setup, listOf("tall" to listOf(testBox(40f, 100f, 0f, 60f, 120f, tallMm)), "short" to listOf(testBox(140f, 100f, 0f, 160f, 120f, 3f))), order)
    }

    "the cooling dwell is each object's: the second object's own dwell waits; control: with the first object's (none), no wait" {
        val slow = arrayOf<Pair<String, Any>>("hardware.filament.test-pla.cooling.layer.time.min" to "60 s", "hardware.filament.test-pla.cooling.speed.min" to "100 mm/s", "plan.mechanism.cooling.dwell.enabled" to "false")
        fun dwells(g: String) = g.lineSequence().count { it.startsWith("; cooling dwell") }
        val own = oneFilament(ObjectOrder.TOGETHER, *slow, "plan.object.short.mechanism.cooling.dwell.enabled" to "true", tallMm = 3f).g
        val first = oneFilament(ObjectOrder.TOGETHER, *slow, tallMm = 3f).g
        println("cooling dwells: the second object's own ${dwells(own)}, the first object's ${dwells(first)}")
        (dwells(own) > 0) shouldBe true
        dwells(first) shouldBe 0
    }

    "the slow-down's style is each object's: the second object's hidden_first keeps its outer walls faster; control: the second given the first's (even), its outer walls slowed with the rest" {
        // slowed well below the melt cap's speed (which would hide a mild slow-down), within what the hidden lines can give
        val slow = arrayOf<Pair<String, Any>>("hardware.filament.test-pla.cooling.layer.time.min" to "60 s", "hardware.filament.test-pla.cooling.speed.min" to "5 mm/s",
            "plan.mechanism.cooling.slowdown.style" to "even")
        /** The slowest outer-wall feed (mm/s) of each object above its first layer. */
        fun outer(g: String): Map<String, Double> {
            val out = HashMap<String, Double>(); var feed = 0.0
            for (l in lines(g)) {
                if (l.text.startsWith("G1 F")) feed = l.text.removePrefix("G1 F").toDouble() / 60
                if (l.obj.isNotEmpty() && l.layer >= 1 && l.feature == "Outer wall" && extrudes(l)) out.merge(l.obj, feed, ::minOf)
            }
            return out
        }
        val own = outer(oneFilament(ObjectOrder.TOGETHER, *slow, "plan.object.short.mechanism.cooling.slowdown.style" to "hidden_first", tallMm = 3f).g)
        val first = outer(oneFilament(ObjectOrder.TOGETHER, *slow, tallMm = 3f).g)
        println("slowest outer-wall feeds: the second object's own style $own; the first object's $first")
        val shortKey = own.keys.single { it.startsWith("short") }; val tallKey = own.keys.single { it.startsWith("tall") }
        // the second object's outer walls kept faster by its own style than by the first object's; the first object unchanged
        (own.getValue(shortKey) > 2 * first.getValue(shortKey)) shouldBe true
        own.getValue(tallKey) shouldBe (first.getValue(tallKey) plusOrMinus 0.01)
    }

    "printed one at a time, the start template heats to the first line's temperature (the shorter object's, printed first); control: with the first object's own, its" {
        val heat = { w: Written -> w.g.lineSequence().first { it.startsWith("M109 S") } }
        val own = oneFilament(ObjectOrder.ONE_AT_A_TIME, "plan.object.short.mechanism.temperature.first_layer" to "225 C")
        val first = oneFilament(ObjectOrder.ONE_AT_A_TIME, "plan.object.short.mechanism.temperature.first_layer" to "215 C")
        val printsFirst = lines(own.g).first { extrudes(it) && it.obj.isNotEmpty() }.obj
        println("'$printsFirst' prints first (the setup's first: '${own.setup.objects[0].name}'); the start heats: ${heat(own)}; with the first object's: ${heat(first)}")
        printsFirst.startsWith("short") shouldBe true
        own.setup.objects[0].name shouldBe "tall"
        heat(own) shouldBe "M109 S225"
        heat(first) shouldBe "M109 S215"
    }

    "printed one at a time, the prime line is laid at the first-printed object's first-layer width (the shorter's); control: with the first object's width, that" {
        val prime = arrayOf<Pair<String, Any>>("plan.mechanism.adhesion.prime.enabled" to "true", "plan.mechanism.adhesion.prime.line" to "near")
        fun width(w: Written): String {
            val ls = lines(w.g)
            val at = ls.indexOfFirst { it.feature == "Prime line" && extrudes(it) }
            return ls.subList(0, at).last { it.text.startsWith("; LINE_WIDTH:") || it.text.startsWith(";WIDTH:") }.text.substringAfter(':').trim()
        }
        val own = oneFilament(ObjectOrder.ONE_AT_A_TIME, *prime, "plan.object.short.mechanism.adhesion.first_layer.line.width" to "0.7 mm")
        val first = oneFilament(ObjectOrder.ONE_AT_A_TIME, *prime)
        println("the prime line's width: the first-printed object's own ${width(own)}, the first object's ${width(first)}")
        width(own) shouldBe "0.7"
        width(first) shouldBe "0.5"
    }
})
