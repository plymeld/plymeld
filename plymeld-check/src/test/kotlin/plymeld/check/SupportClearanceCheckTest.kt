package plymeld.check

import io.kotest.assertions.withClue
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.doubles.plusOrMinus
import io.kotest.matchers.doubles.shouldBeGreaterThan
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import plymeld.core.SupportStanding
import plymeld.core.Supports
import plymeld.core.check.ModelCheck
import plymeld.core.check.SupportStandingCheck
import plymeld.geom.Booleans
import plymeld.geom.Offset
import plymeld.geom.Polygon
import java.util.Locale

/**
 * How near support is laid to the model: the generator's rule (Supports.Clearance), and the pre-print check's
 * support-clearance rule (ModelCheck, SupportClearanceCheck), which reads it from the g-code's lines.
 *
 * The generator, on stacks of outlines by hand (a slope, stairs, a foot flaring out under them, a slope in layers of unlike heights),
 * every line of a layer's support grown by half a line: clear of the model on every layer over it nearer than the top gap, of
 * the model on its own layer by the side gap, and of the model under it nearer than the bottom gap. Control: a roof whose
 * lines run to the edge of the area the side gap leaves, on the layers counted at one height, is found on each count.
 *
 * The check, on hand-written lines 0.4 mm wide beside, under, and over a wall's: found where they are closer than the
 * gaps, with how much and the nearest; controls: at the gaps nothing is said; with a gap of 0 that side is not judged; the
 * outline's own allowance (the slicing tolerance) is no finding. Reported, not refused.
 */
