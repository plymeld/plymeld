package plymeld.core

import plymeld.core.WaveFronts.Bead
import plymeld.core.WaveFronts.Front
import plymeld.core.WaveFronts.Params
import plymeld.core.WaveFronts.TOL_UM
import plymeld.geom.Booleans
import plymeld.geom.Offset
import plymeld.geom.Polygon
import plymeld.geom.Polygons

/**
 * A wave overhang's paths (one hanging off one side, not a waved bridge): the fronts of each piece of the overhang
 * ([WaveFronts.growFrom]) laid as beads, each bead with the plastic of the strip it adds, and the beads of consecutive
 * fronts joined into one path where their ends meet. The planner and the filament plate's waved shelves both lay these.
 *
 * **Plastic by the strip.** A bead's own section (plan.technique.wave_overhang.line.area) is the plastic of a strip one
 * spacing wide. A front the overhang's edge stops short of the spacing adds a narrower strip, and its bead carries that
 * strip's share of the section: the strip is measured along the bead, so a bead only part of which runs into the edge is
 * thinner there alone. The first front's strip is counted from where its bead reaches back over the anchor. Where a piece's
 * free edge lies equally far from the anchor all along ([evenStep]), its fronts are spaced evenly instead, as few as keep
 * the step within the spacing, so the last one lands on the edge and all of them carry the same.
 *
 * **Joined back and forth** ([Params.joined]). From a front's end the path goes on to the near end of the next front by a
 * straight link beside the overhang's edge, and lays that front the other way. The link starts on the bead just laid, so it
 * leans on it as a bead does, and carries the plastic of what the beads leave there: the half bead between their ends and
 * the edge. A bead's own run along the edge ([Line.head], [Line.tail]) is left out where a link lies in its place. A path
 * ends, and the next front starts a new one, where a front leans on more than one bead or more than one leans on it (a
 * front that splits round a hole or a slot, fronts that merge past it), where a front closes on itself (a ring has no
 * ends), where the ends lie further apart than [linkMaxUm], and where the link would leave the overhang. Every path is laid
 * after the paths its fronts lean on, the nearest such next.
 */
object WavePaths {
    /** What a wave overhang lays: its paths in the order to lay them, and the area they cover (what is not left to bridges). */
    class Laid(val beads: List<Bead>, val covered: List<Polygon>)

    /** How far short of its step the kernel's rounding (its grid, an arc's chords) may leave a front that reaches it (µm). */
    private const val ROUND_UM = 5.0

    /** The longest link between two fronts' ends (µm): the ends of fronts one spacing apart along an edge leaning 45 degrees to them. */
    fun linkMaxUm(p: Params): Double = Math.sqrt(2.0) * p.spacingUm + TOL_UM

    /** The share of a bead's section a link carries: of a strip one spacing wide, the half bead between the beads' ends and the edge. */
    fun linkShare(p: Params): Double = minOf(1.0, p.beadUm / 2.0 / p.spacingUm)

    /** The paths filling [overhang] (the area over air of one layer) from [anchor] (the supported material it touches). */
    fun lay(overhang: List<Polygon>, anchor: List<Polygon>, p: Params): Laid {
        if (overhang.isEmpty() || anchor.isEmpty()) return Laid(emptyList(), emptyList())
        require(p.beadUm > 0) { "a wave overhang's paths need the bead's width" }
        val first = Offset.offset(anchor, p.firstUm, Offset.Join.ROUND)
        val pieces = Polygons.group(WaveFronts.region(overhang, p)).map { (o, hs) -> Piece(listOf(o) + hs, first, anchor, p) }
        val beads = if (p.joined) inTurn(pieces.map { join(it, p) }) else
            // each front its own path: the pieces' first fronts, their second, ...
            (0 until (pieces.maxOfOrNull { it.lines.size } ?: 0)).flatMap { k -> pieces.flatMap { it.lines.getOrNull(k).orEmpty() } }.map { it.bead() }
        return Laid(beads, pieces.flatMap { it.fronts.lastOrNull()?.loops.orEmpty() })
    }

