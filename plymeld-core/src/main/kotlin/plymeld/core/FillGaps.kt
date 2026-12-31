package plymeld.core

import plymeld.geom.Booleans
import plymeld.geom.Offset
import plymeld.geom.Polygon
import plymeld.geom.Polygons
import plymeld.model.SliceSettings

/**
 * The ground a layer's walls and solid fills leave bare, each spot of it wide enough for a line filled.
 *
 * A fill's lines keep their own width and spacing, so they leave what does not come out even: a crescent where they run
 * nearly along a curved edge, the triangle in a corner they cross, the strip between two fills that lie at different angles,
 * the middle of a piece laid in loops, a piece left out as too narrow. A spot wider somewhere than the narrowest place a
 * line is laid in (plan.layer.walls.feature.min and the slicing tolerance a side: the rule a short line between walls is kept
 * by, and the pre-print check's floor) is a hole; it is filled by the first of these that can be laid:
 *  - a line down its middle as wide as it, by the walls' construction for a thin area ([Walls.centerLines]), where that is as
 *    long as the shortest piece laid with a start of its own ([Planner.shortestPieceUm]);
 *  - the same line run on from the end of its fill's path beside it ([runOn]); a compact spot's middle line is a point or
 *    hardly more, and lays a dab of the spot's own plastic ([down]);
 *  - the hidden line beside it swelling over it ([swell]): no start, no travel;
 *  - a line of its own all the same, shorter than that: on a top, whose lines are not swelled in sight, and where no line
 *    beside it can be laid wider (each is the widest line already, or a bridge's, whose lines keep their width over air).
 * A narrower spot stays bare, as between walls. A spot beside a sparse infill (its ground where that is two inner lines wide,
 * the walls' own bound for infill, or a line of it) is left, the infill's gaps being by design, but where no sparse line
 * bounds it: a corner of it the infill's lines do not reach is a hole ([pockets]). A narrower stretch of sparse
 * ground, a strip between a top's solid and the walls' own or a tail of a wide piece along a wall, is ground like the rest
 * where no sparse line lies.
 */
object FillGaps {
    /** One of the layer's solid fills: its ground, and the width of its lines. */
    class Fill(val feature: Feature, val region: List<Polygon>, val widthUm: Long)

