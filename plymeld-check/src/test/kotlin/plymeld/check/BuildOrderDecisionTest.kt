package plymeld.check

import plymeld.model.Overhang
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.doubles.plusOrMinus
import io.kotest.matchers.doubles.shouldBeGreaterThanOrEqual
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import plymeld.core.decide.Arrange
import plymeld.core.decide.PrintTechnique
import plymeld.core.decide.TechniqueDecision
import plymeld.core.decide.JobFacts
import plymeld.core.decide.ObjectOrder
import plymeld.core.decide.ObjectOrderDecision
import plymeld.core.decide.PoseFacts
import plymeld.core.decide.Weights
import plymeld.config.Models


/**
 * Step 3, split: each object's TECHNIQUE, and the plate's OBJECT ORDER.
 * Every option is chosen, blocked on a named fact, not applicable / not possible, not fitting, or
 * not implemented — never skipped.
 */
class BuildOrderDecisionTest : StringSpec({
    val q2 = Models.bundled.forModel("qidi-q2")
    val bed = PoseFacts(0.0, 0.0, 270.0, 270.0, 256.0, Overhang.fromAngle(30.0, 0.2, 0.4), "test", layerHeightMm = 0.2)
    val jf = JobFacts(bed, 0.42, "test", 0.2, 0.4, brimReachMm = 5.0)
    val w = Weights.parse("quality=5,speed=2,material=0,reliability=1", "test")
    // a short block (20 x 20 x 10 mm) and a column taller than the Q2's 47 mm rod clearance (20 x 20 x 55 mm)
    val shapes = mapOf("block.stl" to { testBox(0f, 0f, 0f, 20f, 20f, 10f) }, "column.stl" to { testBox(0f, 0f, 0f, 20f, 20f, 55f) })
    fun plate(n: String, k: Int) = (1..k).map { "$n#$it" to listOf(shapes.getValue(n)()) }
    val uniform = { k: Int -> List(k) { plymeld.core.decide.TechniquePlan.whole(PrintTechnique.FLAT_LAYERS) } }

    "technique on the Q2: uniform; curved layers and strands blocked on the missing tip cone" {
        val d = TechniqueDecision.decide("block", q2, 0)
        d.value shouldBe PrintTechnique.FLAT_LAYERS
        d.alternatives.first { it.label == PrintTechnique.CURVED_LAYERS.label }.rejected!! shouldContain "blocked: no head.nozzle.angle and head.nozzle.height for toolhead 1"
    }

    "one object: printed together; one-at-a-time not applicable" {
        val d = ObjectOrderDecision.decide(q2, setOf(0), plate("block.stl", 1), uniform(1), jf, w)
        d.value.order shouldBe ObjectOrder.TOGETHER
        d.alternatives.first { it.label == ObjectOrder.ONE_AT_A_TIME.label }.rejected shouldBe "not applicable: one object"
    }

    // the trivial case: one object locked to one at a time is printed
    // so, alone; the control above (unlocked) still prints it together
    "one object locked to one at a time: printed so" {
        val d = ObjectOrderDecision.decide(q2, setOf(0), plate("block.stl", 1), uniform(1), jf, w, ObjectOrder.ONE_AT_A_TIME)
        d.value.order shouldBe ObjectOrder.ONE_AT_A_TIME
        d.value.placed.size shouldBe 1
    }

    "two blocks one at a time: spaced by head radius + brim reach" {
        val d = ObjectOrderDecision.decide(q2, setOf(0), plate("block.stl", 2), uniform(2), jf, w, ObjectOrder.ONE_AT_A_TIME)
        Arrange.minGap(d.value.placed) shouldBeGreaterThanOrEqual 80.0          // 75 (QIDI's profile) + 5 brim reach
    }

    // speed is time: travel does not stand in for it
    "without a time prediction the decision says speed is not measured, and travel does not decide" {
        val d = ObjectOrderDecision.decide(q2, setOf(0), plate("block.stl", 2), uniform(2), jf, w)
        d.facts.any { "goal 'speed' has weight but nothing this decision measures" in it } shouldBe true
        println("two blocks, no prediction: " + d.alternatives.joinToString(" | ") { "${it.label}: ${it.score}" })
    }

    "printed together, objects lie the job's gap apart (Plan works it out, their brims and plan.objects.gap included)" {
        val d = ObjectOrderDecision.decide(q2, setOf(0), plate("block.stl", 2), uniform(2), jf, w, ObjectOrder.TOGETHER)
        Arrange.minGap(d.value.placed) shouldBe (0.42 plusOrMinus 1e-3)   // mesh coordinates are 32-bit floats
    }

    // 13 blocks to a row at 0.42 mm on the 270 mm bed, 11 at 5 mm: 150 fit in the one, not in the other
    "objects that fit only closer than plan.objects.gap are refused naming it; controls: at the closest gap they fit, and too many for any gap are not told to lower it" {
        fun decide(n: Int, gap: Double) = ObjectOrderDecision.decide(q2, setOf(0), plate("block.stl", n), uniform(n),
            JobFacts(bed, gap, "test", 0.2, 0.4, closestGapMm = 0.42), w, ObjectOrder.TOGETHER)
        shouldThrow<IllegalStateException> { decide(150, 5.0) }.message!! shouldContain "5.00 mm apart (plan.objects.gap), but do closer: lower plan.objects.gap"
        decide(150, 0.42).value.placed.size shouldBe 150
        shouldThrow<IllegalStateException> { decide(180, 5.0) }.message!!.let { it shouldContain "not even as close as their lines and brims allow"; ("lower plan.objects.gap" in it) shouldBe false }
    }

    // two blocks one at a time are the head's 75 mm apart; a gap of 260 mm asks for more than the bed has
    "one at a time, a gap wider than the head's reach holds, and is named where it is what does not fit" {
        fun decide(gap: Double) = ObjectOrderDecision.decide(q2, setOf(0), plate("block.stl", 2), uniform(2), JobFacts(bed, gap, "test", 0.2, 0.4, closestGapMm = 0.42), w, ObjectOrder.ONE_AT_A_TIME)
        Arrange.minGap(decide(5.0).value.placed) shouldBe (75.0 plusOrMinus 1e-3)
        Arrange.minGap(decide(100.0).value.placed) shouldBe (100.0 plusOrMinus 1e-3)
        shouldThrow<IllegalStateException> { decide(260.0) }.message!! shouldContain "lower plan.objects.gap (0 lays them as close as the head allows: head clearance radius 75"
    }

    "two 55 mm columns: one at a time refused, the first column is taller than the 47 mm rod clearance" {
        val d = ObjectOrderDecision.decide(q2, setOf(0), plate("column.stl", 2), uniform(2), jf, w)
        d.value.order shouldBe ObjectOrder.TOGETHER
        d.alternatives.first { it.label == ObjectOrder.ONE_AT_A_TIME.label }.rejected!! shouldContain "nozzle-to-rod clearance"
    }

    "objects built other ways print together too (coordination phase 5: each object's own layers, in its own order, merged by height); one at a time still can" {
        val mixed = listOf(PrintTechnique.FLAT_LAYERS, PrintTechnique.CURVED_LAYERS).map { plymeld.core.decide.TechniquePlan.whole(it) }
        val d = ObjectOrderDecision.decide(q2, setOf(0), plate("block.stl", 2), mixed, jf, w)
        d.alternatives.first { it.label == ObjectOrder.TOGETHER.label }.rejected shouldBe null
        d.alternatives.first { it.label == ObjectOrder.ONE_AT_A_TIME.label }.rejected shouldBe null
    }

    "control: locking a blocked technique fails with the missing fact" {
        shouldThrow<IllegalStateException> { TechniqueDecision.decide("block", q2, 0, PrintTechnique.CURVED_LAYERS) }.message shouldContain "head.nozzle.angle"
    }
})

