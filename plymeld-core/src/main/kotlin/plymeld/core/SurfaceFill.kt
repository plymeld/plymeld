package plymeld.core

import plymeld.geom.Booleans
import plymeld.geom.Offset
import plymeld.geom.Polygon
import plymeld.geom.Polygons

/**
 * Surface fill patterns beyond parallel lines, as 3MF projects set them per part (e.g. concentric
 * internal solid, Archimedean-chords top and bottom).
 *
 *  - [concentric]: closed loops following the region's edge inward, one line spacing apart;
 *    [concentricCut] centers them on each piece's outer edge and cuts them at its holes.
 *  - [circles]: round rings around each piece's middle, arcs where they do not fit, each running on past its arc
 *    along a wall, narrowed to the ground left there; [spirals] lays a run of whole rings as one spiral, and
 *    [backAndForth] orders the arcs.
 *  - [archimedeanChords]: one Archimedean spiral (radius grows one spacing per turn) about the
 *    center of each connected piece's bounding box, drawn as straight chords and clipped to the
 *    region; what falls in holes is left out.
 */
object SurfaceFill {
    /** Line patterns: filled by parallel hatching (the planner's own). */
    val LINE_PATTERNS = setOf("monotonic", "monotonicline", "rectilinear", "zig-zag", "alignedrectilinear", "line")

    /** Chord tolerance of the spiral (sagitta), µm: a geometric tolerance, not a print parameter. */
    private const val CHORD_TOL_UM = 10.0

    /** Simplification of the concentric reference outline (µm): a geometric tolerance, 40x under a 0.4 mm line. */
    private const val CONCENTRIC_TOL_UM = 10L

    /** Re-anchor every this many rings: a speed/accuracy balance, measured in ConcentricDriftTest. */
    private const val ANCHOR_EVERY = 10

    /**
     * Concentric loops: the first half a spacing inside the edge, then one spacing apart. The
     * reference outline is simplified to within [CONCENTRIC_TOL_UM]; every [ANCHOR_EVERY]th ring is
     * offset from it directly, the rings between from the ring before. Measured on a 4000-vertex
     * ellipse (ConcentricDriftTest): worst error 8.7 um in 0.9 s. The alternatives:
     *  - every ring from the previous one: the offset's grid rounding compounds; rings collapse to
     *    coarse polygons millimeters off (radial "spokes");
     *  - every ring from the outline: accurate but seconds per ring (simplified) to minutes per layer
     *    (unsimplified): the offset's work grows with vertices x distance.
     */
    fun concentric(region: List<Polygon>, spacing: Long): List<Polygon> {
        val out = ArrayList<Polygon>()
        val ref = region.map { it.douglasPeucker(CONCENTRIC_TOL_UM) }.filter { it.size >= 3 }
        var ring: List<Polygon> = emptyList()
        var k = 0
        while (true) {
            ring = (if (k % ANCHOR_EVERY == 0) Offset.offset(ref, -(spacing * k + spacing / 2)) else Offset.offset(ring, -spacing))
                .filter { it.size >= 3 && Math.abs(it.signedAreaMm2()) > 0.001 }
            if (ring.isEmpty()) return out
            out += ring
            k++
        }
    }

    /**
     * A ring or a piece of one: [xy] flat x y ... in µm; [closed] when the ring crosses no hole; [widths], the line's width
     * at each point (µm) where it narrows somewhere ([circles] beside a wall), null = the full width throughout; [arc], where
     * on its circle an open piece of [circles] lies, [circle], which of them a whole one is, null for every other piece;
     * [step], whether it goes on from the piece before it: from the arc whose group it goes on ([backAndForth]), a step along the
     * edge, or within a spiral ([spirals]), from the very point that ends at.
     */
    class Piece(val xy: LongArray, val closed: Boolean, val widths: LongArray? = null, val arc: Arc? = null, val step: Boolean = false, val circle: Circle? = null) {
        /** The same open piece run end to start, its widths with it. */
        fun reversed(): Piece {
            check(!closed) { "a whole ring keeps its direction" }
            val m = xy.size / 2
            return Piece(LongArray(xy.size) { xy[2 * (m - 1 - it / 2) + it % 2] }, false, widths?.reversedArray(), arc, step)
        }
    }

    /**
     * Where an arc of [circles] lies: in the region's [area]th connected piece, on its [ring]th circle from the middle, from
     * the angle [from] (radians) on over [turn], counter-clockwise.
     */
    class Arc(val area: Int, val ring: Int, val from: Double, val turn: Double) {
        /** Whether a ray from the middle meets both arcs somewhere. */
        fun beside(o: Arc): Boolean = ahead(from, o.from) < turn || ahead(o.from, from) < o.turn
        private fun ahead(a: Double, b: Double): Double { val d = (b - a) % (2 * Math.PI); return if (d < 0) d + 2 * Math.PI else d }
    }

    /**
     * A whole circle of [circles]: the [ring]th from the middle ([cx], [cy]) of the region's [area]th connected piece. For the
     * first and the last of a run side by side, [within] and [beyond]: the edge a spiral in place of the run ends at there
     * ([spirals]), toward the middle and away from it.
     */
    class Circle(val area: Int, val ring: Int, val cx: Double, val cy: Double, val within: Edge? = null, val beyond: Edge? = null)

    /**
     * How far from the middle the plastic of a run of circles may go on one [side] of it (1: away from the middle, -1: toward
     * it): to [full] (µm), where another line lies beside it, or as far as a full line lies over a wall nearer than that.
     * [wall]: how far that is, by the angle round the middle, as many equal steps apart, from the angle 0; null: no wall runs
     * near. [takes]: the arcs of the circle next to the run, laid in the same band along the wall, are the spiral's too.
     */
    class Edge(private val full: Double, private val side: Int, private val wall: DoubleArray? = null, val takes: Boolean = false) {
        /** Whether it is as far out all round. */
        val round get() = wall == null || wall.size == 1
        val least get() = if (wall == null) full else upToFull(wall.min())
        val most get() = if (wall == null) full else upToFull(wall.max())
        private fun upToFull(r: Double) = if (side > 0) minOf(r, full) else maxOf(r, full)
        private fun over(angle: Double): Double {
            if (wall == null) return side * Double.POSITIVE_INFINITY
            if (wall.size == 1) return wall[0]
            val u = (angle / (2 * Math.PI)).let { it - Math.floor(it) } * wall.size
            val k = u.toInt() % wall.size
            return wall[k] + (wall[(k + 1) % wall.size] - wall[k]) * (u - Math.floor(u))
        }
        fun at(angle: Double) = upToFull(over(angle))
        /** How much further than the edge a full line would lie over the wall there (without end where there is none). */
        fun spare(angle: Double) = maxOf(0.0, side * (over(angle) - full))
        /** It, as far out all round as where it is nearest the run, if it is round to [tolUm]. */
        fun evened(tolUm: Long) = if (wall == null || wall.max() - wall.min() > tolUm) this else Edge(full, side, doubleArrayOf(if (side > 0) wall.min() else wall.max()), takes)
    }

    /**
     * Rings in the order laid ([pieces]), each closed ring after the first started at its point nearest where the path
     * so far ended and joined onto it when that is at most [maxStepUm] away (the rings beside it: one spacing apart), so a
     * run of rings is ONE path, one start and one end, the steps between rings laid as they go: a radial line of starts
     * and stops (each ring's own start at the back) was the mark a concentric top left. A run of one ring stays a closed
     * loop ([Piece.closed]); an open piece (cut by a hole) and a ring further away start a path of their own. A run in
     * which a ring narrows carries the widths, [widthUm] at the points of the rings that do not. For loops that are not
     * round ("concentric-outside-in"), and the few circles [spirals] leaves.
     */
    fun joined(pieces: List<Piece>, maxStepUm: Long, widthUm: Long = 0L): List<Piece> {
        val out = ArrayList<Piece>()
        var run = ArrayList<Long>(); var runW = ArrayList<Long>(); var narrows = false; var rings = 0; var first: Piece? = null
        fun flush() {
            if (rings == 1) out += first!! else if (rings > 1) out += Piece(run.toLongArray(), false, if (narrows) runW.toLongArray() else null)
            run = ArrayList(); runW = ArrayList(); narrows = false; rings = 0; first = null
        }
        for (p in pieces) {
            if (!p.closed) { flush(); out += p; continue }
            val n = p.xy.size / 2
            var start = 0
            if (rings > 0) {
                val ex = run[run.size - 2]; val ey = run[run.size - 1]
                var best = Double.MAX_VALUE
                for (i in 0 until n) { val d = Math.hypot((p.xy[2 * i] - ex).toDouble(), (p.xy[2 * i + 1] - ey).toDouble()); if (d < best) { best = d; start = i } }
                if (best > maxStepUm) { flush(); start = 0 }
            }
            // the ring from its start round to it again
            for (k in 0..n) { val i = (start + k) % n; run += p.xy[2 * i]; run += p.xy[2 * i + 1]; runW += p.widths?.get(i) ?: widthUm }
            if (p.widths != null) narrows = true
            if (rings == 0) first = p
            rings++
        }
        flush()
        return out
    }

