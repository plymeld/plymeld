package plymeld.check

import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.shouldBe
import plymeld.core.IncrementalSlicer
import plymeld.mesh.StlReader
import java.io.StringWriter

/**
 * Incremental re-slicing: after a settings change, only the stages that read the changed setting re-run, and
 * the result is byte-identical to slicing from scratch with the new settings (the guard
 * against a stage reading a setting it did not declare in its key). On the hole block (4 mm tall, a 12 mm hole).
 * The in-island retraction is locked, so its decision (which re-measures every slice) does not run.
 */
class IncrementalTest : StringSpec({
    val soup by lazy { StlReader.read(testModelsDir().resolve("holeblock.stl")) }
    val locked = "plan.mechanism.motion.no_retract_in_island" to true

    fun setup(vararg change: Pair<String, Any>) = testSetup(locked, *change)
    fun fresh(vararg change: Pair<String, Any>): String = StringWriter().also { IncrementalSlicer(listOf(soup), "test").slice(setup(*change), it) }.toString()

    val cases = listOf(
        Triple("plan.mechanism.motion.visible.speed", "120 mm/s", listOf("gcode")),
        Triple("plan.mechanism.motion.inner_walls.speed", "120 mm/s", listOf("gcode")),
        Triple("plan.mechanism.motion.inner_walls.acceleration", "2500 mm/s2", listOf("gcode")),
        // regions too: 100 % density turns sparse into solid there (and the infill's minimum area reads the sparse
        // pieces); the regions stage once ignored the density, so a change to or from 100 % could reuse stale regions
        Triple("plan.layer.infill.density", "35%", listOf("regions", "paths", "gcode")),
        Triple("plan.layer.top.thickness", "1 mm", listOf("regions", "paths", "gcode")),
        Triple("plan.layer.walls.thickness", "1.32 mm", listOf("walls", "regions", "paths", "gcode")),
        Triple("plan.technique.flat.layer.height", "0.16 mm", listOf("slice", "walls", "regions", "paths", "gcode")),
        // the caps by a line's length are the writer's: the paths are not planned again
        Triple("plan.mechanism.motion.steady.share", "50%", listOf("gcode")),
    )

    for ((key, value, expected) in cases) {
        "changing $key re-runs exactly $expected, and matches a from-scratch slice" {
            val inc = IncrementalSlicer(listOf(soup), "test")
            val first = StringWriter()
            inc.slice(setup(), first) shouldBe listOf("slice", "walls", "regions", "paths", "gcode")
            val out = StringWriter()
            val t0 = System.nanoTime()
            val ran = inc.slice(setup(key to value), out)
            val ms = (System.nanoTime() - t0) / 1e6
            println("incremental ($key=$value): ran $ran in ${"%.0f".format(ms)} ms")
            ran shouldBe expected
            (out.toString() == fresh(key to value)) shouldBe true
            (out.toString() == first.toString()) shouldBe false   // control: the change had an effect
        }
    }

    "with short walls on, changing plan.mechanism.motion.short_walls.full_length re-runs only the g-code writer, and matches a from-scratch slice" {
        // the block's hole loop (about 37 mm) is under 40 mm, its outer loop (about 118 mm) under 200 mm: the change slows it
        val short = arrayOf<Pair<String, Any>>("plan.mechanism.motion.short_walls.length" to "40 mm", "plan.mechanism.motion.short_walls.speed" to "20 mm/s")
        val inc = IncrementalSlicer(listOf(soup), "test")
        val first = StringWriter()
        inc.slice(setup(*short), first) shouldBe listOf("slice", "walls", "regions", "paths", "gcode")
        val out = StringWriter()
        val full = "plan.mechanism.motion.short_walls.full_length" to "200 mm"
        inc.slice(setup(*short, full), out) shouldBe listOf("gcode")
        (out.toString() == fresh(*short, full)) shouldBe true
        (out.toString() == first.toString()) shouldBe false   // control: the change had an effect
    }

    "with scarf seams on, changing plan.technique.scarf_seam.step re-runs the paths and the g-code, and matches a from-scratch slice" {
        // the ramp's steps are the path's (once missing from the paths' key, so a change to the step reused the old steps)
        val scarfed = "plan.technique.scarf_seam.enabled" to true; val step = "plan.technique.scarf_seam.step" to "0.5 mm"
        val inc = IncrementalSlicer(listOf(soup), "test")
        val first = StringWriter()
        inc.slice(setup(scarfed), first) shouldBe listOf("slice", "walls", "regions", "paths", "gcode")
        val out = StringWriter()
        inc.slice(setup(scarfed, step), out) shouldBe listOf("paths", "gcode")
        (out.toString() == fresh(scarfed, step)) shouldBe true
        (out.toString() == first.toString()) shouldBe false   // control: the change had an effect
    }

    // a slab on a post on a block: the support under the slab stands on the block
    for ((key, value) in listOf("plan.support.gap.bottom.min" to "0.6 mm", "plan.support.gap.bottom.value" to "0.6 mm")) {
        "with support standing on the model, changing $key re-runs the paths and the g-code, and matches a from-scratch slice" {
            val model = listOf(testBox(0f, 0f, 0f, 20f, 20f, 2f), testBox(8f, 8f, 2f, 12f, 12f, 6f), testBox(2f, 2f, 6f, 18f, 18f, 7f))
            val soup = plymeld.mesh.TriangleSoup(model.map { it.coords }.reduce { a, b -> a + b }, model.sumOf { it.count })
            fun of(vararg change: Pair<String, Any>) = setup("plan.support.enabled" to true, *change)
            val inc = IncrementalSlicer(listOf(soup), "test")
            val first = StringWriter()
            inc.slice(of(), first) shouldBe listOf("slice", "walls", "regions", "paths", "gcode")
            val out = StringWriter()
            inc.slice(of(key to value), out) shouldBe listOf("paths", "gcode")
            (out.toString() == StringWriter().also { IncrementalSlicer(listOf(soup), "test").slice(of(key to value), it) }.toString()) shouldBe true
            // control: the change had an effect, on the moves themselves
            fun moves(w: StringWriter) = w.toString().lines().filter { it.startsWith("G1 ") }
            (moves(out) == moves(first)) shouldBe false
        }
    }

    "no change at all re-runs only the g-code writer" {
        val inc = IncrementalSlicer(listOf(soup), "test")
        inc.slice(setup(), StringWriter())
        inc.slice(setup(), StringWriter()) shouldBe listOf("gcode")
    }

    "with the retraction decided, not locked, the decision runs again on every slice (control for the lock above)" {
        val inc = IncrementalSlicer(listOf(soup), "test")
        inc.slice(testSetup(), StringWriter())
        inc.slice(testSetup(), StringWriter()) shouldBe listOf("retraction", "gcode")
    }

    "a locked retraction is decided without planning the layers: a plan file's slice plans them once" {
        val inc = IncrementalSlicer(listOf(soup), "test")
        val d = plymeld.core.decide.ObjectDecisions.retraction(setup(), inc)!!
        d.overridden shouldBe true
        d.value shouldBe true
        // nothing was planned for it: the slice cuts the model itself
        inc.slice(setup(), StringWriter()) shouldBe listOf("slice", "walls", "regions", "paths", "gcode")
        // control: unlocked, the decision plans the layers, so the slice that follows finds them made
        val weighed = IncrementalSlicer(listOf(soup), "test")
        plymeld.core.decide.ObjectDecisions.retraction(testSetup(), weighed)!!.overridden shouldBe false
        weighed.slice(testSetup(), StringWriter()) shouldBe listOf("retraction", "gcode")
    }
})