    /**
     * Adds to [paths] (the layer's walls and fills, all that is laid on it so far) the lines for what they leave of the
     * ground inside [outline], less [sparse] where it is infill and [core], the sparse ground another layer lays for this one.
     * The ground is read whole, on the model's own cut [cut] as the pre-print check reads it (the first layer's [outline] is
     * drawn in for the squish): a spot closed in is filled whole; one open to the outside of the object ([whole], its other
     * parts too) is the outline's corner, filled only inside the outer wall. On an island with [waved] ground only a line's
     * width round [fills] is read: the rest is the waves'. A spot's line is of the first of [fills] it lies on or within a line's width of,
     * else an inner wall's.
     * A wave overhang's cover ([WaveCover]) has the spots beside it too, half a line out: its line there is laid after the
     * cover's own, held by them beside it as each of them by the one before, and runs the way the nearest one does, out from
     * what is supported.
     * Where a path of that fill ends beside the spot, the path runs on into it: no start of its own. A line as long as the
     * shortest piece laid ([Planner.shortestPieceUm]) is a line of its fill, laid in its place in the fill's sweep, but a
     * bridge's: a bridge is no sweep. Over air a bridge's gap line is held by the lines beside it alone, so it is laid after
     * them ([ToolPath.sequence]): a path it runs on from is laid toward it, 0, and one of its own after all of those, in the
     * order found. Nothing is laid in the areas [omitted], another plan's ground. [spotsWhole]: false in a test's control
     * ([Planner.gapSpotsWhole]); [circleStepUm]: [closedIn]'s, wider in another's.
     */
    fun lay(paths: MutableList<ToolPath>, fills: List<Fill>, sparse: List<Polygon>, core: List<Polygon>, outline: List<Polygon>, s: SliceSettings, heightUm: Long, first: Boolean,
            omitted: List<Polygon> = emptyList(), waved: List<Polygon> = emptyList(), cut: List<Polygon> = outline, whole: List<Polygon> = cut, spotsWhole: Boolean = true,
            circleStepUm: Long = CIRCLE_STEP_UM) {
        val used = fills.filter { it.region.isNotEmpty() }
        val keep = s.minFeatureUm + 2 * s.resolutionUm
        val outerW = if (first) s.firstLayerWidthUm else s.outerWallWidthUm
        val innerW = if (first) s.firstLayerWidthUm else s.innerWallWidthUm
        val tol = s.resolutionUm.coerceAtLeast(1L)
        val lines = paths.filter { it.feature == Feature.SPARSE }
        val wide = opened(sparse, innerW)
        val infill = (wide + core).let { if (it.isEmpty()) it else Booleans.unionPositive(it) }
        val narrow = if (sparse.isEmpty() || infill.isEmpty()) sparse else Booleans.difference(sparse, infill)
        val filled = Booleans.unionPositive(used.flatMap { it.region } + narrow)
        // all of the outline, however far from a fill or near the outline a spot of it lies: read to a line's width round the
        // fills or in from the outline, a spot that lies across that edge is a sliver no line fits in, and nothing is laid in
        // the hole it is (between a fill and the end of a wall's line; between two lobes' walls where they meet). On an island
        // laid with waves only that far: the rest of its ground is the waves'
        val within = Offset.offset(outline, -outerW, Offset.Join.MITER)
        val inside = if (spotsWhole && waved.isEmpty()) cut else Polygons.group(cut).flatMap { (o, hs) -> val island = listOf(o) + hs
            if (spotsWhole && Booleans.intersection(island, waved).isEmpty()) island else if (filled.isEmpty() || within.isEmpty()) emptyList()
            else Booleans.intersection(Booleans.intersection(Offset.offset(filled, innerW, Offset.Join.ROUND), within), island) }
        val ground = inside.let { g -> val out = infill + omitted; if (out.isEmpty() || g.isEmpty()) g else Booleans.difference(g, Booleans.unionPositive(out)) }
        if (ground.isEmpty()) return
        // (the ground's pieces no spot can lie in are not cut at all)
        val pieces = Polygons.group(ground).map { (o, hs) -> listOf(o) + hs }
        val maybe = BarePlaces.maybe(pieces, paths.filter { it.raiseUm == 0L && it.afterLayer == null }.flatMap(::beads), keep / 2, tol)
        val may = pieces.filterIndexed { k, _ -> maybe[k] }.flatten().let { ps -> ground.filter { g -> ps.any { it === g } } }
        val taken = Walls.BeadCut(may, tol, BATCH, all = ground)
        if (may.isNotEmpty()) for (p in paths) if (p.raiseUm == 0L && p.afterLayer == null) taken.path(p)
        // a path that starts in an omitted area is not laid (Planner's omit): nothing runs on from it, and it swells over nothing
        if (omitted.isNotEmpty()) Polygons.group(omitted).let { o -> paths.removeAll { p -> o.any { (q, hs) -> holds(q, hs, p.xy[0], p.xy[1]) } } }
        if (may.isEmpty()) return
        val groups = Polygons.group(filled)
        val sparseBeads = LineBeads(lines, tol)
        val regions = used.map { q -> q to Polygons.group(q.region) }
        // whether a spot reaches a sparse line or the core, asked again of the same spot round after round
        val known = HashMap<List<List<Long>>, Boolean>()
        fun touches(spot: List<Polygon>, region: List<Polygon>): Boolean {
            val near = Offset.offset(spot, tol, Offset.Join.ROUND)
            // (the region round the spot, not the whole layer's)
            val beside = if (near.isEmpty() || region.isEmpty()) emptyList() else Walls.clipToBox(region, near.map { it.bounds() }.reduce { a, q -> longArrayOf(minOf(a[0], q[0]), minOf(a[1], q[1]), maxOf(a[2], q[2]), maxOf(a[3], q[3])) })
            return (beside.isNotEmpty() && Booleans.intersection(near, beside).isNotEmpty()) || sparseBeads.over(near)
        }
        fun reaches(spot: List<Polygon>) = known.getOrPut(spot.map { it.xy.asList() }) { touches(spot, core) }
        // whether a spot lies open to the outside of the object ([whole]): the outline's corner there, no hole. The outside is where
        // a circle as wide as the narrowest place a line is laid in can go: a pocket behind a narrower notch is closed in, its
        // plastic inside the model and no face's corner. A spot at the outline lies on it but for what the offsets round
        val opens = HashMap<List<List<Long>>, Boolean>()
        fun outside(spot: List<Polygon>) = opens.getOrPut(spot.map { it.xy.asList() }) {
            val near = Offset.offset(spot, 2 * Offset.ARC_TOLERANCE_UM, Offset.Join.ROUND)
            if (near.isEmpty()) return@getOrPut false
            val box = near.map { it.bounds() }.reduce { a, q -> longArrayOf(minOf(a[0], q[0]), minOf(a[1], q[1]), maxOf(a[2], q[2]), maxOf(a[3], q[3])) }
            val part = Walls.clipToBox(whole, longArrayOf(box[0] - 2 * keep, box[1] - 2 * keep, box[2] + 2 * keep, box[3] + 2 * keep))
            if (part.isEmpty() || Booleans.difference(near, part).isEmpty()) return@getOrPut part.isEmpty()
            val closed = Offset.offset(Offset.offset(part, keep / 2, Offset.Join.ROUND), -keep / 2, Offset.Join.ROUND)
            Booleans.difference(near, closed).isNotEmpty() }
        // what of [ground] is filled: a spot closed in whole; of one open to the outside what lies inside the outer wall, and
        // what is closed in to a wider circle
        fun filledOf(ground: List<Polygon>): List<Polygon> {
            val spots = split(ground)
            return if (spots.none(::outside)) ground else Booleans.unionPositive(spots.flatMap { p -> if (!outside(p)) p else (if (within.isEmpty()) emptyList() else opened(Booleans.intersection(p, within), keep / 2)) + closedIn(p, keep, circleStepUm, ::outside).flatten() })
        }
        val spotsLeft = split(opened(taken.rest(), keep / 2))
        val (atInfill, own) = if (infill.isEmpty() && lines.isEmpty()) emptyList<List<Polygon>>() to spotsLeft else spotsLeft.partition { touches(it, infill) }
        // a spot that forks is wider than one line down it in places: what the first lines leave is read again, and so on
        // until no spot is left, or none smaller than before
        var rest = own.flatten(); var beside = atInfill.flatten()
        var before = Double.MAX_VALUE
        while (true) {
            // (which spots beside a sparse infill are holes: read again every round, for a line laid by one of them bounds what
            // it leaves of the ground beside it)
            val holes = if (beside.isEmpty()) emptyList() else pockets(paths, beside, ground, wide, core, omitted, innerW, keep, tol, circleStepUm) { reaches(it) || outside(it) }
            val mine = filledOf(rest)
            val spots = opened(mine + holes, keep / 2)
            val left = rest.sumOf { it.signedAreaMm2() } + beside.sumOf { it.signedAreaMm2() }
            if (spots.isEmpty() || left >= before) return
            before = left
            val more = Walls.BeadCut(rest, tol, Int.MAX_VALUE); val moreBeside = Walls.BeadCut(beside, tol, Int.MAX_VALUE)
            // the spots a line beside them swells over, and those lines, each taken off once below, as all its swells leave it
            val pieces = Polygons.group(spots); val circles = HashMap<Int, Pair<LongArray, Long>>(); val swelled = HashSet<Int>(); val swollen = LinkedHashSet<Int>()
            // each line and the spot it lies in; the spots with a line long enough for a start of its own
            val found = down(spots, mine + holes, cut, s.minBeadUm, s.minFeatureUm, s.maxBeadFor(innerW), s.minLengthFactor, s.transitionLengthUm, tol, s.infillWallOverlap).map { l0 ->
                val l = Walls.simplified(l0, s.resolutionUm); val m = l.xy.size / 4 * 2
                l to pieces.indices.minBy { q -> val (o, hs) = pieces[q]; if (holds(o, hs, l.xy[m], l.xy[m + 1])) 0.0 else away(listOf(o) + hs, l.xy[m], l.xy[m + 1]) } }
            // (no fill within a line's width: a line between the walls, as they lay theirs)
            val between = Fill(Feature.INNER_WALL, emptyList(), innerW)
            fun long(l: CenterLine) = Planner.polylineLength(l.xy) >= Planner.shortestPieceUm(l.maxWidthUm)
            val lined = found.filter { long(it.first) }.map { it.second }.toSet()
            for ((l, at) in found) {
                val m = l.xy.size / 4 * 2
                val f = regions.firstOrNull { (q, region) -> region.any { (o, hs) -> holds(o, hs, l.xy[m], l.xy[m + 1]) } ||
                        q.feature == Feature.COVER && away(q.region, l.xy[m], l.xy[m + 1]) <= q.widthUm / 2.0 }?.first
                    ?: used.minByOrNull { q -> away(q.region, l.xy[m], l.xy[m + 1]) }?.takeIf { away(it.region, l.xy[m], l.xy[m + 1]) <= innerW } ?: between
                val long = long(l)
                // too short for a start of its own: the line beside the spot swells over it, and what that leaves is read again
                // (beside a longer line of the same spot: what that one leaves of it)
                if (at in swelled || !long && f.feature != Feature.TOP && at in lined) continue
                fun swells() = !long && f.feature != Feature.TOP && swell(paths, pieces[at].first, pieces[at].second, heightUm, keep, tol, s.maxBeadFor(innerW), Walls.sampleUm(s.minFeatureUm),
                    circles.getOrPut(at) { widest(pieces[at].first, pieces[at].second, tol) }).let { if (it >= 0) swollen += it; it >= 0 }
                if (f.feature == Feature.COVER && swells()) { swelled += at; continue }
                if (f.feature == Feature.COVER) {
                    val cover = paths.filter { it.feature == Feature.COVER }
                    val p = ToolPath(f.feature, l.xy, false, laidWidth(l.widths, false), heightUm, widths = l.widths, sequence = 1 + (cover.maxOfOrNull { it.sequence } ?: -1))
                    val beside = cover.minByOrNull { away(listOf(Polygon(it.xy)), l.xy[m], l.xy[m + 1]) }
                    paths.add(if (beside != null && run(beside.xy, 0) * run(l.xy, 0) + run(beside.xy, 1) * run(l.xy, 1) < 0) p.reversed() else p)
                } else if ((f.feature !in BRIDGES && long) || !(f !== between && runOn(paths, f.feature, l, heightUm, keep, groups))) {
                    if (swells()) { swelled += at; continue }
                    val turn = if (f.feature != Feature.BRIDGE) -1 else 1 + (paths.maxOfOrNull { if (it.feature == Feature.BRIDGE) it.sequence.coerceAtLeast(0) else 0 } ?: 0)
                    paths.add(ToolPath(f.feature, l.xy, false, laidWidth(l.widths, false), heightUm, widths = l.widths, sequence = turn, wall = if (f === between) maxOf(1, paths.maxOfOrNull { it.wall } ?: 1) else -1))
                }
                for (c in listOf(more, moreBeside)) c.chain(l.xy.size / 2, false, { l.xy[2 * it] }, { l.xy[2 * it + 1] }) { k -> (l.widths[k] + l.widths[k + 1]) / 4 }
            }
            for (i in swollen) { more.path(paths[i]); moreBeside.path(paths[i]) }
            rest = opened(more.rest(), keep / 2); beside = opened(moreBeside.rest(), keep / 2)
        }
    }

