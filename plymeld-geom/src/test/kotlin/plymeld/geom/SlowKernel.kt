package plymeld.geom

/**
 * The Boolean core written the plain way, as the tests' reference for the fast one ([Arrangement], [Booleans]): every
 * crossing pair tried, hot pixels looked up through hashed lists of points, the windings measured at EVERY piece against
 * every edge, the loops stitched through a map of lists. The fast one must give the same polygons, vertex for vertex.
 */
internal object SlowKernel {
    private data class PieceKey(val x0: Long, val y0: Long, val x1: Long, val y1: Long)

    fun op(a: List<Polygon>, b: List<Polygon>, op: Booleans.Op, positiveA: Boolean = false): List<Polygon> = assemble(keptPieces(a, b, op, positiveA))

    fun split(edges: Arrangement.Edges): Arrangement.Edges {
        val n = edges.size
        val hot = HashSet<Long>()
        val hotList = ArrayList<IntPoint>()
        fun addHot(p: IntPoint): Boolean { return if (hot.add(pack(p.x, p.y))) { hotList.add(p); true } else false }
        for (i in 0 until n) { addHot(edges.p(i)); addHot(edges.q(i)) }
        for (c in properCrossings(edges)) addHot(c)
        // Iterated snap rounding: single-pass SR can leave two fragments crossing at a pixel
        // CORNER (with 1 µm jaggies in both inputs: a missing piece, an open chain). Any crossing left among the fragments becomes a hot pixel and the
        // ORIGINAL segments are re-routed, until the fragments are crossing-free.
        var frags = route(edges, hotList)
        repeat(16) {
            val crossings = properCrossings(frags)
            if (crossings.isEmpty()) return frags
            for (c in crossings) addHot(c)
            frags = route(frags, hotList)          // re-route the FRAGMENTS (iterated snap rounding)
        }
        error("iterated snap rounding did not converge in 16 rounds")
    }

    private fun properCrossings(edges: Arrangement.Edges): List<IntPoint> {
        val n = edges.size
        val out = ArrayList<IntPoint>()
        val order = (0 until n).sortedBy { minOf(edges.x0(it), edges.x1(it)) }
        // the edges whose x span may still reach the sweep, in the order they joined, as primitive ints with their right
        // ends: dropping the passed ones and trying the rest is one pass (a boxed list's removeAll was a twentieth of a
        // pose search)
        var active = IntArray(16); var activeMaxX = LongArray(16); var size = 0
        for (i in order) {
            val minX = minOf(edges.x0(i), edges.x1(i))
            val a = edges.p(i); val b = edges.q(i)
            var kept = 0
            for (k in 0 until size) {
                val j = active[k]
                if (activeMaxX[k] < minX) continue
                active[kept] = j; activeMaxX[kept] = activeMaxX[k]; kept++
                val c = edges.p(j); val d = edges.q(j)
                if (Segments.properCrossing(a, b, c, d)) out.add(Segments.lineIntersection(a, b, c, d))
            }
            size = kept
            if (size == active.size) { active = active.copyOf(size * 2); activeMaxX = activeMaxX.copyOf(size * 2) }
            active[size] = i; activeMaxX[size] = maxOf(edges.x0(i), edges.x1(i)); size++
        }
        return out
    }

    private fun route(edges: Arrangement.Edges, hotList: List<IntPoint>): Arrangement.Edges {
        val n = edges.size
        // hot pixels bucketed in a uniform grid (cell ~ mean segment extent) for local lookup
        var gx0 = Long.MAX_VALUE; var gy0 = Long.MAX_VALUE; var gx1 = Long.MIN_VALUE; var gy1 = Long.MIN_VALUE
        for (h in hotList) { gx0 = minOf(gx0, h.x); gy0 = minOf(gy0, h.y); gx1 = maxOf(gx1, h.x); gy1 = maxOf(gy1, h.y) }
        var ext = 0L
        for (i in 0 until n) ext += Math.abs(edges.x1(i) - edges.x0(i)) + Math.abs(edges.y1(i) - edges.y0(i))
        val cell = Math.max(64L, if (n > 0) ext / n else 64L)
        val gw = ((gx1 - gx0) / cell + 1).toInt().coerceAtLeast(1); val gh = ((gy1 - gy0) / cell + 1).toInt().coerceAtLeast(1)
        val grid = HashMap<Long, MutableList<IntPoint>>()
        for (h in hotList) grid.getOrPut(((h.x - gx0) / cell) * 1_000_003L + (h.y - gy0) / cell) { ArrayList(2) }.add(h)
        val outXy = LongList(n * 4); val outTag = IntList(n)
        val through = ArrayList<IntPoint>()
        for (i in 0 until n) {
            val a = edges.p(i); val b = edges.q(i)
            through.clear()
            val cx0 = ((minOf(a.x, b.x) - 1 - gx0) / cell).coerceAtLeast(0); val cx1 = ((maxOf(a.x, b.x) + 1 - gx0) / cell).coerceAtMost(gw.toLong() - 1)
            val cy0 = ((minOf(a.y, b.y) - 1 - gy0) / cell).coerceAtLeast(0); val cy1 = ((maxOf(a.y, b.y) + 1 - gy0) / cell).coerceAtMost(gh.toLong() - 1)
            for (cx in cx0..cx1) for (cy in cy0..cy1) {
                val bucket = grid[cx * 1_000_003L + cy] ?: continue
                for (h in bucket) if (segmentTouchesPixel(a, b, h)) through.add(h)
            }
            val dir = b - a
            through.sortBy { (it - a) dot dir }
            var prev: IntPoint? = null
            for (h in through) {
                if (prev != null && h != prev) {
                    outXy.add(prev.x, prev.y); outXy.add(h.x, h.y); outTag.add(edges.tag[i])
                }
                prev = h
            }
        }
        return Arrangement.Edges(outXy.toLongArray(), outTag.toIntArray())
    }