    /**
     * [pieces] (of [circles] on [region], in the order made) with each run of whole circles side by side laid as one spiral,
     * [spacing] further out each turn: no ring is closed on its own start, and there is no step from ring to ring, which laid
     * at the line's full flow over ground the rings cover already, every one of them at the back, drew a line from the middle
     * to the edge.
     *
     * The run keeps the round edges its first and last circle have; where a wall runs round them nearer than a circle more,
     * the edge is as far as a line may lie there ([Circle.beyond]), and what lay between, a band left bare as too narrow for
     * half a line or a row of dabs where it is about that wide, is the spiral's. A spiral meets such an edge at a slant: over
     * its last turn the ground left goes from a line and more to nothing. A line goes no narrower than half a line ([MIN_SHARE],
     * as a circle beside a wall, [circles]), so the turn ends (its tip) at half a line, and that half is left to the turn that
     * begins beside it and the one before it: a quarter of a line each, so no line here is narrower than three quarters of a
     * line or wider than one and a quarter, but in the taper to the tip. The last three turns share the ground: the last, the
     * one before, whose outer side the taper moves, and the one before that, which the taper moves in turn; fewer cannot keep to
     * that range. Between the ends each takes a third of what the edge lies nearer or further than the full line there, moved
     * sideways no faster than the spiral goes out itself, a spacing a turn; where the edge has a pinch too deep for that, as
     * little faster as keeps the range, and never faster than in the taper. The taper, no longer than [taperUm], is where the count
     * of lines side by side falls by one, and that is spread over a line's width, as the walls' is: `plan.layer.walls.transition_length`,
     * worked out for the narrowest line, and no less than the width of the line here. No line moves sideways there by more than
     * a quarter of a line. Along a wall a narrower line
     * reaches its own width's share ([overlap]) over it, as in [circles], and a wider one as far as half a line does.
     *
     * The tip lies where the least sideways shift keeps the range; of places as good, the nearest to the back, where rings
     * start, of two as near the one counter-clockwise of it. The widest line is one and a quarter wherever the tip lies, the turn beside
     * it. Round a hole the spiral starts the same way, mirrored; the line between runs from the one to the other, so the tip
     * there lies where that line comes in at the hole as it goes out at the edge, or about there, and where no such place keeps the
     * range the next place at the edge is tried. From the middle it starts at the middle itself, at full width: its first turn,
     * from nothing to a spacing out, lies on as much ground as it has plastic for, and no point there is further than half a
     * spacing from the line.
     *
     * A run is laid as rings, a step from each to the next ([joined], [maxStepUm]), where the range cannot be kept: too few
     * circles for an ending's three turns (and a hole's), an edge with a pinch deeper than they can share, lines that may not
     * be laid a quarter wider ([maxWidthUm]), a circle between the first and the last narrowed, or a spiral that would leave
     * [region] between two circles. Where arcs lie beyond the run along its edge, the spiral takes their ground; if it cannot,
     * it ends at its own circle's bead, the arcs staying.
     *
     * A spiral is up to three pieces, each going on from the point the last ended at ([Piece.step]): the full line, and the
     * turns of other widths before and after it. All of them carry their widths, the full line too, so the writer lays them
     * point by point: fitted arcs of the first turns are a millimeter or so long, and a firmware that cuts arcs into pieces
     * about that long runs each as one chord, which makes the middle of the surface a square.
     */
    fun spirals(pieces: List<Piece>, region: List<Polygon>, spacing: Long, maxStepUm: Long, widthUm: Long, overlap: Double, tolUm: Long, maxWidthUm: Long, taperUm: Long): List<Piece> {
        val out = ArrayList<Piece>()
        val areas by lazy(LazyThreadSafetyMode.NONE) { Polygons.group(region) }
        var i = 0
        while (i < pieces.size) {
            val c = pieces[i].circle
            var j = i + 1
            if (c != null) while (j < pieces.size && pieces[j].circle.let { it != null && it.area == c.area && it.ring == c.ring + j - i }) j++
            val run = pieces.subList(i, j); val from = i
            i = j
            if (c == null || run.size < 2) { out += run; continue }
            val may = maxWidthUm >= (1 + MIN_SHARE / 2) * widthUm && (1 until run.size - 1).none { run[it].widths != null }
            val on = areas[c.area].let { (o, hs) -> listOf(o) + hs }
            fun laid(own: Boolean) = if (may) Spiral(run, spacing, widthUm, overlap, tolUm, taperUm, own).pieces(on) else null
            val whole = laid(own = false)
            if (whole != null) {
                // the arcs next to the run that are the spiral's: made just before it and just after
                if (c.within?.takes == true) for (q in from - 1 downTo 0) { val a = pieces[q].arc ?: break; if (a.area != c.area || a.ring != c.ring - 1) break; out.removeAt(out.size - 1) }
                if (run.last().circle!!.let { it.beyond?.takes == true }) while (i < pieces.size && pieces[i].arc.let { it != null && it.area == c.area && it.ring == c.ring + run.size }) i++
            }
            out += whole ?: laid(own = true) ?: joined(run, maxStepUm, widthUm)
        }
        return out
    }