    /**
     * The holes round [spots], ground bare beside a sparse infill, as the pre-print check reads them (HoleCheck): what every line
     * leaves of the ground there, the infill's own ([wide]) too, where a circle too wide to be left bare fits, touching no
     * sparse line wherever it can be moved to, nor [core], nor the outside ([reaches]), and narrower than two inner lines
     * ([closedIn]). The rest is the infill's gap, by design.
     */
    private fun pockets(paths: List<ToolPath>, spots: List<Polygon>, ground: List<Polygon>, wide: List<Polygon>, core: List<Polygon>, omitted: List<Polygon>, innerW: Long, keep: Long, tol: Long, circleStepUm: Long,
                        reaches: (List<Polygon>) -> Boolean): List<Polygon> {
        val near = Offset.offset(spots, 2 * innerW, Offset.Join.ROUND)
        val all = Booleans.unionPositive(ground + wide).let { val out = core + omitted; if (out.isEmpty()) it else Booleans.difference(it, Booleans.unionPositive(out)) }
        val part = Booleans.intersection(near, all)
        // (the lines' round ends as true as the circles are close: at the slicing tolerance they hide a spot little wider than its pinch)
        val sag = minOf(tol, circleStepUm / 2)
        fun left(quick: Boolean): List<Polygon> { val cut = Walls.BeadCut(part, sag, BATCH, quick = quick)
            for (p in paths) if (p.raiseUm == 0L && p.afterLayer == null) cut.path(p)
            return cut.rest() }
        // (what reaches the edge of the ground read here goes on past it: not judged)
        val within = Offset.offset(near, -2 * tol, Offset.Join.ROUND)
        fun open(p: List<Polygon>) = reaches(p) || Booleans.difference(p, within).isNotEmpty()
        fun holes(quick: Boolean) = closedIn(left(quick), keep, circleStepUm, ::open).filter { opened(it, innerW).isEmpty() }.flatten()
        // (most ground holds none, and that is all a quick cut is asked: what a line is laid in is read from the full one)
        return if (holes(quick = true).isEmpty()) emptyList() else holes(quick = false)
    }

