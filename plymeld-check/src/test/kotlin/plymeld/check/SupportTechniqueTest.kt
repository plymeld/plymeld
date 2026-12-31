package plymeld.check

import io.kotest.assertions.throwables.shouldThrow
import plymeld.core.IncrementalSlicer
import plymeld.core.Supports
import plymeld.core.decide.Metric
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.doubles.plusOrMinus
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import plymeld.core.decide.Control
import plymeld.core.decide.Coordination
import plymeld.core.decide.FlatLayers
import plymeld.core.decide.LockedSpot
import plymeld.core.decide.Pose
import plymeld.core.decide.PoseDecision
import plymeld.core.decide.PoseFacts
import plymeld.core.decide.PrintTechnique
import plymeld.core.decide.Weights
import plymeld.mesh.TriangleSoup
import plymeld.model.Overhang

/**
 * Support as a technique on a T: a post with a bar across its top, whose two flat undersides are overhangs too steep
 * to hold themselves up.
 *
 * - With the switch unset the search decides per overhang. The bar's undersides are CANTILEVERS (10 mm over air, anchored
 *   on one side), which nothing but support can lay, so their support is a requirement whatever the weights:
 *   material-heavy weights support both as well, and the explain says why.
 * - A wing the generator lays no support under, though it was required, is not in the plan and is scored as drooping, and so
 *   is a face left bare in a spot that stays.
 * - A spot nothing is laid in says why and what lays its faces, whatever the reason: in the model's side gap, narrower than a
 *   column, stepping out by less than holds itself, or not at all. Control: a ledge with room for support is not told of.
 * - A locked spot is a requirement: under the weights that choose none, the spot is supported anyway (control: without
 *   it, none). A spot with nothing to support in it is refused with the reason.
 * - A support column's print order is searched: finished first where it saves travel and the head clears it, else
 *   interleaved; with no weight on speed, or a column taller than the nozzle's protrusion, interleaved.
 * - Support's plastic under each region (SupportPlastic) matches a hand-worked figure; the g-code reference is
 *   plymeld-commands' SupportPlasticTest.
 */
