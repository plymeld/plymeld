package plymeld.check

import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.shouldBe
import plymeld.check.catalog.Shapes
import plymeld.core.check.ModelCheck
import java.util.Locale

/**
 * The bare-outline rule reads a line by its own width (ModelCheck.bareOf): a line wider than the walls' usual one covers
 * the outline beside it as far as its bead reaches.
 *
 * A 10 mm square, 0.2 mm layers, with a notch 4 mm wide and 5 mm deep cut up from its front; along the notch's top edge
 * three lines end on it, upright: a band's line 0.73 mm wide in the middle, its round end 0.065 mm short of the edge, and
 * two 0.44 mm lines 0.72 mm either side, the rest of the outline walled by a 0.44 mm loop. Read by its own width, the
 * middle line covers the edge to 0.41 mm either side of it, where the lines beside it take over: nothing refused. Read as
 * a 0.44 mm line, the rule found the edge bare 0.24 to 0.40 mm either side of it, and the two places, with no line between
 * them by that reading, one stretch longer than a line. Control: the middle line left out, the edge bare between the two
 * beside it: refused.
 */
class BareOutlineReachTest : StringSpec({
    val h = 0.2
    /** Filament (mm) per mm of line [w] wide on a layer [h] thick: its cross-section h (w - h (1 - pi/4)) over a 1.75 mm filament's. */
    fun e(w: Double) = h * (w - h * (1 - Math.PI / 4)) / (Math.PI * 0.875 * 0.875)
    fun f(v: Double) = String.format(Locale.ROOT, "%.4f", v)
    val square = listOf(105.0 to 105.0, 108.0 to 105.0, 108.0 to 110.0, 112.0 to 110.0, 112.0 to 105.0, 115.0 to 105.0, 115.0 to 115.0, 105.0 to 115.0)
    val parts = listOf(Shapes.prism(square.map { doubleArrayOf(it.first, it.second) }, 0.0, 0.4))
    fun gcode(middle: Double?): String {
        val sb = StringBuilder("M83\nG28\nM109 S210\n")
        fun path(feature: String, w: Double, pts: List<Pair<Double, Double>>) {
            sb.append("G1 E-0.8 F2400\nG1 X${f(pts[0].first)} Y${f(pts[0].second)} F18000\nG1 E0.8 F2400\n; FEATURE: $feature\n; LINE_WIDTH: $w\nG1 F3000\n")
            for (k in 1 until pts.size) {
                val (x0, y0) = pts[k - 1]; val (x1, y1) = pts[k]
                sb.append("G1 X${f(x1)} Y${f(y1)} E${f(Math.hypot(x1 - x0, y1 - y0) * e(w))}\n")
            }
        }
        for (z in listOf(0.2, 0.4)) {
            sb.append("; CHANGE_LAYER\n; Z_HEIGHT: ${f(z)}\n; LAYER_HEIGHT: ${f(h)}\nG1 Z${f(z + 0.2)} F600\nG1 Z${f(z)}\n")
            // the loop round the outline, open along the notch's top edge between x 109 and 111
            path("Outer wall", 0.44, listOf(109.0 to 110.22, 107.78 to 110.22, 107.78 to 105.22, 105.22 to 105.22, 105.22 to 114.78,
                114.78 to 114.78, 114.78 to 105.22, 112.22 to 105.22, 112.22 to 110.22, 111.0 to 110.22))
            // the three lines ending on the notch's top edge: the middle one's round end 0.065 mm short of it
            path("Outer wall", 0.44, listOf(109.28 to 112.0, 109.28 to 110.22))
            if (middle != null) path("Outer wall", middle, listOf(110.0 to 112.0, 110.0 to 110.0 + middle / 2 + 0.065))
            path("Outer wall", 0.44, listOf(110.72 to 112.0, 110.72 to 110.22))
            path("Sparse infill", 0.44, listOf(106.0 to 113.0, 114.0 to 113.0))
        }
        return sb.append("G1 E-0.8 F2400\nG1 Z2 F600\nM104 S0\n").toString()
    }
    // (hand-written layers with no solid top: topsLaid off)
    fun problems(text: String) = ModelCheck.check(text, parts, 0.0, featureMinMm = 0.175, infillMinMm = 0.88, slicingTolMm = 0.0125, endOverlap = 0.25, topsLaid = false)

    "a line wider than the walls' usual one covers the outline as far as its bead reaches; control: the line left out, refused" {
        val wide = problems(gcode(0.73))
        val none = problems(gcode(null))
        println("a band's line 0.73 mm wide ending on the edge: ${wide.size} problem(s) $wide; left out: ${none.size} $none")
        wide shouldBe emptyList()
        none.count { "no line beside it" in it } shouldBe 2
    }
})
