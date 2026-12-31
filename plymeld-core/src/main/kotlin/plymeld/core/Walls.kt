package plymeld.core

import plymeld.geom.Booleans
import plymeld.geom.Offset
import plymeld.geom.Polygon

/**
 * Wall (perimeter) generation for one layer: `loops` nested centerlines.
 *
 * Bead model: an extruded line of width w and height h is a rectangle with semicircular
 * ends, so adjacent beads overlap and their centers sit one *spacing* apart:
 *     spacing(w, h) = w − h·(1 − π/4)
 * (the bead's cross-section, h·(w − h(1 − π/4)), over its height).
 *
 * Centerline insets from the outline:
 *     outer wall        wo/2
 *     first inner wall  wo/2 + (so + si)/2
 *     each next wall    + si
 * The region left for infill is the last centerline inset by a further si/2.
 */
/**
 * An open variable-width wall line: polyline (µm, x y ...) and the line width at each vertex. [reachUm]: how much of its
 * length its ends reach into the walls they meet (Walls.arachne): not the thin area's own length, which is what makes a
 * line a speck (Planner).
 */
class CenterLine(val xy: LongArray, val widths: LongArray, val reachUm: Double = 0.0,
                 /** The wall it lays, counted from the outside (a narrow island's beads, [Beads]); -1 = the innermost, past the loops. */
                 val wall: Int = -1,
                 /**
                  * The line as it was joined with the stubs at junctions that were left out of it (a small thin area's short
                  * trunk, Walls' pruning; a narrow island's piece from a junction to a dead end, Beads), each once run out
                  * along and back: what Planner's rule for a dot beside another part reads (decision 36), as it was calibrated
                  * on. Null: none was left out of it. Carried through every change made to the line after ([Walls.carried]).
                  */
                 val withStubs: CenterLine? = null) {
    val maxWidthUm: Long get() = widths.max()
}

/** [center]: variable-width center lines in areas too thin for another pair of loops (Arachne-style walls; empty for classic). */
class LayerWalls(val walls: List<List<Polygon>>, val inner: List<Polygon>, val center: List<CenterLine> = emptyList(),
                 /**
                  * Per loop of [walls] (same nesting), its line width at each vertex where it varies (a narrow island's bead
                  * round it, Beads); null, or a missing entry: the wall's own width throughout.
                  */
                 val loopWidths: List<List<LongArray?>> = emptyList()) {
    fun widthsOf(k: Int, li: Int): LongArray? = loopWidths.getOrNull(k)?.getOrNull(li)
}

object Walls {
    /**
     * False: a mitred tip of a loop is read as reaching a corner only where the corner lies in the tip itself, not where it
     * lies within the loop's half spacing past it ([grown]; a test's control).
     */
    @Volatile var tipReachesCorner: Boolean = true

    fun spacing(widthUm: Long, heightUm: Long): Long = Math.round(widthUm - heightUm * (1 - Math.PI / 4))

    /**
     * Arachne-style walls (wall_generator = arachne), plymeld's own construction:
     *  1. Loop k is laid only where its whole bead fits without meeting its twin from the opposite
     *     side: along the opening of the region at least (inset_k + spacing_k / 2) deep, i.e. the
     *     classic loop where the region is thick, nothing where a band is too thin for it. (Classic
     *     walls keep a loop wherever its center line exists, crowding two beads into a band.) The fit region is the outline
     *     shrunk mitred, so a loop keeps its corners sharp, but round where the miter would reach past its limit (a sharp
     *     notch's tip: no ground nearer it than the bead fits), and with the necks the mitre cuts at a turn into the area
     *     joined again where the exact shrink keeps them ([necksJoined]). Grown back from its fit, a loop is mitred into the
     *     outline's corners down to a fit corner of [cornerMinDeg], within its inset ([grown]): not beveled short of a
     *     corner where the fit turns sharper than 60 deg (a side curving away from the corner, an acute corner), its tip
     *     left to a line of its own with two ends on the outline. Two loops of a level grown from pieces of the fit
     *     less than two spacings apart (a pinch narrower than the loop needs between them) are kept a spacing apart, the
     *     smaller cut back from the larger ([apart]).
     *  2. What the loops leave uncovered is split by width: pieces at least two inner lines wide are the infill region, each
     *     only where it is somewhere two inner lines wide between the beads beside it and the slicing tolerance a side more
     *     (the beads reach past the bands by half a line less half a spacing): one rule for a channel about two lines wide
     *     that bulges a little and for a band whose leftover hovers at two inner lines, its middle line laid all the way
     *     round; narrower pieces get ONE center line along their skeleton, as wide as the piece is thick there, clamped to
     *     [minBeadUm, maxBeadUm]. Where a piece is thinner than
     *     [minFeatureUm] no line is laid, however short the stretch (min_feature_size); between walls, pieces thinner than the
     *     narrowest line less what an interior line may overlap the walls a side ([endOverlap] of its width, the infill's
     *     wall overlap, or at least the bead's rounded flank, h (1 - pi / 4)) are left empty too: the narrowest line there
     *     would overlap the walls on both sides by more (centerLines' interiorMinUm). The thin areas also take the pockets the
     *     loops' beads leave past their sharp turns, where the mitred bands read them as covered (round there, as a bead is
     *     laid, where that leaves a spot as wide as the narrowest place a line is laid in): the inner loops' everywhere, the
     *     outer loop's in a tip it is mitred into past the usual bevel that lies inside the object, a part's tip another
     *     part closes in ([outerAsLaid]); at the object's surface the pocket is the outline's corner, open to the outside.
     *  3. Where an area's width hovers at the width a loop needs (a ridge narrowing to one line, its outline a little uneven
     *     as any sliced surface is), a loop laid wherever it fits came and went along the area: a string of tiny closed
     *     loops overlapping each other, the pieces between them fragments, a gap where a loop ended. So the change in the
     *     number of lines is filtered, as a bead-count transition along a band is ([toleranceUm], [transitionUm]):
     *      - hysteresis: pieces of the fit region joined by the looser fit [toleranceUm] (the slicing tolerance: the outline
     *        is known no closer) a side further out are one loop, round the looser fit there, its beads that much closer;
     *        a piece of the fit region alone keeps its loop as it was;
     *      - a loop piece shorter than [transitionUm] (its fit region's extent) is no loop: the area there is laid by the
     *        center line running through it, unless no center line reaches it (an isolated small disc: then it keeps its loop);
     *      - a center line's end against a loop's bead reaches into it by [endOverlap] of its width past bead contact, as an
     *        interior line's end does into the walls (plan.layer.infill.wall_overlap): where two lines become one, the
     *        single line meets the loop's turn with no gap; and where a line laid between two loops runs on to meet a third
     *        across its way (a narrow stretch where an inner loop turns away behind one of the two), it meets that one so,
     *        in an island wide enough for its walls somewhere.
     *  4. A narrow island, an island (an outer polygon and its holes) where the set walls nowhere all fit (the innermost loop
     *     has no fit region in it), is laid instead by bead count from its local width ([Beads]: as many lines across each
     *     place as its width holds, each between [minBeadUm] and [maxBeadUm], the width shared among them); steps 1 to 3 are
     *     computed for the whole outline as before and what they laid in such an island dropped, so every other island's
     *     walls are the same as they were. An island wide enough for its walls somewhere keeps steps 1 to 3 throughout,
     *     its narrow parts too (a fin off a block, a leftover between two loops).
     */
    fun arachne(outline: List<Polygon>, loops: Int, outerWidthUm: Long, innerWidthUm: Long, layerHeightUm: Long,
                minBeadUm: Long, minFeatureUm: Long, minLengthFactor: Double, transitionUm: Long,
                /** The sharpest fit corner a loop is mitred into (plan.layer.walls.corner.angle.min; 60 or more: none past the usual bevel), deg ([grown]). */
                cornerMinDeg: Double,
                /** How far the outline's shrink turns within a tip for it to be a corner (plan.layer.walls.corner.turn.min), deg ([grown]). */
                cornerTurnDeg: Double,
                toleranceUm: Long = 0L, endOverlap: Double = 0.0,
                /** The widest a wall line may be (plan.layer.walls.line.width.max): a center line's cap, a narrow island's beads' bound. */
                maxBeadUm: Long = 2 * innerWidthUm,
                /**
                 * The object's surface on this layer where [outline] is one part of several (its whole cut): where a part's
                 * edge meets another part, a spot left bare is between walls, not on the surface (centerLines' forks). Null:
                 * [outline] is the surface.
                 */
                surface: List<Polygon>? = null,
                /** [surface] shrunk by a distance, round, where it is kept for the other parts of the object ([Insets]); null: made here. */
                surfaceInset: ((Long) -> List<Polygon>)? = null,
                /**
                 * The ground other filaments' walls leave bare on this layer beside [outline], across the boundary between
                 * parts ([bare] of their walls): a pocket of this outline's thin areas is judged with it ([wideBeside]).
                 * Empty: none.
                 */
                bareBeside: List<Polygon> = emptyList(),
                /** False: a narrow island whose beads are not taken keeps its walls with their slits unshared (a test's control). */
                keptWallsShared: Boolean = true,
                /** False: an island laid by its beads gives up what the walls hand to infill only by each piece's first point (a test's control). */
                innerTakenByArea: Boolean = true,
                /** False: a loop's fit keeps the necks its mitred shrink cut ([necksJoined]; a test's control). */
                joinNecks: Boolean = true,
                /** False: two loops of a level facing each other across a pinch are not cut apart ([apart]; a test's control). */
                loopsApart: Boolean = true,
                /** False: a center line's end reaches into a wall only where the wall's nearest point is ahead of it ([reachInto]; a test's control). */
                reachAhead: Boolean = true,
                /** False: a loop widened at a slit keeps no point before the slit along an edge ([shareSlits]; a test's control). */
                slitsAnchored: Boolean = true,
                /** False: an outer wall shares a slit beside it as an inner one does ([shareSlits]; a test's control). */
                outerWallsFixed: Boolean = true,
                /** False: what the loops leave goes to infill wherever it is two inner lines wide between their bands, however little wider, the beads' flanks and the slicing tolerance not counted (a test's control). */
                infillPastFlanks: Boolean = true,
                /** False: the thin areas are what the loops' mitred bands leave, a sharp turn's corner read as laid (a test's control). */
                bandsAsLaid: Boolean = true): LayerWalls {
        val so = spacing(outerWidthUm, layerHeightUm)
        val si = spacing(innerWidthUm, layerHeightUm)
        // each loop's fit region (where its bead fits: its strict pieces, each an outer polygon and its holes) and its looser fit
        // (the hysteresis: [toleranceUm] further out), as the looser fit's pieces that hold some of the strict fit, each strict
        // piece by the looser piece it lies in ([of]); tiny looser pieces flagged
        // ([necks]: a neck the mitre cut was joined again in its strict or looser fit, [necksJoined])
        class Fit(val sk: Long, val inset: Long, val strict: List<List<Polygon>>, val of: IntArray, val pieces: List<List<Polygon>>, val tiny: BooleanArray,
                  val necks: Boolean) {
            /** How many strict pieces each looser piece holds. */
            val held = IntArray(pieces.size).also { n -> for (p in of) n[p]++ }
        }
        val fits = ArrayList<Fit>(loops)
        // the outline's edges in cells, for [necksJoined]: made when a fit first has a sharp turn into the area to read
        val outlineEdges = lazy(LazyThreadSafetyMode.NONE) { outlineEdgeGrid(outline, 2 * innerWidthUm) }
        run {
            var inset = outerWidthUm / 2
            for (k in 0 until loops) {
                if (k == 1) inset += (so + si) / 2 else if (k > 1) inset += si
                val sk = if (k == 0) so else si
                // the fit: the outline shrunk mitred (a loop's corners sharp), round past the miter limit (a bevel there kept
                // ground closer to a sharp notch's tip than the bead fits: the loop ran across the notch), with the necks the
                // mitre cut joined again ([necksJoined]), in the strict fit and in the looser one (in the looser one alone,
                // the hysteresis below made the strict pieces one loop, round the looser fit, which its mitred cut to the
                // inset less the tolerance cut again beside the neck where only the strict fit's mitre had cut it)
                var necks = false
                fun fit(d: Long): List<Polygon> {
                    val mitred = Offset.offset(outline, -d, Offset.Join.MITER, roundBeyondLimit = true)
                    val joined = if (joinNecks) necksJoined(outline, outlineEdges, mitred, d) else mitred
                    if (joined !== mitred) necks = true
                    return joined
                }
                val high = fit(inset + sk / 2)
                if (high.isEmpty()) break
                val strict = plymeld.geom.Polygons.group(high).map { (o, hs) -> listOf(o) + hs }
                val loose = if (toleranceUm <= 0) strict
                    else plymeld.geom.Polygons.group(fit(inset + sk / 2 - toleranceUm)).map { (o, hs) -> listOf(o) + hs }
                // each strict piece's looser piece: the one holding its first point (the strict fit lies inside the looser one)
                val bounds = loose.map { it[0].bounds() }
                val ofLoose = IntArray(strict.size) { j ->
                    val x = strict[j][0].x(0); val y = strict[j][0].y(0)
                    if (toleranceUm <= 0) j else loose.indices.firstOrNull { i -> val b = bounds[i]
                        x >= b[0] && x <= b[2] && y >= b[1] && y <= b[3] && plymeld.geom.Polygons.contains(loose[i][0], x, y) &&
                            loose[i].drop(1).none { h -> plymeld.geom.Polygons.contains(h, x, y) } } ?: -1
                }
                // the looser pieces that hold a strict one, renumbered; a strict piece found in none (rounding at a sharp
                // corner) a piece of its own
                val used = ofLoose.filter { it >= 0 }.distinct().sorted()
                val index = HashMap<Int, Int>().also { m -> used.forEachIndexed { n, i -> m[i] = n } }
                val pieces = used.map { loose[it] } + strict.indices.filter { ofLoose[it] < 0 }.map { strict[it] }
                var extra = used.size
                val of = IntArray(strict.size) { j -> if (ofLoose[j] >= 0) index.getValue(ofLoose[j]) else extra++ }
                val tiny = BooleanArray(pieces.size) { val b = pieces[it][0].bounds(); Math.hypot((b[2] - b[0]).toDouble(), (b[3] - b[1]).toDouble()) < transitionUm }
                fits += Fit(sk, inset, strict, of, pieces, tiny, necks)
            }
        }
        val sample = sampleUm(minFeatureUm)
        // the narrow islands (where the set walls nowhere all fit: the innermost loop has no fit region in them; step 4)
        val last = if (loops > 0) fits.getOrNull(loops - 1) else null
        val islands = plymeld.geom.Polygons.group(outline)
        fun inIsland(o: Polygon, hs: List<Polygon>, x: Long, y: Long) = plymeld.geom.Polygons.contains(o, x, y) && hs.none { plymeld.geom.Polygons.contains(it, x, y) }
        val narrow = if (loops <= 0) emptyList() else islands.filter { (o, hs) -> last == null || last.strict.none { piece -> inIsland(o, hs, piece[0].x(0), piece[0].y(0)) } }
        // a center line's end reads on along its way to a wall across it only in an island wide enough for its walls
        // somewhere: a narrow island's walls are judged against its beads as they were laid ([narrowBeads])
        fun readsAhead(c: CenterLine): Boolean { val m = c.xy.size / 4 * 2
            return reachAhead && narrow.none { (o, hs) -> inIsland(o, hs, c.xy[m], c.xy[m + 1]) } }
        // the thin pieces' lines, kept from the first build for the second (the pieces a kept tiny loop does not change)
        val pieceLines = HashMap<PieceKey, PieceLines>()
        /** The walls with the tiny pieces left out except those [keep] names (loop index, piece index); and what their loops' bands leave. */
        fun build(keep: Set<Pair<Int, Int>>): Pair<LayerWalls, List<Polygon>> {
            val walls = ArrayList<List<Polygon>>(fits.size)
            var covered: List<Polygon> = emptyList()
            var coveredLaid: List<Polygon> = emptyList()
            // whether a band was read as its bead lays it (an inner loop's; an outer loop's tip between parts)
            var asLaid = false
            for ((k, f) in fits.withIndex()) {
                val kept = f.pieces.indices.filter { !f.tiny[it] || (k to it) in keep }
                if (kept.isEmpty()) break
                // the loop's center line, [inset] in from the outline: round the strict fit, as it always was, in a piece that
                // holds one piece of it; round the looser fit in a piece that joins several (the area between them up to the
                // tolerance a side narrower than the loop needs: one loop, its beads that much closer there, kept within the
                // inset less the tolerance, a sliver's corners spiking out). Grown from the looser fit everywhere, a loop came
                // out a few microns off its old self at every corner, and what the walls leave to center lines and infill
                // changed by far more (a curved layer's whole infill became center lines)
                val joined = if (toleranceUm <= 0) emptyList() else kept.filter { f.held[it] > 1 }
                val alone = kept.toHashSet().apply { removeAll(joined.toSet()) }
                val high = f.strict.indices.filter { f.of[it] in alone }.flatMap { f.strict[it] }
                // (its corners mitred into the outline's however sharp the fit turns there: [grown]; [tipped], some were)
                var tipped = false
                val strict = if (high.isEmpty()) high
                    else grown(high, f.sk / 2, f.sk, cornerMinDeg, cornerTurnDeg, { tipped = true }, { outline }, f.inset) { Offset.offset(outline, -f.inset, Offset.Join.MITER) }
                // (kept within the inset less the tolerance exactly, round, where a neck was joined into the fit: a mitred
                // clip, deeper at the turn beside the neck, cut it again)
                val loose = if (joined.isEmpty()) emptyList() else {
                    val clip = Offset.offset(outline, -(f.inset - toleranceUm), if (f.necks) Offset.Join.ROUND else Offset.Join.MITER)
                    Booleans.intersection(grown(joined.flatMap { f.pieces[it] }, f.sk / 2 - toleranceUm, f.sk, cornerMinDeg, cornerTurnDeg, { tipped = true }, { outline },
                        f.inset - toleranceUm) { clip }, clip)
                }
                // a loop round any piece of fit region is at least a circle of the bead's spacing round (pi x spacing); one
                // shorter is a degenerate scrap of the offset (on small discs, closed loops 0.08 mm round: a dot each, a
                // restart and a retraction for a blob)
                val loop = (if (loose.isEmpty()) strict else if (strict.isEmpty()) loose else Booleans.union(strict, loose))
                    .filter { it.perimeter() >= Math.PI * f.sk }
                    // two loops facing each other across a pinch narrower than the loop needs: the smaller cut back ([apart])
                    .let { if (loopsApart) apart(it, f.sk).filter { p -> p.perimeter() >= Math.PI * f.sk } else it }
                if (loop.isEmpty()) break
                walls.add(loop)
                // this bead's band: from the loop's center line half a spacing each way (the outer bead
                // out to the outline). Only where the loop IS: "the outline minus the loops' insides" would
                // claim every area no loop fits in as covered: on any layer with a loop anywhere, each
                // thinner feature would print nothing (a 0.5 mm fin), and a fin tapering 800 -> 791 um
                // only half (its loop fits the wider half).
                // (where a loop's corner was mitred past the usual limit, the band is too: beveled, it left the corner's
                // tip to a line of its own)
                val outerEdge = Offset.offset(loop, if (k == 0) f.inset else f.sk / 2, Offset.Join.MITER,
                    miterLimit = if (tipped) loopMiterLimit(cornerMinDeg) else Offset.MITER_LIMIT)
                val inside = Offset.offset(loop, -f.sk / 2, Offset.Join.MITER)
                val band = Booleans.difference(Booleans.intersection(outerEdge, outline), inside)
                covered = if (covered.isEmpty()) band else Booleans.union(covered, band)
                // the band as the bead lays it: an inner loop's outward side round at its turns, as its bead is. Mitred, it
                // claims the corner past a sharp turn that no bead lays (a loop cut back at a pinch, its end facing the loop
                // outside it round a notch: a pocket closed in by three beads, given no line)
                // The outer loop's outward side is the outline, which no bead lays into a corner: at the object's surface the
                // corner past it is the outline's, open to the outside. Where its corner is mitred past the usual bevel into
                // a part's tip that another part closes in ([grown], a tip between parts, [surface]), its band claims the tip
                // and its bead stops short of it, round: read so there, the pocket is left to the thin areas
                val laid = if (!bandsAsLaid) band
                    else if (k == 0) (if (tipped && surface != null) outerAsLaid(loop, band, inside, f.inset, outline, toleranceUm + sample, surfaceInset ?: { d -> shrunk(surface, d) }) else band)
                    else Booleans.difference(Booleans.intersection(Offset.offset(loop, f.sk / 2, Offset.Join.ROUND), outline), inside)
                if (laid !== band) asLaid = true
                coveredLaid = if (coveredLaid.isEmpty()) laid else Booleans.union(coveredLaid, laid)
            }
            val left = if (covered.isEmpty()) outline else Booleans.difference(outline, covered)
            // what the loops leave as their beads lay it, for the thin areas (the infill region, the slits the loops share
            // and the reach of a line's end into the walls read the bands as before)
            val leftLaid = if (!asLaid) left else {
                // only where a spot as wide as the narrowest place a line is laid in (feature.min and the slicing tolerance a
                // side) fits as the beads lay it and did not as the mitred bands read it: a pocket. The slip past every other
                // turn, narrower, would only move the forks of the lines beside it from layer to layer. Measured with the
                // ground other filaments' walls leave bare beside it ([bareBeside], closed across the boundary between parts by
                // the slicing tolerance): a pocket narrower alone that is one hole with theirs ([wideBeside])
                val laidLeft = if (coveredLaid.isEmpty()) outline else Booleans.difference(outline, coveredLaid)
                val half = (minFeatureUm + 2 * toleranceUm) / 2
                fun opened(p: List<Polygon>) = if (p.isEmpty()) p else Offset.offset(Offset.offset(p, -half, Offset.Join.ROUND), half, Offset.Join.ROUND)
                val beside = if (bareBeside.isEmpty()) bareBeside else Offset.offset(bareBeside, maxOf(1L, toleranceUm), Offset.Join.ROUND)
                fun with(p: List<Polygon>) = if (beside.isEmpty()) p else Booleans.union(p, beside)
                val wideLaid = opened(with(laidLeft))
                val alone = if (wideLaid.isEmpty()) wideLaid else opened(opened(with(left)).let { if (it.isEmpty()) wideLaid else Booleans.difference(wideLaid, it) })
                // and with ground beside, where such a spot fits only as the beads lay it, by its centers: part of the spot may
                // be theirs, wide enough alone, and what is left of the pocket once the spots that fit as the bands read it are
                // taken off is then narrower than the spot (kept where the centers are more than the tolerance across: a slip
                // past a turn is narrower)
                val joint = if (beside.isEmpty() || wideLaid.isEmpty()) emptyList() else {
                    val tol = maxOf(1L, toleranceUm)
                    val fits = Offset.offset(with(laidLeft), -half, Offset.Join.ROUND)
                    val fitted = if (fits.isEmpty()) fits else Offset.offset(with(left), -half, Offset.Join.ROUND)
                    val fresh = if (fitted.isEmpty()) fits else Booleans.difference(fits, fitted)
                    val core = if (fresh.isEmpty()) fresh else Offset.offset(fresh, -tol, Offset.Join.ROUND)
                    if (core.isEmpty()) core else Offset.offset(core, half + tol, Offset.Join.ROUND)
                }
                val pockets = if (joint.isEmpty()) alone else if (alone.isEmpty()) joint else Booleans.union(alone, joint)
                if (pockets.isEmpty()) left else Booleans.union(left, Booleans.intersection(Offset.offset(pockets, sample, Offset.Join.ROUND), laidLeft))
            }
            // thick leftovers are infill (at least two inner lines wide); the rest, if not too thin, gets center lines
            val opened = if (left.isEmpty()) left else Offset.offset(Offset.offset(left, -innerWidthUm, Offset.Join.MITER), innerWidthUm, Offset.Join.MITER)
            // a piece of it is infill only where it is somewhere two inner lines wide between the beads beside it: the bands
            // end half a spacing past their loops, the beads half a line, so the ground between the beads is narrower than
            // the piece by a line less a spacing; and by the slicing tolerance a side more (the outline is known no closer, the
            // walls' hysteresis). A piece nowhere that wide is a thin area, laid by the line along it: a stretch of a channel
            // about two lines wide between an island's loops, where it bulges a little (handed to infill, no sparse line crossed
            // it but by chance, the channel's line kept a line's width away from it, the corner slivers below, and the pre-print
            // check read it as a hole between walls); and the spots a few microns over the width of a band whose leftover
            // hovers at two inner lines (a band between two faceted outlines), each too small for an infill line to land in,
            // which would cut the band's middle line. A piece wide enough somewhere stays whole, as do its corners (cut by a
            // wider opening, they changed what every layer above and below them laid)
            val thick = if (opened.isEmpty() || !infillPastFlanks) opened else {
                val r = innerWidthUm + (innerWidthUm - si + 1) / 2 + toleranceUm
                // where a disc that wide fits (round: a mitred shrink keeps ground past a turn of the outline that no such disc
                // reaches, a channel's short bulge read wide)
                val centers = Offset.offset(left, -r, Offset.Join.ROUND).filter { it.isCcw() }
                val groups = plymeld.geom.Polygons.group(opened)
                val kept = groups.filter { (o, hs) -> centers.any { c -> inIsland(o, hs, c.x(0), c.y(0)) } }
                if (kept.size == groups.size) opened else kept.flatMap { (o, hs) -> listOf(o) + hs }
            }
            val thin0 = if (leftLaid.isEmpty()) leftLaid else if (thick.isEmpty()) leftLaid else Booleans.difference(leftLaid, thick)
            // corner slivers: cutting the infill region out of what is left leaves a sliver in every
            // corner of it, and each became a short center line. Within a line of the infill region a sliver is a thin area
            // only where it is wider somewhere than the narrowest place a line is laid in ([keepWider], the rule a short line
            // is kept by): in a corner sharper than the infill region's own the region ends flat, and no fill of it reaches
            // the ground between that end and the line down the tip, a pocket on a solid layer. The narrower ones stay
            // unfilled. At the model's surface every sliver is a thin area: there it is the outline's, in an acute corner the
            // outer loop is cut short of, and no infill reaches it (a part's corner 0.4 mm wide at its base, beside another
            // part's tip, left its face bare along 0.5 mm).
            val keepWider = minFeatureUm + 2 * toleranceUm
            val thin = if (thin0.isEmpty() || thick.isEmpty()) thin0 else {
                val beside = Booleans.intersection(Offset.offset(thick, innerWidthUm, Offset.Join.ROUND), Offset.offset(outline, -innerWidthUm, Offset.Join.MITER))
                val slivers = Booleans.intersection(thin0, beside)
                val spots = if (slivers.isEmpty()) slivers else Offset.offset(slivers, -keepWider / 2, Offset.Join.ROUND)
                if (spots.isEmpty()) Booleans.difference(thin0, beside) else {
                    // (and only where its line's round end leaves the piece of infill region beside it as wide as one has to be:
                    // in a piece just that wide the line would take of it, and leave a pocket no infill line crosses)
                    val r = innerWidthUm + (innerWidthUm - si + 1) / 2 + toleranceUm
                    val pieces = plymeld.geom.Polygons.group(thick)
                    fun leavesInfill(o: Polygon, hs: List<Polygon>): Boolean {
                        if (!infillPastFlanks) return true
                        val near = Offset.offset(listOf(o) + hs, maxOf(1L, toleranceUm), Offset.Join.ROUND)
                        val taken = Offset.offset(listOf(o) + hs, r + innerWidthUm / 2, Offset.Join.ROUND)
                        return pieces.filter { (po, phs) -> Booleans.intersection(near, listOf(po) + phs).isNotEmpty() }.all { (po, phs) ->
                            val fit = Offset.offset(left, -r, Offset.Join.ROUND)
                            val own = if (fit.isEmpty()) fit else Booleans.intersection(fit, listOf(po) + phs)
                            own.isNotEmpty() && Booleans.difference(own, taken).isNotEmpty() }
                    }
                    val narrow = plymeld.geom.Polygons.group(slivers).filter { (o, hs) -> spots.none { p -> inIsland(o, hs, p.x(0), p.y(0)) } || !leavesInfill(o, hs) }
                        .flatMap { (o, hs) -> listOf(o) + hs }
                    if (narrow.isEmpty()) thin0 else Booleans.difference(thin0, narrow)
                }
            }
            // between walls, a thin area gets a line where the narrowest line overlaps the walls beside it by no more than an
            // interior line may: the infill's overlap with the walls ([endOverlap], plan.layer.infill.wall_overlap) of its
            // width a side, or at least its own rounded flanks (the bead model's overlap of two touching beads,
            // h (1 - pi / 4)). The flanks alone (0.02 to 0.03 mm a side) left a leftover 0.29 mm wide between two inner walls
            // empty along 9 mm, where the narrowest line (0.36 mm) reached 0.035 mm into each
            val interiorOverlap = maxOf(innerWidthUm - si, Math.round(endOverlap * minBeadUm))
            val center = if (thin.isEmpty()) emptyList() else centerLines(thin, minBeadUm, minFeatureUm, maxBeadUm, minLengthFactor, transitionUm, outline,
                interiorMinUm = minBeadUm - 2 * interiorOverlap, keepWiderUm = keepWider, endOverlap = endOverlap, surface = surface,
                pieceCache = pieceLines, wideAt = wideBeside(thin, bareBeside, keepWider, toleranceUm, sample))
            return LayerWalls(walls, thick, if (covered.isEmpty()) center else center.map { c -> carried(c) { reachInto(it, covered, endOverlap, sample, readsAhead(it)) } }) to left
        }
        val firstBuilt = build(emptySet()); val first = firstBuilt.first
        // a tiny piece left out where no center line took its place keeps its loop (a small disc too small for a loop of length
        // keeps the one it has; it is no stretch of a band)
        val orphans = HashSet<Pair<Int, Int>>()
        for ((k, f) in fits.withIndex()) for (i in f.pieces.indices) if (f.tiny[i]) {
            val reach = Offset.offset(f.pieces[i], f.sk / 2 + toleranceUm + sample, Offset.Join.ROUND)
            val taken = first.center.any { c -> (0 until c.xy.size / 2).any { v -> reach.any { p -> p.isCcw() && plymeld.geom.Polygons.contains(p, c.xy[2 * v], c.xy[2 * v + 1]) } } }
            if (!taken) orphans += k to i
        }
        val (laid0, left0) = if (orphans.isEmpty()) firstBuilt else build(orphans)
        // a narrow island, where the set walls nowhere all fit (the innermost loop has no fit region in it), is laid by bead
        // count from its local width instead (Beads); every other island keeps what was laid above, the same object, its
        // slits between loops shared by the loops beside them (shareSlits, after the narrow islands are decided: a narrow
        // island's beads are judged against its walls as laid above, unshared)
        val interiorMin = minBeadUm - 2 * maxOf(innerWidthUm - si, Math.round(endOverlap * minBeadUm))
        if (loops <= 0) return shareSlits(outline, laid0, left0, outerWidthUm, innerWidthUm, so, si, interiorMin, maxBeadUm, toleranceUm, sample, slitsAnchored, outerWallsFixed) { _, _ -> false }
        if (narrow.isEmpty()) return shareSlits(outline, laid0, left0, outerWidthUm, innerWidthUm, so, si, interiorMin, maxBeadUm, toleranceUm, sample, slitsAnchored, outerWallsFixed) { _, _ -> false }
        val laid = laid0
        val islandBeads = HashMap<Polygon, List<CenterLine>>()
        val params = Beads.Params(Beads.Rule(outerWidthUm.toDouble(), innerWidthUm.toDouble(), loops, layerHeightUm * (1 - Math.PI / 4),
            minBeadUm.toDouble(), maxBeadUm.toDouble()), minFeatureUm, transitionUm, toleranceUm, sample, endOverlap, minLengthFactor)
        // each narrow island's beads, kept only where they lay it no worse than the walls above by IslandCheck's measures
        // (coverage first): an island whose beads fail that keeps its walls
        val flank = layerHeightUm * (1 - Math.PI / 4)
        val floorUm = (minFeatureUm + 2 * toleranceUm).toDouble()
        // the parameters the decision reads, for the cache below
        val sig = longArrayOf(loops.toLong(), outerWidthUm, innerWidthUm, layerHeightUm, minBeadUm, minFeatureUm, transitionUm, toleranceUm,
            maxBeadUm, sample, java.lang.Double.doubleToLongBits(endOverlap), java.lang.Double.doubleToLongBits(minLengthFactor),
            java.lang.Double.doubleToLongBits(cornerMinDeg), java.lang.Double.doubleToLongBits(cornerTurnDeg))
        val taken = narrow.filter { (o, hs) ->
            val isl = listOf(o) + hs
            // the same island (an outline repeated exactly, as a prism's is on layer after layer) is decided once ([narrowCache])
            // (and the object's surface near it, where the outline is one part's: the walls the beads are judged against read it)
            val key = NarrowKey(isl.map { it.xy } + listOfNotNull(surface?.let { sf ->
                val b = o.bounds(); val m = maxBeadUm
                sf.flatMap { p -> (0 until p.size).filter { e -> val f = (e + 1) % p.size
                    !(maxOf(p.x(e), p.x(f)) < b[0] - m || minOf(p.x(e), p.x(f)) > b[2] + m || maxOf(p.y(e), p.y(f)) < b[1] - m || minOf(p.y(e), p.y(f)) > b[3] + m) }
                    .flatMap { e -> listOf(p.x(e), p.y(e)) } }.toLongArray() }), sig)
            val got = narrowCache[key] ?: narrowBeads(isl, laid, params, outerWidthUm, innerWidthUm, flank, floorUm, toleranceUm).also {
                if (narrowCache.size >= NARROW_CACHE_ENTRIES) narrowCache.clear()
                narrowCache[key] = it
            }
            if (got.isNotEmpty()) islandBeads[o] = got[0]
            got.isNotEmpty()
        }
        fun inTaken(x: Long, y: Long) = taken.any { (o, hs) -> inIsland(o, hs, x, y) }
        // the slits between loops shared everywhere but in the islands laid by their beads (a narrow island whose beads were
        // not taken keeps its walls, judged unshared above, and shares their slits as every other island does)
        val shared = shareSlits(outline, laid0, left0, outerWidthUm, innerWidthUm, so, si, interiorMin, maxBeadUm, toleranceUm, sample, slitsAnchored, outerWallsFixed) { x, y ->
            if (!keptWallsShared) narrow.any { (o, hs) -> inIsland(o, hs, x, y) } else taken.isNotEmpty() && inTaken(x, y) }
        if (taken.isEmpty()) return shared
        // (each kept loop with its widths, where a slit is shared)
        val kept = shared.walls.mapIndexed { k, level -> level.indices.filter { !inTaken(level[it].x(0), level[it].y(0)) }.map { level[it] to shared.widthsOf(k, it) } }
            .dropLastWhile { it.isEmpty() }
        // what the walls hand to infill in an island laid by its beads is the beads': kept only within the other islands, by
        // area, not by a piece's first point alone. Where no loop of the walls is laid in such an island (its loop's fit
        // shorter than the transition length, a center line in its place), the walls hand most of the island to infill, a
        // piece whose first point, a mitred tip, can lie a few hundredths past the island's sharp corner, so read as outside
        // it: a bridge or solid infill was then laid across the island's own beads (a small tooth along an outline)
        val inner0 = shared.inner.filter { !inTaken(it.x(0), it.y(0)) }
        val takenSet = taken.map { it.first }.toHashSet()
        val restPolys = islands.filter { it.first !in takenSet }.flatMap { (o, hs) -> listOf(o) + hs }
        val takenBoxes = taken.map { it.first.bounds() }
        fun nearTaken(p: Polygon) = p.bounds().let { b -> takenBoxes.any { t -> b[0] <= t[2] && b[2] >= t[0] && b[1] <= t[3] && b[3] >= t[1] } }
        var cut = false
        val pieces = if (!innerTakenByArea || inner0.none { it.isCcw() && nearTaken(it) }) emptyList() else plymeld.geom.Polygons.group(inner0).flatMap { (o, hs) ->
            val piece = listOf(o) + hs
            if (!nearTaken(o)) piece else (if (restPolys.isEmpty()) emptyList() else Booleans.intersection(piece, restPolys)).let { left ->
                if (Math.abs(left.sumOf { it.signedAreaMm2() } - piece.sumOf { it.signedAreaMm2() }) < 1e-6) piece else { cut = true; left } }
        }
        // unchanged (the usual case): the pieces as they were, in their order
        val inner = if (cut) pieces else inner0
        val center = shared.center.filter { c -> val m = c.xy.size / 4 * 2; !inTaken(c.xy[m], c.xy[m + 1]) }
        // the beads' closed lines are loops of the walls, at their place from the outside, so they are laid as every loop is
        // (seams, scarf, order, travel); a loop at its level's set width throughout keeps no widths of its own; the open
        // lines stay lines
        val levels = ArrayList<ArrayList<Polygon>>(); val levelWidths = ArrayList<ArrayList<LongArray?>>()
        for (lv in kept) { levels.add(ArrayList(lv.map { it.first })); levelWidths.add(ArrayList(lv.map { it.second })) }
        val open = ArrayList<CenterLine>()
        for ((o, _) in taken) for (c in islandBeads.getValue(o)) {
            val m = c.xy.size / 2
            if (m < 4 || c.xy[0] != c.xy[2 * m - 2] || c.xy[1] != c.xy[2 * m - 1]) { open.add(c); continue }
            val k = maxOf(0, c.wall)
            while (levels.size <= k) { levels.add(ArrayList()); levelWidths.add(ArrayList()) }
            val ws = c.widths.copyOf(m - 1)
            levels[k].add(Polygon(c.xy.copyOf(2 * (m - 1))))
            val set = if (k == 0) outerWidthUm else innerWidthUm
            levelWidths[k].add(if (ws.all { Math.abs(it - set) <= toleranceUm }) null else ws)
        }
        return LayerWalls(levels, inner, center + open, levelWidths)
    }