    /** The spiral in place of the circles [rings] (one connected piece's, side by side, from the middle out; [spirals]). */
    private class Spiral(rings: List<Piece>, private val spacing: Long, widthUm: Long, private val overlap: Double, private val tolUm: Long, private val taperUm: Long,
                         /** The arcs beside the run stay: it ends at its own circles' beads there. */ own: Boolean) {
        private val first = rings.first().circle!!; private val last = rings.last().circle!!
        private val w = widthUm.toDouble(); private val half = MIN_SHARE * w
        /** What two lines side by side take of each other. */
        private val share = w - spacing
        /** How much narrower or wider than a line one is laid: half the half line a tip leaves to the turn after it and the one before. */
        private val quarter = half / 2
        private val rFirst = spacing * (first.ring + 0.5); private val rLast = spacing * (last.ring + 0.5)
        /**
         * The run's edges: where its plastic starts (null: at the middle) and ends. An edge round to the slicing tolerance is
         * taken as round, at its nearest to the run.
         */
        private val inner = if (first.ring == 0 && rings.first().widths == null) null else (first.within?.takeIf { !own || !it.takes } ?: Edge(rFirst - w / 2, -1)).evened(tolUm)
        private val outer = (last.beyond?.takeIf { !own || !it.takes } ?: Edge(rLast + w / 2, 1)).evened(tolUm)

        /** The first and the last circle that is not narrowed: how far out they lie, less what their chords stray (the first at the middle, where the spiral starts there). */
        private val near = if (inner == null) 0.0 else rFirst + CHORD_TOL_UM + (if (rings.first().widths == null) 0 else spacing)
        private val far = rLast - CHORD_TOL_UM - (if (rings.last().widths == null) 0 else spacing)

        /** The spiral's pieces, or null where no ending keeps its lines in range, the run is too short for one, or it would leave [region] between two circles. */
        fun pieces(region: List<Polygon>): List<Piece>? {
            if (outer.least <= 2 * spacing || inner != null && inner.most <= 0) return null
            val out = Side(outer, 1); val within = inner?.let { Side(it, -1) }
            for (o in out.endings()) {
                // (round a hole, one the same full line comes from)
                val i = if (within == null) null else within.endings(o::full).firstOrNull() ?: continue
                return laid(region, o, i)
            }
            return null
        }

        /** The spiral with the ending [o] and, round a hole, [i]. */
        private fun laid(region: List<Polygon>, o: Side.Ending, i: Side.Ending?): List<Piece>? {
            val a = if (i == null) 0.0 else -i.from; val b = o.from
            if (a > b) return null
            // (the circles not narrowed lie in the region: the spiral between them does too, but where it has a gap no circle meets)
            if (near >= far) return null
            val path = ArrayList<Double>()
            for (r in walk(if (i == null) 0.0 else -i.to, o.to)) { val q = o.angle(r); val on = r.coerceIn(near, far); path += first.cx + on * Math.cos(q); path += first.cy + on * Math.sin(q) }
            clip(path, region, 0).let { c -> if (c.size != 1 || c[0].size != path.size) return null }
            val out = ArrayList<Piece>(3)
            if (i != null) out += i.line(false).reversed()
            if (b - a > 1) walk(a, b).let { rs -> out += Piece(LongArray(2 * rs.size) { at(rs[it / 2], o.angle(rs[it / 2]), it % 2) }, false, LongArray(rs.size) { w.toLong() }, step = out.isNotEmpty()) }
            out += o.line(out.isNotEmpty())
            // (each from the very point the last ended at: worked out apart, a point may round to the micron beside it)
            for ((p, q) in out.zipWithNext()) { q.xy[0] = p.xy[p.xy.size - 2]; q.xy[1] = p.xy[p.xy.size - 1] }
            return out
        }

        /** The point [r] out at [angle]: its x (0) or y (1). */
        private fun at(r: Double, angle: Double, axis: Int) = if (axis == 0) Math.round(first.cx + r * Math.cos(angle)) else Math.round(first.cy + r * Math.sin(angle))

        /** The radii [from] to [to] of the full line's points, a chord of its tolerance from each to the next, both ends among them. */
        private fun walk(from: Double, to: Double): DoubleArray {
            val rs = ArrayList<Double>(); var r = from
            while (r < to) { rs += r; r += spacing * chordStep(r) / (2 * Math.PI) }
            rs += to
            return rs.toDoubleArray()
        }

        /**
         * One end of the spiral, along [edge]: the outer one ([side] 1), or a hole's (-1), which is an outer one seen from the
         * other side: radii and angles are both taken the other way there, so the line runs toward the edge, its angle growing.
         * Everything round the edge is read at [n] places, no more than a quarter of a line apart, from the back on.
         */
        private inner class Side(private val edge: Edge, private val side: Int) {
            /** The places from where the line starts to narrow to the tip: the taper's length, no longer. */
            private val taper = maxOf(1, Math.ceil(taperUm / (w / 4)).toInt())
            private val n = maxOf(4 * taper, Math.ceil(2 * Math.PI * Math.abs(if (side > 0) edge.most else edge.least) * taper / maxOf(1L, taperUm)).toInt())
            private fun bearing(at: Double) = side * Math.PI / 2 + 2 * Math.PI * at / n
            private fun edgeAt(angle: Double) = side * edge.at(side * angle)
            /** How far short of the edge a line [lay] wide ends at [angle]: a line keeps its own width's share of the end overlap past a wall. */
            private fun short(lay: Double, angle: Double) = maxOf(0.0, overlap * (w - lay) - edge.spare(side * angle))
            /** The line [room] (µm, from the turn before to the edge) holds at [angle]: a full one until there is ground for a wider one past where half a line, all a line has to reach, ends. */
            private fun line(room: Double, angle: Double): Double = short(half, angle).let { if (room - it >= w) room - it else if (room >= w) w else minOf(room, (room + edge.spare(side * angle) - overlap * w) / (1 - overlap)) }

            private val e = DoubleArray(n) { edgeAt(bearing(it.toDouble())) }
            private val shortHalf = DoubleArray(n) { short(half, bearing(it.toDouble())) }
            private val shortLeast = DoubleArray(n) { short(w - quarter, bearing(it.toDouble())) }
            /** How far out the narrowest line but in a taper ends at the most, and the widest at the least, from half way to the place before to half way to the next. */
            private val narrowTo = DoubleArray(n) { k -> (-2..2).minOf { d -> bearing(k + d / 4.0).let { edgeAt(it) - short(w - quarter, it) } } }
            private val wideTo = DoubleArray(n) { k -> (-2..2).maxOf { d -> bearing(k + d / 4.0).let { edgeAt(it) - short(half, it) } } }
            /** The most a line may move sideways over a turn: a quarter of a line over the taper's length, as it does along it. */
            private val steepest = maxOf(spacing.toDouble(), quarter * n / taper)

            /** How far the turn after the tip at the place [tip] starts out from the full line's: as far as it lies within it at the taper, so the ground is shared out evenly. */
            private fun even(tip: Int) = minOf(quarter, (spacing - half - (shortHalf[tip] - shortLeast[tip])) / 2)

            /**
             * The endings that keep their lines in range, the best first. [full]: how far out the full line's middle lies at an
             * angle, but for whole spacings, where the other end has settled that (a hole's end); null: anywhere.
             */
            fun endings(full: ((Double) -> Double)? = null): Sequence<Ending> {
                val places = (0 until n step 4).map { k ->
                    if (full == null) return@map k to even(k)
                    // the full line's middle there, whole spacings off: the one that starts the turn after the tip nearest to even
                    val f = full(side * bearing(k.toDouble()))
                    val p = e[k] - shortHalf[k] - w - quarter - (-f - w / 2); val q = even(k)
                    k to p - spacing * Math.rint((p - q) / spacing)
                }.sortedWith(compareBy<Pair<Int, Double>> { (k, p) -> Math.round(Math.abs(p - even(k))) }.thenBy { (k, _) -> minOf(k, n - k) }.thenBy { (k, _) -> k })
                fun best(shift: Double) = places.firstOrNull { (k, p) -> ending(k, p, shift) != null }
                var shift = spacing.toDouble()
                if (best(shift) == null) {
                    var low = shift; shift = steepest
                    if (best(shift) == null) return emptySequence()
                    while (shift - low > maxOf(1L, tolUm)) { val m = (low + shift) / 2; if (best(m) == null) low = m else shift = m }
                }
                return places.asSequence().mapNotNull { (k, p) -> ending(k, p, shift) }
            }

            /** [v] made nowhere steeper than [step] from place to place, no more of it lowered ([under]) or raised than that takes. */
            private fun eased(v: DoubleArray, step: Double, under: Boolean): DoubleArray {
                val o = v.copyOf(); val s = if (under) step else -step
                for (k in 1 until o.size) o[k] = if (under) minOf(o[k], o[k - 1] + s) else maxOf(o[k], o[k - 1] + s)
                for (k in o.size - 2 downTo 0) o[k] = if (under) minOf(o[k], o[k + 1] + s) else maxOf(o[k], o[k + 1] + s)
                return o
            }
            /** Between the two, [v] eased as much up as down. */
            private fun smooth(v: DoubleArray, step: Double) = eased(v, step, true).let { a -> eased(v, step, false).let { b -> DoubleArray(v.size) { (a[it] + b[it]) / 2 } } }

            /**
             * The ending with its tip at the place [tip], the turn after it starting [out] further out than the full line's, its lines
             * moved sideways by no more than [shift] over a turn but in the taper; null where that leaves one out of range.
             */
            private fun ending(tip: Int, out: Double, shift: Double): Ending? {
                val step = shift / n; val m = n - taper
                if (out > quarter + 1e-6 || out < -2 * quarter) return null
                // the inner side of the full line's turn after the tip, there
                val c = e[tip] - shortHalf[tip] - w - quarter - out
                val high = DoubleArray(m + 1); val low = DoubleArray(m + 1); val want = DoubleArray(m + 1)
                for (k in 0..m) {
                    val q = (tip + k) % n; val lo = c + spacing * k.toDouble() / n
                    high[k] = minOf(narrowTo[q] - (w - quarter) - lo, 2 * quarter)
                    low[k] = maxOf(wideTo[q] - (w + quarter) - lo, -2 * quarter)
                    // three lines share what the edge lies nearer or further than a full line there reaches: the last one's inner side moves by two thirds
                    want[k] = 0.0.coerceIn(minOf(e[q] - shortHalf[q] - w - lo, e[q] - w - lo), e[q] - w - lo) * 2 / 3
                }
                high[0] = out; low[0] = out
                // (where the last one's inner side ends, at the tip: no line moves by more than a quarter over the taper)
                val end = out - quarter + share
                low[m] = maxOf(low[m], end - quarter)
                val h = eased(high, step, true); val l = eased(low, step, false); val t = smooth(want, step)
                val one = DoubleArray(n + 1); val two = DoubleArray(n + 1)
                for (k in 0..m) { if (l[k] > h[k] + 1e-6) return null; one[k] = maxOf(minOf(t[k], h[k]), l[k]) }
                // and the one before's by half of that, no more than a quarter from it, nor from the full line's: it starts there
                val g = smooth(DoubleArray(m + 1) { one[it] / 2 }, step)
                val up = eased(DoubleArray(m + 1) { if (it == 0) 0.0 else minOf(one[it] + quarter, quarter) }, step, true)
                val down = eased(DoubleArray(m + 1) { if (it == 0) 0.0 else maxOf(one[it] - quarter, if (it == m) out - quarter else -quarter) }, step, false)
                for (k in 0..m) { if (down[k] > up[k] + 1e-6) return null; two[k] = maxOf(minOf(g[k], up[k]), down[k]) }
                // the taper: straight to half a line, and to where the turn after the tip starts
                for (k in m..n) { val f = (k - m).toDouble() / (n - m); one[k] = one[m] + (end - one[m]) * f; two[k] = two[m] + (out - two[m]) * f }
                for (k in 0..n) {
                    val q = (tip + k) % n; val lay = line(e[q] - (c + spacing * k.toDouble() / n + one[k]), bearing(q.toDouble()))
                    val least = if (k > m) half else w - quarter
                    if (lay < least - 0.5 || lay > w + quarter + 0.5) return null
                    if (Math.abs(one[k] - two[k]) > quarter + 0.5 || Math.abs(two[k]) > quarter + 0.5) return null
                }
                return Ending(tip, c, one, two)
            }

            /**
             * An ending: the last three turns, the tip at the place [tip]. [c]: where the inner side of the full line's turn after the tip
             * starts; [one] and [two], how much further out the last turn's inner side and the one before's lie, by the place on from there.
             */
            inner class Ending(private val tip: Int, private val c: Double, private val one: DoubleArray, private val two: DoubleArray) {
                /** The full line's middle where the ending starts, and where it would lie at the tip. */
                val from = c + w / 2 - 2 * spacing; val to = c + w / 2 + spacing
                /** The full line's middle at [angle], but for whole spacings. */
                fun full(angle: Double) = c + w / 2 + spacing * (angle - bearing(tip.toDouble())) / (2 * Math.PI)
                /** The angle at which the full line's middle lies at [r]. */
                fun angle(r: Double) = bearing(tip.toDouble()) + 2 * Math.PI * (r - c - w / 2) / spacing
                /** Half the length the line takes to its new width beside the tip, along its round end, in turns. */
                private val blend = half / 2 / (2 * Math.PI * Math.abs(e[tip]))
                private fun DoubleArray.on(u: Double): Double { val x = (u * n).coerceIn(0.0, n.toDouble()); val k = minOf(x.toInt(), n - 1); return this[k] + (this[k + 1] - this[k]) * (x - k) }
                /** Where the line's two sides lie [t] turns on from where the last one starts. */
                private inline fun <T> sides(t: Double, use: (Double, Double) -> T): T {
                    val lo: Double; var hi: Double
                    if (t < -1) { lo = c + spacing * t; hi = lo + w + two.on(t + 2) }
                    else if (t < 0) { lo = c + spacing * t + two.on(t + 1); hi = c + spacing * t + w + one.on(t + 1); if (t > -blend) hi += jump * (t / (2 * blend) + 0.5) }
                    else { val a = bearing(tip.toDouble()) + 2 * Math.PI * t; val i = c + spacing * t + one.on(t)
                        val lay = maxOf(half, line(edgeAt(a) - i, a)); lo = i
                        // (where the edge comes nearer right past the tip, no narrower for it than three quarters of a line)
                        hi = i + if (t < blend) maxOf(minOf(lay, w - quarter), lay - jump * (0.5 - t / (2 * blend))) else lay }
                    return use(lo, hi)
                }
                /** How much further out the line goes past the tip than before it: what the tip leaves. */
                private val jump = quarter + w + one[0] - (w + one[n])

                /** Its line, run toward the edge, [step]: on from the piece before. */
                fun line(step: Boolean): Piece {
                    val stops = java.util.TreeSet<Double>()
                    for (k in 0..3 * n) stops += k.toDouble() / n - 2
                    stops += -blend; stops += blend
                    fun width(t: Double) = sides(t) { lo, hi -> hi - lo }
                    val taperFrom = (n - taper).toDouble() / n; var bend = 0
                    val ts = ArrayList<Double>(); ts += -2.0
                    for ((p, q) in stops.toList().zipWithNext()) {
                        // the width changes by no more than twice the tolerance from point to point: a move is laid at its ends' mean
                        val parts = minOf(MAX_SPLIT, maxOf(1, Math.ceil(Math.abs(width(q) - width(p)) / (2.0 * maxOf(1L, tolUm))).toInt()))
                        for (k in 1..parts) ts += if (k == parts) q else p + (q - p) * k / parts
                        if (q <= taperFrom + 1e-9) bend = ts.size - 1
                    }
                    val xy = LongArray(2 * ts.size); val ws = LongArray(ts.size)
                    for ((k, t) in ts.withIndex()) sides(t) { lo, hi ->
                        val a = side * (bearing(tip.toDouble()) + 2 * Math.PI * t); val r = side * (lo + hi) / 2
                        xy[2 * k] = at(r, a, 0); xy[2 * k + 1] = at(r, a, 1); ws[k] = Math.round(hi - lo) }
                    // (no more points than the slicing tolerance needs, as the walls' center lines; its two ends stay, and where the taper starts)
                    val body = Walls.simplified(CenterLine(xy.copyOf(2 * bend + 2), ws.copyOf(bend + 1)), tolUm)
                    val tail = Walls.simplified(CenterLine(xy.copyOfRange(2 * bend, xy.size), ws.copyOfRange(bend, ws.size)), tolUm)
                    return Piece(body.xy + tail.xy.copyOfRange(2, tail.xy.size), false, body.widths + tail.widths.copyOfRange(1, tail.widths.size), step = step)
                }
            }
        }
    }