    /** A stretch of a front's new edge: from [t0] to [t1] along loop edge [edge], the strip it adds [dUm] wide; [side]: it runs along the overhang's edge, out from the front before. */
    private class Part(val edge: Int, val t0: Double, val t1: Double, val dUm: Double, val side: Boolean)

    /** A run of a front's new edge on [loop], [count] edges from [from] ([closed]: all the way round), in its [parts]. */
    private class Run(val loop: Polygon, val from: Int, val count: Int, val closed: Boolean, val parts: List<Part>)

    /**
     * One front's bead: its points, each segment's share of the bead's section, and how many of its first and last segments
     * ([head], [tail]) run along the overhang's edge rather than along the front.
     */
    private class Line(val xy: LongArray, val closed: Boolean, val shares: DoubleArray, val head: Int = 0, val tail: Int = 0) {
        fun bead() = Bead(xy, closed, shares.takeIf { a -> a.any { it < 1.0 } })
        val points: Int get() = xy.size / 2
        /** The point it is entered or left at by a link ([atEnd]: at its last end), its run along the edge left out. */
        fun joint(atEnd: Boolean): Int = if (atEnd) points - 1 - tail else head
    }

    /** One piece of the overhang: its fronts, spaced evenly where that lands the last one on its edge, and their beads. */
    private class Piece(val region: List<Polygon>, first: List<Polygon>, anchor: List<Polygon>, p: Params) {
        val fronts: List<Front>
        /** Each front's beads. */
        val lines: List<List<Line>>
        init {
            var fs = WaveFronts.growFrom(region, first, p.spacingUm, p)
            var runs = read(fs, anchor, p)
            var step = p.spacingUm
            evenStep(runs, p)?.let { even ->
                // a hair more where the kernel's rounding leaves the last front short of the edge
                for (s in even..minOf(even + 1, p.spacingUm)) {
                    val again = WaveFronts.growFrom(region, first, s, p)
                    if (again.size > fs.size || again.last().areaMm2() < fs.last().areaMm2() - p.minAreaMm2) continue
                    fs = again; step = s; runs = read(fs, anchor, p); break
                }
            }
            fronts = fs
            val out = ArrayList<List<Line>>()
            var prev = anchor
            var before: List<Bead> = emptyList()
            for ((k, f) in fs.withIndex()) {
                val own = runs[k].mapNotNull { line(it, k, step, p) }
                val beads = own.map { it.bead() }
                // where fronts close in on themselves the last has no new edge: a bead along the middle of what is left
                val meet = WaveFronts.meeting(Booleans.difference(f.loops, prev), beads + before, p.beadUm, p.minAreaMm2)
                out += own + meet.map { Line(it.xy, it.closed, DoubleArray(it.xy.size / 2 - 1) { 1.0 }) }
                before = beads + meet
                prev = f.loops
            }
            lines = out
        }

        private fun Front.areaMm2() = loops.sumOf { it.signedAreaMm2() }

        /** Each front's new edges as runs of [Part]s, measured against the front before (the anchor for the first). */
        private fun read(fs: List<Front>, anchor: List<Polygon>, p: Params): List<List<Run>> {
            var prev = anchor
            return fs.map { f ->
                val runs = ArrayList<Run>()
                val near = Near(prev, maxOf(p.spacingUm, p.firstUm) + 2 * TOL_UM)
                for (whole in f.loops) {
                    if (whole.signedAreaMm2() <= 0) continue       // a hole in the covered area: the overhang's own edge, not a front
                    val loop = clean(whole)
                    for ((from, count, closed) in WaveFronts.newEdges(loop, prev, null))
                        runs += Run(loop, from, count, closed, (0 until count).flatMap { e -> parts(loop, e, (from + e) % loop.size, near, p) })
                }
                prev = f.loops
                runs
            }
        }