    /**
     * A loop grown from its [fit] by [r] (half its spacing, mitred), its corners mitred into the outline's corners down to
     * a fit corner of [cornerMinDeg] (plan.layer.walls.corner.angle.min). Grown with the offset's usual miter limit
     * ([Offset.MITER_LIMIT], a fit corner of 60 deg), a turn of the fit sharper is beveled: the loop cuts across the corner
     * short of it, and the tip it leaves is laid as a short line of its own, its two ends on the outline at the corner, on
     * every layer the corner is that sharp: an outer wall's line ends lined up along the edge. A fit's corner is sharper
     * than the outline's where a side curves away from the corner (the fit's corner lies on the side's tangent deeper in)
     * or the corner is blunted: a straight edge meeting a side curving away at 85 deg can leave a fit corner under 60 deg;
     * and an acute corner of the outline is as acute in the fit.
     *
     * So past each such bevel, the tip a mitre adds, cut to [clip] (the outline shrunk by the loop's inset: a mitre past a
     * blunted corner can reach beyond the line's distance from the outline), is added where it reaches into a corner of
     * the outline: [clip]'s boundary within the tip turns by at least [cornerTurnDeg] in all (plan.layer.walls.corner.turn.min:
     * a corner, not the side of a band narrowing past the fit's end, which a line along the band lays). Where a side curves
     * near the corner, the fit's corner, deeper in, can be blunter than [clip]'s, and the tip grown from it stops short of
     * [clip]'s corner; the bead laid along the tip reaches [r] past it. So a corner of [clip] past the tip's end, within [r]
     * of it, counts too where the [outline] has that corner ([outlineCorner], [insetUm] the clip's inset): the shrink of a
     * band narrowing between two sides that never meet ends in a point as sharp, where the outline turns nowhere. And only where
     * the tip comes within the loop's spacing [sk] of no other piece of the loop (two pieces of a fit pointing at each
     * other across a pinch keep their bevels, the loops kept apart as before). Every other stretch is the usual offset's.
     * [tipped] is called when a tip is added. [cornerMinDeg] 60 or more: beveled throughout (a test's control).
     */
    private fun grown(fit: List<Polygon>, r: Long, sk: Long, cornerMinDeg: Double, cornerTurnDeg: Double, tipped: () -> Unit,
                      outline: () -> List<Polygon>, insetUm: Long, clip: () -> List<Polygon>): List<Polygon> {
        val mitred = Offset.offset(fit, r, Offset.Join.MITER)
        val limit = loopMiterLimit(cornerMinDeg)
        if (limit <= Offset.MITER_LIMIT) return mitred
        val full = Offset.offset(fit, r, Offset.Join.MITER, miterLimit = limit)
        // (the two offsets differ only at a beveled corner)
        if (full.sumOf { it.signedArea2() } == mitred.sumOf { it.signedArea2() }) return mitred
        val cl = clip()
        val tips = Booleans.difference(Booleans.intersection(full, cl), mitred)
        if (tips.isEmpty()) return mitred
        val minTurn = Math.toRadians(cornerTurnDeg)
        val pieces = plymeld.geom.Polygons.group(mitred).map { (o, hs) -> listOf(o) + hs }
        val boxes = pieces.map { it[0].bounds() }
        fun boxOf(ps: List<Polygon>) = ps[0].bounds().copyOf().also { for (p in ps) { val q = p.bounds()
            it[0] = minOf(it[0], q[0]); it[1] = minOf(it[1], q[1]); it[2] = maxOf(it[2], q[2]); it[3] = maxOf(it[3], q[3]) } }
        val kept = plymeld.geom.Polygons.group(tips).map { (o, hs) -> listOf(o) + hs }.filter { tip ->
            // the clip's turns at its points within the tip (or on its edge, within the grid's rounding), and at those past
            // its end within half a spacing of it (its material on the left of every ring, so a left turn is a corner of it)
            val tb = boxOf(tip); val t = if (tipReachesCorner) r else NECK_TOUCH_UM
            var turned = 0.0; var past = 0.0
            // the point past the tip turning most: (ring, index, turn)
            var corner: Triple<Polygon, Int, Double>? = null
            for (p in cl) {
                val pb = p.bounds()
                if (pb[0] > tb[2] + t || pb[2] < tb[0] - t || pb[1] > tb[3] + t || pb[3] < tb[1] - t) continue
                val n = p.size
                for (i in 0 until n) {
                    val x = p.x(i); val y = p.y(i)
                    if (x < tb[0] - t || x > tb[2] + t || y < tb[1] - t || y > tb[3] + t) continue
                    val d = if (tip.count { plymeld.geom.Polygons.contains(it, x, y) } % 2 == 1) 0.0
                        else tip.minOf { q -> (0 until q.size).minOf { e -> val f = (e + 1) % q.size
                            pointSegUm(x.toDouble(), y.toDouble(), longArrayOf(q.x(e), q.y(e), q.x(f), q.y(f))) } }
                    if (d > t) continue
                    val turn = turnAt(p, i)
                    if (d <= NECK_TOUCH_UM) turned += turn
                    else { past += turn; if (corner == null || turn > corner.third) corner = Triple(p, i, turn) }
                }
            }
            if (turned < minTurn) {
                // a corner of the clip past the tip's end: grown from a fit corner blunter than the clip's (a side curving
                // near the corner), the tip stops short of it, and the bead laid along the tip reaches half a spacing past
                // it, into the corner. Only where the outline has that corner too: the clip of a band narrowing past the
                // fit's end and on (a hole beside an edge) ends in a point as sharp, where the outline has none
                val c = corner ?: return@filter false
                if (turned + past < minTurn || !outlineCorner(outline(), c.first, c.second, insetUm, minTurn)) return@filter false
            }
            // no other piece of the loop within a spacing
            val reach = Offset.offset(tip, sk, Offset.Join.ROUND)
            if (reach.isEmpty()) return@filter false
            val b = boxOf(reach)
            pieces.indices.count { i -> val a = boxes[i]
                a[0] <= b[2] && a[2] >= b[0] && a[1] <= b[3] && a[3] >= b[1] && Booleans.intersection(reach, pieces[i]).isNotEmpty() } <= 1
        }
        if (kept.isEmpty()) return mitred
        tipped()
        return Booleans.union(mitred, kept.flatten())
    }

