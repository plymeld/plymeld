package plymeld.commands

import io.kotest.assertions.throwables.shouldThrow
import io.kotest.assertions.withClue
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import plymeld.config.ConfigStack
import plymeld.core.decide.Plan
import plymeld.model.Metric
import java.nio.file.Files
import java.nio.file.Path

/**
 * How many finalists a job's config asks for (method.search.finalists.max), from the config to the plan: 0 and 1 slice
 * nothing and leave the choice to the quick estimates, 2 slices and decides, a number below 0 is refused; and what the seam
 * decision scores a scarf's extra pass against in each case: the baseline's predicted time where it was sliced, its quick
 * estimate where it was only measured, nothing where the pose and the layers are locked and no baseline is measured.
 */
class FinalistsSettingTest : StringSpec({
    val machine = """
        [hardware.machine.m]
        model = "qidi-q2"
        build.x = "250 mm"
        build.y = "250 mm"
        build.z = "250 mm"
        motion.travel.speed = "300 mm/s"
        motion.print.speed = "300 mm/s"
        motion.print.acceleration = "5000 mm/s2"
        motion.travel.acceleration = "= machine.motion.print.acceleration"
        firmware.flavor = "klipper"
        firmware.arcs = "false"
        firmware.exclude_object = "false"
        gcode.start = "M109 S{first_layer_nozzle_temperature}"
        gcode.end = "M104 S0"
        [hardware.tool.t1]
        machine = "m"
        bore = "0.4 mm"
        layer.height.min = "= tool.bore / 5"
        layer.height.max = "= tool.bore * 0.75"
        [hardware.machine.m.loadout]
        plate = "pei"
        tool.t1.filament = "pla-generic"
        [plan]
        pose = "as-given"
        placement = "center"
        [method.search]
        log.enabled = "false"
        layer.heights = "3"
    """.trimIndent()
    /** A slab 24 x 16 x 6 mm as ASCII STL, outward-facing triangles. */
    fun slab(): String {
        val v = listOf(doubleArrayOf(0.0, 0.0, 0.0), doubleArrayOf(24.0, 0.0, 0.0), doubleArrayOf(24.0, 16.0, 0.0), doubleArrayOf(0.0, 16.0, 0.0),
            doubleArrayOf(0.0, 0.0, 6.0), doubleArrayOf(24.0, 0.0, 6.0), doubleArrayOf(24.0, 16.0, 6.0), doubleArrayOf(0.0, 16.0, 6.0))
        val faces = listOf(listOf(0, 2, 1), listOf(0, 3, 2), listOf(4, 5, 6), listOf(4, 6, 7), listOf(0, 1, 5), listOf(0, 5, 4),
            listOf(1, 2, 6), listOf(1, 6, 5), listOf(2, 3, 7), listOf(2, 7, 6), listOf(3, 0, 4), listOf(3, 4, 7))
        return buildString {
            append("solid slab\n")
            for (f in faces) { append("facet normal 0 0 0\nouter loop\n"); for (i in f) append("vertex ${v[i][0]} ${v[i][1]} ${v[i][2]}\n"); append("endloop\nendfacet\n") }
            append("endsolid slab\n")
        }
    }
    val d: Path = Files.createTempDirectory("plymeld-finalists-setting")
    Files.writeString(d.resolve("m.toml"), machine)
    Files.writeString(d.resolve("slab.stl"), slab())
    // the layers locked too, as a plan file locks them; the seams left to decide
    Files.writeString(d.resolve("layers.toml"), "[plan.object.\"slab.stl\"]\nband.1.technique = \"flat\"\nband.1.heights = \"one\"\nband.1.layer.height = \"0.2 mm\"\n")

    fun planned(files: List<String>, vararg values: String): Plan =
        Product(ConfigStack.load(files.map { d.resolve(it).toString() }, values.toList(), d), listOf(d.resolve("slab.stl")), null) { }.decide()
    fun withMax(n: Int) = planned(listOf("m.toml"), "method.search.finalists.max=$n")
    fun finalists(p: Plan) = p.explains.single().decision.finalists!!
    /** The seam decision's fact on the time a scarf's extra pass is scored against. */
    fun scarfTime(p: Plan) = p.seams.single()!!.facts.single { it.startsWith("the scarf's extra pass") }

    "0 and 1 slice nothing, say why, and leave the choice to the quick estimates; control: 2 slices two, and they decide" {
        for (n in 0..1) withClue("finalists.max $n") {
            val f = finalists(withMax(n))
            f.decided shouldBe false
            f.scored.shouldBeEmpty()
            f.why shouldContain "method.search.finalists.max is $n, and two are needed to compare: the quick estimates decide"
            // the baseline is measured, not sliced: it has a quick time estimate and no predicted time
            f.baseline.map { it.metric } shouldBe listOf(Metric.TIME_ESTIMATE)
        }
        val two = finalists(withMax(2))
        two.decided shouldBe true
        two.scored.size shouldBe 2
        two.baseline.any { it.metric == Metric.TIME } shouldBe true
    }

    "a number below 0 is refused, naming the setting, the number, and where it was set; control: 0 is read" {
        val refused = shouldThrow<IllegalStateException> { withMax(-1) }.message!!
        refused shouldContain "method.search.finalists.max is a number of candidates, 0 or more (got -1"
        refused shouldContain "--config-value 'method.search.finalists.max=-1'"
        finalists(withMax(0)).why shouldContain "method.search.finalists.max is 0"
    }

    "a scarf's extra pass is scored against the baseline's quick estimate where it was measured but not sliced, and says so; controls: sliced, its predicted time; pose and layers locked, not scored" {
        val quick = withMax(1)
        val estimate = finalists(quick).baseline.single { it.metric == Metric.TIME_ESTIMATE }.value
        scarfTime(quick) shouldContain "scored as time against the print's %.0f s (the baseline's quick time estimate: the technique decision sliced nothing in full)".format(java.util.Locale.ROOT, estimate)
        // control: the baseline sliced, its predicted time is the scale, another number from another source
        val sliced = withMax(2)
        val predicted = finalists(sliced).baseline.single { it.metric == Metric.TIME }.value
        scarfTime(sliced) shouldContain "scored as time against the print's %.0f s (the baseline's predicted time from the technique decision's finalists)".format(java.util.Locale.ROOT, predicted)
        (predicted == estimate) shouldBe false
        // the pose and the layers both locked: no baseline is measured, and the pass is not scored
        val locked = planned(listOf("m.toml", "layers.toml"))
        finalists(locked).why shouldContain "nothing to choose"
        finalists(locked).baseline.shouldBeEmpty()
        scarfTime(locked) shouldBe "the scarf's extra pass not scored (no print time known)"
        locked.seams.single()!!.standIns.any { it.startsWith("the scarf's extra pass is not scored") } shouldBe true
        quick.seams.single()!!.standIns.none { it.startsWith("the scarf's extra pass is not scored") } shouldBe true
    }
})
