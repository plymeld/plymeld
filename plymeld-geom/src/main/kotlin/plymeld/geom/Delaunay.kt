package plymeld.geom

import java.math.BigInteger

/**
 * Delaunay triangulation of a point set (µm grid points), incremental Bowyer-Watson.
 *
 * Predicates: orientation is exact in doubles (coordinates below 2^26 µm, products below 2^53);
 * the in-circle test is evaluated in doubles and re-evaluated exactly (BigInteger) when the
 * result is within its rounding error of zero. Duplicate points are skipped.
 * Triangles are counter-clockwise; [nb] (3 per triangle) is the neighbor across the edge
 * OPPOSITE vertex i (-1 = none).
 *
 * Data layout: flat primitive arrays with index access, nothing boxed. A triangle is a slot t: its vertices are
 * `tv[3t..3t+2]`, its neighbors `tn[3t..3t+2]`, its liveness `alive[t]`; dead slots go on the `free` stack and are
 * reused, last freed first. Each insert's working sets (the cavity, the stack it is searched from, its boundary edges,
 * the new triangles) are buffers kept from one insert to the next, grown by doubling. Membership is by stamp, not by
 * set: each insert takes a new stamp; a triangle is in the cavity when its `mark` holds it, and a vertex starts or ends
 * a boundary edge when its `startMark` or `endMark` holds it, the new triangle there in `byStart` or `byEnd`. The
 * insertion order's spatial keys are computed once per point and sorted with their points.
 */
class Delaunay(xs: LongArray, ys: LongArray) {
    val n = xs.size
    /** Point coordinates: the input points, then the 3 super-triangle vertices. */
    val px = LongArray(n + 3); val py = LongArray(n + 3)
    private var tv = IntArray(0); private var tn = IntArray(0); private var alive = BooleanArray(0)
    /** Per triangle slot: the stamp of the last insert whose cavity held it. */
    private var mark = IntArray(0)
    /** Slots of dead triangles, reused last freed first: memory stays proportional to the live triangulation. */
    private var free = IntArray(16); private var freeSize = 0
    var triangleCount = 0; private set

    // one insert's working sets, kept for the next (each grows by doubling)
    private var stamp = 0
    private var cavity = IntArray(16); private var stack = IntArray(16)
    /** The cavity's boundary edges (edgeA to edgeB, counter-clockwise), the triangle outside each, the new triangle on each. */
    private var edgeA = IntArray(16); private var edgeB = IntArray(16); private var outer = IntArray(16); private var created = IntArray(16)
    /** Per vertex: the new triangle whose boundary edge starts / ends there, valid where its mark holds this insert's stamp. */
    private val byStart = IntArray(n + 3); private val byEnd = IntArray(n + 3)
    private val startMark = IntArray(n + 3); private val endMark = IntArray(n + 3)

    init {
        require(xs.size == ys.size)
        for (i in 0 until n) { px[i] = xs[i]; py[i] = ys[i] }
        var minX = Long.MAX_VALUE; var minY = Long.MAX_VALUE; var maxX = Long.MIN_VALUE; var maxY = Long.MIN_VALUE
        for (i in 0 until n) { minX = minOf(minX, xs[i]); maxX = maxOf(maxX, xs[i]); minY = minOf(minY, ys[i]); maxY = maxOf(maxY, ys[i]) }
        if (n == 0) { minX = 0; minY = 0; maxX = 1; maxY = 1 }
        val d = maxOf(maxX - minX, maxY - minY, 1L) * 20
        val cx = (minX + maxX) / 2; val cy = (minY + maxY) / 2
        px[n] = cx - 2 * d; py[n] = cy - d; px[n + 1] = cx + 2 * d; py[n + 1] = cy - d; px[n + 2] = cx; py[n + 2] = cy + 2 * d
        grow(2 * n + 16)
        addTri(n, n + 1, n + 2, -1, -1, -1)
        // Biased randomized insertion order: a seeded shuffle split into doubling rounds, spatial
        // (Morton) order within each round. Pure spatial order fed thousands of collinear samples of
        // one straight outline edge in sequence, the worst case of incremental Delaunay: quadratic
        // work, and out of memory on a large layer. Seeded: same output every run.
        val order = IntArray(n) { it }
        shuffle(order, java.util.Random(0x5EED))
        val key = LongArray(n); val keyTmp = LongArray(n); val orderTmp = IntArray(n)
        var lo = 0; var size = 1
        while (lo < n) {
            val hi = minOf(n, lo + size)
            for (i in lo until hi) key[i] = morton(xs[order[i]] - minX, ys[order[i]] - minY)
            stableSort(key, order, lo, hi, keyTmp, orderTmp)
            lo = hi; size *= 2
        }
        var last = 0
        for (p in order) last = insert(p, last)
    }

