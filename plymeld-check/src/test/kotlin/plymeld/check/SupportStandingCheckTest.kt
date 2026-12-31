package plymeld.check

import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.doubles.plusOrMinus
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import plymeld.core.check.ModelCheck
import plymeld.core.check.SupportStandingCheck
import java.util.Locale

/**
 * The pre-print check's support-standing rule (ModelCheck, SupportStandingCheck): the length of support line with nothing
 * laid under it, read from the bed up, reported (ModelCheck.Result.said, one line for the file), not refused.
 * The model: a post on the bed (x 100..104) under a slab (x 88..108, y 88..108, z 1.0..1.4); hand-written support lines
 * under the slab, 0.4 mm wide on 0.2 mm layers, read with a 0.14 mm overhang step and a 2 mm spacing:
 *  - two columns of lines from the bed, each layer's over the last: nothing said; control: the rule not asked for reads
 *    nothing at all;
 *  - one layer's lines shifted 1 mm: they and the lines over them (resting on them) are found, 12 mm on two layers, with
 *    the worst layer and its longest stretch; control: shifted by 0.1 mm, within the step, nothing said;
 *  - an interface line across two columns 2 mm apart is a bridge, held; control: 4 mm apart it is found;
 *  - lines standing on the model's top across a one-layer gap: held; control: two layers above the top, found;
 *  - at 0.08 mm layers with a gap of at least 0.2 mm, lines three layers (0.24 mm) over the top: held; controls: four layers
 *    over it, and ten, found; and three layers found where the gap is one layer;
 *  - the same over a sloping top, whose surface lies up to half a layer under the layer it is laid as.
 */
