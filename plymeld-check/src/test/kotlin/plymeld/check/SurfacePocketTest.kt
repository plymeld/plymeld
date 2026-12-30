package plymeld.check

import io.kotest.assertions.withClue
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.shouldBe
import plymeld.check.catalog.Models
import plymeld.check.catalog.Shapes
import plymeld.check.catalog.Slicing
import plymeld.core.check.ModelCheck
import plymeld.mesh.Slicer
import plymeld.model.SliceSettings
import java.util.Locale

/**
 * The pockets in a top surface's corners, read by the pre-print check's hole rule (HoleCheck) and by the tests' own reading
 * ([Bare]: the largest circle that fits in what no line covers). Two shapes whose tops end in corners a pattern's lines do
 * not reach: a wedge narrowing to a point with its top in round rings (concentric-inside-out), and a square with its top in a
 * spiral (archimedeanchords: a corner past the last turn).
 *
 * As written, the lines laid in such ground (the walls' middle line running on into the tip, a short arc, a line down what
 * the fill leaves) leave none wider than the check allows, by either reading, and nothing is refused.
 *
 * Control: with the lines over the pocket left out, the tests' reading finds a pocket wider than the check allows; the check reads the same width there, to two cells of its grid, and
 * refuses the file, naming the top surface beside it. Read as an infill's gap, by design, as ground a surface's line borders
 * was once read, the pocket would pass unseen.
 */
class SurfacePocketTest : StringSpec({
    val cx = Models.CX; val cy = Models.CY
    fun p(x: Double, y: Double) = doubleArrayOf(x, y)
    /** A top: its pattern, its shape, the window (x0, y0, x1, y1) round its corner, clear of the outline's own corner (bare past the outer loop's round turn), and the circle (its middle and radius) the lines laid in the corner pass through. */
    class Case(val name: String, val pattern: String, val shape: List<DoubleArray>, val at: DoubleArray, val x: Double, val y: Double, val rMm: Double)
    val cases = listOf(
        Case("wedge, rings", "concentric-inside-out", listOf(p(cx - 7, cy), p(cx + 6, cy - 3.5), p(cx + 6, cy + 3.5)), doubleArrayOf(cx - 2.0, cy - 0.7, cx + 0.5, cy + 0.7), 99.2, 100.0, 0.3),
        Case("square, spiral", "archimedeanchords", Shapes.rect(cx - 5, cy - 5, cx + 5, cy + 5), doubleArrayOf(cx + 2.5, cy + 2.5, cx + 4.2, cy + 4.2), 103.54, 103.54, 0.2))

    for (c in cases) "${c.name}: no pocket is left in the top's corner; control: with the lines laid in it left out, the check reads it as wide as it is, and refuses it" {
        val w = Slicing.write(listOf(Shapes.prism(c.shape, 0.0, 1.2)), Slicing.WALLS, "plan.layer.top.pattern" to c.pattern)
        val st = SliceSettings.of(w.setup)
        val zBase = w.plan.parts.minOf { it.bounds()[2] }
        class Read(val own: Bare.Spot, val check: ModelCheck.LayerMarks, val refused: List<String>, val surface: Boolean)
        fun read(g: String): Read {
            val top = WallCoverage.read(g, st.filamentDiameterMm, st.flowRatio).layers.last()
            val section = Slicer.slice(w.plan.parts[0], doubleArrayOf(top.z - top.h / 2 + zBase))[0].loops
            val m = ModelCheck.marks(g, w.plan.parts, zBase, listOf(top.z), featureMinMm = (st.minFeatureUm + 2 * st.resolutionUm) / 1000.0,
                infillMinMm = 2 * st.innerWallWidthUm / 1000.0, slicingTolMm = st.resolutionUm / 1000.0, endOverlap = st.infillWallOverlap).single()
            return Read(Bare.widest(top.segs, section, c.at), m, Slicing.problems(w, g).filter { it.startsWith(String.format(Locale.ROOT, "layer at z %.3f: a hole inside the walls", top.z)) },
                top.segs.any { it.feature == "Top surface" })
        }
        val laid = read(w.g)
        val open = read(Bare.withoutLinesOver(w.g, laid.check.z, c.x, c.y, c.rMm, setOf("Top surface", "Inner wall")))
        for ((n, r) in listOf("as written" to laid, "without the lines in the corner (control)" to open))
            println(String.format(Locale.ROOT, "%s, %s: bare by the tests' own reading: %s; by the check: %.3f mm at %.2f, %.2f (limit %.3f mm); %s", c.name, n, r.own, r.check.holeWidthMm, r.check.holeX, r.check.holeY, r.check.holeLimitMm, r.refused))
        laid.surface shouldBe true
        withClue("as written, ${laid.own} against the check's limit ${laid.check.holeLimitMm}") { (laid.own.widthMm <= laid.check.holeLimitMm) shouldBe true }
        laid.refused shouldBe emptyList()
        withClue("without the lines, ${open.own} against the check's limit ${open.check.holeLimitMm}") { (open.own.widthMm > open.check.holeLimitMm) shouldBe true }
        withClue("the check's reading ${open.check.holeWidthMm} mm against ${open.own}") { (Math.abs(open.check.holeWidthMm - open.own.widthMm) <= 2 * CELL_MM) shouldBe true }
        // (the same place, or its mirror image across the shape's middle line: a pocket each side of it)
        (Math.hypot(open.check.holeX - open.own.x, Math.abs(open.check.holeY - cy) - Math.abs(open.own.y - cy)) <= 0.1) shouldBe true
        open.refused.size shouldBe 1
        ("top surface" in open.refused[0]) shouldBe true
    }
}) {
    private companion object {
        /** The check's grid (HoleCheck.CELL_MM), whose reading of a width is good to about one cell a side. */
        const val CELL_MM = 0.025
    }
}