    private fun pack(x: Long, y: Long) = (x shl 32) xor (y and 0xFFFF_FFFFL)

    private fun segmentTouchesPixel(a: IntPoint, b: IntPoint, h: IntPoint): Boolean {
        val ax = 2 * a.x; val ay = 2 * a.y; val bx = 2 * b.x; val by = 2 * b.y
        val x0 = 2 * h.x - 1; val x1 = 2 * h.x + 1; val y0 = 2 * h.y - 1; val y1 = 2 * h.y + 1
        // bounding boxes: [x0, x1-δ] x [y0, y1-δ]
        if (maxOf(ax, bx) < x0 || minOf(ax, bx) >= x1 || maxOf(ay, by) < y0 || minOf(ay, by) >= y1) return false
        val ex = bx - ax; val ey = by - ay
        // side of corner (px - dxδ, py - dyδ): exact value, ties broken by the δ derivative
        fun side(px: Long, py: Long, dx: Int, dy: Int): Int {
            val c = ex * (py - ay) - ey * (px - ax)
            if (c != 0L) return if (c > 0) 1 else -1
            val d = -dy * ex + dx * ey        // d/dδ of cross(e, (px - dxδ, py - dyδ) - a)
            return if (d > 0) 1 else if (d < 0) -1 else 0
        }
        val s1 = side(x0, y0, 0, 0); val s2 = side(x1, y0, 1, 0); val s3 = side(x1, y1, 1, 1); val s4 = side(x0, y1, 0, 1)
        return !((s1 > 0 && s2 > 0 && s3 > 0 && s4 > 0) || (s1 < 0 && s2 < 0 && s3 < 0 && s4 < 0))
    }

    private fun keptPieces(a: List<Polygon>, b: List<Polygon>, op: Booleans.Op, positiveA: Boolean = false): LongList {
        fun inA(w: Int) = if (positiveA) w > 0 else w != 0
        val input = Arrangement.edgesOf(a, b)
        val pieces = split(input)
        // Windings are measured against the SPLIT pieces of each input, not its original
        // edges: split points are rounded, so a piece's midpoint can sit a fraction of a
        // grid unit off the original edge and the side test there has an arbitrary sign.
        // Each input's pieces still form closed chains, and every piece contains its own
        // midpoint exactly. (Without it a union can come out empty.)
        val edgesA = subset(pieces, 0)
        val edgesB = subset(pieces, 1)
        val kept = LongList()
        val seen = HashSet<PieceKey>()   // EXACT coordinates: a hash key once dropped 4 distinct pieces
        for (i in 0 until pieces.size) {
            val p = pieces.p(i); val q = pieces.q(i)
            val wa = windingBoth(edgesA, p, q); val wb = windingBoth(edgesB, p, q)
            val wla = (wa shr 32).toInt(); val wra = wa.toInt()
            val wlb = (wb shr 32).toInt(); val wrb = wb.toInt()
            val fl = fill(op, inA(wla), wlb != 0); val fr = fill(op, inA(wra), wrb != 0)
            if (fl == fr) continue
            val (s, t) = if (fl) p to q else q to p
            if (!seen.add(PieceKey(s.x, s.y, t.x, t.y))) continue   // identical kept piece from the other input
            kept.add(s.x); kept.add(s.y); kept.add(t.x); kept.add(t.y)
        }
        return kept
    }


    private fun subset(e: Arrangement.Edges, tag: Int): Arrangement.Edges {
        val n = e.tag.count { it == tag }
        val xy = LongArray(4 * n); val t = IntArray(n) { tag }
        var w = 0
        for (i in 0 until e.size) if (e.tag[i] == tag) { System.arraycopy(e.xy, 4 * i, xy, 4 * w, 4); w++ }
        return Arrangement.Edges(xy, t)
    }

