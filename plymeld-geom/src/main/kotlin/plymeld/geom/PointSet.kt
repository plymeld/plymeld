package plymeld.geom

/**
 * Grid points numbered 0, 1, 2 ... in the order they are first met, each once: exact (the coordinates are compared, never
 * only their hash), held in flat arrays with open addressing (a `HashSet<Long>` boxed every coordinate it was asked for).
 */
internal class PointSet(expected: Int) {
    private var xs = LongArray(maxOf(expected, 8))
    private var ys = LongArray(maxOf(expected, 8))
    /** Slot -> number + 1; 0 is empty. Its length is a power of two, at least twice the points held. */
    private var table = IntArray(tableSize(expected))
    var size = 0; private set

    fun x(i: Int): Long = xs[i]
    fun y(i: Int): Long = ys[i]

    /** The number of ([x], [y]), added when it is new ([size] grows by one). */
    fun add(x: Long, y: Long): Int {
        var slot = hash(x, y) and (table.size - 1)
        while (true) {
            val t = table[slot]
            if (t == 0) break
            if (xs[t - 1] == x && ys[t - 1] == y) return t - 1
            slot = (slot + 1) and (table.size - 1)
        }
        if (size == xs.size) { xs = xs.copyOf(size * 2); ys = ys.copyOf(size * 2) }
        xs[size] = x; ys[size] = y
        table[slot] = ++size
        if (size * 2 > table.size) grow()
        return size - 1
    }

    private fun grow() {
        val t = IntArray(table.size * 2)
        for (i in 0 until size) {
            var slot = hash(xs[i], ys[i]) and (t.size - 1)
            while (t[slot] != 0) slot = (slot + 1) and (t.size - 1)
            t[slot] = i + 1
        }
        table = t
    }

    internal companion object {
        /** A power of two with room for twice [n] entries. */
        fun tableSize(n: Int): Int = Integer.highestOneBit(maxOf(n, 8) * 2 - 1) shl 1

        /** Spreads a pair of longs over an int. */
        fun hash(x: Long, y: Long): Int {
            val h = (x * -0x61c8864680b583ebL + y) * -0x4b47d0c5a7a3d3b5L
            return (h xor (h ushr 32)).toInt()
        }
    }
}
