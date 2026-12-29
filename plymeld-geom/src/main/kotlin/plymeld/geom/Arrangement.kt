package plymeld.geom

/**
 * Step 1 of the boolean core (see DESIGN.md): split a set of directed edges at every
 * pairwise intersection so that afterwards edges meet only at endpoints.
 *
 * Input edges carry a source tag (0 = A, 1 = B). Output pieces keep the tag and the
 * direction of the edge they came from. Intersection points are rounded to the grid;
 * because a rounded point can land on a third edge, the split is repeated until a
 * pass finds no new crossing (bounded; in practice 1–2 passes).
 *
 * Coordinates must satisfy |c| <= 2^29 (about 0.5 km at 1 µm) — see [Booleans].
 */
object Arrangement {

    /** Flat edge list: x0 y0 x1 y1 per edge; `tag` per edge. */
    class Edges(val xy: LongArray, val tag: IntArray) {
        val size: Int get() = tag.size
        fun x0(i: Int) = xy[4 * i]; fun y0(i: Int) = xy[4 * i + 1]; fun x1(i: Int) = xy[4 * i + 2]; fun y1(i: Int) = xy[4 * i + 3]
        fun p(i: Int) = IntPoint(x0(i), y0(i)); fun q(i: Int) = IntPoint(x1(i), y1(i))
    }

    /** Directed edges of both sets; zero-length edges (repeated vertices) are dropped here. */
    fun edgesOf(a: List<Polygon>, b: List<Polygon>): Edges {
        val n = a.sumOf { it.size } + b.sumOf { it.size }
        val xy = LongArray(n * 4); val tag = IntArray(n)
        var e = 0
        for ((t, set) in listOf(a, b).withIndex()) for (poly in set) {
            val m = poly.size
            for (i in 0 until m) {
                val j = (i + 1) % m
                if (poly.x(i) == poly.x(j) && poly.y(i) == poly.y(j)) continue
                xy[4 * e] = poly.x(i); xy[4 * e + 1] = poly.y(i); xy[4 * e + 2] = poly.x(j); xy[4 * e + 3] = poly.y(j)
                tag[e] = t
                e++
            }
        }
        return Edges(xy.copyOf(e * 4), tag.copyOf(e))
    }

    /**
     * Snap rounding (Hobby): hot pixels = every input vertex and every grid-rounded proper
     * crossing point; each segment is then routed through the center of every hot pixel its
     * path touches, in order along the segment. One pass, no iteration: afterwards two
     * fragments share at most an endpoint or coincide entirely.
     *
     * (Replaced an iterate-until-stable split that cycled on offset sleeves.)
     *
     * The result depends on the SET of hot pixels alone, not on the order they are found or looked up in: two pixels a
     * segment touches never lie at the same distance along it. Two whose centers do are at least a unit apart across it,
     * and a segment between grid points reaches both only where their corners meet, a point that belongs to one of them.
     */
    fun split(edges: Edges): Edges {
        val n = edges.size
        val hot = PointSet(2 * n)
        for (i in 0 until n) { hot.add(edges.x0(i), edges.y0(i)); hot.add(edges.x1(i), edges.y1(i)) }
        val crossed = addCrossings(edges, hot)
        // Iterated snap rounding: single-pass SR can leave two fragments crossing at a pixel
        // CORNER (with 1 µm jaggies in both inputs: a missing piece, an open chain). Any crossing left among the fragments becomes a hot pixel and the
        // ORIGINAL segments are re-routed, until the fragments are crossing-free.
        var frags = route(edges, hot)
        // nothing crossed and nothing moved (route gives back what it was given): the fragments are the edges just swept
        if (!crossed && frags === edges) return frags
        repeat(16) {
            if (!addCrossings(frags, hot)) return frags
            frags = route(frags, hot)          // re-route the FRAGMENTS (iterated snap rounding)
        }
        error("iterated snap rounding did not converge in 16 rounds")
    }