    /**
     * The miter limit (Offset's: how far a corner may reach from its fit's, in offsets) that mitres a fit corner as sharp as
     * [cornerMinDeg]: 1 / sin(angle / 2); 60 deg is the offset's usual [Offset.MITER_LIMIT], 2.
     */
    private fun loopMiterLimit(cornerMinDeg: Double) = 1 / Math.sin(Math.toRadians(cornerMinDeg / 2))

    /** How far [p] turns at its point [i] (rad; a left turn positive). */
    private fun turnAt(p: Polygon, i: Int): Double {
        val n = p.size; val a = (i + n - 1) % n; val c = (i + 1) % n
        val e1x = (p.x(i) - p.x(a)).toDouble(); val e1y = (p.y(i) - p.y(a)).toDouble()
        val e2x = (p.x(c) - p.x(i)).toDouble(); val e2y = (p.y(c) - p.y(i)).toDouble()
        return Math.atan2(e1x * e2y - e1y * e2x, e1x * e2x + e1y * e2y)
    }

    /**
     * Whether the [outline] has the corner that [ring]'s point [i] turns at ([ring] a ring of the outline shrunk by
     * [insetUm], its material on the left): where that corner's two sides, moved back out by the inset, meet, the outline
     * turns by at least [minTurn] (rad) within the inset. Each side is read from the corner to its first point the inset
     * away (a blunted corner's short edges say little of its sides). At a corner of the outline its sides meet there; the
     * shrink of a band narrowing between two sides that never meet (a hole beside an edge) ends in a point as sharp, its
     * sides moved back out meeting on one side of the band or inside it, where the outline does not turn.
     */
    private fun outlineCorner(outline: List<Polygon>, ring: Polygon, i: Int, insetUm: Long, minTurn: Double): Boolean {
        val n = ring.size
        val cx = ring.x(i).toDouble(); val cy = ring.y(i).toDouble()
        /** The direction from the corner to the ring's first point the inset away, stepping by [step]. */
        fun side(step: Int): DoubleArray? {
            var k = i
            for (m in 1 until n) {
                k = ((k + step) % n + n) % n
                val dx = ring.x(k) - cx; val dy = ring.y(k) - cy; val l = Math.hypot(dx, dy)
                if (l >= insetUm) return doubleArrayOf(dx / l, dy / l)
            }
            return null
        }
        val back = side(-1) ?: return false
        val ahead = side(1) ?: return false
        // the sides along the ring: into the corner, out of it
        val d1x = -back[0]; val d1y = -back[1]; val d2x = ahead[0]; val d2y = ahead[1]
        val cross = d1x * d2y - d1y * d2x
        if (cross <= 1e-9) return false
        // each moved out by the inset, to its right, and where they meet
        val ax = cx + d1y * insetUm; val ay = cy - d1x * insetUm
        val bx = cx + d2y * insetUm; val by = cy - d2x * insetUm
        val t = ((bx - ax) * d2y - (by - ay) * d2x) / cross
        val qx = ax + t * d1x; val qy = ay + t * d1y
        var turned = 0.0
        for (p in outline) {
            val b = p.bounds()
            if (qx < b[0] - insetUm || qx > b[2] + insetUm || qy < b[1] - insetUm || qy > b[3] + insetUm) continue
            for (k in 0 until p.size) if (Math.hypot(p.x(k) - qx, p.y(k) - qy) <= insetUm) turned += turnAt(p, k)
        }
        return turned >= minTurn
    }

    /** A [surface] shrunk by [d], round. */
    private fun shrunk(surface: List<Polygon>, d: Long): List<Polygon> = Offset.offset(surface, -d, Offset.Join.ROUND)

    /**
     * An object's [layers] shrunk, each layer by each distance asked for once and kept: its parts' walls on a layer all read
     * the same one ([arachne]'s surfaceInset).
     */
    class Insets(private val layers: List<List<Polygon>>) {
        private val held = List(layers.size) { java.util.concurrent.ConcurrentHashMap<Long, List<Polygon>>() }
        fun at(i: Int, d: Long): List<Polygon> = held[i][d] ?: shrunk(layers[i], d).also { held[i][d] = it }
    }

    /**
     * An outer loop's [band] (mitred into the outline's corners, [grown]) as its bead lays it where a corner lies inside the
     * object, a part's tip closed in by another part: there the bead, round, stops short of the tip the band claims (in a
     * corner of angle a, by a bead of radius r, a pocket 2 r (1 / sin(a / 2) - 1) / (1 / sin(a / 2) + 1) across: 0.15 mm
     * for a 0.44 mm line at 60 deg, the usual bevel, 0.26 mm at 30 deg). Each piece the round band leaves of the mitred one
     * is read as the bead's where it keeps more than [edgeUm] from the object's surface, given shrunk by a distance as
     * [surfaceInset] (the tips at the surface are the outline's, open to the outside). [inset]: the loop's distance from the outline; [inside]: the loop's inner side.
     */
    private fun outerAsLaid(loop: List<Polygon>, band: List<Polygon>, inside: List<Polygon>, inset: Long, outline: List<Polygon>,
                            edgeUm: Long, surfaceInset: (Long) -> List<Polygon>): List<Polygon> {
        val round = Booleans.difference(Booleans.intersection(Offset.offset(loop, inset, Offset.Join.ROUND), outline), inside)
        val tips = Booleans.difference(band, round)
        if (tips.isEmpty()) return band
        val edge = Booleans.difference(outline, surfaceInset(edgeUm))
        val inner = plymeld.geom.Polygons.group(tips).filter { (o, _) -> edge.isEmpty() || Booleans.intersection(listOf(o), edge).isEmpty() }
        return if (inner.isEmpty()) band else Booleans.difference(band, inner.flatMap { (o, hs) -> listOf(o) + hs })
    }

    /**
     * A loop's fit [mitred] (the outline shrunk by [d], mitred, round past the miter limit) with the necks the mitre cut
     * joined again; [mitred] itself where it cut none. Where the outline turns in (a notch, a dent, a hole's pointed end)
     * a mitred shrink cuts deeper than [d] (to the miter point, up to [Offset.MITER_LIMIT] times [d] from the turn), and a
     * band narrowing past such a turn can be cut through where the exact shrink (round there: every point at least [d] from
     * the outline) keeps a neck: the fit falls into two pieces, or two holes' grown outlines meet. The loops grown from it
     * then end in points facing each other across the cut, or cross the cut twice, closer than a line, and lie over each
     * other there. Each piece of the exact shrink that the mitre leaves out and that meets the mitred fit along two
     * separate stretches (a neck between two stretches of it, not the lune in one corner) is added back. Only such necks:
     * elsewhere a loop keeps its mitred corners (rounded, an inner loop's concave corner would pull away from the sharp
     * corner of the loop outside it, and their beads overlap there).
     *
     * The two shrinks differ only at a turn into the area within the miter limit, inside the miter's kite (the turn, the
     * moved edges' ends and the miter point). The exact shrink is made only where such a neck may be ([mayCutNeck]: a
     * turn whose miter reaches more than [NECK_TOUCH_UM] past [d], with another edge of the outline near it and the mitred
     * fit within its reach; alone, the kite's lune meets the fit along the two moved edges through the corner, one
     * stretch). Where a lune meets the fit is read off its own edges (an edge lying along the fit's, within the two
     * shrinks' grid rounding), not by which piece of the exact shrink holds which mitred piece: the two share their moved
     * edges, and a mitred piece's points lie on the exact piece's boundary as often as inside it.
     */
    private fun necksJoined(outline: List<Polygon>, edges: Lazy<EdgeGrid>, mitred: List<Polygon>, d: Long): List<Polygon> {
        if (mitred.isEmpty()) return mitred
        val mitredEdges = lazy(LazyThreadSafetyMode.NONE) { outlineEdgeGrid(mitred, NECK_CELL_UM) }
        if (!mayCutNeck(outline, edges, mitredEdges, d)) return mitred
        val added = neckPieces(outline, mitred, mitredEdges, d)
        return if (added.isEmpty()) mitred else Booleans.union(mitred, added)
    }

    /** The pieces of the exact shrink of [outline] by [d] that join necks of [mitred] (necksJoined). */
    private fun neckPieces(outline: List<Polygon>, mitred: List<Polygon>, mitredEdges: Lazy<EdgeGrid>, d: Long): List<Polygon> {
        val lunes = Booleans.difference(Offset.offset(outline, -d, Offset.Join.ROUND), mitred)
        if (lunes.isEmpty()) return emptyList()
        /** The stretches along which [rings] meets the mitred fit: runs of edges lying along it (an edge's middle within the two shrinks' grid rounding of it), a ring along it all the way one. */
        fun stretches(rings: List<Polygon>): Int = rings.sumOf { q ->
            val n = q.size
            val along = BooleanArray(n) { e -> val f = (e + 1) % n; mitredEdges.value.within((q.x(e) + q.x(f)) / 2.0, (q.y(e) + q.y(f)) / 2.0, NECK_TOUCH_UM.toDouble()) }
            if (along.all { it }) 1 else (0 until n).count { along[it] && !along[(it + n - 1) % n] }
        }
        val added = ArrayList<Polygon>()
        for ((o, hs) in plymeld.geom.Polygons.group(lunes)) if (stretches(listOf(o) + hs) >= 2) { added += o; added += hs }
        return added
    }

    /**
     * Whether the mitred shrink of [outline] by [d] may have cut a neck the exact one keeps (necksJoined): a turn into the
     * area within the miter limit whose miter reaches more than [NECK_TOUCH_UM] past [d], whose lune (in the triangle of
     * the moved edges' ends and the miter point) another edge of the outline than the turn's own two comes within [d] of,
     * or another turn's kite overlaps, and with the mitred fit ([mitredEdges]) within the miter's reach of the turn. A turn
     * on a smooth curve is none: its neighbors' edges stay more than [d] from its lune, their kites behind their own moved
     * edges.
     */
    private fun mayCutNeck(outline: List<Polygon>, edges: Lazy<EdgeGrid>, mitredEdges: Lazy<EdgeGrid>, d: Long): Boolean {
        // the kites: each turn's corner, its moved edges' ends and its miter point (x, y of the four in turn), its own two
        // edges' numbers, and its miter's reach
        val kx = ArrayList<DoubleArray>(); val ky = ArrayList<DoubleArray>(); val own = ArrayList<IntArray>(); val reaches = ArrayList<Double>()
        var base = 0
        for (p in outline) {
            val n = p.size
            for (i in 0 until if (n >= 3) n else 0) {
                val a = (i + n - 1) % n; val c = (i + 1) % n
                val e1x = (p.x(i) - p.x(a)).toDouble(); val e1y = (p.y(i) - p.y(a)).toDouble()
                val e2x = (p.x(c) - p.x(i)).toDouble(); val e2y = (p.y(c) - p.y(i)).toDouble()
                val l1 = Math.hypot(e1x, e1y); val l2 = Math.hypot(e2x, e2y)
                // the area on the left of each edge (the offset's rule): a turn to the right turns into it
                if (l1 == 0.0 || l2 == 0.0 || e1x * e2y - e1y * e2x >= 0) continue
                val cosHalf = Math.sqrt(maxOf(0.0, (1 + (e1x * e2x + e1y * e2y) / (l1 * l2)) / 2))
                // past the miter limit both shrinks are round there
                if (cosHalf * Offset.MITER_LIMIT < 1.0) continue
                val reach = d / cosHalf
                if (reach - d <= NECK_TOUCH_UM) continue
                val x = p.x(i).toDouble(); val y = p.y(i).toDouble()
                val n1x = -e1y / l1; val n1y = e1x / l1; val n2x = -e2y / l2; val n2y = e2x / l2
                val bl = Math.hypot(n1x + n2x, n1y + n2y)
                kx += doubleArrayOf(x, x + d * n1x, x + (n1x + n2x) / bl * reach, x + d * n2x)
                ky += doubleArrayOf(y, y + d * n1y, y + (n1y + n2y) / bl * reach, y + d * n2y)
                own += intArrayOf(base + a, base + i); reaches += reach
            }
            base += n
        }
        if (kx.isEmpty()) return false
        // the kites by their boxes, in cells
        val cell = maxOf(1L, d)
        val cells = HashMap<Long, MutableList<Int>>()
        fun key(cx: Long, cy: Long) = (cx shl 32) xor (cy and 0xffffffffL)
        fun cellsOf(xs: DoubleArray, ys: DoubleArray, f: (Long) -> Unit) {
            for (cx in Math.floorDiv(Math.floor(xs.min()).toLong(), cell)..Math.floorDiv(Math.ceil(xs.max()).toLong(), cell))
                for (cy in Math.floorDiv(Math.floor(ys.min()).toLong(), cell)..Math.floorDiv(Math.ceil(ys.max()).toLong(), cell)) f(key(cx, cy))
        }
        for (k in kx.indices) cellsOf(kx[k], ky[k]) { cells.getOrPut(it) { ArrayList() }.add(k) }
        val dd = d.toDouble()
        for (k in kx.indices) {
            val xs = kx[k]; val ys = ky[k]
            // the lune lies in the triangle of the moved edges' ends and the miter point (the rest of the kite is within d
            // of the corner): another edge within d of it (the exact shrink's reach and a mitred edge's), or another kite
            // over it (a mitred corner's), may part the lune's meeting with the fit; else it meets it along the two moved
            // edges through the corner, one stretch
            val tx = doubleArrayOf(xs[1], xs[2], xs[3]); val ty = doubleArrayOf(ys[1], ys[2], ys[3])
            val o = own[k]
            val near = edges.value.any(tx.min() - dd, ty.min() - dd, tx.max() + dd, ty.max() + dd) { e, idx ->
                idx != o[0] && idx != o[1] && segPolyDistance(e[0].toDouble(), e[1].toDouble(), e[2].toDouble(), e[3].toDouble(), tx, ty) < dd } ||
                run { var hit = false
                    cellsOf(tx, ty) { c -> if (!hit) for (j in cells[c] ?: emptyList()) if (j != k && convexOverlap(kx[j], ky[j], tx, ty)) { hit = true; break } }
                    hit }
            // and the mitred fit within the reach: a lune meets it within the kite
            if (near && mitredEdges.value.within(xs[0], ys[0], reaches[k] + NECK_TOUCH_UM)) return true
        }
        return false
    }

    /** The distance from segment a-b to the convex polygon [px], [py] (0 where they meet). */
    private fun segPolyDistance(ax: Double, ay: Double, bx: Double, by: Double, px: DoubleArray, py: DoubleArray): Double {
        if (convexOverlap(doubleArrayOf(ax, bx), doubleArrayOf(ay, by), px, py)) return 0.0
        var best = Double.MAX_VALUE
        for (i in px.indices) {
            val j = (i + 1) % px.size
            best = minOf(best, pointSeg(ax, ay, px[i], py[i], px[j], py[j]), pointSeg(bx, by, px[i], py[i], px[j], py[j]),
                pointSeg(px[i], py[i], ax, ay, bx, by))
        }
        return best
    }

    private fun pointSeg(x: Double, y: Double, ax: Double, ay: Double, bx: Double, by: Double): Double {
        val dx = bx - ax; val dy = by - ay; val l2 = dx * dx + dy * dy
        val t = if (l2 == 0.0) 0.0 else (((x - ax) * dx + (y - ay) * dy) / l2).coerceIn(0.0, 1.0)
        return Math.hypot(x - (ax + t * dx), y - (ay + t * dy))
    }

    /** Whether two convex polygons (a segment is one of two points) overlap or touch: no edge's direction separates them. */
    private fun convexOverlap(ax: DoubleArray, ay: DoubleArray, bx: DoubleArray, by: DoubleArray): Boolean {
        fun separated(sx: DoubleArray, sy: DoubleArray): Boolean {
            for (i in sx.indices) {
                val j = (i + 1) % sx.size
                if (sx.size == 2 && i == 1) break
                val nx = -(sy[j] - sy[i]); val ny = sx[j] - sx[i]
                if (nx == 0.0 && ny == 0.0) continue
                var aMin = Double.MAX_VALUE; var aMax = -Double.MAX_VALUE; var bMin = Double.MAX_VALUE; var bMax = -Double.MAX_VALUE
                for (q in ax.indices) { val v = ax[q] * nx + ay[q] * ny; aMin = minOf(aMin, v); aMax = maxOf(aMax, v) }
                for (q in bx.indices) { val v = bx[q] * nx + by[q] * ny; bMin = minOf(bMin, v); bMax = maxOf(bMax, v) }
                if (aMax < bMin || bMax < aMin) return true
            }
            return false
        }
        return !separated(ax, ay) && !separated(bx, by)
    }

    /** [outline]'s edges (ax, ay, bx, by), numbered polygon after polygon (edge i of a polygon from its vertex i), in cells of [cellUm]. */
    private fun outlineEdgeGrid(outline: List<Polygon>, cellUm: Long): EdgeGrid {
        val es = ArrayList<LongArray>()
        for (p in outline) for (e in 0 until p.size) { val f = (e + 1) % p.size; es += longArrayOf(p.x(e), p.y(e), p.x(f), p.y(f)) }
        return EdgeGrid(es, maxOf(1L, cellUm))
    }

    /** How near (µm) an edge of the exact shrink lies to the mitred one to run along it: the two shrinks' grid rounding. */
    private const val NECK_TOUCH_UM = 3L
    /** The cells (µm) of the mitred fit's edges: a lookup structure's size, not a dimension of the print. */
    private const val NECK_CELL_UM = 500L