class SupportClearanceCheckTest : StringSpec({
    fun u(v: Double) = Math.round(v * 1000)
    fun sq(x0: Double, y0: Double, x1: Double, y1: Double) = Polygon(longArrayOf(u(x0), u(y0), u(x1), u(y0), u(x1), u(y1), u(x0), u(y1)))
    fun area(set: List<Polygon>) = if (set.isEmpty()) 0.0 else Booleans.unionPositive(set).sumOf { it.signedAreaMm2() }
    val w = 400L; val side = 400L; val gap = 200L

    /** A stack: each layer's thickness (µm) and how far the model reaches in x (mm) from its middle, at a layer's middle height (mm). */
    class Stack(val name: String, val h: LongArray, half: (Double) -> Double) {
        val tops = LongArray(h.size).also { var z = 0L; for (j in h.indices) { z += h[j]; it[j] = z } }
        val model = List(h.size) { j -> val x = half((tops[j] - h[j] / 2) / 1000.0); listOf(sq(-x, -x, x, x)) }
    }
    val slope = { z: Double -> 3.0 + 3.9 * (z - 2.5).coerceIn(0.0, 2.0) }
    val stairs = { z: Double -> 3.0 + 0.5 * Math.floor((z - 2.5).coerceIn(0.0, 2.0) / 0.16) }
    val stacks = listOf(
        Stack("slope, 0.08 mm layers", LongArray(70) { 80 }, slope),
        Stack("stairs, 0.08 mm layers", LongArray(70) { 80 }, stairs),
        Stack("stairs over a flaring foot, 0.08 mm layers", LongArray(70) { 80 }) { z -> if (z < 1.0) 9.0 - 4 * z else stairs(z) },
        Stack("slope, layers of 0.08 to 0.28 mm", LongArray(40) { longArrayOf(80, 120, 280, 200, 100)[it % 5] }, slope),
    )
    /** How much of what [lines] lays on layer [j], every line [w] wide, lies too near [s]' model: over it, beside it, under it (mm²). */
    fun near(s: Stack, j: Int, lines: List<Polygon>): List<Double> {
        val beads = if (lines.isEmpty()) return listOf(0.0, 0.0, 0.0) else Offset.offset(lines, w / 2 - 2, Offset.Join.ROUND)
        fun on(ks: List<Int>) = ks.flatMap { s.model[it] }.let { if (it.isEmpty()) 0.0 else area(Booleans.intersection(beads, Booleans.unionPositive(it))) }
        return listOf(on((j + 1 until s.h.size).filter { s.tops[it - 1] - s.tops[j] < gap }),
            area(Booleans.intersection(beads, Offset.offset(s.model[j], side, Offset.Join.ROUND))),
            on((0 until j).filter { s.tops[j - 1] - s.tops[it] < gap }))
    }

    "the generator keeps every line clear of the model over, beside, and under it; control: a roof laid to the edge of its area is found" {
        for (s in stacks) withClue(s.name) {
            val p = Supports.Params(overhangStepUm = 200, xyGapUm = side, topGapUm = gap, interfaceTopLayers = 2, interfaceBottomLayers = 1,
                onPlateOnly = false, lineWidthUm = w, minWidthUm = 2 * w, grid = Supports.Grid(0.0, 2400), bottomGapUm = gap)
            val gen = Supports.clearAboveModel(Supports.generate(s.model, s.h, p, s.tops), s.model, s.tops, p)
            val got = gen.indices.map { j -> near(s, j, gen[j].let { it.walls + it.interfaceTop + it.interfaceBottom }.let { if (it.isEmpty()) it else Booleans.unionPositive(it) }) }
            for (i in 0..2) got.sumOf { it[i] } shouldBe (0.0 plusOrMinus 1e-3)
            // the roof is there, and stands
            val reading = SupportStanding.read(gen, s.model, s.tops, SupportStanding.Params(200, side, w, 2000, gap))
            println("${s.name}: top interface %.1f mm2, %.1f %% of it unheld".format(Locale.ROOT, gen.sumOf { area(it.interfaceTop) }, 100 * SupportStanding.interfaceUnheldShare(gen, reading)))
            gen.sumOf { area(it.interfaceTop) } shouldBeGreaterThan 20.0

            // control: under each layer's own strip, the gap counted in layers of the first's thickness, less the side gap, its lines to its edge
            val layers = ((gap + s.h[0] - 1) / s.h[0]).toInt()
            val old = gen.indices.map { j -> val k = j + 1 + layers
                near(s, j, if (k >= s.h.size) emptyList() else Booleans.difference(Booleans.difference(s.model[k], s.model[k - 1]), Offset.offset(s.model[j], side))) }
            old.sumOf { it[0] } shouldBeGreaterThan 1.0
        }
        // and beside: a line along the edge of the area the side gap leaves reaches half a line into the gap
        val s = stacks[1]
        near(s, 30, Booleans.difference(listOf(sq(-9.0, -9.0, 9.0, 9.0)), Offset.offset(s.model[30], side)))[1] shouldBeGreaterThan 1.0
    }

    "the gaps are counted on the layers as they are: the empty layers over a roof reach the gap, one fewer would not" {
        val tops = longArrayOf(80, 200, 480, 680, 780, 860, 980)
        // from layer 1's top (0.2): 0.28 mm of one layer; from layer 3's (0.68): 0.1, 0.18, 0.3 mm of three
        Supports.overRoof(tops, 1, 200) shouldBe 3
        Supports.overRoof(tops, 3, 200) shouldBe 7
        Supports.overRoof(tops, 3, 180) shouldBe 6
        Supports.roofUnder(tops, 3, 200) shouldBe 1
        Supports.roofUnder(tops, 6, 180) shouldBe 3
        Supports.roofUnder(tops, 1, 200) shouldBe -1
        // support laid touching: the next layer
        Supports.overRoof(tops, 3, 0) shouldBe 4
        Supports.roofUnder(tops, 4, 0) shouldBe 3
        // layers fitted to a surface, a micrometer thin, are the gap; ten thin are not
        val g = Supports.Gap(null, 200)
        (g.keptUm(200) <= 199) shouldBe true
        (g.keptUm(200) > 190) shouldBe true
        Supports.Gap(0, 200).keptUm(200) shouldBe 0L
        Supports.Gap(null, 0).keptUm(200) shouldBe 1L
    }

    // the check, on hand-written lines
    val post = testBox(100f, 100f, 0f, 104f, 104f, 2f)
    val reach = SupportStandingCheck.Reach(stepMm = 0.14, bridgeMm = 2.0, sideGapMm = 0.4, bottomGapMm = 0.2, topGapMm = 0.2)
    fun f(v: Double) = String.format(Locale.ROOT, "%.3f", v)
    /** A run along y (101 to 103) at [x], laid with E per mm for a 0.4 mm line on 0.08 mm. */
    fun line(feature: String, x: Double) =
        "G1 E-0.8 F2400\nG1 X${f(x)} Y101 F18000\nG1 E0.8 F2400\n; FEATURE: $feature\n; LINE_WIDTH: 0.4\nG1 F3000\nG1 X${f(x)} Y103 E0.0256\n"
    fun layer(z: Double, body: String) = "; CHANGE_LAYER\n; Z_HEIGHT: ${f(z)}\n; LAYER_HEIGHT: 0.08\nG1 Z${f(z)} F600\n$body"
    fun file(vararg layers: String) = "M83\nG28\nM109 S210\n" + layers.joinToString("") + "G1 E-0.8 F2400\nG1 Z5 F600\nM104 S0\n"
    fun check(text: String, r: SupportStandingCheck.Reach? = reach, tolMm: Double = 0.0) = ModelCheck.checkAll(text, listOf(post), 0.0, supportReach = r, slicingTolMm = tolMm)
    fun said(r: ModelCheck.Result) = r.said.filter { it.startsWith("support: laid closer") }
    /** Support on the layer at 0.08 mm at x 102, and the model's line at [x] on the layer [empty] empty layers over it. */
    fun over(empty: Int, x: Double = 102.0) = file(layer(0.08, line("Support interface", 102.0)), layer(0.08 * (empty + 2), line("Outer wall", x)))

    "a model's line over support nearer than the top gap is found, whatever part of the bead it covers; controls: three empty layers, none over it, a gap of 0" {
        val two = check(over(2))
        two.clearance.shouldNotBeNull().let { it.over.shortMm shouldBe (2.0 plusOrMinus 1e-6); it.over.nearestMm shouldBe (0.16 plusOrMinus 1e-6)
            it.beside.shortMm shouldBe 0.0; it.under.shortMm shouldBe 0.0; it.supportMm shouldBe (2.0 plusOrMinus 1e-6) }
        said(two).single() shouldContain "of its 2.0 mm of lines, 2.0 mm with less than 0.200 mm of empty layers between it and the model over it (on 1 layer(s); the nearest 0.160 mm, at 102.00, "
        two.problems.filter { "support" in it }.shouldBeEmpty()
        // half a line over: a strip of the bead 0.2 mm wide lies under it
        check(over(2, 102.2)).clearance.shouldNotBeNull().over.shortMm shouldBe (2.0 plusOrMinus 1e-6)
        said(check(over(3))).shouldBeEmpty()
        said(check(over(2, 102.4))).shouldBeEmpty()
        said(check(over(2), SupportStandingCheck.Reach(0.14, 2.0, 0.4, 0.2, 0.0))).shouldBeEmpty()
        check(over(2), null).clearance.shouldBeNull()
    }

    "support beside the model nearer than the side gap, edge to edge, is found; controls: at the gap, and within the slicing tolerance of it" {
        fun beside(edge: Double) = file(layer(0.08, line("Outer wall", 102.0) + line("Support", 102.4 + edge)))
        val near = check(beside(0.2))
        near.clearance.shouldNotBeNull().beside.let { it.shortMm shouldBe (2.0 plusOrMinus 1e-6); it.nearestMm shouldBe (0.2 plusOrMinus 1e-3) }
        said(near).single() shouldContain "2.0 mm less than 0.400 mm beside the model, edge to edge (on 1 layer(s); the nearest 0.200 mm"
        said(check(beside(0.4))).shouldBeEmpty()
        said(check(beside(0.39))).size shouldBe 1
        said(check(beside(0.39), tolMm = 0.0125)).shouldBeEmpty()
        // on another layer it is not beside it
        said(check(file(layer(0.08, line("Outer wall", 102.0)), layer(0.16, line("Support", 102.6))))).shouldBeEmpty()
    }

    "support over the model nearer than the bottom gap is found, in whatever order the file lays the layers; control: three empty layers" {
        fun under(empty: Int) = listOf(layer(0.08, line("Outer wall", 102.0)), layer(0.08 * (empty + 2), line("Support", 102.0)))
        for (order in listOf(under(2), under(2).reversed()))
            check(file(*order.toTypedArray())).clearance.shouldNotBeNull().under.let { it.shortMm shouldBe (2.0 plusOrMinus 1e-6); it.nearestMm shouldBe (0.16 plusOrMinus 1e-6) }
        said(check(file(*under(3).toTypedArray()))).shouldBeEmpty()
    }
})
