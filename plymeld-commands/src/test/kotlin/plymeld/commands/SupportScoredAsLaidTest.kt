package plymeld.commands

import io.kotest.assertions.withClue
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.collections.shouldNotBeEmpty
import io.kotest.matchers.doubles.plusOrMinus
import io.kotest.matchers.doubles.shouldBeLessThan
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.string.shouldNotContain
import plymeld.config.ConfigStack
import plymeld.core.decide.Metric
import plymeld.core.decide.Plan
import plymeld.core.decide.TechniqueExplain

/**
 * The plan reads its support as it is laid (PoseDecision.decideWithTechnique, SupportRoom.laidWords), on a block leaning out
 * close over a slope (SupportRegionBench.valley), its one overhang a cantilever the search requires support under:
 *
 *  - Where none can stand, the plan's summary, its file, and its score agree that nothing is held up: the face's droop counts
 *    as it does with support off, and no scar. Control: further from the slope the face is held, and all three say so.
 *  - Where support stands under a part of it, the summary, the file, the score, and the slice of the file say the same area held
 *    and the same area not, the two making up the face, and the g-code lays support. The wider the valley, the more is held.
 *    Read from the g-code's own beads by the test, the share held is the share said, to 0.015 of the face, in part as whole;
 *    control: without the upper layers' lines the beads hold less.
 *    A locked spot, a plan file's or a region's, is read the same way, the pose and the plan locked with it or searched.
 *  - What lays such a face is the planner's own reading, in the plan and in the slice of its file alike: with wave overhangs
 *    on, none of it where each layer steps out by less than they are grown over, part of it where one step is wide enough;
 *    the g-code holds wave lines over that much. Control: with waves off they are not named.
 */
