package plymeld.commands

import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.collections.shouldNotBeEmpty
import io.kotest.matchers.shouldBe
import plymeld.commands.TechniqueSamples.box
import plymeld.commands.TechniqueSamples.stl
import java.nio.file.Files
import java.nio.file.Path

/**
 * Support's speeds (`plan.support.speed`, `plan.support.interface.speed`), read from the g-code that `plymeld slice` writes
 * for a T (a 10 x 10 x 10 mm post under a 30 x 10 x 4 mm bar, support locked on under the bar's two undersides).
 *
 * The machine prints at 100 mm/s and bridges at 20 mm/s, values set here so the expected feeds come from the test, not from
 * the code under test; the lines above the first layer, with arcs and the slow-down for the minimum layer time off (it
 * would scale the feeds by each layer's time). At 100 mm/s the filament's melt cap is above every support line's flow.
 *
 * - Both unset: every interface line at the bridge speed, every body line at the machine's print speed.
 * - The body's speed set: only the body's lines move to it. The interface's set: only the interface's lines move.
 * - Set above the machine's print speed: the lines at the print speed, and the pre-print check accepts the file.
 * - Set for an object (`plan.object.<key>.support.speed`): its body's lines move (a part's is refused: ScopesTest).
 *
 * Control: the writer's interface rule changed back to the machine's print speed makes the first case fail (run by hand
 * when the rule was written; the interface lines then print at 100 mm/s).
 */
class SupportSpeedTest : StringSpec({
    val root = Path.of("..").toAbsolutePath().normalize()
    val cfs = Files.newDirectoryStream(root.resolve("test-models/config"), "0*.toml").use { it.map { p -> p.toString() }.sorted() }
    val d = Files.createTempDirectory("plymeld-support-speed")
    val tee = d.resolve("tee.stl").also { Files.writeString(it, stl(box(-5.0, -5.0, 0.0, 5.0, 5.0, 10.0) + box(-15.0, -5.0, 10.0, 15.0, 5.0, 14.0))) }
    // the undersides as laid: wave overhangs (the bundled underside technique) reach the T's bar whole, and with the switch
    // on would lay it with no support (WaveOverhangReachTest)
    val fixed = arrayOf("plan.pose=as-given", "plan.placement=center", "plan.support.enabled=true", "plan.faces.under.technique=as_laid",
        "hardware.machine.example-corexy.motion.print.speed=100 mm/s", "plan.mechanism.motion.bridge.speed=20 mm/s",
        "hardware.machine.example-corexy.firmware.arcs=false", "hardware.filament.pla-white.cooling.slowdown.enabled=false")

    /** The slice's exit code, what it said, and its g-code's lines (empty when it wrote none). */
    fun slice(cf: List<Path>, vararg cv: String): Triple<Int, String, List<String>> {
        val out = Files.createTempDirectory(d, "out").resolve("tee.gcode")
        val said = StringBuilder()
        val code = Commands.invoke(listOf("slice") + (cfs + cf.map { it.toString() }).flatMap { listOf("-cf", it) } + (fixed + cv).flatMap { listOf("-cv", it) } +
            listOf("-m", tee.toString(), "-o", out.toString()), { said.appendLine(it) })
        return Triple(code, said.toString(), if (Files.exists(out)) Files.readAllLines(out) else emptyList())
    }

    /** Every feed (mm/s, rounded to 0.1) the support's body and interface lines are laid at above the first layer. */
    class Feeds(val body: Set<Double>, val face: Set<Double>)
    /** [Feeds] of a slice with the config files [cf] after the test config's, and the values [cv]. */
    fun feeds(vararg cv: String, cf: List<Path> = emptyList()): Feeds {
        val (code, said, g) = slice(cf, *cv)
        if (code != 0) println(said)
        code shouldBe 0
        val runs = LineRuns.runs(g).filter { it.layer > 1 }
        fun of(feature: String) = runs.filter { it.feature == feature }.flatMap { it.feeds }.map { Math.round(it * 10) / 10.0 }.toSet()
        return Feeds(of("Support"), of("Support interface")).also { it.body.shouldNotBeEmpty(); it.face.shouldNotBeEmpty() }
    }

    "unset: the interface at the bridge speed, the body at the machine's print speed" {
        val f = feeds()
        f.face shouldBe setOf(20.0)
        f.body shouldBe setOf(100.0)
    }

    "each set moves only its own lines" {
        val body = feeds("plan.support.speed=45 mm/s")
        body.body shouldBe setOf(45.0)
        body.face shouldBe setOf(20.0)
        val face = feeds("plan.support.interface.speed=10 mm/s")
        face.face shouldBe setOf(10.0)
        face.body shouldBe setOf(100.0)
    }

    "set above the machine's print speed: laid at the print speed, and the file is accepted" {
        val f = feeds("plan.support.speed=150 mm/s", "plan.support.interface.speed=150 mm/s")
        f.body shouldBe setOf(100.0)
        f.face shouldBe setOf(100.0)
    }

    "set for the object, only its body's lines move" {
        val own = d.resolve("object.toml").also { Files.writeString(it, "[plan.object.\"tee.stl\".support]\nspeed = \"45 mm/s\"\n") }
        val f = feeds(cf = listOf(own))
        f.body shouldBe setOf(45.0)
        f.face shouldBe setOf(20.0)
    }
})
