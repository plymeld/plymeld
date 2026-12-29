package plymeld.check

import io.kotest.assertions.withClue
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.shouldBe
import plymeld.core.Job
import plymeld.core.check.Expectations
import plymeld.core.check.GcodeCheck
import plymeld.core.check.ModelCheck
import plymeld.core.check.PlateCheck
import plymeld.core.decide.ObjectOrder
import plymeld.core.decide.Plan
import plymeld.core.decide.Pose
import plymeld.model.Entity
import plymeld.model.ObjectSetup
import plymeld.model.PartSetup
import plymeld.model.Setup
import plymeld.model.Values
import plymeld.model.withObjectSetups
import plymeld.predict.TimeEstimator

/**
 * How the nozzle gets onto a scarf seam's ramp, whose first point lies below its layer's top: never by a move of Z alone after
 * the head is over that point with pressure in it. Read from the sliced g-code of two boxes printed together (20 mm square,
 * 3 mm tall, every loop scarfed from a quarter of the 0.2 mm layer), the moves between the line before a ramp and its first step:
 *  - two walls, the outer after the inner: a travel too short to retract, which ends at the ramp's start height, in one move;
 *  - one wall, reached by a retracted, lifted travel: with the restore a line inside the seam (retract.return.inside), down to
 *    the layer's top there, restored, and onto the ramp's start in one move, down to its height; with the restore on the start,
 *    one move down from the lift to the ramp's start height, then the restore;
 *  - retracted with no lift: the travel stays at the layer's top (it crosses what the layer has laid), then goes down;
 *  - in every dialect, and on a tool changer with two filaments.
 * The start's height is worked out from the layer's marker and the start's share as set, not read from the writer. Each file
 * passes the pre-print check and comes out the same twice. Controls: the same files with each such move written as the travel
 * and then a move of Z alone, which the reading must find on every ramp, and which the time prediction puts longer; the travel
 * going lower than the ramp's start, which the pre-print check refuses; no scarf seams, no ramps.
 */
