package plymeld.commands

import io.kotest.assertions.withClue
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.doubles.shouldBeLessThan
import io.kotest.matchers.ints.shouldBeGreaterThan
import io.kotest.matchers.ints.shouldBeLessThanOrEqual
import io.kotest.matchers.shouldBe
import plymeld.config.ConfigStack
import java.nio.file.Files
import kotlin.time.Duration.Companion.minutes

/**
 * The catalog's stand with a spherical cup at full size (25 mm tall, 190 mm across; [CreaseModels]), its curved island locked
 * on the cup 30 mm off its middle, bounded at the crease round the cup and where the cup lies deeper than the nozzle's
 * height under the island's top (a ring under the rim), the travels inside an island kept hidden
 * (plan.mechanism.motion.no_retract_in_island). Each at two resolutions, which must both pass: coarse (48 steps round, 12
 * rings down the cup) and fine (the cup's edges about 0.84 mm, some sixty times the faces): a model only finer slices as
 * well. Read here:
 *
 * - flat layers 0.11 mm. At this size the island's region's edge runs inside the model all round on many of its layers, so
 *   that edge is walled by inner walls alone, one a side (plan.technique.curved.island.boundary.walls), with no outer wall
 *   round the area it bounds: what the half-size stand of [CurvedIslandCreaseTest] never reaches.
 *   - the strings measure: such an area is an island to the travels by its closed inner loop (TravelRouter.islands), so the
 *     hidden travels inside it are no strings (read as over open air, they summed to tens of metres); asserted to exist:
 *     the island's layers, and hidden travels;
 *   - the visible restarts: the line's inner walls are laid as a contour of their own (Planner's walls ordering), not among
 *     the inner walls of the nearest outer wall, whose travel to that outer wall crossed the walls laid between and
 *     retracted on the visible face (twice the restarts); control: the full count a side along the line (the setting at
 *     3), which no layer walls by inner walls alone.
 * - flat layers 0.095 mm, over the test tool's thinnest 0.08: the island's start is no lower than the first layer's top,
 *   and where its own layers are thinnest the file's rounding may read them a µm under the plan's: the coarse stand's island's layers pass the pre-print
 *   check's curved rules (CurvedCheck reads a thickness to the file's rounding); the fine stand's reading needs more than
 *   the tests' heap, its island's start alone is read.
 *
 * And the stand 30 mm tall (its island trimmed to the ring under the rim, CurvedIsland.handed), in 0.095 mm flat layers:
 * the flat layers' part between the line and the cup rising beside it narrows to a sliver over a few layers, which goes to
 * the island; its visible restarts are within the flat plan's and [ISLAND_RESTARTS] (control: the slivers kept in the flat
 * layers, IncrementalSlicer.islandSlivers, laid in crumbs of loops, add more).
 *
 * The whole pre-print check of a slice this size needs more than the tests' heap (the model's check cuts the model at
 * every layer); BoundaryWallsTest reads the walls along the line where the check refused them. Slow (full-size slices):
 * in tools/slow-suites.txt.
 */