    /**
     * The spots of [p] that are holes as the pre-print check reads them (HoleCheck): where a circle at least [w] wide fits and,
     * wherever it can be moved to, is not [open]. The check reads a width true to two of its cells, so its circle may be any from
     * the narrowest place a line is laid in ([w]) to two cells over the check's limit: a spot that is a hole to any of them is
     * one. A spot is one to the circles between the pinch that joins it to open ground and its own widest, however little
     * wider than the pinch that is: they are tried [step] apart, each shrinking what the one before it left.
     */
    internal fun closedIn(p: List<Polygon>, w: Long, step: Long, open: (List<Polygon>) -> Boolean): List<List<Polygon>> {
        val most = Math.round(plymeld.core.check.HoleCheck.limitMm(plymeld.core.check.HoleCheck.limitMm(w / 1000.0)) * 1000)
        val found = ArrayList<List<Polygon>>(); val cell = Math.round(plymeld.core.check.HoleCheck.CELL_MM * 1000); val by = step / 2
        var r = w / 2
        // where the circles' middles may lie, of each spot open so far, and whether it is to be asked again. It is where the
        // ground splits, a cell's width on from the last time, and before the spot is gone: asked at every step, a layer takes
        // most of its time on it
        var middles = (if (p.isEmpty()) p else Offset.offset(p, -r, Offset.Join.ROUND)).let(::split).map { it to true }
        var asked = r
        while (middles.isNotEmpty()) {
            val last = 2 * r >= most; val next = ArrayList<Pair<List<Polygon>, Boolean>>()
            val again = 2 * (r + 2 * by - asked) > cell; if (again) asked = r + by
            for ((m, ask) in middles) {
                val less = if (last) emptyList() else split(Offset.offset(m, -by, Offset.Join.ROUND))
                if (ask || less.isEmpty()) { val spot = Offset.offset(m, r, Offset.Join.ROUND); if (spot.isEmpty()) continue; if (!open(spot)) { found += spot; continue } }
                less.mapTo(next) { it to (again || less.size > 1) }
            }
            middles = next; r += by
        }
        return found
    }

    /** How much wider each circle [closedIn] tries is than the last (µm): about what the offsets round, a geometric tolerance. */
    internal const val CIRCLE_STEP_UM = 6L

    private fun split(p: List<Polygon>): List<List<Polygon>> = if (p.isEmpty()) emptyList() else Polygons.group(p).map { (o, hs) -> listOf(o) + hs }