    /**
     * [c] with each open end that stops against the walls' beads ([covered]: their bands, out to bead contact) reaching into
     * them by [overlap] of its width past contact, toward the nearest point of the band: the end within [slackUm] (the
     * skeleton's sampling) of half its width from a band is one such. Where that nearest point lies beside the end and a band
     * lies within the same reach straight out from each side of it (a line laid between two walls, its sides on their bands;
     * not a line along the outline), the end reaches on along its own way into a band whose edge that
     * way crosses within the same reach, facing it (crossed within 60 deg of head on): a line between a face's outer wall
     * and a buried part's, meeting the inner wall that turns away from the face behind the part (stopped at bead contact,
     * its round end leaves a pocket 0.1 to 0.15 mm wide behind the outer wall, which [shareSlits] reads as a slit beside the
     * outer wall). Ends at the outline, and closed lines, stay as they are. [ahead]:
     * false, only the nearest point is read (a test's control).
     */
    private fun reachInto(c: CenterLine, covered: List<Polygon>, overlap: Double, slackUm: Long, ahead: Boolean = true): CenterLine {
        val n = c.xy.size / 2
        if (n < 2 || (c.xy[0] == c.xy[2 * n - 2] && c.xy[1] == c.xy[2 * n - 1])) return c
        fun target(k: Int): LongArray? {
            val ex = c.xy[2 * k].toDouble(); val ey = c.xy[2 * k + 1].toDouble(); val half = c.widths[k] / 2.0
            // the way the line runs out at this end
            val j = if (k == 0) 1 else n - 2
            val tx = ex - c.xy[2 * j]; val ty = ey - c.xy[2 * j + 1]; val tl = Math.hypot(tx, ty)
            if (tl == 0.0) return null
            val reach = half + slackUm
            var best = Double.MAX_VALUE; var bx = 0.0; var by = 0.0
            for (p in covered) for (e in 0 until p.size) {
                val ax = p.x(e).toDouble(); val ay = p.y(e).toDouble(); val qx = p.x((e + 1) % p.size).toDouble(); val qy = p.y((e + 1) % p.size).toDouble()
                if (maxOf(ax, qx) < ex - reach || minOf(ax, qx) > ex + reach || maxOf(ay, qy) < ey - reach || minOf(ay, qy) > ey + reach) continue
                val dx = qx - ax; val dy = qy - ay; val l2 = dx * dx + dy * dy
                val t = if (l2 == 0.0) 0.0 else (((ex - ax) * dx + (ey - ay) * dy) / l2).coerceIn(0.0, 1.0)
                val d = Math.hypot(ex - ax - t * dx, ey - ay - t * dy)
                if (d < best) { best = d; bx = ax + t * dx; by = ay + t * dy }
            }
            if (best > reach || best <= 0.0) return null
            // the band ahead of the end, not beside it (a line thinning out between two walls ends with them at its sides)
            if (((bx - ex) * tx + (by - ey) * ty) / (best * tl) >= END_AHEAD_COS) {
                val ext = best - half + overlap * c.widths[k]
                if (ext <= 0.0) return null
                return longArrayOf(Math.round(ex + (bx - ex) / best * ext), Math.round(ey + (by - ey) / best * ext))
            }
            if (!ahead) return null
            // the nearest band is beside the end: a line laid between two walls that runs on to meet a third across its way
            // (a narrow stretch between two loops ending where an inner loop turns away behind one of them). Read straight on
            // from the end: a band whose edge the line's own way crosses within reach, facing it (crossed within 60 deg of head
            // on: not a side wall the line runs along or that closes in on it at a slant), is the wall it ends against. Only a
            // line with a wall each side of its end (a band within reach straight out from each side): a line along the
            // outline, the outer line of a narrow tip, ends as it did
            val ux = tx / tl; val uy = ty / tl
            /** How far along (vx, vy) from the end the way first enters a band, crossing its edge within 60 deg of head on. */
            fun entering(vx: Double, vy: Double): Double {
                var first = Double.MAX_VALUE
                for (p in covered) for (e in 0 until p.size) {
                    val ax = p.x(e).toDouble(); val ay = p.y(e).toDouble(); val qx = p.x((e + 1) % p.size).toDouble(); val qy = p.y((e + 1) % p.size).toDouble()
                    if (maxOf(ax, qx) < ex - reach || minOf(ax, qx) > ex + reach || maxOf(ay, qy) < ey - reach || minOf(ay, qy) > ey + reach) continue
                    val dx = qx - ax; val dy = qy - ay; val el = Math.hypot(dx, dy)
                    if (el == 0.0) continue
                    // end + s v meets the edge a + r d: s = cross(a - end, d) / cross(v, d), r = cross(a - end, v) / cross(v, d);
                    // entering the band (its inside left of each edge: outer rings counter-clockwise, holes clockwise) only
                    val den = vx * dy - vy * dx
                    if (den >= 0.0 || -den / el < END_AHEAD_COS) continue
                    val s = ((ax - ex) * dy - (ay - ey) * dx) / den
                    val r = ((ax - ex) * vy - (ay - ey) * vx) / den
                    if (s > 0.0 && r in 0.0..1.0 && s < first) first = s
                }
                return first
            }
            if (entering(-uy, ux) > reach || entering(uy, -ux) > reach) return null
            val along = entering(ux, uy)
            if (along > reach) return null
            val ext = along - half + overlap * c.widths[k]
            if (ext <= 0.0) return null
            return longArrayOf(Math.round(ex + ux * ext), Math.round(ey + uy * ext))
        }
        val a = target(0); val b = target(n - 1)
        if (a == null && b == null) return c
        val xy = (a ?: LongArray(0)) + c.xy + (b ?: LongArray(0))
        val ws = (if (a != null) longArrayOf(c.widths[0]) else LongArray(0)) + c.widths + (if (b != null) longArrayOf(c.widths[n - 1]) else LongArray(0))
        fun added(p: LongArray?, k: Int) = if (p == null) 0.0 else Math.hypot((p[0] - c.xy[2 * k]).toDouble(), (p[1] - c.xy[2 * k + 1]).toDouble())
        return CenterLine(xy, ws, c.reachUm + added(a, 0) + added(b, n - 1), c.wall)
    }

    /**
     * [laid] with each inner loop widened where a slit too narrow for a line ([interiorMinUm], centerLines) is left between it
     * and another loop: two inner loops beside the slit share its width, each a quarter of it nearer the slit and half of it
     * wider (its other edge stays where it was), up to [maxBeadUm]; an inner loop whose line across the slit is an outer
     * wall takes the whole slit, half of it nearer and all of it wider. An outer wall is never widened or moved for a slit
     * ([outerFixed]; false, it shares one as an inner loop does, a test's control): it is the level-0 loop, the wall seen
     * from outside, round the outline's outer edge and round each hole alike, and keeps the width and place the walls gave
     * it along a face whatever lies behind it. What the inner lines cannot take stays a slit inside the part (between two
     * outer walls with no inner line, the whole slit); the pre-print check's hole rule judges it. The slit's width
     * at a point of a loop: the distance to the nearest other loop on that side, less the two loops' bands (half of each
     * one's spacing, [outerSpacingUm] for the outer loops, [innerSpacingUm] else): the leftover between them, which gets a
     * center line where it is at least [interiorMinUm] wide. A gap in a piece of [leftover] (what the loops' bands leave)
     * that holds some of the infill region is that region's corner, not a slit. A loop takes no more of a slit than its own
     * stretch facing it across the slit is away, measured straight (a lens-shaped loop's two sides converge toward its ends,
     * where the normal meets the other side at a slant). Read every [stepUm] along a loop's edges near another loop;
     * a loop unchanged anywhere (within [toleranceUm]) is the same polygon, with no widths. Along an edge, a loop keeps its
     * edge's start, each point beside a slit, the first point past one and the last point before one: it widens and moves
     * over one step where a slit begins and ends, and keeps its place and width elsewhere ([anchored]: false, no point is kept
     * before a slit, a test's control: a slit near the far end of a long edge widens and slants the loop along all of it).
     */
    private fun shareSlits(outline: List<Polygon>, laid: LayerWalls, leftover: List<Polygon>, outerWidthUm: Long, innerWidthUm: Long, outerSpacingUm: Long, innerSpacingUm: Long,
                           interiorMinUm: Long, maxBeadUm: Long, toleranceUm: Long, stepUm: Long, anchored: Boolean, outerFixed: Boolean,
                           skip: (Long, Long) -> Boolean): LayerWalls {
        val walls = laid.walls
        if (walls.isEmpty() || interiorMinUm <= toleranceUm) return laid
        // every loop's edges: (level, loop, edge) and the loop's arc length at the edge's start
        // (and the center lines' edges, level -1: a leftover with a line in it is the line's, no slit; [sp]: the band's width,
        // the line's spacing)
        class Edge(val k: Int, val li: Int, val e: Int, val ax: Long, val ay: Long, val bx: Long, val by: Long, val arc: Double, val sp: Double)
        val edges = ArrayList<Edge>(); val loopLen = HashMap<Long, Double>(); val loopBase = HashMap<Long, Int>()
        fun loopKey(k: Int, li: Int) = (k.toLong() shl 32) or li.toLong()
        fun width(k: Int) = if (k == 0) outerWidthUm else innerWidthUm
        fun spacingOf(k: Int) = if (k == 0) outerSpacingUm else innerSpacingUm
        for ((k, lv) in walls.withIndex()) for ((li, p) in lv.withIndex()) {
            loopBase[loopKey(k, li)] = edges.size
            var arc = 0.0
            val ws = laid.widthsOf(k, li)
            for (e in 0 until p.size) {
                val f = (e + 1) % p.size
                val sp = if (ws == null) spacingOf(k).toDouble() else (ws[e] + ws[f]) / 2.0 - (width(k) - spacingOf(k))
                edges += Edge(k, li, e, p.x(e), p.y(e), p.x(f), p.y(f), arc, sp)
                arc += Math.hypot((p.x(f) - p.x(e)).toDouble(), (p.y(f) - p.y(e)).toDouble())
            }
            loopLen[loopKey(k, li)] = arc
        }
        val flank = (innerWidthUm - innerSpacingUm).toDouble()
        for ((ci, c) in laid.center.withIndex()) for (e in 0 until c.xy.size / 2 - 1)
            edges += Edge(-1, ci, e, c.xy[2 * e], c.xy[2 * e + 1], c.xy[2 * e + 2], c.xy[2 * e + 3], 0.0, (c.widths[e] + c.widths[e + 1]) / 2.0 - flank)
        val reach = (maxOf(outerSpacingUm, innerSpacingUm, maxBeadUm) + interiorMinUm).toDouble()
        val cell = maxOf(reach.toLong(), 1L)
        val grid = HashMap<Long, MutableList<Int>>()
        fun gkey(cx: Long, cy: Long) = (cx shl 32) xor (cy and 0xffffffffL)
        for ((i, e) in edges.withIndex())
            for (cx in Math.floorDiv(minOf(e.ax, e.bx), cell)..Math.floorDiv(maxOf(e.ax, e.bx), cell))
                for (cy in Math.floorDiv(minOf(e.ay, e.by), cell)..Math.floorDiv(maxOf(e.ay, e.by), cell)) grid.getOrPut(gkey(cx, cy)) { ArrayList() }.add(i)
        fun inModel(x: Double, y: Double) = outline.count { plymeld.geom.Polygons.contains(it, Math.round(x), Math.round(y)) } % 2 == 1
        // the pieces of what the loops leave ([leftover]) that hold some of the infill region: a gap in one, between a loop and
        // a line in its corner, is the corner of the area the walls hand to infill, not a slit between walls (a loop widened
        // into it narrowed that area below what infill is handed, 0.80 to 0.79 mm, and left it bare inside the walls)
        val infillPieces by lazy {
            if (laid.inner.isEmpty()) emptyList() else {
                plymeld.geom.Polygons.group(leftover).filter { (o, hs) -> laid.inner.any { p -> p.isCcw() &&
                    (0 until p.size).any { v -> plymeld.geom.Polygons.contains(o, p.x(v), p.y(v)) && hs.none { h -> plymeld.geom.Polygons.contains(h, p.x(v), p.y(v)) } } } }
            }
        }
        fun inInfill(x: Double, y: Double): Boolean { val px = Math.round(x); val py = Math.round(y)
            return infillPieces.any { (o, hs) -> plymeld.geom.Polygons.contains(o, px, py) && hs.none { plymeld.geom.Polygons.contains(it, px, py) } } }
        val nearMemo = HashMap<List<Long>, Set<Int>>()
        fun nearCells(x0: Double, y0: Double, x1: Double, y1: Double): Set<Int> {
            val cx0 = Math.floorDiv((x0 - reach).toLong(), cell); val cx1 = Math.floorDiv((x1 + reach).toLong(), cell)
            val cy0 = Math.floorDiv((y0 - reach).toLong(), cell); val cy1 = Math.floorDiv((y1 + reach).toLong(), cell)
            // a range of cells read once (each point of a long edge reads the few cells round it)
            return nearMemo.getOrPut(listOf(cx0, cx1, cy0, cy1)) {
                val out = HashSet<Int>()
                for (cx in cx0..cx1) for (cy in cy0..cy1) grid[gkey(cx, cy)]?.let { out.addAll(it) }
                out
            }
        }
        /** Whether [o] is of loop ([k], [li]) within [gap] of arc length [arc] along it (or of center line [li] where [k] is -1). */
        fun ownNear(o: Edge, k: Int, li: Int, arc: Double, gap: Double): Boolean {
            if (o.k != k || o.li != li) return false
            if (k < 0) return true
            val len = loopLen.getValue(loopKey(k, li)); val lo = Math.hypot((o.bx - o.ax).toDouble(), (o.by - o.ay).toDouble())
            if (arc >= o.arc && arc <= o.arc + lo) return true
            val da = Math.abs(o.arc - arc).let { minOf(it, len - it) }
            val db = Math.abs(o.arc + lo - arc).let { minOf(it, len - it) }
            return minOf(da, db) < gap
        }
        val noBand = doubleArrayOf(Double.POSITIVE_INFINITY, -1.0)
        /** Where the ray from (px, py) along (dx, dy) first enters a band of [cand] not [skipped]: the distance and the edge. */
        fun firstBand(px: Double, py: Double, dx: Double, dy: Double, cand: Collection<Int>, skipped: (Edge) -> Boolean): DoubleArray {
            var best = Double.POSITIVE_INFINITY; var bi = -1
            for (i in cand) {
                val o = edges[i]
                if (skipped(o)) continue
                val t = Beads.rayCapsule(px, py, dx, dy, o.ax.toDouble(), o.ay.toDouble(), o.bx.toDouble(), o.by.toDouble(), o.sp / 2)
                if (t < best) { best = t; bi = i }
            }
            return if (bi < 0) noBand else doubleArrayOf(best, bi.toDouble())
        }
        /**
         * The slit [o]'s line sees toward (px, py): from the point of its center line nearest (hx, hy) (where a ray from
         * (px, py) entered its band), along its normal toward (px, py), to the first other band; less half its band.
         */
        fun backGap(o: Edge, hx: Double, hy: Double, px: Double, py: Double): Double {
            val ax = o.ax.toDouble(); val ay = o.ay.toDouble(); val dx = o.bx - ax; val dy = o.by - ay; val l2 = dx * dx + dy * dy
            if (l2 == 0.0) return 0.0
            val u = (((hx - ax) * dx + (hy - ay) * dy) / l2).coerceIn(0.0, 1.0)
            val qx = ax + u * dx; val qy = ay + u * dy; val l = Math.sqrt(l2)
            var nx = -dy / l; var ny = dx / l
            if (nx * (px - qx) + ny * (py - qy) < 0) { nx = -nx; ny = -ny }
            val arcQ = o.arc + u * l
            val gap = if (o.k < 0) 0.0 else 2.0 * width(o.k) + interiorMinUm
            val hit = firstBand(qx, qy, nx, ny, nearCells(qx, qy, qx, qy)) { e -> ownNear(e, o.k, o.li, arcQ, gap) }
            return hit[0] - o.sp / 2
        }
        val newWalls = walls.map { ArrayList(it) }
        val newWidths = walls.mapIndexed { k, lv -> ArrayList<LongArray?>(lv.indices.map { laid.widthsOf(k, it) }) }
        var changed = false
        for ((k, lv) in walls.withIndex()) for ((li, p) in lv.withIndex()) {
            if (laid.widthsOf(k, li) != null || skip(p.x(0), p.y(0))) continue      // laid by its width already, or a narrow island's
            if (outerFixed && k == 0) continue                                     // an outer wall keeps its width and place
            val w = width(k).toDouble(); val s = spacingOf(k).toDouble()
            // the loop's own edges farther along it than this count as another loop (its far side across a narrow middle)
            val ownGap = 2 * w + interiorMinUm
            val xs = ArrayList<Long>(); val ws = ArrayList<Long>()
            var any = false
            // the last point read and left out for having no slit (on the loop, at its own width): kept where a slit follows it
            var pendX = 0L; var pendY = 0L; var pend = false
            for (e in 0 until p.size) {
                val f = (e + 1) % p.size
                val ax = p.x(e).toDouble(); val ay = p.y(e).toDouble(); val bx = p.x(f).toDouble(); val by = p.y(f).toDouble()
                val el = Math.hypot(bx - ax, by - ay)
                val arc0 = edges[loopBase.getValue(loopKey(k, li)) + e].arc
                // the other edges near this one (within reach of its box; along a long edge, of each point read)
                val long = el > 2.0 * cell
                val near = if (long) emptySet() else nearCells(minOf(ax, bx), minOf(ay, by), maxOf(ax, bx), maxOf(ay, by))
                val steps = if (el == 0.0) 1 else maxOf(1, Math.ceil(el / stepUm).toInt())
                // the edge's normal, to its left (the way the loop runs)
                val nx = if (el == 0.0) 0.0 else -(by - ay) / el; val ny = if (el == 0.0) 0.0 else (bx - ax) / el
                for (q in 0 until steps) {
                    val t = q.toDouble() / steps
                    val px = ax + (bx - ax) * t; val py = ay + (by - ay) * t; val arc = arc0 + el * t
                    val cand = if (long) nearCells(px, py, px, py) else near
                    // each side, how far along the normal the first other band begins: the leftover from this band's edge to it
                    val left = if (el > 0) firstBand(px, py, nx, ny, cand) { o -> ownNear(o, k, li, arc, ownGap) } else noBand
                    val right = if (el > 0) firstBand(px, py, -nx, -ny, cand) { o -> ownNear(o, k, li, arc, ownGap) } else noBand
                    // the slit each side, and the share of it this line takes (half of it, or all of it beside an outer wall;
                    // the line wider by its take, and half its take nearer, its other edge in place): only where the
                    // line across sees it too (along its own normal back to this band: a loop's sharp inner corner and the next
                    // loop's round turn leave a void only the first sees, there by any loops' corners, no slit), the narrower
                    // of the two; only in the model (between two islands' outer loops the gap is outside it)
                    fun slit(hit: DoubleArray, sx: Double): Double {
                        val g = hit[0] - s / 2
                        if (!(g > toleranceUm && g < interiorMinUm)) return 0.0
                        if (!inModel(px + sx * (s / 2 + g / 2) * nx, py + sx * (s / 2 + g / 2) * ny)) return 0.0
                        if (inInfill(px + sx * (s / 2 + g / 2) * nx, py + sx * (s / 2 + g / 2) * ny)) return 0.0
                        val o = edges[hit[1].toInt()]
                        val back = backGap(o, px + sx * hit[0] * nx, py + sx * hit[0] * ny, px, py)
                        if (back <= toleranceUm) return 0.0
                        // the loop's own other side, measured straight: where its two sides converge (toward a lens's tip) the
                        // part of it nearer than the slit is within [ownGap] of this point along the loop, which the rays pass
                        // over; a bead widened by the slit seen along the normal there reached over that side
                        var d = Double.POSITIVE_INFINITY
                        for (i in cand) { val e = edges[i]
                            if (e.k != k || e.li != li || ownNear(e, k, li, arc, w)) continue
                            val ax = e.ax.toDouble(); val ay = e.ay.toDouble(); val ex = e.bx - ax; val ey = e.by - ay; val l2 = ex * ex + ey * ey
                            // only a stretch facing this one (its side turned more than a right angle from this edge's)
                            if (-ey * nx + ex * ny >= 0) continue
                            val u = if (l2 == 0.0) 0.0 else (((px - ax) * ex + (py - ay) * ey) / l2).coerceIn(0.0, 1.0)
                            val qx = ax + u * ex - px; val qy = ay + u * ey - py
                            if (qx * sx * nx + qy * sx * ny <= 0) continue
                            d = minOf(d, Math.hypot(qx, qy) - e.sp / 2 - s / 2)
                        }
                        val share = minOf(g, back, d)
                        if (share <= toleranceUm) return 0.0
                        // what this line takes of it: half, the line across taking the other half; the whole where the line
                        // across is an outer wall, which keeps its width and place ([outerFixed])
                        return if (outerFixed && o.k == 0) share else share / 2
                    }
                    val gl = slit(left, 1.0); val gr = slit(right, -1.0)
                    val mx = px + nx * (gl - gr) / 2; val my = py + ny * (gl - gr) / 2
                    val nw = minOf(w + gl + gr, maxBeadUm.toDouble())
                    if (gl > 0 || gr > 0) any = true
                    // an edge with no slit keeps its own vertex only; and where a slit begins along it, the last point read
                    // before it, so the line widens and moves over one step at the slit, not along the whole stretch from the
                    // edge's start (else a loop beside a slit at the far end of a long edge is laid wider and slanting over all of it)
                    if (q > 0 && gl == 0.0 && gr == 0.0 && (ws.lastOrNull() ?: 0L) == width(k)) { pendX = Math.round(px); pendY = Math.round(py); pend = true; continue }
                    if (anchored && pend && (gl > 0 || gr > 0)) { xs.add(pendX); xs.add(pendY); ws.add(width(k)) }
                    pend = false
                    xs.add(Math.round(mx)); xs.add(Math.round(my)); ws.add(Math.round(nw))
                }
            }
            if (!any) continue
            // (and the last edge's point before the loop's first, where that has a slit)
            if (anchored && pend && ws[0] != width(k)) { xs.add(pendX); xs.add(pendY); ws.add(width(k)) }
            // simplified to the tolerance as any line, as a closed path (first point repeated)
            val c = simplified(CenterLine((xs + listOf(xs[0], xs[1])).toLongArray(), (ws + listOf(ws[0])).toLongArray()), toleranceUm)
            val m = c.xy.size / 2 - 1
            if (m < 3) continue
            newWalls[k][li] = Polygon(c.xy.copyOf(2 * m))
            val cw = c.widths.copyOf(m)
            newWidths[k][li] = if (cw.all { Math.abs(it - width(k)) <= toleranceUm }) null else cw
            changed = true
        }
        if (!changed) return laid
        return LayerWalls(newWalls, laid.inner, laid.center, newWidths)
    }