class SupportStandingCheckTest : StringSpec({
    val post = testBox(100f, 100f, 0f, 104f, 104f, 1f)
    val slab = testBox(88f, 88f, 1f, 108f, 108f, 1.4f)
    val reach = SupportStandingCheck.Reach(stepMm = 0.14, bridgeMm = 2.0, sideGapMm = 0.4, bottomGapMm = 0.001)
    fun f(v: Double) = String.format(Locale.ROOT, "%.3f", v)
    /** A run from (x0, y0) to (x1, y1) after a travel, laid with E per mm for a 0.4 mm line on 0.2 mm. */
    fun line(feature: String, x0: Double, y0: Double, x1: Double, y1: Double) =
        "G1 E-0.8 F2400\nG1 X${f(x0)} Y${f(y0)} F18000\nG1 E0.8 F2400\n; FEATURE: $feature\n; LINE_WIDTH: 0.4\nG1 F3000\n" +
            "G1 X${f(x1)} Y${f(y1)} E${f(0.03 * Math.hypot(x1 - x0, y1 - y0))}\n"
    fun layer(z: Double, body: String, h: Double = 0.2) = "; CHANGE_LAYER\n; Z_HEIGHT: ${f(z)}\n; LAYER_HEIGHT: ${f(h)}\nG1 Z${f(z)} F600\n$body"
    fun file(vararg layers: String) = "M83\nG28\nM109 S210\n" + layers.joinToString("") + "G1 E-0.8 F2400\nG1 Z5 F600\nM104 S0\n"
    /** Support lines along y (93 to 96) at each of [xs]. */
    fun columns(vararg xs: Double) = xs.joinToString("") { x -> line("Support", x, 93.0, x, 96.0) }
    fun check(text: String, parts: List<plymeld.mesh.TriangleSoup> = listOf(post, slab), r: SupportStandingCheck.Reach? = reach) =
        ModelCheck.checkAll(text, parts, 0.0, supportReach = r)
    fun said(r: ModelCheck.Result) = r.said.filter { it.startsWith("support:") }

    "two columns of lines from the bed, each layer's over the last: nothing said; control: not asked for, nothing read" {
        val text = file(*(1..4).map { layer(0.2 * it, columns(92.0, 94.0)) }.toTypedArray())
        val r = check(text)
        said(r).shouldBeEmpty()
        r.support.shouldNotBeNull().let { it.supportMm shouldBe (24.0 plusOrMinus 1e-6); it.unheldMm shouldBe 0.0 }
        check(text, r = null).support.shouldBeNull()
    }

    "one layer's lines shifted 1 mm: they and the lines over them are found, not refused; control: shifted 0.1 mm, nothing" {
        fun shifted(dx: Double) = file(layer(0.2, columns(92.0, 94.0)), layer(0.4, columns(92.0, 94.0)),
            layer(0.6, columns(92.0 + dx, 94.0 + dx)), layer(0.8, columns(92.0, 94.0)))
        val r = check(shifted(1.0))
        r.support.shouldNotBeNull().let { it.unheldMm shouldBe (12.0 plusOrMinus 1e-6); it.unheldLayers shouldBe 2 }
        val w = said(r).single()
        w shouldContain "support: 12.0 mm of its 24.0 mm of lines rest on nothing"
        w shouldContain "within the filament's overhang step, 0.14 mm, read from the bed up"
        w shouldContain "on 2 layer(s); the most on the layer at z 0.600 (6.0 mm), its longest stretch 3.00 mm from 93.00, 93.00 to 93.00, 96.00"
        r.problems.filter { "support" in it }.shouldBeEmpty()
        said(check(shifted(0.1))).shouldBeEmpty()
    }

    "an interface line across two columns 2 mm apart is a bridge; control: 4 mm apart it is found" {
        fun across(far: Double) = file(layer(0.2, columns(90.0, far)), layer(0.4, columns(90.0, far)),
            layer(0.6, line("Support interface", 90.0, 95.0, far, 95.0)))
        said(check(across(92.0))).shouldBeEmpty()
        val r = check(across(94.0))
        // from 0.34 past one column's line to 0.34 short of the other's (half a line and the step): 3.32 mm
        r.support.shouldNotBeNull().unheldMm shouldBe (3.32 plusOrMinus 0.06)
        said(r).single() shouldContain "on 1 layer(s); the most on the layer at z 0.600"
    }

    "lines on the model's top across a one-layer gap are held; control: two layers above it, found" {
        // a plate on the bed, its top at 0.4; the lines over it from the layer at 0.8 (the layer at 0.6 the gap)
        val plate = testBox(88f, 88f, 0f, 98f, 98f, 0.4f)
        fun over(fromZ: Double) = file(*(0..3).map { layer(fromZ + 0.2 * it, columns(92.0, 94.0)) }.toTypedArray())
        said(check(over(0.8), listOf(plate))).shouldBeEmpty()
        val r = check(over(1.0), listOf(plate))
        r.support.shouldNotBeNull().unheldMm shouldBe (24.0 plusOrMinus 1e-6)
        said(r).single() shouldContain "support: 24.0 mm of its 24.0 mm of lines rest on nothing"
    }

    "at 0.08 mm layers, lines across a gap of at least 0.2 mm (three layers) are held; controls: further over it, or with a gap of one layer, found" {
        // a plate on the bed, its top at 0.4 (five layers); the lines from [gap] layers over it, 12 mm of them on two layers
        fun over(gap: Int) = file(*((1..5).map { layer(0.08 * it, line("Outer wall", 88.2, 88.2, 97.8, 88.2), 0.08) } +
            (0..1).map { layer(0.08 * (5 + gap + 1 + it), columns(92.0, 94.0), 0.08) }).toTypedArray())
        val plate = listOf(testBox(88f, 88f, 0f, 98f, 98f, 0.4f))
        fun by(gapMm: Double) = SupportStandingCheck.Reach(stepMm = 0.14, bridgeMm = 2.0, sideGapMm = 0.4, bottomGapMm = gapMm)
        fun unheld(gap: Int, gapMm: Double) = check(over(gap), plate, by(gapMm)).support.shouldNotBeNull().unheldMm
        unheld(3, 0.2) shouldBe 0.0
        said(check(over(3), plate, by(0.2))).shouldBeEmpty()
        for (far in listOf(4, 10)) unheld(far, 0.2) shouldBe (12.0 plusOrMinus 1e-6)
        said(check(over(10), plate, by(0.2))).single() shouldContain "support: 12.0 mm of its 12.0 mm of lines rest on nothing"
        unheld(3, 0.001) shouldBe (12.0 plusOrMinus 1e-6)
        // on layers of unlike thickness the gap is read on the file's own: over the top, a layer of 0.2 mm, one of 0.08 mm, the lines
        fun mixed(gap: Double) = check(file(layer(0.4, line("Outer wall", 88.2, 88.2, 97.8, 88.2), 0.08), layer(0.6, line("Outer wall", 100.2, 100.2, 103.8, 100.2)),
            layer(0.68, line("Outer wall", 100.2, 100.2, 103.8, 100.2), 0.08), layer(0.76, columns(92.0, 94.0), 0.08)), plate + post, by(gap)).support.shouldNotBeNull().unheldMm
        mixed(0.2) shouldBe 0.0
        mixed(0.001) shouldBe (6.0 plusOrMinus 1e-6)
    }

    "over a sloping top, lines across the gap from the layers they stand on are held; control: a layer further up, found" {
        // a wedge from z 0 at x 80 to z 2 at x 120 (0.05 mm a mm), laid at 0.08 mm layers: layer k's cut at (k - 0.5) x 0.08
        // starts at x = 80 + 20 x (k - 0.5) x 0.08; the line at x lies [gap] layers over the highest layer under it
        val wedge = plymeld.mesh.TriangleSoup(floatArrayOf(
            80f, 80f, 0f, 120f, 110f, 0f, 120f, 80f, 0f, 80f, 80f, 0f, 80f, 110f, 0f, 120f, 110f, 0f,
            80f, 80f, 0f, 120f, 80f, 2f, 120f, 110f, 2f, 80f, 80f, 0f, 120f, 110f, 2f, 80f, 110f, 0f,
            120f, 80f, 0f, 120f, 110f, 0f, 120f, 110f, 2f, 120f, 80f, 0f, 120f, 110f, 2f, 120f, 80f, 2f,
            80f, 80f, 0f, 120f, 80f, 0f, 120f, 80f, 2f, 80f, 110f, 0f, 120f, 110f, 2f, 120f, 110f, 0f), 8)
        val r = SupportStandingCheck.Reach(stepMm = 0.14, bridgeMm = 2.0, sideGapMm = 0.4, bottomGapMm = 0.2)
        // just past layer 10's edge (x 95.2) and just short of layer 11's (96.8): the top 0.04 mm under layer 10's top, and 0.04 over it
        fun unheld(x: Double, gap: Int) = check(file(*((1..10).map { layer(0.08 * it, line("Outer wall", 119.8, 81.0, 119.8, 109.0), 0.08) } +
            layer(0.08 * (10 + gap + 1), columns(x), 0.08)).toTypedArray()), listOf(wedge), r).support.shouldNotBeNull().unheldMm
        for (x in listOf(95.25, 96.0, 96.75)) unheld(x, 3) shouldBe 0.0
        unheld(95.25, 4) shouldBe (3.0 plusOrMinus 1e-6)
    }
})