class SupportTechniqueTest : StringSpec({
    val soup = tShape()
    val range = Control(FlatLayers.LAYER_HEIGHT, "mm", Control.Range.Continuous(0.1, 0.3), "test: the tool's thinnest and thickest layer")
    fun facts(weights: String, locked: List<LockedSpot> = emptyList(), support: Boolean? = null, nozzleHeight: Double? = 20.0, travel: Double? = 300.0,
              blocked: List<plymeld.core.decide.Region> = emptyList(), laying: Supports.Laying? = null, controls: List<Control> = emptyList()) =
        PoseFacts(0.0, 0.0, 270.0, 270.0, 256.0, Overhang.fromAngle(30.0, 0.2, 0.4), "test", Weights.parse(weights, "test"), support,
            layerHeightMm = 0.2, flowMaxMm3s = 18.0, minLayerTimeS = 8.0, firstLayerMm = 0.2, minLayerMm = 0.1, maxLayerMm = 0.3,
            layerHeightCandidates = FlatLayers.coarse(range, 0.2, 3), layerHeightControl = range, layerHeightBudget = 3, baselineLayerMm = 0.2, baselineWhat = "test",
            lockedSpots = locked, nozzleHeightMm = nozzleHeight, nozzleHeightSource = "test", travelSpeedMmS = travel, blocked = blocked, supportLaying = laying, supportControls = controls)
    val flat = listOf(PrintTechnique.FLAT_LAYERS to null)
    fun decide(f: PoseFacts) = PoseDecision.decideWithTechnique(listOf(soup), f, flat, Pose.asGiven(), heights = FlatLayers.Heights.ONE)
    // the left overhang's underside: x -15..-5, y -5..5 at z 10 (the model's own coordinates); a box around it
    val left = LockedSpot("left", -15.0, -5.0, -5.0, 5.0, 9.0, 11.0, "test")

    // a region support is kept off (support = "never") over the left underside: with the switch on, its 100 mm² droop
    // (unsupported_area measured, support's scars and column only the right's); control: without it, nothing droops and
    // unsupported_area is not even measured (0 by definition)
    "support kept off a region: with the switch on, its faces droop and get no column; control: without it, none droop" {
        val never = plymeld.core.decide.Region("left", doubleArrayOf(-15.0, -5.0, -5.0, 5.0, 9.0, 11.0), null, null, null, null, null, "test",
            support = plymeld.core.decide.Region.NEVER)
        fun values(f: PoseFacts) = PoseDecision.valuesOf(PoseDecision.measureAll(soup, Pose.asGiven(), Overhang.fromAngle(30.0, 0.2, 0.4), f = f, withSections = false,
            plansFor = { _, _ -> listOf(FlatLayers.plan(0.2)) }).single(), f)
        val on = values(facts("quality=1", support = true))
        val kept = values(facts("quality=1", support = true, blocked = listOf(never)))
        (Metric.UNSUPPORTED_AREA in PoseDecision.poseMetrics(facts("quality=1", support = true))) shouldBe false
        (on[Metric.UNSUPPORTED_AREA] ?: 0.0) shouldBe 0.0
        (kept.getValue(Metric.UNSUPPORTED_AREA) > 0) shouldBe true
        (Metric.UNSUPPORTED_AREA in PoseDecision.poseMetrics(facts("quality=1", support = true, blocked = listOf(never)))) shouldBe true
        kept.getValue(Metric.SUPPORT_VOLUME) shouldBe (on.getValue(Metric.SUPPORT_VOLUME) / 2 plusOrMinus 0.02)
    }

    "a spot nothing is laid in is given a reason and what lays its faces, always; control: with room for support, none is wanted" {
        // a 6 mm post with a ledge along one side, its underside at z 5, [out] mm deep; a wall [wall] mm past the ledge, up to it
        fun said(out: Float, wall: Float?): String? {
            val boxes = listOfNotNull(testBox(-3f, -3f, 0f, 3f, 3f, 8f), testBox(3f, -3f, 5f, 3f + out, 3f, 8f), wall?.let { testBox(3f + out + it, -3f, 0f, 6f + out + it, 3f, 5f) })
            val shape = TriangleSoup(FloatArray(boxes.sumOf { it.coords.size }).also { c -> var o = 0; for (b in boxes) { b.coords.copyInto(c, o); o += b.coords.size } }, boxes.sumOf { it.count })
            val spot = plymeld.core.decide.SupportPlan.Spot("overhang #1", Coordination.Volume.Region(5.0, 5.0, 6.0, 6.0 + out, 0.0, 6.0), false, Coordination.Order.INTERLEAVED, "the bed", 5.0)
            val setup = testSetup("plan.faces.under.technique" to "as_laid", "plan.support.enabled" to Unset)
            val read = IncrementalSlicer(listOf(shape), "test", technique = plymeld.core.decide.TechniquePlan.whole(PrintTechnique.FLAT_LAYERS).withSupport(plymeld.core.decide.SupportPlan(listOf(spot)))).supportReading(setup)
            if (read.dropped.isEmpty()) return null
            return plymeld.core.decide.SupportRoom.words(read.facesOf(spot), plymeld.core.decide.SupportRoom.of(plymeld.model.SliceSettings.of(setup)), "instead").also { println("SupportTechniqueTest spot $out $wall$it") }
        }
        val air = "is laid over the air as the object's own walls and lines, with nothing under it"
        said(3f, null) shouldBe null
        said(0.5f, null)!!.let { it shouldContain "its 3.0 mm² of faces over air are narrower than a column of support"; it shouldContain "; instead, 3.0 mm² $air" }
        said(1.0f, 0.1f)!!.let { it shouldContain "nothing under its 6.0 mm² of faces is wide enough and clear of the model's side; instead, 6.0 mm² $air" }
        said(0.1f, null)!!.let { it shouldContain "none steps out more than "; it shouldContain "; instead, 0.6 mm² is laid as the object's own walls and lines, each layer on the one below" }
        said(0.0f, null)!!.let { it shouldContain "no layer there steps out past the one below; instead, it is laid as the object's own walls and lines" }
    }

    "the shape: two overhang regions of 100 mm² each, standing on the bed, columns 10 mm tall" {
        val m = PoseDecision.measureAll(soup, Pose.asGiven(), Overhang.fromAngle(30.0, 0.2, 0.4), f = facts("quality=1"), withSections = false,
            plansFor = { _, _ -> listOf(FlatLayers.plan(0.2)) }).single()
        m.needsSupportMm2 shouldBe (200.0 plusOrMinus 0.01)
        val regions = m.overhangs!!
        regions.size shouldBe 2
        for (r in regions) { r.areaMm2 shouldBe (100.0 plusOrMinus 0.01); r.standsOnMm shouldBe null; r.columnMm shouldBe (10.0 plusOrMinus 1e-6) }
        // control: with the switch locked, no survey runs
        PoseDecision.measureAll(soup, Pose.asGiven(), Overhang.fromAngle(30.0, 0.2, 0.4), f = facts("quality=1", support = false), withSections = false,
            plansFor = { _, _ -> listOf(FlatLayers.plan(0.2)) }).single().overhangs shouldBe null
    }

    // support's plastic under each wing (SupportPlastic), laid with 0.4 mm lines, the body's 2 mm apart, the interface at
    // bead contact, 2 interface layers, none at the bottom, the top gap unset with a 0.2 mm least (values set here), at
    // 0.2 mm layers. Worked by hand: a bead is 0.2 x (0.4 - 0.2 (1 - pi/4)) = 0.2 x 0.357 = 0.0714 mm² (the writer's model,
    // its width rounded to the micron). Under the wing's 100 mm², 10 mm up: the top gap one layer (0.2 mm); the interface
    // 2 layers, solid: 100 x 0.4 = 40 mm³; the body the 9.4 mm left, one bead per 2.4 mm: 100 x 9.4 / 0.2 x 0.0714 / 2.4 =
    // 139.825 mm³; its loop around the wing's 40 mm outline, less the lines it stands in for: 40 x 9.4 / 0.2 x 0.0714 x
    // (1 - 0.4 / 2.4) = 111.86 mm³. 291.685 mm³ a wing.
    "support's plastic: each wing's worked by hand, the switch on lays both; control: without support's laying, the air column" {
        val laying = Supports.Laying(400, 2000, null, 2, 0, Supports.Gap(null, 200))
        fun measure(f: PoseFacts) = PoseDecision.measureAll(soup, Pose.asGiven(), Overhang.fromAngle(30.0, 0.2, 0.4), f = f, withSections = false,
            plansFor = { _, _ -> listOf(FlatLayers.plan(0.2)) }).single()
        val regions = measure(facts("quality=1", laying = laying)).overhangs!!
        regions.size shouldBe 2
        for (r in regions) r.plasticMm3 shouldBe (291.685 plusOrMinus 0.01)
        // the switch on: both wings, each laid as one set (the faces of a wing share their loop)
        measure(facts("quality=1", support = true, laying = laying)).supportOnMm3 shouldBe (2 * 291.685 plusOrMinus 0.02)
        // control: no laying known, the air column under each wing (100 mm² x 10 mm), the estimate as it was
        for (r in measure(facts("quality=1")).overhangs!!) r.plasticMm3 shouldBe (1000.0 plusOrMinus 0.01)
    }

    // support's plastic is scored from a unit of the same kind: the plastic support's body lays in one pad's column
    // PAD_COLUMN_MM (10 mm) tall. Laid as above (0.4 mm lines, the body's 2 mm apart, 0.2 mm layers), the pad is the
    // spacing squared, 4 mm²; worked by hand: 4 x 10 / 0.2 x 0.0714 / 2.4 = 5.95 mm³. The same path's figure: the
    // estimate's column (Supports.Laying.columnMm3) 10 mm taller lays 10 mm more body and nothing else.
    "support's plastic unit: the body's plastic in one pad's column 10 mm tall, by hand and as the estimate lays it; control: the air column" {
        val laying = Supports.Laying(400, 2000, null, 2, 0, Supports.Gap(null, 200))
        val spacing = listOf(Control("plan.support.spacing", "mm", Control.Range.Steps(listOf(2.0)), "test"))
        PoseDecision.PAD_COLUMN_MM shouldBe 10.0
        fun holds(unit: Double) = Math.abs(unit - 5.95) < 1e-6 &&
            Math.abs(unit - (laying.columnMm3(4.0, 30.0, 0.2) - laying.columnMm3(4.0, 20.0, 0.2))) < 1e-6
        val laid = PoseDecision.zeroScales(soup, facts("quality=1", laying = laying, controls = spacing)).getValue(Metric.SUPPORT_VOLUME)
        laid shouldBe (5.95 plusOrMinus 1e-6)
        holds(laid) shouldBe true
        // control: without support's laying, the air column under the pad (4 mm² x 10 mm), the unit as it was; it fails the check
        val air = PoseDecision.zeroScales(soup, facts("quality=1", controls = spacing)).getValue(Metric.SUPPORT_VOLUME)
        air shouldBe (40.0 plusOrMinus 1e-9)
        holds(air) shouldBe false
    }

    "per overhang: the bar's undersides are cantilevers, so both are supported whatever the weights (a requirement); the explain says so" {
        val droop = decide(facts("quality=1,unsupported_area=50,material=1"))
        val chosen = droop.technique.value.support!!.chosen
        chosen.size shouldBe 2
        chosen.all { !it.locked } shouldBe true
        droop.explain.text() shouldContain "support: decided per overhang"
        droop.explain.decision.support!!.how shouldContain "2 supported by choice"
        // material-heavy weights would rather not pay for support's plastic: the cantilevers are required all the same
        val thrifty = decide(facts("quality=1,material=50"))
        (thrifty.technique.value.support?.chosen.orEmpty()).size shouldBe 2
        thrifty.explain.text() shouldContain "a cantilever: its lowest layer reaches 10.0 mm over air, anchored on one side only, which nothing but support can lay: required"
        (decide(facts("quality=1")).technique.value.support?.chosen.orEmpty()).size shouldBe 2
    }

    "support is scored as the generator lays it: a wing it lays none under droops, and so does a face left bare in a kept spot; control: laid, both are held" {
        fun reading(dropped: List<plymeld.core.decide.SupportPlan.Spot>, bare: List<IncrementalSlicer.BareFace>) = IncrementalSlicer.SupportReading(emptyList(), emptyList(), dropped, bare)
        var asked = 0
        fun ran(lays: (plymeld.core.decide.TechniquePlan) -> IncrementalSlicer.SupportReading) = PoseDecision.decideWithTechnique(listOf(soup), facts("quality=1,unsupported_area=50"), flat, Pose.asGiven(),
            heights = FlatLayers.Heights.ONE, stands = { _, plan -> asked++; lays(plan) })
        fun droop(d: PoseDecision.Posed) = d.explain.candidates.single { it.chosen }.outcomes.single { it.metric == Metric.UNSUPPORTED_AREA }.value
        val all = ran { reading(emptyList(), emptyList()) }
        (asked > 0) shouldBe true
        all.technique.value.support!!.chosen.size shouldBe 2; droop(all) shouldBe 0.0; all.dropped shouldBe emptyList()
        all.technique.why shouldContain "support under 2 spot(s)"; all.technique.why shouldContain "(200.0 of 200.0 mm² held up)"
        // none under the left wing: a cantilever, its support required, yields; what droops is that wing, half of both
        val one = ran { plan -> reading(plan.support!!.chosen.filter { it.region.x0 < 1 }, emptyList()) }
        one.technique.value.support!!.chosen.single().region.x0 shouldBe (20.0 plusOrMinus 1e-6)
        one.dropped.single().spot.region.x0 shouldBe (0.0 plusOrMinus 1e-6)
        one.technique.why shouldContain "support under 1 spot(s)"; one.technique.why shouldContain "(100.0 of 200.0 mm² held up)"
        val none = ran { plan -> reading(plan.support!!.chosen, emptyList()) }
        none.technique.value.support shouldBe null; none.dropped.size shouldBe 2
        none.technique.why shouldContain "support under 0 spot(s)"
        droop(one) shouldBe (droop(none) / 2 plusOrMinus 0.02)
        // a face left bare in the right wing's spot, one of its two triangles: the spot stays, that face is not held
        val half = ran { reading(emptyList(), listOf(IncrementalSlicer.BareFace(Coordination.Volume.Region(10.0, 10.2, 20.0, 30.0, 0.0, 10.0), 50.0, null, Supports.Why.PART, null, 0.2) { x, _, _ -> x > 25 })) }
        half.technique.value.support!!.chosen.size shouldBe 2; half.dropped shouldBe emptyList()
        half.technique.why shouldContain "(150.0 of 200.0 mm² held up)"
        droop(half) shouldBe (droop(none) / 4 plusOrMinus 0.02)
    }

    "a locked spot is supported under the weights that choose none (control: without it, none); the switch locked off refuses it" {
        val f = facts("quality=1,material=50", locked = listOf(left))
        val d = decide(f)
        val sp = d.technique.value.support!!
        sp.locked.size shouldBe 1
        sp.locked.single().id shouldBe "left"
        sp.chosen.size shouldBe 1                                        // the right overhang: a cantilever, required
        d.explain.decision.support!!.locked.single() shouldContain "'left'"
        d.explain.decision.support!!.locked.single() shouldContain "100.0 mm² of downward faces"
        d.explain.proposals.any { it.p.locked && it.p.technique == PrintTechnique.SUPPORT && it.fate == plymeld.core.decide.TechniqueExplain.Fate.CHOSEN } shouldBe true
        // control: the same weights without the spot support nothing
        (decide(facts("quality=1,material=50")).technique.value.support?.locked.orEmpty()).size shouldBe 0
        // the switch locked off cannot meet the requirement: refused, naming the spot
        shouldThrow<IllegalStateException> { decide(facts("quality=1", locked = listOf(left), support = false)) }.message!! shouldContain "forbids support, but support is locked on spot 'left'"
    }

    "a locked spot with nothing to support in it is refused with the reason; control: one around the overhang is not" {
        // under the left overhang beside the post: within the T's bounds, no downward face in it
        val air = LockedSpot("air", -15.0, -5.0, -5.0, 5.0, 2.0, 8.0, "test")
        shouldThrow<IllegalStateException> { decide(facts("quality=1", locked = listOf(air))) }.message!! shouldContain "locked support spot 'air' (x -15..-5, y -5..5, z 2..8 mm in the model's own coordinates; test) holds no downward face"
        decide(facts("quality=1", locked = listOf(left))).technique.value.support!!.locked.size shouldBe 1
    }

    "the side-by-side order: with weight on speed and the head clearing the column, finished first; a column taller than the nozzle's protrusion, or no weight on speed, interleaved" {
        val first = decide(facts("quality=1,unsupported_area=50,speed=1"))
        first.technique.value.support!!.chosen.all { it.order == Coordination.Order.FIRST } shouldBe true
        first.explain.decision.support!!.orders.first() shouldContain "first"
        first.explain.decision.support!!.orders.first() shouldContain "save about"
        // the clearance: the columns are 10 mm tall, the nozzle protrudes 5 mm: the head would meet a finished column
        val low = decide(facts("quality=1,unsupported_area=50,speed=1", nozzleHeight = 5.0))
        low.technique.value.support!!.chosen.all { it.order == Coordination.Order.INTERLEAVED } shouldBe true
        low.explain.decision.support!!.orders.first() shouldContain "rises above the nozzle tip's 5.00 mm protrusion"
        // the weights: nothing counts toward speed, so the saving is worth nothing and the first order made (interleaved) stays
        val noSpeed = decide(facts("quality=1,unsupported_area=50"))
        noSpeed.technique.value.support!!.chosen.all { it.order == Coordination.Order.INTERLEAVED } shouldBe true
        // control: with the travel speed unknown nothing can be weighed, and the record says so
        decide(facts("quality=1,unsupported_area=50,speed=1", travel = null)).explain.decision.support!!.orders.first() shouldContain "travel speed is not known"
    }
})

