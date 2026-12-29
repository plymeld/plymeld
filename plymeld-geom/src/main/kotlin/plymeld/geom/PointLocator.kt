package plymeld.geom

/**
 * Whether points lie on a region, asked many times of one region: exactly what [Polygons.group] and [Polygons.contains]
 * answer (inside an outer, its boundary included, and in none of the holes given to it, their boundaries counting as the
 * hole's), without reading every edge for every point. A ring the point's box test misses is not read at all; a long one
 * keeps its edges in horizontal bands and only the point's band is read.
 */
class PointLocator(region: List<Polygon>) {
    private val groups = Polygons.group(region).map { (outer, holes) -> Group(Ring(outer), holes.map { Ring(it) }) }

    /** Whether ([x], [y]) is on the region. */
    fun contains(x: Long, y: Long): Boolean {
        for (g in groups) if (g.outer.holds(x, y) && g.holes.none { it.holds(x, y) }) return true
        return false
    }

    private class Group(val outer: Ring, val holes: List<Ring>)

    /** One ring: [holds] is [Polygons.contains]. */
    private class Ring(private val p: Polygon) {
        private val box = p.bounds()
        private val bands: Bands? by lazy(LazyThreadSafetyMode.PUBLICATION) { if (p.size > SHORT_RING) Bands(p, box[1], box[3]) else null }

        fun holds(x: Long, y: Long): Boolean {
            if (x < box[0] || x > box[2] || y < box[1] || y > box[3]) return false
            val b = bands ?: return Polygons.contains(p, x, y)
            return b.side(x, y) >= 0
        }
    }

    /** A ring's edges by the horizontal bands their heights reach: about twice the square root of their count of them. */
    private class Bands(p: Polygon, private val y0: Long, y1: Long) {
        private val xy = p.xy
        private val n = p.size
        private val count = Math.max(1, (2 * Math.sqrt(n.toDouble())).toInt())
        private val height = (y1 - y0) / count + 1
        private val starts = IntArray(count + 1)
        private val items: IntArray
        init {
            for (i in 0 until n) for (k in low(i)..high(i)) starts[k + 1]++
            for (k in 0 until count) starts[k + 1] += starts[k]
            items = IntArray(starts[count])
            val at = starts.copyOf()
            for (i in 0 until n) for (k in low(i)..high(i)) items[at[k]++] = i
        }
        private fun next(i: Int) = if (i == n - 1) 0 else i + 1
        private fun low(i: Int) = ((minOf(xy[2 * i + 1], xy[2 * next(i) + 1]) - y0) / height).toInt()
        private fun high(i: Int) = ((maxOf(xy[2 * i + 1], xy[2 * next(i) + 1]) - y0) / height).toInt()

        /** [Polygons.contains]' test over the band's edges: every other edge lies wholly above or below ([y] within the ring's box). */
        fun side(x: Long, y: Long): Int {
            val band = ((y - y0) / height).toInt()
            var inside = false
            for (k in starts[band] until starts[band + 1]) {
                val i = items[k]; val j = next(i)
                val s = Polygons.edgeSide(xy[2 * i], xy[2 * i + 1], xy[2 * j], xy[2 * j + 1], x, y)
                if (s == 0) return 0
                if (s < 0) inside = !inside
            }
            return if (inside) 1 else -1
        }
    }

    private companion object {
        /** A ring of up to this many vertices is read whole. */
        const val SHORT_RING = 32
    }
}