    /** The turn (radians) between two points of a spiral at radius [r] whose chord strays at most [CHORD_TOL_UM] from it (large near the center). */
    private fun chordStep(r: Double) = if (r < CHORD_TOL_UM) 0.5 else minOf(0.5, 2 * Math.sqrt(2 * CHORD_TOL_UM / r))

    /**
     * [pieces] (of [circles], in the order made: ring after ring from the middle out, a run of whole ones a spiral ([spirals])
     * or not) with their arcs laid back and forth, one group finished before the next; every piece laid once, as made or end to
     * start ([Piece.reversed]).
     *
     * A whole ring, or a spiral in place of a run of them, keeps its place and its direction: the arcs made before it are laid
     * before it, those after it after it. Between two of them (and within one connected piece of the region), two arcs on successive
     * circles are neighbors where a ray from the middle meets both ([Arc.beside]). An arc goes on its inner neighbor's
     * group where each is the other's only neighbor there and both its ends lie within [maxHopUm] of that one's (its start
     * of its start, its end of its end: cut by the same edges, a step along each). So a group ends where the stretch splits (a
     * hole, a notch) or merges past one, where an end jumps to another edge, and where an edge runs so nearly along the
     * circles that the next arc's end lies further along it than that; what lies beyond is another group.
     *
     * A group is laid from the middle out, each arc from the end beside where the last one stopped, so its direction
     * alternates. Then the nearest of the groups that may be laid, entered at the nearer end of its first arc (the one made
     * first and its start, of two as near): one whose first arc's inner neighbors are all laid, so no arc goes down before
     * one right inside it. The first of all, with nothing laid before it, is the arc made first, as made.
     */
    fun backAndForth(pieces: List<Piece>, maxHopUm: Long): List<Piece> {
        val out = ArrayList<Piece>(pieces.size)
        var i = 0
        while (i < pieces.size) {
            val area = pieces[i].arc?.area
            if (area == null) { out += pieces[i++]; continue }
            var j = i
            while (j < pieces.size && pieces[j].arc?.area == area) j++
            layInGroups(pieces.subList(i, j), maxHopUm, out)
            i = j
        }
        return out
    }

    /** [arcs] (one connected piece's, between two whole rings) added to [out] in groups, back and forth ([backAndForth]). */
    private fun layInGroups(arcs: List<Piece>, maxHopUm: Long, out: MutableList<Piece>) {
        val inner = Array(arcs.size) { ArrayList<Int>(1) }; val outer = Array(arcs.size) { ArrayList<Int>(1) }
        val onRing = arcs.indices.groupBy { arcs[it].arc!!.ring }
        for (b in arcs.indices) for (a in onRing[arcs[b].arc!!.ring - 1].orEmpty())
            if (arcs[a].arc!!.beside(arcs[b].arc!!)) { inner[b] += a; outer[a] += b }
        fun near(ax: Long, ay: Long, bx: Long, by: Long) = Math.hypot((bx - ax).toDouble(), (by - ay).toDouble())
        // the arc each group goes on with after this one, or -1
        val next = IntArray(arcs.size) { a ->
            val b = outer[a].singleOrNull()
            val p = arcs[a].xy; val q = if (b == null) p else arcs[b].xy
            if (b != null && inner[b].size == 1 && near(p[0], p[1], q[0], q[1]) <= maxHopUm &&
                near(p[p.size - 2], p[p.size - 1], q[q.size - 2], q[q.size - 1]) <= maxHopUm) b else -1
        }
        val goesOn = BooleanArray(arcs.size); for (b in next) if (b >= 0) goesOn[b] = true
        // the groups' first arcs that may be laid: their inner neighbors all laid
        val waits = IntArray(arcs.size) { inner[it].size }
        val ready = java.util.TreeSet(arcs.indices.filter { waits[it] == 0 && !goesOn[it] })
        while (ready.isNotEmpty()) {
            var first = ready.first(); var turned = false
            out.lastOrNull()?.let { l ->
                val x = if (l.closed) l.xy[0] else l.xy[l.xy.size - 2]; val y = if (l.closed) l.xy[1] else l.xy[l.xy.size - 1]
                var best = Double.POSITIVE_INFINITY
                for (k in ready) for (end in listOf(false, true)) {
                    val p = arcs[k].xy
                    val d = if (end) near(x, y, p[p.size - 2], p[p.size - 1]) else near(x, y, p[0], p[1])
                    if (d < best) { best = d; first = k; turned = end }
                }
            }
            ready.remove(first)
            var k = first
            while (k >= 0) {
                val p = if (turned) arcs[k].reversed() else arcs[k]
                out += if (k == first) p else Piece(p.xy, false, p.widths, p.arc, step = true)
                for (b in outer[k]) if (--waits[b] == 0 && !goesOn[b]) ready.add(b)
                turned = !turned
                k = next[k]
            }
        }
    }

    /**
     * Concentric rings centered on each connected piece (around its center, not the nearest hole): rings from the piece's OUTER edge only ([concentric]), cut
     * where they cross a hole grown by half a spacing, so a line's edge meets a hole's edge as it
     * meets the outer one. Rings that cross no hole stay closed; the rest are open pieces, each
     * longer than [minLenUm] (shorter ones are blobs, as for the spiral's chords).
     */
    fun concentricCut(region: List<Polygon>, spacing: Long, minLenUm: Long): List<Piece> {
        val out = ArrayList<Piece>()
        for ((outer, holes) in Polygons.group(region)) {
            val rings = concentric(listOf(outer), spacing)
            if (holes.isEmpty()) { rings.forEach { out += Piece(it.xy, true) }; continue }
            out += outOfHoles(rings, holes, spacing / 2, minLenUm)    // holes as areas, half a line wider
        }
        return out
    }

    /**
     * [rings] (each laid round from an outer edge) cut where they enter [holes] (a region's holes, clockwise), each hole
     * taken as an area grown by [growUm]: a ring crossing none stays closed, the rest are open pieces longer than [minLenUm].
     */
    fun outOfHoles(rings: List<Polygon>, holes: List<Polygon>, growUm: Long, minLenUm: Long): List<Piece> {
        val out = ArrayList<Piece>()
        val areas = holes.map { it.reversed() }
        val keepOut = if (growUm == 0L) areas else Offset.offset(areas, growUm)
        val boxes = keepOut.map { it.bounds() }
        fun inKeepOut(x: Double, y: Double): Boolean {
            var w = 0
            for ((j, k) in keepOut.withIndex()) {
                val b = boxes[j]
                if (x < b[0] || x > b[2] || y < b[1] || y > b[3]) continue
                if (Polygons.contains(k, Math.round(x), Math.round(y))) w += if (k.isCcw()) 1 else -1
            }
            return w > 0
        }
        for (r in rings) cut(r, keepOut, boxes, ::inKeepOut, minLenUm, out)
        return out
    }

