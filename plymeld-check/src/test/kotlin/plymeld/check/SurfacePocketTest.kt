package plymeld.check

import io.kotest.assertions.withClue
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.shouldBe
import plymeld.check.catalog.Models
import plymeld.check.catalog.Shapes
import plymeld.check.catalog.Slicing
import plymeld.core.check.ModelCheck
import plymeld.geom.Polygon
import plymeld.mesh.Slicer
import plymeld.model.SliceSettings
import java.util.Locale

/**
 * The ground a top surface leaves bare, read by the pre-print check's hole rule (HoleCheck) and by a reading of the test's
 * own ([Bare]: at each point, how far the nearest line's edge and the model's outline lie, from the g-code's lines and the
 * mesh's cut alone; the farthest is the largest circle that fits in what no line covers). Two shapes whose tops end in
 * corners a pattern's lines do not reach: a wedge narrowing to a point with its top in round rings (concentric-inside-out:
 * no ring reaches the ground's narrow end, between the walls' last line and the first ring), and a square with its top in a
 * spiral (archimedeanchords: a corner past the last turn). In each the test's reading finds a pocket wider than the check
 * allows; the check reads the same width there, to two cells of its grid, and refuses the file, naming the top surface
 * beside it. Read as an infill's gap, by design, as ground a surface's line borders was, the pocket passed unseen: the
 * wedge's top layer read 0.10 mm where 0.38 mm lies bare.
 *
 * Control for the test's own reading: the pocket with a line laid over it reads under the limit.
 */
class SurfacePocketTest : StringSpec({
    val cx = Models.CX; val cy = Models.CY
    fun p(x: Double, y: Double) = doubleArrayOf(x, y)
    /** A top: its pattern, its shape, and the window (x0, y0, x1, y1) round its corner, clear of the outline's own corner (bare past the outer loop's round turn). */
    class Case(val name: String, val pattern: String, val shape: List<DoubleArray>, val at: DoubleArray)
    val cases = listOf(
        Case("wedge, rings", "concentric-inside-out", listOf(p(cx - 7, cy), p(cx + 6, cy - 3.5), p(cx + 6, cy + 3.5)), doubleArrayOf(cx - 2.0, cy - 0.7, cx + 0.5, cy + 0.7)),
        Case("square, spiral", "archimedeanchords", Shapes.rect(cx - 5, cy - 5, cx + 5, cy + 5), doubleArrayOf(cx + 2.5, cy + 2.5, cx + 4.2, cy + 4.2)))

    for (c in cases) "${c.name}: the check reads the pocket in the top's corner as wide as it is, and refuses it" {
        val w = Slicing.write(listOf(Shapes.prism(c.shape, 0.0, 1.2)), Slicing.WALLS, "plan.layer.top.pattern" to c.pattern)
        val st = SliceSettings.of(w.setup)
        val top = WallCoverage.read(w.g, st.filamentDiameterMm, st.flowRatio).layers.last()
        val zBase = w.plan.parts.minOf { it.bounds()[2] }
        val section = Slicer.slice(w.plan.parts[0], doubleArrayOf(top.z - top.h / 2 + zBase))[0].loops
        val own = Bare.widest(top.segs, section, c.at)
        val m = ModelCheck.marks(w.g, w.plan.parts, zBase, listOf(top.z), featureMinMm = (st.minFeatureUm + 2 * st.resolutionUm) / 1000.0,
            infillMinMm = 2 * st.innerWallWidthUm / 1000.0, slicingTolMm = st.resolutionUm / 1000.0, endOverlap = st.infillWallOverlap).single()
        val refused = Slicing.problems(w).filter { it.startsWith(String.format(Locale.ROOT, "layer at z %.3f: a hole inside the walls", top.z)) }
        println(String.format(Locale.ROOT, "%s: bare by the test's own reading: %s; by the check: %.3f mm at %.2f, %.2f (limit %.3f mm); %s", c.name, own, m.holeWidthMm, m.holeX, m.holeY, m.holeLimitMm, refused))
        top.segs.any { it.feature == "Top surface" } shouldBe true
        withClue("the test's own reading $own against the check's limit ${m.holeLimitMm}") { (own.widthMm > m.holeLimitMm) shouldBe true }
        withClue("the check's reading ${m.holeWidthMm} mm against $own") { (Math.abs(m.holeWidthMm - own.widthMm) <= 2 * CELL_MM) shouldBe true }
        (Math.hypot(m.holeX - own.x, m.holeY - own.y) <= 0.1) shouldBe true
        refused.size shouldBe 1
        ("top surface" in refused[0]) shouldBe true
        // control: a line laid over the pocket, and the test's reading no longer finds it
        val filled = Bare.widest(top.segs + WallCoverage.Seg(own.x - 0.3, own.y, own.x + 0.3, own.y, 0.6, "Top surface", 0, 0, 0.0, 0), section, c.at)
        println("${c.name}, a line laid over it (control): $filled")
        (filled.widthMm < m.holeLimitMm) shouldBe true
    }
}) {
    /** The largest circle in the ground a layer's lines leave bare inside the model's cut. */
    private object Bare {
        class Spot(val widthMm: Double, val x: Double, val y: Double) { override fun toString() = String.format(Locale.ROOT, "%.3f mm at %.2f, %.2f", widthMm, x, y) }

        /** The widest in the window [at] (x0, y0, x1, y1), its middle read on points [STEP_MM] apart: [segs] each as wide as its plastic, its ends round. */
        fun widest(segs: List<WallCoverage.Seg>, section: List<Polygon>, at: DoubleArray): Spot {
            val near = segs.filter { maxOf(it.x0, it.x1) > at[0] - 1 && minOf(it.x0, it.x1) < at[2] + 1 && maxOf(it.y0, it.y1) > at[1] - 1 && minOf(it.y0, it.y1) < at[3] + 1 }
            var best = Spot(0.0, Double.NaN, Double.NaN)
            var y = at[1]
            while (y <= at[3]) {
                var x = at[0]
                while (x <= at[2]) {
                    var clear = Double.MAX_VALUE; var inside = false
                    for (q in section) for (i in 0 until q.size) {
                        val ax = q.x(i) / 1000.0; val ay = q.y(i) / 1000.0; val bx = q.x((i + 1) % q.size) / 1000.0; val by = q.y((i + 1) % q.size) / 1000.0
                        if ((ay > y) != (by > y) && x < ax + (y - ay) / (by - ay) * (bx - ax)) inside = !inside
                        clear = minOf(clear, distance(x, y, ax, ay, bx, by))
                    }
                    if (inside) for (s in near) { clear = minOf(clear, distance(x, y, s.x0, s.y0, s.x1, s.y1) - s.w / 2); if (clear <= best.widthMm / 2) break }
                    if (inside && 2 * clear > best.widthMm) best = Spot(2 * clear, x, y)
                    x += STEP_MM
                }
                y += STEP_MM
            }
            return best
        }
        private fun distance(x: Double, y: Double, ax: Double, ay: Double, bx: Double, by: Double): Double {
            val dx = bx - ax; val dy = by - ay; val l2 = dx * dx + dy * dy
            val u = if (l2 == 0.0) 0.0 else (((x - ax) * dx + (y - ay) * dy) / l2).coerceIn(0.0, 1.0)
            return Math.hypot(x - ax - u * dx, y - ay - u * dy)
        }
    }
    private companion object {
        /** The step between the test's points (mm): the test's. */
        const val STEP_MM = 0.01
        /** The check's grid (HoleCheck.CELL_MM), whose reading of a width is good to about one cell a side. */
        const val CELL_MM = 0.025
    }
}
