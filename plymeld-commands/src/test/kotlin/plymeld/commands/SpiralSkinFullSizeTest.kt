package plymeld.commands

import io.kotest.assertions.withClue
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.doubles.shouldBeGreaterThan
import io.kotest.matchers.doubles.shouldBeLessThan
import io.kotest.matchers.ints.shouldBeGreaterThan
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import plymeld.config.ConfigStack
import plymeld.core.check.CurvedCheck
import java.nio.file.Files

/**
 * Spiral skin (a prototype) on the full-size stand with a spherical cup ([CreaseModels.cupStand], 30 mm tall: its cup 73 mm
 * round at the rim, 28 mm deep, 42 deg steep there), on the test hardware with the skin 0.1 mm thick: the slice passes the
 * pre-print check, its skin lies on the sphere, it is one bead in eight stages, and a replay finds the head clear of what was
 * printed before each skin move (control: the stages laid a stage late do not). Run in a JVM of its own with a [HEAP] heap
 * ([SpiralSkinFullSize]), so the slow suites' shared test heap does not carry it. In the slow suites (tools/slow-suites.txt).
 */
class SpiralSkinFullSizeTest : StringSpec({
    "the full-size stand's spiral skin: checked, on the sphere, one bead in stages, the head clear; control: a stage late is not clear" {
        val java = ProcessHandle.current().info().command().orElseThrow()
        val p = ProcessBuilder(java, "-Xmx$HEAP", "-cp", System.getProperty("java.class.path"), "plymeld.commands.SpiralSkinFullSize")
            .redirectErrorStream(true).start()
        val out = p.inputStream.bufferedReader().readText()
        println("spiral-skin-full-size: " + out.lines().filter { it.startsWith("spiral-skin-full-size ") }.joinToString("; "))
        withClue(out.takeLast(4000)) { p.waitFor() shouldBe 0 }
        out shouldContain "spiral-skin-full-size passed"
    }
}) {
    companion object {
        /** The child's heap: four times the tests' own (512 MB, buildSrc's kotlin-conventions). Claude's choice. */
        const val HEAP = "2g"
    }
}

/** The child JVM's run of [SpiralSkinFullSizeTest]: a failed assertion ends it with an error and a nonzero exit. */
object SpiralSkinFullSize {
    @Suppress("UNUSED_PARAMETER")
    @JvmStatic fun main(args: Array<String>) {
        val ok = try { run(); true } catch (e: Throwable) { e.printStackTrace(System.out); false }
        System.out.flush()
        kotlin.system.exitProcess(if (ok) 0 else 1)
    }

    private fun run() {
        val session = SliceSession()
        val rSphere = 218.3 / 2
        val d = Files.createTempDirectory("plymeld-skin-full")
        Files.writeString(d.resolve("hw.toml"), TechniqueSamples.HARDWARE)
        Files.writeString(d.resolve("plan.toml"), TechniqueSamples.PLAN)
        Files.writeString(d.resolve("skin.toml"), "[plan.faces.sloped_top]\ntechnique = \"spiral_skin\"\n[plan.technique.spiral_skin]\nthickness = \"0.1 mm\"\n")
        Files.writeString(d.resolve("cup.stl"), TechniqueSamples.stl(CreaseModels.cupStand(30.0, 1.0)))
        val pr = Product(ConfigStack.load(listOf("hw.toml", "plan.toml", "skin.toml"), emptyList(), d), listOf(d.resolve("cup.stl")), null) { }
        val w = session.write(pr, d.resolve("cup.gcode"), { })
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
        val clear = SkinRead.headOver(w.text, reach, late = false)
        val late = SkinRead.headOver(w.text, reach, late = true)
        println("spiral-skin-full-size stretches ${s.stretches.size}, worst off the sphere $worst mm, head over $clear mm (a stage late: $late mm)")
        clear shouldBeLessThan 4.0
        late shouldBeGreaterThan 4.0
        println("spiral-skin-full-size passed; heap at most ${Runtime.getRuntime().maxMemory() / 1_000_000} MB")
    }
}
