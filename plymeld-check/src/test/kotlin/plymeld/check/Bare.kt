package plymeld.check

import plymeld.geom.Polygon
import java.util.Locale

/**
 * The ground a layer's lines leave bare inside the model's cut, read by the tests' own geometry: at each point, how far the
 * nearest line's edge and the model's outline lie, from the g-code's lines and the mesh's cut alone (no grid of cells, no
 * code of the pre-print check's or the planner's).
 */
internal object Bare {
    /** The step between the points read (mm): the tests'. */
    const val STEP_MM = 0.01

    class Spot(val widthMm: Double, val x: Double, val y: Double) { override fun toString() = String.format(Locale.ROOT, "%.3f mm at %.2f, %.2f", widthMm, x, y) }

    /** The largest circle in bare ground with its middle in the window [at] (x0, y0, x1, y1), read on points [STEP_MM] apart: [segs] each as wide as its plastic, its ends round. */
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

    /** What lies bare along the rays from a middle: the [widestMm] stretch on any, at ([x], [y]), the area of all ([mm2]), and the most two lines beside each other on a ray lie over each other ([overMm]). */
    class Rays(val widestMm: Double, val x: Double, val y: Double, val mm2: Double, val overMm: Double) {
        override fun toString() = String.format(Locale.ROOT, "%.4f mm at %.2f, %.2f; %.4f mm2 in all; lines up to %.3f mm over the next", widestMm, x, y, mm2, overMm) }

    /**
     * The ground of [section] (µm) the lines [segs] leave bare on rays from ([cx], [cy]), [stepMm] apart at the section's
     * farthest point: each line as wide as its plastic, its ends round; [counts]: the lines whose overlaps are read, farther
     * than [pastMm] from the middle.
     */
    fun rays(segs: List<WallCoverage.Seg>, section: List<Polygon>, cx: Double, cy: Double, pastMm: Double, stepMm: Double = 0.05, counts: (WallCoverage.Seg) -> Boolean): Rays {
        val far = section.maxOf { p -> (0 until p.size).maxOf { Math.hypot(p.x(it) / 1000.0 - cx, p.y(it) / 1000.0 - cy) } }
        val n = Math.ceil(2 * Math.PI * far / stepMm).toInt(); val on = Array(n) { ArrayList<WallCoverage.Seg>() }
        for (s in segs) {
            val a = Math.atan2(s.y0 - cy, s.x0 - cx); val d = Math.IEEEremainder(Math.atan2(s.y1 - cy, s.x1 - cx) - a, 2 * Math.PI)
            val near = distance(cx, cy, s.x0, s.y0, s.x1, s.y1)
            if (near < s.w) { on.forEach { it += s }; continue }
            val more = Math.asin(minOf(1.0, s.w / 2 / near)); val i0 = Math.floor((minOf(a, a + d) - more) / (2 * Math.PI) * n - 0.5).toInt(); val i1 = Math.ceil((maxOf(a, a + d) + more) / (2 * Math.PI) * n - 0.5).toInt()
            for (i in i0..i1) on[Math.floorMod(i, n)] += s
        }
        var widest = 0.0; var wx = Double.NaN; var wy = Double.NaN; var area = 0.0; var over = 0.0
        for (i in 0 until n) {
            val q = 2 * Math.PI * (i + 0.5) / n; val ux = Math.cos(q); val uy = Math.sin(q)
            // the section's stretches on the ray
            val cuts = ArrayList<Double>()
            for (p in section) for (k in 0 until p.size) {
                val ax = p.x(k) / 1000.0 - cx; val ay = p.y(k) / 1000.0 - cy; val bx = p.x((k + 1) % p.size) / 1000.0 - cx; val by = p.y((k + 1) % p.size) / 1000.0 - cy
                val c0 = ux * ay - uy * ax; val c1 = ux * by - uy * bx
                if ((c0 < 0) != (c1 < 0)) { val u = c0 / (c0 - c1); val r = ux * (ax + (bx - ax) * u) + uy * (ay + (by - ay) * u); if (r > 0) cuts += r } }
            cuts.sort(); if (cuts.size % 2 == 1) cuts.add(0, 0.0)
            // the lines' stretches: a line's plastic is convex, so its two round ends' and its straight part's together are one
            val laid = ArrayList<DoubleArray>(); val turns = ArrayList<DoubleArray>()
            for (s in on[i]) {
                var lo = Double.MAX_VALUE; var hi = -Double.MAX_VALUE; val h = s.w / 2
                for ((ex, ey) in listOf(s.x0 - cx to s.y0 - cy, s.x1 - cx to s.y1 - cy)) { val along = ux * ex + uy * ey; val off = ux * ey - uy * ex
                    if (Math.abs(off) <= h) { val half = Math.sqrt(h * h - off * off); lo = minOf(lo, along - half); hi = maxOf(hi, along + half) } }
                val l = s.length; if (l > 0) { val tx = (s.x1 - s.x0) / l; val ty = (s.y1 - s.y0) / l
                    var a = -1e9; var b = 1e9
                    for ((v, at, end) in listOf(Triple(ux * tx + uy * ty, (cx - s.x0) * tx + (cy - s.y0) * ty, doubleArrayOf(0.0, l)), Triple(ux * -ty + uy * tx, (cx - s.x0) * -ty + (cy - s.y0) * tx, doubleArrayOf(-h, h)))) {
                        if (Math.abs(v) < 1e-12) { if (at < end[0] || at > end[1]) b = -1e9 } else { val p = (end[0] - at) / v; val r = (end[1] - at) / v; a = maxOf(a, minOf(p, r)); b = minOf(b, maxOf(p, r)) } }
                    if (a <= b) { lo = minOf(lo, a); hi = maxOf(hi, b) }
                    // (a move whose middle line the ray crosses: one turn of its path there)
                    val c0 = ux * (s.y0 - cy) - uy * (s.x0 - cx); val c1 = ux * (s.y1 - cy) - uy * (s.x1 - cx)
                    if ((c0 < 0) != (c1 < 0) && counts(s)) { val u = c0 / (c0 - c1); val r = ux * (s.x0 + (s.x1 - s.x0) * u - cx) + uy * (s.y0 + (s.y1 - s.y0) * u - cy); if (r > pastMm) turns += doubleArrayOf(r, h) } }
                if (lo <= hi) laid += doubleArrayOf(lo, hi)
            }
            turns.sortBy { it[0] }; for (k in 1 until turns.size) over = maxOf(over, turns[k - 1][1] + turns[k][1] - (turns[k][0] - turns[k - 1][0]))
            laid.sortBy { it[0] }
            for (k in 0 until cuts.size - 1 step 2) {
                var at = cuts[k]
                fun bare(to: Double) { if (to > at) { area += (to * to - at * at) / 2 * 2 * Math.PI / n; if (to - at > widest) { widest = to - at; wx = cx + ux * (to + at) / 2; wy = cy + uy * (to + at) / 2 } } }
                for (l in laid) { if (l[0] >= cuts[k + 1]) break; bare(l[0]); at = maxOf(at, l[1]) }
                bare(cuts[k + 1])
            }
        }
        return Rays(widest, wx, wy, area, over)
    }

