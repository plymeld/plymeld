package plymeld.commands

import io.kotest.assertions.withClue
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.doubles.shouldBeGreaterThan
import io.kotest.matchers.doubles.shouldBeLessThan
import io.kotest.matchers.ints.shouldBeGreaterThan
import io.kotest.matchers.shouldBe
import plymeld.config.ConfigStack
import plymeld.core.check.CurvedCheck
import java.nio.file.Files

/**
 * Spiral skin (a prototype) on the full-size stand with a spherical cup ([CreaseModels.cupStand], 30 mm tall: its cup 73 mm
 * round at the rim, 28 mm deep, 42 deg steep there), on the test hardware with the skin 0.1 mm thick: the slice passes the
 * pre-print check, its skin lies on the sphere, it is one bead in eight stages, and a replay finds the head clear of what was
 * printed before each skin move (control: the stages laid a stage late do not). In the slow suites (tools/slow-suites.txt).
 */
class SpiralSkinFullSizeTest : StringSpec({
    val session = SliceSession()
    val rSphere = 218.3 / 2
    val w by lazy {
        val d = Files.createTempDirectory("plymeld-skin-full")
        Files.writeString(d.resolve("hw.toml"), TechniqueSamples.HARDWARE)
        Files.writeString(d.resolve("plan.toml"), TechniqueSamples.PLAN)
        Files.writeString(d.resolve("skin.toml"), "[plan.faces.sloped_top]\ntechnique = \"spiral_skin\"\n[plan.technique.spiral_skin]\nthickness = \"0.1 mm\"\n")
        Files.writeString(d.resolve("cup.stl"), TechniqueSamples.stl(CreaseModels.cupStand(30.0, 1.0)))
        val pr = Product(ConfigStack.load(listOf("hw.toml", "plan.toml", "skin.toml"), emptyList(), d), listOf(d.resolve("cup.stl")), null) { }
        session.write(pr, d.resolve("cup.gcode"), { })
    }

    "the full-size stand's spiral skin: checked, on the sphere, one bead in stages, the head clear; control: a stage late is not clear" {
        val problems = session.check(SliceSession.Written(w.pr, w.plan, w.setup, w.output, w.text, w.partTools, w.prediction, w.reused), { }).problems
        withClue(problems.joinToString("\n")) { problems.shouldBeEmpty() }
        val s = SkinRead.read(w.text)
        val ps = w.plan.parts
        val zBase = ps.minOf { it.bounds()[2] }
        val cx = (ps.minOf { it.bounds()[0] } + ps.maxOf { it.bounds()[3] }) / 2; val cy = (ps.minOf { it.bounds()[1] } + ps.maxOf { it.bounds()[4] }) / 2
        val cz = ps.minOf { it.bounds()[2] } - zBase + 2.0 + rSphere
        val rimR = CreaseModels.cupRimRadius(30.0, 1.0)
        val sag = run { val round = 2 * Math.PI * rimR / 256; round * round / (8 * rimR) + 0.6 * 0.6 / (8 * rSphere) }
        val tol = 0.4 / 32 + CurvedCheck.ON_SURFACE_MM + sag
        val worst = s.stretches.maxOf { st -> (0 until st.size).maxOf { i -> Math.abs(st.z(i) - (cz - Math.sqrt(rSphere * rSphere - (st.x(i) - cx) * (st.x(i) - cx) - (st.y(i) - cy) * (st.y(i) - cy)))) } }
        withClue("the worst departure from the sphere, against $tol mm") { worst shouldBeLessThan tol }
        // one stretch a stage, in order; the cup 28 mm deep in stages of 3.5 mm
        s.stretches.map { it.stage } shouldBe s.stretches.indices.toList()
        s.stretches.size shouldBeGreaterThan 6
        val reach = plymeld.core.decide.Arrange.Reach(20.0, 40.0, 15.0, 35.0)
        SkinRead.headOver(w.text, reach, late = false) shouldBeLessThan 4.0
        SkinRead.headOver(w.text, reach, late = true) shouldBeGreaterThan 4.0
    }
})
