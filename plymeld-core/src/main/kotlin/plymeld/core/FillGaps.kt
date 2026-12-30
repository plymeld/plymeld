package plymeld.core

import plymeld.geom.Booleans
import plymeld.geom.Offset
import plymeld.geom.Polygon
import plymeld.geom.Polygons
import plymeld.model.SliceSettings

/**
 * The ground a layer's solid fills leave bare, each spot of it wide enough for a line laid with one down its middle.
 *
 * A fill's lines keep their own width and spacing, so they leave what does not come out even: a crescent where they run
 * nearly along a curved edge, the triangle in a corner they cross, the strip between two fills that lie at different angles,
 * the middle of a piece laid in loops, a piece left out as too narrow. A spot wider somewhere than the narrowest place a
 * line is laid in (plan.layer.walls.feature.min and the slicing tolerance a side: the rule a short line between walls is kept
 * by, and the pre-print check's floor) is a hole; it gets a line as wide as the spot, by the walls' construction for a thin
 * area ([Walls.centerLines]); a compact one, whose middle line is a point or hardly more, a dab of the spot's own plastic.
 * A narrower one stays bare, as between walls. A spot open to a sparse infill (its ground where that is two inner lines wide, the walls' own bound for
 * infill, or a line of it) is left: the infill's gaps are by design. A narrower stretch of sparse ground, a strip between a
 * top's solid and the walls' own or a tail of a wide piece along a wall, is ground like the rest where no sparse line lies.
 */
internal object FillGaps {
    /** One of the layer's solid fills: its ground, and the width of its lines. */
    class Fill(val feature: Feature, val region: List<Polygon>, val widthUm: Long)