    /**
     * Adds the grid-rounded crossing point of every properly crossing segment pair to [hot] (x-sweep); whether there was
     * any. A pair whose boxes do not overlap, or only touch, cannot cross at a point inside both, so it is passed over on
     * its box alone.
     */
    private fun addCrossings(edges: Edges, hot: PointSet): Boolean {
        val xy = edges.xy
        var any = false
        // the edges whose x span may still reach the sweep, in the order they joined, with their right ends and their y
        // spans side by side: dropping the passed ones and trying the rest is one pass
        var active = IntArray(16); var maxXs = LongArray(16); var minYs = LongArray(16); var maxYs = LongArray(16); var size = 0
        for (i in sweepOrder(edges)) {
            val ax = xy[4 * i]; val ay = xy[4 * i + 1]; val bx = xy[4 * i + 2]; val by = xy[4 * i + 3]
            val minX = minOf(ax, bx); val minY = minOf(ay, by); val maxY = maxOf(ay, by)
            val rx = bx - ax; val ry = by - ay
            var kept = 0
            for (k in 0 until size) {
                val right = maxXs[k]
                if (right <= minX) continue
                val lo = minYs[k]; val hi = maxYs[k]; val j = active[k]
                if (kept != k) { active[kept] = j; maxXs[kept] = right; minYs[kept] = lo; maxYs[kept] = hi }
                kept++
                if (lo >= maxY || hi <= minY) continue
                val cx = xy[4 * j]; val cy = xy[4 * j + 1]; val dx = xy[4 * j + 2]; val dy = xy[4 * j + 3]
                // c and d strictly on both sides of a-b, then a and b strictly on both sides of c-d (Segments.properCrossing)
                val o1 = rx * (cy - ay) - ry * (cx - ax); if (o1 == 0L) continue
                val o2 = rx * (dy - ay) - ry * (dx - ax); if (o2 == 0L || (o1 > 0) == (o2 > 0)) continue
                val sx = dx - cx; val sy = dy - cy
                val o3 = sx * (ay - cy) - sy * (ax - cx); if (o3 == 0L) continue
                val o4 = sx * (by - cy) - sy * (bx - cx); if (o4 == 0L || (o3 > 0) == (o4 > 0)) continue
                val p = Segments.lineIntersection(IntPoint(ax, ay), IntPoint(bx, by), IntPoint(cx, cy), IntPoint(dx, dy))
                hot.add(p.x, p.y)
                any = true
            }
            size = kept
            if (size == active.size) {
                active = active.copyOf(size * 2); maxXs = maxXs.copyOf(size * 2); minYs = minYs.copyOf(size * 2); maxYs = maxYs.copyOf(size * 2)
            }
            active[size] = i; maxXs[size] = maxOf(ax, bx); minYs[size] = minY; maxYs[size] = maxY; size++
        }
        return any
    }

