package plymeld.commands

import io.kotest.assertions.withClue
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.collections.shouldNotBeEmpty
import io.kotest.matchers.doubles.plusOrMinus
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
            part.find(b.slice("part.gcode", "valley.stl", *base, "part.toml"))!!.groupValues.drop(1) shouldBe said
            b.beads("part.gcode").filter { it.support }.shouldNotBeEmpty()
            up.toDouble() / all.toDouble()
        } }
        (shares[1] > shares[0] + 0.2) shouldBe true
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
            // each line covers its spacing, 0.35 mm, the first one's overlap with its supported side included
            val area = waves("plan.gcode").sumOf { it.length } * 0.35
            withClue("the g-code's lines cover %.1f mm²".format(area)) { laid[1].toDouble() shouldBe (area plusOrMinus 0.35 * area) }
            slice shouldContain "its fronts will be grown from its supported side"
            slice shouldContain "but wave overhangs do not hold it up whole" }
    }
})