class CurvedIslandFullSizeTest : StringSpec({
    val session = SliceSession()
    // (the 30 mm stand's three slices, each let go once read)
    val session30 = SliceSession(keepSlicers = false)
    val resolutions = linkedMapOf<String, () -> List<DoubleArray>>(
        "coarse" to { CreaseModels.cupStand(25.0, 1.0, around = 48, cupRings = 12) },
        "fine" to { CreaseModels.cupStand(25.0, 1.0, edgeMm = 0.84) })
    fun slice(tris: List<DoubleArray>, flatMm: Double, plan: String): SliceSession.Written {
        val d = Files.createTempDirectory("plymeld-crease-full")
        val half = (tris.maxOf { maxOf(it[0], it[3], it[6]) } - tris.minOf { minOf(it[0], it[3], it[6]) }) / 2
        Files.writeString(d.resolve("hw.toml"), TechniqueSamples.HARDWARE)
        Files.writeString(d.resolve("plan.toml"), TechniqueSamples.PLAN)
        Files.writeString(d.resolve("more.toml"), "[plan]\ntechnique.flat.layer.height = \"$flatMm mm\"\nmechanism.adhesion.first_layer.height = \"0.2 mm\"\n" +
            "mechanism.motion.no_retract_in_island = \"true\"\n$plan")
        Files.writeString(d.resolve("cup.stl"), TechniqueSamples.stl(tris))
        Files.writeString(d.resolve("isl.toml"), "[plan.object.\"cup.stl\"]\nisland.cup.x = \"${half + 30.0} mm\"\nisland.cup.y = \"$half mm\"\n")
        val pr = Product(ConfigStack.load(listOf("hw.toml", "plan.toml", "more.toml", "isl.toml"), emptyList(), d), listOf(d.resolve("cup.stl")), null) { }
        return session.write(pr, d.resolve("cup.gcode"), { })
    }
    /** The 30 mm stand in 0.095 mm flat layers, its island locked 30 mm off its middle ([lock]) or the plan's own. */
    fun slice30(tris: List<DoubleArray>, plan: String, lock: Boolean): SliceSession.Written {
        val d = Files.createTempDirectory("plymeld-sliver")
        val half = (tris.maxOf { maxOf(it[0], it[3], it[6]) } - tris.minOf { minOf(it[0], it[3], it[6]) }) / 2
        Files.writeString(d.resolve("hw.toml"), TechniqueSamples.HARDWARE)
        Files.writeString(d.resolve("plan.toml"), TechniqueSamples.PLAN)
        Files.writeString(d.resolve("more.toml"), "[plan]\ntechnique.flat.layer.height = \"0.095 mm\"\nmechanism.adhesion.first_layer.height = \"0.2 mm\"\n$plan")
        Files.writeString(d.resolve("cup.stl"), TechniqueSamples.stl(tris))
        Files.writeString(d.resolve("isl.toml"), if (!lock) "" else "[plan.object.\"cup.stl\"]\nisland.cup.x = \"${half + 30.0} mm\"\nisland.cup.y = \"$half mm\"\n")
        val pr = Product(ConfigStack.load(listOf("hw.toml", "plan.toml", "more.toml", "isl.toml"), emptyList(), d), listOf(d.resolve("cup.stl")), null) { }
        return session30.write(pr, d.resolve("cup.gcode"), { })
    }

    /** What a 0.11 mm slice is read for, kept alone (a full-size slice's file and plan held on would crowd the tests' heap). */
    class Read(val strings: plymeld.gcode.StringRisk.Result, val islandLayers: Int)
    fun read(w: SliceSession.Written) = Read(w.prediction.strings!!, w.text.lines().count { it.startsWith(plymeld.program.LayerStart.ISLAND_MARK) })

    for ((res, model) in resolutions) {
        val one by lazy { read(slice(model(), 0.11, "")) }
        val three by lazy { read(slice(model(), 0.11, "[plan.technique.curved.island]\nboundary.walls = \"3\"\n")) }

        "$res: an area walled along the line by inner walls alone is an island to the travels: the hidden travels inside it are no strings" {
            val s = one.strings
            withClue(s.words()) { s.openMm shouldBeLessThan 50.0 }
            // asserted to exist: the island's layers, and hidden travels
            one.islandLayers shouldBeGreaterThan 10
            s.unretractedTravels shouldBeGreaterThan 10
        }

        "$res: one wall a side along the line adds no restarts on the visible faces; control: the full count a side" {
            val n1 = one.strings.visibleRestarts; val n3 = three.strings.visibleRestarts
            withClue("visible restarts: one wall a side $n1, three $n3") { n1 shouldBeLessThanOrEqual n3 + n3 / 10 + 2 }
        }

        // (the fine stand's reading of its island's layers, which warps the whole model, needs more than the tests' heap)
        val checked = res == "coarse"
        val thin = "$res: flat layers 0.095 mm: the island starts no lower than the first layer's top" + (if (checked) ", and its layers pass the curved rules" else "")
        thin {
            val w = slice(model(), 0.095, "")
            val isl = w.plan.layout.techniques.single().islands.single()
            println("$res, flat 0.095 mm: $isl")
            withClue("its start ${isl.startMm} mm") { (isl.startMm >= 0.2 - 1e-9) shouldBe true }
            if (checked) {
                // the pre-print check's reading of the island's layers in its warp (CurvedCheck.readIslands: the surface,
                // thickness, slope, and head rules); asserted to exist: the island's layers read
                val r = curvedRead(w.text, w.plan, w.setup, w.plan.parts.minOf { it.bounds()[2] })!!
                println("$res, flat 0.095 mm: ${r.curvedLayers} island layers read; ${r.problems.size} problem(s)")
                r.curvedLayers shouldBeGreaterThan 10
                withClue(r.problems.joinToString("\n")) { r.problems.shouldBeEmpty() }
            }
        }
    }

    // three full-size slices of the 30 mm stand: up to 608 s on a CI runner, past kotest's default 600 s; 20 min is
    // headroom over that, not a limit on how long it should take
    "30 mm stand: the slivers beside the line go to the island, its visible restarts within the flat plan's and the island's own; control: the slivers kept in the flat layers".config(timeout = 20.minutes) {
        val tris = CreaseModels.cupStand(30.0, 1.0)
        fun restarts(plan: String, lock: Boolean) = slice30(tris, plan, lock).prediction.strings!!.visibleRestarts
        val flat = restarts("[job]\nfaces.sloped_top.look = \"concentric_steps\"\n", false)
        val handed = restarts("", true)
        plymeld.core.IncrementalSlicer.islandSlivers = false
        val kept = try { restarts("", true) } finally { plymeld.core.IncrementalSlicer.islandSlivers = true }
        withClue("visible restarts: flat $flat, slivers handed over $handed, kept in the flat layers $kept") {
            handed shouldBeLessThanOrEqual flat + ISLAND_RESTARTS
            kept shouldBeGreaterThan flat + ISLAND_RESTARTS
        }
    }
}) {
    companion object {
        /**
         * The visible restarts the 30 mm stand's trimmed island may add to the flat plan's, slivers aside: its curved top
         * layer's top surface, laid in pieces round its ring, and its own layers' seams (52 with the slivers handed over),
         * with room. The slivers kept in the flat layers add several hundred.
         */
        const val ISLAND_RESTARTS = 80
    }
}