    /**
     * Routes every segment through the center of each hot pixel it touches, in order along it; [edges] itself when none
     * touches any but its own ends.
     */
    private fun route(edges: Edges, hot: PointSet): Edges {
        val n = edges.size
        if (n == 0) return edges
        val xy = edges.xy
        // hot pixels bucketed in a uniform grid (cell ~ mean segment extent) for local lookup: a table of the cells holding
        // any (the grid's own cells may be far more than the pixels), each cell's pixels linked in a chain
        val m = hot.size
        var gx0 = Long.MAX_VALUE; var gy0 = Long.MAX_VALUE; var gx1 = Long.MIN_VALUE; var gy1 = Long.MIN_VALUE
        for (h in 0 until m) { gx0 = minOf(gx0, hot.x(h)); gy0 = minOf(gy0, hot.y(h)); gx1 = maxOf(gx1, hot.x(h)); gy1 = maxOf(gy1, hot.y(h)) }
        var ext = 0L
        for (i in 0 until n) ext += Math.abs(xy[4 * i + 2] - xy[4 * i]) + Math.abs(xy[4 * i + 3] - xy[4 * i + 1])
        val cell = Math.max(64L, ext / n)
        val gw = (gx1 - gx0) / cell; val gh = (gy1 - gy0) / cell         // the last column and row
        val mask = PointSet.tableSize(m) - 1
        val cellX = LongArray(mask + 1); val cellY = LongArray(mask + 1); val head = IntArray(mask + 1)     // head: first pixel + 1, 0 = empty
        val nextInCell = IntArray(m)
        for (h in 0 until m) {
            val cx = (hot.x(h) - gx0) / cell; val cy = (hot.y(h) - gy0) / cell
            var slot = PointSet.hash(cx, cy) and mask
            while (head[slot] != 0 && (cellX[slot] != cx || cellY[slot] != cy)) slot = (slot + 1) and mask
            cellX[slot] = cx; cellY[slot] = cy
            nextInCell[h] = head[slot]; head[slot] = h + 1
        }
        var out: LongList? = null; val outTag = IntList(n)       // null while every edge so far came through as it was
        val through = Along()
        for (i in 0 until n) {
            val ax = xy[4 * i]; val ay = xy[4 * i + 1]; val bx = xy[4 * i + 2]; val by = xy[4 * i + 3]
            through.start(ax, ay, bx, by)
            val cx0 = ((minOf(ax, bx) - 1 - gx0) / cell).coerceAtLeast(0); val cx1 = ((maxOf(ax, bx) + 1 - gx0) / cell).coerceAtMost(gw)
            val cy0 = ((minOf(ay, by) - 1 - gy0) / cell).coerceAtLeast(0); val cy1 = ((maxOf(ay, by) + 1 - gy0) / cell).coerceAtMost(gh)
            // a segment crossing several columns and rows meets only a few cells of each column: those within its own height
            // there (two units wider each way than the pixels it can touch), not its whole box, which for a long segment
            // among short ones is their count squared
            val narrow = cx1 - cx0 >= 2 && cy1 - cy0 >= 2
            val slope = if (narrow) (by - ay).toDouble() / (bx - ax) else 0.0
            for (cx in cx0..cx1) {
                var lo = cy0; var hi = cy1
                if (narrow) {
                    val l = ay + slope * (gx0 + cx * cell - 2 - ax); val r = ay + slope * (gx0 + (cx + 1) * cell + 2 - ax)
                    lo = maxOf(lo, (Math.floor(minOf(l, r)).toLong() - 3 - gy0).coerceAtLeast(0) / cell)
                    hi = minOf(hi, (Math.ceil(maxOf(l, r)).toLong() + 3 - gy0).coerceAtLeast(0) / cell)
                }
                for (cy in lo..hi) {
                    var slot = PointSet.hash(cx, cy) and mask
                    while (head[slot] != 0 && (cellX[slot] != cx || cellY[slot] != cy)) slot = (slot + 1) and mask
                    var h = head[slot]
                    while (h != 0) {
                        val hx = hot.x(h - 1); val hy = hot.y(h - 1)
                        if (touchesPixel(ax, ay, bx, by, hx, hy)) through.add(hx, hy)
                        h = nextInCell[h - 1]
                    }
                }
            }
            through.sort()
            val k = through.size
            if (out == null) {
                if (k == 2 && through.x(0) == ax && through.y(0) == ay && through.x(1) == bx && through.y(1) == by) continue
                out = LongList(n * 4 + 64)
                for (e in 0 until i) { out.add(xy[4 * e], xy[4 * e + 1]); out.add(xy[4 * e + 2], xy[4 * e + 3]); outTag.add(edges.tag[e]) }
            }
            for (t in 1 until k) {
                out.add(through.x(t - 1), through.y(t - 1)); out.add(through.x(t), through.y(t)); outTag.add(edges.tag[i])
            }
        }
        return if (out == null) edges else Edges(out.toLongArray(), outTag.toIntArray())
    }