    /**
     * The lines down [spots], each a place [bare] ground is wide enough for one: down its middle, as wide as it is there. A
     * line runs on from one spot into the next only through bare ground, never over what is laid between them. The middle
     * line of a compact spot is a point, or shorter than it is wide: laid as it is, it would lay a fraction of the plastic the
     * spot takes (a line's round ends are its own plastic, spread). It gets a dab along that line (a point: the spot's longest
     * chord through its widest place), as wide as the spot and as long as gives it the spot's own plastic, inside the spot.
     */
    internal fun down(spots: List<Polygon>, bare: List<Polygon>, outline: List<Polygon>, minBeadUm: Long, minFeatureUm: Long, most: Long, minLengthFactor: Double, transitionUm: Long,
             tol: Long, endOverlap: Double): List<CenterLine> {
        val keep = minFeatureUm + 2 * tol
        val lines = Walls.centerLines(spots, minBeadUm, minFeatureUm, most, minLengthFactor, transitionUm, outline,
            interiorMinUm = keep - 2, keepWiderUm = keep - 2, endOverlap = endOverlap, within = bare)
        val short = HashSet<CenterLine>()
        val dabs = Polygons.group(spots).mapNotNull { (o, hs) ->
            val own = lines.filter { l -> (0 until l.xy.size / 2).any { holds(o, hs, l.xy[2 * it], l.xy[2 * it + 1]) } }
            val l = own.singleOrNull(); val len = l?.let { Planner.polylineLength(it.xy) } ?: 0.0
            if (own.size > 1 || (l != null && len >= l.maxWidthUm)) return@mapNotNull null
            val n = l?.xy?.size ?: 0
            val mid = l?.let { longArrayOf((it.xy[0] + it.xy[n - 2]) / 2, (it.xy[1] + it.xy[n - 1]) / 2) }?.takeIf { holds(o, hs, it[0], it[1]) }
            val (at, r) = if (l != null && mid != null) mid to l.maxWidthUm / 2 else widest(o, hs, tol)
            val w = (2 * r).coerceIn(minBeadUm, most)
            val long = (o.signedAreaMm2() + hs.sumOf { it.signedAreaMm2() }) * 1e6 / w
            if (l != null && len >= long) return@mapNotNull null
            val ends = if (l != null && mid != null && len >= tol) chord(o, hs, at, (l.xy[n - 2] - l.xy[0]) / len, (l.xy[n - 1] - l.xy[1]) / len)
                else (0 until CHORDS).map { k -> chord(o, hs, at, Math.cos(Math.PI * k / CHORDS), Math.sin(Math.PI * k / CHORDS)) }.maxBy { it[1] - it[0] }
            if (l != null) short += l
            // the dab's length, about its middle where the chord lets it
            val a = maxOf(ends[0], minOf(-long / 2, ends[1] - long)); val b = minOf(ends[1], a + long)
            CenterLine(longArrayOf(Math.round(at[0] + a * ends[2]), Math.round(at[1] + a * ends[3]), Math.round(at[0] + b * ends[2]), Math.round(at[1] + b * ends[3])), longArrayOf(w, w))
        }
        return lines.filter { it !in short } + dabs
    }

    /** How many directions a point's chords are read in: a sampling, not a dimension of the print. */
    private const val CHORDS = 16

    /** The middle of the widest circle in a spot and its radius, to [tol]. */
    private fun widest(o: Polygon, hs: List<Polygon>, tol: Long): Pair<LongArray, Long> {
        val spot = listOf(o) + hs
        var lo = 0L; var hi = o.bounds().let { minOf(it[2] - it[0], it[3] - it[1]) } / 2 + 1; var left = spot
        while (hi - lo > tol) { val r = (lo + hi) / 2; val q = Offset.offset(spot, -r, Offset.Join.ROUND); if (q.isEmpty()) hi = r else { lo = r; left = q } }
        val (p, holes) = Polygons.group(left)[0]
        val m = longArrayOf((0 until p.size).sumOf { p.x(it) } / p.size, (0 until p.size).sumOf { p.y(it) } / p.size)
        return (if (holds(p, holes, m[0], m[1]) && holds(o, hs, m[0], m[1])) m else longArrayOf(p.x(0), p.y(0))) to lo
    }

    /** How far a line through [at] along the unit vector ([ux], [uy]) runs back (below 0) and forth inside a spot, and the vector. */
    private fun chord(o: Polygon, hs: List<Polygon>, at: LongArray, ux: Double, uy: Double): DoubleArray {
        var back = Double.NEGATIVE_INFINITY; var forth = Double.POSITIVE_INFINITY
        for (p in listOf(o) + hs) for (i in 0 until p.size) {
            val j = (i + 1) % p.size
            val ax = (p.x(i) - at[0]).toDouble(); val ay = (p.y(i) - at[1]).toDouble(); val bx = (p.x(j) - at[0]).toDouble(); val by = (p.y(j) - at[1]).toDouble()
            val da = ay * ux - ax * uy; val db = by * ux - bx * uy
            if (da > 0 == db > 0) continue
            val t = da / (da - db); val u = (ax + (bx - ax) * t) * ux + (ay + (by - ay) * t) * uy
            if (u >= 0) forth = minOf(forth, u) else back = maxOf(back, u)
        }
        return doubleArrayOf(if (back.isInfinite()) 0.0 else back, if (forth.isInfinite()) 0.0 else forth, ux, uy)
    }

    /** How many bead pieces are taken off a layer's ground at a time: a bound on the memory a large layer takes, not a dimension of the print. */
    private const val BATCH = 512

    /** How far (x, y) lies from the edge of [region]. */
    private fun away(region: List<Polygon>, x: Long, y: Long): Double = region.minOf { p -> (0 until p.size).minOf { k ->
        val j = (k + 1) % p.size; val dx = (p.x(j) - p.x(k)).toDouble(); val dy = (p.y(j) - p.y(k)).toDouble(); val d2 = dx * dx + dy * dy
        val t = if (d2 == 0.0) 0.0 else (((x - p.x(k)) * dx + (y - p.y(k)) * dy) / d2).coerceIn(0.0, 1.0)
        Math.hypot(p.x(k) + t * dx - x, p.y(k) + t * dy - y) } }

    /**
     * The width a path of [widths] at its points is laid and declared at: its widest move's, each the mean of its ends' (as it
     * is written). The widest point is wider than any move where the width peaks: declared at that, the check, which reads a
     * path's moves against its declared width, would read all of them wider than they are laid, and holes beside them filled.
     */
    private fun laidWidth(widths: LongArray, closed: Boolean): Long =
        (0 until if (closed) widths.size else widths.size - 1).maxOf { (widths[it] + widths[(it + 1) % widths.size]) / 2 }

    /** How far an open line runs from its start to its end, along x ([k] 0) or y (1). */
    private fun run(xy: LongArray, k: Int) = (xy[xy.size - 2 + k] - xy[k]).toDouble()

