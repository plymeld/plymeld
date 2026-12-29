package plymeld.mesh

import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.shouldBe
import java.util.Random

/**
 * The section cut's cap by ears ([SectionCut.triangulate]) gives the triangles of the plain reading, every side of every
 * corner's triangle measured for every point ([PlainEars]), in the same order, bit for bit: random outlines with holes, on a
 * coarse grid so that many points lie in a line and on corners' edges, and on a fine one. Control: ears that a point on their
 * far edge does not block are other triangles.
 */
class SectionEarsTest : StringSpec({
    /** A star-shaped outline round (cx, cy), counter-clockwise, its points on a grid of [step]. */
    fun ring(rnd: Random, n: Int, cx: Double, cy: Double, r0: Double, r1: Double, step: Double): DoubleArray {
        val out = ArrayList<Double>()
        for (k in 0 until n) {
            val a = 2 * Math.PI * k / n; val r = r0 + (r1 - r0) * rnd.nextDouble()
            val x = Math.round((cx + r * Math.cos(a)) / step) * step; val y = Math.round((cy + r * Math.sin(a)) / step) * step
            if (out.size >= 2 && out[out.size - 2] == x && out[out.size - 1] == y) continue
            out += x; out += y
        }
        return out.toDoubleArray()
    }
    fun reversed(r: DoubleArray) = DoubleArray(r.size) { k -> r[r.size - 2 - k / 2 * 2 + k % 2] }
    fun case(seed: Long): Pair<DoubleArray, List<DoubleArray>> {
        val rnd = Random(seed); val step = if (seed % 2 == 0L) 0.5 else 0.001
        val outer = ring(rnd, 24 + rnd.nextInt(60), 0.0, 0.0, 12.0, 20.0, step)
        val holes = List(rnd.nextInt(3)) { h -> reversed(ring(rnd, 6 + rnd.nextInt(8), if (h == 0) -4.0 else 4.0, 0.0, 1.5, 3.0, step)) }
        return outer to holes
    }
    /** The triangles as they come, or that the outline was refused. */
    fun taken(cut: ((Double, Double, Double, Double, Double, Double) -> Unit) -> Unit): List<Double>? {
        val out = ArrayList<Double>()
        return try { cut { a, b, c, d, e, f -> out += listOf(a, b, c, d, e, f) }; out } catch (_: IllegalArgumentException) { null }
    }

    "the ears are the plain reading's, in order, bit for bit; control: a wrong ear test's are not" {
        var cut = 0; var wrong = 0
        for (seed in 1L..400L) {
            val (outer, holes) = case(seed)
            for (sign in listOf(1.0, -1.0)) {
                val o = if (sign > 0) outer else reversed(outer).let { r -> DoubleArray(r.size) { r[it] } }
                val hs = if (sign > 0) holes else holes.map { reversed(it) }
                val plain = taken { PlainEars.triangulate(o, hs, sign, tri = it) }
                taken { SectionCut.triangulate(o, hs, sign, it) } shouldBe plain
                if (plain != null) cut++
                if (taken { PlainEars.triangulate(o, hs, sign, onEdgeFree = true, tri = it) } != plain) wrong++
            }
        }
        println("ears: $cut of 800 outlines cut, $wrong otherwise by the wrong test")
        (cut > 400) shouldBe true
        (wrong > 0) shouldBe true
    }
})

