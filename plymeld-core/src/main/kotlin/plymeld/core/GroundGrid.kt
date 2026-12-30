package plymeld.core

import plymeld.geom.Polygon

/**
 * Which beads lie clear of some ground: a quick reading that may say one meets it that does not, never the other way. The box
 * round a ring of ground takes in the whole layer inside it, so by boxes alone every line of the layer would be taken off it.
 *
 * The cells of a grid over the ground's box that any of it lies in, or an edge of it passes within [CLEAR_UM] of; a bead is
 * clear where none of the cells it may touch is one of them.
 */
internal class GroundGrid(ground: List<Polygon>) {
    private val box = ground.map { it.bounds() }.let { bs -> longArrayOf(bs.minOf { it[0] } - CLEAR_UM, bs.minOf { it[1] } - CLEAR_UM, bs.maxOf { it[2] } + CLEAR_UM, bs.maxOf { it[3] } + CLEAR_UM) }
    private val cell = maxOf(1L, (maxOf(box[2] - box[0], box[3] - box[1]) + SIDE - 1) / SIDE)
    private val nx = ((box[2] - box[0]) / cell).toInt() + 1; private val ny = ((box[3] - box[1]) / cell).toInt() + 1
    private val held = Array(ny) { java.util.BitSet(nx) }

    init {
        // the cells the edges pass, a row at a time; a cell none passes lies in the ground or out of it whole, as its middle does
        val crossed = arrayOfNulls<DoubleArray>(ny); val count = IntArray(ny)
        for (p in ground) for (i in 0 until p.size) {
            val j = (i + 1) % p.size; val x0 = p.x(i); val y0 = p.y(i); val x1 = p.x(j); val y1 = p.y(j)
            spans(x0, y0, x1, y1, CLEAR_UM) { row, a, b -> held[row].set(a, b + 1); false }
            if (y0 == y1) continue
            for (row in rowOf(minOf(y0, y1))..rowOf(maxOf(y0, y1))) { val y = box[1] + (row + 0.5) * cell
                if ((y0 > y) == (y1 > y)) continue
                val xs = crossed[row].let { if (it == null) DoubleArray(8) else if (count[row] == it.size) it.copyOf(2 * it.size) else it }; crossed[row] = xs
                xs[count[row]++] = x0 + (y - y0) / (y1 - y0) * (x1 - x0) }
        }
        for (row in 0 until ny) { val xs = crossed[row] ?: continue; java.util.Arrays.sort(xs, 0, count[row])
            for (k in 0 until count[row] - 1 step 2) { val a = Math.ceil((xs[k] - box[0]) / cell - 0.5).toInt().coerceAtLeast(0); val b = Math.floor((xs[k + 1] - box[0]) / cell - 0.5).toInt().coerceAtMost(nx - 1)
                if (a <= b) held[row].set(a, b + 1) } }
    }

    private fun rowOf(y: Long) = ((y - box[1]) / cell).toInt().coerceIn(0, ny - 1)

    /** Whether the bead of half-width [r] round (x0, y0)-(x1, y1) may meet the ground. */
    fun meets(x0: Long, y0: Long, x1: Long, y1: Long, r: Long): Boolean {
        if (maxOf(x0, x1) + r < box[0] || minOf(x0, x1) - r > box[2] || maxOf(y0, y1) + r < box[1] || minOf(y0, y1) - r > box[3]) return false
        var met = false
        spans(x0, y0, x1, y1, r) { row, a, b -> val at = held[row].nextSetBit(a); met = at in a..b; met }
        return met
    }

    /** The cells, a row at a time, that what lies within [r] of (x0, y0)-(x1, y1) may touch, until [each] says it is enough. */
    private inline fun spans(x0: Long, y0: Long, x1: Long, y1: Long, r: Long, each: (Int, Int, Int) -> Boolean) {
        val lowY = minOf(y0, y1); val highY = maxOf(y0, y1)
        if (highY + r < box[1] || lowY - r > box[3]) return
        for (row in rowOf(lowY - r)..rowOf(highY + r)) {
            // the stretch of the axis within r of the row
            var a = minOf(x0, x1).toDouble(); var b = maxOf(x0, x1).toDouble()
            if (y0 != y1) { val s = (box[1] + row * cell - r - y0).toDouble() / (y1 - y0); val t = (box[1] + (row + 1) * cell + r - y0).toDouble() / (y1 - y0)
                val u = x0 + minOf(s, t).coerceIn(0.0, 1.0) * (x1 - x0); val v = x0 + maxOf(s, t).coerceIn(0.0, 1.0) * (x1 - x0)
                a = minOf(u, v); b = maxOf(u, v) }
            val from = Math.floor((a - r - 1 - box[0]) / cell); val to = Math.floor((b + r + 1 - box[0]) / cell)
            if (to < 0 || from >= nx) continue
            if (each(row, from.toInt().coerceAtLeast(0), to.toInt().coerceAtMost(nx - 1))) return
        }
    }

    private companion object {
        /** How many cells the longer side of the ground's box has: a lookup's fineness, not a dimension of the print. */
        const val SIDE = 512L
        /** How far off a bead's rounded corners may lie, and the ground's (µm). */
        const val CLEAR_UM = 2L
    }
}