    /**
     * Whether a center line ([xy], its width per vertex [widths]) runs along the outline [outline]: more than half its
     * vertices within half their bead and [EDGE_TOL_UM] of an outline edge, i.e. the bead's side IS the part's outer
     * surface there (no outer loop beside it). Such a line is the outer wall where it runs.
     */
    fun alongOutline(xy: LongArray, widths: LongArray?, outline: List<Polygon>): Boolean {
        val n = xy.size / 2
        if (n == 0 || outline.isEmpty()) return false
        var minX = Long.MAX_VALUE; var minY = Long.MAX_VALUE; var maxX = Long.MIN_VALUE; var maxY = Long.MIN_VALUE
        for (k in 0 until n) { minX = minOf(minX, xy[2 * k]); maxX = maxOf(maxX, xy[2 * k]); minY = minOf(minY, xy[2 * k + 1]); maxY = maxOf(maxY, xy[2 * k + 1]) }
        val reachMax = (widths?.max() ?: 0L) / 2 + EDGE_TOL_UM + 1
        // the outline's edges near the line only
        val edges = ArrayList<LongArray>()
        for (p in outline) for (e in 0 until p.size) {
            val ax = p.x(e); val ay = p.y(e); val bx = p.x((e + 1) % p.size); val by = p.y((e + 1) % p.size)
            if (maxOf(ax, bx) < minX - reachMax || minOf(ax, bx) > maxX + reachMax || maxOf(ay, by) < minY - reachMax || minOf(ay, by) > maxY + reachMax) continue
            edges += longArrayOf(ax, ay, bx, by)
        }
        if (edges.isEmpty()) return false
        var near = 0
        for (k in 0 until n) {
            val px = xy[2 * k].toDouble(); val py = xy[2 * k + 1].toDouble()
            val reach = (widths?.get(k) ?: 0L) / 2.0 + EDGE_TOL_UM
            if (edges.any { e -> pointSegUm(px, py, e) <= reach }) near++
        }
        return near * 2 > n
    }
    /**
     * A center line's end stops against a wall's bead "ahead" of it when the nearest point of the bead's band lies within
     * 60 deg of the way the line runs out (cos 60 deg): the skeleton's last step at a pruned fork can lean that far; or, where
     * the nearest point lies beside it, when the line's way crosses the band's edge within 60 deg of head on. A geometric
     * threshold, plymeld's choice, not a print value.
     */
    private const val END_AHEAD_COS = 0.5

    /**
     * A narrow island's beads ([isl]: its outer polygon and its holes), or none where they lay it worse than the walls
     * [laid] there by IslandCheck's measures (coverage first): a list of one entry, the beads, or empty (keep the walls).
     * A function of the island and the parameters alone (the walls of one island do not reach another), so [narrowCache]
     * may hold it.
     */
    private fun narrowBeads(isl: List<Polygon>, laid: LayerWalls, params: Beads.Params, outerWidthUm: Long, innerWidthUm: Long,
                            flank: Double, floorUm: Double, toleranceUm: Long): List<List<CenterLine>> {
        val o = isl[0]; val hs = isl.drop(1)
        fun mine(x: Long, y: Long) = plymeld.geom.Polygons.contains(o, x, y) && hs.none { plymeld.geom.Polygons.contains(it, x, y) }
        // simplified to the tolerance as laid, and measured so (the construction's points lie a few microns apart)
        val beads = Beads.lay(isl, params).map { simplified(it, toleranceUm) }
        val mb = IslandCheck.measure(isl, beads.map { IslandCheck.Line(it.xy, DoubleArray(it.widths.size) { k -> it.widths[k].toDouble() }, false) }, emptyList(), flank, floorUm, toleranceUm.toDouble())
        // beads within the limits on their own need no comparison with the walls (the walls are then measured only to judge
        // beads that are not)
        if (mb.wideUm2 == 0.0 && mb.widestUm <= NARROW_WIDEST_UM + mb.cellUm && mb.outsideUm <= NARROW_OUTSIDE_UM + mb.cellUm &&
            mb.doubledUm2 <= NARROW_DOUBLED_SLACK_UM2) return listOf(beads)
        val oldLines = ArrayList<IslandCheck.Line>()
        for ((k, level) in laid.walls.withIndex()) for ((li, p) in level.withIndex()) if (mine(p.x(0), p.y(0))) {
            val ws = laid.widthsOf(k, li)
            oldLines += IslandCheck.Line(p.xy, DoubleArray(p.size) { (ws?.get(it) ?: if (k == 0) outerWidthUm else innerWidthUm).toDouble() }, true)
        }
        for (c in laid.center) { val m = c.xy.size / 4 * 2; if (mine(c.xy[m], c.xy[m + 1])) oldLines += IslandCheck.Line(c.xy, DoubleArray(c.widths.size) { c.widths[it].toDouble() }, false) }
        val oldCovered = laid.inner.filter { mine(it.x(0), it.y(0)) }
        val mo = IslandCheck.measure(isl, oldLines, oldCovered, flank, floorUm, toleranceUm.toDouble())
        val ok = mb.wideUm2 <= mo.wideUm2 + NARROW_WIDE_SLACK_UM2 && mb.widestUm <= maxOf(mo.widestUm, NARROW_WIDEST_UM) + mb.cellUm &&
            mb.outsideUm <= maxOf(mo.outsideUm, NARROW_OUTSIDE_UM) + mb.cellUm &&
            (mb.doubledUm2 <= mo.doubledUm2 + NARROW_DOUBLED_SLACK_UM2 || (mo.wideUm2 - mb.wideUm2 > NARROW_HOLE_UM2 && mb.doubledUm2 <= NARROW_DOUBLED_MAX_UM2))
        return if (ok) listOf(beads) else emptyList()
    }

    /**
     * Where a short line of [thin] is kept though its area is no wider than [keepWiderUm] (centerLines' wideAt): where a disc
     * wider than that fits in the thin area joined with [bareBeside], the ground other filaments' walls leave bare across
     * the boundary between parts, near that ground (within [keepWiderUm] of it: the disc spans the boundary). Grown by
     * [sampleUm], a line's points read that far apart. The two sides, each cut on its own, meet along the boundary within
     * the slicing tolerance ([toleranceUm]), closed across it here. Empty where none fits, or nothing is bare beside.
     */
    internal fun wideBeside(thin: List<Polygon>, bareBeside: List<Polygon>, keepWiderUm: Long, toleranceUm: Long, sampleUm: Long): List<Polygon> {
        if (thin.isEmpty() || bareBeside.isEmpty()) return emptyList()
        val beside = Booleans.intersection(Offset.offset(bareBeside, maxOf(1L, toleranceUm), Offset.Join.ROUND), Offset.offset(thin, keepWiderUm, Offset.Join.ROUND))
        if (beside.isEmpty()) return emptyList()
        val half = keepWiderUm / 2 + 1
        val open = Offset.offset(Offset.offset(Booleans.union(thin, beside), -half, Offset.Join.ROUND), half, Offset.Join.ROUND)
        if (open.isEmpty()) return emptyList()
        val across = Booleans.intersection(open, Offset.offset(bareBeside, keepWiderUm, Offset.Join.ROUND))
        return if (across.isEmpty()) across else Offset.offset(across, sampleUm, Offset.Join.ROUND)
    }

    /**
     * The ground of [area] within [near] that [lw]'s lines leave bare, as their beads lay it: the loops' beads ([outerWidthUm]
     * the outer one's, [innerWidthUm] the others', or their own widths where they vary) round at their turns, the center
     * lines' beads, and the infill region with the reach of its lines into its corners (a line's width past it, as the
     * thin areas leave the slivers there to it). The ground another filament's thin areas judge a pocket with
     * (Walls.arachne's bareBeside). Each bead is read [toleranceUm] (the slicing tolerance) wider a side, the outline known no
     * closer: the hairline between a bead and the outline is no ground left bare.
     */
    fun bare(area: List<Polygon>, lw: LayerWalls, outerWidthUm: Long, innerWidthUm: Long, near: List<Polygon>, toleranceUm: Long): List<Polygon> {
        if (area.isEmpty() || near.isEmpty()) return emptyList()
        // the layer's polygons cut to [near]'s box first (the infill region to that box and the reach below), so the Booleans
        // below work on the few corners [near] is round, not on the whole layer
        val nb = near.map { it.bounds() }.reduce { a, q -> longArrayOf(minOf(a[0], q[0]), minOf(a[1], q[1]), maxOf(a[2], q[2]), maxOf(a[3], q[3])) }
        val inArea = clipToBox(area, nb)
        var res = if (inArea.isEmpty()) inArea else Booleans.intersection(inArea, near)
        if (res.isEmpty()) return res
        val ground = res
        // the infill region near the ground (grown from where it is cut, it stays a line clear of it), with its lines' reach
        val reach = 2 * innerWidthUm
        val innerBox = clipToBox(lw.inner, longArrayOf(nb[0] - reach, nb[1] - reach, nb[2] + reach, nb[3] + reach))
        val innerNear = if (innerBox.isEmpty()) innerBox else Booleans.intersection(innerBox, Offset.offset(ground, reach, Offset.Join.ROUND))
        if (innerNear.isNotEmpty()) res = Booleans.difference(res, Offset.offset(innerNear, innerWidthUm, Offset.Join.ROUND))
        // the beads near the ground taken off it a few dozen pieces at a time (the ground left shrinks as they go): a quad along
        // each segment, and a disc where the quads alone fall short of the bead by more than the discs' own sag: at a line's
        // ends, where the width steps, and at a corner turning enough to open a notch between the quads (a finely divided
        // curve turns little at each point, and its quads meet within the sag). Every piece is counter-clockwise, so the
        // difference reads them together by the nonzero rule, with no union of them first.
        val cut = BeadCut(res, maxOf(1L, toleranceUm), BARE_BATCH)
        for ((k, lv) in lw.walls.withIndex()) for ((li, p) in lv.withIndex()) {
            val ws = lw.widthsOf(k, li); val w = if (k == 0) outerWidthUm else innerWidthUm
            val q = p.bounds(); val r = (if (ws == null) w else ws.max()) / 2 + toleranceUm
            if (p.size < 2 || !cut.near(q[0], q[1], q[2], q[3], r)) continue
            cut.chain(p.size, true, p::x, p::y) { s -> (if (ws == null) w else maxOf(ws[s], ws[(s + 1) % p.size])) / 2 + toleranceUm }
        }
        for (c in lw.center) if (c.xy.size >= 4)
            cut.chain(c.xy.size / 2, false, { c.xy[2 * it] }, { c.xy[2 * it + 1] }) { s -> maxOf(c.widths[s], c.widths[s + 1]) / 2 + toleranceUm }
        return cut.rest()
    }

    /**
     * Ground with lines' beads taken off it, [batch] pieces at a time ([chain], then [rest]). [sag]: how far a disc's
     * polygon may fall short of its circle (µm). [all]: the ground [ground] is some whole pieces of, the others being of no
     * interest: the beads are taken off in the pieces' batches they would be with all of it, so what is left of [ground] is, to
     * the vertex, what would be with all of it.
     */
    internal class BeadCut(ground: List<Polygon>, private val sag: Long, private val batch: Int, all: List<Polygon> = ground,
                           /**
                            * True: a bead clear of the ground is left out, though its piece's box takes it in ([GroundGrid]): much quicker
                            * round a ring, and what is left is the same but for a unit or two of rounding (a bead far off moves the
                            * rounded corners of one it crosses).
                            */
                           private val quick: Boolean = false) {
        private var res = ground
        // each piece's own box: the ground may lie round a few corners spread over the layer, and their joint box would take
        // in every bead of it
        private val boxes = ground.filter { it.isCcw() }.map { it.bounds() }
        private val allBoxes = if (all === ground) boxes else all.filter { it.isCcw() }.map { it.bounds() }
        private val beads = ArrayList<Polygon>()
        private var batched = 0
        private fun cut() { if (beads.isNotEmpty() && res.isNotEmpty()) res = Booleans.difference(res, beads); beads.clear(); batched = 0 }
        private fun near(x0: Long, y0: Long, x1: Long, y1: Long, r: Long, boxes: List<LongArray>): Boolean { val lx = minOf(x0, x1) - r; val hx = maxOf(x0, x1) + r; val ly = minOf(y0, y1) - r; val hy = maxOf(y0, y1) + r
            return boxes.any { q -> !(hx < q[0] || lx > q[2] || hy < q[1] || ly > q[3]) } }
        fun near(x0: Long, y0: Long, x1: Long, y1: Long, r: Long) = near(x0, y0, x1, y1, r, boxes)
        /** Whether a bead there counts in its batch, and whether it is taken off [ground]. */
        private fun counts(x0: Long, y0: Long, x1: Long, y1: Long, r: Long) = near(x0, y0, x1, y1, r, allBoxes)
        private fun taken(x0: Long, y0: Long, x1: Long, y1: Long, r: Long) = (allBoxes === boxes || near(x0, y0, x1, y1, r, boxes)) && (precise == null || precise!!.meets(x0, y0, x1, y1, r))
        private val precise by lazy { if (!quick || ground.isEmpty()) null else GroundGrid(ground) }
        /** One line's beads: [n] points, closed or open, segment s from point s to the next with half-width [rOf] (s). */
        fun chain(n: Int, closed: Boolean, x: (Int) -> Long, y: (Int) -> Long, rOf: (Int) -> Long) {
            eachBead(n, closed, sag, x, y, rOf, { x0, y0, x1, y1, r -> if (res.isEmpty()) return; if (!counts(x0, y0, x1, y1, r)) 0 else if (taken(x0, y0, x1, y1, r)) 2 else 1 }) {
                if (it != null) beads += it
                if (++batched >= batch) cut()
            }
        }
        /** The ground the lines so far leave. */
        fun rest(): List<Polygon> { cut(); return res }
    }

    /**
     * The polygons one line's beads are made of: [n] points, closed or open, segment s from point s to the next with half-width
     * [rOf] (s): each segment's, then a disc wherever two leave a notch between them deeper than [sag]. [wanted]: asked of each by
     * its axis's two ends and its half-width, 0 to pass it over, 1 to be told of it only (null to [take]), 2 to be given it.
     */
    internal inline fun eachBead(n: Int, closed: Boolean, sag: Long, x: (Int) -> Long, y: (Int) -> Long, rOf: (Int) -> Long, wanted: (Long, Long, Long, Long, Long) -> Int, take: (Polygon?) -> Unit) {
        val segs = if (closed) n else n - 1
        for (s in 0 until segs) {
            val t = (s + 1) % n; val r = rOf(s)
            val ax = x(s); val ay = y(s); val bx = x(t); val by = y(t)
            val want = wanted(ax, ay, bx, by, r)
            if (want == 0) continue
            val dx = (bx - ax).toDouble(); val dy = (by - ay).toDouble(); val l = Math.hypot(dx, dy)
            if (l < 1.0) continue
            val ox = Math.round(-dy / l * r); val oy = Math.round(dx / l * r)
            take(if (want == 1) null else Polygon(longArrayOf(ax + ox, ay + oy, ax - ox, ay - oy, bx - ox, by - oy, bx + ox, by + oy)))
        }
        for (k in 0 until n) {
            val inS = if (k > 0) k - 1 else if (closed) n - 1 else -1
            val outS = if (k < segs) k else -1
            val r = maxOf(if (inS >= 0) rOf(inS) else 0L, if (outS >= 0) rOf(outS) else 0L)
            val want = wanted(x(k), y(k), x(k), y(k), r)
            if (want == 0) continue
            val joint = inS < 0 || outS < 0 || Math.abs(rOf(inS) - rOf(outS)) > sag || run {
                val p = if (k > 0) k - 1 else n - 1; val q = (k + 1) % n
                val ux = (x(k) - x(p)).toDouble(); val uy = (y(k) - y(p)).toDouble(); val vx = (x(q) - x(k)).toDouble(); val vy = (y(q) - y(k)).toDouble()
                val lu = Math.hypot(ux, uy); val lv = Math.hypot(vx, vy)
                // the notch between two quads turning by t is r (1 - cos t/2) deep
                lu < 1.0 || lv < 1.0 || r * (1 - Math.sqrt(((1 + (ux * vx + uy * vy) / (lu * lv)) / 2).coerceIn(0.0, 1.0))) > sag
            }
            if (joint) take(if (want == 1) null else Offset.disc(x(k), y(k), r, sag))
        }
    }

    /** How many bead pieces [bare] takes off the ground at a time: a lookup's batch, not a dimension of the print. */
    private const val BARE_BATCH = 96

    /**
     * [polys] (outlines and holes, each keeping its turn) cut to the box [b] (x0, y0, x1, y1), each ring on its own against
     * each side of the box in turn: a polygon wholly outside is dropped, one wholly inside kept as it is. The rings cut stay
     * nested as they were (the box is convex), with edges along its sides; a ring cut to nothing is dropped.
     */
    internal fun clipToBox(polys: List<Polygon>, b: LongArray): List<Polygon> {
        val out = ArrayList<Polygon>()
        for (p in polys) {
            val q = p.bounds()
            if (q[2] < b[0] || q[0] > b[2] || q[3] < b[1] || q[1] > b[3]) continue
            if (q[0] >= b[0] && q[2] <= b[2] && q[1] >= b[1] && q[3] <= b[3]) { out += p; continue }
            var xs = DoubleArray(p.size) { p.x(it).toDouble() }; var ys = DoubleArray(p.size) { p.y(it).toDouble() }
            // side k: 0 x >= minX, 1 x <= maxX, 2 y >= minY, 3 y <= maxY ([b] is minX, minY, maxX, maxY)
            for (k in 0 until 4) {
                if (xs.isEmpty()) break
                val lim = b[when (k) { 0 -> 0; 1 -> 2; 2 -> 1; else -> 3 }].toDouble()
                fun inside(x: Double, y: Double) = when (k) { 0 -> x >= lim; 1 -> x <= lim; 2 -> y >= lim; else -> y <= lim }
                val nx = ArrayList<Double>(); val ny = ArrayList<Double>()
                for (i in xs.indices) {
                    val j = (i + 1) % xs.size
                    val ai = inside(xs[i], ys[i]); val aj = inside(xs[j], ys[j])
                    if (ai) { nx += xs[i]; ny += ys[i] }
                    if (ai != aj) {
                        val t = if (k < 2) (lim - xs[i]) / (xs[j] - xs[i]) else (lim - ys[i]) / (ys[j] - ys[i])
                        nx += xs[i] + t * (xs[j] - xs[i]); ny += ys[i] + t * (ys[j] - ys[i])
                    }
                }
                xs = nx.toDoubleArray(); ys = ny.toDoubleArray()
            }
            if (xs.size < 3) continue
            val c = Polygon(LongArray(2 * xs.size) { if (it % 2 == 0) Math.round(xs[it / 2]) else Math.round(ys[it / 2]) })
            if (c.signedArea2() != 0L) out += c
        }
        return out
    }

    /**
     * Whether [own] (ground a group's walls leave bare) and [theirs] (what other filaments' walls leave bare beside it, closed
     * across the boundary between parts by [toleranceUm]) together hold a spot wider than [keepWiderUm] that neither holds
     * alone, more than the tolerance across: a pocket narrower alone that is part of a wider hole ([bareBeside]'s case).
     */
    internal fun joinsWider(own: List<Polygon>, theirs: List<Polygon>, keepWiderUm: Long, toleranceUm: Long): Boolean {
        if (own.isEmpty() || theirs.isEmpty()) return false
        val beside = Offset.offset(theirs, maxOf(1L, toleranceUm), Offset.Join.ROUND)
        val half = keepWiderUm / 2 + 1
        fun opened(p: List<Polygon>) = if (p.isEmpty()) p else Offset.offset(Offset.offset(p, -half, Offset.Join.ROUND), half, Offset.Join.ROUND)
        val joined = opened(Booleans.union(own, beside))
        if (joined.isEmpty()) return false
        val alone = opened(own) + opened(beside)
        val more = if (alone.isEmpty()) joined else Booleans.difference(joined, Booleans.unionPositive(alone))
        return more.isNotEmpty() && Offset.offset(more, -maxOf(1L, toleranceUm), Offset.Join.ROUND).isNotEmpty()
    }

    /** A thin piece's points (each polygon's), compared by content: centerLines' piece cache key. */
    class PieceKey(private val xys: List<LongArray>) {
        private val hash = xys.fold(1) { h, a -> 31 * h + a.contentHashCode() }
        override fun hashCode() = hash
        override fun equals(other: Any?) = other is PieceKey && other.hash == hash && other.xys.size == xys.size && xys.indices.all { other.xys[it].contentEquals(xys[it]) }
    }

    /** A narrow island's outline (each polygon's points) and the parameters its decision reads: [narrowCache]'s key. */
    private class NarrowKey(val polys: List<LongArray>, val sig: LongArray) {
        private val hash = polys.fold(sig.contentHashCode()) { h, p -> 31 * h + p.contentHashCode() }
        override fun hashCode() = hash
        override fun equals(other: Any?) = other is NarrowKey && other.hash == hash && other.sig.contentEquals(sig) &&
            other.polys.size == polys.size && polys.indices.all { other.polys[it].contentEquals(polys[it]) }
    }
    /**
     * Narrow islands decided, by shape: an extruded shape repeats its outline exactly on layer after layer, and is decided
     * once. At most [NARROW_CACHE_ENTRIES], emptied when full (memory). A pure function's results: the output is the same
     * with it or without it.
     */
    private val narrowCache = java.util.concurrent.ConcurrentHashMap<NarrowKey, List<List<CenterLine>>>()
    /** plymeld's choice (memory: an island's beads are a few kilobytes). */
    private const val NARROW_CACHE_ENTRIES = 4096

    /*
     * A narrow island's beads replace its walls only where they are no worse by IslandCheck (plymeld's choices, geometric
     * allowances, not print values): uncovered area wider than the floor no more than 0.002 mm² over the walls'; the widest
     * uncovered spot no wider than the walls' or 0.105 mm (what bead ends and corners leave), the larger; plastic no farther
     * outside than the walls' or 0.09 mm (the narrowest line in the narrowest place laid, (0.3 - 0.15) / 2, and the
     * tolerance); plastic laid twice no more than 0.06 mm² over the walls' (a new line's round start where the count rises,
     * about 0.02 to 0.04 mm² each, two to an island), or, where the walls leave a hole wider than the floor of at least
     * 0.01 mm² that the beads close, no more than 0.2 mm² in all (coverage first). Beads that leave nothing wider than the
     * floor bare, no spot wider than 0.105 mm, nothing farther outside than 0.09 mm and no more than 0.06 mm² laid twice are
     * taken without measuring the walls (each limit read a grid cell loose).
     */
    private const val NARROW_HOLE_UM2 = 10_000.0
    private const val NARROW_DOUBLED_MAX_UM2 = 200_000.0
    private const val NARROW_WIDE_SLACK_UM2 = 2_000.0
    internal const val NARROW_WIDEST_UM = 105.0
    private const val NARROW_OUTSIDE_UM = 90.0
    private const val NARROW_DOUBLED_SLACK_UM2 = 60_000.0

