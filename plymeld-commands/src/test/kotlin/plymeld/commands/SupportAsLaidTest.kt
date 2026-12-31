package plymeld.commands

import io.kotest.assertions.throwables.shouldThrow
import io.kotest.assertions.withClue
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.collections.shouldNotBeEmpty
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.string.shouldNotContain
import plymeld.commands.TechniqueSamples.box
import plymeld.commands.TechniqueSamples.stl
import java.nio.file.Files

/**
 * Support beside the model as it is laid, not as it is outlined, and support where there is hardly room for it, from the
 * config to the g-code at 0.08 mm layers (Beyond, Supports.generated, IncrementalSlicer.supportReading):
 *
 *  - Fins 0.2 mm thin under a supported slab, each laid as one wider line: the pre-print check finds no support nearer than
 *    the gaps. (That the check finds such support is SupportClearanceCheckTest's.)
 *  - A waved face a layer or more higher than a supported one beside it: no support line within the side gap of a wave bead,
 *    round and hanging under its layer; control: the same wave lines half a millimeter nearer are found.
 *  - An object of two parts, support locked under both: no wave overhang in either part's share; control: without the region, both are waved.
 *  - A face 0.56 and 0.64 mm over a surface (support there needs 0.72): locked, refused with the room and what lays the face
 *    without the rule, by a region or a plan file's spot; with the switch on, or chosen by the search, nothing laid and the
 *    plan says so; under waves, those.
 *    Control: at 0.72 mm it is supported each way, on a body, and nothing of the kind is said.
 *  - A side leaning out close over a slope, with room between them for scraps of body alone: no support, chosen (and
 *    required, a cantilever), with the switch on, or locked (refused); control: further from the slope it is supported.
 */
