package plymeld.geom

/**
 * Boolean operations on polygon sets (see DESIGN.md): split all edges at their
 * intersections ([Arrangement]), decide for every piece whether the fill differs
 * across it (winding numbers of A and B on each side, nonzero rule), orient the kept
 * pieces with the filled side on the left, and stitch them into loops.
 *
 * Coordinates must satisfy |c| <= 2^29: side tests run on doubled coordinates.
 *
 * Both inputs may contain overlapping or self-overlapping rings; the nonzero rule
 * makes them well-defined. Output: outers CCW, holes CW, no collinear vertices.
 */
object Booleans {
    enum class Op { UNION, INTERSECTION, DIFFERENCE, XOR }

    fun union(a: List<Polygon>, b: List<Polygon>) = op(a, b, Op.UNION)
    fun intersection(a: List<Polygon>, b: List<Polygon>) = op(a, b, Op.INTERSECTION)
    fun difference(a: List<Polygon>, b: List<Polygon>) = op(a, b, Op.DIFFERENCE)
    fun xor(a: List<Polygon>, b: List<Polygon>) = op(a, b, Op.XOR)

    /** Resolves self-overlap in one set (nonzero rule): union with nothing. */
    fun normalize(a: List<Polygon>) = op(a, emptyList(), Op.UNION)

    /** Union of one set under the POSITIVE rule (inside = winding > 0): keeps only regions wound CCW. */
    fun unionPositive(a: List<Polygon>): List<Polygon> = op(a, emptyList(), Op.UNION, positiveA = true)

    fun op(a: List<Polygon>, b: List<Polygon>, op: Op, positiveA: Boolean = false): List<Polygon> {
        val kept = keptPieces(a, b, op, null, positiveA)
        val t = System.nanoTime()
        val r = try { assemble(kept) } catch (e: IllegalStateException) {
            // crash dump: the exact operands, replayable with CrashDump.read (then rethrow — never swallow)
            val dir = java.nio.file.Path.of(System.getProperty("java.io.tmpdir"), "plymeld-crash")
            java.nio.file.Files.createDirectories(dir)
            val f = dir.resolve("boolean-${System.nanoTime()}.txt")
            java.nio.file.Files.writeString(f, CrashDump.write(a, b, op, positiveA))
            throw IllegalStateException("${e.message}; operands dumped to $f", e)
        }
        Profile.assembleNs.add(System.nanoTime() - t)
        Profile.ops.increment()
        return r
    }

    /** Cheap phase counters (always on; a few nanoTime calls per op). Safe from several threads. */
    object Profile {
        val ops = java.util.concurrent.atomic.LongAdder(); val inputEdges = java.util.concurrent.atomic.LongAdder(); val pieces = java.util.concurrent.atomic.LongAdder()
        val splitNs = java.util.concurrent.atomic.LongAdder(); val windingNs = java.util.concurrent.atomic.LongAdder(); val assembleNs = java.util.concurrent.atomic.LongAdder()
        fun reset() { for (c in listOf(ops, inputEdges, pieces, splitNs, windingNs, assembleNs)) c.reset() }
        fun report() = "ops=${ops.sum()} inputEdges=${inputEdges.sum()} pieces=${pieces.sum()} split=%.0fms winding=%.0fms assemble=%.0fms".format(splitNs.sum() / 1e6, windingNs.sum() / 1e6, assembleNs.sum() / 1e6)
    }

    /**
     * The kept pieces, each oriented with the filled side on its left: from point [from] to point [to] of [points], in the
     * order of the pieces they are.
     */
    internal class Kept(val points: PointSet, pieces: Int) {
        val from = IntList(pieces); val to = IntList(pieces)
        /** At how many pieces the windings were measured. */
        var measured = 0
        val size: Int get() = from.size
        fun x0(i: Int) = points.x(from[i]); fun y0(i: Int) = points.y(from[i]); fun x1(i: Int) = points.x(to[i]); fun y1(i: Int) = points.y(to[i])
    }

