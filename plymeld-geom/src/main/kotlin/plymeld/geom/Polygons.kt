package plymeld.geom

/** Helpers over flat polygon sets (outers CCW, holes CW, as the boolean core outputs them). */
object Polygons {
    /**
     * Groups a normalized set into (outer, holes-inside-it). Each hole goes to the smallest outer that holds it: an outer
     * at least as large, inside which the hole lies at its first vertex off that outer's boundary (exact test on the
     * outer's edges). A vertex on an outer's boundary says nothing about which side of it the hole lies on (polygons of a
     * set may touch): decided by the first vertex alone, a hole starting at a corner of a smaller outer it merely touches
     * (a sliver a micron wide beside it) would go to that outer, and the outer that does hold it would be left without it.
     */
    fun group(set: List<Polygon>): List<Pair<Polygon, List<Polygon>>> {
        val sized = set.filter { it.isCcw() }.map { it to Math.abs(it.signedArea2()) }.sortedBy { it.second }
        val outers = sized.map { it.first }
        val holes = set.filter { !it.isCcw() }
        val buckets = outers.associateWith { ArrayList<Polygon>() }
        for (h in holes) {
            val area = Math.abs(h.signedArea2())
            val owner = sized.firstOrNull { (o, a) -> a >= area && holds(o, h) }?.first ?: continue   // orphan hole: dropped
            buckets.getValue(owner).add(h)
        }
        return outers.map { it to buckets.getValue(it) }
    }

    /** Whether [hole] lies inside [outer]: at its first vertex off [outer]'s boundary; a hole wholly on that boundary is in it. */
    private fun holds(outer: Polygon, hole: Polygon): Boolean {
        for (i in 0 until hole.size) {
            val w = side(outer, hole.x(i), hole.y(i))
            if (w != 0) return w > 0
        }
        return true
    }

    /** Exact point-in-polygon (crossing test, half-open on y); points on the boundary count as inside. */
    fun contains(p: Polygon, x: Long, y: Long): Boolean = side(p, x, y) >= 0

    /** Where (x, y) lies against [p], exactly: 1 inside, 0 on its boundary, -1 outside (crossing test, half-open on y). */
    private fun side(p: Polygon, x: Long, y: Long): Int {
        val xy = p.xy
        val n = p.size
        if (n == 0) return -1
        var inside = false
        var xi = xy[2 * n - 2]; var yi = xy[2 * n - 1]
        for (j in 0 until n) {
            val xj = xy[2 * j]; val yj = xy[2 * j + 1]
            val s = edgeSide(xi, yi, xj, yj, x, y)
            if (s == 0) return 0
            if (s < 0) inside = !inside
            xi = xj; yi = yj
        }
        return if (inside) 1 else -1
    }

    /**
     * What the edge (xi, yi)-(xj, yj) says of (x, y), exactly: 0 the point is on it, -1 the ray from the point toward +x
     * crosses it, half-open on y, 1 neither.
     */
    internal fun edgeSide(xi: Long, yi: Long, xj: Long, yj: Long, x: Long, y: Long): Int {
        // an edge wholly above or below the point's height is neither crossed nor touched
        if ((yi > y && yj > y) || (yi < y && yj < y)) return 1
        // which side of the edge's line the point lies on: 0 on it
        val c = (xj - xi) * (y - yi) - (x - xi) * (yj - yi)
        if (c == 0L) return if (x >= minOf(xi, xj) && x <= maxOf(xi, xj)) 0 else 1      // on it: collinear and within its box
        return if ((yi > y) != (yj > y) && (yj > yi) == (c > 0)) -1 else 1
    }
}