    private fun fill(op: Booleans.Op, inA: Boolean, inB: Boolean) = when (op) {
        Booleans.Op.UNION -> inA || inB
        Booleans.Op.INTERSECTION -> inA && inB
        Booleans.Op.DIFFERENCE -> inA && !inB
        Booleans.Op.XOR -> inA != inB
    }

    private fun windingBoth(edges: Arrangement.Edges, p: IntPoint, q: IntPoint): Long {
        val mx2 = p.x + q.x; val my2 = p.y + q.y
        val dx = q.x - p.x; val dy = q.y - p.y
        var wl = 0; var wr = 0
        for (i in 0 until edges.size) {
            val ux2 = 2 * edges.x0(i); val uy2 = 2 * edges.y0(i)
            val vx2 = 2 * edges.x1(i); val vy2 = 2 * edges.y1(i)
            // quick reject: edge entirely above or below the midpoint line
            if ((uy2 > my2 && vy2 > my2) || (uy2 < my2 && vy2 < my2)) continue
            for (side in 0..1) {
                val nx = if (side == 0) -dy else dy
                val ny = if (side == 0) dx else -dx
                val uLeq = if (uy2 != my2) uy2 < my2 else ny >= 0
                val vGt = if (vy2 != my2) my2 < vy2 else ny < 0
                val vLeq = if (vy2 != my2) vy2 < my2 else ny >= 0
                val uGt = if (uy2 != my2) my2 < uy2 else ny < 0
                if (uLeq && vGt) { if (sideOf(ux2, uy2, vx2, vy2, mx2, my2, nx, ny) > 0) { if (side == 0) wl++ else wr++ } }
                else if (vLeq && uGt) { if (sideOf(ux2, uy2, vx2, vy2, mx2, my2, nx, ny) < 0) { if (side == 0) wl-- else wr-- } }
            }
        }
        return (wl.toLong() shl 32) or (wr.toLong() and 0xFFFF_FFFFL)
    }

    private fun sideOf(ux: Long, uy: Long, vx: Long, vy: Long, mx: Long, my: Long, nx: Long, ny: Long): Int {
        val ex = vx - ux; val ey = vy - uy
        val o = ex * (my - uy) - ey * (mx - ux)
        if (o != 0L) return if (o > 0) 1 else -1
        val o2 = ex * ny - ey * nx
        return if (o2 > 0) 1 else if (o2 < 0) -1 else 0
    }

    private fun assemble(kept: LongList): List<Polygon> {
        val m = kept.size / 4
        val starts = HashMap<Long, MutableList<Int>>()
        fun key(x: Long, y: Long) = x * 0x9E3779B97F4A7C15uL.toLong() xor (y + 0x632BE59BD9B4E019L)
        for (s in 0 until m) starts.getOrPut(key(kept[4 * s], kept[4 * s + 1])) { ArrayList(2) }.add(s)
        val used = BooleanArray(m)
        val out = ArrayList<Polygon>()
        val chain = ArrayList<Long>()
        for (s0 in 0 until m) {
            if (used[s0]) continue
            chain.clear()
            var s = s0
            used[s] = true
            chain.add(kept[4 * s]); chain.add(kept[4 * s + 1])
            var closed = false
            while (true) {
                val ex = kept[4 * s + 2]; val ey = kept[4 * s + 3]
                if (ex == kept[4 * s0] && ey == kept[4 * s0 + 1]) { closed = true; break }
                chain.add(ex); chain.add(ey)
                val cands = starts[key(ex, ey)]
                var best = -1; var bestAngle = 0.0
                if (cands != null) {
                    val inx = (ex - kept[4 * s]).toDouble(); val iny = (ey - kept[4 * s + 1]).toDouble()
                    for (t in cands) {
                        if (used[t] || kept[4 * t] != ex || kept[4 * t + 1] != ey) continue
                        val ox = (kept[4 * t + 2] - ex).toDouble(); val oy = (kept[4 * t + 3] - ey).toDouble()
                        // turn angle from incoming to outgoing, in (-pi, pi]; prefer the sharpest left turn
                        val ang = Math.atan2(inx * oy - iny * ox, inx * ox + iny * oy)
                        if (best < 0 || ang > bestAngle) { best = t; bestAngle = ang }
                    }
                }
                if (best < 0) break
                used[best] = true
                s = best
            }
            // A dangling chain means the split or the winding is wrong; dropping it would silently
            // lose a whole polygon. Fail loudly instead.
            if (!closed) error("boolean assembly: open chain of ${chain.size / 2} vertices starting at (${chain[0]}, ${chain[1]}) — kernel bug")
            val poly = Polygon(chain.toLongArray()).simplified()
            if (poly.size >= 3 && poly.signedArea2() != 0L) out.add(poly)
        }
        return out
    }
}