    /** [ring] split where it crosses [keepOut]'s edges; the stretches outside go to [out] (see [concentricCut]). */
    private fun cut(ring: Polygon, keepOut: List<Polygon>, boxes: List<LongArray>, inside: (Double, Double) -> Boolean, minLenUm: Long, out: MutableList<Piece>) {
        val n = ring.size
        // the ring as points with, for each stretch to the next point, whether it lies outside
        val px = ArrayList<Double>(); val py = ArrayList<Double>(); val keep = ArrayList<Boolean>()
        for (i in 0 until n) {
            val ax = ring.x(i).toDouble(); val ay = ring.y(i).toDouble()
            val bx = ring.x((i + 1) % n).toDouble(); val by = ring.y((i + 1) % n).toDouble()
            val ts = ArrayList<Double>()
            val lox = minOf(ax, bx); val hix = maxOf(ax, bx); val loy = minOf(ay, by); val hiy = maxOf(ay, by)
            for ((j, k) in keepOut.withIndex()) {
                val b = boxes[j]
                if (hix < b[0] || lox > b[2] || hiy < b[1] || loy > b[3]) continue
                for (e in 0 until k.size) {
                    val cx = k.x(e).toDouble(); val cy = k.y(e).toDouble(); val dx = k.x((e + 1) % k.size).toDouble(); val dy = k.y((e + 1) % k.size).toDouble()
                    val den = (bx - ax) * (dy - cy) - (by - ay) * (dx - cx)
                    if (den == 0.0) continue
                    val t = ((cx - ax) * (dy - cy) - (cy - ay) * (dx - cx)) / den
                    val u = ((cx - ax) * (by - ay) - (cy - ay) * (bx - ax)) / den
                    if (t > 0 && t < 1 && u >= 0 && u <= 1) ts += t
                }
            }
            ts.sort()
            var t0 = 0.0
            for (t in ts + 1.0) {
                px += ax + (bx - ax) * t0; py += ay + (by - ay) * t0
                val tm = (t0 + t) / 2
                keep += !inside(ax + (bx - ax) * tm, ay + (by - ay) * tm)
                t0 = t
            }
        }
        val m = px.size
        // no stretch inside: whole and closed, crossings or not (a ring grazing the keep-out reads as crossing its edges
        // with every stretch outside, the dip between two crossings a fraction of a micron deep)
        if (keep.all { it }) { out += Piece(ring.xy, true); return }
        if (keep.none { it }) return
        // runs of kept stretches, starting just after a dropped one so no run wraps the start
        val start = (0 until m).first { !keep[it] }
        var cur: ArrayList<Long>? = null
        fun flush() {
            val c = cur ?: return
            var len = 0.0
            for (q in 2 until c.size step 2) len += Math.hypot((c[q] - c[q - 2]).toDouble(), (c[q + 1] - c[q - 1]).toDouble())
            if (c.size >= 4 && len > minLenUm) out += Piece(c.toLongArray(), false)
            cur = null
        }
        for (s in 1..m) {
            val i = (start + s) % m
            if (!keep[i]) { flush(); continue }
            val c = cur ?: ArrayList<Long>().also { it.add(Math.round(px[i])); it.add(Math.round(py[i])); cur = it }
            val nx = Math.round(px[(i + 1) % m]); val ny = Math.round(py[(i + 1) % m])
            c.add(nx); c.add(ny)
        }
        flush()
    }

    /**
     * Circles around one middle (where a full circle does not fit, as toward an oval's ends, arcs), [spacing] apart, the first [spacing] / 2
     * from the middle, clipped to [region] (where a line's center may lie: its bead then reaches to the walls by plan): a
     * full circle where it fits, arcs where it does not. The middle is that of each piece's outline's box (a top with parts
     * standing on it is centered on its outline, not on them). Each circle starts at its back (the seams in one line) and
     * runs counter-clockwise; pieces (a whole circle closed, without its first point repeated; an arc with its place on its
     * circle, [Piece.arc], by which [backAndForth] orders the arcs), each longer than [minLenUm], or shorter where the ground
     * it lies on past the circle inside it is somewhere wider than [keepWiderUm] (the narrowest place a line is laid in: a
     * corner's tip, which left empty is a hole; 0: none).
     * The surface pattern "concentric-inside-out"; unlike "concentric-outside-in" ([concentricCut]: each loop the one outside
     * it moved in, so an oval's rings sharpen at its ends) the rings stay round.
     *
     * Beside a wall the rings run along (an oval's sides, its ends, a cylinder's edge), the last arc that fits ends where
     * its center meets [region]'s edge, and between the arc inside it and the wall lay a wedge as wide as nearly a spacing
     * that no arc covered: a dashed slit along the top's edge. With [widthUm] and [reach] (where a line of that width may lay
     * plastic: [Planner.reachUm] past the walls, less the slicing tolerance), a circle runs on past where its arc ends, its
     * line narrowed to its bead's cross-section within [reach] and its center moved to that part's middle: the circle's own
     * bead with what lies past the walls' reach shaved off, so it lays nothing over the arc inside it beyond what two
     * neighboring lines share. A narrower line's end overlap is its own width's share ([overlap], the line-end overlap), so
     * it reaches that share of the width it lacks less far. It runs on while that is at least half a line ([MIN_SHARE] of
     * [widthUm]: the hatch's own bound, narrower slivers left), and where the ground left is narrower than half a line by
     * no more than half a line's end overlap, at half a line reaching over the ring inside it by the difference, as a line
     * end reaches into what it meets. Where it runs on round to its next arc, the two are one; where it runs round the
     * whole circle, the circle is whole; where its band reaches the ground with no arc of its circle beside it (past an
     * oval's tip), it is a piece of its own. A free end is narrowed until its round end reaches past [reach] by no more
     * than [tolUm] (the slicing tolerance), the points before it no wider than the next by more than twice that (the file
     * lays a move at its ends' mean width): where the circle crosses the wall steeply, the arc ends where it did, its round
     * end against the wall, as a hatch line's.
     */
    fun circles(region: List<Polygon>, spacing: Long, minLenUm: Long, widthUm: Long = 0L, reach: List<Polygon> = emptyList(), overlap: Double = 0.0,
                tolUm: Long = 0L, keepWiderUm: Long = 0L): List<Piece> {
        val out = ArrayList<Piece>()
        for ((area, group) in Polygons.group(region).withIndex()) {
            val (outer, holes) = group
            val piece = listOf(outer) + holes
            val b = outer.bounds()
            val cx = (b[0] + b[2]) / 2.0; val cy = (b[1] + b[3]) / 2.0
            val rMax = Math.hypot((b[2] - b[0]) / 2.0, (b[3] - b[1]) / 2.0)
            // this piece's reach: the plastic of its lines (another piece's lies elsewhere)
            val band = if (widthUm <= 0 || reach.isEmpty()) null else Booleans.intersection(reach, Offset.offset(piece, widthUm / 2 + 1)).takeIf { it.isNotEmpty() }?.let { Band(it, widthUm, overlap, tolUm) }
            var k = 0; val areaFrom = out.size; val laidOn = HashSet<Int>()
            while (true) {
                val r = spacing * (k + 0.5)
                if (r - (if (band == null) 0 else widthUm / 2) > rMax) break
                val ringFrom = out.size
                // vertices so a chord strays at most CHORD_TOL_UM from the circle
                val step = if (r <= CHORD_TOL_UM) Math.PI / 4 else minOf(Math.PI / 4, 2 * Math.sqrt(2 * CHORD_TOL_UM / r))
                val n = Math.ceil(2 * Math.PI / step).toInt()
                val pts = ArrayList<Double>(2 * n + 2)
                for (i in 0 until n) { val a = Math.PI / 2 + 2 * Math.PI * i / n; pts.add(cx + r * Math.cos(a)); pts.add(cy + r * Math.sin(a)) }
                // it ends at its first point itself: worked out again a whole turn on, the point may round to the micron beside it,
                // and the circle would read as an arc
                pts.add(pts[0]); pts.add(pts[1])
                // a circle cut by a hole starts inside at its first point and ends there: its last arc and its first are
                // one arc through the start (they were two paths, a stop and a start at the start point)
                val arcs = (if (r > rMax) mutableListOf() else clip(pts, piece, 0).toMutableList())
                if (arcs.size >= 2) {
                    val first = arcs.first(); val last = arcs.last()
                    if (first[0] == last[last.size - 2] && first[1] == last[last.size - 1]) {
                        arcs[arcs.size - 1] = last + first.copyOfRange(2, first.size)
                        arcs.removeAt(0)
                    }
                }
                val whole = arcs.size == 1 && arcs[0].let { a -> a.size >= 8 && a[0] == a[a.size - 2] && a[1] == a[a.size - 1] }
                val pieces = if (band == null || whole) null else band.runOn(cx, cy, r, arcs)
                for (pc in pieces ?: arcs.map { a ->
                    val m = a.size / 2
                    if (m > 3 && a[0] == a[2 * m - 2] && a[1] == a[2 * m - 1]) Piece(a.copyOf(2 * m - 2), true) else Piece(a, false) }) {
                    val a = pc.xy
                    var len = 0.0
                    for (q in 2 until a.size step 2) len += Math.hypot((a[q] - a[q - 2]).toDouble(), (a[q + 1] - a[q - 1]).toDouble())
                    if (pc.closed) len += Math.hypot((a[0] - a[a.size - 2]).toDouble(), (a[1] - a[a.size - 1]).toDouble())
                    if (len >= minLenUm || (band != null && keepWiderUm > 0 && !pc.closed && band.widerPast(cx, cy, r, spacing, a, keepWiderUm))) out += pc
                }
                // where on the circle each arc lies ([backAndForth]), and which circle a whole one is ([spirals])
                for (q in ringFrom until out.size) if (!out[q].closed) {
                    val a = out[q].xy
                    val from = Math.atan2(a[1] - cy, a[0] - cx)
                    out[q] = Piece(a, false, out[q].widths, Arc(area, k, from, swept(a, cx, cy)))
                } else out[q] = Piece(out[q].xy, true, out[q].widths, circle = Circle(area, k, cx, cy))
                if (out.size > ringFrom) laidOn += k
                k++
            }
            // the edges a spiral in place of a run of whole circles ends at ([spirals]): of the first and the last of each run
            if (band != null) {
                val at = (areaFrom until out.size).filter { out[it].circle != null }; val whole = at.map { out[it].circle!!.ring }.toSet()
                /** The edge on [side] (1: away from the middle, -1: toward it) of the whole circle [p]; null: the circle's own bead's. */
                fun edge(p: Piece, side: Int): Edge? {
                    val k = p.circle!!.ring; val next = k + side
                    if (next in whole || next < 0 && p.widths == null) return null
                    val on = if (p.widths != null) k else next
                    val r = spacing * (on + 0.5); val near = r - side * widthUm / 2.0
                    val room = band.room(cx, cy, r, side)
                    return Edge(near + side * widthUm, side, DoubleArray(room.size) { near + side * room[it] }, takes = on == next && next in laidOn)
                }
                for (q in at) { val c = out[q].circle!!; out[q] = Piece(out[q].xy, true, out[q].widths, circle = Circle(area, c.ring, cx, cy, edge(out[q], -1), edge(out[q], 1))) }
            }
        }
        return out
    }

