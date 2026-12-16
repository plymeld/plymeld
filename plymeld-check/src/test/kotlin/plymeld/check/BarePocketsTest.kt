package plymeld.check

import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.shouldBe
import plymeld.check.catalog.Shapes
import plymeld.check.catalog.Slicing
import plymeld.core.MultiFilament
import plymeld.geom.Polygon
import plymeld.model.SliceSettings

/**
 * Pockets of two filaments' walls that meet at a junction between parts are judged together (MultiFilament.wallsBeside,
 * Walls.wideBeside). A wedge of one filament, its tip 53 deg, points at a slab of the same filament, 0.02 mm short of it;
 * a block of a second filament fills the rest round them (0.08 mm layers, 0.44 mm lines, three walls). The wedge's outer
 * loop, mitred into the tip, stops short of it, round, and leaves a pocket about 0.17 mm across: under the narrowest place
 * a line is laid in (feature.min 0.15 mm and the slicing tolerance a side, 0.175 mm), so alone it is a corner void. The
 * block's walls leave the two corners either side of the tip, about 0.13 mm each, as bare. Together they are one hole
 * about 0.25 mm wide, closed in by walls, which the pre-print check refuses. Judged with the block's bare ground, the
 * wedge's pocket gets a line: nothing refused. Control: each filament's pockets judged alone, the hole refused.
 *
 * And each filament reads the others' first build alone, so the order the groups are planned in changes nothing. The same
 * wedge tilted 10 deg makes one of the block's corners beside the tip 53.5 deg, a tip of the block's own (mitred, sharper
 * than 60 deg) whose pocket meets the wedge's: both filaments' walls are built again there. With the two filaments'
 * groups in either order, each filament's paths are the same. Control: each group reading the groups before it as built
 * again (MultiFilament.pocketsInSequence): the first group's new line fills the pocket the second then reads, and the
 * two orders give different paths.
 */
