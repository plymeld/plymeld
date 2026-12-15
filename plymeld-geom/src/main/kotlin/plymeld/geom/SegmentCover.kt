package plymeld.geom

/**
 * How much of a straight segment lies inside an area ([polys]: a normalized set, outers CCW and holes CW, as the boolean
 * core outputs them). The segment is cut where it crosses the area's edges; a piece is inside where its middle is (a point
 * on the boundary counts as inside, [Polygons.contains]). So a segment that only touches the area's edge at a point, or starts on it
 * and leaves, has nothing inside. Plain containment, no margin. µm.
 */
class SegmentCover(private val polys: List<Polygon>) {
    private val groups = Polygons.group(polys)
    private val boxes = groups.map { (o, _) -> o.bounds() }

    /** Whether ([x], [y]) lies in the area: inside an outer and in none of its holes. */
    fun contains(x: Long, y: Long): Boolean = groups.any { (o, hs) -> Polygons.contains(o, x, y) && hs.none { Polygons.contains(it, x, y) } }

    /** The share (0..1) of the segment ([ax], [ay]) -> ([bx], [by]) inside the area. */
    fun share(ax: Double, ay: Double, bx: Double, by: Double): Double {
        if (groups.isEmpty()) return 0.0
        if (boxes.none { b -> maxOf(ax, bx) >= b[0] && minOf(ax, bx) <= b[2] && maxOf(ay, by) >= b[1] && minOf(ay, by) <= b[3] }) return 0.0
        val dx = bx - ax; val dy = by - ay
        val ts = arrayListOf(0.0, 1.0)
        for (p in polys) for (e in 0 until p.size) {
            val cx = p.x(e).toDouble(); val cy = p.y(e).toDouble()
            val ex = p.x((e + 1) % p.size) - cx; val ey = p.y((e + 1) % p.size) - cy
            val den = dx * ey - dy * ex
            if (den == 0.0) continue
            val t = ((cx - ax) * ey - (cy - ay) * ex) / den; val u = ((cx - ax) * dy - (cy - ay) * dx) / den
            if (t > 0.0 && t < 1.0 && u >= 0.0 && u <= 1.0) ts += t
        }
        ts.sort()
        var inside = 0.0
        for (k in 0 until ts.size - 1) {
            val len = ts[k + 1] - ts[k]
            if (len < 1e-9) continue
            val m = (ts[k] + ts[k + 1]) / 2
            if (contains(Math.round(ax + m * dx), Math.round(ay + m * dy))) inside += len
        }
        return inside.coerceIn(0.0, 1.0)
    }
}