    /**
     * How far round ([cx], [cy]) the arc [a] goes, counter-clockwise (radians, a whole turn at the most), walked along it: read
     * off its two ends, an arc whose ends all but meet is as well one of nearly no angle.
     */
    private fun swept(a: LongArray, cx: Double, cy: Double): Double {
        var by = 0.0
        for (q in 2 until a.size step 2) by += Math.IEEEremainder(Math.atan2(a[q + 1] - cy, a[q] - cx) - Math.atan2(a[q - 1] - cy, a[q - 2] - cx), 2 * Math.PI)
        return by.coerceIn(0.0, 2 * Math.PI)
    }

    /** The narrowest a ring's line is laid beside a wall, a share of its width: half a line, as the hatch's slivers (Planner). */
    private const val MIN_SHARE = 0.5

    /** The most points taken between two samples where a ring's line narrows fast: a work bound (plymeld's choice), not a print value. */
    private const val MAX_SPLIT = 16

    /**
     * Where a circle's line may run on past its arcs ([circles]): [reach] (one piece's, where its lines' plastic may go), the
     * line's [widthUm], the line-end [overlap] (a share of a line's own width), and the slicing tolerance [tolUm] a narrowed
     * end's round end may reach past it.
     */
    private class Band(reach: List<Polygon>, private val widthUm: Long, private val overlap: Double, private val tolUm: Long) {
        private val edges = EdgeGrid(reach)
        private val groups = Polygons.group(reach)
        private fun inside(x: Double, y: Double): Boolean {
            val xi = Math.round(x); val yi = Math.round(y)
            return groups.any { (o, hs) -> Polygons.contains(o, xi, yi) && hs.none { Polygons.contains(it, xi, yi) } }
        }

        /**
         * Whether the ground the arc [a] of the circle of radius [r] about ([cx], [cy]) lies on, past the bead of the circle
         * inside it ([spacing] nearer the middle), holds a disc [keepUm] across: left out, the arc would leave a hole that
         * wide. Read a quarter of the disc apart along the arc, the disc against that bead and at the arc's own outer edge.
         */
        fun widerPast(cx: Double, cy: Double, r: Double, spacing: Long, a: LongArray, keepUm: Long): Boolean {
            val half = keepUm / 2.0
            val near = Math.max(0.0, r - spacing + widthUm / 2.0) + half; val far = Math.max(near, r + widthUm / 2.0 - half)
            for (q in 2 until a.size step 2) {
                val dx = (a[q] - a[q - 2]).toDouble(); val dy = (a[q + 1] - a[q - 1]).toDouble()
                val n = Math.max(1, Math.ceil(Math.hypot(dx, dy) / (half / 2)).toInt())
                for (k in 0..n) {
                    val x = a[q - 2] + dx * k / n - cx; val y = a[q - 1] + dy * k / n - cy
                    val d = Math.hypot(x, y); if (d == 0.0) continue
                    for (rho in doubleArrayOf(near, far)) {
                        val px = cx + x / d * rho; val py = cy + y / d * rho
                        if (inside(px, py) && edges.distance(px, py, half) >= half) return true
                    }
                }
            }
            return false
        }

        /**
         * A point where the circle runs on: its cross-section's end away from the reach's edge ([ax], [ay], µm) and the
         * direction across the circle from it toward that edge ([ux], [uy]), its line's width [w] along it (the line's center
         * half of that across), and whether it may be laid there.
         */
        private class Sample(val ax: Double, val ay: Double, val ux: Double, val uy: Double, val w: Double, val ok: Boolean) {
            val x get() = ax + ux * w / 2
            val y get() = ay + uy * w / 2
            /** The same cross-section narrowed to [nw] from its end away from the edge. */
            fun narrowed(nw: Double) = Sample(ax, ay, ux, uy, nw, ok)
        }