    /** Segments (ax, ay, bx, by, µm) bucketed in square cells of [cellUm], for "is any within this distance of a point". */
    private class EdgeGrid(private val edges: List<LongArray>, private val cellUm: Long) {
        private val cells = HashMap<Long, MutableList<Int>>()
        private fun key(cx: Long, cy: Long) = (cx shl 32) xor (cy and 0xffffffffL)
        init {
            // each edge in the cells it passes through: column by column, the rows its stretch in the column spans (a long
            // slanted edge is not entered in every cell of its box)
            for ((i, e) in edges.withIndex()) {
                val x0 = minOf(e[0], e[2]); val x1 = maxOf(e[0], e[2])
                val dx = (e[2] - e[0]).toDouble(); val dy = (e[3] - e[1]).toDouble()
                fun yAt(x: Long) = if (dx == 0.0) e[1].toDouble() else e[1] + (x - e[0]) * dy / dx
                for (cx in Math.floorDiv(x0, cellUm)..Math.floorDiv(x1, cellUm)) {
                    val xa = maxOf(x0, cx * cellUm); val xb = minOf(x1, cx * cellUm + cellUm)
                    val ya = if (dx == 0.0) minOf(e[1], e[3]).toDouble() else minOf(yAt(xa), yAt(xb))
                    val yb = if (dx == 0.0) maxOf(e[1], e[3]).toDouble() else maxOf(yAt(xa), yAt(xb))
                    for (cy in Math.floorDiv(Math.floor(ya).toLong(), cellUm)..Math.floorDiv(Math.ceil(yb).toLong(), cellUm))
                        cells.getOrPut(key(cx, cy)) { ArrayList() }.add(i)
                }
            }
        }
        /** Whether [test] holds for an edge (its points, its number) in a cell the box x0..x1, y0..y1 meets. */
        fun any(x0: Double, y0: Double, x1: Double, y1: Double, test: (LongArray, Int) -> Boolean): Boolean {
            for (i in Math.floorDiv(Math.floor(x0).toLong(), cellUm)..Math.floorDiv(Math.ceil(x1).toLong(), cellUm))
                for (j in Math.floorDiv(Math.floor(y0).toLong(), cellUm)..Math.floorDiv(Math.ceil(y1).toLong(), cellUm))
                    for (k in cells[key(i, j)] ?: continue) if (test(edges[k], k)) return true
            return false
        }
        fun within(x: Double, y: Double, d: Double): Boolean {
            val r = Math.ceil(d / cellUm).toLong()
            val cx = Math.floorDiv(Math.floor(x).toLong(), cellUm); val cy = Math.floorDiv(Math.floor(y).toLong(), cellUm)
            for (i in cx - r..cx + r) for (j in cy - r..cy + r) for (k in cells[key(i, j)] ?: continue) if (pointSegUm(x, y, edges[k]) <= d) return true
            return false
        }
    }
    /** How much farther than half its bead a center line may be from the outline and still run along it (µm): rounding. plymeld's choice. */
    const val EDGE_TOL_UM = 50L
    private fun pointSegUm(px: Double, py: Double, e: LongArray): Double {
        val ax = e[0].toDouble(); val ay = e[1].toDouble(); val dx = e[2] - ax; val dy = e[3] - ay; val l2 = dx * dx + dy * dy
        val t = if (l2 == 0.0) 0.0 else (((px - ax) * dx + (py - ay) * dy) / l2).coerceIn(0.0, 1.0)
        return Math.hypot(px - (ax + t * dx), py - (ay + t * dy))
    }

    /**
     * Sampling of the skeleton: half the smallest feature, so that two samples at least
     * min_feature apart are never neighbors along one side of the outline. At a step EQUAL to
     * min_feature, neighboring samples pass the skeleton's noise filter and every sampling hair
     * becomes a path (a model's inner walls turn into tens of thousands of paths under 1 mm). Floor: a geometric
     * resolution (µm), well under a line width.
     */
    private const val MIN_SAMPLE_UM = 25L
    /** The step a line's width is sampled at along it, by the narrowest place a line is laid in ([MIN_SAMPLE_UM]). */
    internal fun sampleUm(minFeatureUm: Long): Long = maxOf(MIN_SAMPLE_UM, minFeatureUm / 2)

    /**
     * Center lines of thin areas: the skeleton chained into one polyline per branch, with the line
     * width at each vertex (the local thickness, clamped to [minBeadUm, maxWidthUm]). Dead-end
     * branches shorter than their own width are dropped: they are the forks into a thin area's
     * corners, where a line would only add a start and a stop.
     */
    fun centerLines(thin: List<Polygon>, minBeadUm: Long, minFeatureUm: Long, maxWidthUm: Long, minLengthFactor: Double, transitionUm: Long,
                    /** The layer's outline: a short line along it is the outer surface, kept (empty: no such exception). */ outline: List<Polygon> = emptyList(),
                    /**
                     * The thinnest area between walls (away from [outline]) that gets a line: there the narrowest line, wider than
                     * the area, overlaps the walls on both sides. 0: [minFeatureUm], as at the surface.
                     */
                    interiorMinUm: Long = 0L,
                    /**
                     * A short line is kept where its area is wider than this somewhere (a spot that wide left bare is a hole,
                     * not a corner void: the pre-print check refuses it); [Long.MAX_VALUE]: no such exception.
                     */
                    keepWiderUm: Long = Long.MAX_VALUE,
                    /** How far past bead contact a line springing from another reaches into it, a fraction of its width (giveWay). */
                    endOverlap: Double = 0.0,
                    /** The object's surface where [outline] is one part of several (Walls.arachne); null: [outline]. */ surface: List<Polygon>? = null,
                    /**
                     * Each thin piece's lines by its points, for calls with the same other arguments (Walls.arachne's second
                     * build): a piece's lines are a function of the piece and those arguments alone. Null: none kept.
                     */
                    pieceCache: MutableMap<PieceKey, PieceLines>? = null,
                    /**
                     * False: a junction's ends join pair after pair, the straightest first, whatever branch a pair leaves
                     * behind (joinEnds; a test's control).
                     */
                    onePairAtJunction: Boolean = true,
                    /**
                     * False: a small area keeps the two longest of the forks a round of pruning cuts, though one may be a short
                     * trunk whose own forks went in an earlier round, laid out and back (a test's control).
                     */
                    trunksGo: Boolean = true,
                    /**
                     * Where a short line is kept as wider than [keepWiderUm] though its area is not, with the ground beside it
                     * that other filaments' walls leave bare ([wideBeside]): one pocket across the boundary between parts.
                     */
                    wideAt: List<Polygon> = emptyList(),
                    /**
                     * Two ends are joined across a gap only where the run between them stays inside this ground (what a layer's
                     * lines leave bare, [thin] its wide enough spots: FillGaps); null: wherever [outline] lets them.
                     */
                    within: List<Polygon>? = null,
                    /** True: every pair of ends read again before each join, all lines together (joinEnds; a test's control). */
                    joinedAfresh: Boolean = false): List<CenterLine> {
        // one triangulation per connected thin piece: one for a whole layer's thin areas can run out of
        // memory on a large model's layer
        val lines = plymeld.geom.Polygons.group(thin).map { (o, hs) -> val piece = listOf(o) + hs
            fun lay(): PieceLines {
                fun of(trunks: Boolean) = centerLinesOfPiece(piece, minBeadUm, minFeatureUm, maxWidthUm, minLengthFactor, transitionUm, outline,
                    maxOf(minFeatureUm, interiorMinUm), keepWiderUm, surface, trunks, wideAt)
                val (laid, stubbed) = of(trunksGo)
                return PieceLines(laid, if (stubbed && trunksGo) of(false).first else null)
            }
            if (pieceCache == null) lay() else pieceCache.getOrPut(PieceKey(piece.map { it.xy })) { lay() } }
        // two ends are not joined across a place the model is narrower than min_feature: the walls lay no line there
        val outlineGrid by lazy { EdgeGrid(outline.flatMap { p -> (0 until p.size).map { e -> longArrayOf(p.x(e), p.y(e), p.x((e + 1) % p.size), p.y((e + 1) % p.size)) } }, maxOf(maxWidthUm, 4 * minFeatureUm)) }
        val bare = within?.let { plymeld.geom.Polygons.group(it).map { (o, hs) -> Triple(o, hs, o.bounds()) } }
        fun laidOf(ls: List<CenterLine>): List<CenterLine> {
            val joined = joinEnds(ls, transitionUm, sampleUm(minFeatureUm), endOverlap, keepWiderUm, minBeadUm, onePairAtJunction, joinedAfresh) { ax, ay, bx, by -> (outline.isEmpty() ||
                (0..8).none { k -> outlineGrid.within(ax + (bx - ax) * k / 8.0, ay + (by - ay) * k / 8.0, minFeatureUm / 2.0) }) &&
                // (the two ends themselves lie on their lines)
                (bare == null || (1..7).all { k -> val x = Math.round(ax + (bx - ax) * k / 8.0); val y = Math.round(ay + (by - ay) * k / 8.0)
                    bare.any { (o, hs, b) -> x >= b[0] && x <= b[2] && y >= b[1] && y <= b[3] && plymeld.geom.Polygons.contains(o, x, y) && hs.none { plymeld.geom.Polygons.contains(it, x, y) } } }) }
            return giveWay(joined, endOverlap, sampleUm(minFeatureUm))
        }
        val laid = laidOf(lines.flatMap { it.laid })
        // where pruning left a small area's trunk out, each line keeps the line it would have been joined as with it (what
        // the rule for a dot beside another part reads: CenterLine.withStubs)
        if (lines.all { it.asJoined == null }) return laid
        return withStubs(laid, laidOf(lines.flatMap { it.asJoined ?: it.laid }))
    }

    /**
     * A thin piece's lines as laid ([laid]), and as they would be with the short forks pruning left out at a small area's
     * junction kept ([asJoined]; null where it left out none): centerLines' piece cache value.
     */
    class PieceLines(val laid: List<CenterLine>, val asJoined: List<CenterLine>?)

    /**
     * [laid] each with the line it was joined as with its stubs ([CenterLine.withStubs]): of the lines [asJoined] (the same
     * area's lines with every stub kept), the one sharing the most points with it, where it is not one of them as it is.
     * A line that shares no point with any keeps none.
     */
    internal fun withStubs(laid: List<CenterLine>, asJoined: List<CenterLine>): List<CenterLine> {
        fun key(c: CenterLine, k: Int) = (c.xy[2 * k] shl 32) xor (c.xy[2 * k + 1] and 0xffffffffL)
        val linesAt = HashMap<Long, MutableList<Int>>()
        for ((i, c) in asJoined.withIndex()) for (k in 0 until c.xy.size / 2) linesAt.getOrPut(key(c, k)) { ArrayList() }.add(i)
        return laid.map { c ->
            if (asJoined.any { it.xy.contentEquals(c.xy) && it.widths.contentEquals(c.widths) }) return@map c
            val shared = IntArray(asJoined.size)
            for (k in 0 until c.xy.size / 2) linesAt[key(c, k)]?.distinct()?.forEach { shared[it]++ }
            val best = shared.indices.maxByOrNull { shared[it] }
            if (best == null || shared[best] == 0) c else CenterLine(c.xy, c.widths, c.reachUm, c.wall, asJoined[best])
        }
    }

    /**
     * [f] made to [c] and to the line it was joined as with its stubs ([CenterLine.withStubs]) alike: a change made to a
     * line after its stubs were left out is made to that line too, so what reads it reads it as it would be laid.
     */
    internal inline fun carried(c: CenterLine, f: (CenterLine) -> CenterLine): CenterLine {
        val r = f(c); val t = c.withStubs?.let { f(it) }
        return if (r.withStubs === t) r else CenterLine(r.xy, r.widths, r.reachUm, r.wall, t)
    }

    /**
     * Each open line's end that springs from another line (lies on its center line, within [slackUm]: a third branch of a
     * junction the other two run through) cut back to where its bead reaches into the other's by [overlap] of its width past
     * contact, as an end against a wall's bead does (reachInto); laid from the junction, the two lines laid the same plastic
     * twice across the other's width. A line within that reach of the other throughout is dropped. Ends are cut one at a
     * time against the lines as they then are, so two ends on one point are not both cut back.
     */
    private fun giveWay(lines: List<CenterLine>, overlap: Double, slackUm: Long): List<CenterLine> {
        if (lines.size < 2) return lines
        val out = lines.toMutableList<CenterLine?>()
        fun box(c: CenterLine): LongArray {
            var x0 = Long.MAX_VALUE; var y0 = Long.MAX_VALUE; var x1 = Long.MIN_VALUE; var y1 = Long.MIN_VALUE
            for (k in 0 until c.xy.size / 2) { x0 = minOf(x0, c.xy[2 * k]); x1 = maxOf(x1, c.xy[2 * k]); y0 = minOf(y0, c.xy[2 * k + 1]); y1 = maxOf(y1, c.xy[2 * k + 1]) }
            return longArrayOf(x0, y0, x1, y1)
        }
        val boxes = out.map { box(it!!) }.toMutableList()
        fun nearest(c: CenterLine, px: Double, py: Double) = nearestOn(c, px, py)
        fun isClosed(c: CenterLine): Boolean { val n = c.xy.size / 2; return n >= 2 && c.xy[0] == c.xy[2 * n - 2] && c.xy[1] == c.xy[2 * n - 1] }
        for (i in out.indices) for (last in listOf(false, true)) {
            val c = out[i] ?: continue
            val n = c.xy.size / 2
            if (n < 2 || isClosed(c)) continue
            fun at(k: Int) = if (last) n - 1 - k else k
            val px = c.xy[2 * at(0)].toDouble(); val py = c.xy[2 * at(0) + 1].toDouble()
            // the line it springs from: another line's center line within the slack of this end
            var from = -1; var fromHalf = 0.0; var fromD = Double.MAX_VALUE
            for (j in out.indices) {
                if (j == i) continue
                val o = out[j] ?: continue; val b = boxes[j]
                if (px < b[0] - slackUm || px > b[2] + slackUm || py < b[1] - slackUm || py > b[3] + slackUm) continue
                val (d, h) = nearest(o, px, py).let { it[0] to it[1] }
                if (d <= slackUm && d < fromD) { from = j; fromHalf = h; fromD = d }
            }
            if (from < 0) continue
            val o = out[from]!!
            // walk in from the end to where this line's bead reaches no further into the other's than the overlap allows
            fun need(k: Int, d: Double, h: Double) = d >= h + c.widths[at(k)] / 2.0 - overlap * c.widths[at(k)]
            var cut = -1; var cx = 0.0; var cy = 0.0; var cw = 0.0
            var prevX = px; var prevY = py
            for (k in 1 until n) {
                val qx = c.xy[2 * at(k)].toDouble(); val qy = c.xy[2 * at(k) + 1].toDouble()
                val nq = nearest(o, qx, qy)
                if (!need(k, nq[0], nq[1])) { prevX = qx; prevY = qy; continue }
                // the crossing within the step from k - 1 to k, by halving
                var lo = 0.0; var hi = 1.0
                val w0 = c.widths[at(k - 1)].toDouble(); val w1 = c.widths[at(k)].toDouble()
                repeat(20) {
                    val t = (lo + hi) / 2; val x = prevX + (qx - prevX) * t; val y = prevY + (qy - prevY) * t; val w = w0 + (w1 - w0) * t
                    val nm = nearest(o, x, y)
                    if (nm[0] >= nm[1] + w / 2 - overlap * w) hi = t else lo = t
                }
                cut = k; cx = prevX + (qx - prevX) * hi; cy = prevY + (qy - prevY) * hi; cw = w0 + (w1 - w0) * hi
                break
            }
            if (cut < 0) { out[i] = null; continue }
            // the line from the cut on (in its own direction)
            val keep = (cut until n).map { at(it) }.let { if (last) it.reversed() else it }
            val xs = ArrayList<Long>(); val ws = ArrayList<Long>()
            fun add(x: Long, y: Long, w: Long) { xs.add(x); xs.add(y); ws.add(w) }
            if (!last) add(Math.round(cx), Math.round(cy), Math.round(cw))
            for (k in keep) add(c.xy[2 * k], c.xy[2 * k + 1], c.widths[k])
            if (last) add(Math.round(cx), Math.round(cy), Math.round(cw))
            val cutLine = CenterLine(xs.toLongArray(), ws.toLongArray(), c.reachUm, c.wall)
            out[i] = cutLine; boxes[i] = box(cutLine)
        }
        return out.filterNotNull()
    }

    /**
     * [loop] (a level's loops as filled polygons, each center line a boundary) with each island of it that comes within
     * [sk] of a larger one cut back from it: its parts within [sk] of the larger island taken out. Two pieces of a level's
     * fit region apart by less than two of its spacings (a pinch between two notches, narrower than the loop needs) grow
     * loops whose turns face each other closer than a line apart and lie over each other; cut back, the smaller loop turns
     * against the larger one's bead, the two touching with the usual overlap of neighboring beads.
     */
    private fun apart(loop: List<Polygon>, sk: Long): List<Polygon> {
        val islands = plymeld.geom.Polygons.group(loop)
        if (islands.size < 2) return loop
        val order = islands.sortedByDescending { (o, hs) -> Math.abs(o.signedAreaMm2()) - hs.sumOf { Math.abs(it.signedAreaMm2()) } }
        val boxes = order.map { it.first.bounds() }
        val out = ArrayList<List<Polygon>>(order.size)
        var cut = false
        for ((j, isl) in order.withIndex()) {
            var cur = listOf(isl.first) + isl.second
            val b = boxes[j]
            val near = (0 until j).filter { i -> val a = boxes[i]
                a[0] - sk <= b[2] && a[2] + sk >= b[0] && a[1] - sk <= b[3] && a[3] + sk >= b[1] }
            if (near.isNotEmpty()) {
                val cutter = Offset.offset(near.flatMap { out[it] }, sk, Offset.Join.ROUND)
                val left = Booleans.difference(cur, cutter)
                if (Math.abs(left.sumOf { it.signedAreaMm2() } - cur.sumOf { it.signedAreaMm2() }) > 1e-9) { cur = left; cut = true }
            }
            out.add(cur)
        }
        return if (cut) out.flatten() else loop
    }

    /** The nearest point of [c]'s center line to (px, py): its distance and the line's half width there. */
    private fun nearestOn(c: CenterLine, px: Double, py: Double): DoubleArray {
        var best = Double.MAX_VALUE; var half = 0.0
        for (m in 0 until c.xy.size / 2 - 1) {
            val ax = c.xy[2 * m].toDouble(); val ay = c.xy[2 * m + 1].toDouble(); val dx = c.xy[2 * m + 2] - ax; val dy = c.xy[2 * m + 3] - ay
            val l2 = dx * dx + dy * dy; val t = if (l2 == 0.0) 0.0 else (((px - ax) * dx + (py - ay) * dy) / l2).coerceIn(0.0, 1.0)
            val d = Math.hypot(px - ax - t * dx, py - ay - t * dy)
            if (d < best) { best = d; half = (c.widths[m] + t * (c.widths[m + 1] - c.widths[m])) / 2 }
        }
        return doubleArrayOf(best, half)
    }