    /**
     * Which pieces are kept, and their orientation; `log` receives one line per piece when given.
     *
     * The windings beside a piece are those beside the next one wherever the two meet at a point no other piece touches:
     * nothing lies between them for the winding to change at. So they are measured once per CHAIN of such pieces (an
     * outline nothing crosses is one chain), at its first piece; and round a point where chains meet, those beside one of
     * them give all the others' ([around]), so one chain of each connected group is measured. [chainsOf]: how the pieces make
     * chains ([chains]); a log measures at every piece ([eachPiece]). [each]: every chain measured, none taken from another.
     */
    internal fun keptPieces(a: List<Polygon>, b: List<Polygon>, op: Op, log: StringBuilder?, positiveA: Boolean = false,
                            chainsOf: (IntArray, IntArray, Int) -> IntArray = if (log != null) ::eachPiece else ::chains,
                            each: Boolean = log != null): Kept {
        fun inA(w: Int) = if (positiveA) w > 0 else w != 0
        val t0 = System.nanoTime()
        val input = Arrangement.edgesOf(a, b)
        val pieces = Arrangement.split(input)
        val t1 = System.nanoTime()
        Profile.splitNs.add(t1 - t0); Profile.inputEdges.add(input.size.toLong()); Profile.pieces.add(pieces.size.toLong())
        val n = pieces.size
        val points = PointSet(n)
        val from = IntArray(n); val to = IntArray(n)
        for (i in 0 until n) { from[i] = points.add(pieces.x0(i), pieces.y0(i)); to[i] = points.add(pieces.x1(i), pieces.y1(i)) }
        val chain = chainsOf(from, to, points.size)
        // Windings are measured against the SPLIT pieces of each input, not its original
        // edges: split points are rounded, so a piece's midpoint can sit a fraction of a
        // grid unit off the original edge and the side test there has an arbitrary sign.
        // Each input's pieces still form closed chains, and every piece contains its own
        // midpoint exactly. (Without it a union can come out empty.)
        val windings = Windings(pieces)
        val known = if (each) null else around(pieces, from, to, points, chain, windings)
        val fills = ByteArray(n)                  // per chain's first piece: 1 filled on the left, 2 on the right, 3 both, 0 neither
        val kept = Kept(points, n)
        // the kept pieces leaving each point, linked: a piece kept from both inputs is kept once
        val leaving = IntArray(points.size); val nextLeaving = IntList(n)
        for (i in 0 until n) {
            val c = chain[i]
            if (c == i) {                         // a chain's first piece comes before its others
                if (known == null) windings.beside(i) else windings.take(known, i)
                val fl = fill(op, inA(windings.leftA), windings.leftB != 0); val fr = fill(op, inA(windings.rightA), windings.rightB != 0)
                fills[i] = ((if (fl) 1 else 0) + (if (fr) 2 else 0)).toByte()
                log?.append("piece $i tag=${pieces.tag[i]} ${pieces.p(i)}->${pieces.q(i)}  wA(L,R)=(${windings.leftA},${windings.rightA}) wB(L,R)=(${windings.leftB},${windings.rightB}) fill(L,R)=($fl,$fr) ${if (fl == fr) "drop" else if (fl) "keep" else "keep-reversed"}\n")
            }
            val f = fills[c].toInt()
            if (f == 0 || f == 3) continue
            val s = if (f == 1) from[i] else to[i]; val t = if (f == 1) to[i] else from[i]
            var k = leaving[s]
            while (k != 0 && kept.to[k - 1] != t) k = nextLeaving[k - 1]
            if (k != 0) continue                  // identical kept piece from the other input
            kept.from.add(s); kept.to.add(t)
            nextLeaving.add(leaving[s]); leaving[s] = kept.size
        }
        Profile.windingNs.add(System.nanoTime() - t1)
        kept.measured = windings.asked
        return kept
    }

