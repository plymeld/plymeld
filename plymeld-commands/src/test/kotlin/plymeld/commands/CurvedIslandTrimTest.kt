package plymeld.commands

import io.kotest.assertions.withClue
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.collections.shouldNotBeEmpty
import io.kotest.matchers.doubles.shouldBeGreaterThan
import io.kotest.matchers.doubles.shouldBeLessThan
import io.kotest.matchers.shouldBe
import plymeld.config.ConfigStack
import plymeld.core.decide.CurvedIsland
import plymeld.core.decide.CurvedRegions
import java.nio.file.Files

/**
 * A curved island keeps only the top its layers can follow: on a concave cap deeper than the nozzle's height, the cells
 * within that height under the island's top. The catalog's stand with a spherical cup at half size ([CreaseModels]: its cup
 * 9 mm deep, the test head's nozzle 4 mm tall), read three ways:
 *
 * - the island's cells lie in the ring where the cup's surface is within the nozzle's height under the island's top
 *   (control: where no crease is read, an object laid per part, the island keeps the whole cup);
 * - its slice: in that ring, the topmost lines follow the cup's surface and are top surface, and the island's own layers lay
 *   nothing inside the ring but the flat layers' slivers beside it they take (CurvedIsland.handed; asserted to exist: the
 *   island's lines); control: the flat layers' slice lays the ring's top as level walls, and the island's measure read on
 *   every line of a layer reaches inside the ring by more;
 * - the plan's reading of what its layers lay along the surface (the decision's fact, the faces along its layers, seen or
 *   not) matches the area the slice's topmost lines cover with a Z that varies, within [AREA_SHARE].
 *
 * The surface is the model's sphere, worked out here (an independent reference: not the warp that laid the lines).
 */