    /**
     * [c0] with every vertex dropped that both of its bead EDGES can spare, so neither edge moves more
     * than [tolUm] (the `resolution` setting): each move is extended as far as every vertex it spans
     * stays within [tolUm] of its chord AND within 2 x [tolUm] of the ONE width the move is extruded
     * at (the writer's mean of its ends). Greedy, not Douglas-Peucker: on a width taper the vertex
     * farthest from a move's mean width is always the one next to an end, so splitting at the worst
     * vertex would peel the taper off 25 um at a time (Benchy hull, z 12). Letting the width taper within
     * a move would merge tapers into single moves and widen the shell's gaps. The skeleton is
     * sampled every few tens of microns, and a constant-width line laid as sampled is 50 um segments with
     * 1-7 um slivers between them - thousands of moves a second for the motion planner, for nothing.
     * Before that, runs of vertices closer together than [tolUm] are made one ([merged]): where the
     * width steps between them, the width rule alone would keep every one.
     */
    /**
     * [c] with each run of neighboring vertices lying within [tolUm] of one another made one vertex: a move shorter than
     * the slicing tolerance says nothing about where the line runs (the outline it was built from is known no closer), and
     * the printer is sent a move of a few microns for nothing. The vertex lies halfway between the run's first and last,
     * or on a closed line's first (and last) vertex where the run holds it (it keeps its place: where the line starts and
     * ends, and where a seam may have been chosen), so no vertex moves as far as [tolUm]. An open line's end and the run
     * beside it are left as they are (where open lines meet, which ends join reads the way each runs out at its end,
     * joinEnds; moving them turned a junction's choice and laid two lines over each other). The merged vertex's width is the one
     * that keeps the plastic of the moves on either side (each move is extruded at the mean of its ends' widths), within the
     * run's widths. Such runs are what a line built from an outline's samples makes: a narrow island's loop takes a point
     * on each rib of a sample (Beads), the ribs of one sample a few microns apart, each point with its own node's width, so
     * the width steps between them and no simplification by width could drop one.
     */
    internal fun merged(c: CenterLine, tolUm: Long): CenterLine {
        val n = c.xy.size / 2
        if (n <= 2 || tolUm <= 0) return c
        val tol2 = tolUm.toDouble() * tolUm
        fun d2(a: Int, b: Int): Double { val dx = (c.xy[2 * a] - c.xy[2 * b]).toDouble(); val dy = (c.xy[2 * a + 1] - c.xy[2 * b + 1]).toDouble(); return dx * dx + dy * dy }
        val closed = c.xy[0] == c.xy[2 * n - 2] && c.xy[1] == c.xy[2 * n - 1]
        if ((0 until n - 1).none { d2(it, it + 1) < tol2 }) return c
        val ox = ArrayList<Double>(n); val oy = ArrayList<Double>(n); val ow = ArrayList<Double>(n)
        fun x(i: Int) = c.xy[2 * i].toDouble()
        fun y(i: Int) = c.xy[2 * i + 1].toDouble()
        fun w(i: Int) = c.widths[i].toDouble()
        fun add(px: Double, py: Double, pw: Double) { ox.add(px); oy.add(py); ow.add(pw) }
        var i = 0
        while (i < n) {
            // the run from i: vertices each within the tolerance of every other in it
            var j = i
            while (j + 1 <= n - 1 && (i..j).all { d2(it, j + 1) < tol2 }) j++
            // an open line's end keeps the vertices beside it: where open lines meet, which ends join reads the way each runs
            // out at its end (joinEnds)
            if (j == i || (i == 0 && j == n - 1) || (!closed && (i == 0 || j == n - 1))) { for (q in i..j) add(x(q), y(q), w(q)); i = j + 1; continue }
            // the vertex keeps the place of a closed line's first (and last) vertex; else it lies halfway between the run's ends
            val fixed = when { i == 0 -> 0; j == n - 1 -> n - 1; else -> -1 }
            val mx = if (fixed >= 0) x(fixed) else (x(i) + x(j)) / 2; val my = if (fixed >= 0) y(fixed) else (y(i) + y(j)) / 2
            // the plastic of the moves from the vertex before the run to the vertex after it, kept
            var plastic = 0.0; var before = 0.0; var after = 0.0; var zw = 0.0; var kw = 0.0
            for (q in i until j) plastic += Math.hypot(x(q + 1) - x(q), y(q + 1) - y(q)) * (w(q) + w(q + 1)) / 2
            if (ox.isNotEmpty()) {
                val zx = ox.last(); val zy = oy.last(); zw = ow.last()
                plastic += Math.hypot(x(i) - zx, y(i) - zy) * (zw + w(i)) / 2; before = Math.hypot(mx - zx, my - zy)
            }
            if (j < n - 1) {
                val k = j + 1; kw = w(k)
                plastic += Math.hypot(x(k) - x(j), y(k) - y(j)) * (w(j) + kw) / 2; after = Math.hypot(x(k) - mx, y(k) - my)
            }
            var lo = Double.MAX_VALUE; var hi = -Double.MAX_VALUE
            for (q in i..j) { lo = minOf(lo, w(q)); hi = maxOf(hi, w(q)) }
            val mw = if (before + after > 0) ((2 * plastic - before * zw - after * kw) / (before + after)).coerceIn(lo, hi) else (lo + hi) / 2
            add(mx, my, mw)
            i = j + 1
        }
        return CenterLine(LongArray(2 * ox.size) { if (it % 2 == 0) Math.round(ox[it / 2]) else Math.round(oy[it / 2]) },
            LongArray(ow.size) { Math.round(ow[it]) }, c.reachUm, c.wall)
    }

    /**
     * [simplified]'s quick test of a point against a move: a move no longer than about a metre (its squared length below
     * this, µm²), so the products of µm offsets it reads are exact in doubles.
     */
    private const val EXACT_LEN2 = 1.099511627776e12   // 2^40
    /**
     * [simplified]'s quick test settles a point only where its squared distance from the move is this share or more away
     * from the tolerance's square: the distance as computed in full is good to about 1e-10 of it there (a numerical
     * margin, not a print value).
     */
    private const val DIST_MARGIN = 1e-6

    fun simplified(c0: CenterLine, tolUm: Long, /** false: no [merged] first (a test's control) */ merge: Boolean = true): CenterLine =
        carried(c0) { simplifiedOne(it, tolUm, merge) }

    private fun simplifiedOne(c0: CenterLine, tolUm: Long, merge: Boolean): CenterLine {
        if (c0.xy.size / 2 <= 2 || tolUm <= 0) return c0
        val c = if (merge) merged(c0, tolUm) else c0
        val n = c.xy.size / 2
        if (n <= 2) return c
        // Half the tolerance: the outline this line was derived from is already simplified to [tolUm],
        // and the full [tolUm] again opened cracks at bead contact (Benchy z 24 bow: shell gap volume
        // 0.165 -> 0.231 mm3).
        val tol = tolUm / 2.0
        // the widest and narrowest width from a to the b being tried, kept as b grows: every width of a..b lies within 2 tol
        // of the move's (the mean of its ends') exactly where these two do
        var wLo = 0L; var wHi = 0L
        fun fits(a: Int, b: Int): Boolean {
            val ax = c.xy[2 * a].toDouble(); val ay = c.xy[2 * a + 1].toDouble()
            val dx = c.xy[2 * b] - ax; val dy = c.xy[2 * b + 1] - ay
            val len2 = dx * dx + dy * dy
            val mean = (c.widths[a] + c.widths[b]) / 2.0
            if (Math.abs(wHi - mean) > 2 * tol || Math.abs(wLo - mean) > 2 * tol) return false
            // the points between, the newest first (where a move stops fitting, it is usually the newest that leaves it). The
            // point's offsets, cross and dot products are whole numbers of µm, exact in doubles: where the point projects inside
            // the move and its distance from it is clearly within or beyond the tolerance (by far more than the rounding of the
            // distance as computed below), that settles it; else the distance is computed as always
            val lim = tol * tol * len2
            val exact = len2 > 0 && len2 < EXACT_LEN2
            for (k in b - 1 downTo a + 1) {
                val px = c.xy[2 * k] - ax; val py = c.xy[2 * k + 1] - ay
                if (exact) {
                    val dot = px * dx + py * dy
                    if (dot > 0 && dot < len2) {
                        val cross = px * dy - py * dx; val c2 = cross * cross
                        if (c2 < lim * (1 - DIST_MARGIN)) continue
                        if (c2 > lim * (1 + DIST_MARGIN)) return false
                    }
                }
                val t = if (len2 > 0) ((px * dx + py * dy) / len2).coerceIn(0.0, 1.0) else 0.0
                val ex = px - t * dx; val ey = py - t * dy
                if (ex * ex + ey * ey > tol * tol) return false
            }
            return true
        }
        val idx = IntArray(n); var ni = 1
        var a = 0
        while (a < n - 1) {
            var b = a + 1
            wLo = minOf(c.widths[a], c.widths[b]); wHi = maxOf(c.widths[a], c.widths[b])
            while (b + 1 < n) {
                val w = c.widths[b + 1]
                if (w < wLo) wLo = w; if (w > wHi) wHi = w
                if (!fits(a, b + 1)) break
                b++
            }
            idx[ni++] = b; a = b
        }
        return CenterLine(LongArray(2 * ni) { c.xy[2 * idx[it / 2] + it % 2] }, LongArray(ni) { c.widths[idx[it]] }, c.reachUm, c.wall)
    }

    /**
     * Joins open center lines whose ends lie within [joinUm] of each other, closest pair first, into
     * one path through the gap (the joining segment takes the widths of the ends it links). A thin
     * area pinched to nothing splits into pieces, each with its own line; Arachne keeps a bead
     * continuous through such transitions (wall_transition_length), so plymeld does too, but only where the gap may be
     * crossed ([crossable]: not past the model's surface closer than half of min_feature, a neck no line is laid in).
     *
     * Where three or more ends lie on one point (a junction of the skeleton), one pair is joined: the straightest of the
     * pairs that leave no other branch there lost. A branch is lost where giveWay would drop it (every point of it within
     * [overlap] of its width past bead contact with the joined pair's beads) though, where it is wider than the narrowest
     * line ([minBeadUm]), its bead reaches out past theirs by more than [keepWiderUm] (left bare, that is a hole inside the
     * walls): a pocket at the end of a short branch, such as a neck into a band beside the junction, or a short stub of a
     * crossing. A branch into a corner narrows to the narrowest line at its end, and what it leaves is a corner void, as
     * where its fork was pruned. The ends left at the point spring from the joined line and join nothing (giveWay cuts them
     * back): two pairs joined at a crossing laid two lines over each other across the junction's whole width.
     */
    private fun joinEnds(lines: List<CenterLine>, joinUm: Long, slackUm: Long, overlap: Double, keepWiderUm: Long, minBeadUm: Long, onePair: Boolean, afresh: Boolean,
                         crossable: (Double, Double, Double, Double) -> Boolean): List<CenterLine> {
        val open = lines.indices.filter { val l = lines[it]; val n = l.xy.size / 2; !(l.xy[0] == l.xy[2 * n - 2] && l.xy[1] == l.xy[2 * n - 1]) }
        // The lines in groups none of which reaches another: a join, and what forbids one, looks no further from a line's end than
        // the gap crossed and the slack past it. Each group keeps its own best pair, sought again only where it was joined; the best of
        // all the groups' is joined first, so the joins and their order are those of all the lines together
        val isOpen = BooleanArray(lines.size); for (i in open) isOpen[i] = true
        val groups = (if (afresh) listOf(lines.indices.toList()) else near(lines, joinUm + slackUm)).filter { g -> g.any { isOpen[it] } }
            .map { g -> JoinGroup(g.filter { isOpen[it] }, g.filter { !isOpen[it] }.map { lines[it] }, lines, joinUm, slackUm, overlap, keepWiderUm, minBeadUm, onePair, afresh, crossable) }
        var next = lines.size
        val queue = java.util.PriorityQueue(groups.filter { it.seek() })
        while (queue.isNotEmpty()) { val g = queue.poll(); g.join(next++); if (g.seek()) queue += g }
        val closed = lines.indices.filter { !isOpen[it] }.map { lines[it] }
        return closed + groups.flatMap { g -> g.open.indices.map { g.order[it] to g.open[it] } }.sortedBy { it.first }.map { it.second }
    }

    /** [lines]' places in groups, each in order: two whose boxes lie within [reachUm] of each other, x and y each, are in one. */
    private fun near(lines: List<CenterLine>, reachUm: Long): List<List<Int>> {
        val boxes = lines.map { boxOf(it) }
        val up = IntArray(lines.size) { it }
        fun root(i: Int): Int { var r = i; while (up[r] != r) { up[r] = up[up[r]]; r = up[r] }; return r }
        val byX = lines.indices.sortedBy { boxes[it][0] }
        for (a in byX.indices) { val p = boxes[byX[a]]
            for (b in a + 1 until byX.size) { val q = boxes[byX[b]]
                if (q[0] > p[2] + reachUm) break
                if (q[1] <= p[3] + reachUm && q[3] >= p[1] - reachUm) up[root(byX[b])] = root(byX[a]) } }
        return lines.indices.groupBy { root(it) }.values.toList()
    }

    /** The box round a line's points (minX, minY, maxX, maxY). */
    private fun boxOf(m: CenterLine): LongArray {
        var x0 = Long.MAX_VALUE; var y0 = Long.MAX_VALUE; var x1 = Long.MIN_VALUE; var y1 = Long.MIN_VALUE
        for (k in 0 until m.xy.size / 2) { x0 = minOf(x0, m.xy[2 * k]); x1 = maxOf(x1, m.xy[2 * k]); y0 = minOf(y0, m.xy[2 * k + 1]); y1 = maxOf(y1, m.xy[2 * k + 1]) }
        return longArrayOf(x0, y0, x1, y1)
    }

    /**
     * Some of [joinEnds]' lines, none near any of the others: the [open] ones, in the order they stand in among all the lines
     * ([order]), and the [closed]. In a queue, the one whose best pair is joined first, of all the groups, comes first.
     */
    private class JoinGroup(at: List<Int>, val closed: List<CenterLine>, lines: List<CenterLine>, joinUm: Long, slackUm: Long, private val overlap: Double,
                            private val keepWiderUm: Long, private val minBeadUm: Long, private val onePair: Boolean, private val afresh: Boolean,
                            private val crossable: (Double, Double, Double, Double) -> Boolean) : Comparable<JoinGroup> {
        val order = at.toMutableList(); val open = at.map { lines[it] }.toMutableList()
        /** The best pair found ([seek]) and its score. */
        private var best = Double.MAX_VALUE; private var next: Pair? = null
        override fun compareTo(other: JoinGroup): Int = compareValuesBy(this, other, { it.best }, { it.next!!.ai }, { it.next!!.bi })

        private fun end(l: CenterLine, last: Boolean): LongArray { val k = if (last) l.xy.size / 2 - 1 else 0; return longArrayOf(l.xy[2 * k], l.xy[2 * k + 1]) }
        private fun reversed(l: CenterLine): CenterLine {
            val n = l.xy.size / 2
            return CenterLine(LongArray(2 * n) { k -> l.xy[2 * (n - 1 - k / 2) + k % 2] }, LongArray(n) { l.widths[n - 1 - it] })
        }
        private val lim = joinUm.toDouble() * joinUm
        // the way a line runs out at an end (unit vector), for ends on one point: the pair that runs on straightest is joined
        // (three lines from one junction: the two in line make one path, the third springs from it and gives way)
        private fun outward(l: CenterLine, last: Boolean): DoubleArray {
            val n = l.xy.size / 2; val k = if (last) n - 1 else 0
            var j = if (last) n - 2 else 1
            while (j in 0 until n && l.xy[2 * j] == l.xy[2 * k] && l.xy[2 * j + 1] == l.xy[2 * k + 1]) j += if (last) -1 else 1
            if (j !in 0 until n) return doubleArrayOf(0.0, 0.0)
            val dx = (l.xy[2 * k] - l.xy[2 * j]).toDouble(); val dy = (l.xy[2 * k + 1] - l.xy[2 * j + 1]).toDouble(); val d = Math.hypot(dx, dy)
            return doubleArrayOf(dx / d, dy / d)
        }
        // An end that springs from another line (lies on its center line, within [slackUm], away from that line's ends) is
        // a branch of a junction the other runs through: it joins nothing across a gap (giveWay cuts it back). Joined to an
        // end nearby, the joining segment ran back over the other line's branch (a junction's three forks: one laid out and
        // back over another).
        private val s = slackUm.toDouble()
        // each line's box, to pass over the lines an end is nowhere near
        private val boxes = java.util.IdentityHashMap<CenterLine, LongArray>()
        private fun box(m: CenterLine): LongArray = boxes.getOrPut(m) { boxOf(m) }
        private fun springs(l: CenterLine, last: Boolean): Boolean {
            val p = end(l, last); val px = p[0].toDouble(); val py = p[1].toDouble()
            for (m in open.asSequence().filter { it !== l } + closed.asSequence()) {
                val b = box(m)
                if (px < b[0] - s || px > b[2] + s || py < b[1] - s || py > b[3] + s) continue
                val n = m.xy.size / 2
                if (Math.hypot(px - m.xy[0], py - m.xy[1]) <= s || Math.hypot(px - m.xy[2 * n - 2], py - m.xy[2 * n - 1]) <= s) continue
                for (k in 0 until n - 1) if (pointSegUm(px, py, longArrayOf(m.xy[2 * k], m.xy[2 * k + 1], m.xy[2 * k + 2], m.xy[2 * k + 3])) <= s) return true
            }
            return false
        }
        /**
         * For ends on one point: whether a line already joined runs through the end's point, the end's own line among them
         * (each line read without the stretches at its own ends near the point: a line that only ends there meets the end, it
         * does not run through it). The end's own line counts where a join made it run through the point before: a
         * crossing's branch joined across a gap at its far end to the line through the junction is still a branch there.
         */
        private fun runsThrough(l: CenterLine, last: Boolean): Boolean {
            val p = end(l, last); val px = p[0].toDouble(); val py = p[1].toDouble()
            for (m in open.asSequence() + closed.asSequence()) {
                val b = box(m)
                if (px < b[0] - s || px > b[2] + s || py < b[1] - s || py > b[3] + s) continue
                val n = m.xy.size / 2
                fun near(k: Int) = Math.hypot(px - m.xy[2 * k], py - m.xy[2 * k + 1]) <= s
                var lo = 0; var hi = n - 1
                if (m.xy[0] == m.xy[2 * n - 2] && m.xy[1] == m.xy[2 * n - 1]) { if (near(0)) continue }
                else {
                    if (near(0)) { while (lo + 1 < n && near(lo + 1)) lo++; lo++ }
                    if (near(n - 1)) { while (hi - 1 >= 0 && near(hi - 1)) hi--; hi-- }
                }
                for (k in lo until hi) if (pointSegUm(px, py, longArrayOf(m.xy[2 * k], m.xy[2 * k + 1], m.xy[2 * k + 2], m.xy[2 * k + 3])) <= s) return true
            }
            return false
        }
        // whether each end springs, kept from one join to the next: a join changes it only for an end within the slack of the
        // joined line's ends or of the segment joining the two (elsewhere the joined line is what the two were, end for end)
        private val springing = java.util.IdentityHashMap<CenterLine, Array<Boolean?>>()
        private fun springsMemo(l: CenterLine, last: Boolean): Boolean {
            val m = springing.getOrPut(l) { arrayOfNulls(2) }; val k = if (last) 1 else 0
            return m[k] ?: springs(l, last).also { m[k] = it }
        }
        /**
         * Whether the branch [l] (an end of it at the junction) is lost when [a] and [b] are joined through the junction:
         * giveWay drops it (no point of it where its bead reaches into theirs no further than [overlap] of its width past
         * contact) though, where it is wider than the narrowest line, it reaches out past their beads by more than
         * [keepWiderUm].
         */
        private fun lost(l: CenterLine, a: CenterLine, b: CenterLine): Boolean {
            if (!onePair || keepWiderUm == Long.MAX_VALUE) return false
            val n = l.xy.size / 2
            var pocket = 0.0
            for (k in 0 until n) {
                val px = l.xy[2 * k].toDouble(); val py = l.xy[2 * k + 1].toDouble(); val w = l.widths[k].toDouble()
                val na = nearestOn(a, px, py); val nb = nearestOn(b, px, py)
                val (d, h) = if (na[0] <= nb[0]) na[0] to na[1] else nb[0] to nb[1]
                if (d >= h + w / 2 - overlap * w) return false
                if (w > minBeadUm) pocket = maxOf(pocket, d + w / 2 - h)
            }
            return pocket > keepWiderUm
        }
        /**
         * Two lines' ends ([q]: which end of the one that stands first, 0 its first or 2 its last, and 1 more for the other's last)
         * no further apart than a join crosses. What it scores is kept until a join could change it ([join]).
         */
        private inner class Pair(val a: CenterLine, val b: CenterLine, val ai: Int, val bi: Int, val q: Int, val d: Double) {
            val aEnd = end(a, q >= 2); val bEnd = end(b, q % 2 == 1)
            /** NaN: not known; [Double.MAX_VALUE]: they join nothing. */
            var score = Double.NaN
            val crosses by lazy { crossable(aEnd[0].toDouble(), aEnd[1].toDouble(), bEnd[0].toDouble(), bEnd[1].toDouble()) }
        }
        private val pairs = ArrayList<Pair>()
        init { for (i in open.indices) for (j in i + 1 until open.size) pair(i, j) }
        private fun pair(i: Int, j: Int) {
            val a = open[i].xy; val b = open[j].xy
            for (q in 0..3) { val p = if (q >= 2) a.size - 2 else 0; val r = if (q % 2 == 1) b.size - 2 else 0
                val dx = (a[p] - b[r]).toDouble(); val dy = (a[p + 1] - b[r + 1]).toDouble(); val d = dx * dx + dy * dy
                if (d <= lim) pairs += Pair(open[i], open[j], order[i], order[j], q, d) }
        }
        private fun scoreOf(p: Pair): Double {
            val il = p.q >= 2; val jl = p.q % 2 == 1
            // an end that springs from a line joins nothing across a gap; on one point, nothing where a line already runs
            // through the point (a junction another pair is joined through)
            if (p.d > 1.0) return if (springsMemo(p.a, il) || springsMemo(p.b, jl)) Double.MAX_VALUE else p.d
            if (onePair && (runsThrough(p.a, il) || runsThrough(p.b, jl))) return Double.MAX_VALUE
            // closest first; ends on one point (within a micron) before any other, the straighter pair first (the dot of
            // the ways they run out: -1 runs straight on), a pair that leaves another branch there lost after every
            // pair that leaves none (the dot is at most 1: still before any pair across a gap)
            val u = outward(p.a, il); val v = outward(p.b, jl)
            val leaves = open.any { l -> l !== p.a && l !== p.b && listOf(false, true).any { kl -> val c = end(l, kl)
                val cx = (c[0] - p.aEnd[0]).toDouble(); val cy = (c[1] - p.aEnd[1]).toDouble()
                cx * cx + cy * cy <= 1.0 && lost(l, p.a, p.b) } }
            return -2.0 + u[0] * v[0] + u[1] * v[1] + (if (leaves) 2.0 else 0.0)
        }
        /** The pair joined next in the group, kept; false: none is. */
        fun seek(): Boolean {
            best = Double.MAX_VALUE; next = null
            if (afresh) { springing.clear(); for (p in pairs) p.score = Double.NaN }
            for (p in pairs) {
                if (p.score.isNaN()) p.score = scoreOf(p)
                if (p.score > best || p.score == Double.MAX_VALUE) continue
                val n = next
                // of two that score the same, the one whose lines stand first
                if (p.score == best && n != null && compareValuesBy(p, n, { it.ai }, { it.bi }, { it.q }) >= 0) continue
                if (p.crosses) { best = p.score; next = p }
            }
            return next != null
        }
        /** Joins the pair found, the line they make standing at [place]. */
        fun join(place: Int) {
            val p = next!!
            // orient: the first ends at the joined end, the second starts there
            val a = if (p.q >= 2) p.a else reversed(p.a)
            val b = if (p.q % 2 == 1) reversed(p.b) else p.b
            val joined = CenterLine(a.xy + b.xy, a.widths + b.widths)
            springing.remove(p.a); springing.remove(p.b)
            for (l in listOf(p.a, p.b)) { val k = open.indexOfFirst { it === l }; open.removeAt(k); order.removeAt(k) }
            open.add(joined); order.add(place)
            pairs.removeIf { it.a === p.a || it.a === p.b || it.b === p.a || it.b === p.b }
            val na = a.xy.size / 2
            val seg = longArrayOf(a.xy[2 * na - 2], a.xy[2 * na - 1], b.xy[0], b.xy[1])
            val f = end(joined, false); val g = end(joined, true)
            // (elsewhere the joined line is what the two were, end for end)
            fun changes(at: LongArray): Boolean { val px = at[0].toDouble(); val py = at[1].toDouble()
                return pointSegUm(px, py, seg) <= s + 1 || Math.hypot(px - f[0], py - f[1]) <= s + 1 || Math.hypot(px - g[0], py - g[1]) <= s + 1 }
            for ((l, m) in springing) for (k in 0..1) if (m[k] != null && changes(end(l, k == 1))) m[k] = null
            for (q in pairs) if (!q.score.isNaN() && (changes(q.aEnd) || changes(q.bEnd))) q.score = Double.NaN
            for (i in 0 until open.size - 1) pair(i, open.size - 1)
        }
    }

