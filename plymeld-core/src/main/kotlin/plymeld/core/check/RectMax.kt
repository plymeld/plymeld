package plymeld.core.check

/**
 * A grid of [nx] by [ny] values that only ever rise ([raise]), asked for the highest value over a rectangle of cells
 * ([max]): a two-level segment tree (one over the columns, each node of it one over the rows), both a raise and a question
 * taking time in the logarithms of the grid's sides, not its area. The head's rule asks the highest plastic under the
 * head's outline at a few points per block of lines; the maximum slid over the whole grid for each block instead takes time
 * in the grid's area times the blocks, which grows with the print's footprint times its lines. Every cell starts at
 * negative infinity.
 */
class RectMax(val nx: Int, val ny: Int) {
    init { require(nx > 0 && ny > 0) { "a grid of $nx x $ny cells" } }
    private val t = DoubleArray(4 * nx * ny) { Double.NEGATIVE_INFINITY }
    private val w = 2 * ny

    /** Raises cell ([i], [j]) to [v] where [v] is higher. */
    fun raise(i: Int, j: Int, v: Double) {
        var a = i + nx
        while (a > 0) {
            var b = j + ny
            val row = a * w
            while (b > 0) { if (v > t[row + b]) t[row + b] = v; b = b shr 1 }
            a = a shr 1
        }
    }

    /** The highest value over cells [i0]..[i1] by [j0]..[j1] (inclusive, clipped to the grid); negative infinity where none. */
    fun max(i0: Int, i1: Int, j0: Int, j1: Int): Double {
        var lo = maxOf(0, i0) + nx; var hi = minOf(nx - 1, i1) + nx + 1
        val b0 = maxOf(0, j0) + ny; val b1 = minOf(ny - 1, j1) + ny + 1
        var out = Double.NEGATIVE_INFINITY
        if (lo >= hi || b0 >= b1) return out
        while (lo < hi) {
            if (lo and 1 == 1) { out = maxOf(out, column(lo, b0, b1)); lo++ }
            if (hi and 1 == 1) { hi--; out = maxOf(out, column(hi, b0, b1)) }
            lo = lo shr 1; hi = hi shr 1
        }
        return out
    }

    private fun column(a: Int, b0In: Int, b1In: Int): Double {
        var lo = b0In; var hi = b1In; val row = a * w
        var out = Double.NEGATIVE_INFINITY
        while (lo < hi) {
            if (lo and 1 == 1) { out = maxOf(out, t[row + lo]); lo++ }
            if (hi and 1 == 1) { hi--; out = maxOf(out, t[row + hi]) }
            lo = lo shr 1; hi = hi shr 1
        }
        return out
    }
}
