package plymeld.geom

/**
 * Parallel-line fill ("hatching") of a polygon set: lines at `angleDeg`, `spacingUm`
 * apart, clipped exactly to the region (even-odd along each scanline, which equals the
 * nonzero result for the normalized, non-overlapping regions the pipeline produces).
 *
 * Lines sit on a GLOBAL grid — offsets are multiples of the spacing measured from the
 * origin in the rotated frame — so every island of a surface, and every layer using the
 * same angle, shares one set of lines (no fragmented toolpaths: no half-pitch-shifted sub-grids).
 *
 * Output: flat segments x0 y0 x1 y1 in grid units, grouped by scanline in increasing
 * offset order, each scanline's segments in increasing position along the line.
 */
object Hatch {
    fun lines(region: List<Polygon>, angleDeg: Double, spacingUm: Long, offsetUm: Double = 0.0): LongArray = indexed(region, angleDeg, spacingUm, offsetUm).first

    /** Where point ([x], [y]) lies along [angleDeg]'s lines (u, µm), in the frame [indexed] lays them in. */
    fun along(angleDeg: Double, x: Double, y: Double): Double { val a = Math.toRadians(angleDeg); return Math.cos(a) * x + Math.sin(a) * y }
    /** Where point ([x], [y]) lies across [angleDeg]'s lines (v, µm): [indexed]'s line k lies at v = k·spacing + offset. */
    fun across(angleDeg: Double, x: Double, y: Double): Double { val a = Math.toRadians(angleDeg); return -Math.sin(a) * x + Math.cos(a) * y }
    /** The band [u0]..[u1] along [angleDeg]'s lines and [v0]..[v1] across them ([along], [across]), in the plate's frame, counter-clockwise. */
    fun band(angleDeg: Double, u0: Double, u1: Double, v0: Double, v1: Double): Polygon {
        val a = Math.toRadians(angleDeg)
        val c = Math.cos(a); val s = Math.sin(a)
        val xy = LongArray(8)
        for ((i, uv) in listOf(u0 to v0, u1 to v0, u1 to v1, u0 to v1).withIndex()) {
            xy[2 * i] = Math.round(c * uv.first - s * uv.second); xy[2 * i + 1] = Math.round(s * uv.first + c * uv.second)
        }
        return Polygon(xy)
    }

    /** An edge (its first vertex) crossed by a line (its row, and its height across the lines); no boxing. */
    private fun interface CrossedAt { fun at(row: Int, edge: Int, v: Double) }

    /**
     * Segments plus, per segment, its global scanline index k (line offset = k·spacing + [offsetUm]).
     * [offsetUm] shifts the whole grid across the lines (cubic infill moves its lines with height).
     */
    fun indexed(region: List<Polygon>, angleDeg: Double, spacingUm: Long, offsetUm: Double = 0.0): Pair<LongArray, IntArray> {
        if (region.isEmpty() || spacingUm <= 0) return LongArray(0) to IntArray(0)
        val a = Math.toRadians(angleDeg)
        val c = Math.cos(a); val s = Math.sin(a)
        // rotate into the frame where hatch lines are horizontal: (u, v) = R(-a)·(x, y), as along() and across() do, the
        // rotation worked out once: each ring's vertices one after another, its first again at its end
        val vertices = region.sumOf { if (it.size > 0) it.size + 1 else 0 }
        val us = DoubleArray(vertices); val vs = DoubleArray(vertices)
        var vMin = Double.POSITIVE_INFINITY; var vMax = Double.NEGATIVE_INFINITY
        var w = 0
        for (p in region) {
            val n = p.size
            if (n == 0) continue
            val w0 = w
            for (i in 0 until n) {
                val x = p.x(i).toDouble(); val y = p.y(i).toDouble()
                val v = -s * x + c * y
                us[w] = c * x + s * y; vs[w] = v; w++
                if (v < vMin) vMin = v; if (v > vMax) vMax = v
            }
            us[w] = us[w0]; vs[w] = vs[w0]; w++
        }
        if (w == 0) return LongArray(0) to IntArray(0)
        val first = Math.ceil((vMin - offsetUm) / spacingUm).toLong()
        val last = Math.floor((vMax - offsetUm) / spacingUm).toLong()
        if (last < first) return LongArray(0) to IntArray(0)
        // Lines exactly through a vertex are nudged by a quarter micron so every crossing is proper.
        fun height(k: Long) = k * spacingUm.toDouble() + offsetUm + 0.25
        // every edge's crossings, by line: counted, then written side by side, so no line reads the edges it does not cross
        val rows = (last - first + 1).toInt()
        val starts = IntArray(rows + 1)
        fun crossings(at: CrossedAt) {
            var e = 0
            for (p in region) {
                if (p.size == 0) continue
                for (i in 0 until p.size) {
                    val vi = vs[e + i]; val vj = vs[e + i + 1]
                    if (vi == vj) continue
                    val k0 = maxOf(first, Math.floor((minOf(vi, vj) - offsetUm - 0.25) / spacingUm).toLong() - 1)
                    val k1 = minOf(last, Math.ceil((maxOf(vi, vj) - offsetUm - 0.25) / spacingUm).toLong() + 1)
                    for (k in k0..k1) { val v = height(k); if ((vi < v) != (vj < v)) at.at((k - first).toInt(), e + i, v) }
                }
                e += p.size + 1
            }
        }
        crossings(CrossedAt { row, _, _ -> starts[row + 1]++ })
        for (r in 0 until rows) starts[r + 1] += starts[r]
        val xs = DoubleArray(starts[rows]); val fill = starts.copyOf()
        crossings(CrossedAt { row, e, v -> val t = (v - vs[e]) / (vs[e + 1] - vs[e]); xs[fill[row]++] = us[e] + t * (us[e + 1] - us[e]) })
        val out = LongList(2 * xs.size); val lineOf = IntList(xs.size / 2)
        for (row in 0 until rows) {
            val end = starts[row + 1]
            java.util.Arrays.sort(xs, starts[row], end)
            val v = height(first + row)
            var i = starts[row]
            while (i + 1 < end) {
                val u0 = xs[i]; val u1 = xs[i + 1]
                if (u1 - u0 >= 1.0) {
                    // back to world: (x, y) = R(a)·(u, v)
                    out.add(Math.round(c * u0 - s * v), Math.round(s * u0 + c * v))
                    out.add(Math.round(c * u1 - s * v), Math.round(s * u1 + c * v))
                    lineOf.add((first + row).toInt())
                }
                i += 2
            }
        }
        return out.toLongArray() to lineOf.toIntArray()
    }