    private fun centerLinesOfPiece(thin: List<Polygon>, minBeadUm: Long, minFeatureUm: Long, maxWidthUm: Long, minLengthFactor: Double, transitionUm: Long, outline: List<Polygon>,
                                   interiorMinUm: Long, keepWiderUm: Long, surface: List<Polygon>?, trunksGo: Boolean, wideAt: List<Polygon>): Pair<List<CenterLine>, Boolean> {
        val sample = sampleUm(minFeatureUm)
        // whether a small area's pruning left out a short fork the two longest of the forks cut would have kept (a stub:
        // CenterLine.withStubs)
        var stubbed = false
        val sk = plymeld.geom.Skeleton(thin, sample, maxOf(minFeatureUm, 2 * sample))
        // graph: node = circumcenter (exact doubles, shared by the edges of one triangle)
        val index = HashMap<Pair<Long, Long>, Int>()
        val nx = ArrayList<Double>(); val ny = ArrayList<Double>(); val nr = ArrayList<Double>()
        fun node(x: Double, y: Double, r: Double): Int = index.getOrPut(x.toRawBits() to y.toRawBits()) { nx.add(x); ny.add(y); nr.add(r); nx.size - 1 }
        val adj = HashMap<Int, MutableList<Int>>()
        for (k in 0 until sk.edgeCount) {
            val e = sk.edges
            // every skeleton edge: stretches thinner than min_feature are dropped per line below, only when long
            val a = node(e[6 * k], e[6 * k + 1], e[6 * k + 2]); val b = node(e[6 * k + 3], e[6 * k + 4], e[6 * k + 5])
            if (a == b) continue
            adj.getOrPut(a) { ArrayList() }.add(b); adj.getOrPut(b) { ArrayList() }.add(a)
        }
        fun width(i: Int) = (2 * nr[i]).coerceIn(minBeadUm.toDouble(), maxWidthUm.toDouble())
        fun key(a: Int, b: Int) = minOf(a, b).toLong() shl 32 or maxOf(a, b).toLong()
        fun chains(): List<List<Int>> {
            val used = HashSet<Long>()
            val out = ArrayList<List<Int>>()
            fun walk(start: Int, next: Int) {
                val chain = arrayListOf(start); var prev = start; var cur = next
                used.add(key(start, next))
                while (true) {
                    chain.add(cur)
                    val nbs = adj[cur] ?: break
                    if (nbs.size != 2) break
                    val nn = if (nbs[0] == prev) nbs[1] else nbs[0]
                    if (!used.add(key(cur, nn))) break
                    prev = cur; cur = nn
                }
                out.add(chain)
            }
            for ((n, nbs) in adj) if (nbs.size != 2) for (m in nbs) if (key(n, m) !in used) walk(n, m)
            for ((n, nbs) in adj) for (m in nbs) if (key(n, m) !in used) walk(n, m)       // pure cycles
            return out
        }
        fun length(c: List<Int>) = (1 until c.size).sumOf { Math.hypot(nx[c[it]] - nx[c[it - 1]], ny[c[it]] - ny[c[it - 1]]) }
        // Prune dead-end spurs shorter than their width: the forks into a thin area's corners. Each round decides on the graph
        // as it stood at the round's start, and a fork is one that ends where the skeleton itself ended (at the area's edge).
        // Decided as the graph changes under the loop, a short band's two forks would go first, its trunk then read as a
        // dead-end spur of its own and go too, and one corner fork would be left as the band's line: a short stretch of ridge
        // between two wall loops laid as a stub across it. Then, as a second step, a dead end the first step left (the
        // trunk of a fork whose own forks were pruned) goes too where it is a side branch of a line running on through its
        // junction (two other branches there), not where it is the line itself.
        // Where the line lies against the model's surface ([outline]: its circle reaches the outline, within the sampling):
        // there the area's edge is the outer surface, and an area down to min_feature gets the narrowest line (a ledge, a
        // frame's edge, else unwalled). Elsewhere it lies between walls: a line wider than the area there overlaps them on
        // both sides (a 0.3 mm line in a 0.15 mm leftover inside a loop: 0.075 mm into each wall, the crest of a thin ridge
        // over-full), so it needs [interiorMinUm]. Without the outline (a test of the thin area alone): the surface everywhere.
        val nearEdges: List<LongArray> = if (outline.isEmpty()) emptyList() else {
            var x0 = Double.MAX_VALUE; var y0 = Double.MAX_VALUE; var x1 = -Double.MAX_VALUE; var y1 = -Double.MAX_VALUE
            for (i in nx.indices) { x0 = minOf(x0, nx[i] - nr[i]); x1 = maxOf(x1, nx[i] + nr[i]); y0 = minOf(y0, ny[i] - nr[i]); y1 = maxOf(y1, ny[i] + nr[i]) }
            val m = sample.toDouble()
            val out = ArrayList<LongArray>()
            for (p in outline) for (e in 0 until p.size) {
                val ax = p.x(e); val ay = p.y(e); val bx = p.x((e + 1) % p.size); val by = p.y((e + 1) % p.size)
                if (maxOf(ax, bx) < x0 - m || minOf(ax, bx) > x1 + m || maxOf(ay, by) < y0 - m || minOf(ay, by) > y1 + m) continue
                out += longArrayOf(ax, ay, bx, by)
            }
            out
        }
        val surfaceGrid = if (nearEdges.isEmpty()) null else EdgeGrid(nearEdges, maxOf(maxWidthUm, 4 * sample))
        fun atSurface(i: Int): Boolean = outline.isEmpty() || surfaceGrid?.within(nx[i], ny[i], nr[i] + sample) == true
        fun isThin(i: Int): Boolean = 2 * nr[i] < (if (atSurface(i)) minFeatureUm else interiorMinUm)
        val origLeaf = adj.filterValues { it.size == 1 }.keys.toHashSet()
        // A fork is no corner void where its area reaches out past the line at its junction by more than [keepWiderUm]: left
        // bare, that is a hole inside the walls (a strip's line ending in a head 1 mm across, both of the head's forks
        // shorter than their width, left a pocket 0.34 mm wide in the head's point). The reach of a node: how far its disc
        // lies beyond the junction's line end (its width there), no more than the disc's own width; a node also stands for
        // the forks cut at it before ([heldBy]), so a trunk whose forks went is judged by what they reached too. Only between
        // walls: a node at the model's surface reaches the outline, where what is bare is the outline's, not a hole (the forks
        // round a loop's turn at a ridge's tip, kept, lay a line wider than the strip between the loop and the outline, over
        // the loop). The model's surface: [surface] where the outline is one part's of several (where the part's edge meets
        // another part, the spot is closed in by that part's walls: a hole all the same).
        val modelGrid by lazy { if (surface == null) surfaceGrid else {
            var x0 = Double.MAX_VALUE; var y0 = Double.MAX_VALUE; var x1 = -Double.MAX_VALUE; var y1 = -Double.MAX_VALUE
            for (i in nx.indices) { x0 = minOf(x0, nx[i] - nr[i]); x1 = maxOf(x1, nx[i] + nr[i]); y0 = minOf(y0, ny[i] - nr[i]); y1 = maxOf(y1, ny[i] + nr[i]) }
            val m = sample.toDouble()
            val es = ArrayList<LongArray>()
            for (p in surface) for (e in 0 until p.size) {
                val ax = p.x(e); val ay = p.y(e); val bx = p.x((e + 1) % p.size); val by = p.y((e + 1) % p.size)
                if (maxOf(ax, bx) < x0 - m || minOf(ax, bx) > x1 + m || maxOf(ay, by) < y0 - m || minOf(ay, by) > y1 + m) continue
                es += longArrayOf(ax, ay, bx, by)
            }
            if (es.isEmpty()) null else EdgeGrid(es, maxOf(maxWidthUm, 4 * sample))
        } }
        fun atModelSurface(i: Int): Boolean = outline.isEmpty() || modelGrid?.within(nx[i], ny[i], nr[i] + sample) == true
        val heldBy = HashMap<Int, MutableList<Int>>()
        fun pokesOut(fromLeaf: List<Int>): Boolean {
            if (keepWiderUm == Long.MAX_VALUE) return false
            val j = fromLeaf.last(); val half = width(j) / 2
            fun reach(i: Int) = if (atModelSurface(i)) 0.0 else minOf(2 * nr[i], Math.hypot(nx[i] - nx[j], ny[i] - ny[j]) + nr[i] - half)
            return fromLeaf.any { i -> reach(i) > keepWiderUm || heldBy[i]?.any { reach(it) > keepWiderUm } == true }
        }
        fun prune(eligible: (List<Int>) -> Boolean) {
            var pruned = true
            while (pruned) {
                pruned = false
                val degree = adj.mapValues { it.value.size }
                val all = chains()
                val cut = all.mapNotNull { c ->
                    val leafA = (degree[c.first()] ?: 0) == 1; val leafB = (degree[c.last()] ?: 0) == 1
                    val fromLeaf = if (leafA) c else c.reversed()                                    // the leaf end first
                    fromLeaf.takeIf { leafA != leafB && length(c) < c.maxOf { width(it) } && eligible(fromLeaf) && !pokesOut(fromLeaf) }
                }.groupBy { it.last() }.flatMap { (junction, cs) ->
                    // never every branch of a junction: the two longest of them stay, one line through it (a small Y-shaped
                    // area keeps a line; the longest alone left a hook into one corner of a wedge, its other faces bare)
                    if (cs.size >= (degree[junction] ?: 0)) cs.sortedBy { length(it) }.dropLast(2) else cs
                }.toMutableList()
                // Nor every branch of a small area whose junction is several skeleton nodes a few microns apart: where the
                // round's cuts would leave less of its skeleton than its own widest line, its two longest forks stay (else a
                // small dome would keep a line a few microns long between two of its junction's nodes). The area's two
                // longest, not the two longest of the forks cut: those could be a short trunk whose own forks went in an
                // earlier round beside two longer forks that stay anyway, and the line would run out along it and back, a
                // zigzag in the line (JunctionStubTest)
                if (cut.isNotEmpty()) {
                    val comp = HashMap<Int, Int>()
                    for (start in adj.keys) if (start !in comp) {
                        val stack = ArrayDeque<Int>(); stack.add(start); comp[start] = start
                        while (stack.isNotEmpty()) { val v = stack.removeLast(); for (u in adj[v].orEmpty()) if (u !in comp) { comp[u] = start; stack.add(u) } }
                    }
                    for ((id, cs) in cut.groupBy { comp[it.first()] }) {
                        val inComp = all.filter { comp[it.first()] == id }
                        val left = inComp.sumOf { length(it) } - cs.sumOf { length(it) }
                        if (left >= inComp.maxOf { c -> c.maxOf { width(it) } }) continue
                        val longest = inComp.filter { ((degree[it.first()] ?: 0) == 1) != ((degree[it.last()] ?: 0) == 1) }
                            .sortedBy { length(it) }.takeLast(2).flatMap { listOf(it, it.reversed()) }.toSet()
                        val cutLongest = cs.sortedBy { length(it) }.takeLast(2).toSet()
                        if (cs.any { (it in longest) != (it in cutLongest) }) stubbed = true
                        cut.removeAll(if (trunksGo) longest else cutLongest)
                    }
                }
                for (c in cut) {
                    for (j in 1 until c.size) { adj[c[j - 1]]?.remove(c[j]); adj[c[j]]?.remove(c[j - 1]) }; pruned = true
                    val held = heldBy.getOrPut(c.last()) { ArrayList() }
                    for (i in c.dropLast(1)) { held.add(i); heldBy[i]?.let { held.addAll(it) } }
                }
                adj.entries.removeIf { it.value.isEmpty() }
            }
        }
        prune { c -> c.first() in origLeaf }
        prune { c -> (adj[c.last()]?.size ?: 0) >= 3 }
        // Thin stretches: a run of the line thinner than min_feature (between walls: than [interiorMinUm]) is cut out
        // when it is longer than the transition length; a shorter dip between walls, still at least min_feature, is printed
        // through at the narrowest line (min_bead): cutting every such dip broke the center line of a narrow strip whose
        // leftover hovers around the threshold into dashes. Where the area is narrower than min_feature the line is never
        // laid, however short the stretch: printed through, a 0.3 mm line crossed a gap 0.1 mm wide between the model's
        // face and another part's tip, into that part's place.
        val bandPieces = ArrayList<List<Int>>()
        fun split(c: List<Int>): List<List<Int>> {
            val thinAt = BooleanArray(c.size) { isThin(c[it]) }
            // a step of the skeleton across a neck narrower than min_feature between two of its points (the skeleton's
            // points sit where three samples of the outline meet, and a step can pass a corner of the outline closer than
            // either end is): the line breaks there, as at a point that thin. A neck is a place much closer to the outline
            // than both ends (within half of either's half-width): along a thin wedge the skeleton zigzags a little, its
            // steps' middles a few microns nearer one side than its points, and those are no neck (a star's tips lost
            // their lines a millimetre short of where they narrow under min_feature)
            val neck = BooleanArray(c.size) { k -> k > 0 && surfaceGrid != null && run {
                val a = c[k - 1]; val b = c[k]
                val d = minOf(minFeatureUm / 2.0, minOf(nr[a], nr[b]) / 2)
                listOf(0.25, 0.5, 0.75).any { t -> surfaceGrid.within(nx[a] + (nx[b] - nx[a]) * t, ny[a] + (ny[b] - ny[a]) * t, d) } } }
            if (thinAt.none { it } && neck.none { it }) return listOf(c)
            val keep = BooleanArray(c.size) { true }
            // where a stretch was cut out of the line's middle: the pieces beside it are a band's, cut by a thin dip
            val dipBeside = BooleanArray(c.size)
            var i = 0
            while (i < c.size) {
                if (!thinAt[i]) { i++; continue }
                var j = i
                while (j + 1 < c.size && thinAt[j + 1]) j++
                val runLen = (i + 1..j).sumOf { Math.hypot(nx[c[it]] - nx[c[it - 1]], ny[c[it]] - ny[c[it - 1]]) }
                val belowFloor = (i..j).any { 2 * nr[c[it]] < minFeatureUm }
                if (runLen > transitionUm || i == 0 || j == c.size - 1) for (k in i..j) keep[k] = false   // long, or a thin end
                else if (belowFloor) for (k in i..j) if (2 * nr[c[k]] < minFeatureUm) keep[k] = false   // short, but too thin for any line
                if ((runLen > transitionUm || belowFloor) && i > 0 && j < c.size - 1) { dipBeside[i - 1] = true; dipBeside[j + 1] = true }
                i = j + 1
            }
            val out = ArrayList<List<Int>>(); var cur = ArrayList<Int>(); var dip = false
            fun close() { if (cur.size >= 2) { out.add(cur); if (dip) bandPieces.add(cur) }; cur = ArrayList(); dip = false }
            for (k in c.indices) {
                if (!keep[k]) { close(); continue }
                if (neck[k] && cur.isNotEmpty()) { dip = true; close(); dip = true }
                cur.add(c[k]); if (dipBeside[k]) dip = true
            }
            close()
            return out
        }
        // Small lines: an open line shorter than min_length_factor x its narrowest width is dropped; a closed one (a
        // skeleton cycle) shorter than its own widest width is a blob, not a wall.
        // Corner voids: an open line less than twice as long as its widest point is not a thin band
        // but the void a round bead leaves in a sharp corner between loops. That is gap fill, left empty here.
        // The factor 2 is plymeld's rule. It is for voids INSIDE the part: a short line along the
        // model's outline (a wedge tip, a frame's cut end) is the part's outer surface there, and is kept (dropped,
        // a two-color Benchy's window-frame ends would print nothing, their outline with no wall).
        // The outline exception covers both rules (a wall wedge beside a strip's end, kept as a loop at its wide end,
        // would otherwise lose its center line to min_length_factor alone, its outline with no wall)
        // A line of no length (its ends on one point: a chain round a sampling cycle collapsed) lays nothing, yet costs a
        // restart and a retraction; it is dropped (under a micron: below the file's coordinates).
        // Nor is a piece of a band cut by a thin dip a corner void or a dot: between two dips, or a dip and the band's end, it
        // is the band, as wide as it is there, kept when at least as long as it is narrow (dropped, the leftover between a
        // loop's sides on a ridge lowest in its middle would go empty, and a long band cut where it dips would lose every
        // piece)
        // Nor is an area wider somewhere than [keepWiderUm] (the narrowest place a line is laid in, and the slicing tolerance
        // a side) a corner void: left empty it is a hole inside the walls. A web 1.6 mm wide between a hole and the side,
        // where the next loops of both end, left 0.72 mm bare between the two outer loops over 1.4 mm: its line, 0.68 mm
        // long, was dropped as short. Nor is a pocket that, with the ground other filaments' walls leave bare beside it across
        // the boundary between parts, is that wide ([wideAt]): each tool's pockets narrower alone, together one hole
        return chains().flatMap { split(it) }.filter { c ->
            if (c.size < 2) return@filter false
            val len = length(c)
            if (len < 1.0) return@filter false
            val closed = c.first() == c.last()
            if (closed) return@filter len >= c.maxOf { width(it) }
            val along by lazy { outline.isNotEmpty() &&
                alongOutline(LongArray(2 * c.size) { k -> Math.round(if (k % 2 == 0) nx[c[k / 2]] else ny[c[k / 2]]) }, LongArray(c.size) { Math.round(width(c[it])) }, outline) }
            val wide = c.any { 2 * nr[it] > keepWiderUm } || wideAt.isNotEmpty() && c.any { v ->
                val x = Math.round(nx[v]); val y = Math.round(ny[v])
                wideAt.any { p -> p.isCcw() && plymeld.geom.Polygons.contains(p, x, y) } && wideAt.none { p -> !p.isCcw() && plymeld.geom.Polygons.contains(p, x, y) } }
            // (a band's piece: kept when at least as long as it is narrow, not a dot)
            if (bandPieces.any { it === c }) return@filter along || wide || len >= c.minOf { width(it) }
            if (len < minLengthFactor * c.minOf { width(it) } && !along && !wide) return@filter false
            len >= 2 * c.maxOf { width(it) } || along || wide
        }.map { c ->
            CenterLine(LongArray(2 * c.size) { k -> Math.round(if (k % 2 == 0) nx[c[k / 2]] else ny[c[k / 2]]) },
                LongArray(c.size) { Math.round(width(c[it])) })
        } to stubbed
    }

    fun generate(outline: List<Polygon>, loops: Int, outerWidthUm: Long, innerWidthUm: Long, layerHeightUm: Long): LayerWalls {
        val so = spacing(outerWidthUm, layerHeightUm)
        val si = spacing(innerWidthUm, layerHeightUm)
        val walls = ArrayList<List<Polygon>>(loops)
        var inset = outerWidthUm / 2
        for (k in 0 until loops) {
            if (k == 1) inset += (so + si) / 2 else if (k > 1) inset += si
            val c = Offset.offset(outline, -inset, Offset.Join.MITER)
            if (c.isEmpty()) break
            walls.add(c)
        }
        val inner = if (walls.size == loops) Offset.offset(outline, -(inset + (if (loops > 1) si else so) / 2), Offset.Join.MITER) else emptyList()
        return LayerWalls(walls, inner)
    }
}