    /** From a point to a segment. */
    fun distance(x: Double, y: Double, ax: Double, ay: Double, bx: Double, by: Double): Double {
        val dx = bx - ax; val dy = by - ay; val l2 = dx * dx + dy * dy
        val u = if (l2 == 0.0) 0.0 else (((x - ax) * dx + (y - ay) * dy) / l2).coerceIn(0.0, 1.0)
        return Math.hypot(x - ax - u * dx, y - ay - u * dy)
    }

    /**
     * [g] with every move of [features] on the layer at [z] whose line's middle passes within [rMm] of ([x], [y]) left out, a
     * travel in its place: the lines laid over that spot taken away (a control). Extrusion relative (M83); an arc is read as
     * its chord.
     */
    fun withoutLinesOver(g: String, z: Double, x: Double, y: Double, rMm: Double, features: Set<String>): String {
        var px = Double.NaN; var py = Double.NaN; var feature = ""; var at = Double.NaN
        return g.lineSequence().joinToString("\n") { l ->
            if (l.startsWith(";Z:")) at = l.substringAfter(':').trim().toDouble()
            if (l.startsWith(";TYPE:")) feature = l.substringAfter(':').trim()
            val ws = l.substringBefore(';').trim().split(' ')
            if (ws[0] !in setOf("G0", "G1", "G2", "G3")) return@joinToString l
            fun num(c: Char) = ws.firstOrNull { it.length > 1 && it[0] == c }?.substring(1)?.toDoubleOrNull()
            val nx = num('X') ?: px; val ny = num('Y') ?: py; val ax = px; val ay = py
            px = nx; py = ny
            val over = feature in features && Math.abs(at - z) < 1e-6 && (num('E') ?: 0.0) > 0 && !ax.isNaN() && (nx != ax || ny != ay) && distance(x, y, ax, ay, nx, ny) <= rMm
            if (over) ws.filter { it[0] !in "EIJ" }.joinToString(" ").replaceFirst(Regex("^G[23]"), "G1") else l
        }
    }
}