    /**
     * Per piece, the first piece (the lowest number) of its chain: the pieces following each other through points where
     * exactly one piece ends and one begins and no other touches.
     */
    internal fun chains(from: IntArray, to: IntArray, points: Int): IntArray {
        val n = from.size
        // the one piece leaving / reaching each point: its number + 1, 0 for none, -1 for several
        val out = IntArray(points); val into = IntArray(points)
        for (i in 0 until n) {
            out[from[i]] = if (out[from[i]] == 0) i + 1 else -1
            into[to[i]] = if (into[to[i]] == 0) i + 1 else -1
        }
        val chain = IntArray(n) { -1 }
        for (i in 0 until n) {
            if (chain[i] >= 0) continue
            var p = i
            while (p >= 0 && chain[p] < 0) { chain[p] = i; val v = to[p]; p = if (into[v] > 0 && out[v] > 0) out[v] - 1 else -1 }
            p = if (into[from[i]] > 0 && out[from[i]] > 0) into[from[i]] - 1 else -1
            while (p >= 0 && chain[p] < 0) { chain[p] = i; val v = from[p]; p = if (into[v] > 0 && out[v] > 0) into[v] - 1 else -1 }
        }
        return chain
    }

    /** Every piece a chain of its own ([chains]' form): the windings measured at each. */
    @Suppress("UNUSED_PARAMETER")
    internal fun eachPiece(from: IntArray, to: IntArray, points: Int): IntArray = IntArray(from.size) { it }

    /**
     * The windings beside each chain ([Windings.take]'s form, at its first piece's number): one chain of each connected group
     * measured, the others' taken round the points they meet at. Round a point, from one direction's pieces to the next nothing
     * lies between, and over a direction's pieces the winding changes by one for each: up, counter-clockwise, over one leaving
     * the point, down over one reaching it. Null where the pieces do not bear that out (two leaving a point one way but ending
     * apart, or a chain given two answers): each is measured then.
     */
    private fun around(pieces: Arrangement.Edges, from: IntArray, to: IntArray, points: PointSet, chain: IntArray, windings: Windings): IntArray? {
        val n = from.size; val m = points.size
        val ins = IntArray(m); val outs = IntArray(m)
        for (i in 0 until n) { outs[from[i]]++; ins[to[i]]++ }
        // the ends of chains at each point they meet at: 2 i for piece i leaving it, 2 i + 1 for one reaching it
        fun meets(p: Int) = ins[p] != 1 || outs[p] != 1
        val start = IntArray(m + 1)
        for (i in 0 until n) { if (meets(from[i])) start[from[i] + 1]++; if (meets(to[i])) start[to[i] + 1]++ }
        for (p in 0 until m) start[p + 1] += start[p]
        val ends = IntArray(start[m]); val fill = start.copyOf()
        val first = IntArray(n) { -1 }; val last = IntArray(n) { -1 }                  // a chain's ends
        for (i in 0 until n) {
            if (meets(from[i])) { ends[fill[from[i]]++] = 2 * i; first[chain[i]] = 2 * i }
            if (meets(to[i])) { ends[fill[to[i]]++] = 2 * i + 1; last[chain[i]] = 2 * i + 1 }
        }
        fun at(e: Int) = if (e and 1 == 0) from[e shr 1] else to[e shr 1]
        fun far(e: Int) = if (e and 1 == 0) to[e shr 1] else from[e shr 1]
        fun dx(e: Int) = points.x(far(e)) - points.x(at(e))
        fun dy(e: Int) = points.y(far(e)) - points.y(at(e))
        fun lower(x: Long, y: Long) = y < 0 || y == 0L && x < 0
        /** Whether end [e]'s direction comes before end [g]'s, counter-clockwise from +x: below 0; 0: the same way. */
        fun turn(e: Int, g: Int): Int {
            val ex = dx(e); val ey = dy(e); val gx = dx(g); val gy = dy(g)
            val el = lower(ex, ey); val gl = lower(gx, gy)
            if (el != gl) return if (gl) -1 else 1
            val o = ex * gy - ey * gx
            return if (o > 0) -1 else if (o < 0) 1 else 0
        }
        val w = IntArray(4 * n); val done = BooleanArray(n)                          // left A, right A, left B, right B
        val round = BooleanArray(m); val stack = IntList(64)
        /** Round the point end [e] is at, its chain's windings known; false where they disagree. */
        fun go(e: Int): Boolean {
            val p = at(e); if (round[p]) return true
            round[p] = true
            val a = start[p]; val b = start[p + 1]
            for (i in a + 1 until b) { val v = ends[i]; var k = i - 1; while (k >= a && turn(ends[k], v) > 0) { ends[k + 1] = ends[k]; k-- }; ends[k + 1] = v }
            // from the direction [e] lies in, once round
            var g = a; while (turn(ends[g], e) != 0) g++
            val c0 = 4 * chain[e shr 1]
            // the side clockwise of an end's direction: right of a piece leaving, left of one reaching
            var cwA = w[c0 + (if (e and 1 == 0) 1 else 0)]; var cwB = w[c0 + (if (e and 1 == 0) 3 else 2)]
            var left = b - a; var k = g
            while (left > 0) {
                var h = k; var ccwA = cwA; var ccwB = cwB
                while (h < b && turn(ends[h], ends[k]) == 0) { val v = ends[h]
                    if (far(v) != far(ends[k])) return false
                    val by = if (v and 1 == 0) 1 else -1
                    if (pieces.tag[v shr 1] == 0) ccwA += by else ccwB += by
                    h++ }
                for (q in k until h) { val v = ends[q]; val c = chain[v shr 1]; val leaves = v and 1 == 0
                    val la = if (leaves) ccwA else cwA; val ra = if (leaves) cwA else ccwA; val lb = if (leaves) ccwB else cwB; val rb = if (leaves) cwB else ccwB
                    if (done[c]) { if (w[4 * c] != la || w[4 * c + 1] != ra || w[4 * c + 2] != lb || w[4 * c + 3] != rb) return false }
                    else { done[c] = true; w[4 * c] = la; w[4 * c + 1] = ra; w[4 * c + 2] = lb; w[4 * c + 3] = rb; stack.add(c) }
                }
                left -= h - k; k = if (h == b) a else h; cwA = ccwA; cwB = ccwB
            }
            return true
        }
        for (i in 0 until n) {
            if (chain[i] != i || done[i]) continue
            windings.beside(i); done[i] = true
            w[4 * i] = windings.leftA; w[4 * i + 1] = windings.rightA; w[4 * i + 2] = windings.leftB; w[4 * i + 3] = windings.rightB
            stack.add(i)
            while (stack.size > 0) { val c = stack.pop()
                if (first[c] >= 0 && !go(first[c]) || last[c] >= 0 && !go(last[c])) return null }
        }
        return w
    }

