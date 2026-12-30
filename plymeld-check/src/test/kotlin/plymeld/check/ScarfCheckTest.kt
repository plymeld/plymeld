package plymeld.check

import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.shouldBe
import plymeld.core.check.ModelCheck
import plymeld.mesh.TriangleSoup
import java.util.Locale

/** A box from (x0, y0) to (x1, y1), [hMm] tall. */
private fun box(x0: Double, y0: Double, x1: Double, y1: Double, hMm: Double): TriangleSoup {
    val c = listOf(doubleArrayOf(x0, y0), doubleArrayOf(x1, y0), doubleArrayOf(x1, y1), doubleArrayOf(x0, y1))
    val t = ArrayList<FloatArray>()
    fun p(k: Int, z: Double) = floatArrayOf(c[k % 4][0].toFloat(), c[k % 4][1].toFloat(), z.toFloat())
    for (k in 0 until 4) { t += p(k, 0.0) + p(k + 1, 0.0) + p(k + 1, hMm); t += p(k, 0.0) + p(k + 1, hMm) + p(k, hMm) }
    t += p(0, 0.0) + p(2, 0.0) + p(1, 0.0); t += p(0, 0.0) + p(3, 0.0) + p(2, 0.0)
    t += p(0, hMm) + p(1, hMm) + p(2, hMm); t += p(0, hMm) + p(2, hMm) + p(3, hMm)
    val out = FloatArray(t.size * 9); for ((k, a) in t.withIndex()) System.arraycopy(a, 0, out, k * 9, 9)
    return TriangleSoup(out, t.size)
}

/**
 * A scarf seam's two passes are read as one line (ModelCheck.scarfJoined). A scarf seam lays the outer wall's start as a
 * ramp, from under the layer's top up to it with its plastic rising, and lays that stretch again at the loop's end, at the
 * top with its plastic falling: each pass as wide as the line and as thick as its share of the layer. Read alone on the
 * layer's thickness, each pass's plastic per mm read as a bead a fraction of the line's width, and the ground between the
 * ramp and the wall inside it as a hole: refused, with nothing missing from the print.
 *
 * A 10 mm square, 0.2 mm layers, 0.44 mm lines: an outer loop whose first 5 mm rise from a quarter of the layer to its top,
 * laid again at the end over them, and an inner loop 0.12 mm clear of it (narrower than the narrowest place a line is
 * laid in, 0.17 mm here: no line belongs there). The two passes read as one line: nothing refused. Control: the ramp
 * alone, its closing pass left out (a ramp a quarter of the layer thick at its start, really that thin), a hole refused
 * beside it on each layer.
 */