        /**
         * [loop] without its edges shorter than [TOL_UM]: at a front's end such an edge (the outline's own detail, the kernel's
         * rounding) has a direction that is neither the front's nor the outline's, and the bead's end would be moved in from it.
         */
        private fun clean(loop: Polygon): Polygon {
            val keep = ArrayList<Int>(loop.size)
            fun far(a: Int, b: Int) = Math.hypot((loop.x(a) - loop.x(b)).toDouble(), (loop.y(a) - loop.y(b)).toDouble()) >= TOL_UM
            for (i in 0 until loop.size) if (keep.isEmpty() || far(keep.last(), i)) keep += i
            while (keep.size > 3 && !far(keep.last(), keep[0])) keep.removeLast()
            if (keep.size == loop.size || keep.size < 3) return loop
            return Polygon(LongArray(2 * keep.size) { k -> if (k % 2 == 0) loop.x(keep[k / 2]) else loop.y(keep[k / 2]) })
        }

        /** Edge [i] of [loop] (its run's edge [edge]) in stretches of about one strip width: measured a bead apart, a new stretch where the strip changes by a tenth of the spacing. */
        private fun parts(loop: Polygon, edge: Int, i: Int, near: Near, p: Params): List<Part> {
            val j = (i + 1) % loop.size
            val ax = loop.x(i).toDouble(); val ay = loop.y(i).toDouble(); val bx = loop.x(j).toDouble(); val by = loop.y(j).toDouble()
            val len = Math.hypot(bx - ax, by - ay)
            val segs = near.of(ax, ay, bx, by)
            fun at(t: Double) = near.dist(ax + t * (bx - ax), ay + t * (by - ay), segs)
            // along the overhang's edge the kernel makes one edge of what this front and those before it reach: only its new end counts
            val on0 = at(0.0) <= 1.0; val on1 = at(1.0) <= 1.0
            fun leaves(on: Double, off: Double): Double { var a = on; var b = off; repeat(24) { val m = (a + b) / 2; if (at(m) <= 1.0) a = m else b = m }; return b }
            val t0 = if (on0 && !on1) leaves(0.0, 1.0) else 0.0
            val t1 = if (on1 && !on0) leaves(1.0, 0.0) else 1.0
            val n = maxOf(1, Math.ceil(len * (t1 - t0) / p.beadUm).toInt())
            fun t(q: Double) = t0 + q / n * (t1 - t0)
            val d = DoubleArray(n) { at(t(it + 0.5)) }
            // more along the way the front advances than across it: the strip's width changes along it by more than half its slope
            val side = Math.abs(at(t1) - at(t0)) > len * (t1 - t0) * Math.sqrt(0.5)
            if (side) return listOf(Part(edge, t0, t1, d.average(), true))
            val out = ArrayList<Part>()
            var a = 0
            for (q in 1..n) if (q == n || Math.abs(d[q] - d[a]) > 0.1 * p.spacingUm) {
                out += Part(edge, t(a.toDouble()), t(q.toDouble()), (a until q).sumOf { d[it] } / (q - a), false)
                a = q
            }
            return out
        }

        /**
         * The even step (µm) of a piece whose free edge lies equally far from the anchor all along: every front but the last
         * a whole spacing from the one before all along it, the last the same short strip all along (each within
         * [TOL_UM]; its runs along the overhang's edge aside). The distance from the first front to the edge over as few
         * steps as keep each within the spacing: the fronts the fixed spacing takes. Null: not such a piece, or its last
         * front already lands on the edge.
         */
        private fun evenStep(runs: List<List<Run>>, p: Params): Long? {
            fun strips(k: Int) = runs[k].flatMap { it.parts }.filter { !it.side }
            val last = runs.indices.lastOrNull { strips(it).isNotEmpty() } ?: return null
            if (last == 0) return null
            for (k in 0 until last) {
                val full = if (k == 0) p.firstUm else p.spacingUm
                if (strips(k).isEmpty() || strips(k).any { Math.abs(it.dUm - full) > TOL_UM }) return null
            }
            val end = strips(last)
            val most = end.maxOf { it.dUm }
            if (most - end.minOf { it.dUm } > TOL_UM || most >= p.spacingUm - 1) return null
            return Math.ceil(((last - 1) * p.spacingUm + most) / last).toLong()
        }