    /**
     * Adds to [paths] (the layer's walls and fills, all that is laid on it so far) the lines for what they leave of the
     * ground of [fills] and a line's width round it inside [outline]'s outer wall, less [sparse] where it is infill
     * and [core], the sparse ground another layer lays for this one. A spot's line is of the first of [fills] it lies on.
     * A wave overhang's cover ([WaveCover]) has the spots beside it too, half a line out: its line there is laid after the
     * cover's own, held by them beside it as each of them by the one before, and runs the way the nearest one does, out from
     * what is supported.
     * Where a path of that fill ends beside the spot, the path runs on into it: no start of its own. A line two of its widths
     * long or longer is a line of its fill, laid in its place in the fill's sweep, but a bridge's: a bridge is no sweep.
     */
    fun lay(paths: MutableList<ToolPath>, fills: List<Fill>, sparse: List<Polygon>, core: List<Polygon>, outline: List<Polygon>, s: SliceSettings, heightUm: Long, first: Boolean) {
        val used = fills.filter { it.region.isNotEmpty() }
        if (used.isEmpty()) return
        val keep = s.minFeatureUm + 2 * s.resolutionUm
        val outerW = if (first) s.firstLayerWidthUm else s.outerWallWidthUm
        val innerW = if (first) s.firstLayerWidthUm else s.innerWallWidthUm
        val tol = s.resolutionUm.coerceAtLeast(1L)
        val lines = paths.filter { it.feature == Feature.SPARSE }
        val wide = opened(sparse, innerW)
        val infill = (wide + core).let { if (it.isEmpty()) it else Booleans.unionPositive(it) }
        val narrow = if (sparse.isEmpty() || infill.isEmpty()) sparse else Booleans.difference(sparse, infill)
        val filled = Booleans.unionPositive(used.flatMap { it.region } + narrow)
        // the walls hand their fills the ground past the inner loop's bead; what they cut off its corners is a line's width out
        val round = Offset.offset(filled, innerW, Offset.Join.ROUND)
        val inside = Offset.offset(outline, -outerW, Offset.Join.MITER)
        if (inside.isEmpty()) return
        val ground = Booleans.intersection(round, inside).let { if (infill.isEmpty() || it.isEmpty()) it else Booleans.difference(it, infill) }
        if (ground.isEmpty()) return
        val cut = Walls.BeadCut(ground, tol, BATCH)
        for (p in paths) if (p.raiseUm == 0L && p.afterLayer == null) cut.path(p)
        val groups = Polygons.group(filled)
        // a spot that forks is wider than one line down it in places: what the first lines leave is read again, and so on
        // until no spot is left, or none smaller than before
        var rest = cut.rest(); var before = Double.MAX_VALUE
        while (true) {
            val spots = opened(rest, keep / 2).let { all ->
                if ((infill.isEmpty() && lines.isEmpty()) || all.isEmpty()) all else Polygons.group(all).map { (o, hs) -> listOf(o) + hs }.filterNot { spot ->
                    val near = Offset.offset(spot, tol, Offset.Join.ROUND)
                    (infill.isNotEmpty() && Booleans.intersection(near, infill).isNotEmpty()) || lines.isNotEmpty() && run {
                        val c = Walls.BeadCut(near, tol, Int.MAX_VALUE); for (p in lines) c.path(p)
                        c.rest().sumOf { it.signedAreaMm2() } < near.sumOf { it.signedAreaMm2() } } }.flatten() }
            val left = spots.sumOf { it.signedAreaMm2() }
            if (spots.isEmpty() || left >= before) return
            before = left
            val down = Walls.centerLines(spots, s.minBeadUm, s.minFeatureUm, s.maxBeadFor(innerW), s.minLengthFactor, s.transitionLengthUm, outline,
                interiorMinUm = keep - 2, keepWiderUm = keep - 2, endOverlap = s.infillWallOverlap)
            // a compact spot's middle line is a point, or shorter than it is wide: laid as it is, it would lay a fraction of the
            // plastic the spot takes (a line's round ends are its own plastic, spread). A dab in its place, along it (a point:
            // along the spot's longer side), as wide as it and as long as gives it the spot's own plastic
            fun over(l: CenterLine, o: Polygon, hs: List<Polygon>) = (0 until l.xy.size / 2).any { holds(o, hs, l.xy[2 * it], l.xy[2 * it + 1]) }
            val short = HashSet<CenterLine>()
            val dabs = Polygons.group(spots).mapNotNull { (o, hs) ->
                val own = down.filter { over(it, o, hs) }
                val l = own.singleOrNull()
                if (own.size > 1 || (l != null && Planner.polylineLength(l.xy) >= l.maxWidthUm)) return@mapNotNull null
                val area = (o.signedAreaMm2() + hs.sumOf { it.signedAreaMm2() }) * 1e6; val b = o.bounds()
                val w = l?.maxWidthUm ?: Math.round(2 * Math.sqrt(area / Math.PI)).coerceIn(s.minBeadUm, s.maxBeadFor(innerW))
                val long = area / w
                if (l != null) { if (Planner.polylineLength(l.xy) >= long) return@mapNotNull null; short += l }
                val n = if (l == null) 0 else l.xy.size
                val x = if (l == null) (b[0] + b[2]) / 2.0 else (l.xy[0] + l.xy[n - 2]) / 2.0; val y = if (l == null) (b[1] + b[3]) / 2.0 else (l.xy[1] + l.xy[n - 1]) / 2.0
                var dx = if (l == null) 0.0 else (l.xy[n - 2] - l.xy[0]).toDouble(); var dy = if (l == null) 0.0 else (l.xy[n - 1] - l.xy[1]).toDouble()
                if (Math.hypot(dx, dy) < tol) { dx = if (b[2] - b[0] >= b[3] - b[1]) 1.0 else 0.0; dy = 1.0 - dx }
                val k = long / 2 / Math.hypot(dx, dy)
                CenterLine(longArrayOf(Math.round(x - k * dx), Math.round(y - k * dy), Math.round(x + k * dx), Math.round(y + k * dy)), longArrayOf(w, w)) }
            val more = Walls.BeadCut(spots, tol, Int.MAX_VALUE)
            for (l0 in down.filter { it !in short } + dabs) {
                val l = Walls.simplified(l0, s.resolutionUm)
                val m = l.xy.size / 4 * 2
                val f = used.firstOrNull { q -> Polygons.group(q.region).any { (o, hs) -> holds(o, hs, l.xy[m], l.xy[m + 1]) } ||
                        q.feature == Feature.COVER && away(q.region, l.xy[m], l.xy[m + 1]) <= q.widthUm / 2.0 }
                    ?: used.minBy { q -> away(q.region, l.xy[m], l.xy[m + 1]) }
                if (f.feature == Feature.COVER) {
                    val cover = paths.filter { it.feature == Feature.COVER }
                    val p = ToolPath(f.feature, l.xy, false, l.maxWidthUm, heightUm, widths = l.widths, sequence = 1 + (cover.maxOfOrNull { it.sequence } ?: -1))
                    val beside = cover.minByOrNull { away(listOf(Polygon(it.xy)), l.xy[m], l.xy[m + 1]) }
                    paths.add(if (beside != null && run(beside.xy, 0) * run(l.xy, 0) + run(beside.xy, 1) * run(l.xy, 1) < 0) p.reversed() else p)
                } else if ((f.feature !in BRIDGES && Planner.polylineLength(l.xy) >= 2 * l.maxWidthUm) || !runOn(paths, f.feature, l, heightUm, keep, groups)) paths.add(ToolPath(f.feature, l.xy, false, l.maxWidthUm, heightUm, widths = l.widths))
                more.chain(l.xy.size / 2, false, { l.xy[2 * it] }, { l.xy[2 * it + 1] }) { k -> (l.widths[k] + l.widths[k + 1]) / 4 }
            }
            rest = more.rest()
        }
    }