    /** The points a segment is routed through, put in order along it: no two lie equally far along ([split]). */
    private class Along {
        private var xs = LongArray(16); private var ys = LongArray(16); private var at = LongArray(16)
        private var ax = 0L; private var ay = 0L; private var dx = 0L; private var dy = 0L
        var size = 0; private set
        fun x(i: Int) = xs[i]
        fun y(i: Int) = ys[i]
        fun start(ax: Long, ay: Long, bx: Long, by: Long) { this.ax = ax; this.ay = ay; dx = bx - ax; dy = by - ay; size = 0 }
        fun add(x: Long, y: Long) {
            if (size == xs.size) { xs = xs.copyOf(size * 2); ys = ys.copyOf(size * 2); at = at.copyOf(size * 2) }
            xs[size] = x; ys[size] = y; at[size] = (x - ax) * dx + (y - ay) * dy; size++
        }
        fun sort() {
            if (size > 32) {
                val order = (0 until size).sortedBy { at[it] }.toIntArray()
                val x = LongArray(xs.size); val y = LongArray(xs.size); val a = LongArray(xs.size)
                for (i in 0 until size) { x[i] = xs[order[i]]; y[i] = ys[order[i]]; a[i] = at[order[i]] }
                xs = x; ys = y; at = a
                return
            }
            for (i in 1 until size) {
                val x = xs[i]; val y = ys[i]; val a = at[i]
                var k = i - 1
                while (k >= 0 && at[k] > a) { xs[k + 1] = xs[k]; ys[k + 1] = ys[k]; at[k + 1] = at[k]; k-- }
                xs[k + 1] = x; ys[k + 1] = y; at[k + 1] = a
            }
        }
    }

    /**
     * The edges by their smaller x, ascending, ties by index (what `sortedBy` gave, without boxing an Int and a Long per
     * edge): one packed long each, the min x shifted above 24 bits of index, sorted as primitives. Coordinates are µm
     * within ±2^39 and an arrangement holds under 2^24 edges; beyond either, the boxed sort.
     */
    private fun sweepOrder(edges: Edges): IntArray {
        val n = edges.size
        if (n >= 1 shl 24) return (0 until n).sortedBy { minOf(edges.x0(it), edges.x1(it)) }.toIntArray()
        val keys = LongArray(n)
        for (i in 0 until n) {
            val mx = minOf(edges.x0(i), edges.x1(i))
            if (mx >= 1L shl 39 || mx < -(1L shl 39)) return (0 until n).sortedBy { minOf(edges.x0(it), edges.x1(it)) }.toIntArray()
            keys[i] = (mx shl 24) or i.toLong()
        }
        java.util.Arrays.sort(keys)
        return IntArray(n) { (keys[it] and 0xFF_FFFFL).toInt() }
    }

    /**
     * Exact: does segment a-b touch the HALF-OPEN unit pixel centered at h, [h-1/2, h+1/2)²?
     * Half-open so that a line through a pixel corner belongs to exactly one pixel (with closed
     * pixels it touched up to four and iterated snap rounding could not settle — rig base).
     * Doubled coordinates make the corners integers; the open upper edges are the
     * closed box shrunk by an infinitesimal δ, resolved symbolically.
     */
    private fun touchesPixel(pax: Long, pay: Long, pbx: Long, pby: Long, hx: Long, hy: Long): Boolean {
        val ax = 2 * pax; val ay = 2 * pay; val bx = 2 * pbx; val by = 2 * pby
        val x0 = 2 * hx - 1; val x1 = 2 * hx + 1; val y0 = 2 * hy - 1; val y1 = 2 * hy + 1
        // bounding boxes: [x0, x1-δ] x [y0, y1-δ]
        if (maxOf(ax, bx) < x0 || minOf(ax, bx) >= x1 || maxOf(ay, by) < y0 || minOf(ay, by) >= y1) return false
        if ((hx == pax && hy == pay) || (hx == pbx && hy == pby)) return true
        val ex = bx - ax; val ey = by - ay
        // side of corner (px - dxδ, py - dyδ): exact value, ties broken by the δ derivative
        val c = ex * (y0 - ay) - ey * (x0 - ax)
        val s1 = sign(c, 0L)
        val s2 = sign(c - 2 * ey, ey)
        if (s1 != s2 || s1 == 0) return true
        val s3 = sign(c + 2 * ex - 2 * ey, ey - ex)
        if (s3 != s1) return true
        return sign(c + 2 * ex, -ex) != s1
    }

    /** The sign of [v], and where it is 0 that of [tie]. */
    private fun sign(v: Long, tie: Long): Int = if (v != 0L) (if (v > 0) 1 else -1) else if (tie > 0) 1 else if (tie < 0) -1 else 0
}