        /**
         * Each edge of [run] moved [byUm] in (x0 y0 x1 y1), its corners as [WaveFronts.inward] moves them; null: an edge the
         * move leaves nothing of (a short one in a corner tighter than [byUm], whose ends pass each other: laid, the bead would
         * turn back on itself and lay that stretch twice). The edges beside it then meet where their moved lines do; at an open
         * run's end, the edge left there ends where it is [byUm] from every edge taken out past it.
         */
        private fun inset(run: Run, byUm: Long): Array<DoubleArray?> {
            val loop = run.loop; val n = loop.size
            val moved = WaveFronts.inward(loop, 0, n, true, byUm)
            // edge e of the loop: its start, its direction
            fun line(e: Int): DoubleArray {
                val a = Math.floorMod(e, n); val b = (a + 1) % n
                val dx = (loop.x(b) - loop.x(a)).toDouble(); val dy = (loop.y(b) - loop.y(a)).toDouble(); val l = maxOf(Math.hypot(dx, dy), 1e-9)
                return doubleArrayOf(loop.x(a) - dy / l * byUm, loop.y(a) + dx / l * byUm, dx / l, dy / l)
            }
            fun corner(a: Int, b: Int): DoubleArray {
                val i = Math.floorMod(b, n); val j = Math.floorMod(a + 1, n)
                if (i == j) return doubleArrayOf(moved[2 * i].toDouble(), moved[2 * i + 1].toDouble())
                val u = line(a); val v = line(b)
                val mx = (moved[2 * i] + moved[2 * j]) / 2.0; val my = (moved[2 * i + 1] + moved[2 * j + 1]) / 2.0
                val cross = u[2] * v[3] - u[3] * v[2]
                if (Math.abs(cross) < 1e-3) return doubleArrayOf(mx, my)
                val s = ((v[0] - u[0]) * v[3] - (v[1] - u[1]) * v[2]) / cross
                val x = u[0] + s * u[2]; val y = u[1] + s * u[3]
                return if (Math.hypot(x - mx, y - my) <= 2.0 * byUm) doubleArrayOf(x, y) else doubleArrayOf(mx, my)
            }
            // an open run's end at kept edge e with the edges in [gone] taken out past it: as far along e as each of them lets it reach
            fun end(e: Int, atStart: Boolean, gone: IntRange): DoubleArray {
                val i = Math.floorMod(if (atStart) e else e + 1, n); val u = line(e)
                val from = (moved[2 * i] - u[0]) * u[2] + (moved[2 * i + 1] - u[1]) * u[3]
                var s = from
                for (g in gone) {
                    val v = line(g); val cross = u[2] * v[3] - u[3] * v[2]
                    if (Math.abs(cross) < 1e-3) continue
                    val at = ((v[0] - u[0]) * v[3] - (v[1] - u[1]) * v[2]) / cross
                    if (Math.abs(at - from) <= 2.0 * byUm) s = if (atStart) maxOf(s, at) else minOf(s, at)
                }
                return doubleArrayOf(u[0] + s * u[2], u[1] + s * u[3])
            }
            val keep = (0 until run.count).toMutableList()
            while (true) {
                val ends = keep.indices.map { q ->
                    val e = run.from + keep[q]
                    val last = run.from + run.count - 1
                    (if (q > 0) corner(run.from + keep[q - 1], e) else if (run.closed) corner(run.from + keep.last() - n, e)
                        else if (e == run.from) corner(e - 1, e) else end(e, true, run.from until e)) +
                        (if (q < keep.size - 1) corner(e, run.from + keep[q + 1]) else if (run.closed) corner(e, run.from + keep[0] + n)
                            else if (e == last) corner(e, e + 1) else end(e, false, e + 1..last))
                }
                // how far each edge still runs its own way
                fun runs(q: Int): Double { val l = line(run.from + keep[q]); val c = ends[q]; return (c[2] - c[0]) * l[2] + (c[3] - c[1]) * l[3] }
                val worst = keep.indices.minByOrNull(::runs)
                if (worst == null || runs(worst) > -1.0 || keep.size <= (if (run.closed) 3 else 1)) {
                    val out = arrayOfNulls<DoubleArray>(run.count)
                    for (q in keep.indices) out[keep[q]] = ends[q]
                    return out
                }
                keep.removeAt(worst)
            }
        }