    /** How many bead pieces are taken off a layer's ground at a time: a bound on the memory a large layer takes, not a dimension of the print. */
    private const val BATCH = 512

    /** How far (x, y) lies from the edge of [region]. */
    private fun away(region: List<Polygon>, x: Long, y: Long): Double = region.minOf { p -> (0 until p.size).minOf { k ->
        val j = (k + 1) % p.size; val dx = (p.x(j) - p.x(k)).toDouble(); val dy = (p.y(j) - p.y(k)).toDouble(); val d2 = dx * dx + dy * dy
        val t = if (d2 == 0.0) 0.0 else (((x - p.x(k)) * dx + (y - p.y(k)) * dy) / d2).coerceIn(0.0, 1.0)
        Math.hypot(p.x(k) + t * dx - x, p.y(k) + t * dy - y) } }

    /** How far an open line runs from its start to its end, along x ([k] 0) or y (1). */
    private fun run(xy: LongArray, k: Int) = (xy[xy.size - 2 + k] - xy[k]).toDouble()

    private val BRIDGES = setOf(Feature.BRIDGE, Feature.INTERNAL_BRIDGE)

    private fun Walls.BeadCut.path(p: ToolPath) {
        val ws = p.widths; val n = p.xy.size / 2
        chain(n, p.closed, { p.xy[2 * it] }, { p.xy[2 * it + 1] }) { k -> (if (ws == null) p.widthUm else (ws[k] + ws[(k + 1) % n]) / 2) / 2 }
    }

    private fun holds(o: Polygon, hs: List<Polygon>, x: Long, y: Long) = Polygons.contains(o, x, y) && hs.none { Polygons.contains(it, x, y) }

    private fun opened(p: List<Polygon>, r: Long): List<Polygon> =
        if (p.isEmpty()) p else Offset.offset(p, -r, Offset.Join.ROUND).let { if (it.isEmpty()) it else Offset.offset(it, r, Offset.Join.ROUND) }

    /**
     * The open path of [feature] whose end lies beside an end of [l], run on into it; false where none does. Beside it: what
     * their beads leave between them is narrower than [keepUm] (no line is laid there), the run between them over the
     * fills' ground ([ground]), not a wall. A fill laid as a sweep keeps to it: only where the spot lies no further into the
     * path's sweep than that end, or the spot would be laid before the path's own lines behind it.
     */
    private fun runOn(paths: MutableList<ToolPath>, feature: Feature, l: CenterLine, heightUm: Long, keepUm: Long, ground: List<Pair<Polygon, List<Polygon>>>): Boolean {
        val n = l.xy.size / 2
        var best = -1; var bestD = Double.MAX_VALUE; var fromEnd = true; var lineTurned = false
        for ((i, p) in paths.withIndex()) {
            if (p.feature != feature || p.closed || p.heightUm != heightUm || p.raiseUm != 0L || p.afterLayer != null || p.sequence >= 0 || !p.climbFrom.isNaN()) continue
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
            for (end in listOf(true, false)) for (turned in listOf(false, true)) {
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
        paths[best] = ToolPath(feature, xy, false, ws.max(), heightUm, widths = ws)
        return true
    }
}