class BarePocketsTest : StringSpec({
    val cx = 100.0; val cy = 100.0; val tipY = cy - 3 + 0.02; val top = cy + 5
    fun p(x: Double, y: Double) = doubleArrayOf(x, y)
    /** The wedge (tip, then its two feet on the top face), its axis [tilt] deg from upright, and the block round it. */
    fun wedge(tilt: Double): Pair<List<DoubleArray>, List<DoubleArray>> {
        val xL = cx + (top - tipY) * Math.tan(Math.toRadians(tilt - 26.5)); val xR = cx + (top - tipY) * Math.tan(Math.toRadians(tilt + 26.5))
        return listOf(p(cx, tipY), p(xR, top), p(xL, top)) to
            listOf(p(cx - 6, cy - 3), p(cx + 6, cy - 3), p(cx + 6, top), p(xR, top), p(cx, tipY), p(xL, top), p(cx - 6, top))
    }
    val slabAt = listOf(p(cx - 6, cy - 5), p(cx + 6, cy - 5), p(cx + 6, cy - 3), p(cx - 6, cy - 3))

    "a tip's pocket and the other filament's corners beside it, one hole together: given a line; control: judged alone, refused" {
        for (tilt in listOf(0.0, 10.0)) {
            val (wedgeAt, blockAt) = wedge(tilt)
            val parts = listOf(Shapes.prism(wedgeAt, 0.0, 0.4), Shapes.prism(blockAt, 0.0, 0.4), Shapes.prism(slabAt, 0.0, 0.4))
            val together = Slicing.sliceCheck(Slicing.write(parts, Slicing.WALLS))
            MultiFilament.pocketsBeside = false
            val apart = try { Slicing.sliceCheck(Slicing.write(parts, Slicing.WALLS)) } finally { MultiFilament.pocketsBeside = true }
            val beside = together.problems; val alone = apart.problems
            println("tilt $tilt deg: judged together: ${beside.size} problem(s) $beside, laid twice ${together.laidTwice.spots} spot(s) " +
                "${together.laidTwice.areaMm2} mm2; alone (control): ${alone.size} ${alone.take(1)}, laid twice ${apart.laidTwice.spots} spot(s) ${apart.laidTwice.areaMm2} mm2")
            beside shouldBe emptyList()
            (alone.count { "a hole inside the walls" in it } > 0) shouldBe true
            // the line laid into the hole lies on no other: nothing more laid twice than with each filament's pockets alone
            (together.laidTwice.spots <= apart.laidTwice.spots) shouldBe true
            (together.laidTwice.areaMm2 <= apart.laidTwice.areaMm2 + 1e-9) shouldBe true
        }
    }

    val s by lazy { SliceSettings.of(testSetup("plan.layer.walls.outer.line.width" to "0.44 mm", "plan.layer.walls.inner.line.width" to "0.44 mm",
        "plan.layer.walls.thickness" to "1.32 mm", "plan.support.enabled" to false)) }
    fun poly(pts: List<DoubleArray>) = Polygon(LongArray(2 * pts.size) { k -> Math.round(pts[k / 2][k % 2] * 1000) })
    val tops = longArrayOf(200, 280, 360)
    fun layers(vararg ps: List<DoubleArray>) = ps.map { pts -> tops.map { listOf(poly(pts)) } }
    fun paths(r: MultiFilament.Result, spool: String) = r.filaments.single { it.spool == spool }.layers.map { l ->
        l.paths.map { "${it.feature} ${it.xy.contentToString()}" }.sorted() }

    "one filament lays the line into a hole both filaments' tips meet at, the one holding more of it; control: every such filament, both" {
        val (wedgeAt, blockAt) = wedge(10.0)
        fun plan() = MultiFilament.plan(s, layers(wedgeAt, blockAt, slabAt), listOf("spool 1", "spool 2", "spool 1"), listOf(0, 1, 2), tops, "spool 1")
        MultiFilament.pocketsBeside = false
        val alone = try { plan() } finally { MultiFilament.pocketsBeside = true }
        /** The filaments whose paths the pockets read beside change, [one] filament to a hole or not. */
        fun changed(one: Boolean): List<String> {
            MultiFilament.oneLinePerHole = one
            val r = try { plan() } finally { MultiFilament.oneLinePerHole = true }
            return listOf("spool 1", "spool 2").filter { paths(r, it) != paths(alone, it) }
        }
        val one = changed(true); val every = changed(false)
        println("filaments laying into the hole: one to a hole $one; every filament with a tip there (control) $every")
        one shouldBe listOf("spool 2")
        every shouldBe listOf("spool 1", "spool 2")
    }

    "each filament's paths do not depend on which filament's group is planned first; control: read in sequence, they do" {
        val (wedgeAt, blockAt) = wedge(10.0)
        /** Whether both filaments' paths are the same with the groups in either order, [inSequence] or not. */
        fun sameBothOrders(inSequence: Boolean): Boolean {
            MultiFilament.pocketsInSequence = inSequence
            try {
                val a = MultiFilament.plan(s, layers(wedgeAt, blockAt, slabAt), listOf("spool 1", "spool 2", "spool 1"), listOf(0, 1, 2), tops, "spool 1")
                val b = MultiFilament.plan(s, layers(blockAt, wedgeAt, slabAt), listOf("spool 2", "spool 1", "spool 1"), listOf(1, 0, 2), tops, "spool 1")
                (a.filaments.map { it.spool } == b.filaments.map { it.spool }) shouldBe false
                return listOf("spool 1", "spool 2").all { paths(a, it) == paths(b, it) }
            } finally { MultiFilament.pocketsInSequence = false }
        }
        val together = sameBothOrders(false)
        val inSequence = sameBothOrders(true)
        println("the same paths in either order: read together $together; in sequence (control) $inSequence")
        together shouldBe true
        inSequence shouldBe false
    }
})