    /** The permutation `java.util.Collections.shuffle` makes of a list with the same generator (Fisher-Yates from the end). */
    private fun shuffle(a: IntArray, rnd: java.util.Random) {
        for (i in a.size downTo 2) { val j = rnd.nextInt(i); val t = a[i - 1]; a[i - 1] = a[j]; a[j] = t }
    }

    /** Sorts `idx[lo, hi)` by `key[lo, hi)`, equal keys kept in their order (bottom-up merge sort through the tmp arrays). */
    private fun stableSort(key: LongArray, idx: IntArray, lo: Int, hi: Int, keyTmp: LongArray, idxTmp: IntArray) {
        val len = hi - lo
        var w = 1
        while (w < len) {
            var s = lo
            while (s < hi) {
                val m = minOf(s + w, hi); val e = minOf(s + 2 * w, hi)
                var i = s; var j = m; var o = s
                while (i < m && j < e) {
                    if (key[j] < key[i]) { keyTmp[o] = key[j]; idxTmp[o++] = idx[j++] } else { keyTmp[o] = key[i]; idxTmp[o++] = idx[i++] }
                }
                while (i < m) { keyTmp[o] = key[i]; idxTmp[o++] = idx[i++] }
                while (j < e) { keyTmp[o] = key[j]; idxTmp[o++] = idx[j++] }
                s += 2 * w
            }
            System.arraycopy(keyTmp, lo, key, lo, len); System.arraycopy(idxTmp, lo, idx, lo, len)
            w *= 2
        }
    }

    private fun morton(x: Long, y: Long): Long {
        var r = 0L
        val xi = (x shr 4).coerceIn(0, (1L shl 30) - 1); val yi = (y shr 4).coerceIn(0, (1L shl 30) - 1)
        for (b in 0 until 30) r = r or (((xi shr b) and 1L) shl (2 * b)) or (((yi shr b) and 1L) shl (2 * b + 1))
        return r
    }

    private fun grow(cap: Int) {
        if (tv.size >= 3 * cap) return
        tv = tv.copyOf(3 * cap); tn = tn.copyOf(3 * cap); alive = alive.copyOf(cap); mark = mark.copyOf(cap)
    }

    private fun addTri(a: Int, b: Int, c: Int, na: Int, nb: Int, nc: Int): Int {
        val t = if (freeSize > 0) free[--freeSize] else {
            if (triangleCount + 1 > alive.size) grow(alive.size * 2 + 16)
            triangleCount++
        }
        tv[3 * t] = a; tv[3 * t + 1] = b; tv[3 * t + 2] = c
        tn[3 * t] = na; tn[3 * t + 1] = nb; tn[3 * t + 2] = nc
        alive[t] = true
        return t
    }

    fun isAlive(t: Int) = alive[t]
    fun v(t: Int, i: Int) = tv[3 * t + i]
    fun nb(t: Int, i: Int) = tn[3 * t + i]
    /** Whether triangle t uses a super-triangle vertex (not part of the real triangulation). */
    fun isSuper(t: Int) = tv[3 * t] >= n || tv[3 * t + 1] >= n || tv[3 * t + 2] >= n

    private fun orient(a: Int, b: Int, c: Int): Long =
        (px[b] - px[a]) * (py[c] - py[a]) - (py[b] - py[a]) * (px[c] - px[a])

    /** > 0: d inside the circumcircle of the CCW triangle (a, b, c). */
    private fun inCircle(a: Int, b: Int, c: Int, d: Int): Int {
        val adx = (px[a] - px[d]).toDouble(); val ady = (py[a] - py[d]).toDouble()
        val bdx = (px[b] - px[d]).toDouble(); val bdy = (py[b] - py[d]).toDouble()
        val cdx = (px[c] - px[d]).toDouble(); val cdy = (py[c] - py[d]).toDouble()
        val al = adx * adx + ady * ady; val bl = bdx * bdx + bdy * bdy; val cl = cdx * cdx + cdy * cdy
        val det = adx * (bdy * cl - bl * cdy) - ady * (bdx * cl - bl * cdx) + al * (bdx * cdy - bdy * cdx)
        val perm = Math.abs(adx) * (Math.abs(bdy) * cl + bl * Math.abs(cdy)) + Math.abs(ady) * (Math.abs(bdx) * cl + bl * Math.abs(cdx)) +
            al * (Math.abs(bdx) * Math.abs(cdy) + Math.abs(bdy) * Math.abs(cdx))
        if (Math.abs(det) > 1e-14 * perm) return if (det > 0) 1 else -1
        // exact (near-cocircular points only)
        fun bi(v: Long) = BigInteger.valueOf(v)
        val ax = bi(px[a] - px[d]); val ay = bi(py[a] - py[d]); val bx = bi(px[b] - px[d]); val by = bi(py[b] - py[d])
        val cx = bi(px[c] - px[d]); val cy = bi(py[c] - py[d])
        val aL = ax * ax + ay * ay; val bL = bx * bx + by * by; val cL = cx * cx + cy * cy
        val e = ax * (by * cL - bL * cy) - ay * (bx * cL - bL * cx) + aL * (bx * cy - by * cx)
        return e.signum()
    }

