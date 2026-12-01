package plymeld.core

import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.shouldBe
import plymeld.geom.Polygon

/**
 * A dot beside another part is left out only where its line as laid is shorter than the outer wall's width (Planner
 * .leftOutAsDot, DECISIONS 74). The outlines (µm): one part a triangle whose acute corner (34 deg) lies on the object's
 * surface (its bottom side), the other part along the triangle's long side; the object's outline the two together. A
 * line along the corner's middle, as the walls lay it: 0.44 mm wide where it starts, the narrowest line (0.3 mm) at its
 * tip end, 0.57 mm long, 0.13 mm of it reaching into the walls it meets, so its own length (0.436 mm) falls just short of
 * its width (0.444 mm).
 *  - laid 0.57 mm, longer than the outer wall's width (0.44 mm): it walls the surface along about 0.8 mm (its ends' beads
 *    included), which the other part, a line's width and more behind the surface, does not: kept. Control: read as
 *    before (any length laid), it is left out;
 *  - a true dot, the same corner's line laid 0.27 mm: left out (as before).
 */
class DotBesidePartTest : StringSpec({
    val part = listOf(Polygon(longArrayOf(-3000, 0, 0, 0, -3000, 2000)).let { if (it.isCcw()) it else it.reversed() })
    val other = listOf(Polygon(longArrayOf(0, 0, 2000, 0, 2000, 3000, -3000, 3000, -3000, 2000)).let { if (it.isCcw()) it else it.reversed() })
    val surface = listOf(Polygon(longArrayOf(-3000, 0, 2000, 0, 2000, 3000, -3000, 3000)))
    val minBead = 300L; val outerWidth = 440L
    // along the corner's bisector: points t from its tip, their distance to either side 0.2898 t, the line's half-width
    fun at(t: Double) = longArrayOf(Math.round(-0.9571 * t), Math.round(0.2898 * t))
    val line = CenterLine(at(766.0) + at(480.0) + at(200.0), longArrayOf(444, 300, 300), reachUm = 130.0)
    val dot = CenterLine(at(766.0) + at(500.0), longArrayOf(444, 300))

    "a line laid longer than the outer wall is kept; control: read as before, it is left out" {
        val own = Planner.polylineLength(line.xy) - line.reachUm
        // the surface it walls: its vertices' reach along the bottom side, each half its width either way
        val walled = (0 until 3).maxOf { line.xy[2 * it] + line.widths[it] / 2 } - (0 until 3).minOf { line.xy[2 * it] - line.widths[it] / 2 }
        println("corner line: own ${"%.0f".format(own)} um, width ${line.maxWidthUm} um, laid ${"%.0f".format(Planner.polylineLength(line.xy))} um, walls $walled um of the surface")
        (own < line.maxWidthUm) shouldBe true
        (walled > outerWidth) shouldBe true
        Planner.leftOutAsDot(line, line, part, other, surface, minBead, outerWidth) shouldBe false
        Planner.leftOutAsDot(line, line, part, other, surface, minBead, outerWidth, laidAtMostALine = false) shouldBe true
    }
    "a dot laid shorter than the outer wall is left out" {
        (Planner.polylineLength(dot.xy) < outerWidth) shouldBe true
        Planner.leftOutAsDot(dot, dot, part, other, surface, minBead, outerWidth) shouldBe true
    }
})