    private val BRIDGES = setOf(Feature.BRIDGE, Feature.INTERNAL_BRIDGE)

    /**
     * Half the width of the ground path [p]'s move [k] takes: half what it is laid at, the mean of its ends' (µm), and on a loop
     * with fuzzy skin as far as its points are moved, as the pre-print check reads it. What the texture leaves bare is the texture.
     */
    private fun half(p: ToolPath, k: Int): Long { val ws = p.widths; return (if (ws == null) p.widthUm else (ws[k] + ws[(k + 1) % ws.size]) / 2) / 2 + p.fuzzUm }

    private fun Walls.BeadCut.path(p: ToolPath) = chain(p.xy.size / 2, p.closed, { p.xy[2 * it] }, { p.xy[2 * it + 1] }) { half(p, it) }

    /** [p]'s beads, a move at a time, each as wide as [Walls.BeadCut] is given it. */
    private fun beads(p: ToolPath): List<BarePlaces.Bead> { val n = p.xy.size / 2
        return (0 until if (p.closed) n else n - 1).map { k -> val j = (k + 1) % n
            BarePlaces.Bead(p.xy[2 * k].toDouble(), p.xy[2 * k + 1].toDouble(), p.xy[2 * j].toDouble(), p.xy[2 * j + 1].toDouble(), half(p, k).toDouble()) } }

    /** [lines]' beads made once, to ask of one place after another whether any lies over it. */
    private class LineBeads(lines: List<ToolPath>, tol: Long) {
        private val polys = ArrayList<Polygon>(); private val at = ArrayList<LongArray>()
        init { for (p in lines) { var box = LongArray(0)
            Walls.eachBead(p.xy.size / 2, p.closed, tol, { p.xy[2 * it] }, { p.xy[2 * it + 1] }, { half(p, it) },
                { x0, y0, x1, y1, r -> box = longArrayOf(minOf(x0, x1) - r, minOf(y0, y1) - r, maxOf(x0, x1) + r, maxOf(y0, y1) + r); 2 }) { polys += it!!; at += box } } }
        fun over(place: List<Polygon>): Boolean {
            val boxes = place.filter { it.isCcw() }.map { it.bounds() }
            val near = polys.indices.filter { k -> val b = at[k]; boxes.any { q -> !(b[2] < q[0] || b[0] > q[2] || b[3] < q[1] || b[1] > q[3]) } }.map { polys[it] }
            return near.isNotEmpty() && Booleans.difference(place, near).sumOf { it.signedAreaMm2() } < place.sumOf { it.signedAreaMm2() }
        }
    }

    private fun holds(o: Polygon, hs: List<Polygon>, x: Long, y: Long) = Polygons.contains(o, x, y) && hs.none { Polygons.contains(it, x, y) }

    private fun opened(p: List<Polygon>, r: Long): List<Polygon> =
        if (p.isEmpty()) p else Offset.offset(p, -r, Offset.Join.ROUND).let { if (it.isEmpty()) it else Offset.offset(it, r, Offset.Join.ROUND) }