    /** Up to this many measured, every piece is looked at for each (a comparison or two apiece) rather than a band index built. */
    private const val FEW_CHAINS = 16

    /** Debug: runs the op, writes an SVG of inputs / kept pieces / result, returns a text log. */
    fun explain(a: List<Polygon>, b: List<Polygon>, op: Op, svg: java.nio.file.Path): String {
        val log = StringBuilder()
        val kept = keptPieces(a, b, op, log)
        val keptArr = LongArray(kept.size * 4) { k -> val i = k / 4; when (k % 4) { 0 -> kept.x0(i); 1 -> kept.y0(i); 2 -> kept.x1(i); else -> kept.y1(i) } }
        val result = assemble(kept)
        log.append("kept pieces: ${kept.size}; result loops: ${result.size}; areas: ${result.map { "%.3f".format(it.signedAreaMm2()) }}\n")
        DebugSvg.write(svg,
            DebugSvg.Layer("A", "#1f77b4", a), DebugSvg.Layer("B", "#ff7f0e", b),
            DebugSvg.Layer("kept pieces", "#d62728", pieces = keptArr), DebugSvg.Layer("result", "#2ca02c", result))
        return log.toString()
    }

    private fun fill(op: Op, inA: Boolean, inB: Boolean) = when (op) {
        Op.UNION -> inA || inB
        Op.INTERSECTION -> inA && inB
        Op.DIFFERENCE -> inA && !inB
        Op.XOR -> inA != inB
    }