        /** [run] as front [k]'s bead, half a bead inside the front's new edge; null where it adds nothing. */
        private fun line(run: Run, k: Int, step: Long, p: Params): Line? {
            // a front's stretch at the step (within the rounding) carries the step's plastic exactly
            val base = if (k == 0) p.overlapUm else 0L
            val whole = if (k == 0) p.firstUm else step
            fun share(d: Double) = (((if (d >= whole - ROUND_UM) whole.toDouble() else d) + base) / p.spacingUm).coerceIn(TOL_UM / p.spacingUm, 1.0)
            // an open bead's ends that run along what is already laid add nothing and are not laid
            fun bare(q: Part) = !run.closed && !q.side && q.dUm <= TOL_UM
            val at = inset(run, p.beadUm / 2)
            val parts = run.parts.filter { at[it.edge] != null }.dropWhile(::bare).dropLastWhile(::bare)
            if (parts.isEmpty()) return null
            fun x(e: Int, t: Double) = at[e]!!.let { Math.round(it[0] + t * (it[2] - it[0])) }
            fun y(e: Int, t: Double) = at[e]!!.let { Math.round(it[1] + t * (it[3] - it[1])) }
            // stretches short of the step one after another, their strips within a tenth of the spacing: one share, their mean
            // (a front on a round edge's facets then stays an arc)
            val dUm = DoubleArray(parts.size) { parts[it].dUm }
            fun length(q: Int) = at[parts[q].edge]!!.let { Math.hypot(it[2] - it[0], it[3] - it[1]) } * (parts[q].t1 - parts[q].t0)
            fun short(q: Int) = !parts[q].side && parts[q].dUm < whole - ROUND_UM
            var g = 0
            while (g < parts.size) {
                var e = g + 1
                if (short(g)) while (e < parts.size && short(e) && Math.abs(parts[e].dUm - parts[g].dUm) <= 0.1 * p.spacingUm) e++
                val long = (g until e).sumOf(::length)
                if (e > g + 1 && long > 0) { val mean = (g until e).sumOf { length(it) * parts[it].dUm } / long; for (q in g until e) dUm[q] = mean }
                g = e
            }
            val xy = ArrayList<Long>(2 * parts.size + 2); val shares = ArrayList<Double>(parts.size)
            xy += x(parts[0].edge, parts[0].t0); xy += y(parts[0].edge, parts[0].t0)
            for ((q, part) in parts.withIndex()) {
                shares += share(dUm[q])
                if (run.closed && q == parts.size - 1) break       // back to the start
                xy += x(part.edge, part.t1); xy += y(part.edge, part.t1)
            }
            val sides = if (run.closed || parts.all { it.side }) 0 to 0 else parts.indexOfFirst { !it.side } to parts.size - 1 - parts.indexOfLast { !it.side }
            return Line(xy.toLongArray(), run.closed, shares.toDoubleArray(), sides.first, sides.second)
        }
    }

    /** The edges of [polys] as they lie near a point, for the distance to them; further than [reachUm] reads as that. */
    private class Near(polys: List<Polygon>, val reachUm: Double) {
        private val e = polys.flatMap { q -> (0 until q.size).map { i -> val j = (i + 1) % q.size
            doubleArrayOf(q.x(i).toDouble(), q.y(i).toDouble(), q.x(j).toDouble(), q.y(j).toDouble()) } }
        /** The edges within reach of the box round (ax, ay) and (bx, by). */
        fun of(ax: Double, ay: Double, bx: Double, by: Double): List<DoubleArray> {
            val x0 = minOf(ax, bx) - reachUm; val x1 = maxOf(ax, bx) + reachUm; val y0 = minOf(ay, by) - reachUm; val y1 = maxOf(ay, by) + reachUm
            return e.filter { maxOf(it[0], it[2]) >= x0 && minOf(it[0], it[2]) <= x1 && maxOf(it[1], it[3]) >= y0 && minOf(it[1], it[3]) <= y1 }
        }
        fun dist(x: Double, y: Double, segs: List<DoubleArray>): Double = segs.fold(reachUm) { best, s -> minOf(best, segDist(x, y, s[0], s[1], s[2], s[3])) }
    }