    /** Inserts point p; [start]: a triangle to start the walk from. Returns a new triangle. */
    private fun insert(p: Int, start: Int): Int {
        // walk to the triangle containing p
        var t = start
        if (t >= triangleCount || !alive[t]) { t = 0; while (!alive[t]) t++ }
        var guard = 0
        walk@ while (true) {
            if (++guard > 4 * triangleCount + 100) error("Delaunay walk did not terminate")
            for (i in 0 until 3) {
                val a = tv[3 * t + (i + 1) % 3]; val b = tv[3 * t + (i + 2) % 3]
                if (orient(a, b, p) < 0) { t = tn[3 * t + i]; continue@walk }
            }
            break
        }
        for (i in 0 until 3) { val q = tv[3 * t + i]; if (px[q] == px[p] && py[q] == py[p]) return t }   // duplicate
        // cavity: triangles whose circumcircle contains p, connected to t (searched depth first)
        val st = ++stamp
        var cav = 0; var sp = 0
        stack[sp++] = t; mark[t] = st
        while (sp > 0) {
            val c = stack[--sp]
            if (cav == cavity.size) cavity = cavity.copyOf(2 * cav)
            cavity[cav++] = c
            for (i in 0 until 3) {
                val o = tn[3 * c + i]
                if (o < 0 || mark[o] == st) continue
                if (inCircle(tv[3 * o], tv[3 * o + 1], tv[3 * o + 2], p) > 0) {
                    mark[o] = st
                    if (sp == stack.size) stack = stack.copyOf(2 * sp)
                    stack[sp++] = o
                }
            }
        }
        // boundary edges (a, b) of the cavity, CCW, with the outside neighbor
        var ne = 0
        for (k in 0 until cav) {
            val c = cavity[k]
            for (i in 0 until 3) {
                val o = tn[3 * c + i]
                if (o >= 0 && mark[o] == st) continue
                if (ne == edgeA.size) {
                    edgeA = edgeA.copyOf(2 * ne); edgeB = edgeB.copyOf(2 * ne); outer = outer.copyOf(2 * ne); created = created.copyOf(2 * ne)
                }
                edgeA[ne] = tv[3 * c + (i + 1) % 3]; edgeB[ne] = tv[3 * c + (i + 2) % 3]; outer[ne] = o; ne++
            }
        }
        for (k in 0 until cav) {
            val c = cavity[k]
            alive[c] = false
            if (freeSize == free.size) free = free.copyOf(2 * freeSize)
            free[freeSize++] = c
        }
        // new triangles (a, b, p): neighbor across (a, b) = outer; across (b, p) / (p, a) = new triangles
        for (k in 0 until ne) {
            val a = edgeA[k]; val b = edgeB[k]
            val nt = addTri(a, b, p, -1, -1, outer[k])
            created[k] = nt
            byStart[a] = nt; startMark[a] = st; byEnd[b] = nt; endMark[b] = st
            val o = outer[k]
            if (o >= 0) for (i in 0 until 3) {
                // the old neighbor's edge (b, a) now faces nt
                if (tv[3 * o + (i + 1) % 3] == b && tv[3 * o + (i + 2) % 3] == a) tn[3 * o + i] = nt
            }
        }
        for (k in 0 until ne) {
            val nt = created[k]; val a = edgeA[k]; val b = edgeB[k]
            // every boundary vertex starts one edge and ends one: the boundary is one closed loop around p
            check(startMark[b] == st && endMark[a] == st) { "Delaunay cavity boundary is not a closed loop" }
            // edge (b, p) is opposite vertex a (index 0): the new triangle starting at b
            tn[3 * nt] = byStart[b]
            // edge (p, a) is opposite vertex b (index 1): the new triangle ending at a
            tn[3 * nt + 1] = byEnd[a]
        }
        return created[0]
    }
}