/**
 * A T: a post 10 x 10 mm, 10 mm tall, centered on the origin, with a bar 30 x 10 x 4 mm across its top (z 10..14). The
 * bar's undersides outside the post (x -15..-5 and 5..15, y -5..5, at z 10) face straight down: two overhang regions of
 * 100 mm² each. Outward winding.
 */
internal fun tShape(): TriangleSoup {
    val t = ArrayList<Float>()
    fun tri(a: DoubleArray, b: DoubleArray, c: DoubleArray) { for (v in listOf(a, b, c)) for (x in v) t.add(x.toFloat()) }
    fun quad(a: DoubleArray, b: DoubleArray, c: DoubleArray, d: DoubleArray) { tri(a, b, c); tri(a, c, d) }
    fun p(x: Double, y: Double, z: Double) = doubleArrayOf(x, y, z)
    // the post's bottom (facing down) and its four walls
    quad(p(-5.0, -5.0, 0.0), p(-5.0, 5.0, 0.0), p(5.0, 5.0, 0.0), p(5.0, -5.0, 0.0))
    quad(p(-5.0, -5.0, 0.0), p(5.0, -5.0, 0.0), p(5.0, -5.0, 10.0), p(-5.0, -5.0, 10.0))      // -y
    quad(p(5.0, 5.0, 0.0), p(-5.0, 5.0, 0.0), p(-5.0, 5.0, 10.0), p(5.0, 5.0, 10.0))          // +y
    quad(p(-5.0, 5.0, 0.0), p(-5.0, -5.0, 0.0), p(-5.0, -5.0, 10.0), p(-5.0, 5.0, 10.0))      // -x
    quad(p(5.0, -5.0, 0.0), p(5.0, 5.0, 0.0), p(5.0, 5.0, 10.0), p(5.0, -5.0, 10.0))          // +x
    // the bar's undersides outside the post (facing down), its walls and its top
    quad(p(-15.0, -5.0, 10.0), p(-15.0, 5.0, 10.0), p(-5.0, 5.0, 10.0), p(-5.0, -5.0, 10.0))
    quad(p(5.0, -5.0, 10.0), p(5.0, 5.0, 10.0), p(15.0, 5.0, 10.0), p(15.0, -5.0, 10.0))
    quad(p(-15.0, -5.0, 10.0), p(15.0, -5.0, 10.0), p(15.0, -5.0, 14.0), p(-15.0, -5.0, 14.0))   // -y
    quad(p(15.0, 5.0, 10.0), p(-15.0, 5.0, 10.0), p(-15.0, 5.0, 14.0), p(15.0, 5.0, 14.0))       // +y
    quad(p(-15.0, 5.0, 10.0), p(-15.0, -5.0, 10.0), p(-15.0, -5.0, 14.0), p(-15.0, 5.0, 14.0))   // -x
    quad(p(15.0, -5.0, 10.0), p(15.0, 5.0, 10.0), p(15.0, 5.0, 14.0), p(15.0, -5.0, 14.0))       // +x
    quad(p(-15.0, -5.0, 14.0), p(15.0, -5.0, 14.0), p(15.0, 5.0, 14.0), p(-15.0, 5.0, 14.0))     // top
    return TriangleSoup(t.toFloatArray(), t.size / 9)
}
