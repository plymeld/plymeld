package plymeld.core

import plymeld.geom.Polygon

/**
 * Which pieces of a layer's ground may hold a place its lines leave bare that a circle fits in: a quick reading that may name a
 * piece that holds none, never pass over one that does. The exact one, every bead cut off the ground ([Walls.BeadCut]), costs
 * a solid layer of a few hundred lines a good part of its planning, and most such layers have no such place.
 *
 * Read at points a grid apart: with a bare circle of radius r about it, a place has a grid point within half a cell's diagonal,
 * and that one's eight neighbors no further than a cell's diagonal and a half; so on a grid of r √2 / 3 a cell all nine lie in the
 * circle, bare. A piece is named where nine such points are bare together. The points are read a row at a time, the ground's and
 * the lines' spans along it, 64 points to a word.
 */
internal object BarePlaces {
    /** The most the grid's rounding moves a polygon's edge by, twice over (µm). */
    private const val ROUNDING_UM = 2L

    /** A line's bead: a capsule of half-width [r] round (x0, y0)-(x1, y1), µm. */
    class Bead(val x0: Double, val y0: Double, val x1: Double, val y1: Double, val r: Double)

    /**
     * For each of [pieces] (an outline and its holes) whether it may hold a circle of radius [radiusUm] clear of [beads], as the
     * exact reading makes them of polygons: a bead's falls short of it by up to [sagUm], the circle's by an arc's own tolerance
     * ([plymeld.geom.Offset]), each by a unit or two of rounding.
     */
    fun maybe(pieces: List<List<Polygon>>, beads: List<Bead>, radiusUm: Long, sagUm: Long): BooleanArray {
        val found = BooleanArray(pieces.size)
        val cell = (radiusUm - plymeld.geom.Offset.ARC_TOLERANCE_UM - ROUNDING_UM) * Math.sqrt(2.0) / 3; val less = sagUm + ROUNDING_UM
        if (pieces.isEmpty()) return found
        if (cell < 1) { found.fill(true); return found }
        val boxes = pieces.map { it[0].bounds() }
        val x0 = boxes.minOf { it[0] }.toDouble(); val x1 = boxes.maxOf { it[2] }; val y0 = boxes.minOf { it[1] }.toDouble(); val y1 = boxes.maxOf { it[3] }
        val nx = ((x1 - x0) / cell).toInt() + 1; val ny = ((y1 - y0) / cell).toInt() + 1; val words = (nx + 63) / 64
        val edges = pieces.flatten().flatMap { p -> (0 until p.size).mapNotNull { i -> val j = (i + 1) % p.size
            if (p.y(i) == p.y(j)) null else doubleArrayOf(p.x(i).toDouble(), p.y(i).toDouble(), p.x(j).toDouble(), p.y(j).toDouble()) } }.sortedBy { minOf(it[1], it[3]) }
        val lines = beads.filter { it.r > less }.sortedBy { minOf(it.y0, it.y1) - it.r }
        val onEdges = Active(edges.size); val onLines = Active(lines.size)
        var xs = DoubleArray(16); val span = DoubleArray(2)
        // the last three rows' points, bare with the one either side of them
        var a = LongArray(words); var b = LongArray(words); var row = LongArray(words); val bare = LongArray(words)
        for (j in 0 until ny) {
            val y = y0 + (j + 0.5) * cell
            onEdges.to(y, { minOf(edges[it][1], edges[it][3]) }) { maxOf(edges[it][1], edges[it][3]) }
            onLines.to(y, { minOf(lines[it].y0, lines[it].y1) - lines[it].r }) { maxOf(lines[it].y0, lines[it].y1) + lines[it].r }
            bare.fill(0)
            var n = 0
            for (k in 0 until onEdges.size) { val e = edges[onEdges[k]]
                if ((e[1] > y) == (e[3] > y)) continue
                if (n == xs.size) xs = xs.copyOf(2 * n)
                xs[n++] = e[0] + (y - e[1]) / (e[3] - e[1]) * (e[2] - e[0]) }
            java.util.Arrays.sort(xs, 0, n)
            for (k in 0 until n - 1 step 2) spanOf(xs[k], xs[k + 1], x0, cell, nx) { q, m -> bare[q] = bare[q] or m }
            for (k in 0 until onLines.size) { val l = lines[onLines[k]]
                if (IslandCheck.capsuleSpan(l.x0, l.y0, l.x1, l.y1, l.r - less, y, span)) spanOf(span[0], span[1], x0, cell, nx) { q, m -> bare[q] = bare[q] and m.inv() } }
            for (q in 0 until words) {
                val left = (bare[q] shl 1) or (if (q > 0) bare[q - 1] ushr 63 else 0L); val right = (bare[q] ushr 1) or (if (q + 1 < words) bare[q + 1] shl 63 else 0L)
                row[q] = bare[q] and left and right
                var nine = row[q] and a[q] and b[q]
                while (nine != 0L) {
                    val x = x0 + (q * 64 + java.lang.Long.numberOfTrailingZeros(nine) + 0.5) * cell; nine = nine and (nine - 1)
                    for ((i, o) in boxes.withIndex()) if (!found[i] && x >= o[0] && x <= o[2] && y - cell >= o[1] && y - cell <= o[3]) found[i] = true
                }
            }
            if (j % 64 == 63 && found.all { it }) return found
            val t = a; a = b; b = row; row = t
        }
        return found
    }

    /** The grid points from [from] to [to] along a row, as the words they lie in and their bits there. */
    private inline fun spanOf(from: Double, to: Double, x0: Double, cell: Double, nx: Int, word: (Int, Long) -> Unit) {
        val i0 = Math.ceil((from - x0) / cell - 0.5).toInt().coerceAtLeast(0); val i1 = Math.floor((to - x0) / cell - 0.5).toInt().coerceAtMost(nx - 1)
        if (i0 > i1) return
        for (q in i0 / 64..i1 / 64) word(q, (if (q == i0 / 64) -1L shl (i0 % 64) else -1L) and (if (q == i1 / 64) -1L ushr (63 - i1 % 64) else -1L))
    }

    /** Which of [n] things, in the order they begin in, a row going up meets. */
    private class Active(private val n: Int) {
        private val at = IntArray(n); private var next = 0
        var size = 0; private set
        operator fun get(k: Int) = at[k]
        inline fun to(y: Double, begins: (Int) -> Double, ends: (Int) -> Double) {
            var kept = 0
            for (k in 0 until size) if (ends(at[k]) >= y) at[kept++] = at[k]
            size = kept
            while (next < n && begins(next) <= y) { if (ends(next) >= y) at[size++] = next; next++ }
        }
    }
}