        /**
         * The circle of radius [r] about ([cx], [cy]) with its [arcs] (clipped, each a polyline counter-clockwise, the one
         * through the circle's start last), as pieces with the stretches where it runs on past them; null when it runs on
         * nowhere (the arcs as they are).
         */
        fun runOn(cx: Double, cy: Double, r: Double, arcs: List<LongArray>): List<Piece>? {
            val a0 = Math.PI / 2
            fun angle(x: Long, y: Long): Double { var t = Math.atan2(y - cy, x - cx); while (t < a0) t += 2 * Math.PI; while (t >= a0 + 2 * Math.PI) t -= 2 * Math.PI; return t }
            // the arcs as stretches of angle, from their start counter-clockwise
            class Arc(val xy: LongArray, val from: Double, val to: Double)
            val stretches = arcs.map { a ->
                val from = angle(a[0], a[1])
                Arc(a, from, from + swept(a, cx, cy))
            }.sortedBy { it.from }
            // the samples, a quarter of a line apart along the circle (the width taken as straight between them), over each
            // stretch between one arc's end and the next one's start (round the whole circle when it has none)
            val step = maxOf(1.0, widthUm / 4.0) / r
            val gaps = ArrayList<List<Sample>>()
            var any = false
            if (stretches.isEmpty()) {
                val m = Math.ceil(2 * Math.PI / step).toInt()
                gaps += samples(cx, cy, r, a0, a0 + 2 * Math.PI, m, inside(cx + r * Math.cos(a0), cy + r * Math.sin(a0)))
            } else for ((i, s) in stretches.withIndex()) {
                val to = (if (i + 1 < stretches.size) stretches[i + 1].from else stretches[0].from + 2 * Math.PI).coerceAtLeast(s.to)
                // at least one sample between: two arcs a hair apart (a hole's corner grazed) are joined only where the line fits
                val m = maxOf(2, Math.ceil((to - s.to) / step).toInt())
                // an arc's end lies where its center meets the region's edge: inside the reach
                gaps += samples(cx, cy, r, s.to, to, m, true)
            }
            for (g in gaps) if (g.any { it.ok }) any = true
            if (!any) return null
            val full = widthUm.toDouble()
            /** A piece's points and widths as they are built. */
            class Run(val xy: ArrayList<Long> = ArrayList(), val w: ArrayList<Long> = ArrayList()) {
                fun add(x: Double, y: Double, wd: Double) { xy += Math.round(x); xy += Math.round(y); w += Math.round(wd) }
                fun addArc(a: LongArray) {
                    for (q in 0 until a.size / 2) {
                        if (q == 0 && xy.size >= 2 && xy[xy.size - 2] == a[0] && xy[xy.size - 1] == a[1]) continue
                        xy += a[2 * q]; xy += a[2 * q + 1]; w += Math.round(full)
                    }
                }
            }
            /**
             * How far a line's round end at [sm] reaches past where a line of its width may (µm): half its width less its
             * distance to the reach's edge, which a narrower line keeps the end overlap of the width it lacks short of.
             */
            fun over(sm: Sample) = sm.w / 2 + overlap * (widthUm - sm.w) - edges.distance(sm.x, sm.y, sm.w / 2 + overlap * widthUm)
            /**
             * [sm] as a line's end: narrowed (from its end away from the edge) until its round end reaches past the reach by
             * no more than the tolerance; null when that leaves it narrower than [MIN_SHARE] of the line.
             */
            fun asEnd(sm: Sample): Sample? {
                var e = sm
                // each narrowing pulls the round end in by about as much (half from its radius, half from its center), less
                // the end overlap it gives up
                repeat(4) {
                    val o = over(e)
                    if (o <= tolUm) return e
                    e = e.narrowed(e.w - (o - tolUm) / (1 - overlap) - 1)
                    if (e.w < MIN_SHARE * widthUm) return null
                }
                return if (over(e) <= tolUm) e else null
            }
            /** The [ok] samples of [run] (in order) kept from its free end back, its last narrowed to end there ([asEnd]). */
            fun trimmed(run: List<Sample>, freeAtEnd: Boolean): List<Sample> {
                val l = if (freeAtEnd) run else run.reversed()
                var e = l.size
                var end: Sample? = null
                while (e > 0) { end = asEnd(l[e - 1]); if (end != null) break; e-- }
                val kept = if (e == 0) ArrayList() else ArrayList(l.subList(0, e - 1) + end!!)
                // toward a narrowed end, no point wider than the next by more than twice the tolerance: a move is laid at its
                // ends' mean width, and its round end at the narrow end reaches no further than half the tolerance past it
                for (k in kept.size - 2 downTo 0) { val cap = kept[k + 1].w + 2.0 * tolUm; if (kept[k].w > cap) kept[k] = kept[k].narrowed(cap) }
                return if (freeAtEnd) kept else kept.reversed()
            }
            val out = ArrayList<Piece>()
            fun emit(run: Run, closed: Boolean) {
                if (run.xy.size < 4) return
                var xy = run.xy.toLongArray(); var w = run.w.toLongArray()
                if (closed && xy[0] == xy[xy.size - 2] && xy[1] == xy[xy.size - 1]) { xy = xy.copyOf(xy.size - 2); w = w.copyOf(w.size - 1) }
                if (closed) {
                    // a whole circle starts at its back, as every circle
                    val m = xy.size / 2
                    val s = (0 until m).minBy { angle(xy[2 * it], xy[2 * it + 1]) }
                    val x0 = xy; val w0 = w
                    xy = LongArray(2 * m) { x0[(2 * s + it) % (2 * m)] }; w = LongArray(m) { w0[(s + it) % m] }
                }
                out += Piece(xy, closed, if (w.all { it == widthUm }) null else w)
            }
            if (stretches.isEmpty()) {
                // no arc: the stretches where the band reaches in, each a piece of its own, both ends free
                val g = gaps[0]
                if (g.all { it.ok }) { val run = Run(); for (sm in g) run.add(sm.x, sm.y, sm.w); emit(run, true); return out }
                // round from a sample that may not be laid, so no stretch wraps the start
                val s0 = g.indexOfFirst { !it.ok }
                var cur = ArrayList<Sample>()
                fun flush() { val t = trimmed(trimmed(cur, true), false); if (t.isNotEmpty()) { val run = Run(); for (sm in t) run.add(sm.x, sm.y, sm.w); emit(run, false) }; cur = ArrayList() }
                for (j in 1..g.size) { val sm = g[(s0 + j) % g.size]; if (sm.ok) cur += sm else flush() }
                flush()
                return out
            }
            // each arc with what runs on before and after it; an arc whose stretch to the next runs on whole joins it
            val joinsNext = gaps.map { g -> g.all { it.ok } }
            val n = stretches.size
            if (joinsNext.all { it }) {
                // the whole circle: from the arc through its start (the last) round
                val run = Run()
                for (q in 0 until n) { val i = (n - 1 + q) % n; run.addArc(stretches[i].xy); for (sm in gaps[i]) run.add(sm.x, sm.y, sm.w) }
                emit(run, true)
                return out
            }
            // start from an arc whose stretch before it does not run on whole: pieces then never wrap
            val firstArc = (0 until n).first { !joinsNext[(it - 1 + n) % n] }
            val made = ArrayList<Pair<Int, Piece>>()      // (the arc it starts at, the piece)
            var q = 0
            while (q < n) {
                val i0 = (firstArc + q) % n
                val run = Run()
                // what runs on before the arc (the end of the stretch before it), its free end at its start
                val before = gaps[(i0 - 1 + n) % n]
                val head = trimmed(before.takeLastWhile { it.ok }, false)
                for (sm in head) run.add(sm.x, sm.y, sm.w)
                var i = i0
                while (true) {
                    run.addArc(stretches[i].xy)
                    q++
                    if (joinsNext[i] && q < n) { for (sm in gaps[i]) run.add(sm.x, sm.y, sm.w); i = (i + 1) % n; continue }
                    // what runs on after it, its free end at its end
                    for (sm in trimmed(gaps[i].takeWhile { it.ok }, true)) run.add(sm.x, sm.y, sm.w)
                    break
                }
                val before0 = out.size
                emit(run, false)
                if (out.size > before0) made += i0 to out.removeAt(out.size - 1)
                // stretches in the middle of a stretch between arcs: pieces of their own, both ends free
                val g = gaps[i]
                var cur = ArrayList<Sample>(); var started = false
                val lead = g.takeWhile { it.ok }.size; val tail = g.takeLastWhile { it.ok }.size
                for ((j, sm) in g.withIndex()) {
                    if (j < lead || j >= g.size - tail) continue
                    if (sm.ok) { cur += sm; started = true } else if (started) {
                        val t = trimmed(trimmed(cur, true), false)
                        // a stretch of one sample lays nothing (emit): a single point is no line
                        val mid0 = out.size
                        val rr = Run(); for (x in t) rr.add(x.x, x.y, x.w)
                        emit(rr, false)
                        if (out.size > mid0) made += i to out.removeAt(out.size - 1)
                        cur = ArrayList(); started = false
                    }
                }
            }
            // in the arcs' order round from the start, the piece through the start last
            val wrap = stretches.indexOfLast { it.to > a0 + 2 * Math.PI }
            return made.sortedWith(compareBy({ it.first == wrap }, { it.first })).map { it.second }
        }

        /**
         * [m] samples over the circle of radius [r] from angle [from] to [to] (neither end itself), [inAt] whether the
         * circle's point at [from] lies inside the reach: at each, the longest part of the line's cross-section (the circle's
         * radius from r - w / 2 to r + w / 2) inside the reach, its width and middle.
         */
        private fun samples(cx: Double, cy: Double, r: Double, from: Double, to: Double, m: Int, inAt: Boolean): List<Sample> {
            val out = ArrayList<Sample>(m)
            var px = cx + r * Math.cos(from); var py = cy + r * Math.sin(from)
            var inside = inAt
            var pa = from; var pw = if (inAt) widthUm.toDouble() else 0.0
            /** The sample at angle [a], the circle's point walked to from the last one. */
            fun walk(a: Double): Sample {
                val x = cx + r * Math.cos(a); val y = cy + r * Math.sin(a)
                // the circle's point crosses the reach's edge as often as the chord to it does
                if (edges.crossings(px, py, x, y).size % 2 == 1) inside = !inside
                px = x; py = y
                return at(cx, cy, r, a, inside)
            }
            for (j in 1 until m) {
                val a = from + (to - from) * j / m
                // the file lays a move at the mean of its ends' widths, so where the width changes by more than twice the
                // tolerance between two points (the line narrowing fast, where it crosses a wall steeply) points between
                // are taken, each move's round end then off where its width may reach by no more than half the tolerance
                val x0 = px; val y0 = py; val in0 = inside
                var sm = walk(a)
                val k = minOf(MAX_SPLIT, Math.ceil(Math.abs(sm.w - pw) / (2.0 * maxOf(1L, tolUm))).toInt())
                if (k > 1) {
                    px = x0; py = y0; inside = in0
                    for (q in 1 until k) out += walk(pa + (a - pa) * q / k)
                    sm = walk(a)
                }
                out += sm
                pa = a; pw = sm.w
            }
            return out
        }

        /**
         * How far the reach goes on (µm) from the side of the bead of the circle of radius [r] about ([cx], [cy]) beside the ring
         * next to it ([side] 1: that ring lies nearer the middle, -1: further out), across the bead and as much further as a
         * line's end overlap is, a quarter of a line apart round it from the angle 0.
         */
        fun room(cx: Double, cy: Double, r: Double, side: Int): DoubleArray {
            val most = (1 + overlap) * widthUm; val near = r - side * widthUm / 2.0; val far = near + side * most
            val m = maxOf(8, Math.ceil(2 * Math.PI * r / maxOf(1.0, widthUm / 4.0)).toInt())
            return DoubleArray(m) { j ->
                val c = Math.cos(2 * Math.PI * j / m); val s = Math.sin(2 * Math.PI * j / m)
                if (!inside(cx + near * c, cy + near * s)) 0.0 else most * (edges.crossings(cx + near * c, cy + near * s, cx + far * c, cy + far * s).firstOrNull() ?: 1.0)
            }
        }