    private fun segDist(x: Double, y: Double, ax: Double, ay: Double, bx: Double, by: Double): Double {
        val vx = bx - ax; val vy = by - ay; val l2 = vx * vx + vy * vy
        val t = if (l2 == 0.0) 0.0 else (((x - ax) * vx + (y - ay) * vy) / l2).coerceIn(0.0, 1.0)
        return Math.hypot(x - ax - t * vx, y - ay - t * vy)
    }

    /** Whether [a] and [b] come within [maxUm] of each other: a vertex of one to a segment of the other (they do not cross). */
    private fun near(a: Line, b: Line, maxUm: Double): Boolean {
        fun reaches(u: Line, v: Line): Boolean {
            val n = v.points
            return (0 until u.points).any { i -> val x = u.xy[2 * i].toDouble(); val y = u.xy[2 * i + 1].toDouble()
                (0 until (if (v.closed) n else n - 1)).any { k -> val j = (k + 1) % n
                    val ax = v.xy[2 * k].toDouble(); val ay = v.xy[2 * k + 1].toDouble(); val bx = v.xy[2 * j].toDouble(); val by = v.xy[2 * j + 1].toDouble()
                    x >= minOf(ax, bx) - maxUm && x <= maxOf(ax, bx) + maxUm && y >= minOf(ay, by) - maxUm && y <= maxOf(ay, by) + maxUm && segDist(x, y, ax, ay, bx, by) <= maxUm } }
        }
        return reaches(a, b) || reaches(b, a)
    }

    /** The pieces' paths, a piece whole before the next: the first piece, then always the one that starts nearest where the last ended. */
    private fun inTurn(pieces: List<List<Bead>>): List<Bead> {
        val left = pieces.filterTo(ArrayList()) { it.isNotEmpty() }
        val out = ArrayList<Bead>()
        while (left.isNotEmpty()) {
            val end = out.lastOrNull()?.let { b -> if (b.closed) b.xy[0] to b.xy[1] else b.xy[b.xy.size - 2] to b.xy[b.xy.size - 1] }
            val k = if (end == null) 0 else left.indices.minBy { Math.hypot((left[it][0].xy[0] - end.first).toDouble(), (left[it][0].xy[1] - end.second).toDouble()) }
            out += left.removeAt(k)
        }
        return out
    }

