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
 *  - lines standing on the model's top across a one-layer gap: held; control: two layers above the top, found.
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
    fun layer(z: Double, body: String) = "; CHANGE_LAYER\n; Z_HEIGHT: ${f(z)}\n; LAYER_HEIGHT: 0.2\nG1 Z${f(z)} F600\n$body"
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
})
