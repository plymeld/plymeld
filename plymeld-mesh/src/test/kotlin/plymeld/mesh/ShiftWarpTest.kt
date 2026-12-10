package plymeld.mesh

import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.doubles.plusOrMinus
import io.kotest.matchers.shouldBe

/**
 * The shifted warp of a curved island (ShiftWarp). A rounded top: a cap 3 mm tall over a disc of radius 6 mm (top 13
 * at the center, 10 at its rim), the band from 6 to 13 mm, the dip the band's top less the cap's top inside the disc, 0
 * outside. Control: the proportional Warp over the same band squeezes a column
 * whose top barely clears the start to nothing; the shifted one never thins a layer below 1 - the largest dip / the band.
 */
class ShiftWarpTest : StringSpec({
    val zs = 6.0; val zTop = 13.0
    fun top(x: Double, y: Double): Double { val r2 = x * x + y * y; return if (r2 >= 36.0) Double.NaN else 10.0 + 3.0 * (1 - r2 / 36.0) }
    val w = ShiftWarp(zs, zTop) { x, y -> top(x, y).let { if (it.isNaN()) 0.0 else zTop - it } }

    "the cap's top lands on the band's flat top; every point round-trips; off the island nothing moves" {
        for (k in 0..30) {
            val x = -5.5 + k * 0.37; val y = 0.25 * k - 3.0
            val t = top(x, y)
            if (t.isNaN()) continue
            (Math.abs(w.warp(x, y, t) - zTop) < 1e-9) shouldBe true
            for (z in listOf(0.0, 5.9, 6.0, 7.3, 9.9, t)) (Math.abs(w.unwarp(x, y, w.warp(x, y, z)) - z) < 1e-9) shouldBe true
        }
        w.warp(10.0, 0.0, 9.0) shouldBe 9.0
        w.unwarp(10.0, 0.0, 9.0) shouldBe 9.0
        // below the start nothing moves anywhere
        w.warp(0.0, 0.0, 5.0) shouldBe 5.0
    }

    "a layer thins by at most the largest dip over the band, never to nothing; the proportional warp squeezes the rim (the control)" {
        val dMax = zTop - 10.0                         // the dip at the cap's rim
        var thinnest = 1.0
        for (k in 0..60) { val x = -6.0 + k * 0.2; thinnest = minOf(thinnest, w.thicknessFactor(x, 0.0)) }
        (thinnest >= 1 - dMax / (zTop - zs) - 1e-9) shouldBe true              // never below 1 - 3/7: 0.571
        (thinnest < 1 - 2.5 / (zTop - zs)) shouldBe true                      // and it does thin near the rim (dip over 2.5 mm there)
        // the proportional warp, the same band, at a column whose top is 0.05 mm above the start
        val prop = Warp(zs, zTop) { _, _ -> zs + 0.05 }
        (prop.thicknessFactor(0.0, 0.0) < 0.01) shouldBe true                // 0.05 / 7
        (thinnest > 0.5) shouldBe true
    }

    // a warp moves vertices: a triangle longer than the warp's feature took, between its corners, a shift the warp does not
    // have there (the Benchy's bow, its walls short of the hull's outline). Split to the feature, it follows it
    "warpSoup splits what lies over the warp's region to its feature: a face's top edge follows the dip; control: by its corners alone it does not" {
        // a vertical face 10 mm long along x, z 0..12, under a dip of 3 sin(pi x / 10) mm (0 at its ends, 3 at its middle)
        val face = floatArrayOf(0f, 0f, 0f, 10f, 0f, 0f, 10f, 0f, 12f, 0f, 0f, 0f, 10f, 0f, 12f, 0f, 0f, 12f)
        val soup = TriangleSoup(face, 2)
        fun dip(x: Double, @Suppress("UNUSED_PARAMETER") y: Double) = 3 * Math.sin(Math.PI * x.coerceIn(0.0, 10.0) / 10)
        fun topAt5(ws: TriangleSoup): Double {        // the warped face's top edge at x 5: the highest z of a vertex there
            var best = Double.NEGATIVE_INFINITY
            for (t in 0 until ws.count) for (c in 0 until 3) if (Math.abs(ws.x(t, c) - 5.0) < 0.13) best = maxOf(best, ws.z(t, c).toDouble())
            return best
        }
        val split = ShiftWarp(6.0, 13.0, 0.25, doubleArrayOf(-1.0, -1.0, 11.0, 1.0)) { x, y -> dip(x, y) }
        val warped = split.warpSoup(soup)
        // the top edge at x 5 warped as the warp has it there: 12 + 3 x (12 - 6) / 7
        topAt5(warped) shouldBe (split.warp(5.0, 0.0, 12.0) plusOrMinus 0.01)
        (warped.count > 100) shouldBe true
        // the control: the same warp by its corners alone (no feature given), a straight edge from end to end, 12 at x 5
        val corners = ShiftWarp(6.0, 13.0) { x, y -> dip(x, y) }.warpSoup(soup)
        corners.count shouldBe 2
        (split.warp(5.0, 0.0, 12.0) - 12.0 > 2.0) shouldBe true
        // a triangle off the region (farther from it than its edges are long), or all under the start, is left whole
        ShiftWarp(6.0, 13.0, 0.25, doubleArrayOf(25.0, 25.0, 35.0, 35.0)) { x, y -> dip(x, y) }.warpSoup(soup).count shouldBe 2
        ShiftWarp(13.0, 14.0, 0.25, doubleArrayOf(-1.0, -1.0, 11.0, 1.0)) { x, y -> dip(x, y) }.warpSoup(soup).count shouldBe 2
    }

    // whether an edge is split is the edge's own, so the soup stays closed (a T-junction opens the slices), and a large face
    // with the region inside it, none of its edges near, is split too (its longest edge's box grown by its length meets it)
    "subdivided keeps a closed soup closed and splits a large face over the region; control: one triangle split alone is seen open" {
        // a box 40 x 40 x 10 mm, its top two triangles; the region a 4 mm square in the top's middle, a dip of 1 mm there
        val box = box(40f, 40f, 10f)
        val w = ShiftWarp(5.0, 12.0, 0.25, doubleArrayOf(18.0, 18.0, 22.0, 22.0)) { x, y -> maxOf(0.0, 1.0 - Math.hypot(x - 20, y - 20) / 2) }
        openEdges(box) shouldBe 0
        val split = w.subdivided(box)
        (split.count > 200) shouldBe true
        openEdges(split) shouldBe 0
        // every triangle of the top reaching into the region split to the feature, none spanning it
        var longest = 0.0; var inRegion = 0
        for (t in 0 until split.count) {
            if ((0 until 3).any { split.z(t, it) < 10f }) continue
            val xs = (0 until 3).map { split.x(t, it).toDouble() }; val ys = (0 until 3).map { split.y(t, it).toDouble() }
            if (xs.max() < 18.0 || xs.min() > 22.0 || ys.max() < 18.0 || ys.min() > 22.0) continue
            inRegion++
            for (c in 0 until 3) longest = maxOf(longest, Math.hypot(xs[c] - xs[(c + 1) % 3], ys[c] - ys[(c + 1) % 3]))
        }
        (inRegion > 100) shouldBe true
        (longest <= 0.25 + 1e-6) shouldBe true
        // the top at the region's middle follows the dip there
        val warped = w.warpSoup(box)
        var best = Double.NEGATIVE_INFINITY
        for (t in 0 until warped.count) for (c in 0 until 3) if (Math.hypot(warped.x(t, c) - 20.0, warped.y(t, c) - 20.0) < 0.2) best = maxOf(best, warped.z(t, c).toDouble())
        best shouldBe (w.warp(20.0, 20.0, 10.0) plusOrMinus 0.01)
        // the control: the box with one triangle split at an edge's middle, its neighbor across that edge left whole
        val c = box.coords
        val m = FloatArray(3) { (c[it] + c[3 + it]) / 2 }
        val halves = floatArrayOf(c[0], c[1], c[2], m[0], m[1], m[2], c[6], c[7], c[8], m[0], m[1], m[2], c[3], c[4], c[5], c[6], c[7], c[8])
        val opened = TriangleSoup(halves + c.copyOfRange(9, box.count * 9), box.count + 1)
        (openEdges(opened) > 0) shouldBe true
    }
}) {
    companion object {
        /** A closed box [sx] x [sy] x [sz] mm from the origin, two triangles a face, wound outward. */
        fun box(sx: Float, sy: Float, sz: Float): TriangleSoup {
            val v = arrayOf(floatArrayOf(0f, 0f, 0f), floatArrayOf(sx, 0f, 0f), floatArrayOf(sx, sy, 0f), floatArrayOf(0f, sy, 0f),
                floatArrayOf(0f, 0f, sz), floatArrayOf(sx, 0f, sz), floatArrayOf(sx, sy, sz), floatArrayOf(0f, sy, sz))
            val f = intArrayOf(0, 2, 1, 0, 3, 2, 4, 5, 6, 4, 6, 7, 0, 1, 5, 0, 5, 4, 1, 2, 6, 1, 6, 5, 2, 3, 7, 2, 7, 6, 3, 0, 4, 3, 4, 7)
            return TriangleSoup(FloatArray(f.size * 3) { v[f[it / 3]][it % 3] }, f.size / 3)
        }

        /** How many of [soup]'s edges (its corners to the µm) belong to one triangle only: 0 for a closed soup. */
        fun openEdges(soup: TriangleSoup): Int {
            val count = HashMap<List<Long>, Int>()
            fun key(t: Int, c: Int) = listOf(Math.round(soup.x(t, c) * 1000.0), Math.round(soup.y(t, c) * 1000.0), Math.round(soup.z(t, c) * 1000.0))
            for (t in 0 until soup.count) for (c in 0 until 3) {
                val a = key(t, c); val b = key(t, (c + 1) % 3)
                val e = if (a.toString() < b.toString()) a + b else b + a
                count[e] = (count[e] ?: 0) + 1
            }
            return count.values.count { it == 1 }
        }
    }
}