class ScarfStartTest : StringSpec({
    val layerMm = 0.2; val startShare = 0.25
    val oneWall = "plan.layer.walls.thickness" to "0.42 mm"
    val onStart = "hardware.filament.test-pla.retract.return.inside" to false

    class Written(val g: String, val plan: Plan, val setup: Setup)
    /** Two boxes 30 mm apart, [extra] over the test setup; [twoTools]: a second part beside each on tool 2 of a tool changer. */
    fun write(vararg extra: Pair<String, Any>, twoTools: Boolean = false): Written {
        val names = listOf("o0", "o1")
        val changer = if (!twoTools) emptyArray() else arrayOf<Pair<String, Any>>("hardware.machine.tm.model" to "flashforge-c5",
            "hardware.machine.tm.build.x" to "256 mm", "hardware.machine.tm.build.y" to "256 mm", "hardware.machine.tm.firmware.exclude_object" to false,
            "hardware.tool.t2.machine" to "tm", "hardware.tool.t2.index" to 2L, "hardware.tool.t2.bore" to "0.4 mm",
            "hardware.tool.t2.layer.height.min" to "0.08 mm", "hardware.tool.t2.layer.height.max" to "0.28 mm",
            "hardware.machine.tm.loadout.tool.t2.filament" to "test-pla-2",
            "plan.mechanism.purge.tower.x" to "165 mm", "plan.mechanism.purge.tower.y" to "150 mm")
        val parts = if (twoTools) listOf("A", "B") else listOf("A")
        val base = testSetup(*changer,
            // the start heats the first tool, as the pre-print check requires before its first line
            "hardware.machine.tm.gcode.start" to "M83\nT{initial_tool}\nM109 S{first_layer_nozzle_temperature} T{initial_tool}",
            "plan.technique.scarf_seam.enabled" to true, "plan.technique.scarf_seam.where" to "all", "plan.technique.scarf_seam.start" to "25%", *extra,
            models = names.map { plymeld.config.ModelObject(it, parts, parts.indices.map { k -> k + 1 }, "$it.3mf") })
        val setup = if (!twoTools) base else base.withObjectSetups(names.mapIndexed { k, name ->
            ObjectSetup(name, base.objects[k].intent, "spool 1", Values(Entity.INTENT, "object overrides"), listOf(
                PartSetup("A", "spool 1", Values(Entity.INTENT, "A")), PartSetup("B", "spool 2", Values(Entity.INTENT, "B")))) })
        val objs = names.mapIndexed { k, name -> val x = 40f + 50f * k
            name to listOf(testBox(x, 100f, 0f, x + 20f, 120f, 3f)) + (if (twoTools) listOf(testBox(x + 20f, 100f, 0f, x + 30f, 120f, 3f)) else emptyList()) }
        val plan = Plan.makeFor(objs, setup, Plan.Companion.Overrides(pose = Pose.asGiven(), order = ObjectOrder.TOGETHER))
        return Written(java.io.StringWriter().also { Job(plan.layout, setup, "test").write(it) }.toString(), plan, setup)
    }
    /** The pre-print check as `slice` runs it on a plate printed together. */
    fun prePrint(w: Written, g: String = w.g): List<String> {
        val plate = PlateCheck.together(g, w.plan.layout.placed.map { PlateCheck.Obj(it.name, it.parts, null) }, w.plan.parts.minOf { it.bounds()[2] }, null, null)
        return plate.problems + GcodeCheck.check(plate.text, Expectations.forSetup(w.setup, ModelCheck.Surfaces(plate.surfaces)::at))
    }

    /** A move that lays no line, by its line in the file: whether it goes sideways, whether Z changes, its filament, and Z after it. */
    class Step(val at: Int, val xy: Boolean, val dz: Boolean, val e: Double, val z: Double)
    /** The moves between the line before a ramp and the ramp's first step; [layerZ]: the ramp's layer. */
    class Approach(val steps: List<Step>, val layerZ: Double) {
        val retracted get() = steps.any { it.e < 0 }
        val restore get() = steps.indexOfFirst { it.e > 0 }
        /** The moves of Z alone after the head's last sideways move, over the ramp's first point. */
        val overStart get() = steps.drop(steps.indexOfLast { it.xy } + 1).filter { it.dz }
    }
    /** Every ramp's approach in [g]: an outer wall's line rising from under its layer's top, after a move that lays nothing. */
    fun approaches(g: String): List<Approach> {
        val out = ArrayList<Approach>(); var steps = ArrayList<Step>()
        var x = Double.NaN; var y = Double.NaN; var z = Double.NaN; var lz = Double.NaN; var feature = ""
        for ((i, raw) in g.lines().withIndex()) {
            val l = raw.trim()
            when {
                l.startsWith(";Z:") || l.startsWith("; Z_HEIGHT:") -> lz = l.substringAfter(':').trim().toDouble()
                l.startsWith(";TYPE:") || l.startsWith("; FEATURE:") -> feature = l.substringAfter(':').trim()
            }
            val ws = l.substringBefore(';').trim().split(Regex("\\s+"))
            if (ws[0] !in setOf("G0", "G1", "G2", "G3")) continue
            // an arc ends at its X and Y like a line: only the ends matter here
            fun num(ch: Char) = ws.drop(1).firstOrNull { it[0] == ch }?.substring(1)?.toDouble()
            val nx = num('X') ?: x; val ny = num('Y') ?: y; val nz = num('Z') ?: z; val e = num('E') ?: 0.0
            val xy = nx != x || ny != y
            if (xy && e > 0) {
                if (steps.isNotEmpty() && feature == "Outer wall" && z < lz - 1e-6 && nz > z) out += Approach(steps, lz)
                steps = ArrayList()
            } else if (xy || nz != z || e != 0.0) steps += Step(i, xy, nz != z, e, nz)
            x = nx; y = ny; z = nz
        }
        return out
    }
    /** The ramp's lowest height on [a]'s layer, from the layer's height and the start's share as set. */
    fun startZ(a: Approach) = a.layerZ - layerMm * (1 - startShare)
    fun near(a: Double, b: Double) = Math.abs(a - b) < 0.0011
    /** What is wrong with [a]: the head standing over the ramp's first point for a change of Z with pressure in the nozzle, or not at the start's height. */
    fun wrong(a: Approach): String? {
        val at = "line ${a.steps.last().at + 1}"
        if (!near(a.steps.last { it.xy || it.dz }.z, startZ(a))) return "$at: the ramp starts at Z${a.steps.last().z}, not ${startZ(a)}"
        if (!a.retracted && a.steps.any { it.dz && !it.xy }) return "$at: unretracted, a move of Z alone before the ramp"
        if (a.retracted && a.steps.drop(a.restore + 1).any { it.dz && !it.xy }) return "$at: a move of Z alone after the restore"
        if (a.overStart.size > 1) return "$at: ${a.overStart.size} moves of Z alone over the ramp's first point"
        return null
    }
    /** [g] with every move onto a ramp that goes sideways and down in one written as two: sideways, then Z alone. */
    fun apart(g: String): String {
        val lines = g.lines().toMutableList()
        for (a in approaches(g)) { val s = a.steps.last { it.xy }
            if (!s.dz) continue
            val words = lines[s.at].split(' ')
            lines[s.at] = words.filterNot { it.startsWith("Z") }.joinToString(" ") + "\nG1 " + words.first { it.startsWith("Z") } }
        return lines.joinToString("\n")
    }
    fun clean(name: String, w: Written, atLeast: Int, retracted: Boolean): List<Approach> {
        val a = approaches(w.g)
        println("$name: ${a.size} ramps, ${a.count { it.retracted }} after a retraction; e.g. ${w.g.lines().subList(a.last().steps.first().at, a.last().steps.last().at + 2)}")
        withClue("$name: ramps") { (a.size >= atLeast) shouldBe true }
        a.all { it.retracted == retracted } shouldBe true
        withClue(name) { a.mapNotNull(::wrong).shouldBeEmpty() }
        withClue("$name, the pre-print check") { prePrint(w).shouldBeEmpty() }
        return a
    }

    "after an inner wall: the travel onto the ramp goes down in the same move, in every dialect; controls: sideways then Z alone is found on every ramp and predicted longer, lower than the start is refused, no scarf seams have no ramps" {
        for (dialect in listOf("qidi", "flashforge", "klipper")) {
            val w = write("hardware.machine.tm.firmware.dialect" to dialect)
            val a = clean(dialect, w, atLeast = 28, retracted = false)
            a.all { it.steps.size == 1 && it.steps[0].xy && it.steps[0].dz } shouldBe true
            val two = apart(w.g)
            approaches(two).let { b -> b.size shouldBe a.size; b.all { wrong(it) != null } shouldBe true }
            fun seconds(g: String) = TimeEstimator(500.0, 10000.0, 20.0, 500.0, 5.0).estimate(g.reader().buffered()).totalS
            println("$dialect: predicted ${seconds(w.g)} s; sideways, then Z alone: ${seconds(two)} s")
            (seconds(w.g) < seconds(two)) shouldBe true
            // the travel 0.05 mm lower than the ramp's start: on the layer below
            val s = a[a.size / 2].steps.last()
            val low = w.g.lines().toMutableList().also { it[s.at] = it[s.at].replace(Regex(" Z[0-9.]+"), " Z" + plymeld.gcode.Num.trimmed(s.z - layerMm * startShare, 3)) }
            prePrint(w, low.joinToString("\n")).any { "below the layer being printed" in it } shouldBe true
        }
        approaches(write("plan.technique.scarf_seam.enabled" to false).g).shouldBeEmpty()
    }

    "after a retracted, lifted travel: restored inside the seam, then onto the ramp's start and down in one move; restored on it, one move down from the lift; control: Z alone after the restore is found" {
        val inside = write(oneWall)
        for (a in clean("restored inside", inside, atLeast = 28, retracted = true)) {
            // down to the layer's top a line inside, the restore there, then the one move
            near(a.steps[a.restore].z, a.layerZ) shouldBe true
            a.steps.drop(a.restore + 1).let { it.size == 1 && it[0].xy && it[0].dz } shouldBe true
            (a.steps.maxOf { it.z } > a.layerZ + 0.01) shouldBe true          // lifted on the way
        }
        approaches(apart(inside.g)).let { b -> (b.size >= 28 && b.all { wrong(it) != null }) shouldBe true }
        for (a in clean("restored on the start", write(oneWall, onStart), atLeast = 28, retracted = true)) {
            a.overStart.size shouldBe 1
            near(a.steps[a.restore].z, startZ(a)) shouldBe true
        }
    }

    "retracted with no lift: the travel stays at the layer's top, then goes down to the ramp" {
        val a = approaches(write(oneWall, onStart, "hardware.filament.test-pla.retract.z_hop" to "0 mm").g).filter { it.steps.none { s -> s.z > it.layerZ + 1e-6 } }
        (a.size >= 14) shouldBe true
        a.all { it.retracted && near(it.steps.last { s -> s.xy }.z, it.layerZ) && it.overStart.size == 1 } shouldBe true
    }

    "on a tool changer with two filaments: after an inner wall, and after a retracted travel" {
        clean("two tools", write(twoTools = true), atLeast = 28, retracted = false)
        clean("two tools, one wall", write(oneWall, twoTools = true), atLeast = 28, retracted = true)
    }

    "the same input gives the same g-code" { (write(oneWall).g == write(oneWall).g) shouldBe true }
})