    /**
     * The hidden line beside a spot swells over it: its place in [paths], or -1 where none lies beside it, or none may be laid wider ([mostUm]: the
     * widest line). Beside it: what lies between the line's bead and the spot's widest circle is no wider than [keepUm] (no line
     * is laid there). It is laid wider out to the circle's far side and out by half of that, so its own far side lies where it
     * did and it takes the circle whole (as much of it as the widest line does), tapering back to its own width either way along
     * it over as much of it as gives the swell the spot's own plastic, no further than the spot lies beside it, in moves no
     * shorter than [stepUm]. Only a line that runs past the spot swells, not one that ends or turns there: wider at its turn it
     * would lie over itself. A fill's line before an inner wall.
     */
    internal fun swell(paths: MutableList<ToolPath>, o: Polygon, hs: List<Polygon>, heightUm: Long, keepUm: Long, tol: Long, mostUm: Long, stepUm: Long,
                       /** The spot's widest circle. */ circle: Pair<LongArray, Long> = widest(o, hs, tol)): Int {
        val (at, r) = circle
        /**
         * Whether path [p] runs past the spot at (x, y), [t] along its move [k], rather than ending or turning there: wider by [by] it
         * lies half of that over toward the spot, which clears its far side only as far as it runs across the way there; what is left
         * of it, laid over the path's own plastic at a turn, within the tolerance.
         */
        fun passes(p: ToolPath, k: Int, t: Double, x: Double, y: Double, by: Double): Boolean {
            val n = p.xy.size / 2; val far = Math.hypot(at[0] - x, at[1] - y); if (far < 1.0) return false
            fun across(a: Int, b: Int): Double { val dx = (p.xy[2 * b] - p.xy[2 * a]).toDouble(); val dy = (p.xy[2 * b + 1] - p.xy[2 * a + 1]).toDouble(); val len = Math.hypot(dx, dy)
                return if (len == 0.0) 1.0 else Math.abs((at[0] - x) * dy - (at[1] - y) * dx) / far / len }
            val j = (k + 1) % n; val legs = arrayListOf(across(k, j))
            if (t == 0.0) { if (k > 0 || p.closed) legs += across((k + n - 1) % n, k) else return false }
            if (t == 1.0) { if (j != 0 && j < n - 1 || p.closed) legs += across(j, (j + 1) % n) else return false }
            return legs.all { by / 2 * (1 - it) <= tol }
        }
        for (features in listOf(HIDDEN, setOf(Feature.INNER_WALL))) {
            var best = -1; var bestD = Double.MAX_VALUE; var bestS = 0.0; var qx = 0.0; var qy = 0.0; var qw = 0.0
            for ((i, p) in paths.withIndex()) {
                if (p.feature !in features || p.heightUm != heightUm || p.raiseUm != 0L || p.afterLayer != null || p.overhangShare != null || p.ePerMmOverride != null || p.flowShares != null || p.scarfUm != 0L || !p.climbFrom.isNaN()) continue
                val n = p.xy.size / 2; var along = 0.0
                for (k in 0 until (if (p.closed) n else n - 1)) {
                    val j = (k + 1) % n
                    val dx = (p.xy[2 * j] - p.xy[2 * k]).toDouble(); val dy = (p.xy[2 * j + 1] - p.xy[2 * k + 1]).toDouble(); val len = Math.hypot(dx, dy)
                    val t = if (len == 0.0) 0.0 else (((at[0] - p.xy[2 * k]) * dx + (at[1] - p.xy[2 * k + 1]) * dy) / (len * len)).coerceIn(0.0, 1.0)
                    val x = p.xy[2 * k] + t * dx; val y = p.xy[2 * k + 1] + t * dy
                    val w = p.widths.let { ws -> if (ws == null) p.widthUm.toDouble() else ws[k] + t * (ws[j] - ws[k]) }
                    val d = Math.hypot(x - at[0], y - at[1]) - w / 2
                    if (d < bestD && mostUm - w > tol && passes(p, k, t, x, y, minOf(maxOf(d, 0.0) + r, mostUm - w))) { best = i; bestD = d; bestS = along + t * len; qx = x; qy = y; qw = w }
                    along += len
                }
            }
            if (best < 0 || bestD > r + keepUm) continue
            val by = minOf(maxOf(bestD, 0.0) + r, mostUm - qw)
            val p = paths[best]; val n = p.xy.size / 2
            val far = Math.hypot(at[0] - qx, at[1] - qy); if (far < 1.0) continue
            val nx = (at[0] - qx) / far; val ny = (at[1] - qy) / far
            val taper = (o.signedAreaMm2() + hs.sumOf { it.signedAreaMm2() }) * 1e6 / by
            // the path's own points by how far along it they lie
            val pts = ArrayList<Pair<Double, LongArray>>(); var total = 0.0
            fun own(k: Int) = p.widths?.get(k) ?: p.widthUm
            for (k in 0 until n) {
                pts += total to longArrayOf(p.xy[2 * k], p.xy[2 * k + 1], own(k))
                val j = (k + 1) % n; if (j != 0 || p.closed) total += Math.hypot((p.xy[2 * j] - p.xy[2 * k]).toDouble(), (p.xy[2 * j + 1] - p.xy[2 * k + 1]).toDouble())
            }
            fun on(s: Double): LongArray { val k = pts.indexOfLast { it.first <= s }.coerceAtLeast(0); val j = (k + 1) % n; val a = pts[k].second; val b = pts[j].second
                val end = if (k + 1 < n) pts[k + 1].first else total; val t = if (end <= pts[k].first) 0.0 else (s - pts[k].first) / (end - pts[k].first)
                return LongArray(3) { Math.round(a[it] + t * (b[it] - a[it])) } }
            // each way no further than the spot reaches beside the path that way
            fun reach(way: Int): Double {
                val s = bestS + way * r; val b = if (p.closed) on((s + total) % total) else on(s.coerceIn(0.0, total))
                val ux = -(at[1] - qy) / far; val uy = (at[0] - qx) / far; val side = if ((b[0] - qx) * ux + (b[1] - qy) * uy < 0) -1 else 1
                val beside = (0 until o.size).maxOf { side * ((o.x(it) - qx) * ux + (o.y(it) - qy) * uy) }.coerceAtLeast(r.toDouble())
                return minOf(taper, beside).let { if (p.closed) minOf(it, total / 2 - tol) else it }
            }
            // (a point of the path nearer the swell's middle than the tolerance is that middle)
            fun near(s: Double) = Math.abs(s - bestS) <= tol || p.closed && total - Math.abs(s - bestS) <= tol
            val kept = pts.filter { !near(it.first) }
            /**
             * The swell to one side of its middle ([way]: along the path or back), out from the middle, to the path's next point at the
             * furthest: past it the path runs another way. The line lies as far over toward the spot as it is wider on that side, so its
             * far side stays where it was; laid at the mean of its ends' widths, a move's sides lie off that by up to a quarter of what
             * it narrows by: in as many moves as keep that within the tolerance, none shorter than the walls sample a line's width at.
             */
            fun side(way: Int): List<LongArray> {
                val next = kept.map { ((it.first - bestS) * way).let { d -> if (p.closed) (d + total) % total else d } }.filter { it > 0 }.minOrNull() ?: return emptyList()
                val long = minOf(reach(way), next)
                val steps = minOf(Math.ceil(by / (4 * tol)), Math.floor(long / stepUm)).toInt().coerceAtLeast(1)
                return (1..steps).map { k -> val u = 1.0 - k.toDouble() / steps; val c = (bestS + way * long * k / steps).let { v -> on(if (p.closed) (v + total) % total else v) }
                    longArrayOf(Math.round(c[0] + nx * by / 2 * u), Math.round(c[1] + ny * by / 2 * u), Math.round(c[2] + by * u)) }
            }
            val middle = longArrayOf(Math.round(qx + nx * by / 2), Math.round(qy + ny * by / 2), Math.round(qw + by))
            // (a loop that starts in the swell starts at its middle)
            val all = (if (p.closed && near(0.0)) listOf(middle) + side(1) + kept.map { it.second } + side(-1).reversed()
                else kept.filter { it.first < bestS }.map { it.second } + side(-1).reversed() + middle + side(1) + kept.filter { it.first > bestS }.map { it.second })
                .let { q -> q.filterIndexed { k, v -> k == 0 || v[0] != q[k - 1][0] || v[1] != q[k - 1][1] } }
            val ws = LongArray(all.size) { all[it][2] }
            paths[best] = ToolPath(p.feature, LongArray(2 * all.size) { all[it / 2][it % 2] }, p.closed, laidWidth(ws, p.closed), heightUm, retractBefore = p.retractBefore, widths = ws,
                waveFill = p.waveFill, sequence = p.sequence, speck = p.speck, hopOnly = p.hopOnly, wall = p.wall, fuzzUm = p.fuzzUm)
            return best
        }
        return -1
    }