    /**
     * Winding number of the polygon set (given as its original edges) at a point
     * infinitesimally to the left/right of the midpoint of p->q. Sunday's crossing
     * sum with a horizontal ray to +x, evaluated with symbolic perturbation: all
     * comparisons are made on doubled coordinates against the midpoint 2m = p + q,
     * with ties broken by the perturbation direction n (the left or right normal).
     */
    internal fun windingBeside(edges: Arrangement.Edges, index: BandIndex, p: IntPoint, q: IntPoint, left: Boolean): Int {
        val mx2 = p.x + q.x; val my2 = p.y + q.y            // doubled midpoint
        val dx = q.x - p.x; val dy = q.y - p.y
        val nx = if (left) -dy else dy                         // normal: left = (-dy, dx), right = (dy, -dx)
        val ny = if (left) dx else -dx
        var w = 0
        val band = index.bandOf2(my2)
        for (k in index.start(band) until index.end(band)) {
            val i = index.edge(k)
            val ux2 = 2 * edges.x0(i); val uy2 = 2 * edges.y0(i)
            val vx2 = 2 * edges.x1(i); val vy2 = 2 * edges.y1(i)
            // uy <= Py  with Py = my + eps*ny
            val uLeq = if (uy2 != my2) uy2 < my2 else ny >= 0
            val vGt = if (vy2 != my2) my2 < vy2 else ny < 0
            val vLeq = if (vy2 != my2) vy2 < my2 else ny >= 0
            val uGt = if (uy2 != my2) my2 < uy2 else ny < 0
            if (uLeq && vGt) {
                // upward edge: count if P is left of u->v
                if (sideOf(ux2, uy2, vx2, vy2, mx2, my2, nx, ny) > 0) w++
            } else if (vLeq && uGt) {
                // downward edge: count if P is right of u->v
                if (sideOf(ux2, uy2, vx2, vy2, mx2, my2, nx, ny) < 0) w--
            }
        }
        return w
    }

    /**
     * The windings of both inputs (tags 0 and 1 of [e]) just left and right of a piece's middle, in ONE pass over the pieces
     * the ray may meet (same maths as [windingBeside]): all of them, or after the first few asked for those of the ray's band. A piece wholly
     * to the left of the middle is never met by the ray to the right, and one that passes the ray's height strictly, clear
     * of the middle, counts alike for both sides; only a piece through the middle, or ending at the ray's height, is told
     * apart by the side's normal.
     */
    private class Windings(private val e: Arrangement.Edges) {
        private var index: BandIndex? = null
        /** How many pieces were measured. */
        var asked = 0; private set
        var leftA = 0; private set
        var rightA = 0; private set
        var leftB = 0; private set
        var rightB = 0; private set

        /** Those at 4 [piece] of [known], left A, right A, left B, right B. */
        fun take(known: IntArray, piece: Int) { leftA = known[4 * piece]; rightA = known[4 * piece + 1]; leftB = known[4 * piece + 2]; rightB = known[4 * piece + 3] }

        fun beside(piece: Int) {
            if (++asked > FEW_CHAINS && index == null) index = BandIndex(e)
            val index = index
            leftA = 0; rightA = 0; leftB = 0; rightB = 0
            val xy = e.xy
            val mx2 = e.x0(piece) + e.x1(piece); val my2 = e.y0(piece) + e.y1(piece)            // doubled midpoint
            val dx = e.x1(piece) - e.x0(piece); val dy = e.y1(piece) - e.y0(piece)
            val band = index?.bandOf2(my2) ?: 0
            val lo = index?.start(band) ?: 0; val hi = index?.end(band) ?: e.size
            for (k in lo until hi) {
                val i = index?.edge(k) ?: k
                val uy2 = 2 * xy[4 * i + 1]; val vy2 = 2 * xy[4 * i + 3]
                if ((uy2 > my2 && vy2 > my2) || (uy2 < my2 && vy2 < my2)) continue
                val ux2 = 2 * xy[4 * i]; val vx2 = 2 * xy[4 * i + 2]
                if (ux2 < mx2 && vx2 < mx2) continue
                if (uy2 != my2 && vy2 != my2) {
                    val up = uy2 < my2
                    val o = (vx2 - ux2) * (my2 - uy2) - (vy2 - uy2) * (mx2 - ux2)
                    if (o != 0L) {
                        if (up && o > 0) count(e.tag[i], 1, 1) else if (!up && o < 0) count(e.tag[i], -1, -1)
                        continue
                    }
                }
                count(e.tag[i], crossing(ux2, uy2, vx2, vy2, mx2, my2, -dy, dx), crossing(ux2, uy2, vx2, vy2, mx2, my2, dy, -dx))
            }
        }