    /**
     * A piece's beads as paths back and forth (the class's rule): from its first front, laid as its loop runs; then, of the
     * fronts whose own fronts below are all laid, always the one with an end nearest the head, from that end, and on through
     * every front it can be joined to. The same whatever other pieces the overhang has.
     */
    private fun join(piece: Piece, p: Params): List<Bead> {
        // every bead, and what it leans on: the beads of the last front before it that has any, near it (all of them where none is)
        val lines = ArrayList<Line>(); val on = ArrayList<List<Int>>()
        val max = linkMaxUm(p)
        var before: List<Int> = emptyList()
        for (front in piece.lines) {
            if (front.isEmpty()) continue
            val here = front.map { lines += it; lines.size - 1 }
            for (i in here) on += before.filter { near(lines[it], lines[i], max) }.ifEmpty { before }
            before = here
        }
        val over = Array(lines.size) { ArrayList<Int>(1) }
        for (i in lines.indices) for (b in on[i]) over[b] += i
        val waits = IntArray(lines.size) { on[it].size }
        val ready = java.util.TreeSet<Int>().apply { for (i in lines.indices) if (waits[i] == 0) add(i) }
        val out = ArrayList<Bead>()
        var hx = 0L; var hy = 0L
        fun d(l: Line, k: Int) = Math.hypot((l.xy[2 * k] - hx).toDouble(), (l.xy[2 * k + 1] - hy).toDouble())
        fun entry(l: Line) = if (l.closed) d(l, 0) else minOf(d(l, 0), d(l, l.points - 1))
        fun laid(i: Int) { ready.remove(i); for (b in over[i]) if (--waits[b] == 0) ready += b }
        while (ready.isNotEmpty()) {
            var i = if (out.isEmpty()) ready.first() else ready.minWith(compareBy({ entry(lines[it]) }, { it }))
            val start = lines[i]
            laid(i)
            if (start.closed) { out += start.bead(); hx = start.xy[0]; hy = start.xy[1]; continue }
            val path = Path()
            var backward = out.isNotEmpty() && d(start, start.points - 1) < d(start, 0)
            // the bead's part still to lay, its far end's run along the edge held back until it is known whether a link takes its place
            path.lay(start, if (backward) start.points - 1 else 0, start.joint(!backward))
            while (true) {
                val a = lines[i]
                val next = over[i].singleOrNull()?.takeIf { on[it].size == 1 && !lines[it].closed }
                val b = next?.let { lines[it] }
                val ex = a.xy[2 * a.joint(!backward)]; val ey = a.xy[2 * a.joint(!backward) + 1]
                fun gap(atEnd: Boolean) = b!!.joint(atEnd).let { Math.hypot((b.xy[2 * it] - ex).toDouble(), (b.xy[2 * it + 1] - ey).toDouble()) }
                val fromEnd = b != null && gap(true) < gap(false)
                if (b == null || gap(fromEnd) > max || !inside(piece.region, ex, ey, b.xy[2 * b.joint(fromEnd)], b.xy[2 * b.joint(fromEnd) + 1])) {
                    path.lay(a, a.joint(!backward), if (backward) 0 else a.points - 1)
                    break
                }
                path.link(b.xy[2 * b.joint(fromEnd)], b.xy[2 * b.joint(fromEnd) + 1], linkShare(p))
                i = next; backward = fromEnd
                laid(i)
                path.lay(b, b.joint(fromEnd), b.joint(!fromEnd))
            }
            out += path.bead().also { hx = it.xy[it.xy.size - 2]; hy = it.xy[it.xy.size - 1] }
        }
        return out
    }

    /** A path being joined: its points and each segment's share. */
    private class Path {
        private val xy = ArrayList<Long>(); private val shares = ArrayList<Double>()
        private fun to(x: Long, y: Long, share: Double) {
            val n = xy.size
            if (n > 0 && xy[n - 2] == x && xy[n - 1] == y) return
            xy += x; xy += y
            if (n > 0) shares += share
        }
        /** [l] from its point [a] to its point [b], either way along it (from where the path is, or the path's start). */
        fun lay(l: Line, a: Int, b: Int) {
            to(l.xy[2 * a], l.xy[2 * a + 1], 1.0)
            var k = a
            while (k != b) { val j = if (b > a) k + 1 else k - 1; to(l.xy[2 * j], l.xy[2 * j + 1], l.shares[minOf(j, k)]); k = j }
        }
        fun link(x: Long, y: Long, share: Double) = to(x, y, share)
        fun bead() = Bead(xy.toLongArray(), false, shares.toDoubleArray().takeIf { a -> a.any { it < 1.0 } })
    }

    /** Whether the straight move between two points lies inside [region] (its outline, then its holes): read at its quarters. */
    private fun inside(region: List<Polygon>, ax: Long, ay: Long, bx: Long, by: Long): Boolean = (0..4).all { q ->
        val x = ax + (bx - ax) * q / 4; val y = ay + (by - ay) * q / 4
        Polygons.contains(region[0], x, y) && (1 until region.size).none { Polygons.contains(region[it], x, y) }
    }
}