        /** The sample at angle [a] of the circle of radius [r], [inside]: whether the circle's point there lies inside the reach. */
        private fun at(cx: Double, cy: Double, r: Double, a: Double, inside: Boolean): Sample {
            val h = widthUm / 2.0
            val c = Math.cos(a); val s = Math.sin(a)
            // the cross-section, inner end to outer end; its parts inside, from the point's side outward and inward
            val ts = edges.crossings(cx + (r - h) * c, cy + (r - h) * s, cx + (r + h) * c, cy + (r + h) * s)
            val below = ts.count { it < 0.5 }
            var inNow = if (below % 2 == 0) inside else !inside           // at the inner end
            var t0 = 0.0; var best = 0.0; var lo = 0.0; var hi = 0.0
            for (t in ts + 1.0) {
                if (inNow && t - t0 > best) { best = t - t0; lo = t0; hi = t }
                inNow = !inNow; t0 = t
            }
            val w = best * widthUm
            val rIn = r - h + lo * widthUm; val rOut = r - h + hi * widthUm
            // the end away from the reach's edge: the inner one where the part inside reaches the inner end and the edge
            // lies outward (beside a wall round the circles), the outer one where it is the other way round (beside a
            // hole); a whole cross-section, away from the nearer edge
            val fromInner = when {
                lo == 0.0 && hi < 1.0 -> true
                hi == 1.0 && lo > 0.0 -> false
                else -> edges.distance(cx + rIn * c, cy + rIn * s, w) >= edges.distance(cx + rOut * c, cy + rOut * s, w)
            }
            // the reach is the full line's: a narrower line's end overlap is its own width's share, so it reaches
            // overlap x (full - its width) less far (taken across the circle; where the circle runs along the edge, as
            // it does where it narrows over a length, that is across the edge)
            val own = if (best >= 1.0) w else maxOf(0.0, (w - overlap * widthUm) / (1 - overlap))
            // ground narrower than the narrowest line by no more than that line's end overlap: the narrowest line, reaching
            // over the ring beside it by the difference, as a line's end reaches into what it meets
            val narrowest = MIN_SHARE * widthUm
            val (lay, back) = if (own < narrowest && own >= (1 - overlap) * narrowest) narrowest to narrowest - own else own to 0.0
            return if (fromInner) Sample(cx + (rIn - back) * c, cy + (rIn - back) * s, c, s, lay, lay >= narrowest)
                else Sample(cx + (rOut + back) * c, cy + (rOut + back) * s, -c, -s, lay, lay >= narrowest)
        }
    }

    /** The spiral clipped to [region], as polylines (flat x y ... in µm), each longer than [minLenUm]. */
    fun archimedeanChords(region: List<Polygon>, spacing: Long, minLenUm: Long): List<LongArray> {
        val out = ArrayList<LongArray>()
        for ((outer, holes) in Polygons.group(region)) {
            val piece = listOf(outer) + holes
            val b = outer.bounds()
            val cx = (b[0] + b[2]) / 2.0; val cy = (b[1] + b[3]) / 2.0
            val rMax = Math.hypot((b[2] - b[0]) / 2.0, (b[3] - b[1]) / 2.0) + spacing
            val a = spacing / (2 * Math.PI)                     // r = a * theta
            val pts = ArrayList<Double>()
            var th = 0.0
            while (a * th <= rMax) {
                val r = a * th
                pts.add(cx + r * Math.cos(th)); pts.add(cy + r * Math.sin(th))
                // angle step so the chord's sagitta stays within the tolerance (large near the center)
                th += chordStep(r)
            }
            out += clip(pts, piece, minLenUm)
        }
        return out
    }

    /** Clips a polyline (flat x y ... doubles) to a polygon set: inside pieces, crossing parity along it (also Gyroid's). */
    internal fun clip(pts: List<Double>, piece: List<Polygon>, minLenUm: Long): List<LongArray> {
        val edges = EdgeGrid(piece)
        val result = ArrayList<LongArray>()
        var cur = ArrayList<Long>()
        fun flush() {
            if (cur.size >= 4) {
                var len = 0.0
                for (k in 2 until cur.size step 2) len += Math.hypot((cur[k] - cur[k - 2]).toDouble(), (cur[k + 1] - cur[k - 1]).toDouble())
                if (len >= minLenUm) result.add(cur.toLongArray())
            }
            cur = ArrayList()
        }
        fun add(x: Double, y: Double) { cur.add(Math.round(x)); cur.add(Math.round(y)) }
        val m = pts.size / 2
        if (m < 2) return result
        val groups = Polygons.group(piece)
        fun insideAt(x: Double, y: Double): Boolean {
            val xi = Math.round(x); val yi = Math.round(y)
            return groups.any { (o, hs) -> Polygons.contains(o, xi, yi) && hs.none { Polygons.contains(it, xi, yi) } }
        }
        var inside = insideAt(pts[0], pts[1])
        if (inside) add(pts[0], pts[1])
        for (k in 1 until m) {
            val x0 = pts[2 * k - 2]; val y0 = pts[2 * k - 1]; val x1 = pts[2 * k]; val y1 = pts[2 * k + 1]
            for (t in edges.crossings(x0, y0, x1, y1)) {
                val x = x0 + t * (x1 - x0); val y = y0 + t * (y1 - y0)
                if (inside) { add(x, y); flush() } else add(x, y)
                inside = !inside
            }
            if (inside) add(x1, y1)
        }
        flush()
        return result
    }

    /** Region edges binned on a grid, for segment crossings (parameters along the segment, sorted). */
    private class EdgeGrid(piece: List<Polygon>) {
        private val ex = ArrayList<DoubleArray>()           // x0 y0 x1 y1
        private val cell: Double
        private val x0: Double; private val y0: Double; private val nx: Int; private val ny: Int
        private val bins: Array<MutableList<Int>>
        init {
            var minX = Double.MAX_VALUE; var minY = Double.MAX_VALUE; var maxX = -Double.MAX_VALUE; var maxY = -Double.MAX_VALUE
            for (p in piece) for (i in 0 until p.size) {
                val j = (i + 1) % p.size
                val e = doubleArrayOf(p.x(i).toDouble(), p.y(i).toDouble(), p.x(j).toDouble(), p.y(j).toDouble())
                ex.add(e)
                minX = minOf(minX, e[0]); maxX = maxOf(maxX, e[0]); minY = minOf(minY, e[1]); maxY = maxOf(maxY, e[1])
            }
            // about 4 edges per cell on average: a search budget, not a print parameter
            cell = maxOf(100.0, Math.sqrt((maxX - minX + 1) * (maxY - minY + 1) * 4 / maxOf(1, ex.size)))
            x0 = minX; y0 = minY
            nx = ((maxX - minX) / cell).toInt() + 1; ny = ((maxY - minY) / cell).toInt() + 1
            bins = Array(nx * ny) { ArrayList() }
            for ((k, e) in ex.withIndex()) forCells(e[0], e[1], e[2], e[3]) { bins[it].add(k) }
        }
        private inline fun forCells(ax: Double, ay: Double, bx: Double, by: Double, f: (Int) -> Unit) {
            val i0 = ((minOf(ax, bx) - x0) / cell).toInt().coerceIn(0, nx - 1); val i1 = ((maxOf(ax, bx) - x0) / cell).toInt().coerceIn(0, nx - 1)
            val j0 = ((minOf(ay, by) - y0) / cell).toInt().coerceIn(0, ny - 1); val j1 = ((maxOf(ay, by) - y0) / cell).toInt().coerceIn(0, ny - 1)
            for (i in i0..i1) for (j in j0..j1) f(i * ny + j)
        }
        /**
         * Parameters t in [0, 1] where segment a->b crosses an edge: its ends on different sides of the edge's line, and the
         * edge's ends on different sides of its own, a point on a line counted to one side of it. So a vertex two edges share
         * counts once, and a polyline whose vertex touches an edge without crossing it (a circle against a flat side, at one of
         * its own points) crosses it not at all, or there and back: never once, which would take the ground past it for the
         * other side's.
         */
        fun crossings(ax: Double, ay: Double, bx: Double, by: Double): List<Double> {
            val seen = HashSet<Int>(); val ts = ArrayList<Double>()
            forCells(ax, ay, bx, by) { c ->
                for (k in bins[c]) if (seen.add(k)) {
                    val e = ex[k]
                    val dx = bx - ax; val dy = by - ay; val fx = e[2] - e[0]; val fy = e[3] - e[1]
                    // the side of the edge's line each end lies on (one formula for a point two segments share), then the
                    // side of the segment's line each of the edge's ends does
                    val sa = (ax - e[0]) * fy - (ay - e[1]) * fx; val sb = (bx - e[0]) * fy - (by - e[1]) * fx
                    if ((sa >= 0) == (sb >= 0)) continue
                    val s0 = (e[0] - ax) * dy - (e[1] - ay) * dx; val s1 = (e[2] - ax) * dy - (e[3] - ay) * dx
                    if ((s0 >= 0) != (s1 >= 0)) ts.add(sa / (sa - sb))
                }
            }
            ts.sort()
            return ts
        }
        /** The distance from (x, y) to the nearest edge, or [within] when none lies nearer than that. */
        fun distance(x: Double, y: Double, within: Double): Double {
            var best = within
            val seen = HashSet<Int>()
            forCells(x - within, y - within, x + within, y + within) { c ->
                for (k in bins[c]) if (seen.add(k)) {
                    val e = ex[k]
                    val dx = e[2] - e[0]; val dy = e[3] - e[1]; val l2 = dx * dx + dy * dy
                    val t = if (l2 == 0.0) 0.0 else (((x - e[0]) * dx + (y - e[1]) * dy) / l2).coerceIn(0.0, 1.0)
                    best = minOf(best, Math.hypot(e[0] + t * dx - x, e[1] + t * dy - y))
                }
            }
            return best
        }
    }
}
