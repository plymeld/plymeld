package plymeld.check

import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.collections.shouldNotBeEmpty
import io.kotest.matchers.doubles.plusOrMinus
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.string.shouldNotContain
import plymeld.check.catalog.Slicing
import plymeld.core.calibrate.PlateInstructions
import plymeld.core.calibrate.SupportCheck
import plymeld.core.calibrate.SupportInstructions
import plymeld.core.calibrate.SupportPlate
import plymeld.core.calibrate.SupportReading
import plymeld.core.calibrate.SupportSpec
import plymeld.core.check.Expectations
import plymeld.core.check.GcodeCheck

/**
 * The support plate: identical supported pads, each at its own gap over its support and its own roof spacing, laid by the
 * slicer's planner and support generator; its read-back check can fail (each control below is caught, and so is a plate made
 * to another specification); the rule that reads the grades back.
 */
class SupportPlateTest : StringSpec({
    val setup = testSetup()
    val spec = SupportSpec.of(setup, listOf(1, 2, 3), listOf(null, 400L, 800L), null).at(40_000, 40_000)
    fun gcode(s: SupportSpec, vararg w: String) = SupportPlate(s, w.toSet()).gcode("test")
    val text = gcode(spec)
    // a second filament on a tool of its own, with its own temperature and flow (TEST VALUES), lays the roof alone
    val two = testSetup(*(Slicing.C5_TWO_TOOLS + listOf<Pair<String, Any>>(
        "hardware.filament.test-pla-2.temperature.print" to "231 C", "hardware.filament.test-pla-2.flow" to "90%",
        "plan.support.interface.filament.test-pla" to "test-pla-2")).toTypedArray())
    val twoSpec = SupportSpec.of(two, listOf(1, 2), listOf(null, 400L), null).at(40_000, 40_000)
    fun gcheck(t: String, st: plymeld.model.Setup) = GcodeCheck.check(t, Expectations.forSetup(st))

    /** The printing moves of the file: cell, end points (mm), z (mm), tool. */
    class M(val cell: String, val x0: Double, val y0: Double, val x1: Double, val y1: Double, val z: Double, val tool: Int)
    fun moves(t: String): List<M> {
        val out = ArrayList<M>(); var cell = ""; var x = 0.0; var y = 0.0; var z = 0.0; var tool = 0
        for (l in t.lines()) {
            if (l.startsWith("; CELL: ")) cell = l.removePrefix("; CELL: ")
            Regex("^T(\\d+)").find(l)?.let { tool = it.groupValues[1].toInt() }
            if (!l.startsWith("G1 ")) continue
            fun num(c: Char) = Regex("$c(-?[0-9.]+)").find(l)?.groupValues?.get(1)?.toDouble()
            val nx = num('X') ?: x; val ny = num('Y') ?: y; num('Z')?.let { z = it }
            if ((num('E') ?: 0.0) > 0 && (nx != x || ny != y)) out += M(cell, x, y, nx, ny, z, tool)
            x = nx; y = ny
        }
        return out
    }

    "the plate as generated passes its check and the g-code check" {
        SupportCheck.check(spec, text).shouldBeEmpty()
        gcheck(text, setup).shouldBeEmpty()
        spec.pads.map { spec.gapLabel(it) to spec.spacingLabel(it) } shouldBe
            listOf("=0", "=0.4", "=0.8").flatMap { s -> listOf("0.2", "0.4", "0.6").map { it to s } }
    }

    "independently of the check: the air over each pad's roof and the distance between its roof's lines are what its labels say" {
        val ms = moves(text)
        for ((k, want) in listOf(0 to (0.2 to 0.4 - 0.2 * (1 - Math.PI / 4)), 4 to (0.4 to 0.8), 8 to (0.6 to 1.2))) {
            val roof = ms.filter { it.cell == "pad ${k + 1} support interface" }; roof.shouldNotBeEmpty()
            val top = roof.maxOf { it.z }
            // the lowest layer over the support: the lowest layer the pad's lines above the roof are on, less one layer
            val over = ms.filter { it.cell.startsWith("pad ${k + 1} ") && "support" !in it.cell && it.y0 < roof.maxOf { r -> r.y1 } - 1 }.minOf { it.z }
            (over - 0.2 - top) shouldBe (want.first plusOrMinus 1e-6)
            val long = roof.filter { it.z == top && Math.hypot(it.x1 - it.x0, it.y1 - it.y0) > 8 }
            val vertical = Math.abs(long[0].x1 - long[0].x0) < 0.01
            val at = long.map { if (vertical) it.x0 else it.y0 }.sorted()
            at.zipWithNext { a, b -> b - a }.average() shouldBe (want.second plusOrMinus 0.01)
        }
    }

    "each control is caught" {
        for (c in listOf("gap", "spacing", "labels", "chamfer", "roofspeed", "roof", "firsttemp", "padwait"))
            io.kotest.assertions.withClue(c) { SupportCheck.check(spec, gcode(spec, c)).shouldNotBeEmpty() }
    }

    "a plate made to another specification fails: other gaps, other spacings, another layer height, another place" {
        fun other(s: SupportSpec) = SupportCheck.check(spec, gcode(s.at(40_000, 40_000)))
        other(SupportSpec.of(setup, listOf(2, 3, 4), listOf(null, 400L, 800L), null)).joinToString() shouldContain "its label says 0.2"
        other(SupportSpec.of(setup, listOf(1, 2, 3), listOf(null, 500L, 800L), null)).joinToString() shouldContain "0.4 mm between them"
        other(SupportSpec.of(testSetup("plan.technique.flat.layer.height" to "0.1 mm"), listOf(1, 2, 3), listOf(null, 400L, 800L), null)).shouldNotBeEmpty()
        SupportCheck.check(spec, gcode(spec.at(50_000, 40_000))).shouldNotBeEmpty()
    }

    "a second filament lays the roof by its own tool, at its own temperature and flow, purged into the tower; the part's tool laying it is caught" {
        val t = gcode(twoSpec)
        SupportCheck.check(twoSpec, t).shouldBeEmpty()
        gcheck(t, two).shouldBeEmpty()
        val ms = moves(t)
        ms.filter { "support interface" in it.cell }.map { it.tool }.toSet() shouldBe setOf(1)
        ms.filter { it.cell.startsWith("pad ") && "support interface" !in it.cell }.map { it.tool }.toSet() shouldBe setOf(0)
        ms.filter { it.cell == SupportPlate.TOWER }.map { it.tool }.toSet() shouldBe setOf(0, 1)
        t shouldContain "M109 S231 T1"
        SupportCheck.check(twoSpec, gcode(twoSpec, "rooffilament")).shouldNotBeEmpty()
    }

    "the same specification gives the same bytes" { gcode(SupportSpec.of(testSetup(), listOf(1, 2, 3), listOf(null, 400L, 800L), null).at(40_000, 40_000)) shouldBe text }

    "the defaults: three gaps in a row round the one a slice lays now, never under a layer; the roof touching, then one and two line widths apart" {
        val s = spec.part.settings   // 0.2 mm layers, a least gap of 0.2 mm: one layer now
        SupportSpec.defaultGaps(s) shouldBe listOf(1, 2, 3)
        SupportSpec.defaultGaps(SupportSpec.padSettings(testSetup("plan.technique.flat.layer.height" to "0.1 mm", "plan.support.gap.top.min" to "0.3 mm"))) shouldBe listOf(2, 3, 4)
        SupportSpec.defaultSpacings(s) shouldBe listOf(null, s.supportWidthUm, 2 * s.supportWidthUm)
    }

    "a specification that measures nothing is refused: no gap, no roof, gaps out of order" {
        shouldThrow<IllegalArgumentException> { SupportSpec.of(setup, listOf(0, 1), listOf(null), null) }.message!! shouldContain "at least one layer"
        shouldThrow<IllegalArgumentException> { SupportSpec.of(setup, listOf(2, 1), listOf(null), null) }
        shouldThrow<IllegalArgumentException> { SupportSpec.of(setup, listOf(1), listOf(400L, null), null) }
        shouldThrow<IllegalArgumentException> { SupportSpec.of(testSetup("plan.support.interface.top_layers" to 0L), listOf(1), listOf(null), null) }.message!! shouldContain "no roof"
    }

    "the rule: of the clean releases the best underside, then the smallest gap, then the closest roof; none clean, none chosen" {
        var k = 0
        fun pad(gap: Long, sp: Long?, r: String, u: String) = SupportReading(k++, gap, sp, r, u)
        fun chosen(vararg ps: SupportReading) = SupportReading.choose(ps.toList())?.let { it.gapUm to it.spacingUm }
        chosen(pad(200, null, "marginal", "good"), pad(400, null, "good", "good"), pad(600, null, "good", "good")) shouldBe (400L to null)
        chosen(pad(200, null, "bad", "good"), pad(400, 400, "good", "good"), pad(400, null, "good", "good")) shouldBe (400L to null)
        chosen(pad(200, 400, "good", "marginal"), pad(400, null, "good", "good")) shouldBe (400L to null)
        chosen(pad(200, 400, "good", "good"), pad(400, null, "good", "good")) shouldBe (200L to 400L)
        chosen(pad(200, 400, "good", "bad"), pad(400, null, "marginal", "good")) shouldBe (200L to 400L)
        chosen(pad(200, null, "marginal", "good"), pad(400, null, "bad", "good")) shouldBe null
    }

    "the page names every pad, both grades, and where the choice is saved; the plate's pictures" {
        val info = PlateInstructions.Info("test-pla", "test", 0, "test", "support.gcode", 60.0, "not set", 55, 50.0, 100.0, 0.8, plate = "pei")
        val dir = java.nio.file.Files.createTempDirectory("support-plate")
        SupportInstructions.write(dir.resolve("support.md"), twoSpec, SupportPlate(twoSpec), info)
        val md = java.nio.file.Files.readString(dir.resolve("support.md"))
        for (p in twoSpec.pads) md shouldContain "| ${p.index + 1} | ${SupportInstructions.describe(twoSpec, p)} |"
        md shouldContain "hardware.filament.test-pla.support.test-pla-2.gap.top.min"
        md shouldNotContain "null"
        SupportInstructions.picture(reviewRender("support_plate_page.png"), spec, SupportPlate(spec))
        val g = dir.resolve("support.gcode"); java.nio.file.Files.writeString(g, text)
        plymeld.check.plate.PlateRender.render(g, reviewRender("support_plate.png"), (spec.undersideUm - spec.layerUm) / 1000.0) {}   // the layer of the first gap's roofs
    }
})