    /**
     * [indexed]'s segments [segs] of [lineOf]'s scanlines with two neighbors on one scanline made one where the line only
     * grazes what lies between them (a corner of the area outside [region] reaching a few microns across the line): their
     * gap is shorter than [beadUm], the line's width, so their round ends, both laid against that corner, would lie over
     * each other by beadUm less the gap; laid through, the line's center comes off [region] by its farthest point's
     * distance from the region's edge, and the two are made one where that is less than the ends' overlap (each the
     * thickness of plastic laid twice: the lesser is laid). A bottom surface's diagonal line passing a wall loop's corner,
     * cut a few tens of microns short of it, would lay its two ends over each other a quarter of a millimeter wide.
     * The region's edges near a gap are read once for it; the line's distance from them is sampled every grid unit along
     * the gap (a distance changes by at most what the point moves, so the farthest is read to within a unit).
     */
    fun throughGrazes(segs: LongArray, lineOf: IntArray, region: List<Polygon>, beadUm: Long): Pair<LongArray, IntArray> {
        val n = lineOf.size
        if (n < 2 || beadUm <= 0) return segs to lineOf
        val out = LongArray(segs.size); val lines = IntArray(n); var m = 0
        val near = ArrayList<DoubleArray>()
        // the farthest the gap from (ax, ay) to (bx, by) lies from the region's edge
        fun depth(ax: Double, ay: Double, bx: Double, by: Double): Double {
            val x0 = minOf(ax, bx) - beadUm; val x1 = maxOf(ax, bx) + beadUm; val y0 = minOf(ay, by) - beadUm; val y1 = maxOf(ay, by) + beadUm
            near.clear()
            for (p in region) for (i in 0 until p.size) {
                val j = (i + 1) % p.size
                val px = p.x(i).toDouble(); val py = p.y(i).toDouble(); val qx = p.x(j).toDouble(); val qy = p.y(j).toDouble()
                if (maxOf(px, qx) < x0 || minOf(px, qx) > x1 || maxOf(py, qy) < y0 || minOf(py, qy) > y1) continue
                near.add(doubleArrayOf(px, py, qx, qy))
            }
            val steps = Math.max(2, Math.ceil(Math.hypot(bx - ax, by - ay)).toInt())
            var far = 0.0
            for (k in 1 until steps) {
                val x = ax + (bx - ax) * k / steps; val y = ay + (by - ay) * k / steps
                var d = Double.POSITIVE_INFINITY
                for (e in near) {
                    val vx = e[2] - e[0]; val vy = e[3] - e[1]; val l2 = vx * vx + vy * vy
                    val t = if (l2 == 0.0) 0.0 else (((x - e[0]) * vx + (y - e[1]) * vy) / l2).coerceIn(0.0, 1.0)
                    d = minOf(d, Math.hypot(x - e[0] - t * vx, y - e[1] - t * vy))
                }
                far = maxOf(far, d)
            }
            return far
        }
        var k = 0
        while (k < n) {
            out[4 * m] = segs[4 * k]; out[4 * m + 1] = segs[4 * k + 1]; out[4 * m + 2] = segs[4 * k + 2]; out[4 * m + 3] = segs[4 * k + 3]
            lines[m] = lineOf[k]
            while (k + 1 < n && lineOf[k + 1] == lineOf[k]) {
                val ax = out[4 * m + 2].toDouble(); val ay = out[4 * m + 3].toDouble()
                val bx = segs[4 * k + 4].toDouble(); val by = segs[4 * k + 5].toDouble()
                val gap = Math.hypot(bx - ax, by - ay)
                if (gap >= beadUm || depth(ax, ay, bx, by) >= beadUm - gap) break
                k++
                out[4 * m + 2] = segs[4 * k + 2]; out[4 * m + 3] = segs[4 * k + 3]
            }
            m++; k++
        }
        return out.copyOf(4 * m) to lines.copyOf(m)
    }

    /** Total length of hatch segments, mm. */
    fun lengthMm(segs: LongArray): Double {
        var l = 0.0
        for (i in segs.indices step 4) l += Math.hypot((segs[i + 2] - segs[i]).toDouble(), (segs[i + 3] - segs[i + 1]).toDouble())
        return l / Units.PER_MM
    }
}