class SupportScoredAsLaidTest : StringSpec({
    val b = SupportRegionBench("support-scored")
    // the layers' heights left to the search, so that support is decided too
    b.put("search.toml", b.machine.lines().filter { "flat.heights" !in it }.joinToString("\n"))
    b.put("step.toml", "[hardware.filament.pla-generic]\noverhang.share = \"30%\"\n")
    for ((n, t) in listOf("air.toml" to "as_laid", "waves.toml" to "wave_overhang"))
        b.put(n, "[plan]\nfaces.under.technique = \"$t\"\n[job.priorities]\nquality = \"1\"\nmeasure.unsupported_area = \"50\"\n")
    b.put("off.toml", "[plan]\nsupport.enabled = \"false\"\n")
    fun valley(apart: Double, step: Double = 0.6) = b.put("valley.stl", b.valley(apart, step))
    fun decide(vararg cfs: String): Plan = Product(ConfigStack.load(cfs.toList(), emptyList(), b.d), listOf(b.d.resolve("valley.stl")), null) { }.decide()
    fun why(p: Plan) = p.decisions.first { it.step.startsWith("technique") }.why
    fun chosen(p: Plan) = p.explains.single().candidates.single { it.chosen }
    fun of(c: TechniqueExplain.Candidate, m: Metric) = c.outcomes.single { it.metric == m }.value
    val held = Regex("support under (\\d+) spot\\(s\\), ~(\\d+) mm³ \\(([0-9.]+) of ([0-9.]+) mm² held up\\)")
    val base = arrayOf("search.toml", "air.toml", "step.toml")

    "where no support can stand, the plan's summary, file, and score say nothing is held up; control: further from the slope all three say it is" {
        valley(1.0)
        val p = decide(*base); val c = chosen(p)
        println("SupportScoredAsLaidTest bare: ${held.find(why(p))?.value}; droop ${of(c, Metric.UNSUPPORTED_AREA)}, scar ${of(c, Metric.SUPPORT_INTERFACE)}")
        held.find(why(p))!!.groupValues.drop(1).take(3) shouldBe listOf("0", "0", "0.0")
        why(p) shouldContain "no support can stand under overhang #1"
        of(c, Metric.SUPPORT_INTERFACE) shouldBe 0.0
        // the face droops as it does where support is locked off, on the same layers
        val off = decide(*base, "off.toml").explains.single().candidates.single { it.label == c.label }
        of(c, Metric.UNSUPPORTED_AREA) shouldBe of(off, Metric.UNSUPPORTED_AREA)
        (of(c, Metric.UNSUPPORTED_AREA) > 10) shouldBe true
        p.explains.single().proposals.filter { "no support can stand there" in it.why }.shouldNotBeEmpty()
            .all { it.fate == TechniqueExplain.Fate.REJECTED } shouldBe true
        p.explains.single().decision.support!!.how shouldContain "0 supported by choice and 0 locked; 0.0 mm²"
        b.plan("bare.toml", "valley.stl", *base)
        b.text("bare.toml").let { file ->
            held.findAll(file).toList().shouldNotBeEmpty().forEach { it.groupValues[1] shouldBe "0"; it.groupValues[3] shouldBe "0.0" }
            file shouldContain "none chosen"; file shouldContain "support.enabled = \"false\""; file shouldNotContain "support.spot." }

        valley(2.4)
        val q = decide(*base); val h = chosen(q)
        held.find(why(q))!!.groupValues.let { g -> g[1] shouldBe "1"; g[3] shouldBe g[4]; (g[3].toDouble() > 10) shouldBe true }
        why(q) shouldNotContain "no support can stand"
        of(h, Metric.UNSUPPORTED_AREA) shouldBe 0.0
        (of(h, Metric.SUPPORT_INTERFACE) > 10) shouldBe true
        q.explains.single().proposals.filter { "no support can stand there" in it.why }.shouldBeEmpty()
        b.plan("held.toml", "valley.stl", *base)
        b.text("held.toml").let { file -> held.find(file)!!.groupValues[1] shouldBe "1"; file shouldContain "support.spot." }
    }

    /**
     * What share of the leaning block's underside (SupportRegionBench.valley, [apart]) the slice [n]'s support holds, seen from
     * below, read here from its beads alone at points 0.05 mm apart. The face is 5 mm wide: level for 0.6 mm at z 2.4, then
     * 3.3 mm out and 1.76 up. On each layer what steps out past the layer below, by more than [step], is held where a bead of support
     * lies under it within [step] of its edge, on the first or second layer from the top gap (0.2 mm) down; or, in the side gap (0.4 mm) of
     * the block at that height, where one lies beside it no further than twice that. [drop]: read without the support over z 3.
     */
    fun heldOf(n: String, apart: Double, step: Double, drop: Boolean = false): Double {
        val beads = b.beads(n).filter { !drop || !it.support || it.z < 3.0 }; val sup = beads.filter { it.support }.groupBy { Math.round(it.z * 1000) }
        val layers = beads.map { Math.round(it.z * 1000) to Math.round((it.z - it.h) * 1000) }.distinct().sortedBy { it.first }
        /** The block's side at height [z], x in the model's frame. */
        fun side(z: Double) = if (z < 2.4) 10.6 + apart else 10 + apart - (z - 2.4) * 3.3 / 1.76
        var held = 0.0; var all = 0.0
        for ((k, l) in layers.withIndex()) {
            if (k == 0) continue
            val mid = (l.first + l.second) / 2000.0; val below = (layers[k - 1].first + layers[k - 1].second) / 2000.0
            if (mid < 2.4 || below > 4.16) continue
            val x0 = side(minOf(mid, 4.16)); val x1 = side(below)
            if (x1 - x0 <= step) continue
            val under = layers.map { it.first }.filter { it <= l.second - 200 }.takeLast(2)
            val right = side((under.last() / 1000.0).coerceAtMost(4.16) - 0.04)
            val near = under.flatMap { sup[it].orEmpty() }
            val beside = layers.map { it.first }.filter { it in under.last()..under.last() + 400 }.flatMap { sup[it].orEmpty() }
            val nx = maxOf(1, Math.ceil((x1 - x0) / 0.05).toInt())
            for (i in 0 until nx) for (j in 0 until 100) {
                val x = x0 + (x1 - x0) * (i + 0.5) / nx; val y = (j + 0.5) * 0.05
                val mm2 = (x1 - x0) / nx * 0.05
                all += mm2
                // (the bench's beads lie from the bed's middle, where the middle of the model's box stands: x 9, y 2.5)
                if (near.any { it.from(x - 9, y - 2.5) <= it.w / 2 + step } || x > right - 0.4 && beside.any { it.from(x - 9, y - 2.5) <= it.w / 2 + 0.8 }) held += mm2
            }
        }
        return held / all
    }

    "a face held in part: the plan's summary, file, score, and slice say the same area held and the same not; the wider the valley, the more" {
        val part = Regex("1 face\\(s\\) are held up in part: support holds up ([0-9.]+) mm² of the ([0-9.]+) mm² of the face at z 2\\.40 mm, .*?; instead, ([0-9.]+) mm² is laid over the air")
        val shares = listOf(1.4, 1.7).map { apart -> withClue("$apart mm apart") {
            valley(apart)
            val p = decide(*base); val c = chosen(p)
            val (spots, _, up, all) = held.find(why(p))!!.destructured
            val said = part.find(why(p))!!.groupValues.drop(1)
            println("SupportScoredAsLaidTest part $apart: ${held.find(why(p))!!.value}; $said; droop ${of(c, Metric.UNSUPPORTED_AREA)}, scar ${of(c, Metric.SUPPORT_INTERFACE)}")
            spots shouldBe "1"
            said[0] shouldBe up; said[1] shouldBe all
            (up.toDouble() > 1 && said[2].toDouble() > 1) shouldBe true
            said[2].toDouble() shouldBe (all.toDouble() - up.toDouble() plusOrMinus 0.11)
            // the score: the rest droops. The face is a level step (0.6 by 5 mm, a droop counted 10 times its area), held, under a
            // side of one steepness, whose weight the droop with support locked off gives
            val off = decide(*base, "off.toml").explains.single().candidates.single { it.label == c.label.replace("+support(1)", "") }
            val side = (of(off, Metric.UNSUPPORTED_AREA) - 10 * 3.0) / (all.toDouble() - 3.0)
            of(c, Metric.UNSUPPORTED_AREA) shouldBe (side * said[2].toDouble() plusOrMinus 0.02 * side * all.toDouble())
            (of(c, Metric.SUPPORT_INTERFACE) > 0) shouldBe true
            b.plan("part.toml", "valley.stl", *base)
            b.text("part.toml").let { file -> held.find(file)!!.groupValues.drop(3) shouldBe listOf(up, all); part.find(file)!!.groupValues.drop(1) shouldBe said }
            // locked, the spot holds the same: with the pose and the plan (the plan's own file, nothing searched), and alone, the layers and the
            // pose searched; a region's too, on whatever layers its search chose: what the generator's own reading of that plan says is held
            fun locked(vararg cfs: String) = decide(*base, *cfs).explains.single().decision.support!!.how
            locked("part.toml") shouldContain "$up mm² of the $all mm² needing support is held up"
            b.put("spot.toml", (listOf("[plan.object.\"valley.stl\"]") + b.text("part.toml").lines().filter { it.startsWith("support.spot.") }).joinToString("\n"))
            locked("spot.toml") shouldContain "locked by the plan's 1 spot(s): $up mm² of the $all mm² needing support is held up"
            b.put("region.toml", b.region("lean", "7 -1 2.3 mm", "13 6 4.3 mm", "where_needed", "valley.stl"))
            decide(*base, "region.toml").let { q -> val (its, face) = part.find(why(q))!!.destructured
                println("SupportScoredAsLaidTest region $apart: $its of $face mm²"); (its.toDouble() < face.toDouble() - 1) shouldBe true
                q.explains.single().decision.support!!.how shouldContain "1 locked; $its mm² of the $face mm² needing support is held up" }
            part.find(b.slice("part.gcode", "valley.stl", *base, "part.toml"))!!.groupValues.drop(1) shouldBe said
            b.beads("part.gcode").filter { it.support }.shouldNotBeEmpty()
            // and by the g-code's own beads: what is said is read from the interface's lines, not its area. Measured, as a share of
            // the face: 0.258 said and 0.255 laid 1.4 mm apart, 0.770 said and 0.765 laid at 1.7
            val laid = heldOf("part.gcode", apart, STEP)
            println("SupportScoredAsLaidTest part $apart: %.3f of the face said to be held, %.3f by the g-code".format(up.toDouble() / all.toDouble(), laid))
            laid shouldBe (up.toDouble() / all.toDouble() plusOrMinus SHARE)
            // control: without the support over z 3 the wider one's beads hold less
            if (apart > 1.5) heldOf("part.gcode", apart, STEP, drop = true) shouldBeLessThan laid - 0.1
            up.toDouble() / all.toDouble()
        } }
        // as measured
        shares.zip(listOf(0.258, 0.770)).forEach { (got, was) -> got shouldBe (was plusOrMinus 0.01) }
        (shares[1] > shares[0] + 0.2) shouldBe true
        // the reading's own measure: where all of it is said to be held, the g-code holds all of it, to what the points and the beads' round ends leave out
        for (apart in listOf(2.0, 2.4)) withClue("$apart mm apart") {
            valley(apart); held.find(why(decide(*base)))!!.groupValues.let { it[3] shouldBe it[4] }
            b.plan("whole.toml", "valley.stl", *base); b.slice("whole.gcode", "valley.stl", *base, "whole.toml")
            val laid = heldOf("whole.gcode", apart, STEP)
            println("SupportScoredAsLaidTest whole $apart: %.3f of the face by the g-code; without the support over z 3, %.3f".format(laid, heldOf("whole.gcode", apart, STEP, drop = true)))
            laid shouldBe (1.0 plusOrMinus SHARE)
            // control: without the support over z 3 it does not
            heldOf("whole.gcode", apart, STEP, drop = true) shouldBeLessThan 0.8
        }
    }

    "the plan and the slice of its file say what lays a face no support can stand under, as the g-code has it: walls, or part waves" {
        val air = "is laid over the air as the object's own walls and lines, with nothing under it"
        fun waves(n: String) = b.beads(n).filter { it.feature == "Wave overhang" }
        // the plan's words, then the slice of its file
        fun both(cf: String): Pair<String, String> {
            val whole = why(decide("search.toml", cf, "step.toml")); val said = whole.substringAfter("no support can stand under")
            b.plan("plan.toml", "valley.stl", "search.toml", cf, "step.toml")
            val slice = b.slice("plan.gcode", "valley.stl", "search.toml", cf, "step.toml", "plan.toml").lines().single { "support is off (plan.support.enabled = false), and overhang" in it }
            b.beads("plan.gcode").filter { it.support }.shouldBeEmpty()
            // one area: the summary's, the sentence's, and the slice's
            val area = held.find(whole)!!.groupValues[4]
            said.substringBefore("; instead, ") shouldContain "$area mm²"; slice shouldContain ", $area mm² needing support) has nothing under it"
            println("SupportScoredAsLaidTest $cf: ${said.substringAfter("; instead, ")} | ${slice.substringAfter("); ")} | %.1f mm of wave line".format(waves("plan.gcode").sumOf { it.length }))
            return said to slice
        }
        valley(1.0)
        both("waves.toml").let { (plan, slice) ->
            plan shouldContain "$air (wave overhangs, plan.faces.under.technique, lay none of it)"
            slice shouldContain "it will print over air, as the object's own walls and lines: wave overhangs (plan.faces.under.technique) lay none of it"
            slice shouldNotContain "fronts will be grown" }
        waves("plan.gcode").shouldBeEmpty()
        both("air.toml").let { (plan, slice) -> plan shouldContain air; plan shouldNotContain "wave"; slice shouldContain "it will print over air (only support lays it)" }

        // one step wide enough to grow waves over, under a side that leans out by less
        valley(1.0, step = 0.8)
        both("waves.toml").let { (plan, slice) ->
            val laid = Regex("wave overhangs lay ([0-9.]+) mm², ([0-9.]+) mm² \\Q$air\\E").find(plan)!!.groupValues
            (laid[2].toDouble() > 0.5) shouldBe true
            // each line covers its spacing, 0.35 mm, the first one's overlap with its supported side included: 5.03 mm² by the g-code,
            // 4.9 said (to 0.1), 2.5 % less
            val area = waves("plan.gcode").sumOf { it.length } * 0.35
            withClue("the g-code's lines cover %.1f mm²".format(area)) { laid[1].toDouble() shouldBe (area plusOrMinus 0.04 * area) }
            slice shouldContain "its fronts will be grown from its supported side"
            slice shouldContain "but wave overhangs do not hold it up whole" }
    }
}) {
    companion object {
        /** The filament's overhang step here: 30 % (step.toml) of the outer wall's 0.44 mm line (mm). */
        const val STEP = 0.132
        /** How near the g-code's reading of a held share comes to it, a share of the face: it leaves 0.012 of a face held whole. */
        const val SHARE = 0.015
    }
}