    /** The fills whose lines nothing shows of from above. */
    private val HIDDEN = setOf(Feature.SOLID, Feature.INTERNAL_BRIDGE, Feature.BOTTOM)

    /**
     * The open path of [feature] whose end lies beside an end of [l], run on into it; false where none does. Beside it: what
     * their beads leave between them is narrower than [keepUm] (no line is laid there), the run between them over the
     * fills' ground ([ground]), not a wall. A fill laid as a sweep keeps to it: only where the spot lies no further into the
     * path's sweep than that end, or the spot would be laid before the path's own lines behind it. A bridge's path over air is
     * laid toward the line it runs on into, so once it has one it runs on from that end only.
     */
    private fun runOn(paths: MutableList<ToolPath>, feature: Feature, l: CenterLine, heightUm: Long, keepUm: Long, ground: List<Pair<Polygon, List<Polygon>>>): Boolean {
        val n = l.xy.size / 2
        var best = -1; var bestD = Double.MAX_VALUE; var fromEnd = true; var lineTurned = false
        for ((i, p) in paths.withIndex()) {
            if (p.feature != feature || p.closed || p.heightUm != heightUm || p.raiseUm != 0L || p.afterLayer != null || p.sequence > (if (feature == Feature.BRIDGE) 0 else -1) || !p.climbFrom.isNaN()) continue
            val m = p.xy.size / 2
            // the sweep runs across the path's longest line
            var ux = 0.0; var uy = 0.0; var longest = 0.0
            for (k in 1 until m) { val dx = (p.xy[2 * k] - p.xy[2 * k - 2]).toDouble(); val dy = (p.xy[2 * k + 1] - p.xy[2 * k - 1]).toDouble(); val d = Math.hypot(dx, dy); if (d > longest) { longest = d; ux = dx / d; uy = dy / d } }
            /** How far [l] reaches into the path's sweep from the path's point [a] (its end), toward its other end. */
            fun into(a: Int): Double {
                fun across(x: Long, y: Long) = (x - p.xy[2 * a]) * -uy + (y - p.xy[2 * a + 1]) * ux
                val far = across(p.xy[2 * (m - 1 - a)], p.xy[2 * (m - 1 - a) + 1]); if (far == 0.0) return 0.0
                return (0 until n).maxOf { across(l.xy[2 * it], l.xy[2 * it + 1]) * Math.signum(far) }
            }
            for (end in if (p.sequence < 0) listOf(true, false) else listOf(true)) for (turned in listOf(false, true)) {
                val a = if (end) m - 1 else 0; val b = if (turned) n - 1 else 0
                if (feature !in BRIDGES && into(a) > keepUm / 2.0) continue
                val d = Math.hypot((p.xy[2 * a] - l.xy[2 * b]).toDouble(), (p.xy[2 * a + 1] - l.xy[2 * b + 1]).toDouble())
                if (d < ((p.widths?.get(a) ?: p.widthUm) + l.widths[b]) / 2.0 + keepUm && d < bestD && (1..3).all { q ->
                        val x = p.xy[2 * a] + (l.xy[2 * b] - p.xy[2 * a]) * q / 4; val y = p.xy[2 * a + 1] + (l.xy[2 * b + 1] - p.xy[2 * a + 1]) * q / 4
                        ground.any { (o, hs) -> holds(o, hs, x, y) } }) { best = i; bestD = d; fromEnd = end; lineTurned = turned }
            }
        }
        if (best < 0) return false
        val p = paths[best]; val m = p.xy.size / 2
        val xy = LongArray(2 * (m + n)); val ws = LongArray(m + n)
        // the path as laid, turned where its start is the end beside the spot, then the spot's line from its nearer end
        for (k in 0 until m) { val j = if (fromEnd) k else m - 1 - k; xy[2 * k] = p.xy[2 * j]; xy[2 * k + 1] = p.xy[2 * j + 1]; ws[k] = p.widths?.get(j) ?: p.widthUm }
        for (k in 0 until n) { val j = if (lineTurned) n - 1 - k else k; xy[2 * (m + k)] = l.xy[2 * j]; xy[2 * (m + k) + 1] = l.xy[2 * j + 1]; ws[m + k] = l.widths[j] }
        paths[best] = ToolPath(feature, xy, false, laidWidth(ws, false), heightUm, widths = ws, sequence = if (feature == Feature.BRIDGE) 0 else -1)
        return true
    }
}