class CurvedIslandTrimTest : StringSpec({
    val session = SliceSession()
    val scale = 0.5
    val rimR = CreaseModels.cupRimRadius(20.0, scale)
    val standR = rimR + 1.5 + 10.0
    val sphereR = 218.3 / 2 * scale
    val floor = 2.0 * scale
    val tris by lazy { CreaseModels.cupStand(20.0, scale) }
    /** The cup's surface at [rho] mm from its axis (above the model's bottom). */
    fun surfaceZ(rho: Double) = floor + sphereR - Math.sqrt(sphereR * sphereR - rho * rho)
    /** How far from the axis the cup's surface reaches height [z]. */
    fun radiusAt(z: Double) = Math.sqrt(sphereR * sphereR - (floor + sphereR - z).let { it * it })
    /** How much more a cell of the plan covers of the cup's surface at [rho] (the sphere's slope there). */
    fun secant(rho: Double) = sphereR / Math.sqrt(sphereR * sphereR - rho * rho)
    val nozzleMm = 4.0

    fun slice(plan: String, lock: Boolean): SliceSession.Written {
        val d = Files.createTempDirectory("plymeld-trim")
        Files.writeString(d.resolve("hw.toml"), TechniqueSamples.HARDWARE)
        Files.writeString(d.resolve("plan.toml"), TechniqueSamples.PLAN)
        Files.writeString(d.resolve("more.toml"), plan)
        Files.writeString(d.resolve("cup.stl"), TechniqueSamples.stl(tris))
        Files.writeString(d.resolve("isl.toml"), if (!lock) "" else "[plan.object.\"cup.stl\"]\nisland.cup.x = \"${standR + 20.0} mm\"\nisland.cup.y = \"$standR mm\"\n")
        val pr = Product(ConfigStack.load(listOf("hw.toml", "plan.toml", "more.toml", "isl.toml"), emptyList(), d), listOf(d.resolve("cup.stl")), null) { }
        return session.write(pr, d.resolve("cup.gcode"), { })
    }
    fun axisOf(w: SliceSession.Written) = w.plan.parts[0].bounds().let { b -> doubleArrayOf((b[0] + b[3]) / 2, (b[1] + b[4]) / 2) }

    val locked by lazy { slice("", true) }
    val flat by lazy { slice("[job]\nfaces.sloped_top.look = \"concentric_steps\"\n", false) }

    "the island keeps the cells within the nozzle's height under its top; control: where no crease is read it keeps the whole cup" {
        val soup = plymeld.mesh.TriangleSoup(FloatArray(tris.size * 9) { tris[it / 9][it % 9].toFloat() }, tris.size)
        fun resolve(crease: Double?) = CurvedIsland.resolve(listOf(soup), listOf(CurvedIsland.Lock("cup", standR + 20.0, standR)),
            CurvedRegions.Params(45.0, nozzleMm, 0.2, 0.08, minStartMm = 0.2, creaseDeg = crease), 0.2, 0.3).single()
        fun radii(isl: CurvedIsland) = isl.cells.map { c -> Math.hypot((c / isl.ny + 0.5) * isl.cellMm - standR, (c % isl.ny + 0.5) * isl.cellMm - standR) }
        val trimmed = resolve(25.0)
        val inner = radiusAt(trimmed.topMm - nozzleMm)
        println("trimmed: $trimmed; its cells from %.2f mm off the axis, the ring from %.2f mm".format(radii(trimmed).min(), inner))
        trimmed.bounded shouldBe true
        radii(trimmed).min() shouldBeGreaterThan inner - trimmed.cellMm
        // control: no crease read (an object laid per part): its whole loops, the cup's middle too
        radii(resolve(null)).min() shouldBeLessThan 5.0
    }

    "in the ring its layers follow, the topmost lines follow the surface and are top surface; the island lays nothing inside the ring but the slivers it takes; control: flat layers lay level walls there" {
        val isl = locked.plan.layout.techniques.single().islands.single()
        val inner = radiusAt(isl.topMm - nozzleMm); val outer = radiusAt(isl.topMm)
        // the zone the top layer lays: the ring, less a band at each edge where the walls along the line between the island's
        // layers and the flat ones (inside) and the strip under the crease (outside) lie
        val zoneIn = inner + EDGE_MM; val zoneOut = outer - EDGE_MM
        fun read(w: SliceSession.Written): Triple<Double, Double, List<String>> {
            val axis = axisOf(w); val tl = TopLines(w.text, CELL_MM)
            var n = 0; var skin = 0; var level = 0; val off = ArrayList<String>(); val dzs = ArrayList<Double>()
            for (t in tl.tops.values) {
                val rho = Math.hypot(t.x - axis[0], t.y - axis[1])
                if (rho < zoneIn || rho > zoneOut) continue
                n++
                val dz = t.z - surfaceZ(rho)
                if (t.varies) dzs += Math.abs(dz)
                if (t.varies && t.feature == "Top surface" && Math.abs(dz) <= SURFACE_MM) skin++ else if (off.size < 5) off += "(%.2f, %.2f) %s%s dz %+.3f".format(t.x, t.y, t.feature, if (t.varies) "" else " level", dz)
                if (!t.varies && "wall" in t.feature) level++
            }
            dzs.sort()
            if (dzs.isNotEmpty()) println("the topmost curved lines from the surface: median %.4f, 99 %% %.4f, most %.4f mm".format(dzs[dzs.size / 2], dzs[dzs.size * 99 / 100], dzs.last()))
            return Triple(skin.toDouble() / n, level.toDouble() / n, off)
        }
        val (skin, _, off) = read(locked)
        println("ring %.2f..%.2f mm: %.1f %% skinned by the island; not: %s".format(zoneIn, zoneOut, 100 * skin, off))
        withClue(off.joinToString("; ")) { skin shouldBeGreaterThan 0.9 }
        val (flatSkin, flatLevel, _) = read(flat)
        println("flat layers: %.1f %% skinned, %.1f %% level walls".format(100 * flatSkin, 100 * flatLevel))
        flatSkin shouldBeLessThan 0.1
        flatLevel shouldBeGreaterThan 0.5
        // the island's own layers: none of their lines inside the ring but in the slivers of the flat layers beside it it takes
        // (its region reaches half a survey cell past its cells, its walls lie within it, and a sliver is narrower than
        // CurvedIsland.sliverUm); asserted to exist
        val axis = axisOf(locked)
        val tl = TopLines(locked.text, CELL_MM)
        tl.islandPoints.shouldNotBeEmpty()
        val sliverMm = CurvedIsland.sliverUm(plymeld.model.SliceSettings.of(locked.setup, plymeld.model.Context(locked.plan.layout.objectIndex[0]))) / 1000.0
        val innermost = tl.islandPoints.minOf { Math.hypot(it[0] - axis[0], it[1] - axis[1]) }
        println("the island's lines from %.2f mm off the axis, the ring from %.2f, slivers up to %.2f mm wide".format(innermost, inner, sliverMm))
        innermost shouldBeGreaterThan inner - REGION_MM - sliverMm
        // control: the same reading of every line from the island's start up reaches inside the ring
        val all = TopLines(locked.text.lines().map { if (it.startsWith(";LAYER_CHANGE")) it + "\n" + plymeld.program.LayerStart.ISLAND_MARK else it }.joinToString("\n"), CELL_MM)
        all.islandPoints.minOf { Math.hypot(it[0] - axis[0], it[1] - axis[1]) } shouldBeLessThan inner - REGION_MM - sliverMm
    }

    "the plan's area along the island's layers matches the area the slice's topmost lines cover with a Z that varies" {
        val w = slice("[job]\nfaces.sloped_top.look = \"lines_follow_curve\"\n", false)
        val facts = w.plan.decisions.filter { it.step.startsWith("curved islands") }.flatMap { it.facts }
        val fact = facts.firstOrNull { "along its layers" in it } ?: error("no island's faces in the facts: $facts")
        val planned = Regex("along its layers \\(([0-9.]+) mm² of surface seen or not\\)").find(fact)!!.groupValues[1].toDouble()
        val axis = axisOf(w)
        var laid = 0.0
        for (t in TopLines(w.text, CELL_MM).tops.values) {
            val rho = Math.hypot(t.x - axis[0], t.y - axis[1])
            if (rho <= rimR && t.varies) laid += CELL_MM * CELL_MM * secant(rho)
        }
        println("along its layers: planned %.1f mm², laid %.1f mm² (%+.1f %%)".format(planned, laid, 100 * (laid / planned - 1)))
        (laid / planned - 1).let { Math.abs(it) } shouldBeLessThan AREA_SHARE
    }
}) {
    companion object {
        /** The grid the slice's topmost lines are read over (mm). */
        const val CELL_MM = 0.5
        /**
         * How far a topmost line may lie from the cup's sphere and still follow it (mm): the slicing tolerance (the test tool's bore / 32,
         * method.slicing.tolerance unset), the most a curved line's chord strays from the surface it is laid on, and as much
         * again for the model's facets off the sphere and the file's rounding.
         */
        const val SURFACE_MM = 2 * 0.4 / 32
        /** The band left out at each edge of the ring (mm): the walls along the line between the island's layers and the flat ones. */
        const val EDGE_MM = 1.5
        /** How far past its cells an island's region and walls reach (mm): half a survey cell, and a cell for the outline's corners. */
        const val REGION_MM = 1.0
        /** How far the plan's area along the island's layers may stand from what the slice lays (a share). */
        const val AREA_SHARE = 0.10
    }
}