class ScarfCheckTest : StringSpec({
    val h = 0.2; val w = 0.44
    /** Filament (mm) per mm of line [t] thick and [w] wide: its cross-section t (w - t (1 - pi/4)) over a 1.75 mm filament's. */
    fun e(t: Double) = t * (w - t * (1 - Math.PI / 4)) / (Math.PI * 0.875 * 0.875)
    val outer = w / 2; val inner = outer + w + 0.12
    fun f(v: Double) = String.format(Locale.ROOT, "%.4f", v)
    fun gcode(closing: Boolean): String {
        val sb = StringBuilder("M83\nG28\nM109 S210\n")
        for (z in listOf(0.2, 0.4)) {
            val bottom = z - h
            sb.append("; CHANGE_LAYER\n; Z_HEIGHT: ${f(z)}\n; LAYER_HEIGHT: ${f(h)}\nG1 E-0.8 F2400\nG1 Z${f(z + 0.2)} F600\n")
            // the outer loop: the ramp along the front, 10 steps of 0.5 mm, from a quarter of the layer to its top
            val y = 105 + outer
            sb.append("G1 X${f(105 + outer)} Y${f(y)} F18000\nG1 Z${f(bottom + h / 4)}\nG1 E0.8 F2400\n; FEATURE: Outer wall\n; LINE_WIDTH: $w\nG1 F3000\n")
            val ts = DoubleArray(11) { k -> h / 4 + (h - h / 4) * k / 10 }
            for (k in 1..10) sb.append("G1 X${f(105 + outer + 0.5 * k)} Y${f(y)} Z${f(bottom + ts[k])} E${f(0.5 * e((ts[k - 1] + ts[k]) / 2))}\n")
            // the rest of the loop at the layer's top, full
            val c = listOf(115 - outer to y, 115 - outer to 115 - outer, 105 + outer to 115 - outer, 105 + outer to y)
            var px = 105 + outer + 5.0; var py = y
            for ((cx, cy) in c) { sb.append("G1 X${f(cx)} Y${f(cy)} E${f(Math.hypot(cx - px, cy - py) * e(h))}\n"); px = cx; py = cy }
            // the closing pass over the ramp, at the top: the rest of the line's plastic
            if (closing) for (k in 1..10) sb.append("G1 X${f(105 + outer + 0.5 * k)} Y${f(y)} E${f(0.5 * (e(h) - e((ts[k - 1] + ts[k]) / 2)))}\n")
            // the inner loop
            sb.append("G1 E-0.8 F2400\nG1 X${f(105 + inner)} Y${f(105 + inner)} F18000\nG1 E0.8 F2400\n; FEATURE: Inner wall\n; LINE_WIDTH: $w\nG1 F3000\n")
            val ci = listOf(115 - inner to 105 + inner, 115 - inner to 115 - inner, 105 + inner to 115 - inner, 105 + inner to 105 + inner)
            px = 105 + inner; py = 105 + inner
            for ((cx, cy) in ci) { sb.append("G1 X${f(cx)} Y${f(cy)} E${f(Math.hypot(cx - px, cy - py) * e(h))}\n"); px = cx; py = cy }
            sb.append("G1 E-0.8 F2400\n; FEATURE: Sparse infill\nG1 X107 Y110 F18000\nG1 E0.8 F2400\nG1 X113 Y110 E${f(6 * e(h))} F6000\n")
        }
        return sb.append("G1 E-0.8 F2400\nG1 Z2 F600\nM104 S0\n").toString()
    }
    val parts = listOf(box(105.0, 105.0, 115.0, 115.0, 0.4))
    // (hand-written layers with no solid top: topsLaid off)
    fun problems(text: String) = ModelCheck.check(text, parts, 0.0, featureMinMm = 0.17, infillMinMm = 2 * w, slicingTolMm = 0.0125, endOverlap = 0.25, topsLaid = false)

    "a scarf seam's ramp and the pass over it are one line: nothing refused; control: the ramp alone, a hole refused beside it" {
        val joined = problems(gcode(closing = true))
        val alone = problems(gcode(closing = false))
        println("scarf seam: ${joined.size} problem(s) $joined; the ramp alone: ${alone.size} $alone")
        joined shouldBe emptyList()
        alone.count { "a hole inside the walls" in it } shouldBe 2
    }

    // the check lists its first problems and counts the rest (ModelCheck.Result.unlisted): listed and unlisted together
    // are every problem found, whatever the cap; control: a cap over the count lists them all, none unlisted
    "the problems past those the check lists are counted: the count is exact over the cap; control: under it, all listed" {
        fun all(max: Int) = ModelCheck.checkAll(gcode(closing = false), parts, 0.0, maxProblems = max, featureMinMm = 0.17, infillMinMm = 2 * w,
            slicingTolMm = 0.0125, endOverlap = 0.25)
        val capped = all(1)
        val under = all(ModelCheck.LISTED)
        println("the ramp alone, listing 1: ${capped.problems.size} listed, ${capped.unlisted} unlisted; listing ${ModelCheck.LISTED}: ${under.problems.size}, ${under.unlisted}")
        under.problems.size shouldBe 2
        under.unlisted shouldBe 0
        capped.problems shouldBe under.problems.take(1)
        capped.unlisted shouldBe 1
    }
})
