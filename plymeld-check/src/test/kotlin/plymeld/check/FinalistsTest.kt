package plymeld.check

import io.kotest.assertions.withClue
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.doubles.shouldBeGreaterThan
import io.kotest.matchers.ints.shouldBeGreaterThan
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import plymeld.core.decide.Control
import plymeld.core.decide.FlatLayers
import plymeld.core.decide.FullPrediction
import plymeld.core.decide.Pose
import plymeld.core.decide.PoseDecision
import plymeld.core.decide.PoseFacts
import plymeld.core.decide.PrintTechnique
import plymeld.core.decide.TechniqueExplain
import plymeld.core.decide.TechniquePlan
import plymeld.core.decide.Weights
import plymeld.mesh.TriangleSoup
import plymeld.model.Overhang

/**
 * The finalists' stage of the search (PoseDecision.decideWithTechnique): how many candidates are sliced and predicted in full,
 * when it stops early, and when nothing is sliced. The full prediction is the test's own, so it says how far each finalist's
 * full score lies from its quick one, and counts the slices asked for: the baseline's first, then each finalist's.
 *
 * Speed is the only goal, so a finalist's full score is the goal's weight times ln(its time / the baseline's), and the test
 * picks the time that gives the score it wants.
 */
class FinalistsTest : StringSpec({
    val range = Control(FlatLayers.LAYER_HEIGHT, "mm", Control.Range.Continuous(0.08, 0.28), "test: the tool's thinnest and thickest layer")
    fun facts(max: Int = 3, earlyStop: Boolean = true, keepMargin: Double? = null, layerTime: Double = 0.0,
              heights: List<Double> = listOf(0.08, 0.12, 0.16, 0.2, 0.24, 0.28)) =
        PoseFacts(0.0, 0.0, 270.0, 270.0, 256.0, Overhang.fromAngle(30.0, 0.08, 0.4), "test", Weights.parse("speed=1", "test"), false,
            layerHeightMm = 0.2, flowMaxMm3s = 18.0, minLayerTimeS = layerTime, firstLayerMm = 0.2, minLayerMm = 0.08, maxLayerMm = 0.28,
            layerHeightCandidates = heights, layerHeightControl = range, layerHeightBudget = heights.size, baselineLayerMm = 0.2, baselineWhat = "test",
            finalistsMax = max, finalistsEarlyStop = earlyStop, poseKeepMargin = keepMargin)
    val flat = listOf(PrintTechnique.FLAT_LAYERS to null)
    val base = 1e6   // the baseline's time (s): large, so rounding a time to whole seconds does not move a score

    class Run(val finalists: TechniqueExplain.Finalists?, val sliced: List<Pair<Pose, TechniquePlan>>, val plan: TechniquePlan, val facts: List<String>)
    /** The decision with the n-th finalist's time [time] (0-based); [Run.sliced] holds every slice asked for, the baseline's first. */
    fun run(f: PoseFacts, soup: TriangleSoup = blockWithFrustum(), pose: Pose? = Pose.asGiven(), plan: TechniquePlan? = null, time: (Int) -> Double): Run {
        val sliced = ArrayList<Pair<Pose, TechniquePlan>>()
        val d = PoseDecision.decideWithTechnique(listOf(soup), f, flat, pose, overridePlan = plan, heights = FlatLayers.Heights.ONE, predict = { p, t, _ ->
            sliced += p to t
            FullPrediction(if (sliced.size == 1) base else time(sliced.size - 2), null, "test")
        })
        return Run(d.explain.decision.finalists, sliced, d.technique.value, d.technique.facts)
    }

    // what the search's quick scores are, read off a run that slices them all: "<candidate> <full> from <quick>"
    val e = run(facts(earlyStop = false)) { base * Math.E }
    val weight = e.finalists!!.scored.first().total
    val quick = Regex("-?[0-9]+\\.[0-9]{3} from (-?[0-9]+\\.[0-9]{3})").findAll(e.finalists.why).map { it.groupValues[1].toDouble() }.toList().sorted()
    /** The time that gives a finalist the full score [score]. */
    fun timeFor(score: Double) = base * Math.exp(score / weight)

    "at most method.search.finalists.max candidates are sliced, the baseline beside them; under 2 none is, and the quick estimates decide" {
        weight shouldBeGreaterThan 0.0
        quick.size shouldBe 3
        for (max in 2..4) {
            val r = run(facts(max, earlyStop = false)) { timeFor(quick[0]) }
            withClue("finalists.max $max") { r.sliced.size shouldBe 1 + max; r.finalists!!.scored.size shouldBe max; r.finalists.decided shouldBe true }
        }
        for (max in 0..1) {
            val r = run(facts(max)) { timeFor(quick[0]) }
            withClue("finalists.max $max") { r.sliced.shouldBeEmpty(); r.finalists!!.decided shouldBe false; r.finalists.why shouldContain "method.search.finalists.max is $max" }
        }
    }

    "a trailing candidate is not sliced once the quick scores have proved close to the full ones; controls: a large correction slices it, and so does early_stop off" {
        (quick[2] - quick[0]) shouldBeGreaterThan 0.01
        // the first two finalists' full scores as their quick ones: the third cannot be expected to win
        val asQuick = { n: Int -> timeFor(quick[minOf(n, 2)]) }
        val stopped = run(facts(), time = asQuick)
        stopped.sliced.size shouldBe 3
        stopped.finalists!!.scored.size shouldBe 2
        val left = stopped.finalists.notPredicted.single()
        left.timeLimit shouldBe false
        left.why shouldContain "its quick score, %.3f".format(java.util.Locale.ROOT, quick[2])
        left.why shouldContain "the leader's full score, %.3f".format(java.util.Locale.ROOT, quick[0])
        left.why shouldContain "largest correction seen"
        stopped.facts.single { it.startsWith("finalists through the full pipeline") } shouldContain "not sliced (method.search.finalists.early_stop)"
        // it is a choice of work, not a cut by the clock
        val cut = run(facts(), time = asQuick).finalists!!.notPredicted.none { it.timeLimit }
        cut shouldBe true
        // control: the first finalist's full score is off by more than the third trails by, so the third could win
        val far = run(facts()) { n -> if (n == 0) timeFor(quick[2] + 0.02) else timeFor(quick[minOf(n, 2)]) }
        far.sliced.size shouldBe 4
        far.finalists!!.notPredicted.shouldBeEmpty()
        // control: the rule off, every finalist is sliced on the same numbers
        val all = run(facts(earlyStop = false), time = asQuick)
        all.sliced.size shouldBe 4
        all.plan shouldBe stopped.plan
    }

    "a candidate the search measured in several rounds is sliced once: the finalists are all different" {
        // quality against speed runs several rounds, and each measures the plan that follows the surfaces throughout again
        val f = PoseFacts(0.0, 0.0, 270.0, 270.0, 256.0, Overhang.fromAngle(30.0, 0.08, 0.4), "test", Weights.parse("quality=1,speed=1", "test"), false,
            layerHeightMm = 0.2, flowMaxMm3s = 18.0, minLayerTimeS = 8.0, firstLayerMm = 0.2, minLayerMm = 0.08, maxLayerMm = 0.28,
            layerHeightCandidates = FlatLayers.coarse(range, 0.2, 9), layerHeightControl = range, layerHeightBudget = 9, baselineLayerMm = 0.2, baselineWhat = "test",
            finalistsMax = 40, finalistsEarlyStop = false)
        val sliced = ArrayList<TechniquePlan>()
        val d = PoseDecision.decideWithTechnique(listOf(blockWithFrustum()), f, flat, Pose.asGiven(), predict = { _, t, _ -> sliced += t; FullPrediction(base, null, "test") })
        d.stop.rounds shouldBeGreaterThan 1
        val finalists = sliced.drop(1)
        finalists.any { it.followsThroughout } shouldBe true
        finalists.distinct().size shouldBe finalists.size
    }

    "the as-given pose is held to the leader's score plus method.search.pose.keep_margin, since within it that pose is kept; control: a small margin leaves it unsliced" {
        // a tall box, every layer held at a minimum time: laid on its side it prints in far fewer layers, so the turned poses lead
        fun asGivenSliced(margin: Double): Pair<Int, Int> {
            val f = facts(60, keepMargin = margin, layerTime = 8.0)
            // every finalist's full score is made its quick one, so the correction stays near zero
            val probe = run(facts(60, earlyStop = false, keepMargin = margin, layerTime = 8.0), tallBox(), null) { base * Math.E }
            val q = Regex("-?[0-9]+\\.[0-9]{3} from (-?[0-9]+\\.[0-9]{3})").findAll(probe.finalists!!.why).map { it.groupValues[1].toDouble() }.toList().sorted()
            val r = run(f, tallBox(), null) { n -> timeFor(q[n]) }
            val asGiven = probe.sliced.drop(1).count { it.first.label.startsWith("as given") }
            return asGiven to r.sliced.drop(1).count { it.first.label.startsWith("as given") }
        }
        val (known, slicedSmall) = asGivenSliced(0.001)
        known shouldBeGreaterThan 0
        slicedSmall shouldBe 0
        asGivenSliced(100.0).second shouldBeGreaterThan 0
    }

    "with one candidate left nothing is sliced, not even the baseline, and the decision says so; control: a second layer height slices both" {
        // the pose and the plan locked
        val locked = run(facts(), plan = FlatLayers.plan(0.2)) { base }
        locked.sliced.shouldBeEmpty()
        locked.finalists!!.decided shouldBe false
        locked.finalists.why shouldContain "nothing to choose"
        // the pose locked, and one way to lay it at one height
        val one = run(facts(heights = listOf(0.2))) { base }
        one.sliced.shouldBeEmpty()
        one.finalists!!.why shouldContain "nothing to choose"
        one.facts.single { it.startsWith("finalists through the full pipeline") } shouldContain "nothing to choose"
        val two = run(facts(heights = listOf(0.12, 0.2))) { base }
        two.sliced.size shouldBe 3
        two.finalists!!.decided shouldBe true
    }
})

/** A box 10 x 10 x 60 mm standing on its small face, outward winding. */
private fun tallBox(): TriangleSoup {
    val v = arrayOf(floatArrayOf(0f, 0f, 0f), floatArrayOf(10f, 0f, 0f), floatArrayOf(10f, 10f, 0f), floatArrayOf(0f, 10f, 0f),
        floatArrayOf(0f, 0f, 60f), floatArrayOf(10f, 0f, 60f), floatArrayOf(10f, 10f, 60f), floatArrayOf(0f, 10f, 60f))
    val f = intArrayOf(0, 2, 1, 0, 3, 2, 4, 5, 6, 4, 6, 7, 0, 1, 5, 0, 5, 4, 1, 2, 6, 1, 6, 5, 2, 3, 7, 2, 7, 6, 3, 0, 4, 3, 4, 7)
    return TriangleSoup(FloatArray(f.size * 3) { v[f[it / 3]][it % 3] }, f.size / 3)
}