/** The ear cutting as it was first written: the reference. */
private object PlainEars {
    /** [onEdgeFree]: a point on a corner's far edge never blocks it (the control: a wrong ear test). */
    fun triangulate(outer: DoubleArray, holes: List<DoubleArray>, sign: Double, onEdgeFree: Boolean = false, tri: (Double, Double, Double, Double, Double, Double) -> Unit) {
        val total = outer.size / 2 + holes.sumOf { it.size / 2 + 2 }
        val x = DoubleArray(total); val y = DoubleArray(total); val prev = IntArray(total); val next = IntArray(total)
        var n = 0
        fun ring(l: DoubleArray): Int { val s = n; val k = l.size / 2
            for (i in 0 until k) { x[n] = l[2 * i]; y[n] = sign * l[2 * i + 1]; prev[n] = s + (i + k - 1) % k; next[n] = s + (i + 1) % k; n++ }   // mirrored when sign is -1: the outline counter-clockwise here
            return s }
        val start = ring(outer)
        fun cross(a: Int, b: Int, c: Int) = (x[b] - x[a]) * (y[c] - y[a]) - (y[b] - y[a]) * (x[c] - x[a])
        fun inTri(ax: Double, ay: Double, bx: Double, by: Double, cx: Double, cy: Double, px: Double, py: Double): Boolean {
            val d1 = (bx - ax) * (py - ay) - (by - ay) * (px - ax); val d2 = (cx - bx) * (py - by) - (cy - by) * (px - bx); val d3 = (ax - cx) * (py - cy) - (ay - cy) * (px - cx)
            return d1 >= 0 && d2 >= 0 && d3 >= 0
        }
        // holes, the one reaching furthest along u first: each is joined to the outline as it stands (earlier holes already in it)
        val holeRings = holes.map { ring(it) }
        fun out(a: Int, b: Int, c: Int) = tri(x[a], sign * y[a], x[b], sign * y[b], x[c], sign * y[c])
        val holeStarts = holeRings.map { s -> var best = s; var i = next[s]; while (i != s) { if (x[i] > x[best]) best = i; i = next[i] }; best }.sortedByDescending { x[it] }
        for (mNode in holeStarts) {
            val mx = x[mNode]; val my = y[mNode]
            // the outline's edge the ray from the hole's point along +u meets first
            var bestX = Double.POSITIVE_INFINITY; var cand = -1
            var i = start
            do {
                val j = next[i]
                if (y[i] == my && y[j] == my) {
                    // an edge along the ray: its nearer end ahead of the hole's point
                    for (e in intArrayOf(i, j)) if (x[e] >= mx && x[e] < bestX) { bestX = x[e]; cand = e }
                } else if ((y[i] > my) != (y[j] > my)) {
                    val ix = x[i] + (my - y[i]) * (x[j] - x[i]) / (y[j] - y[i])
                    if (ix >= mx && ix < bestX) { bestX = ix; cand = if (x[i] > x[j]) i else j }
                }
                i = j
            } while (i != start)
            require(cand >= 0) { "a hole of the section's cut lies outside its outline" }
            // a point of the outline inside the triangle (hole point, where the ray landed, the edge's end) hides that end: the one nearest the ray's direction is seen
            var bridge = cand; var bestTan = Double.POSITIVE_INFINITY
            val cx0 = x[cand]; val cy0 = y[cand]
            i = start
            do {
                if (i != cand && x[i] >= mx && (x[i] != cx0 || y[i] != cy0)) {
                    val hit = if (cy0 >= my) inTri(mx, my, bestX, my, cx0, cy0, x[i], y[i]) else inTri(mx, my, cx0, cy0, bestX, my, x[i], y[i])
                    if (hit) { val t = Math.abs(y[i] - my) / (x[i] - mx).coerceAtLeast(1e-300)
                        if (t < bestTan || (t == bestTan && x[i] < x[bridge])) { bestTan = t; bridge = i } }
                }
                i = next[i]
            } while (i != start)
            // several points of the outline may lie at that place (the ends of an earlier bridge): the one whose corner opens
            // toward the hole's point (the outline's inside is on its left: between the way on and the way back)
            run {
                val bx = x[bridge]; val by = y[bridge]
                fun opensToward(k: Int): Boolean {
                    val ox = x[next[k]] - bx; val oy = y[next[k]] - by; val ix = x[prev[k]] - bx; val iy = y[prev[k]] - by; val dx = mx - bx; val dy = my - by
                    val afterOut = ox * dy - oy * dx >= 0; val beforeIn = dx * iy - dy * ix >= 0
                    return if (ox * iy - oy * ix > 0) afterOut && beforeIn else afterOut || beforeIn
                }
                if (!opensToward(bridge)) { var k = start; do { if (x[k] == bx && y[k] == by && opensToward(k)) { bridge = k; break }; k = next[k] } while (k != start) }
            }
            // splice: ... bridge -> hole point -> round the hole -> hole point again -> bridge again -> ...
            val m2 = n; x[n] = mx; y[n] = my; n++
            val b2 = n; x[n] = x[bridge]; y[n] = y[bridge]; n++
            val afterBridge = next[bridge]; val beforeM = prev[mNode]
            next[bridge] = mNode; prev[mNode] = bridge
            next[beforeM] = m2; prev[m2] = beforeM
            next[m2] = b2; prev[b2] = m2
            next[b2] = afterBridge; prev[afterBridge] = b2
        }
        // ears: a corner turning the outline's way with no other point of the outline inside it
        var left = 0; run { var i = start; do { left++; i = next[i] } while (i != start) }
        // strict first (a point on the corner's far edge blocks it); with none left, points in a line may go (a triangle of
        // no area, which keeps the edges shared) and only a point strictly inside blocks; with none then, it is refused
        fun strictlyIn(ax: Double, ay: Double, bx: Double, by: Double, cx: Double, cy: Double, px: Double, py: Double): Boolean {
            val d1 = (bx - ax) * (py - ay) - (by - ay) * (px - ax); val d2 = (cx - bx) * (py - by) - (cy - by) * (px - bx); val d3 = (ax - cx) * (py - cy) - (ay - cy) * (px - cx)
            return d1 > 0 && d2 > 0 && d3 > 0
        }
        // the area a float's step makes over the outline's size: a few steps at its largest coordinate times its extent
        val sliver = run {
            var lo = Double.MAX_VALUE; var hi = -Double.MAX_VALUE; var big = 0.0
            for (i in 0 until n) { lo = minOf(lo, x[i], y[i]); hi = maxOf(hi, x[i], y[i]); big = maxOf(big, Math.abs(x[i]), Math.abs(y[i])) }
            8.0 * Math.ulp(big.toFloat()) * (hi - lo)
        }
        var at = start; var sinceCut = 0; var loose = false
        while (left > 3) {
            val a = prev[at]; val b = at; val c = next[at]
            val turn = cross(a, b, c)
            var ear = turn > 0 || (loose && turn == 0.0)
            if (ear && turn > 0) {
                var k = next[c]
                while (k != a) {
                    val same = (x[k] == x[a] && y[k] == y[a]) || (x[k] == x[b] && y[k] == y[b]) || (x[k] == x[c] && y[k] == y[c])
                    if (!same && cross(prev[k], k, next[k]) <= 0 &&
                        (if (loose || onEdgeFree) strictlyIn(x[a], y[a], x[b], y[b], x[c], y[c], x[k], y[k]) else inTri(x[a], y[a], x[b], y[b], x[c], y[c], x[k], y[k]))) { ear = false; break }
                    k = next[k]
                }
            }
            if (ear) {
                out(a, b, c)
                next[a] = c; prev[c] = a; left--; at = c; sinceCut = 0; loose = false
            } else {
                at = c; sinceCut++
                if (sinceCut > left) {
                    if (!loose) { loose = true; sinceCut = 0; continue }
                    // still none: two of the cut's points a float's step apart can cross the outline over itself by that much
                    // (a needle whose two sides swap at its tip). The corner of least area, when that area is within what
                    // such a step makes over the outline's size, is cut off as it is (a sliver, either way round); a corner
                    // of real area means the outline truly crosses itself, which is refused
                    var k = at; var least = at; var leastTurn = Double.MAX_VALUE
                    do { val t = Math.abs(cross(prev[k], k, next[k])); if (t < leastTurn) { leastTurn = t; least = k }; k = next[k] } while (k != at)
                    require(leastTurn <= sliver) { "the section's cut could not be closed (its outline crosses itself): the model's surface is not a clean closed surface there" }
                    val a2 = prev[least]; val c3 = next[least]
                    out(a2, least, c3)
                    next[a2] = c3; prev[c3] = a2; left--; at = c3; sinceCut = 0; loose = false
                }
            }
        }
        val a = prev[at]; val c = next[at]
        out(a, at, c)
    }
}