class SupportAsLaidTest : StringSpec({
    val b = SupportRegionBench("support-as-laid")
    b.put("m.toml", b.machine)
    // the layers' heights left to the search, so that support is decided too
    b.put("search.toml", b.machine.lines().filter { "flat.heights" !in it }.joinToString("\n"))
    b.put("on.toml", "[plan]\nsupport.enabled = \"true\"\nfaces.under.technique = \"as_laid\"\n")
    b.put("onwave.toml", "[plan]\nsupport.enabled = \"true\"\n")
    val closer = "laid closer to the model"
    fun waves(n: String) = b.beads(n).filter { it.feature == "Wave overhang" }

    "support keeps its gaps from a fin laid wider than it is" {
        b.put("fin.stl", stl(box(-3.0, -3.0, 0.0, 3.0, 3.0, 5.0) + box(-10.0, -10.0, 5.0, 10.0, 10.0, 6.0) + box(4.5, -8.0, 4.84, 4.7, 8.0, 5.5) + box(-8.0, 4.5, 4.52, 8.0, 4.7, 5.5)))
        val said = b.slice("fin.gcode", "fin.stl", "m.toml", "on.toml")
        println(said.lines().filter { "ms ->" in it || "check: support" in it }.joinToString("\n"))
        said shouldNotContain closer
        b.beads("fin.gcode").filter { it.support }.shouldNotBeEmpty()
        // the fin is there, a line wider than its 0.2 mm
        b.beads("fin.gcode").filter { it.feature == "Outer wall" && it.z in 4.6..4.8 && Math.abs(it.y0 - 4.6) < 0.05 && it.w > 0.25 }.shouldNotBeEmpty()
    }

    "support keeps the side gap from a wave overhang's round beads beside it, hanging under their layer; control: the waves moved nearer" {
        val thick = 2 * Math.sqrt(0.16 / Math.PI)
        for (up in listOf(0.08, 0.16, 0.24)) withClue("the waved face $up mm higher") {
            b.put("ledges.stl", stl(box(-3.0, -3.0, 0.0, 3.0, 10.0, 7.0) + box(-10.0, -3.0, 5.0, -3.0, 3.0, 7.0) + box(-10.0, 3.0, 5.0 + up, -3.0, 10.0, 7.0)))
            b.put("ledges_r.toml", b.region("a", "-10.1 -3.1 4.5 mm", "-3 2.99 5.02 mm", "always", "ledges.stl"))
            val said = b.slice("ledges.gcode", "ledges.stl", "m.toml", "ledges_r.toml")
            val sup = b.beads("ledges.gcode").filter { it.support }; val wave = waves("ledges.gcode")
            sup.shouldNotBeEmpty(); wave.shouldNotBeEmpty()
            fun near(by: Double) = wave.sumOf { w -> val x = (w.x0 + w.x1) / 2; val y = (w.y0 + w.y1) / 2 - by
                if (sup.any { s -> s.z <= w.z + 1e-6 && s.z > w.z - thick + 0.005 && s.from(x, y) < 0.4 + s.w / 2 + thick / 2 - 0.02 }) w.length else 0.0 }
            println("SupportAsLaidTest ledges $up: %.1f mm of wave line, %.1f too near support; moved 0.5 mm nearer: %.1f".format(wave.sumOf { it.length }, near(0.0), near(0.5)))
            near(0.0) shouldBe 0.0
            if (up < 0.1) (near(0.5) > 1.0) shouldBe true
            said shouldNotContain closer
        }
    }

    "no wave overhang is laid over a face support holds up, in any part; control: without the support, both parts' are waved" {
        TechniqueSamples.threeMf(b.d.resolve("two.3mf"), "two", listOf(
            "post" to box(-3.0, -3.0, 0.0, 3.0, 3.0, 5.0) + box(-3.0, -10.0, 5.0, 10.0, 10.0, 7.0), "wing" to box(-10.0, -10.0, 5.0, -3.0, 10.0, 7.0)))
        b.put("parts.toml", "[plan.object.two.part.wing.layer.infill]\ndensity = \"30%\"\n")
        b.put("under.toml", "[plan.object.two.region.under]\nmin = \"-10 -10 4.5 mm\"\nmax = \"10 10 6 mm\"\nsupport = \"always\"\n")
        val said = b.slice("two.gcode", "two.3mf", "m.toml", "parts.toml", "under.toml")
        said shouldNotContain closer
        b.beads("two.gcode").filter { it.support }.shouldNotBeEmpty()
        waves("two.gcode").shouldBeEmpty()
        b.slice("two_free.gcode", "two.3mf", "m.toml", "parts.toml")
        waves("two_free.gcode").let { w -> w.any { it.x0 < -4 } shouldBe true; w.any { it.x0 > 4 } shouldBe true }
    }

    // a 20 mm plate 2 mm thick, a post, and a 12 mm slab [gap] over the plate; or a ledge off the post's one side
    fun low(gap: Double) = b.put("low.stl", b.tower(0.0 to 10.0, 2.0 to 10.0, 2.0 to 3.0, 2.0 + gap to 3.0, 2.0 + gap to 6.0, 5.0 to 6.0))
    fun ledge(gap: Double) = b.put("ledge.stl", stl(box(-10.0, -10.0, 0.0, 10.0, 10.0, 2.0) + box(-3.0, -3.0, 2.0, 3.0, 3.0, 5.0) + box(3.0, -3.0, 2.0 + gap, 8.0, 3.0, 5.0)))
    b.put("low_r.toml", b.region("low", "-6 -6 1.9 mm", "-3 6 4 mm", "always", "low.stl"))
    b.put("weigh.toml", "[plan]\nfaces.under.technique = \"as_laid\"\n[job.priorities]\nquality = \"1\"\nmeasure.unsupported_area = \"50\"\n")
    val needs = "support there needs 0.72 mm: 0.24 under it, one layer of body (0.08), 0.16 of interface, and 0.24 over it"

    "a face with no room for a body under its interface gets no support: refused where locked, else left out and said, with what lays it" {
        for (gap in listOf(0.56, 0.64)) withClue("$gap mm over the plate") {
            low(gap); ledge(gap)
            val face = "%.2f".format(java.util.Locale.ROOT, 2.0 + gap)
            val refused = shouldThrow<IllegalStateException> { b.slice("locked.gcode", "low.stl", "m.toml", "low_r.toml") }.message!!
            refused shouldContain "region 'low'"
            refused shouldContain "no support can be laid in it"
            refused shouldContain "lies $gap mm over the model, and $needs; without the rule, wave overhangs lay "
            Files.exists(b.d.resolve("locked.gcode")) shouldBe false

            val on = b.slice("on.gcode", "low.stl", "m.toml", "on.toml")
            on shouldContain "1 face(s) too low over the model for support get none: "
            on shouldContain "$needs; instead, 1"
            on shouldContain "is laid over the air as the object's own walls and lines, with nothing under it"
            on shouldNotContain "rest on nothing (no support"
            b.beads("on.gcode").filter { it.support }.shouldBeEmpty()

            // chosen by the search: a ledge off one side is held up whatever the weights
            val chosen = b.slice("chosen.gcode", "ledge.stl", "search.toml", "weigh.toml")
            println(chosen.lines().filter { "support" in it }.joinToString("\n") { it.take(900) })
            chosen shouldContain "no support can stand under overhang #1"
            chosen shouldContain "so none is laid there, though nothing but support can lay it (it was required, by the search's own rule, which yields where no support stands): the face at z"
            b.beads("chosen.gcode").filter { it.support }.shouldBeEmpty()

            // the same spot locked by a plan file is refused, by its name
            b.put("spot.toml", "[plan.object.\"ledge.stl\".support.spot.low]\nmin = \"13 7 $face mm\"\nmax = \"18 13 $face mm\"\n")
            val spot = shouldThrow<IllegalStateException> { b.slice("spot.gcode", "ledge.stl", "search.toml", "weigh.toml", "spot.toml") }.message!!
            spot shouldContain "the plan's support spot 'low'"
            spot shouldContain needs

            // the switch on and waves the technique: they lay it
            b.slice("waved.gcode", "low.stl", "m.toml", "onwave.toml")
            b.beads("waved.gcode").filter { it.support }.shouldBeEmpty()
            waves("waved.gcode").shouldNotBeEmpty()
        }
    }

    /**
     * A hill falling 0.08 mm in 0.13 mm to the right, and beside it a block whose side steps out 0.6 mm toward it at z 2.4 and leans out by 0.15 mm in 0.08 mm from there to
     * 4.16, [apart] mm from the hill at z 2.4: between them a valley narrowing slowly upward.
     */
    fun valley(apart: Double) = b.put("valley.stl", stl(b.sideways(listOf(-2.0 to 0.0, 13.9 to 0.0, 2.2 to 7.2, -2.0 to 7.2), 0.0, 5.0) +
        b.sideways(listOf(20.0 to 7.2, 6.7 + apart to 7.2, 6.7 + apart to 4.16, 10 + apart to 2.4, 10.6 + apart to 2.4, 10.6 + apart to 0.0, 20.0 to 0.0), 0.0, 5.0)))
    // a step the leaning side is past
    b.put("step.toml", "[hardware.filament.pla-generic]\noverhang.share = \"30%\"\n")
    b.put("valley_r.toml", b.region("lean", "7 -1 2.3 mm", "12 6 4.3 mm", "always", "valley.stl"))
    val part = "a body stands under less than half of the face at z "

    "a face close over a slope, with room for scraps of body alone, gets no support, one required among them; control: a wider valley" {
        valley(1.4)
        val chosen = b.slice("lean.gcode", "valley.stl", "search.toml", "weigh.toml", "step.toml")
        println(chosen.lines().filter { "support" in it }.joinToString("\n") { it.take(900) })
        chosen shouldContain "it was required, by the search's own rule, which yields where no support stands"
        chosen shouldContain part
        chosen shouldContain "is laid over the air as the object's own walls and lines, with nothing under it"
        b.beads("lean.gcode").filter { it.support }.shouldBeEmpty()
        b.slice("lean_on.gcode", "valley.stl", "m.toml", "on.toml", "step.toml").let { it shouldContain "1 face(s) support could stand under less than half of get none: "; it shouldContain part }
        b.beads("lean_on.gcode").filter { it.support }.shouldBeEmpty()
        shouldThrow<IllegalStateException> { b.slice("lean_locked.gcode", "valley.stl", "m.toml", "valley_r.toml", "step.toml") }.message!!.let {
            println(it.take(900)); it shouldContain "region 'lean'"; it shouldContain part; it shouldContain "under less than half of the face at these layers" }

        valley(2.4)
        b.slice("wide.gcode", "valley.stl", "search.toml", "weigh.toml", "step.toml") shouldNotContain "no support can stand"
        for (n in listOf("Support", "Support interface")) b.beads("wide.gcode").filter { it.feature == n }.shouldNotBeEmpty()
        b.slice("wide_locked.gcode", "valley.stl", "m.toml", "valley_r.toml", "step.toml")
        b.beads("wide_locked.gcode").filter { it.support }.shouldNotBeEmpty()
    }

    "control: with room for one layer of body the same faces are supported, each way" {
        low(0.72); ledge(0.72)
        for ((n, model, cf) in listOf(Triple("locked", "low.stl", "low_r.toml"), Triple("on", "low.stl", "on.toml"), Triple("chosen", "ledge.stl", "weigh.toml"))) withClue(n) {
            val said = b.slice("$n.gcode", model, if (n == "chosen") "search.toml" else "m.toml", cf)
            said shouldNotContain "too low over the model"
            said shouldNotContain "no support can stand"
            b.beads("$n.gcode").filter { it.feature == "Support" }.map { it.z }.distinct().size shouldBe 1
            b.beads("$n.gcode").filter { it.feature == "Support interface" }.map { it.z }.distinct().size shouldBe 2
        }
    }
})
