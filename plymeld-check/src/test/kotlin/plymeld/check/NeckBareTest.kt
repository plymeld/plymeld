package plymeld.check

import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.shouldBe
import plymeld.check.catalog.Shapes
import plymeld.core.check.ModelCheck
import java.util.Locale

/**
 * The bare-outline rule judges an outline point only where the disc a line needs, set against it, lies inside the model
 * (ModelCheck.bareOf): a neck narrower than the narrowest place a line is laid in holds no line along its length, though
 * a disc that wide fits within the check's tolerance of it where the neck widens.
 *
 * A strip 25 x 5 mm, 0.2 mm layers, with a notch cut down from its back to 0.10 mm short of its front: its bottom flat for
 * 0.8 mm, its sides rising at 70 and 50 deg. Each side of the notch is walled by its own 0.44 mm loop, kept a line's
 * width (0.44 mm) from the notch's corner; the neck under the notch, 0.10 mm thick, gets no line, as the planner lays it
 * (narrower than plan.layer.walls.feature.min and the slicing tolerance a side, 0.175 mm here). Nothing refused. Judged
 * where a 0.175 mm disc fits within the tolerance (0.1 mm) of the point, the neck's two faces near its ends read as bare,
 * one stretch 0.88 mm long. Control: the notch's bottom 0.30 mm short of the front, a neck that holds a line and gets
 * none: refused.
 */
class NeckBareTest : StringSpec({
    val h = 0.2
    /** Filament (mm) per mm of a 0.44 mm line on a layer [h] thick: its cross-section h (w - h (1 - pi/4)) over a 1.75 mm filament's. */
    val e = h * (0.44 - h * (1 - Math.PI / 4)) / (Math.PI * 0.875 * 0.875)
    fun f(v: Double) = String.format(Locale.ROOT, "%.4f", v)
    val pull = 0.44; val len = 0.8; val aL = 70.0; val aR = 50.0

    /** The g-code and the model for a neck [neck] mm thick. */
    fun case(neck: Double): Pair<String, List<plymeld.mesh.TriangleSoup>> {
        val tipL = 110.0 - len / 2 to 105.0 + neck; val tipR = 110.0 + len / 2 to 105.0 + neck
        val xl = tipL.first - (110 - tipL.second) / Math.tan(Math.toRadians(aL)); val xr = tipR.first + (110 - tipR.second) / Math.tan(Math.toRadians(aR))
        val poly = listOf(100.0 to 105.0, 125.0 to 105.0, 125.0 to 110.0, xr to 110.0, tipR, tipL, xl to 110.0, 100.0 to 110.0)
        val parts = listOf(Shapes.prism(poly.map { doubleArrayOf(it.first, it.second) }, 0.0, 0.4))
        /** One side's loop 0.22 mm in along the notch's side ([a] deg, [sign] 1 left, -1 right): its top, and its corner with the front's, cut back to [pull] from the notch's corner. */
        fun side(a: Double, sign: Double): List<Pair<Double, Double>> {
            val tip = if (sign > 0) tipL else tipR
            val dx = -sign * Math.cos(Math.toRadians(a)); val dy = Math.sin(Math.toRadians(a))
            val ox = tip.first - 0.22 * sign * Math.sin(Math.toRadians(a)); val oy = tip.second - 0.22 * Math.cos(Math.toRadians(a))
            val tTop = (109.78 - oy) / dy; val tBot = (105.22 - oy) / dy
            val top = ox + tTop * dx to 109.78
            val cx = ox + tBot * dx
            if (Math.hypot(cx - tip.first, 105.22 - tip.second) >= pull) return listOf(top, cx to 105.22)
            var t = tTop; while (t > tBot && Math.hypot(ox + t * dx - tip.first, oy + t * dy - tip.second) > pull) t -= 0.001
            val bx = tip.first - sign * Math.sqrt(pull * pull - (105.22 - tip.second) * (105.22 - tip.second))
            return listOf(top, ox + t * dx to oy + t * dy, bx to 105.22)
        }
        val l = side(aL, 1.0); val r = side(aR, -1.0)
        val sb = StringBuilder("M83\nG28\nM109 S210\n")
        fun path(feature: String, pts: List<Pair<Double, Double>>) {
            sb.append("G1 E-0.8 F2400\nG1 X${f(pts[0].first)} Y${f(pts[0].second)} F18000\nG1 E0.8 F2400\n; FEATURE: $feature\n; LINE_WIDTH: 0.44\nG1 F3000\n")
            for (k in 1 until pts.size) sb.append("G1 X${f(pts[k].first)} Y${f(pts[k].second)} E${f(Math.hypot(pts[k].first - pts[k - 1].first, pts[k].second - pts[k - 1].second) * e)}\n")
        }
        for (z in listOf(0.2, 0.4)) {
            sb.append("; CHANGE_LAYER\n; Z_HEIGHT: ${f(z)}\n; LAYER_HEIGHT: ${f(h)}\nG1 Z${f(z + 0.2)} F600\nG1 Z${f(z)}\n")
            path("Outer wall", l + listOf(100.22 to 105.22, 100.22 to 109.78, l[0]))
            path("Outer wall", r.reversed() + listOf(124.78 to 109.78, 124.78 to 105.22, r.last()))
            path("Sparse infill", listOf(101.0 to 107.5, 106.0 to 107.5))
            path("Sparse infill", listOf(119.0 to 107.5, 124.0 to 107.5))
        }
        return sb.append("G1 E-0.8 F2400\nG1 Z2 F600\nM104 S0\n").toString() to parts
    }
    fun problems(neck: Double) = case(neck).let { (text, parts) ->
        // (hand-written layers with no solid top: topsLaid off)
        ModelCheck.check(text, parts, 0.0, featureMinMm = 0.175, infillMinMm = 0.88, slicingTolMm = 0.0125, endOverlap = 0.25, topsLaid = false) }

    "a neck narrower than a line's floor holds no line along it: nothing refused; control: a neck that holds one, bare, refused" {
        val thin = problems(0.10)
        val wide = problems(0.30)
        println("a neck 0.10 mm thick: ${thin.size} problem(s) $thin; 0.30 mm thick: ${wide.size} ${wide.take(1)}")
        thin shouldBe emptyList()
        wide.count { "no line beside it" in it } shouldBe 2
    }
})