        private fun count(tag: Int, left: Int, right: Int) {
            if (tag == 0) { leftA += left; rightA += right } else { leftB += left; rightB += right }
        }

        /** What the edge u-v adds to the winding at m + eps*n: 1 upward with the point on its left, -1 downward with it on its right. */
        private fun crossing(ux2: Long, uy2: Long, vx2: Long, vy2: Long, mx2: Long, my2: Long, nx: Long, ny: Long): Int {
            val uLeq = if (uy2 != my2) uy2 < my2 else ny >= 0
            val vGt = if (vy2 != my2) my2 < vy2 else ny < 0
            val vLeq = if (vy2 != my2) vy2 < my2 else ny >= 0
            val uGt = if (uy2 != my2) my2 < uy2 else ny < 0
            if (uLeq && vGt) return if (sideOf(ux2, uy2, vx2, vy2, mx2, my2, nx, ny) > 0) 1 else 0
            if (vLeq && uGt) return if (sideOf(ux2, uy2, vx2, vy2, mx2, my2, nx, ny) < 0) -1 else 0
            return 0
        }
    }

    /** Sign of orientation(u, v, P) for P = m + eps*n, all in doubled coordinates. */
    private fun sideOf(ux: Long, uy: Long, vx: Long, vy: Long, mx: Long, my: Long, nx: Long, ny: Long): Int {
        val ex = vx - ux; val ey = vy - uy
        val o = ex * (my - uy) - ey * (mx - ux)
        if (o != 0L) return if (o > 0) 1 else -1
        val o2 = ex * ny - ey * nx
        return if (o2 > 0) 1 else if (o2 < 0) -1 else 0
    }

    /** Stitch the kept pieces into loops, taking the tightest left turn at junctions. */
    private fun assemble(kept: Kept): List<Polygon> {
        val m = kept.size
        // the kept pieces leaving each point, linked in their order
        val first = IntArray(kept.points.size); val next = IntArray(m)
        for (s in m - 1 downTo 0) { val v = kept.from[s]; next[s] = first[v]; first[v] = s + 1 }
        val used = BooleanArray(m)
        val out = ArrayList<Polygon>()
        for (s0 in 0 until m) {
            if (used[s0]) continue
            val chain = LongList(64)
            var s = s0
            used[s] = true
            chain.add(kept.x0(s), kept.y0(s))
            var closed = false
            while (true) {
                val end = kept.to[s]
                if (end == kept.from[s0]) { closed = true; break }
                val ex = kept.points.x(end); val ey = kept.points.y(end)
                chain.add(ex, ey)
                var best = -1; var bestAngle = Double.NaN     // the angle is worked out only where there is a choice
                var c = first[end]
                while (c != 0) {
                    val t = c - 1
                    c = next[t]
                    if (used[t]) continue
                    if (best < 0) { best = t; continue }
                    // turn angle from incoming to outgoing, in (-pi, pi]; prefer the sharpest left turn
                    if (bestAngle.isNaN()) bestAngle = turnAngle(kept, s, best)
                    val ang = turnAngle(kept, s, t)
                    if (ang > bestAngle) { best = t; bestAngle = ang }
                }
                if (best < 0) break
                used[best] = true
                s = best
            }
            // A dangling chain means the split or the winding is wrong; dropping it would silently
            // lose a whole polygon (it did: rig plate). Fail loudly instead.
            if (!closed) error("boolean assembly: open chain of ${chain.size / 2} vertices starting at (${chain[0]}, ${chain[1]}) — kernel bug")
            val poly = Polygon(chain.toLongArray()).simplified()
            if (poly.size >= 3 && poly.signedArea2() != 0L) out.add(poly)
        }
        return out
    }

