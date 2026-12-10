package plymeld.commands

import io.kotest.assertions.withClue
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.doubles.shouldBeLessThan
import io.kotest.matchers.ints.shouldBeGreaterThan
import io.kotest.matchers.ints.shouldBeLessThanOrEqual
import plymeld.config.ConfigStack
import java.nio.file.Files

/**
 * The catalog's stand with a spherical cup at full size (25 mm tall, 190 mm across; [CreaseModels]), its curved island locked
 * on the cup 30 mm off its middle, a crease bounding it, flat layers 0.11 mm, the travels inside an island kept hidden
 * (plan.mechanism.motion.no_retract_in_island). At this size the island's region's edge runs inside the model all round on
 * many of its layers, so that edge is walled by inner walls alone, one a side (plan.technique.curved.island.boundary.walls),
 * with no outer wall round the area it bounds: what the half-size stand of [CurvedIslandCreaseTest] never reaches. Read here:
 *
 * - the strings measure: such an area is an island to the travels by its closed inner loop (TravelRouter.islands), so the
 *   hidden travels inside it are no strings (read as over open air, they summed to tens of metres); asserted to exist: the
 *   island's layers, and hidden travels;
 * - the visible restarts: the line's inner walls are laid as a contour of their own (Planner's walls ordering), not among the
 *   inner walls of the nearest outer wall, whose travel to that outer wall crossed the walls laid between and retracted on
 *   the visible face (twice the restarts); control: the full count a side along the line (the setting at 3), which no
 *   layer walls by inner walls alone.
 *
 * The pre-print check of a slice this size needs more than the tests' heap; BoundaryWallsTest reads the walls along the line
 * where the check refused them. Slow (two full-size slices): in tools/slow-suites.txt.
 */
class CurvedIslandFullSizeTest : StringSpec({
    val session = SliceSession()
    val tris by lazy { CreaseModels.cupStand(25.0, 1.0) }
    fun slice(plan: String): SliceSession.Written {
        val d = Files.createTempDirectory("plymeld-crease-full")
        val half = (tris.maxOf { maxOf(it[0], it[3], it[6]) } - tris.minOf { minOf(it[0], it[3], it[6]) }) / 2
        Files.writeString(d.resolve("hw.toml"), TechniqueSamples.HARDWARE)
        Files.writeString(d.resolve("plan.toml"), TechniqueSamples.PLAN)
        Files.writeString(d.resolve("more.toml"), "[plan]\ntechnique.flat.layer.height = \"0.11 mm\"\nmechanism.adhesion.first_layer.height = \"0.2 mm\"\n" +
            "mechanism.motion.no_retract_in_island = \"true\"\n$plan")
        Files.writeString(d.resolve("cup.stl"), TechniqueSamples.stl(tris))
        Files.writeString(d.resolve("isl.toml"), "[plan.object.\"cup.stl\"]\nisland.cup.x = \"${half + 30.0} mm\"\nisland.cup.y = \"$half mm\"\n")
        val pr = Product(ConfigStack.load(listOf("hw.toml", "plan.toml", "more.toml", "isl.toml"), emptyList(), d), listOf(d.resolve("cup.stl")), null) { }
        return session.write(pr, d.resolve("cup.gcode"), { })
    }
    val one by lazy { slice("") }
    val three by lazy { slice("[plan.technique.curved.island]\nboundary.walls = \"3\"\n") }

    "an area walled along the line by inner walls alone is an island to the travels: the hidden travels inside it are no strings" {
        val s = one.prediction.strings!!
        withClue(s.words()) { s.openMm shouldBeLessThan 50.0 }
        // asserted to exist: the island's layers, and hidden travels
        one.text.lines().count { it.startsWith(plymeld.program.LayerStart.ISLAND_MARK) } shouldBeGreaterThan 20
        s.unretractedTravels shouldBeGreaterThan 100
    }

    "one wall a side along the line adds no restarts on the visible faces; control: the full count a side" {
        val n1 = one.prediction.strings!!.visibleRestarts; val n3 = three.prediction.strings!!.visibleRestarts
        withClue("visible restarts: one wall a side $n1, three $n3") { n1 shouldBeLessThanOrEqual n3 + n3 / 10 + 2 }
    }
})
