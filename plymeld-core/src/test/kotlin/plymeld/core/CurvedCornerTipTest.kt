package plymeld.core

import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.shouldBe
import plymeld.geom.Polygon

/**
 * A loop is mitred into an acute corner whose side curves away from the other edge (Walls.grown, DECISIONS 102). The
 * outline (µm): a block 8 mm wide and 6 mm tall whose bottom edge meets, at the origin, a side curving away from it: an
 * arc of 5 mm radius, its center outside the block, leaving the corner at 40 deg to the bottom edge and turning upright
 * 50 deg on. Walls of 0.44 mm on 0.08 mm layers (spacing 0.423 mm), three loops. The outline shrunk by the outer loop's
 * inset (half a line, its clip) has its corner at about 46 deg; the outer loop's fit, shrunk deeper, meets the side where
 * it is steeper and has its corner at about 51 deg, so the loop mitred from the fit stops short of the clip's corner.
 * Measured: the outer loops, the lines laid along the outline (an outer wall's open line), and how far the clip's corner
 * lies from the outer loop. Control: the tip read as reaching a corner only where the corner lies in it
 * (Walls.tipReachesCorner false): the loop beveled across the corner, the corner's tip a line along the outline, the
 * clip's corner farther than half a spacing from the loop.
 */
class CurvedCornerTipTest : StringSpec({
    val r = 5000.0; val start = Math.toRadians(40.0)
    val cx = -r * Math.sin(start); val cy = r * Math.cos(start)
    // the arc from upright (angle 0 round its center) down to the origin (angle start - 90 deg), 1 deg apart
    val arc = (0..50).map { k -> val t = Math.toRadians(-k.toDouble()); longArrayOf(Math.round(cx + r * Math.cos(t)), Math.round(cy + r * Math.sin(t))) }
    val top = arc[0]
    val xy = (listOf(longArrayOf(8000, 0), longArrayOf(8000, 6000), longArrayOf(top[0], 6000)) + arc.dropLast(1) + listOf(longArrayOf(0, 0)))
        .flatMap { it.toList() }.toLongArray()
    val outline = listOf(Polygon(xy).let { if (it.isCcw()) it else it.reversed() })
    val wo = 440L; val wi = 440L; val h = 80L; val tol = 13L
    val half = Walls.spacing(wo, h) / 2.0
    // the clip's corner: the bottom edge moved up half a line, the arc grown by half a line round its center
    val inset = wo / 2.0
    val tc = Math.asin((inset - cy) / (r + inset))
    val clipCorner = doubleArrayOf(cx + (r + inset) * Math.cos(tc), cy + (r + inset) * Math.sin(tc))
    fun walls(reach: Boolean): LayerWalls {
        Walls.tipReachesCorner = reach
        try {
            return Walls.arachne(outline, 3, wo, wi, h, 300, 150, 2.0, 300, 30.0, 60.0, toleranceUm = tol, endOverlap = 0.25, maxBeadUm = 880)
        } finally { Walls.tipReachesCorner = true }
    }
    /** How far [p] lies from the nearest edge of [loops] (µm). */
    fun distance(loops: List<Polygon>, p: DoubleArray): Double = loops.minOf { q -> (0 until q.size).minOf { e -> val f = (e + 1) % q.size
        val ax = q.x(e).toDouble(); val ay = q.y(e).toDouble(); val dx = q.x(f) - ax; val dy = q.y(f) - ay; val l2 = dx * dx + dy * dy
        val u = if (l2 == 0.0) 0.0 else (((p[0] - ax) * dx + (p[1] - ay) * dy) / l2).coerceIn(0.0, 1.0)
        Math.hypot(p[0] - ax - u * dx, p[1] - ay - u * dy) } }
    fun along(w: LayerWalls) = w.center.filter { Walls.alongOutline(it.xy, it.widths, outline) }

    "the outer loop is mitred into the corner, no line along the outline; control: beveled, the tip a line along the outline" {
        val w = walls(true)
        val d = distance(w.walls[0], clipCorner)
        val c = walls(false)
        val dc = distance(c.walls[0], clipCorner)
        println("clip's corner (%.0f, %.0f): %.0f um from the outer loop, %d line(s) along the outline; control %.0f um, %d line(s)".format(
            clipCorner[0], clipCorner[1], d, along(w).size, dc, along(c).size))
        w.walls[0].size shouldBe 1
        along(w) shouldBe emptyList()
        (d <= half) shouldBe true
        // the control: the corner's tip a line of its own along the outline, the loop beveled short of the corner
        (along(c).size >= 1) shouldBe true
        (dc > half) shouldBe true
    }
})