    /** The angle turned at the end of kept piece [s] to go on along kept piece [t], in (-pi, pi]. */
    private fun turnAngle(kept: Kept, s: Int, t: Int): Double {
        val ex = kept.x1(s); val ey = kept.y1(s)
        val inx = (ex - kept.x0(s)).toDouble(); val iny = (ey - kept.y0(s)).toDouble()
        val ox = (kept.x1(t) - ex).toDouble(); val oy = (kept.y1(t) - ey).toDouble()
        return Math.atan2(inx * oy - iny * ox, inx * ox + iny * oy)
    }
}

/**
 * Edges bucketed into horizontal bands by their closed y-range, so a horizontal ray at
 * height y only visits edges whose y-range could contain y. Band count ~ sqrt(edges).
 */
class BandIndex(edges: Arrangement.Edges) {
    private val y0: Long
    private val h: Long
    /** Band k's edges are [items] from [starts]\[k\] until [starts]\[k + 1\], in their order. */
    private val starts: IntArray
    private val items: IntArray
    init {
        var lo = Long.MAX_VALUE; var hi = Long.MIN_VALUE
        for (i in 0 until edges.size) { lo = minOf(lo, edges.y0(i), edges.y1(i)); hi = maxOf(hi, edges.y0(i), edges.y1(i)) }
        if (edges.size == 0) { lo = 0; hi = 0 }
        val n = Math.max(1, Math.sqrt(edges.size.toDouble()).toInt())
        y0 = 2 * lo
        h = Math.max(1, (2 * hi - 2 * lo) / n + 1)          // doubled units
        fun low(i: Int) = ((2 * minOf(edges.y0(i), edges.y1(i)) - y0) / h).toInt().coerceIn(0, n)
        fun high(i: Int) = ((2 * maxOf(edges.y0(i), edges.y1(i)) - y0) / h).toInt().coerceIn(0, n)
        starts = IntArray(n + 2)
        for (i in 0 until edges.size) for (k in low(i)..high(i)) starts[k + 1]++
        for (k in 0..n) starts[k + 1] += starts[k]
        items = IntArray(starts[n + 1])
        val at = starts.copyOf()
        for (i in 0 until edges.size) for (k in low(i)..high(i)) items[at[k]++] = i
    }
    /** The band whose edges' y-range may contain the (doubled) height y2; -1 when none does. */
    fun bandOf2(y2: Long): Int {
        if (y2 < y0) return -1
        val k = (y2 - y0) / h
        return if (k >= starts.size - 1) -1 else k.toInt()
    }
    /** Band [band]'s edges are [edge] of [start] until [end]. */
    fun start(band: Int): Int = if (band < 0) 0 else starts[band]
    fun end(band: Int): Int = if (band < 0) 0 else starts[band + 1]
    fun edge(k: Int): Int = items[k]
}

/** Text dump of boolean operands: one polygon per line, "A|B x y x y ...", plus a header. */
object CrashDump {
    fun write(a: List<Polygon>, b: List<Polygon>, op: Booleans.Op, positiveA: Boolean): String = buildString {
        append("op=$op positiveA=$positiveA\n")
        for (p in a) append("A ").append(p.xy.joinToString(" ")).append('\n')
        for (p in b) append("B ").append(p.xy.joinToString(" ")).append('\n')
    }
    class Dump(val a: List<Polygon>, val b: List<Polygon>, val op: Booleans.Op, val positiveA: Boolean)
    fun read(text: String): Dump {
        val lines = text.lines().filter { it.isNotBlank() }
        val head = lines[0]
        val op = Booleans.Op.valueOf(head.substringAfter("op=").substringBefore(' '))
        val pos = head.substringAfter("positiveA=").trim().toBoolean()
        fun poly(l: String) = Polygon(l.substring(2).trim().split(' ').map { it.toLong() }.toLongArray())
        return Dump(lines.drop(1).filter { it.startsWith("A ") }.map(::poly), lines.drop(1).filter { it.startsWith("B ") }.map(::poly), op, pos)
    }
}
