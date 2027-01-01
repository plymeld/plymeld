package plymeld.core

import plymeld.program.Progress
import plymeld.program.Counter
import plymeld.model.SliceSettings
import plymeld.geom.Booleans
import plymeld.geom.Hatch
import plymeld.geom.Offset
import plymeld.geom.Polygon
import plymeld.geom.Polygons

/** Toolpath feature kinds, labeled with the `; FEATURE:` names QIDIStudio/Orca use. */
enum class Feature(val label: String) {
    OUTER_WALL("Outer wall"), INNER_WALL("Inner wall"), SPARSE("Sparse infill"),
    SOLID("Internal solid infill"), TOP("Top surface"), BOTTOM("Bottom surface"), BRIDGE("Bridge"), INTERNAL_BRIDGE("Internal Bridge"), BRIM("Brim"),
    SUPPORT("Support"), SUPPORT_INTERFACE("Support interface"), IRONING("Ironing"), TOWER("Prime tower"),
    /** Tower lines laid across its ribs where what is under them is sparse ([PurgeTower]): a bridge, at a bridge's speed and flow. */
    TOWER_BRIDGE("Prime tower, bridge"),
    /** An underside over air grown outward from its anchor, bead by bead (WaveFronts). */
    WAVE("Wave overhang"),
    /** The fill of the layer right over a wave overhang's beads, laid as over an unsupported sheet ([WaveCover]). */
    COVER("Wave overhang, cover"),
}

/** One extrusion path: polyline in grid units (closed = loop), with its bead geometry. */
class ToolPath(val feature: Feature, val xy: LongArray, val closed: Boolean, val widthUm: Long, val heightUm: Long, val overhangShare: IntArray? = null,
               /** Filament mm per mm of path, when not the bead model (ironing). */ val ePerMmOverride: Double? = null,
               /** Retract (and lift) for the travel INTO this path; false when that travel stays hidden inside the part, or inside its island crossing no wall ([Planner.keepInIsland]), or is a round ring's arc's step along the edge ([Planner.ringSteps]), over plastic the layer lays ([Planner.overPlastic]). */ val retractBefore: Boolean = true,
               /** Line width at each vertex (variable-width walls, lines in gaps: FillGaps); null = [widthUm] throughout ([widthUm] is then the widest: a point's, or a gap line's widest move). */ val widths: LongArray? = null,
               /** A closed outer wall printed with a scarf seam this long (µm; [Scarf]); 0 = none. */ val scarfUm: Long = 0,
               /** The scarf ramp's starting thickness, a share of the layer. */ val scarfStart: Double = 0.0,
               /**
                * How far above its own layer this path is laid (µm): a lifted bridge's second layer laid as waves with its first
                * (plan.technique.bridge.wave.layers = "2"), its beads in the first layer's list one layer up; 0 = its own layer.
                */
               val raiseUm: Long = 0,
               /** A waved bridge's fill (plan.technique.bridge.wave.start): its beads need not run across the span, so no crossing beside it. */
               val waveFill: Boolean = false,
               /**
                * A curved band's top laid uphill (plan.technique.curved.top_order = "uphill"): the surface's height (mm) where this
                * chain starts, its low end; chains are laid from the lowest start up, each as given. NaN = not so laid.
                */
               val climbFrom: Double = Double.NaN,
               /**
                * A waved bridge's line laid over its first layer after the whole layer ([AfterLayer]), at its own speed, its travel
                * straight; not a bead the crossings or waits apply to. null = laid with its layer.
                */
               val afterLayer: AfterLayer? = null,
               /** [retractBefore] was cleared by [Planner.keepInIsland] (a wall-run travel inside its island: plan.mechanism.motion.no_retract_in_island), not by the infill rules: what the retraction decision may restore. */
               val islandHidden: Boolean = false,
               /**
                * Laid in this order among its feature's paths on the layer, each as given, never reversed; -1 = ordered for
                * travel. A ring pattern's rings (concentric-inside-out, concentric-outside-in): the whole rings in order, in one
                * direction, and concentric-inside-out's arcs in groups, each from the middle out, back and forth
                * ([SurfaceFill.backAndForth]; ordered for travel alone, an arc could go down before the one inside it). A wave
                * overhang's joined
                * fronts ([WavePaths]): each path after those it leans on. A wave overhang's cover ([WaveCover]): each line from
                * its supported end, beside the one before it. A bridge's gap line over air ([FillGaps]), held by the lines beside
                * it: a path that runs on into one, and one of its own, after the bridge's other paths.
                */
               val sequence: Int = -1,
               /**
                * An outer-wall speck (an Arachne line kept only because it lines the outline, shorter than two of its widths): its
                * travel in skips the retraction wherever it crosses no wall, whatever the in-island switch ([Planner.keepInIsland]).
                */
               val speck: Boolean = false,
               /**
                * The travel into this speck lifts over the wall it crosses but does not retract ([Planner.keepInIsland]):
                * reached from its own outer wall, its last hop crosses that wall, which no unlifted travel may.
                */
               val hopOnly: Boolean = false,
               /**
                * The wall this path lays, counted from the outside (0 the outer wall, 1 the inner wall beside it, ...; an
                * Arachne center line the innermost, past the loops); -1 = not a wall. Read by the wall order
                * (plan.layer.walls.order = inner_outer_inner: the wall beside the outer one laid after it).
                */
               val wall: Int = -1,
               /** A scarf seam's ramp's longest step (µm; plan.technique.scarf_seam.step). */
               val scarfStepUm: Long = 1000,
               /**
                * Each segment's plastic as a share of the path's own ([ePerMmOverride]), segment k from vertex k: a wave overhang's
                * bead where the strip it lays is narrower than its spacing ([WavePaths]). null = the path's own throughout.
                */
               val flowShares: DoubleArray? = null,
               /** Fuzzy skin: how far this loop's points lie in or out of its wall's line at most (µm); 0 = none. What its texture leaves bare is no gap ([FillGaps]). */
               val fuzzUm: Long = 0) {
    /**
     * The same open path run end to start, every per-vertex field reversed with it. Rebuilding a
     * path field by field once dropped [widths]: a reversed center line printed at its widest
     * throughout. Paths with overhang tiers are not reversed.
     */
    fun reversed(): ToolPath {
        check(!closed) { "a closed loop keeps its direction and seam" }
        check(overhangShare == null) { "reversing a path with overhang shares is not supported" }
        val m = xy.size / 2
        val r = LongArray(xy.size)
        for (k in 0 until m) { r[2 * k] = xy[2 * (m - 1 - k)]; r[2 * k + 1] = xy[2 * (m - 1 - k) + 1] }
        return ToolPath(feature, r, false, widthUm, heightUm, null, ePerMmOverride, retractBefore, widths?.reversedArray(), raiseUm = raiseUm, waveFill = waveFill, climbFrom = climbFrom, afterLayer = afterLayer, sequence = sequence, speck = speck, hopOnly = hopOnly, wall = wall, flowShares = flowShares?.reversedArray(), fuzzUm = fuzzUm)
    }

    /**
     * [flowShares] on [on], this path's polyline with vertices added along it (split at a curved surface's bends): each new
     * segment takes the share of the segment it lies on.
     */
    fun flowSharesOn(on: LongArray): DoubleArray? {
        val own = flowShares ?: return null
        val m = xy.size / 2; val n = on.size / 2
        var k = 0
        return DoubleArray(if (closed) n else n - 1) { i ->
            // past this path's next vertex once the split polyline has reached it
            while (k + 1 < m && i > 0 && on[2 * i] == xy[2 * (k + 1)] && on[2 * i + 1] == xy[2 * (k + 1) + 1]) k++
            own[minOf(k, own.size - 1)]
        }
    }

    /**
     * The same path reached by a retracted travel (itself when it is already): what it followed is no longer where it was
     * planned from. Its speck and hop-only marks go too: both leave the travel unretracted (a speck's wherever it crosses
     * no wall, a hop-only one lifted over the wall), which held for the travel it was planned with.
     */
    fun retracted(): ToolPath = if (retractBefore && !speck && !hopOnly) this else ToolPath(feature, xy, closed, widthUm, heightUm, overhangShare, ePerMmOverride, true, widths, scarfUm, scarfStart,
        raiseUm, waveFill, climbFrom, afterLayer, false, sequence, false, false, wall, scarfStepUm, flowShares)

    /**
     * The same closed loop started at its point nearest (x, y) (µm), a new vertex there when it falls inside an edge (the
     * edge's overhang share on both pieces, the width between its ends'), every per-vertex and per-edge field turned with
     * it; itself when that is its start already. For a loop whose start is not seen (an inner wall's); a scarf keeps its seam.
     */
    fun startingNear(x: Long, y: Long): ToolPath {
        check(closed) { "an open path has its ends" }
        if (scarfUm > 0) return this
        val m = xy.size / 2
        // the nearest point: on edge e (vertex e to e + 1) at t
        var best = Double.MAX_VALUE; var e = 0; var t = 0.0
        for (k in 0 until m) {
            val j = (k + 1) % m
            val ax = xy[2 * k].toDouble(); val ay = xy[2 * k + 1].toDouble(); val dx = xy[2 * j] - ax; val dy = xy[2 * j + 1] - ay
            val l2 = dx * dx + dy * dy
            val tk = if (l2 == 0.0) 0.0 else (((x - ax) * dx + (y - ay) * dy) / l2).coerceIn(0.0, 1.0)
            val d = Math.hypot(ax + tk * dx - x, ay + tk * dy - y)
            if (d < best) { best = d; e = k; t = tk }
        }
        val j = (e + 1) % m
        val px = Math.round(xy[2 * e] + t * (xy[2 * j] - xy[2 * e])); val py = Math.round(xy[2 * e + 1] + t * (xy[2 * j + 1] - xy[2 * e + 1]))
        // a vertex already there (within a micron): start at it; else a new one inside edge e
        val atStart = Math.abs(px - xy[2 * e]) <= 1 && Math.abs(py - xy[2 * e + 1]) <= 1
        val atEnd = Math.abs(px - xy[2 * j]) <= 1 && Math.abs(py - xy[2 * j + 1]) <= 1
        if (atStart || atEnd) {
            val k = if (atStart) e else j
            if (k == 0) return this
            val r = LongArray(xy.size) { q -> xy[(2 * k + q) % xy.size] }
            val w = widths?.let { a -> LongArray(m) { a[(k + it) % m] } }
            val sh = overhangShare?.let { a -> IntArray(a.size) { a[(k + it) % a.size] } }
            val fl = flowShares?.let { a -> DoubleArray(m) { a[(k + it) % m] } }
            return ToolPath(feature, r, true, widthUm, heightUm, sh, ePerMmOverride, retractBefore, w, scarfUm, scarfStart, raiseUm, waveFill, climbFrom, afterLayer,
                islandHidden, sequence, speck, hopOnly, wall, scarfStepUm, fl)
        }
        // m + 1 vertices: the new point, then vertex e + 1 .. around .. vertex e
        val r = LongArray(2 * (m + 1)); r[0] = px; r[1] = py
        for (q in 1..m) { val v = (e + q) % m; r[2 * q] = xy[2 * v]; r[2 * q + 1] = xy[2 * v + 1] }
        val w = widths?.let { a -> LongArray(m + 1) { q -> if (q == 0) Math.round(a[e] + t * (a[j] - a[e])) else a[(e + q) % m] } }
        // edge q runs from vertex q: edge 0 (the new point to e + 1) and edge m (e to the new point) are pieces of edge e
        val sh = overhangShare?.let { a -> IntArray(m + 1) { q -> if (q == 0 || q == m) a[e] else a[(e + q) % m] } }
        val fl = flowShares?.let { a -> DoubleArray(m + 1) { q -> if (q == 0 || q == m) a[e] else a[(e + q) % m] } }
        return ToolPath(feature, r, true, widthUm, heightUm, sh, ePerMmOverride, retractBefore, w, scarfUm, scarfStart, raiseUm, waveFill, climbFrom, afterLayer,
            islandHidden, sequence, speck, hopOnly, wall, scarfStepUm, fl)
    }

    /** The same path with [retractBefore] set ([island]: cleared by [Planner.keepInIsland]). */
    fun withRetract(retract: Boolean, island: Boolean = false) = ToolPath(feature, xy, closed, widthUm, heightUm, overhangShare, ePerMmOverride, retract, widths, scarfUm, scarfStart, raiseUm, waveFill, climbFrom, afterLayer, islandHidden = island, sequence = sequence, speck = speck, hopOnly = hopOnly, wall = wall, scarfStepUm = scarfStepUm, flowShares = flowShares, fuzzUm = fuzzUm)

    /** The same path entered by a lifted travel without a retraction ([hopOnly]). */
    fun withHop() = ToolPath(feature, xy, closed, widthUm, heightUm, overhangShare, ePerMmOverride, true, widths, scarfUm, scarfStart, raiseUm, waveFill, climbFrom, afterLayer, islandHidden, sequence, speck, hopOnly = true, wall = wall, scarfStepUm = scarfStepUm, flowShares = flowShares, fuzzUm = fuzzUm)
}

/**
 * The lines laid over a waved bridge's first layer after the whole layer, in this order, each named so in the file:
 * its second pass (plan.technique.bridge.wave.second_pass.zones; the head coming straight down onto each line's start from
 * wave.second_pass.approach above), its Xs (wave.x_layer), and its layer of lines along the span (wave.span_layer).
 */
enum class AfterLayer(val label: String) {
    SECOND_PASS("Wave overhang, second pass"), X_LAYER("Wave overhang, X layer"), SPAN_LAYER("Wave overhang, span layer")
}

class LayerPlanOut(val index: Int, val topZUm: Long, val heightUm: Long, val paths: List<ToolPath>,
                   /**
                    * Inside the layer's islands, where it lays nothing: the hidden core on the layers of its group before its last
                    * (plan.technique.flat.core.layers). A travel over it is over open air ([Planner.overPlastic], StringRisk).
                    */
                   val open: List<Polygon> = emptyList())

/**
 * Turns per-layer outlines into ordered toolpaths using the imported settings:
 *  - support (a roof of interface over a sparse body straight down: [Supports]) and the brim;
 *  - walls, seam per plan.seam (corners, in line with the layer below, or the back: Seams; held-up points before ones on
 *    an edge hanging over the layer below), outer walls scarfed per plan.technique.scarf_seam.where (Scarf), fuzzy skin when set; areas too thin for
 *    another pair of loops get a variable-width center line ([Walls]);
 *  - the regions inside the walls ([Regions]):
 *    - sparse: rectilinear, grid, or cubic, each family spaced so the pattern keeps its density;
 *      a strip narrower than one cell gets a single loop at bead contact with the wall;
 *    - internal solid, top, bottom: their pattern (line patterns, concentric outside-in or inside-out, archimedean chords);
 *      ring bands and narrow regions get loops along their outline instead of a hatch;
 *    - bridges over air, and internal bridges over sparse infill, each with its own direction
 *      rule ([Bridges]); ironing on top surfaces;
 *  where s = bead spacing(width, height). Infill lines end where their bead touches the wall
 *  bead (contact), then reach on by infill_wall_overlap. Where two fills of a layer share an edge, one owns it (a top,
 *  a bottom, a bridge, an internal bridge, internal solid, sparse, in that order) and lays its lines against it as against
 *  a wall; the other lays its lines against the owner's beads the same way.
 * Lines are joined into continuous runs along the region's edge ([plymeld.geom.Linker]), and each
 * group is ordered to cut travel ([Ordering]; top, bottom, and ironing as one-way sweeps).
 */
object Planner {
    /** False: the ground the lines leave bare is read only to a line's width round the solid fills and in from the outline ([FillGaps]; a test's control). */
    @Volatile var gapSpotsWhole: Boolean = true

    /**
     * The longest connector joining two infill lines along the region's boundary, in line spacings
     * (the rule top and bottom surfaces had): between ADJACENT lines the
     * walk is spacing / sin(angle between boundary and lines), so 3 joins them along boundaries down
     * to asin(1/3) = 19.5 deg from the lines; flatter boundaries' walks would run along the wall. Also the longest step from
     * one arc of a surface in round rings to the next without a retraction ([ringSteps]).
     */
    const val ANCHOR_SPACINGS = 3
    /** A curved top whose lines' heights differ by no more than this (mm, rounding) is flat: swept one way as any top. */
    private const val CLIMB_MIN_RISE_MM = 0.001
    /** How near the span's middle a line across lies to be the middle line of a second pass (µm): the kernel's snapping is 1 µm. */
    private const val MIDDLE_TOL_UM = 5.0

    /** Ring bands up to this many line spacings wide are filled concentrically. plymeld's choice, not tuned. */
    const val MAX_CONCENTRIC_LINES = 5

    /**
     * How far inside a wall bead's edge a neighboring bead of width [widthUm] and height [hUm]
     * has its center when the two just touch as bead-to-bead neighbors: w/2 - h(1 - pi/4), the
     * stadium model's overlap between adjacent beads subtracted (Walls.spacing uses the same).
     */
    fun contactInset(widthUm: Long, hUm: Long): Long = widthUm / 2 - Math.round(hUm * (1 - Math.PI / 4))

    /**
     * How far past its region's edge an interior line of width [widthUm] and height [hUm] lays plastic where it meets a
     * wall: its center [contactInset] less the line-end overlap ([overlap], plan.layer.infill.wall_overlap, a share of the
     * width) inside the edge, so its bead reaches h(1 - pi/4) + overlap x w past it. Where two fills of a layer share an
     * edge, the one that owns it lays its lines so, and the other lays its lines against that plastic as against a wall's
     * bead (Planner's fills: [contactInset] and the overlap from the owner's reach).
     */
    fun reachUm(widthUm: Long, hUm: Long, overlap: Double): Long = widthUm / 2 - contactInset(widthUm, hUm) + Math.round(overlap * widthUm)

    /**
     * The sparse line families printed on layer [i] (top [zUm], height [hUm]): the same rules as the sparse fill. [rectAngle]:
     * a rectilinear layer's own angle when it is set otherwise than by parity (a bridge layer's, fill_angles = "span"); [base]:
     * the base angle of a grid's or cubic's families (the bridge's span there; else the object's infill angle).
     */
    fun sparseFamilies(s: SliceSettings, i: Int, zUm: Long, hUm: Long, rectAngle: Double? = null, base: Double = s.infillAngleDeg,
                       center: DoubleArray? = null): List<Bridges.Family> {
        val n = when (s.sparsePattern) { "rectilinear" -> 1; "grid" -> 2; "cubic" -> 3; else -> return emptyList() }
        if (s.sparseDensity <= 0.0 || s.sparseDensity >= 1.0) return emptyList()
        val sp = Math.round(Walls.spacing(s.sparseWidthUm, hUm) / s.sparseDensity * n)
        return when (s.sparsePattern) {
            "rectilinear" -> (rectAngle ?: (base + 90.0 * (i % 2))).let { a -> listOf(Bridges.Family(a, sp, centered(a, sp, center))) }
            "grid" -> listOf(Bridges.Family(base, sp, centered(base, sp, center)), Bridges.Family(base + 90, sp, centered(base + 90, sp, center)))
            else -> List(3) { Bridges.Family(base + 120.0 * it, sp, centered(base + 120.0 * it, sp, center, -zUm / Math.sqrt(2.0))) }
        }
    }

    /**
     * [region]'s pieces (outer contours with their holes) split into those narrower than [narrowUm] and the rest (first,
     * second): narrowness judged locally, an opening by half that width keeping what is wide enough and what it removes
     * narrow (a wide area joined to a thin strip keeps its wide part), then each piece left whose mean width (twice its area
     * over its perimeter) is under [narrowUm] narrow too. Pieces of 0.01 mm² or less that the opening removes are dropped.
     */
    fun narrowSplit(region: List<Polygon>, narrowUm: Long): Pair<List<Pair<Polygon, List<Polygon>>>, List<Pair<Polygon, List<Polygon>>>> {
        val core = if (region.isEmpty()) region
            else Offset.offset(Offset.offset(region, -narrowUm / 2, Offset.Join.MITER), narrowUm / 2, Offset.Join.MITER)
        val narrowParts = (if (core.isEmpty()) region else Booleans.difference(region, core))
            .let { Polygons.group(it) }.filter { (o, hs) -> o.signedAreaMm2() + hs.sumOf { it.signedAreaMm2() } > 0.01 }
        val wideRegion = if (narrowParts.isEmpty()) region else Booleans.difference(region, narrowParts.flatMap { (o, hs) -> listOf(o) + hs })
        return Polygons.group(wideRegion).partition { (o, hs) ->
            val area = o.signedAreaMm2() + hs.sumOf { it.signedAreaMm2() }
            val perim = o.perimeterMm() + hs.sumOf { it.perimeterMm() }
            perim > 0 && 2 * area / perim * 1000 < narrowUm
        }.let { (n, w) -> (narrowParts + n) to w }
    }

    /**
     * The width under which a sparse pattern cannot form ([s]' plan.layer.infill.narrow.cells of its cells): a cell is a
     * family's line spacing for lines [widthUm] wide and [hUm] high (each family spaced so the pattern holds its density), or
     * half a gyroid's period (the distance between its neighboring curves).
     */
    fun sparseNarrowUm(s: SliceSettings, widthUm: Long, hUm: Long): Long {
        val families = when (s.sparsePattern) { "grid" -> 2; "cubic" -> 3; else -> 1 }
        val cell = if (s.sparsePattern == "gyroid") Gyroid.periodUm(Walls.spacing(widthUm, hUm).toDouble(), s.sparseDensity) / 2.0
            else Math.round(Walls.spacing(widthUm, hUm) / s.sparseDensity * families).toDouble()
        return Math.round(cell * s.narrowCells)
    }

    /**
     * The point an object's sparse patterns are laid out from (µm): the middle of its outline seen from above, over all its
     * layers, so a symmetric part gets a symmetric pattern (on a grid from the bed's origin, where the lines fell in a part was
     * chance). The same point on every layer, so the pattern stays in line layer to layer; null without an outline.
     */
    fun patternCenter(outlines: List<List<Polygon>>): DoubleArray? {
        var x0 = Long.MAX_VALUE; var y0 = Long.MAX_VALUE; var x1 = Long.MIN_VALUE; var y1 = Long.MIN_VALUE
        for (layer in outlines) for (p in layer) for (k in 0 until p.size) {
            x0 = minOf(x0, p.x(k)); y0 = minOf(y0, p.y(k)); x1 = maxOf(x1, p.x(k)); y1 = maxOf(y1, p.y(k))
        }
        return if (x0 > x1) null else doubleArrayOf((x0 + x1) / 2.0, (y0 + y1) / 2.0)
    }

    /**
     * A family's offset across its lines (Hatch's) so that one of its lines passes through [center] ([shift] further across:
     * cubic's move with height); [shift] alone, from the bed's origin, without a center.
     */
    fun centered(angleDeg: Double, spacingUm: Long, center: DoubleArray?, shift: Double = 0.0): Double {
        val a = Math.toRadians(angleDeg)
        val v = (if (center == null) 0.0 else -Math.sin(a) * center[0] + Math.cos(a) * center[1]) + shift
        return ((v % spacingUm) + spacingUm) % spacingUm
    }
    /** The fills ordered together, nearest-first, inside an island, after its internal solid (see the ordering stage). */
    private val MIXED_FILLS = setOf(Feature.BRIDGE, Feature.INTERNAL_BRIDGE, Feature.SPARSE)
    /**
     * Fills printed as a sweep (monotonic): chains break at splits, blocks go in sweep order. Every solid fill laid as lines
     * (a top, a bottom, internal solid) and ironing: each line laid beside the one before it, all one way across the island's
     * area, however holes or another filament's parts break it.
     */
    private val monotonic = setOf(Feature.TOP, Feature.BOTTOM, Feature.SOLID, Feature.IRONING)

    /** Stage output: outlines after elephant-foot compensation, and each layer's walls. */
    class WallsOut(val effOutlines: List<List<Polygon>>, val walls: List<LayerWalls>)

    /**
     * Stage 1 — walls. Reads: elefant_foot_compensation, wall_loops, wall/first-layer widths, layer heights; variable-width
     * walls also their thresholds, the slicing tolerance (their hysteresis) and the infill's wall overlap (a center line's end
     * reaching into a wall).
     * [wholeFirst]: for one filament's areas of a multi-color object, the WHOLE object's first-layer
     * outline: the squish compensation shrinks the object's outer edge only, never a boundary
     * between two filaments (shrinking both sides would open a gap between the colors).
     * [reference]: walls made only as the whole object's reference for surface classification
     * (multi-color): classic loops, whatever the generator; arachne's center lines are not used there.
     * [onBed]: layers that follow the underside: where the first layer lies on the bed; over
     * the hollow it is in the air, nothing spreads it, so the squish compensation shrinks only the edge on the bed.
     * [whole]: for one filament's areas of a multi-color object, per layer the WHOLE object's cut: where these areas' edge is
     * not the object's surface but another part beside them (a thin area's spot left bare there is a hole between walls).
     * [bareBeside]: per layer, the ground the other filaments' walls leave bare beside these areas (Walls.bare), a pocket of
     * these areas' thin areas judged with it (Walls.arachne's bareBeside); a layer with none is [prior]'s, when given.
     */
    fun walls(s: SliceSettings, outlines: List<List<Polygon>>, layerTopsUm: LongArray, wholeFirst: List<Polygon>? = null, reference: Boolean = false,
              onBed: List<Polygon>? = null, progress: Progress = Progress.NONE,
              /** The settings this stage reads, as text (IncrementalSlicer's WALL_KEYS): the layer cache's settings part; every setting read so far by default. */
              settingsKey: String = s.key(), whole: List<List<Polygon>>? = null,
              bareBeside: List<List<Polygon>>? = null, prior: WallsOut? = null,
              /** [whole]'s layers shrunk, kept for the object's other filaments' walls. */
              insets: Walls.Insets? = whole?.let { Walls.Insets(it) }): WallsOut {
        val hs = heights(layerTopsUm)
        val sk = settingsKey
        // layers are independent here: all cores, results in layer order; each layer's walls kept (LayerCache) by what they read
        val per = Parallel.map(outlines.size, progress.Counter("walls", outlines.size)) { i ->
            val first = i == 0
            val beside = bareBeside?.get(i).orEmpty()
            if (prior != null && beside.isEmpty()) return@map prior.effOutlines[i] to prior.walls[i]
            val kb = LayerCache.Builder("walls").text(sk).text(first).text(reference).text(hs[i]).polys(outlines[i])
            if (whole != null) kb.text("whole").polys(whole[i])
            if (beside.isNotEmpty()) kb.text("bare beside").polys(beside)
            if (first) kb.text(wholeFirst != null).polys(wholeFirst ?: emptyList()).text(onBed != null).polys(onBed ?: emptyList())
            LayerCache.get(kb.build(), { r: Pair<List<Polygon>, LayerWalls> -> LayerCache.bytesOfPolys(r.first) + r.second.walls.sumOf { LayerCache.bytesOfPolys(it) } + LayerCache.bytesOfPolys(r.second.inner) + r.second.center.sumOf { it.xy.size * 16L } }, s) {
            val o = if (first && s.elephantFootUm > 0) {
                if (onBed != null) Booleans.union(Offset.offset(outlines[i], -s.elephantFootUm), Booleans.difference(outlines[i], onBed))
                else if (wholeFirst == null) Offset.offset(outlines[i], -s.elephantFootUm)
                else if (outlines[i].isEmpty()) outlines[i]
                else Booleans.intersection(outlines[i], Offset.offset(wholeFirst, -s.elephantFootUm))
            } else outlines[i]
            val h = hs[i]
            val (wo, wi) = if (first) s.firstLayerWidthUm to s.firstLayerWidthUm else s.outerWallWidthUm to s.innerWallWidthUm
            o to when (if (reference) "classic" else s.wallGenerator) {
                "classic" -> Walls.generate(o, s.wallLoops, wo, wi, h)
                "arachne" -> Walls.arachne(o, s.wallLoops, wo, wi, h, s.minBeadUm, s.minFeatureUm, s.minLengthFactor, s.transitionLengthUm,
                    s.wallCornerMinDeg, s.wallCornerTurnDeg,
                    toleranceUm = s.resolutionUm, endOverlap = s.infillWallOverlap, maxBeadUm = s.maxBeadFor(wi),
                    surface = whole?.get(i)?.let { if (first && s.elephantFootUm > 0) Offset.offset(it, -s.elephantFootUm) else it },
                    surfaceInset = if (insets == null || (first && s.elephantFootUm > 0)) null else { d -> insets.at(i, d) }, bareBeside = beside)
                else -> error("wall style '${s.wallGenerator}' is not known (fixed_width or variable_width; classic or arachne in another slicer's file)")
            }
            }
        }
        return WallsOut(per.map { it.first }, per.map { it.second })
    }

    /** Stage 2 — regions. Reads: top/bottom shell layers (+ stage 1). */
    fun regions(s: SliceSettings, w: WallsOut, shells: ShellCounts? = null, progress: Progress = Progress.NONE, settingsKey: String = s.key()): List<LayerRegions> =
        solidAtFull(s, Regions.classify(w.effOutlines, w.walls.map { it.inner }, s.topLayers, s.bottomLayers,
            topAt = shells?.top, bottomAt = shells?.bottom, progress = progress, settingsKey = settingsKey))

    /** Top / bottom shell layers counted layer by layer, for layers of varying height. */
    class ShellCounts(val top: IntArray, val bottom: IntArray)

    /**
     * Shell layers per layer when layer heights vary (adaptive layers): layer i is in the top shell
     * where the part ends within top[i] layers above it — the fewest layers ABOVE i that are together
     * plan.layer.top.thickness thick, so layer i is solid exactly when less than that thickness of the
     * part lies above it (the surface layer counts toward the shell, layer i's own height does not:
     * counting it would leave the shell up to a layer short, a top of 0.75 mm where 0.8 mm is asked for).
     * The bottom likewise downward. With equal heights this is
     * [SliceSettings.topLayers] / [SliceSettings.bottomLayers] everywhere.
     */
    fun shellCounts(s: SliceSettings, layerTopsUm: LongArray): ShellCounts {
        val hs = heights(layerTopsUm); val n = hs.size
        fun count(i: Int, dir: Int, thick: Long): Int {
            var k = 0; var sum = 0L; var j = i + dir
            while (j in 0 until n && sum < thick) { sum += hs[j]; k++; j += dir }
            // the stack ends before the thickness is reached: reach one past it (nothing there = exposed)
            return if (sum < thick) k + 1 else k
        }
        return ShellCounts(IntArray(n) { count(it, +1, s.topShellThicknessUm) }, IntArray(n) { count(it, -1, s.bottomShellThicknessUm) })
    }

    /**
     * Sparse infill at 100 % density is solid infill: the region is printed as internal solid, with the solid line width
     * and pattern.
     */
    /**
     * Sparse infill that becomes internal solid: all of it at 100 % density, else each connected
     * piece smaller than plan.layer.infill.area.min: a small island's interior is laid solid, not as sparse stubs.
     */
    private fun solidAtFull(s: SliceSettings, r: List<LayerRegions>): List<LayerRegions> = r.map { l ->
        if (l.sparse.isEmpty()) l
        else if (s.sparseDensity >= 1.0) LayerRegions(l.inner, l.topSurface, l.bottomSurface, Booleans.union(l.internalSolid, l.sparse), emptyList())
        else if (s.minSparseAreaMm2 <= 0.0) l
        else {
            val small = Polygons.group(l.sparse).filter { (o, hs) -> o.signedAreaMm2() + hs.sumOf { it.signedAreaMm2() } < s.minSparseAreaMm2 }
                .flatMap { (o, hs) -> listOf(o) + hs }
            if (small.isEmpty()) l
            else LayerRegions(l.inner, l.topSurface, l.bottomSurface,
                if (l.internalSolid.isEmpty()) Booleans.normalize(small) else Booleans.union(l.internalSolid, small),
                Booleans.difference(l.sparse, small))
        }
    }

    /**
     * The whole object's layers, for one filament's share of a multi-color object: what the
     * filament's paths rest on, are covered by, and bridge over is the WHOLE object, not the
     * filament alone (a deck of one color on a hull of another is not an overhang).
     * [sparse]: per layer, the sparse infill ACTUALLY printed there — every filament's sparse
     * region (they do not overlap) — for "is this solid laid over sparse?" (internal bridges).
     * Known only once the filaments' regions exist; [paths] requires it.
     */
    class Whole(val outlines: List<List<Polygon>>, val w: WallsOut, val sparse: List<List<Polygon>>? = null,
                /** Per layer: the sparse line families printed there by any part (internal bridges are laid across them). */
                val sparseFamilies: List<List<Bridges.Family>>? = null) {
        /** As in [paths]: layer 0 supports its true outline. */
        val asPrinted: List<List<Polygon>> = w.effOutlines.mapIndexed { k, o -> if (k == 0) outlines[0] else o }
    }

    /**
     * Stage 2 for one filament's areas ([w] = its walls): surfaces judged against the [whole] object.
     * [selfCover]: per layer, where one of these areas' own parts carries on to the next layer (a top
     * surface runs under the OTHER parts standing on it: plan.layer.top.under_parts).
     */
    fun regions(s: SliceSettings, w: WallsOut, whole: Whole, shells: ShellCounts? = null, selfCover: List<List<Polygon>>? = null, progress: Progress = Progress.NONE,
                settingsKey: String = s.key(), /** the whole object's cores, kept for its other filaments' areas (same [whole] walls and shell layers) */
                cores: Regions.Cores = Regions.Cores(whole.w.effOutlines.size)): List<LayerRegions> =
        solidAtFull(s, Regions.classify(whole.w.effOutlines, w.walls.map { it.inner }, s.topLayers, s.bottomLayers,
            coverInners = whole.w.walls.map { it.inner }, topAt = shells?.top, bottomAt = shells?.bottom, topUnderParts = s.topUnderParts, selfCover = selfCover,
            topLineUm = s.topWidthUm, progress = progress, settingsKey = settingsKey, cores = cores))

    /** The gap kept over support (µm of empty layers, whatever their heights: Supports.Gap.top, Supports.Gap.keptUm). */
    fun supportTopGapUm(s: SliceSettings): Long = Supports.Gap.top(s).keptUm(s.layerHeightUm)

    /**
     * What a layer is laid onto besides the layer below, by the layer: a planned insert's cover ([covers], boxes whose z0 is
     * the insert's top) on the first layer whose bottom is at or above it, and [standsOn] as given.
     */
    fun coverAt(covers: List<Supports.Box>, standsOn: Map<Int, List<Polygon>>, layerTopsUm: LongArray): Map<Int, List<Polygon>> = if (covers.isEmpty() && standsOn.isEmpty()) emptyMap() else {
        val hs0 = heights(layerTopsUm)
        (covers.mapNotNull { c -> layerTopsUm.indices.firstOrNull { i -> layerTopsUm[i] - hs0[i] >= c.z0 - 1 }?.let { it to c.polygon() } } +
            standsOn.entries.flatMap { (i, ps) -> ps.map { i to it } })
            .groupBy({ it.first }, { it.second }).mapValues { (_, ps) -> Booleans.union(ps, emptyList()) }
    }

    /**
     * The object's support by the settings, one per layer: a roof of interface under each face and a sparse body straight
     * down under it, plymeld's one style (Supports.generate), kept off the model it stands on. [printed]: the object's
     * layers; [regions]: where support goes (null = everywhere it is needed); [covered]: [coverAt]. [walls]: every part's
     * walls, whose lines may reach past the outline, and [wavesUnder] the first layer no wave overhang is laid on; where
     * support comes too near what the model lays outside its outlines, it is made again clear of it ([Beyond]). Without
     * [walls] their lines are not read (the plan, before there are any). What the slice lays, and what the plan reads the
     * spots by (IncrementalSlicer.supportReading).
     */
    fun supportOf(s: SliceSettings, printed: List<List<Polygon>>, layerTopsUm: LongArray, regions: Supports.Regions?, covered: Map<Int, List<Polygon>>,
                  walls: List<WallsOut> = emptyList(), wavesUnder: Int = Int.MAX_VALUE): Supports.Generated {
        val hs = heights(layerTopsUm)
        var beyond: Map<Int, List<Polygon>> = emptyMap()
        while (true) {
            val sp = supportParams(s, regions, covered, beyond)
            val gen = Supports.generated(printed, hs, sp, layerTopsUm)
            beyond = Beyond.near(gen, printed, layerTopsUm, sp, { Beyond.waveThickUm(s) }, walls.map { it.walls }) { i ->
                if (i >= wavesUnder) emptyList() else waveArea(s, printed, layerTopsUm, covered, gen.faces[i], i) } ?: return gen
        }
    }

    /** The object's support where its settings and [support] (the plan's spots) want any ([supportRegions], [supportOf]); null: none is laid. */
    fun objectSupport(s: SliceSettings, support: Supports.Regions?, printed: List<List<Polygon>>, layerTopsUm: LongArray, covered: Map<Int, List<Polygon>>,
                      walls: List<WallsOut>, wavesUnder: Int = Int.MAX_VALUE): Supports.Generated? =
        if (!supportOn(s, support)) null else supportOf(s, printed, layerTopsUm, supportRegions(s, support), covered, walls, wavesUnder)

    /** Whether support is laid: the switch (plan.support.enabled, a lock), or, unset, the plan's spots ([support]). */
    fun supportOn(s: SliceSettings, support: Supports.Regions?): Boolean = s.enableSupport ?: (support?.any == true)

    /**
     * Where support goes. The switch is a lock: on = everywhere (and every downward face of a locked box), off = nowhere,
     * unset = the plan's spots: the chosen boxes, and the locked ones (a region's support = "always", or "where_needed":
     * the overhang in it alone); never in a blocked box (a region's support = "never"). null = everywhere.
     */
    fun supportRegions(s: SliceSettings, support: Supports.Regions?): Supports.Regions? = when {
        support == null -> null
        s.enableSupport == true -> if (support.locked.isEmpty() && support.blocked.isEmpty() && support.needed.isEmpty()) null else Supports.Regions(null, support.locked, support.blocked, support.needed)
        else -> support
    }

    /** Whether layer [i]'s undersides over air may be grown as wave overhangs: the technique on, in its heights. */
    private fun wavesAt(s: SliceSettings, layerTopsUm: LongArray, hUm: Long, i: Int) = s.waveOverhang && i > 0 && (s.undersideFromUm.let { it == null || layerTopsUm[i] > it + 1 }) &&
        (s.undersideToUm.let { it == null || layerTopsUm[i] - hUm < it - 1 })

    /**
     * Wave overhang, support, or nothing: of [area] on a layer [hUm] thick, what lies over air (beyond [anchor], what is
     * printed under it, and [cover]) and is grown as waves. A piece support holds up ([held]: the faces it is laid under) is
     * the support's; a span (every bridge line landing on what is printed at both ends: between two pillars, a hole's roof)
     * stays a bridge; only what hangs off one side is grown as waves.
     */
    private fun wavePieces(s: SliceSettings, area: List<Polygon>, anchor: List<Polygon>, cover: List<Polygon>?, held: List<Polygon>, hUm: Long): List<Polygon> {
        var overAir = Booleans.difference(area, anchor)
        cover?.let { overAir = Booleans.difference(overAir, it) }
        if (overAir.isEmpty()) return overAir
        val bw0 = s.nozzleDiameterUm
        val under = plymeld.geom.PointLocator(anchor)
        return Polygons.group(overAir).filter { (o, hs0) ->
            val piece = listOf(o) + hs0
            (held.isEmpty() || Booleans.intersection(piece, held).isEmpty()) && !Bridges.spanned(piece, under, Walls.spacing(bw0, hUm), bw0)
        }.flatMap { (o, hs0) -> listOf(o) + hs0 }
    }

    /**
     * The area layer [i]'s wave overhangs' beads cover, on the whole object's layers ([wavePieces]), as wide as they are thick
     * ([Beyond]), the first one's overlap with the material it grows from included; empty: none is laid.
     */
    fun waveArea(s: SliceSettings, printed: List<List<Polygon>>, layerTopsUm: LongArray, covered: Map<Int, List<Polygon>>, held: List<Polygon>, i: Int): List<Polygon> {
        val h = layerTopsUm[i] - (if (i > 0) layerTopsUm[i - 1] else 0L)
        if (printed[i].isEmpty() || !wavesAt(s, layerTopsUm, h, i)) return emptyList()
        val pieces = wavePieces(s, printed[i], printed[i - 1], covered[i], held, h)
        if (pieces.isEmpty()) return pieces
        val r = WaveFronts.region(pieces, WaveFronts.overhangParams(s))
        if (r.isEmpty()) return r
        val wider = maxOf(0L, Beyond.waveThickUm(s) - s.nozzleDiameterUm) / 2
        val over = Booleans.intersection(Offset.offset(r, wider + s.waveOverlapUm), printed[i - 1])
        return Offset.offset(r, wider).let { if (over.isEmpty()) it else Booleans.union(it, over) }
    }

    /** What the generator reads support by ([supportOf]), from the settings. */
    fun supportParams(s: SliceSettings, regions: Supports.Regions?, covered: Map<Int, List<Polygon>>, beyond: Map<Int, List<Polygon>> = emptyMap(),
                      /** The narrowest face supported: plan.support.column.width, unset two support lines. */
                      minWidthUm: Long = s.supportMinWidthUm ?: (2 * s.supportWidthUm)): Supports.Params =
        Supports.Params(
            // plymeld's rules: one support line clear of the object to the
            // side, so a line of support never fuses to the wall it runs along (plan.support.gap.side when set); the gaps
            // over support and under it (Supports.Gap); how they are kept, Supports.Clearance
            Math.round(s.overhang.stepMm * 1000), supportSideGapUm(s),
            supportTopGapUm(s),
            s.supportInterfaceTop, s.supportInterfaceBottom, s.supportOnPlateOnly, s.supportWidthUm, regions, covered,
            // plymeld's rule (Supports.dropSpecks): nothing narrower than a column, two support lines (the narrowest
            // body whose loop closes with room inside it), is supported; plan.support.column.width when set
            minWidthUm = minWidthUm, grid = Supports.Laying.of(s).grid(s.supportAngleDeg),
            bottomGapUm = Supports.Gap.bottom(s).keptUm(s.layerHeightUm), firstLineWidthUm = s.firstLayerWidthUm, beyond = beyond, interfaceSpacingUm = s.supportInterfaceSpacingUm)

    /** The gap kept between support and the model's side (µm): plan.support.gap.side, unset one support line. */
    fun supportSideGapUm(s: SliceSettings): Long = s.supportXyUm ?: s.supportWidthUm

    /**
     * One layer's support [sup] as lines, [h] µm thick: the body's loop, its lines, and the interface, by the settings'
     * pitches and angle ([laying], [grid]: Supports.Laying). [first]: the first layer, laid at its own line width.
     */
    fun supportPaths(s: SliceSettings, sup: LayerSupport, first: Boolean, h: Long, laying: Supports.Laying, grid: Supports.Grid): List<ToolPath> {
        val paths = ArrayList<ToolPath>()
        // support lines: base at support_angle, interfaces perpendicular; pitch = gap + width
        val w = if (first) s.firstLayerWidthUm else s.supportWidthUm
        fun lines(region: List<Polygon>, feature: Feature, pitchUm: Long, hatch: (List<Polygon>) -> Pair<LongArray, IntArray>) {
            if (region.isEmpty()) return
            val (segs, idx) = hatch(region)
            // every line is kept, however short: a filter dropping lines under two widths would also drop the
            // interface under small faces and the body under them, leaving them unsupported. Small dabs of
            // support want a filter on the overhang REGIONS, never per line
            for (chain in plymeld.geom.Linker.link(segs, idx, region, 3 * pitchUm)) paths.add(ToolPath(feature, chain, false, w, h))
        }
        for (loop in sup.walls) paths.add(ToolPath(Feature.SUPPORT, loop.xy, true, w, h))   // the body: its loop first
        // the body's lines on its grid (one phase on every layer: Hatch's lines are fixed in the plate's frame), at the
        // support line's pitch on the first layer too, so each line lies on the same line of the layer below
        // (Supports.Laying: the pitches the search's estimate of support's plastic reads too)
        lines(sup.base, Feature.SUPPORT, grid.pitchUm, grid::lines)
        // interface: a solid layer for the object to rest on, lines at bead contact like any solid
        // fill, across the body's; plan.support.interface.spacing when set
        val itfPitch = laying.interfacePitchUm(w, h)
        // (the roof's with one more line in each strip those miss: what the generator reads it to hold)
        lines(sup.interfaceTop, Feature.SUPPORT_INTERFACE, itfPitch) { r -> Supports.interfaceLines(r, grid.angleDeg + 90, itfPitch, w) }
        lines(sup.interfaceBottom, Feature.SUPPORT_INTERFACE, itfPitch) { r -> Hatch.indexed(r, grid.angleDeg + 90, itfPitch) }
        return paths
    }

    fun plan(s: SliceSettings, outlines: List<List<Polygon>>, layerTopsUm: LongArray): List<LayerPlanOut> {
        val w = walls(s, outlines, layerTopsUm)
        return paths(s, outlines, w, regions(s, w), layerTopsUm)
    }

    /**
     * Stage 3 — toolpaths: brim, wall paths, bridges, infill, ordering. Reads the infill/bridge/brim settings.
     * [whole]: set when these are one filament's areas of a multi-color object; judgements about
     * the layer below/above then read the whole object. [objectWide]: whether this call also makes
     * the object's brim and supports (once per object, not per filament). [onBed]: as for [walls]; the first layer's
     * bottom over the hollow is bridged, anchored on the bed.
     */
    fun paths(s: SliceSettings, outlines: List<List<Polygon>>, w: WallsOut, regions: List<LayerRegions>, layerTopsUm: LongArray,
              whole: Whole? = null, objectWide: Boolean = true, onBed: List<Polygon>? = null,
              /** By layer, what a bridge in it is anchored on, where that is not the layer below (a lifted bridge's first layer). */
              bridgeAnchors: Map<Int, List<Polygon>> = emptyMap(),
              /**
               * A lifted bridge's layers all along its bridge, no lines crossing it: from its first layer up, every fill (bottom,
               * solid) at that layer's bridge angle; its top surface keeps its usual angle.
               */
              alongBridge: Boolean = false,
              /**
               * Where support goes when it is decided per spot (the plan's SupportPlan): the chosen boxes and
               * the locked ones; null = the switch alone decides (plan.support.enabled), as before.
               */
              support: Supports.Regions? = null,
              /**
               * Planned inserts: boxes in the placed frame whose z0 is the insert's top. The first layer whose bottom is at
               * or above z0 is laid onto the insert within the box: its bottom surface there as a bottom surface, not a bridge,
               * and the box counts as printed under it (no support in the socket, no overhang over it).
               */
              covers: List<Supports.Box> = emptyList(), progress: Progress = Progress.NONE,
              /**
               * By layer, what else it is laid onto, as [covers]: printed material that is not one of these layers (several
               * lifted bridges' strips, printed in their own bands, under the flat layers above their ends).
               */
              standsOn: Map<Int, List<Polygon>> = emptyMap(),
              /**
               * A curved band's top surface: the model's height (mm) at (x, y) in mm, to lay its top uphill
               * (plan.technique.curved.top_order = "uphill"); null without a curved band.
               */
              surfaceTop: ((Double, Double) -> Double)? = null,
              /**
               * A lifted bridge's first layer as laid: its height (mm) at (x, y) in mm, to space its waved lines evenly along it
               * (plan.technique.bridge.wave.spacing = "even"); null without a lifted bridge (the lines are spaced from above).
               */
              bridgeTop: ((Double, Double) -> Double)? = null,
              /**
               * Per layer, areas planned for what the layers round them read (shells, bridges, overhangs) but not laid here: a curved
               * island's loops above its start, printed in its own layers (IncrementalSlicer); a path starting inside one is left out
               * before the layer is ordered, and the ironing, whose area is the layer's exposed top walls included, and the lines in
               * the ground the fills leave (FillGaps) stop short of them as of the layer's edges (a line running on into one would be laid at the flat layer's height over ground its
               * island's layers print). Null or empty: every path is laid.
               */
              omit: List<List<Polygon>>? = null,
              /** Whether the fill right over a wave overhang's beads is laid as their cover ([WaveCover]); false: as anywhere, the control. */
              waveCover: Boolean = true,
              /**
               * For one part of several ([whole]): per layer, the object's other parts beside these areas, as they are laid (the
               * other groups' areas: MultiFilament.otherParts). Read where a part's own lines are judged against the parts beside it
               * ([near]). Null: none (an object of one part).
               */
              otherParts: ((Int) -> List<Polygon>)? = null,
              /**
               * For one part of several ([whole]): the object's support, made once for all of them ([objectSupport]): laid with
               * the [objectWide] part's paths, and read by every part for what it holds up. Null: made here where [objectWide].
               */
              objectSupport: Supports.Generated? = null,
              /** The settings this stage reads, as text (IncrementalSlicer's PATH_KEYS): the layer cache's settings part. */
              settingsKey: String = s.key()): List<LayerPlanOut> {
        val n = outlines.size
        // the bridge's direction, as its first layer's bridge lines choose it (Bridges.bestAngle over the largest piece), for every
        // layer from there up
        val fillAngle: Map<Int, Double> = if (!alongBridge || bridgeAnchors.isEmpty()) emptyMap() else {
            val i0 = bridgeAnchors.keys.min()
            val bw = s.nozzleDiameterUm
            val h0 = layerTopsUm[i0] - (if (i0 > 0) layerTopsUm[i0 - 1] else 0L)
            val region = Booleans.intersection(Offset.offset(regions[i0].bottomSurface, 2 * bw), regions[i0].inner)
            val piece = Polygons.group(region).maxByOrNull { (o, _) -> Math.abs(o.signedAreaMm2()) }
            if (piece == null) emptyMap() else {
                val a = Bridges.bestAngle(listOf(piece.first) + piece.second, bridgeAnchors.getValue(i0), Walls.spacing(bw, h0), bw)
                (i0 until n).associateWith { a }
            }
        }
        // a lifted bridge's fill aligned with its span (plan.technique.bridge.fill_angles = "span", the default; bridges only, sparse
        // infill included, ending with lines along the span on top): from its first layer up, the solid, sparse, and top fill at its span's
        // direction (as its first layer's bridge lines choose it, fill_along's) and at right angles to it, layer by layer,
        // counted from the top so its top layer runs along the span; the base angle of a grid's or cubic's families, the span
        val spanBase: Map<Int, Double> = if (alongBridge || bridgeAnchors.isEmpty() || !s.bridgeFillSpan) emptyMap() else {
            val i0 = bridgeAnchors.keys.min()
            val bw = s.nozzleDiameterUm
            val h0 = layerTopsUm[i0] - (if (i0 > 0) layerTopsUm[i0 - 1] else 0L)
            val region = Booleans.intersection(Offset.offset(regions[i0].bottomSurface, 2 * bw), regions[i0].inner)
            val piece = Polygons.group(region).maxByOrNull { (o, _) -> Math.abs(o.signedAreaMm2()) }
            if (piece == null) emptyMap() else {
                val a = Bridges.bestAngle(listOf(piece.first) + piece.second, bridgeAnchors.getValue(i0), Walls.spacing(bw, h0), bw)
                (i0 until n).associateWith { a }
            }
        }
        /** A bridge layer's own fill angle under fill_angles = "span": the span, or across it, so the top layer (n - 1) is along it. */
        fun spanAngle(k: Int): Double? = spanBase[k]?.let { it + 90.0 * ((n - 1 - k) % 2) }
        val walls = w.walls
        val effOutlines = w.effOutlines
        // What the NEXT layer rests on: the first layer is printed shrunk by the squish compensation
        // precisely so that the bed spreads it back to the true outline, so layer 0 supports its true
        // outline (judged against the shrunk outline, layer 1's whole outer wall would read as overhang).
        val asPrinted: List<List<Polygon>> = effOutlines.mapIndexed { k, o -> if (k == 0) outlines[0] else o }
        // planned inserts: by the layer laid onto each insert (the first whose bottom is at or above the insert's top), the
        // insert's cover: what that layer stands on there (its bottom a surface, not a bridge; no overhang for support). Not
        // merged into the printed layers: the cover is under the roof, not material of the layer below (which would then
        // overhang the socket itself)
        val coverAt: Map<Int, List<Polygon>> = coverAt(covers, standsOn, layerTopsUm)
        // the object as a whole: what is below / above (== this object's own layers with one filament)
        val allPrinted = whole?.asPrinted ?: asPrinted
        val allOutlines = whole?.outlines ?: outlines
        val allEff = whole?.w?.effOutlines ?: effOutlines
        val allSparse: List<List<Polygon>> = if (whole == null) regions.map { it.sparse } else requireNotNull(whole.sparse) { "the whole object's printed sparse infill is needed" }
        val out = ArrayList<LayerPlanOut>(n)
        // the body's lines (plan.support.angle, plan.support.spacing plus the line's width): laid by it below, and the body's
        // edge beside its roof kept on one of them (Supports.generate); read only where support is laid, so a job without
        // support does not list these settings as used
        val supportLaying by lazy { Supports.Laying.of(s) }
        val supportGrid by lazy { supportLaying.grid(s.supportAngleDeg) }
        // the support, and the faces it holds up, which no wave overhang is laid over
        val made = objectSupport ?: if (!objectWide) null else objectSupport(s, support, allPrinted, layerTopsUm, coverAt, listOf(w), bridgeAnchors.keys.minOrNull() ?: Int.MAX_VALUE)
        val supports: List<LayerSupport>? = if (objectWide) made?.layers else null
        fun heldFaces(i: Int): List<Polygon> = made?.faces?.get(i).orEmpty()
        var endX = 0L; var endY = 0L
        val hs = heights(layerTopsUm)
        // the sparse patterns laid out from the object's middle (the whole object's for one filament's areas)
        val sparseCenter = patternCenter(whole?.outlines ?: outlines)
        val sk = settingsKey
        // The hidden core in thicker layers (layer heights per region in their simplest case; plan.technique.flat.core.layers): from the second layer
        // up, layers in groups of that many (fewer where their heights would pass the tool's thickest layer); the sparse
        // infill a group's layers all share is laid ONCE, on the group's last layer, the group's height thick; each layer's
        // sparse outside the shared region is laid on its own layer as before. Nothing else is moved: within the shared
        // region every layer of the group prints sparse infill only (regions do not overlap), so no wall or solid stands on
        // what is skipped, and the solid above the core stands on its top at a layer top. The first layer stands alone.
        val coreLast = IntArray(n) { -1 }                 // by layer: the last layer of its core group (-1: none)
        val coreRegion = HashMap<Int, List<Polygon>>()    // by a group's last layer: the shared sparse region
        val coreHeight = HashMap<Int, Long>()             // by a group's last layer: the group's height (um)
        if (s.coreLayers > 1) {
            val maxH = requireNotNull(s.maxLayerHeightUm) { "the hidden core in thicker layers (plan.technique.flat.core.layers > 1) needs hardware.tool.<key>.layer.height.max" }
            var i = 1
            while (i < n) {
                var j = i; var sum = 0L
                while (j < n && j - i < s.coreLayers && sum + hs[j] <= maxH) { sum += hs[j]; j++ }
                if (j == i) { i++; continue }
                if (j - i >= 2) {
                    var shared = regions[i].sparse
                    for (k in i + 1 until j) if (shared.isNotEmpty()) shared = Booleans.intersection(shared, regions[k].sparse)
                    // slivers narrower than two sparse lines would be stubs: left to the layers
                    if (shared.isNotEmpty()) shared = Offset.offset(Offset.offset(shared, -s.sparseWidthUm), s.sparseWidthUm)
                    // and so is what is too narrow for the core's own pattern to form (narrowSplit, at the group's height): hatched,
                    // a narrow core between the pattern's lines got no line on any of the group's layers, a hollow inside the walls;
                    // left to the layers, each lays it by the narrow rule (plan.layer.infill.narrow.fill)
                    if (shared.isNotEmpty()) shared = narrowSplit(shared, sparseNarrowUm(s, s.sparseWidthUm, sum)).second.flatMap { (o, hs) -> listOf(o) + hs }
                    if (shared.isNotEmpty()) { for (k in i until j) coreLast[k] = j - 1; coreRegion[j - 1] = shared; coreHeight[j - 1] = sum }
                }
                i = j
            }
        }
        // Paths of each layer depend only on inputs: built on all cores. Ordering is sequential
        // (each layer starts where the previous one ended).
        class Built(val paths: List<ToolPath>, val dropped: Double)
        // which wall loop points lie on an edge hanging over the layer below: no seam there when the loop has another place
        // (Overhangs.seamOverhangs); layers are independent here
        val seamOver: List<List<List<BooleanArray>>?> = Parallel.map(n, progress.Counter("seams", n)) { i ->
            if (i == 0) null else Overhangs.seamOverhangs(walls[i].walls, allPrinted[i - 1], s.outerWallWidthUm, hs[i]) }
        // seams at corners, or at the back (plan.seam = back), in line with the layer below (Seams): placed in layer order,
        // each from the layer below, before the layers' paths are built in parallel
        val seamVis = if (!s.seamLeastVisible) null else plymeld.core.decide.Visibility.of(s)
        // the shelf a seam sits on (SeamScar.shelfMm), from the layer below's outer walls as seam_scar reads it: for the
        // least-visible placement and the per-loop scarf rule
        val shelfReach = plymeld.core.SeamScar.shelfReachMm(plymeld.core.decide.Visibility.of(s))
        val belowWalls = List(n) { i -> lazy { SeamScar.Below(walls[i].walls.getOrNull(0).orEmpty().filter { it.size >= 3 }) } }
        val outerHalfMm = s.outerWallWidthUm / 2000.0
        fun shelfAt(i: Int): ((Long, Long) -> Double)? =
            if (i == 0 || shelfReach <= 0) null else { val b = belowWalls[i - 1].value; { x, y -> SeamScar.shelfMm(x, y, b, outerHalfMm, shelfReach) } }
        // the object's other parts on each layer ([otherParts]), for one part of several. Not the whole object less this part:
        // the whole is closed (method.slicing.close_gaps), and along a part's open edges the closing leaves hairline slivers
        // outside it (round a 20 mm round base, 13 of them, each under 0.001 mm²), which read as another part covering 18 of
        // the 97 points of its open outer wall (MultiFilament.otherParts)
        val otherPartsAt = List(n) { i -> lazy { otherParts?.invoke(i).orEmpty() } }
        /**
         * Per layer, whether another part covers a closed outer wall's point ([near] within one outer-wall line): its seam
         * there is hidden and gets a point seam, not a scarf (plan.technique.scarf_seam.covered = point); null = none can be
         * (an object of one part, or covered seams scarfed as any).
         */
        val coveredAt = List(n) { i -> lazy { if (otherParts == null || !s.scarfCoveredPoint) null
            else near(otherPartsAt[i].value, if (i == 0) s.firstLayerWidthUm else s.outerWallWidthUm) } }
        val rampUm: Long = if (s.scarf == "none") 0L else s.scarfLengthUm ?: 0L
        val seams = Seams.alignAll(walls.map { it.walls }, if (s.seamCorners || s.seamLeastVisible) s.seamCornerDeg else null, seamOver, back = s.seamBack,
            spanUm = { i, k -> 2.0 * (if (i == 0) s.firstLayerWidthUm else if (k == 0) s.outerWallWidthUm else s.innerWallWidthUm) },
            leastVisible = s.seamLeastVisible,
            vis = seamVis,
            cornerShare = if (s.seamLeastVisible) s.seamCornerShare else 1.0,
            // what hides a point nearby, from the layers' outer walls, its viewing directions by quadrant: the WHOLE object's for
            // one part of several ([whole]): a part's edge against another part (an inlay against the base it sits in)
            // is covered by it, not an open wall; read as open, the seams would go to corners on the visible face instead
            exposure = seamVis?.exposure((whole?.w?.walls ?: walls).map { it.walls.getOrNull(0).orEmpty() }, layerTopsUm),
            shelfOf = { i -> shelfAt(i) },
            // a scarf seam's ramp is seen as well as its start (plan.technique.scarf_seam.*)
            rampUm = rampUm, rampOffCorners = s.scarf == "smooth",
            scarfShare = s.seamScarfShare,
            // and a start another part covers as the point seam it is laid as
            coveredOf = if (rampUm > 0) { i -> coveredAt[i].value } else null)
        /** Whether layer [i]'s undersides over air are grown as wave overhangs: the technique on, in its heights, below a lifted bridge's layers. */
        fun wavesOn(i: Int) = wavesAt(s, layerTopsUm, hs[i], i) && (bridgeAnchors.isEmpty() || i < bridgeAnchors.keys.min())
        // each layer's wave overhangs (a lifted bridge's waved first layer is laid by its own rules, below), read by the layer
        // itself and by the one over it, which covers them (WaveCover): null where it has none
        val wavedAt: List<Lazy<WavePaths.Laid?>> = List(n) { i -> lazy {
            if (!wavesOn(i)) return@lazy null
            val anchor = allPrinted[i - 1]
            val overAir = wavePieces(s, effOutlines[i], anchor, coverAt[i], heldFaces(i), hs[i])
            // the one generator (the filament plate's waved shelves are laid with it too)
            if (overAir.isEmpty()) null else WavePaths.lay(overAir, anchor, WaveFronts.overhangParams(s)).takeIf { it.beads.isNotEmpty() }
        } }
        val builtAll = Parallel.map(n, progress.Counter("paths", n)) { i ->
            // what this layer's paths are built from (LayerCache): its own walls, regions and outline, the layer below's printed
            // and sparse areas, the layer above's outline (ironing), its seams, support, cover, anchors and core, the settings,
            // the object's middle its sparse lines are laid out from (patternCenter: the whole object's, not this layer's), and
            // for one part of several the other parts on this layer
            val kb = LayerCache.Builder("paths").text(sk).text(i).text(hs[i]).text(layerTopsUm[i]).text(objectWide).text(alongBridge)
                .text(sparseCenter?.joinToString(","))
                .text(coreLast[i]).text(coreLast[i].takeIf { it >= 0 }?.let { coreHeight[it] }).text(fillAngle[i])
                .polys(effOutlines[i]).text(walls[i].walls.map { it.size })
            for (ws0 in walls[i].walls) kb.polys(ws0)
            for (lv in walls[i].loopWidths) for (wa in lv) if (wa != null) kb.longs(wa)
            // (and the line each was joined as with its stubs, which the rule for a dot beside another part reads)
            for (c in walls[i].center) { kb.longs(c.xy).longs(c.widths); c.withStubs?.let { kb.text("stubs").longs(it.xy).longs(it.widths) } }
            regions[i].let { r -> kb.polys(r.inner).polys(r.topSurface).polys(r.bottomSurface).polys(r.internalSolid).polys(r.sparse) }
            seams.getOrNull(i)?.let { ls -> kb.text("seams"); for (k in ls) { kb.text(k.size); for (p in k) kb.text(p.atCorner).longs(p.loop.xy) } } ?: kb.text("noseams")
            seamOver[i]?.let { so -> kb.text("over"); for (k in so) { kb.text(k.size); for (b in k) kb.flags(b) } } ?: kb.text("noover")
            if (i > 0) {
                kb.polys(allPrinted[i - 1]).polys(allSparse[i - 1]).text(layerTopsUm[i - 1]).text(hs[i - 1])
                kb.text(whole?.sparseFamilies?.get(i - 1)?.joinToString(",") { "${it.angleDeg}/${it.spacingUm}/${it.offsetUm}" })
            }
            if (i + 1 < n) kb.polys(allEff[i + 1])
            supports?.get(i)?.let { sup -> kb.text("sup").polys(sup.base).polys(sup.interfaceTop).polys(sup.interfaceBottom).polys(sup.walls) } ?: kb.text("nosup")
            // and the faces on it that support holds up, which decide whether an area over air is the support's or the waves'
            heldFaces(i).let { if (it.isNotEmpty()) kb.text("held").polys(it) }
            coverAt[i]?.let { kb.text("cover").polys(it) }
            if (!waveCover) kb.text("no wave cover")
            // and what the layer below's wave overhangs are grown from, whose beads this layer covers
            if (i > 1 && wavesOn(i - 1)) {
                kb.text("waves below").polys(effOutlines[i - 1]).polys(allPrinted[i - 2]).polys(heldFaces(i - 1))
                coverAt[i - 1]?.let { kb.text("insert").polys(it) }
            }
            bridgeAnchors[i]?.let { kb.text("anchor").polys(it) }
            if (coreLast[i] >= 0) kb.polys(coreRegion.getValue(coreLast[i]))
            if (i == 0) { kb.text(onBed != null).polys(onBed ?: emptyList()).polys(allOutlines[0]).polys(asPrinted[0]) }
            if (!gapSpotsWhole) kb.text("gap spots cut")
            // the other parts beside this one, for one part of several: they leave out a speck in front of one and lay a seam
            // one covers as a point seam
            if (otherParts != null) kb.text("others").polys(otherPartsAt[i].value)
            // and the whole object's outline, a speck on its surface told from one inside it
            if (whole != null) kb.text("whole").polys(whole.w.effOutlines[i])
            // and the areas whose paths are left out, which the ironing stops short of
            val omitted = omit?.getOrNull(i).orEmpty()
            if (omitted.isNotEmpty()) kb.text("omit").polys(omitted)
            LayerCache.get(kb.build(), { b: Built -> LayerCache.bytesOfPaths(b.paths) }, s) {
            var droppedHere = 0.0
            val first = i == 0
            // the layer below as the walls' overhang shares read it, made once for the layer's loops
            val belowForShares by lazy { Overhangs.Below(allPrinted[i - 1]) }
            val h = hs[i]
            val paths = ArrayList<ToolPath>()
            if (first && objectWide && s.brimType == "outer_only" && s.brimWidthUm > 0) {
                // Brim around the OUTER boundaries only (holes excluded): loops from the gap out to
                // the brim width, one first-layer spacing apart; printed before anything else.
                val outers = allOutlines[0].filter { it.isCcw() }
                val w = s.firstLayerWidthUm; val sp = Walls.spacing(w, h)
                var d = s.brimGapUm + w / 2
                while (d <= s.brimGapUm + s.brimWidthUm - w / 2) {
                    for (lp in Offset.offset(outers, d, Offset.Join.ROUND)) if (lp.isCcw()) paths.add(ToolPath(Feature.BRIM, seamAtBack(lp).xy, true, w, h))
                    d += sp
                }
            }
            supports?.get(i)?.let { sup -> paths.addAll(supportPaths(s, sup, first, h, supportLaying, supportGrid)) }
            // Wave overhangs (plan.faces.under.technique = "wave_overhang"): the layer's area over air, the walls' band
            // included, grown from the material under the layer beside it front by front (WaveFronts), each bead leaning on
            // the one before; the wall loops over that area give way to the beads (a wall in the air has nothing under it),
            // and what no front reaches (an island with no anchor, beyond a cut neck) is bridged as before
            // limited by height where the job says (plan.faces.under.from / .to, from the object's bottom): a layer gets the
            // surface technique when its top is above the start and its bottom below the end (the quad tube's top ring
            // alone, not its helices' lower edges on every layer); wavesOn, above
            // a lifted bridge's own layers (from its first, the one bridgeAnchors names) are the technique's, left alone, except
            // its first layer when the bridge asks for waves there (plan.technique.bridge.first_layer = "wave_overhang": climbing
            // only, meeting in the middle): grown from every anchor at once over the whole
            // span, in the bridge's warped (flat) frame, so each bead climbs from its anchor once lifted onto the arch
            val waveBridge = s.bridgeFirstLayerWave && bridgeAnchors.isNotEmpty() && i == bridgeAnchors.keys.min()
            // the bridge's first two layers as waves, laid together (plan.technique.bridge.wave.layers = "2"): the second
            // layer's beads are the first's fronts one layer up, laid in the first layer's
            // list one front behind it, so the second layer only lands where the first already reaches one front further out
            val pairedWave = waveBridge && s.bridgeWaveLayers == 2
            require(!pairedWave || s.bridgeWaveAlternate) { "plan.technique.bridge.wave.layers = \"2\" needs wave.sides = \"alternate\" (the order it is defined for)" }
            // ... and that second layer's own area over the gap is left to them (its walls and fill give way, as the first layer's)
            val pairedSecond = s.bridgeFirstLayerWave && s.bridgeWaveLayers == 2 && bridgeAnchors.isNotEmpty() && i == bridgeAnchors.keys.min() + 1
            val waveHere = waveBridge || wavesOn(i)
            val waveCovered: List<Polygon> = if (pairedSecond) run {
                val k = bridgeAnchors.keys.min()
                val anchor = bridgeAnchors.getValue(k)
                var air = Booleans.difference(effOutlines[k], anchor)
                coverAt[k]?.let { air = Booleans.difference(air, it) }
                if (air.isEmpty()) emptyList() else {
                    val wp = WaveFronts.Params(s.waveSpacingUm, s.waveOverlapUm, s.waveMinNeckUm, s.waveMinAreaMm2, beadUm = s.nozzleDiameterUm)
                    WaveFronts.grow(air, anchor, wp).lastOrNull()?.loops ?: emptyList()
                }
            } else if (!waveHere) emptyList() else run {
                // the bead's own section: nothing to squash it against (read where there is a bead: a job without one does not use it)
                val ePerMm by lazy { val fd = s.filamentDiameterMm; s.waveLineAreaMm2 / (Math.PI * fd * fd / 4) }
                if (!waveBridge) {
                    val laid = wavedAt[i].value ?: return@run emptyList()
                    // fronts joined back and forth (plan.technique.wave_overhang.fronts) are laid in the order made, each path after
                    // those it leans on and never turned; separate, they are ordered for travel below
                    for ((k, b) in laid.beads.withIndex()) if (b.xy.size >= 4) {
                        // one share all along (evenly spaced fronts, a hair under the spacing) is the path's own plastic
                        val even = b.shares?.let { a -> a[0].takeIf { v -> a.all { it == v } } }
                        paths.add(ToolPath(Feature.WAVE, b.xy, b.closed, s.nozzleDiameterUm, h, null, ePerMm * (even ?: 1.0),
                            sequence = if (s.waveFrontsJoined) k else -1, flowShares = if (even != null) null else b.shares))
                    }
                    return@run laid.covered
                }
                // a lifted bridge's waved first layer is a span by design: grown from both ends
                val anchor = bridgeAnchors.getValue(i)
                var overAirAll = Booleans.difference(effOutlines[i], anchor)
                coverAt[i]?.let { overAirAll = Booleans.difference(overAirAll, it) }
                if (overAirAll.isEmpty()) return@run emptyList()
                val wp = WaveFronts.overhangParams(s)
                // from one support only (plan.technique.bridge.wave.sides = "one_support", climbing and
                // descending): the fronts grow from the first support (in order of x then y) across the whole span, climbing to
                // the peak and descending to the other support, which they reach last
                val oneSupport = s.bridgeWaveOneSupport
                val growFrom = if (!oneSupport) anchor else Polygons.group(anchor).map { (o, hs) -> listOf(o) + hs }
                    .minWith(compareBy({ g -> g[0].bounds().let { it[0] + it[2] } }, { g -> g[0].bounds().let { it[1] + it[3] } }))
                // a first region laid on its own (plan.technique.bridge.wave.start: edge strips, or a triangle
                // on each support narrowing to the middle), as the waved bridge lays its whole span; the rest after (below)
                val staged = !oneSupport && s.bridgeWaveStart != "whole"
                require(!staged || !pairedWave) { "plan.technique.bridge.wave.start needs wave.layers = \"1\"" }
                // chevron fronts (plan.technique.bridge.wave.front = "chevron"): one part leads by
                // wave.chevron.lead: the edges (unset: two triangles along the edges from each support, a diamond in the middle
                // last) or the middle (wave.chevron.leading = "middle": a triangle out of each support's middle, the tips meeting
                // at the center first, the edges last); lines along the fronts (WaveStart.chevronFronts) or across, rows parallel
                // to the supports' edges (wave.chevron.lines = "across", WaveStart.chevronRows)
                val chevron = !oneSupport && s.bridgeWaveChevron
                require(!chevron || (!pairedWave && !staged)) { "plan.technique.bridge.wave.front = \"chevron\" needs wave.layers = \"1\" and wave.start = \"whole\"" }
                // lines evenly spaced along the bridge's surface, a middle line last (plan.technique.bridge.wave.spacing = "even"):
                // rows across the span (WaveStart.evenRows), each side's and the middle's known as laid out
                val even = !oneSupport && s.bridgeWaveEvenSpacing
                require(!even || (!pairedWave && !staged && !chevron)) { "plan.technique.bridge.wave.spacing = \"even\" needs wave.layers = \"1\", wave.start = \"whole\" and wave.front = \"straight\"" }
                val supports = if (!staged && !chevron && !even) emptyList() else Polygons.group(anchor).map { (o, hs) -> listOf(o) + hs }
                    .sortedWith(compareBy({ g -> g[0].bounds().let { it[0] + it[2] } }, { g -> g[0].bounds().let { it[1] + it[3] } }))
                    .also { require(it.size == 2) { "plan.technique.bridge.wave.start, wave.front = \"chevron\" and wave.spacing = \"even\" need a span between two supports (found ${it.size})" } }
                val evenLines = if (even) WaveStart.evenRows(overAirAll, supports[0], supports[1], wp, bridgeTop) else emptyList()
                val firstRegion = if (!staged) overAirAll else WaveStart.region(overAirAll, supports[0], supports[1], s.bridgeWaveStart, s.bridgeWaveStartWidthUm)
                // a chevron's lines across (wave.chevron.lines = "across"): rows parallel to the supports' edges, not fronts grown
                val across = chevron && s.bridgeWaveChevronAcross
                // the rows whose direction is their own (from the leading region out): the line direction setting leaves them be
                val ownDirection = java.util.Collections.newSetFromMap(java.util.IdentityHashMap<WaveFronts.Bead, Boolean>())
                // what the first region's lines cover (the rows: the whole span; fronts: the last front's area)
                var lastCovered: List<Polygon> = emptyList()
                val perFront: List<List<WaveFronts.Bead>> = if (even) {
                    lastCovered = overAirAll
                    evenLines.groupBy { it.front }.toSortedMap().values.map { ls -> ls.map { WaveFronts.Bead(it.xy, false) } }
                } else if (across) {
                    lastCovered = overAirAll
                    WaveStart.chevronRows(overAirAll, supports[0], supports[1], s.bridgeWaveChevronLeadUm, wp, s.bridgeWaveChevronMiddle)
                        .map { rows -> rows.map { r -> WaveFronts.Bead(r.xy, false).also { if (r.ownDirection) ownDirection += it } } }
                } else {
                    val fronts = if (chevron) WaveStart.chevronFronts(overAirAll, supports[0], supports[1],
                        s.bridgeWaveChevronLeadUm, wp, s.bridgeWaveChevronMiddle)   // unset: half the span
                        else WaveFronts.grow(firstRegion, growFrom, wp)
                    lastCovered = fronts.lastOrNull()?.loops ?: emptyList()
                    // chevron fronts close in on themselves where the sides meet (the diamond): given the span, those rings are laid
                    // (a waved bridge orders its own beads by side: no bead along the middle where fronts meet)
                    WaveFronts.beads(fronts, growFrom, s.nozzleDiameterUm, overhang = if (chevron) overAirAll else null)
                }
                if (perFront.isEmpty()) return@run emptyList()
                // the second layer's beads (pairedWave): copies of the first layer's, marked by identity to be laid one layer up
                val raisedBeads = java.util.Collections.newSetFromMap(java.util.IdentityHashMap<WaveFronts.Bead, Boolean>())
                fun raised(b: WaveFronts.Bead) = WaveFronts.Bead(b.xy, b.closed).also { raisedBeads += it }
                // a waved bridge: one side whole, then the other (up to the peak from one anchor, then the rest from
                // the other anchor): each bead goes with the anchor it is nearest, the
                // anchors in order of x then y; the fronts meet where they are equally far from both (the middle: the peak of
                // a symmetric arch, not of a lopsided one)
                val ordered = if (oneSupport) perFront.flatten() else {
                    val groups = Polygons.group(anchor).map { (o, hs) -> listOf(o) + hs }
                    val center = groups.map { g -> val b = g[0].bounds(); doubleArrayOf((b[0] + b[2]) / 2.0, (b[1] + b[3]) / 2.0) }
                    fun dist(g: Int, x: Long, y: Long) = Math.hypot(center[g][0] - x, center[g][1] - y)
                    fun sideOf(x: Long, y: Long) = center.indices.minBy { dist(it, x, y) }
                    // a bead along the span's edge reaches from one anchor to the other (the fronts' sides): cut where it
                    // crosses to the other side, each piece laid from its anchor up (never down), and laid after its side's
                    // beads across the span, along their ends, not over air before them (the first such bead
                    // ran foot to foot before the far side's beads existed)
                    class Piece(val side: Int, val bead: WaveFronts.Bead, val edge: Boolean, val front: Int)
                    val pieces = ArrayList<Piece>()
                    // even rows (wave.spacing = "even"): each line's side known as laid out, the middle line the second side's,
                    // after its lines (it is laid after both sides' either way: its front is the last); the edge pieces as such
                    if (even) {
                        val bySort = center.indices.sortedWith(compareBy({ center[it][0] }, { center[it][1] }))
                        for (l in evenLines.filter { !it.edge }.sortedBy { if (it.side == 2) 1 else 0 })
                            pieces += Piece(bySort[minOf(l.side, 1)], WaveFronts.Bead(l.xy, false), false, l.front)
                        for (l in evenLines.filter { it.edge }) pieces += Piece(bySort[l.side], WaveFronts.Bead(l.xy, false), true, l.front)
                    }
                    for ((fi, f) in (if (even) emptyList() else perFront).withIndex()) for (b in f) {
                        val n = b.xy.size / 2
                        val sd = IntArray(n) { k -> sideOf(b.xy[2 * k], b.xy[2 * k + 1]) }
                        if (b.closed || sd.all { it == sd[0] }) {
                            pieces += Piece(sd[n / 2], b, false, fi); continue
                        }
                        // the bead's points, with the point where it crosses from one side to the other put in (found by halving:
                        // where it is as far from one anchor as from the other); pieces run from crossing to crossing
                        val runs = ArrayList<ArrayList<Long>>(); var cur = arrayListOf(b.xy[0], b.xy[1]); var curSide = sd[0]
                        for (k in 1 until n) {
                            if (sd[k] != curSide) {
                                var lo = 0.0; var hi = 1.0
                                val x0 = b.xy[2 * k - 2].toDouble(); val y0 = b.xy[2 * k - 1].toDouble(); val x1 = b.xy[2 * k].toDouble(); val y1 = b.xy[2 * k + 1].toDouble()
                                repeat(30) { val t = (lo + hi) / 2; if (sideOf(Math.round(x0 + t * (x1 - x0)), Math.round(y0 + t * (y1 - y0))) == curSide) lo = t else hi = t }
                                val cx = Math.round(x0 + lo * (x1 - x0)); val cy = Math.round(y0 + lo * (y1 - y0))
                                cur.add(cx); cur.add(cy); runs += cur.also { it.add(0, curSide.toLong()) }
                                cur = arrayListOf(cx, cy); curSide = sd[k]
                            }
                            cur.add(b.xy[2 * k]); cur.add(b.xy[2 * k + 1])
                        }
                        runs += cur.also { it.add(0, curSide.toLong()) }
                        for (r in runs) {
                            val g = r[0].toInt()
                            var xy = LongArray(r.size - 1) { r[it + 1] }
                            // from its anchor up: the end nearer the anchor first
                            if (dist(g, xy[0], xy[1]) > dist(g, xy[xy.size - 2], xy[xy.size - 1]))
                                xy = LongArray(xy.size) { k -> xy[(xy.size / 2 - 1 - k / 2) * 2 + k % 2] }
                            // a middle-out chevron's fronts cross the middle along their whole length (the V's through the
                            // regions along the edges): each piece is one of its side's lines, laid in front order, its
                            // direction its own (from the anchor up), not an edge piece (taken for edge pieces,
                            // they vanished with wave.edges.enabled = false and the check found the strip's edge unlaid)
                            if (xy.size >= 4) {
                                val frontLine = chevron && s.bridgeWaveChevronMiddle
                                val bead = WaveFronts.Bead(xy, false).also { if (frontLine) ownDirection += it }
                                pieces += Piece(g, bead, !frontLine, fi)
                            }
                        }
                    }
                    val sides = center.indices.sortedWith(compareBy({ center[it][0] }, { center[it][1] }))
                    // which edge each bead across the span starts from (plan.technique.bridge.wave.line.direction):
                    // mirrored (unset) = as grown; matched = every bead from the same edge
                    // (the starts and ends do not mirror between the sides); zigzag = matched, every other front reversed
                    if (s.bridgeWaveDirection != "mirrored" && sides.size >= 2) {
                        val ax = center[sides[1]][0] - center[sides[0]][0]; val ay = center[sides[1]][1] - center[sides[0]][1]
                        fun acr(x: Long, y: Long) = -ay * x + ax * y
                        fun rev(xy: LongArray) = LongArray(xy.size) { k -> xy[(xy.size / 2 - 1 - k / 2) * 2 + k % 2] }
                        for (k in pieces.indices) {
                            val p = pieces[k]
                            if (p.edge || p.bead.closed || p.bead.xy.size < 4 || p.bead in ownDirection) continue
                            val xy = p.bead.xy; val n = xy.size / 2
                            val forward = acr(xy[0], xy[1]) <= acr(xy[2 * n - 2], xy[2 * n - 1])
                            val want = if (s.bridgeWaveDirection == "zigzag") p.front % 2 == 0 else true
                            if (forward != want) pieces[k] = Piece(p.side, WaveFronts.Bead(rev(xy), false), false, p.front)
                        }
                    }
                    // none at all with plan.technique.bridge.wave.edges.enabled = false
                    fun edges(g: Int) = if (s.bridgeWaveEdgesNone) emptyList() else pieces.filter { it.side == g && it.edge }.map { it.bead }
                    fun across(g: Int) = pieces.filter { it.side == g && !it.edge }.map { it.bead }
                    // the edge pieces after both sides' beads (plan.technique.bridge.wave.edges.order = "last", to tell
                    // the order of the sides from when the edges are laid; alternating lays them last either way)
                    if (!s.bridgeWaveAlternate && s.bridgeWaveEdgesLast) sides.flatMap { across(it) } + sides.flatMap { edges(it) }
                    else if (!s.bridgeWaveAlternate) sides.flatMap { g -> across(g) + edges(g) }
                    // the sides alternating front by front (plan.technique.bridge.wave.sides = "alternate", so the first
                    // side does not droop as a cantilever while the second is laid): each front's beads on one side, then on the other,
                    // each still climbing from its own anchor; then each side's edge pieces, along the beads' ends
                    else if (!pairedWave) pieces.filter { !it.edge }.sortedWith(compareBy({ it.front }, { sides.indexOf(it.side) })).map { it.bead } + sides.flatMap { edges(it) }
                    else if (s.bridgeWaveSecondX) {
                        // the second layer only Xs (plan.technique.bridge.wave.second_layer = "x", a crosshatch for stability:
                        // only whole Xs, one over the middle): the first layer's sides alternate front by front; as soon as both reach the end of a section
                        // (wave.x_length, whole fronts), an X over it on each side in turn, corner to corner between the section's
                        // first and last fronts' ends; sections from each support, the one over the middle taking what is left
                        require(sides.size == 2) { "plan.technique.bridge.wave.second_layer = \"x\" needs a span between two supports (found ${sides.size})" }
                        val lenUm = s.bridgeWaveXLengthUm ?: error("plan.technique.bridge.wave.second_layer = \"x\" needs plan.technique.bridge.wave.x_length (each X's reach along the span)")
                        val k = maxOf(2, Math.round(lenUm.toDouble() / s.waveSpacingUm).toInt())
                        val bySide = sides.associateWith { g -> pieces.filter { !it.edge && it.side == g }.groupBy { it.front } }
                        for ((g, m) in bySide) require(m.values.all { it.size == 1 }) { "plan.technique.bridge.wave.second_layer = \"x\" needs each front to be one line across the span (support ${sides.indexOf(g) + 1} has a front of several)" }
                        val fsOf = sides.associateWith { g -> bySide.getValue(g).keys.sorted() }
                        val nOf = sides.associateWith { g -> maxOf(0, Math.floor((fsOf.getValue(g).size - k / 2.0) / k).toInt()) }
                        val ax = center[sides[1]][0] - center[sides[0]][0]; val ay = center[sides[1]][1] - center[sides[0]][1]
                        fun acr(x: Long, y: Long) = -ay * x + ax * y
                        // a front's two ends, the one at the lower across-the-span position first
                        fun ends(b: WaveFronts.Bead): LongArray {
                            val xy = b.xy; val n = xy.size / 2
                            val e = longArrayOf(xy[0], xy[1], xy[2 * n - 2], xy[2 * n - 1])
                            return if (acr(e[0], e[1]) <= acr(e[2], e[3])) e else longArrayOf(e[2], e[3], e[0], e[1])
                        }
                        fun front(g: Int, pos: Int) = bySide.getValue(g).getValue(fsOf.getValue(g)[pos])[0].bead
                        // an X between two fronts: one diagonal from the first's low end to the last's high end, then the other from
                        // the first's high end (a section's length from where the first ended, not the span's width) to the last's low end
                        fun x(a: WaveFronts.Bead, b: WaveFronts.Bead): List<WaveFronts.Bead> {
                            val p = ends(a); val q = ends(b)
                            return listOf(raised(WaveFronts.Bead(longArrayOf(p[0], p[1], q[2], q[3]), false)), raised(WaveFronts.Bead(longArrayOf(p[2], p[3], q[0], q[1]), false)))
                        }
                        val seq = ArrayList<WaveFronts.Bead>()
                        val fs = pieces.filter { !it.edge }.map { it.front }.distinct().sorted()
                        for (f in fs) {
                            for (g in sides) bySide.getValue(g)[f]?.let { seq += it[0].bead }
                            for (g in sides) {
                                val pos = fsOf.getValue(g).indexOf(f)
                                if (pos > 0 && pos % k == 0 && pos / k <= nOf.getValue(g)) seq += x(front(g, pos - k), front(g, pos))
                            }
                        }
                        // the X over the middle: between each side's last section end
                        seq += x(front(sides[0], nOf.getValue(sides[0]) * k), front(sides[1], nOf.getValue(sides[1]) * k))
                        // the edge pieces, the first layer's and then, as with a full second layer, the same one layer up:
                        // the strip's outline over the gap keeps its wall on the X layer
                        seq + sides.flatMap { edges(it) } + sides.flatMap { g -> edges(g).map(::raised) }
                    }
                    else {
                        // the two layers together: first-layer fronts 0 and 1, then each next first-layer front followed by the
                        // second-layer front two behind it, every front's beads side by side in turn; the second layer's last front
                        // last; then the edge pieces, the first layer's and then the second's
                        val byFront = pieces.filter { !it.edge }.groupBy { it.front }
                        val fs = byFront.keys.sorted()
                        fun step(f: Int, up: Boolean) = byFront.getValue(f).sortedBy { sides.indexOf(it.side) }.map { if (up) raised(it.bead) else it.bead }
                        val seq = ArrayList<WaveFronts.Bead>()
                        for ((k, f) in fs.withIndex()) { seq += step(f, false); if (k >= 1) seq += step(fs[k - 1], true) }
                        if (fs.isNotEmpty()) seq += step(fs.last(), true)
                        seq + sides.flatMap { edges(it) } + sides.flatMap { g -> edges(g).map(::raised) }
                    }
                }
                for (b in ordered) if (b.xy.size >= 4)
                    paths.add(ToolPath(Feature.WAVE, b.xy, b.closed, s.nozzleDiameterUm, h, null, ePerMm, raiseUm = if (b in raisedBeads) h else 0L))
                // the lines across laid a second time over the first layer where its zones say (plan.technique.bridge.
                // wave.second_pass.zones): each the other way to
                // the line under it, from the zones' outer ends inward, the two sides in turn, a line at the middle last; laid
                // after the whole layer (the ordering below), no edge pieces
                val overLayer = s.bridgeWaveSecondPass.isNotEmpty() || s.bridgeWaveXLayer || s.bridgeWaveSpanLayer
                if (!oneSupport && overLayer) {
                    val sp = supports.ifEmpty {
                        Polygons.group(anchor).map { (o, hs) -> listOf(o) + hs }
                            .sortedWith(compareBy({ g -> g[0].bounds().let { it[0] + it[2] } }, { g -> g[0].bounds().let { it[1] + it[3] } }))
                            .also { require(it.size == 2) { "plan.technique.bridge.wave.second_pass, wave.x_layer and wave.span_layer need a span between two supports (found ${it.size})" } }
                    }
                    val fr = WaveStart.Frame(overAirAll, sp[0], sp[1])
                    class Line(val xy: LongArray, val t: Double)
                    val lines = ordered.filter { b -> b !in raisedBeads && !b.closed && b.xy.size >= 4 }.mapNotNull { b ->
                        val n = b.xy.size / 2
                        val ta = fr.t(b.xy[0], b.xy[1]); val tb = fr.t(b.xy[2 * n - 2], b.xy[2 * n - 1])
                        val len = Math.hypot((b.xy[2 * n - 2] - b.xy[0]).toDouble(), (b.xy[2 * n - 1] - b.xy[1]).toDouble())
                        if (len == 0.0 || Math.abs(tb - ta) > 0.5 * len) null else Line(b.xy, (ta + tb) / 2)   // along the span: an edge piece
                    }
                    if (s.bridgeWaveSecondPass.isNotEmpty()) {
                        fun zone(t: Double) = ((t - fr.t0) / (fr.t1 - fr.t0)).let { f -> s.bridgeWaveSecondPass.firstOrNull { f >= it.from && (f < it.to || it.to >= 1.0) } }
                        val inZone = lines.filter { zone(it.t) != null }
                        val middle = inZone.filter { Math.abs(it.t - fr.tm) <= MIDDLE_TOL_UM }
                        val sideA = inZone.filter { it.t < fr.tm - MIDDLE_TOL_UM }.sortedBy { it.t }
                        val sideB = inZone.filter { it.t > fr.tm + MIDDLE_TOL_UM }.sortedByDescending { it.t }
                        val seq = (0 until maxOf(sideA.size, sideB.size)).flatMap { k -> listOfNotNull(sideA.getOrNull(k), sideB.getOrNull(k)) } + middle
                        for (l in seq) {
                            val z = zone(l.t)!!
                            val r = LongArray(l.xy.size) { k -> l.xy[(l.xy.size / 2 - 1 - k / 2) * 2 + k % 2] }
                            paths.add(ToolPath(Feature.WAVE, r, false, s.nozzleDiameterUm, h, null, ePerMm * z.share, raiseUm = z.raiseUm, afterLayer = AfterLayer.SECOND_PASS))
                        }
                    }
                    if (s.bridgeWaveXLayer || s.bridgeWaveSpanLayer) require(even) {
                        "plan.technique.bridge.wave.x_layer and wave.span_layer need plan.technique.bridge.wave.spacing = \"even\" (each line straight across the span)" }
                    // Xs over the layer (wave.x_layer: after the first layer, the sides alternating from the feet to
                    // the middle): each side's lines from its support, in sections of wave.x_length
                    // (whole lines, as wave.second_layer = x counts them), the middle X between each side's last section end
                    if (s.bridgeWaveXLayer) {
                        val raise = s.bridgeWaveXLayerRaiseUm ?: error("plan.technique.bridge.wave.x_layer.enabled needs plan.technique.bridge.wave.x_layer.raise")
                        val share = s.bridgeWaveXLayerShare ?: error("plan.technique.bridge.wave.x_layer.enabled needs plan.technique.bridge.wave.x_layer.share")
                        val inset = s.bridgeWaveXLayerInsetUm ?: error("plan.technique.bridge.wave.x_layer.enabled needs plan.technique.bridge.wave.x_layer.inset")
                        val lenUm = s.bridgeWaveXLengthUm ?: error("plan.technique.bridge.wave.x_layer.enabled needs plan.technique.bridge.wave.x_length (each X's reach along the span)")
                        val k = maxOf(2, Math.round(lenUm.toDouble() / s.waveSpacingUm).toInt())
                        // the side the layer began on first (its first line across)
                        val low = lines.filter { it.t < fr.tm - MIDDLE_TOL_UM }.sortedBy { it.t }
                        val high = lines.filter { it.t > fr.tm + MIDDLE_TOL_UM }.sortedByDescending { it.t }
                        require(low.isNotEmpty() && high.isNotEmpty()) { "plan.technique.bridge.wave.x_layer needs lines across the span on both sides of its middle" }
                        val (sideA, sideB) = if (lines.first().t < fr.tm) low to high else high to low
                        require(fr.c1 - fr.c0 > 2.0 * inset) { "plan.technique.bridge.wave.x_layer.inset (${inset / 1000.0} mm) leaves nothing of the gap ${(fr.c1 - fr.c0) / 1000.0} mm across" }
                        // a line's two ends for an X, the inset in from the gap's edges (each line runs straight across the span:
                        // wave.spacing = even), the one at the lower across-the-span position first
                        fun ends(l: Line): DoubleArray {
                            val e = fr.line(l.t, fr.c0 + inset, l.t, fr.c1 - inset)
                            return DoubleArray(4) { e[it].toDouble() }
                        }
                        // an X from line [a] (nearer the support) to line [b]: low end to high end, then high end to low end
                        fun x(a: Line, b: Line) {
                            val p = ends(a); val q = ends(b)
                            for (d in listOf(doubleArrayOf(p[0], p[1], q[2], q[3]), doubleArrayOf(p[2], p[3], q[0], q[1])))
                                paths.add(ToolPath(Feature.WAVE, LongArray(4) { Math.round(d[it]) }, false, s.nozzleDiameterUm, h, null, ePerMm * share,
                                    raiseUm = raise, afterLayer = AfterLayer.X_LAYER))
                        }
                        // each side's sections, at least half a section left to the middle X
                        fun sections(n: Int) = maxOf(0, Math.floor((n - k / 2.0) / k).toInt())
                        val nA = sections(sideA.size); val nB = sections(sideB.size)
                        // the middle X first with wave.x_layer.middle = first (then the sides alternating, outward
                        // in), else last
                        if (s.bridgeWaveXLayerMiddleFirst) x(sideA[nA * k], sideB[nB * k])
                        for (j in 0 until maxOf(nA, nB)) {
                            if (j < nA) x(sideA[j * k], sideA[(j + 1) * k])
                            if (j < nB) x(sideB[j * k], sideB[(j + 1) * k])
                        }
                        if (!s.bridgeWaveXLayerMiddleFirst) x(sideA[nA * k], sideB[nB * k])
                    }
                    // a full layer along the span over it (wave.span_layer: a full layer one layer above the Xs):
                    // support to support, the solid fill's width and spacing across the gap,
                    // each line the other way to the one before, at the solid fill's plastic
                    if (s.bridgeWaveSpanLayer) {
                        val raise = s.bridgeWaveSpanLayerRaiseUm ?: error("plan.technique.bridge.wave.span_layer.enabled needs plan.technique.bridge.wave.span_layer.raise")
                        val w = s.solidWidthUm
                        val step = Walls.spacing(w, h)
                        val across = fr.c1 - fr.c0 - w
                        require(across >= 0) { "plan.technique.bridge.wave.span_layer: the gap (${(fr.c1 - fr.c0) / 1000.0} mm across) is narrower than one line" }
                        val n = Math.floor(across / step).toInt() + 1
                        val first = (fr.c0 + fr.c1) / 2 - (n - 1) * step / 2.0
                        for (j in 0 until n) {
                            val c = first + j * step
                            val xy = if (j % 2 == 0) fr.line(fr.t0, c, fr.t1, c) else fr.line(fr.t1, c, fr.t0, c)
                            paths.add(ToolPath(Feature.WAVE, xy, false, w, h, raiseUm = raise, afterLayer = AfterLayer.SPAN_LAYER))
                        }
                    }
                }
                if (!staged) lastCovered else {
                    // the rest of the span: waves grown from the supports and the first region together, front by front
                    //
                    val covered = lastCovered
                    val rest = Booleans.difference(overAirAll, covered)
                    val from = Booleans.union(anchor, covered)
                    val fill = if (rest.isEmpty()) emptyList() else WaveFronts.grow(rest, from, wp)
                    for (b in WaveFronts.beads(fill, from, s.nozzleDiameterUm, overhang = rest).flatten())
                        if (b.xy.size >= 4) paths.add(ToolPath(Feature.WAVE, b.xy, b.closed, s.nozzleDiameterUm, h, null, ePerMm, waveFill = true))
                    if (fill.isEmpty()) covered else Booleans.union(covered, fill.last().loops)
                }
            }
            /** A wall's runs outside what the waves cover (the whole loop, closed, when none of it is over the waves). */
            fun overWaves(xy: LongArray, closed: Boolean): List<LongArray>? = if (waveCovered.isEmpty()) null else plymeld.geom.Clip.outside(xy, closed, waveCovered).takeIf { it.size != 1 || it[0] !== xy }
            // walls: the outer first, then inward; or the innermost first, the outer last (plan.layer.walls.order; the contour
            // order below lays each contour's walls in it)
            val ws = walls[i].walls
            val order = if (s.innerWallsFirst) ws.indices.reversed() else ws.indices
            // arachne center lines are the innermost walls: first with inner walls first, else last. One that runs along the
            // model's edge (where the part is too thin for an outer loop: a fin, a wedge's narrow end) IS the outer wall
            // there, the visible surface: it is named so, and prints as one (named an inner wall, a wedge's narrow end would
            // print at hidden speed, and the check would find no wall along its outline)
            fun center() { for (c0 in walls[i].center) { val c = Walls.simplified(c0, s.resolutionUm)
                val outer = Walls.alongOutline(c.xy, c.widths, effOutlines[i])
                val f = if (outer) Feature.OUTER_WALL else Feature.INNER_WALL
                val runs = overWaves(c.xy, false)
                if (runs != null) { for (rn in runs) if (rn.size >= 4) paths.add(ToolPath(f, rn, false, c.maxWidthUm, h, wall = if (outer) 0 else if (c.wall >= 0) c.wall else ws.size)); continue }
                // a speck: an outer-wall line kept only because it lines the outline (shorter than two of its widths, the
                // threshold Walls keeps it under) prints without a retraction and prime of its own wherever the travel to it
                // stays in its island and crosses no wall, whatever the in-island switch (keepInIsland): a restart for a dot
                // leaves a blob on a show face (kept, not dropped, so the outline stays walled). Its length is the thin area's
                // own: not what its ends reach into the walls they meet (CenterLine.reachUm)
                val ownLength = Planner.polylineLength(c.xy) - c.reachUm
                val speck = outer && ownLength < 2.0 * c.maxWidthUm
                // a dot beside another part is left out ([leftOutAsDot])
                if (whole != null && leftOutAsDot(c.withStubs ?: c, c, effOutlines[i], otherPartsAt[i].value, whole.w.effOutlines[i], s.minBeadUm, s.outerWallWidthUm)) continue
                paths.add(ToolPath(f, c.xy, false, c.maxWidthUm, h, widths = c.widths, speck = speck, wall = if (outer) 0 else if (c.wall >= 0) c.wall else ws.size)) } }
            if (s.innerWallsFirst) center()
            if (s.fuzzySkin != "none") require(s.fuzzyMode == "displacement" && s.fuzzyNoise == "classic") {
                "fuzzy skin mode '${s.fuzzyMode}' / noise '${s.fuzzyNoise}' is not implemented yet (only displacement + classic)" }
            for (k in order) {
                val feature = if (k == 0) Feature.OUTER_WALL else Feature.INNER_WALL
                val w = if (first) s.firstLayerWidthUm else if (k == 0) s.outerWallWidthUm else s.innerWallWidthUm
                for ((li, loop) in ws[k].withIndex()) {
                    // fuzzy skin, per fuzzy_skin:
                    // external = outside outlines of the outer wall, all = + hole walls, allwalls = every wall
                    val fuzz = (!first || s.fuzzyFirstLayer) && when (s.fuzzySkin) {
                        "none" -> false
                        "external" -> k == 0 && loop.isCcw()
                        "all" -> k == 0
                        "allwalls" -> true
                        else -> error("fuzzy_skin '${s.fuzzySkin}' is not a known value")
                    }
                    // the seam: at a corner when the loop has one, in line with the layer below (Seams), or at the back; never on
                    // an edge hanging over the layer below when the loop has another place
                    val placed = seams.getOrNull(i)?.getOrNull(k)?.getOrNull(li) ?: Seams.place(loop, null, 0.0, overhangs = seamOver[i]?.get(k)?.get(li))
                    val smooth = placed.loop.xy
                    // a scarf seam on an outer wall above the first layer (not with fuzzy skin): every one, or those with no corner;
                    // not where another part of the object covers the seam (plan.technique.scarf_seam.covered = point): the seam
                    // is hidden there, and a scarf's ramp and closing pass ran on from it onto the faces that show (on a small
                    // island of one filament inside another's part, its whole front laid twice, thin)
                    val scarfWanted = if (k == 0 && !first && !fuzz && s.scarfStart != null &&
                        (s.scarf == "all" || (s.scarf == "smooth" && !placed.atCorner)) &&
                        coveredAt[i].value?.invoke(placed.loop.x(0), placed.loop.y(0)) != true) s.scarfLengthUm ?: 0L else 0L
                    // ... and only where it leaves less blemish than a point seam: not on a shelf wider than a line, where its ramp
                    // lies seen from above (SeamScar.scarfPays; along the top of a cylinder lying on its side, its scarfs show as a trail)
                    val scarfUm = if (scarfWanted > 0 && shelfAt(i)?.let { sh ->
                            !SeamScar.scarfPays(w / 1000.0, sh(placed.loop.x(0), placed.loop.y(0)), s.seamScarfShare, scarfWanted / 1000.0) } == true) 0L else scarfWanted
                    // overhang share per segment against the layer below (walls only, above layer 0),
                    // judged on the SMOOTH loop: fuzz pushing a point 0.3 mm out is not an overhang
                    val smoothShares = if (!first) Overhangs.edgeShares(smooth, allPrinted[i - 1], w, h, belowForShares) else null
                    var xy = smooth
                    var shares = smoothShares
                    if (fuzz) {
                        val f = Fuzzy.loop(smooth, s.fuzzyThicknessUm, s.fuzzyPointDistUm, (i.toLong() shl 32) or (k.toLong() shl 20) or li.toLong())
                        xy = f.xy
                        shares = smoothShares?.let { st -> IntArray(f.sourceEdge.size) { st[f.sourceEdge[it]] } }
                    }
                    // a narrow island's bead round it has its own widths (Walls.LayerWalls.loopWidths): carried onto the loop as its
                    // seam turned it (a point the seam added takes its nearer neighbor's) and as fuzz moved it (each point its source
                    // edge's start); it takes a scarf as any loop does, each ramp point's plastic of its own width (Scarf)
                    val loopWidths = walls[i].widthsOf(k, li)?.let { src ->
                        val at = HashMap<Long, Long>(src.size * 2)
                        for (v in 0 until loop.size) at[(loop.x(v) shl 32) xor (loop.y(v) and 0xffffffffL)] = src[v]
                        val sm = placed.loop
                        val onSmooth = LongArray(sm.size) { v -> at[(sm.x(v) shl 32) xor (sm.y(v) and 0xffffffffL)] ?: -1L }
                        for (v in onSmooth.indices) if (onSmooth[v] < 0) onSmooth[v] = onSmooth[(v + 1) % onSmooth.size].takeIf { it >= 0 } ?: onSmooth[(v + onSmooth.size - 1) % onSmooth.size].coerceAtLeast(w)
                        if (!fuzz) onSmooth else Fuzzy.loop(smooth, s.fuzzyThicknessUm, s.fuzzyPointDistUm, (i.toLong() shl 32) or (k.toLong() shl 20) or li.toLong())
                            .sourceEdge.let { se -> LongArray(se.size) { onSmooth[se[it]] } }
                    }
                    val lw = loopWidths?.max() ?: w
                    // over the waves the loop is open runs on supported material, no seam or scarf (the beads carry the edge over air)
                    val runs = overWaves(xy, true)
                    if (runs != null) { for (rn in runs) if (rn.size >= 4) paths.add(ToolPath(feature, rn, false, lw, h, wall = k, fuzzUm = if (fuzz) s.fuzzyThicknessUm else 0)); continue }
                    paths.add(ToolPath(feature, xy, true, lw, h, shares, scarfUm = scarfUm,scarfStart = s.scarfStart ?: 0.0, widths = loopWidths,
                        wall = k, scarfStepUm = s.scarfStepUm, fuzzUm = if (fuzz) s.fuzzyThicknessUm else 0))
                }
            }
            if (!s.innerWallsFirst) center()
            val r = if (!pairedSecond || waveCovered.isEmpty()) regions[i] else regions[i].let { g ->
                fun off(p: List<Polygon>) = if (p.isEmpty()) p else Booleans.difference(p, waveCovered)
                LayerRegions(off(g.inner), off(g.topSurface), off(g.bottomSurface), off(g.internalSolid), off(g.sparse)) }
            val parity = i % 2
            // [taken]: ground of [region] another fill lays (a wave overhang's cover). A band round a hole is judged whole and its
            // loops stop at that ground: judged as what is left, the open band would read as a narrow strip, half as deep, and be
            // left out all the way round. Any other piece is what is left of it
            fun hatch(region: List<Polygon>, feature: Feature, width: Long, spacing: Long, angles: List<Double>, height: Long = h, phases: List<Double>? = null,
                      beside: ((Long) -> List<Polygon>)? = null, taken: List<Polygon> = emptyList()) {
                if (region.isEmpty()) return
                if (taken.isNotEmpty()) {
                    fun band(o: Polygon, hs: List<Polygon>): Boolean {
                        val area = o.signedAreaMm2() + hs.sumOf { it.signedAreaMm2() }; val perim = o.perimeterMm() + hs.sumOf { it.perimeterMm() }
                        val um = if (perim > 0) 2 * area / perim * 1000 else 0.0
                        return hs.isNotEmpty() && um >= width / 2 && um <= MAX_CONCENTRIC_LINES * spacing
                    }
                    val rest = ArrayList<Polygon>()
                    // where a loop's middle ends beside the ground taken, as a line's end does beside another fill's beads
                    val stop by lazy { Offset.offset(taken, reachUm(width, height, s.infillWallOverlap) + contactInset(width, height) - Math.round(s.infillWallOverlap * width)).map { it.reversed() } }
                    for ((o, hs) in Polygons.group(region)) {
                        val piece = listOf(o) + hs
                        if (Booleans.intersection(piece, taken).isEmpty()) rest += piece
                        else if (!band(o, hs)) rest += Booleans.difference(piece, taken)
                        else {
                            val area = piece.sumOf { it.signedAreaMm2() }; val um = 2 * area / piece.sumOf { it.perimeterMm() } * 1000
                            val loopsN = Math.max(1, Math.round(um / spacing).toInt()); val share = um / loopsN
                            val widthK = Math.round(share + height * (1 - Math.PI / 4))
                            for (k in 0 until loopsN) for (pc in SurfaceFill.outOfHoles(Offset.offset(listOf(o), -Math.round(share * (k + 0.5))).filter { it.isCcw() && it.signedAreaMm2() > 0.01 }, hs + stop, 0L, shortestPieceUm(widthK)))
                                if ((if (pc.closed) Polygon(pc.xy).perimeterMm() * 1000 else polylineLength(pc.xy)) >= shortestPieceUm(width))
                                    paths.add(if (pc.closed) ToolPath(feature, seamAtBack(Polygon(pc.xy)).xy, true, widthK, height) else ToolPath(feature, pc.xy, false, widthK, height))
                        }
                    }
                    return hatch(rest, feature, width, spacing, angles, height, phases, beside)
                }
                var hatchRegion = region
                if (feature != Feature.SPARSE) {
                    // 1. Ring-shaped bands up to MAX_CONCENTRIC_LINES wide get loops along the band
                    //    (no fragmented toolpaths: hatching a ring gives a saw-tooth of micro-segments).
                    //    Detected on the RAW region: a sliver filter first would pinch a
                    //    thin ring into crescents that then get hatched.
                    //    A NARROW region without holes (under MAX_CONCENTRIC_LINES across) gets loops too,
                    //    each covering both sides: crossed by the hatch, it is mostly line ends - a wedge
                    //    of air or a connector laid on the wall at every one - while loops along its
                    //    outline have no ends at the walls at all (the testplate's pillars and slot strips).
                    //    Loop count from its depth (the largest
                    //    inward offset that leaves anything), widths adjusted so the loops fill it exactly.
                    val leftovers = ArrayList<Polygon>()
                    for ((outer, holes) in Polygons.group(region)) {
                        val area = outer.signedAreaMm2() + holes.sumOf { it.signedAreaMm2() }
                        val perim = outer.perimeterMm() + holes.sumOf { it.perimeterMm() }
                        val maxDepth = MAX_CONCENTRIC_LINES * spacing / 2
                        val narrow = holes.isEmpty() && area > 0.0 && Offset.offset(listOf(outer), -maxDepth).isEmpty()
                        val bandUm = when {
                            narrow -> { var lo = 0L; var hi = maxDepth
                                repeat(8) { val mid = (lo + hi) / 2; if (Offset.offset(listOf(outer), -mid).isEmpty()) hi = mid else lo = mid }
                                lo.toDouble() }
                            perim > 0 -> 2 * area / perim * 1000
                            else -> 0.0
                        }
                        if (!narrow && (holes.isEmpty() || area <= 0.0 || bandUm > MAX_CONCENTRIC_LINES * spacing)) { leftovers.add(outer); leftovers.addAll(holes); continue }
                        if (bandUm < width / (if (narrow) 4 else 2)) { droppedHere += area; continue }   // an unprintable hairline
                        val loopsN = Math.max(1, Math.round(bandUm / spacing).toInt())
                        val share = bandUm / loopsN                              // spacing each loop fills
                        // a narrow region too thin for a loop of at least half a line (testplate slot
                        // strip, 0.24 mm: a 0.16 mm "bead", thinner than the layer) is left to the hatch, which crosses it
                        // with lines as long as it is wide. Internal solid (hidden) is left out there, as a hairline is: such
                        // a strip (the shell's band beside a steep face, a fraction of a line wide) was laid as a zigzag of
                        // line ends a fraction of a millimeter each, often a restart of its own; where a line fits down
                        // it, it gets one below (FillGaps)
                        if (narrow && share < spacing / 2) { if (feature == Feature.SOLID) droppedHere += area else leftovers.add(outer); continue }
                        val widthK = Math.round(share + h * (1 - Math.PI / 4))   // extrusion width with that spacing
                        var placed = false
                        for (k in 0 until loopsN) {
                            val d = Math.round(share * (k + 0.5))
                            val loops = Offset.offset(listOf(outer), -d).filter { lp -> lp.isCcw() && lp.signedAreaMm2() > 0.01 }
                            // an internal solid loop or piece shorter than a line's shortest piece is a dab, as a stub of the hatch is
                            // (below): left out, and a line laid in its ground where that is a hole (FillGaps)
                            fun dab(lengthUm: Double) = feature == Feature.SOLID && lengthUm < shortestPieceUm(width)
                            if (holes.isEmpty()) for (lp in loops) {
                                placed = true
                                if (dab(lp.perimeterMm() * 1000)) { droppedHere += lp.perimeterMm() * widthK / 1000; continue }
                                paths.add(ToolPath(feature, seamAtBack(lp).xy, true, widthK, h))
                            }
                            // a band's loops follow its outer edge; where the band is narrower than its mean width they would
                            // run on over its hole (the walls round it, or the fill inside it: a Benchy's deck ring would lay two
                            // loops on its cabin's inner wall), so each is cut where its middle leaves the band
                            else for (pc in SurfaceFill.outOfHoles(loops, holes, 0L, shortestPieceUm(widthK))) {
                                placed = true
                                val lenUm = if (pc.closed) Polygon(pc.xy).perimeterMm() * 1000 else polylineLength(pc.xy)
                                if (dab(lenUm)) { droppedHere += lenUm * widthK / 1e6; continue }
                                paths.add(if (pc.closed) ToolPath(feature, seamAtBack(Polygon(pc.xy)).xy, true, widthK, h) else ToolPath(feature, pc.xy, false, widthK, h))
                            }
                        }
                        if (!placed) { leftovers.add(outer); leftovers.addAll(holes) }
                    }
                    if (leftovers.isEmpty()) return
                    // 2. What is left gets hatched, minus slivers narrower than half a line (an opening
                    //    by w/4). Without it, the slivers along a wall are hatched into hundreds of short solid dashes.
                    val q = width / 4
                    val cleaned = Offset.offset(Offset.offset(leftovers, -q), q)
                    droppedHere += leftovers.sumOf { it.signedAreaMm2() } - cleaned.sumOf { it.signedAreaMm2() }
                    hatchRegion = cleaned
                    if (hatchRegion.isEmpty()) return
                }
                // Lines are clipped with their CENTER on the region's edge, so the region is first
                // pulled in to where a bead of this width merely touches the wall bead beside it -
                // the same center distance as between any two neighboring beads, w/2 - h(1 - pi/4)
                // from the wall's edge - and infill_wall_overlap then adds its bonding overlap on
                // top. Clipping on the wall's edge itself would lay half of every line end and every
                // linking run on the wall.
                // Where the region shares an edge with another of the layer's fills that owns that edge ([beside]: the
                // layer's fills), there is no wall at the edge: the owner's lines are, laid against the edge as against a
                // wall, and these lines are placed against the owner's beads the same way (bead contact, then the line-end
                // overlap). Both placed against the edge itself, their line ends and linking runs lay over each other along
                // it, 0.25 to 0.30 mm wide (the pre-print check's laid-twice rule); both placed at bead contact with no
                // overlap, the gaps between their line ends' round caps meet in a bare seam about 0.3 mm wide (FillContactTest).
                val grown = Offset.offset(hatchRegion, Math.round(s.infillWallOverlap * width) - contactInset(width, height))
                    .let { g -> if (beside == null || g.isEmpty()) g else Booleans.difference(g, beside(contactInset(width, height) - Math.round(s.infillWallOverlap * width))) }
                if (feature == Feature.SPARSE && s.sparsePattern == "gyroid") {
                    // gyroid: the surface's cross-section at the layer's middle height, [spacing] its period (Gyroid)
                    for (pl in Gyroid.curves(grown, spacing, layerTopsUm[i] - height / 2.0, sparseCenter, shortestPieceUm(width), s.sparseChordUm ?: 0L))
                        paths.add(ToolPath(feature, pl, false, width, height))
                    return
                }
                if (feature == Feature.SPARSE) {
                    // all directions linked together: ends of crossing lines meet near each other at
                    // the wall (see Linker.linkAll)
                    val segs = angles.mapIndexed { j, a -> Hatch.indexed(grown, a, spacing, phases?.get(j) ?: 0.0).let { (sg, ix) -> Hatch.throughGrazes(sg, ix, grown, width).first } }.let { parts ->
                        val all = LongArray(parts.sumOf { it.size }); var o = 0
                        for (p in parts) { p.copyInto(all, o); o += p.size }
                        all
                    }
                    for (chain in plymeld.geom.Linker.linkAll(segs, grown, s.anchorMaxUm ?: ANCHOR_SPACINGS * spacing)) {
                        // a sparse stub shorter than a line's shortest piece is a blob, not infill: it carries
                        // nothing and costs a travel (grid lines clipped at a region's corner)
                        if (polylineLength(chain) < shortestPieceUm(width)) { droppedHere += polylineLength(chain) * width / 1e6; continue }
                        paths.add(ToolPath(feature, chain, false, width, height))
                    }
                    return
                }
                for (a in angles) {
                    // a line only grazing a corner of what is outside the region is laid through it (Hatch.throughGrazes)
                    val (segs, lineIdx) = Hatch.indexed(grown, a, spacing).let { (sg, ix) -> Hatch.throughGrazes(sg, ix, grown, width) }
                    // Link neighboring lines along the region boundary: one continuous run instead of a
                    // retract + travel per line, the connector at most ANCHOR_SPACINGS line spacings
                    // (sparse / internal solid: another slicer's anchor limit instead, when one is set).
                    // Only to the ADJACENT line (Linker); the monotonic fills (top, bottom, internal solid) also end a
                    // chain where the fill merges past a hole, so their blocks can go in sweep order.
                    val limit = if (feature == Feature.SPARSE || feature == Feature.SOLID) s.anchorMaxUm ?: ANCHOR_SPACINGS * spacing else ANCHOR_SPACINGS * spacing
                    // a curved band's top laid uphill (plan.technique.curved.top_order = "uphill"): laid
                    // one way across the peak, the half the sweep goes down has each new line below the last, beside it, where the
                    // nozzle's flat tip can drag through it and roughen that half. The lines split at the scanline where the surface is highest, each side linked on its
                    // own, each chain turned to start at its low end, the chains laid from the lowest start up ([ToolPath.climbFrom])
                    if (feature == Feature.TOP && s.curvedTopUphill && surfaceTop != null && segs.isNotEmpty()) {
                        val n = segs.size / 4
                        fun zAt(x: Long, y: Long) = surfaceTop(x / 1000.0, y / 1000.0)
                        val sum = HashMap<Int, Double>(); val cnt = HashMap<Int, Int>()
                        for (k in 0 until n) {
                            val z = zAt((segs[4 * k] + segs[4 * k + 2]) / 2, (segs[4 * k + 1] + segs[4 * k + 3]) / 2)
                            if (z.isNaN()) continue
                            sum.merge(lineIdx[k], z, Double::plus); cnt.merge(lineIdx[k], 1, Int::plus)
                        }
                        val mean = sum.mapValues { (j, z) -> z / cnt.getValue(j) }
                        if (mean.isNotEmpty() && mean.values.max() - mean.values.min() > CLIMB_MIN_RISE_MM) {
                            val ridge = mean.maxBy { it.value }.key
                            // which scanline each segment end lies on: a chain is turned by the lines it starts and ends on, so
                            // it runs towards the ridge (not by the surface at its two ends: a chain over a foot's top has both
                            // ends flat and its middle lines rising onto the slope, and would be left running down them)
                            val lineAt = HashMap<Pair<Long, Long>, Int>()
                            for (k in 0 until n) { lineAt[segs[4 * k] to segs[4 * k + 1]] = lineIdx[k]; lineAt[segs[4 * k + 2] to segs[4 * k + 3]] = lineIdx[k] }
                            for (low in listOf(true, false)) {
                                val ks = (0 until n).filter { (lineIdx[it] <= ridge) == low }
                                if (ks.isEmpty()) continue
                                val sg = LongArray(ks.size * 4) { segs[4 * ks[it / 4] + it % 4] }
                                val ix = IntArray(ks.size) { lineIdx[ks[it]] }
                                for (chain in plymeld.geom.Linker.link(sg, ix, grown, limit, breakAtSplits = true)) {
                                    val m = chain.size / 2
                                    val a = lineAt[chain[0] to chain[1]] ?: ridge; val b = lineAt[chain[2 * m - 2] to chain[2 * m - 1]] ?: ridge
                                    // towards the ridge: ascending scanlines below it, descending above it
                                    val turn = if (low) a > b else a < b
                                    val xy = if (!turn) chain else LongArray(chain.size) { chain[(m - 1 - it / 2) * 2 + it % 2] }
                                    val start = if (turn) b else a
                                    // laid from the lowest start up; at one height, the start farther from the ridge first
                                    val key = (mean[start] ?: 0.0) - 1e-6 * Math.abs(start - ridge)
                                    paths.add(ToolPath(feature, xy, false, width, height, climbFrom = key))
                                }
                            }
                            continue
                        }
                    }
                    for (chain in plymeld.geom.Linker.link(segs, lineIdx, grown, limit, breakAtSplits = feature in monotonic)) {
                        // a sparse or internal solid stub shorter than a line's shortest piece is a blob, not infill: it carries
                        // nothing and costs a travel, often a retraction and its restart (grid lines clipped at a region's
                        // corner, a solid line across a sliver's tip; a hole that leaves in solid ground gets its line below,
                        // FillGaps); a visible surface keeps every line
                        if ((feature == Feature.SPARSE || feature == Feature.SOLID) && polylineLength(chain) < shortestPieceUm(width)) { droppedHere += polylineLength(chain) * width / 1e6; continue }
                        paths.add(ToolPath(feature, chain, false, width, height))
                    }
                }
            }
            val solidW = if (first) s.firstLayerWidthUm else s.solidWidthUm
            /** A solid surface in its pattern: line patterns hatch; concentric-outside-in, concentric-inside-out, and archimedeanchords per [SurfaceFill]. */
            var ringSeq = 0
            fun surface(region: List<Polygon>, feature: Feature, width: Long, spacing: Long, angles: List<Double>, pattern: String,
                        beside: ((Long) -> List<Polygon>)? = null) {
                if (region.isEmpty()) return
                // the rings start half a spacing inside this; beside a fill that owns the edge ([beside], hatch), the first
                // runs along that fill's beads at bead contact, as along a wall's
                val grown = { Offset.offset(region, Math.round(s.infillWallOverlap * width)).let { g -> if (beside == null || g.isEmpty()) g else
                    Booleans.difference(g, beside(contactInset(width, h) - Walls.spacing(width, h) / 2)) } }
                // archimedean chords are clipped on the region's edge like hatch lines: contact placement (see hatch)
                val clipped = { Offset.offset(region, Math.round(s.infillWallOverlap * width) - contactInset(width, h))
                    .let { g -> if (beside == null || g.isEmpty()) g else Booleans.difference(g, beside(contactInset(width, h) - Math.round(s.infillWallOverlap * width))) } }
                when (pattern) {
                    in SurfaceFill.LINE_PATTERNS -> hatch(region, feature, width, spacing, angles, beside = beside)
                    // the ring patterns are laid in the order given here ([ToolPath.sequence]): whole rings one after another in one
                    // direction, the rings joined into one path where they lie side by side (SurfaceFill.joined: one start, not one per ring);
                    // the first starts at the back
                    "concentric-outside-in" -> for (pc in SurfaceFill.joined(SurfaceFill.concentricCut(grown(), spacing, shortestPieceUm(width))
                            .map { if (it.closed) SurfaceFill.Piece(seamAtBack(Polygon(it.xy)).xy, true) else it }, 2 * spacing))
                        paths.add(ToolPath(feature, pc.xy, pc.closed, width, h, sequence = ringSeq++))
                    "archimedeanchords" -> for (pl in SurfaceFill.archimedeanChords(clipped(), spacing, shortestPieceUm(width))) paths.add(ToolPath(feature, pl, false, width, h))
                    // circles around the piece's middle, arcs where they do not fit (contact placement, as the chords; SurfaceFill.circles),
                    // each running on past its arc beside a wall it runs along, narrowed to what lies within its reach past the
                    // region's edge (reachUm; beside a fill that owns the edge, up to that fill's plastic less this line's reach),
                    // less the slicing tolerance (the wall is known no closer: run along it at its reach, the line read as laid
                    // over the wall in specks a few microns wide all along); a whole circle joins the circles beside it, as the
                    // outside-in rings do. The arcs are laid back and forth, one stretch of the surface finished before the next
                    // (SurfaceFill.backAndForth), a step from arc to arc no longer than a hatch's link from line to line. That step
                    // is a travel without a retraction, as a link has none ([ringSteps]), not a link: where the arcs run on narrowed
                    // along the edge, a link beside it would lie over them
                    "concentric-inside-out" -> {
                        val ru = reachUm(width, h, s.infillWallOverlap)
                        val reach = Offset.offset(region, ru - s.resolutionUm).let { g -> if (beside == null || g.isEmpty()) g else
                            Booleans.difference(g, beside(s.resolutionUm - ru)) }
                        for (pc in SurfaceFill.backAndForth(SurfaceFill.joined(
                            SurfaceFill.circles(clipped(), spacing, shortestPieceUm(width), width, reach, s.infillWallOverlap, s.resolutionUm, s.minFeatureUm + 2 * s.resolutionUm), 2 * spacing, width), ANCHOR_SPACINGS * spacing)) {
                            // a whole circle laid as an open path round to its start
                            val xy = if (pc.closed) pc.xy + longArrayOf(pc.xy[0], pc.xy[1]) else pc.xy
                            val ws = pc.widths?.let { if (pc.closed) it + it[0] else it }
                            paths.add(ToolPath(feature, xy, false, width, h, retractBefore = !pc.step, widths = ws, sequence = ringSeq++))
                        }
                    }
                    else -> error("${feature.label} pattern '$pattern' is not implemented yet (line patterns, concentric-outside-in, concentric-inside-out, archimedeanchords)")
                }
            }
            // Bridges: direction chosen PER connected region. One angle for the whole layer lets the
            // largest region decide for all: a narrow strip elsewhere on the layer is then crossed a little off its length,
            // in short groups with a retraction each.
            // A bridge's lines are clipped with their center at bead contact with what is around the region (the walls, the
            // infill beside it), then reach on by [grow] (infill_wall_overlap of the line), as every interior line's (hatch).
            // Clipped on the region's edge itself, every line end and every linking run would lie half a line over the walls
            // and the infill beside it (the pre-print check's laid-twice rule)
            // [outward]: an area hanging off one side laid outward from its supported edge (Bridges.bestAngle), where the
            // layer's undersides are laid as bridges
            fun bridgeEach(region: List<Polygon>, below: List<Polygon>, bw: Long, h: Long, out: MutableList<ToolPath>, grow: Long,
                           feature: Feature = Feature.BRIDGE,
                           families: List<Bridges.Family>? = null, owners: ((Long) -> List<Polygon>)? = null, outward: Boolean = false) {
                val sp = Walls.spacing(bw, h)
                // beside a fill that owns the edge, against that fill's beads as against a wall's (hatch)
                val beside = owners?.invoke(contactInset(bw, h) - grow).orEmpty()
                for ((o, hs) in Polygons.group(region)) {
                    val piece = listOf(o) + hs
                    val angle = families?.let { Bridges.internalAngle(piece, below, it, sp, bw) } ?: Bridges.bestAngle(piece, below, sp, bw, outward)
                    val hatchIn = Offset.offset(piece, grow - contactInset(bw, h)).let { g -> if (beside.isEmpty() || g.isEmpty()) g else Booleans.difference(g, beside) }
                    val (segs, idx) = Hatch.indexed(hatchIn, angle, sp).let { (sg, ix) -> Hatch.throughGrazes(sg, ix, hatchIn, bw) }
                    for (chain in plymeld.geom.Linker.link(segs, idx, hatchIn, 3 * sp)) out.add(ToolPath(feature, chain, false, bw, h, null))
                }
            }
            val usualAngle = spanAngle(i) ?: (s.infillAngleDeg + 90.0 * parity)
            val solidAngle = fillAngle[i] ?: usualAngle
            // the base angle of a grid's or cubic's sparse families: a bridge layer's span (fill_angles = "span"), else the object's
            val sparseBase = spanBase[i] ?: s.infillAngleDeg
            var internalSolid = r.internalSolid
            var sparseRegion = r.sparse
            // the sparse region a core group shares is laid by the group's last layer (the core, below)
            if (coreLast[i] >= 0) sparseRegion = Booleans.difference(sparseRegion, coreRegion.getValue(coreLast[i]))
            // The layer's fills are decided first and laid after (below), so that where two of them share an edge each lays
            // its lines against the other's: a bottom surface, a bridge over air, an internal bridge, internal solid,
            // sparse infill (and a narrow piece of it laid solid), a top surface
            var bottomFill: List<Polygon> = emptyList()
            // a bridge over air (on the first layer: over the bed's hollow) and what its direction is chosen by
            var airBridge: List<Polygon> = emptyList()
            var airBelow: List<Polygon> = emptyList()
            val bw = s.nozzleDiameterUm
            if (first && onBed != null) {
                // layers that follow the underside: the bottom over the hollow is in
                // the air, a bridge at the nozzle's width whose direction is chosen by where its lines land on the bed
                // (Bridges.bestAngle: anchored at both ends); its lines reach two widths onto the bed, as a bridge's reach into
                // the solid around it, and the bed's bottom gives that area up
                val q = s.nozzleDiameterUm / 2
                val air = Offset.offset(Offset.offset(Booleans.difference(r.bottomSurface, onBed), -q), q)  // drop hairline slivers
                val anchored = if (air.isEmpty()) emptyList() else Booleans.intersection(Offset.offset(air, 2 * bw), r.bottomSurface)
                bottomFill = Booleans.difference(r.bottomSurface, anchored)
                airBridge = anchored; airBelow = onBed
            } else if (first) {
                bottomFill = r.bottomSurface
            } else if (r.bottomSurface.isNotEmpty()) {
                // a planned insert: the bottom over its socket is laid onto the insert, a bottom surface, not a bridge
                val onInsert = coverAt[i]?.let { Booleans.intersection(r.bottomSurface, it) }.orEmpty()
                bottomFill = onInsert
                var overAir = if (onInsert.isEmpty()) r.bottomSurface else Booleans.difference(r.bottomSurface, onInsert)
                // the waves' area is theirs (above); only what they do not reach is bridged
                if (waveCovered.isNotEmpty() && overAir.isNotEmpty()) overAir = Booleans.difference(overAir, waveCovered)
                // Above the first layer, anything exposed from below spans air: a bridge. Lines
                // reach two widths into the surrounding solid/sparse to anchor; those regions give
                // the anchor area up so nothing is printed twice.
                if (overAir.isNotEmpty()) {
                    val anchored = Booleans.intersection(Offset.offset(overAir, 2 * bw), r.inner).let { if (onInsert.isEmpty()) it else Booleans.difference(it, onInsert) }
                    internalSolid = Booleans.difference(internalSolid, anchored)
                    sparseRegion = Booleans.difference(sparseRegion, anchored)
                    airBridge = anchored; airBelow = bridgeAnchors[i] ?: allPrinted[i - 1]
                }
            }
            // a top surface gives a bridge's anchor area up as the solid and sparse infill do (a shelf one layer thick is
            // both: laid as the bridge, once)
            val topRegion = if (airBridge.isEmpty() || r.topSurface.isEmpty()) r.topSurface else Booleans.difference(r.topSurface, airBridge)
            var ib: List<Polygon> = emptyList()
            if (!first) {
                // Internal bridge: solid laid directly over the layer below's SPARSE infill spans the
                // gaps between infill lines, so it is printed as a bridge. Support for the angle
                // search = the layer below's material that is not sparse infill.
                val overSparse = Booleans.intersection(internalSolid, allSparse[i - 1])
                val q = s.nozzleDiameterUm / 2
                // Ring bands (<= MAX_CONCENTRIC_LINES wide, anchored by walls and shell) are NOT
                // bridged: they keep their concentric loops (bridged, a ring band breaks into hundreds of micro-runs).
                val ringLimit = MAX_CONCENTRIC_LINES * Walls.spacing(solidW, h)
                val wideOverSparse = Polygons.group(overSparse).filter { (o, hs) ->
                    val area = o.signedAreaMm2() + hs.sumOf { it.signedAreaMm2() }
                    val perim = o.perimeterMm() + hs.sumOf { it.perimeterMm() }
                    !(hs.isNotEmpty() && perim > 0 && 2 * area / perim * 1000 <= ringLimit)
                }.flatMap { (o, hs) -> listOf(o) + hs }
                ib = Offset.offset(Offset.offset(wideOverSparse, -q), q)  // drop hairline slivers
                if (ib.isNotEmpty()) internalSolid = Booleans.difference(internalSolid, ib)
            }
            // The cover of the layer below's wave overhangs (WaveCover): of what this layer lays over their beads inside its walls,
            // solid, sparse, or its top, all of it is the cover's, laid once, with the two widths of the fills beside it that its
            // lines start on (as a bridge's do); the rest of the layer's fills are as anywhere. Not a lifted bridge's layers
            val under = if (waveCover && i > 1 && (bridgeAnchors.isEmpty() || i < bridgeAnchors.keys.min())) wavedAt[i - 1].value else null
            var topLeft = topRegion
            val cover = if (under == null) null else {
                val inside = (if (s.sparseDensity > 0) internalSolid + sparseRegion else internalSolid) + topRegion
                val region = WaveCover.area(Booleans.unionPositive(inside), under.covered, 2 * bw, bw)
                // a line shorter than it is wide is a dab: left out
                if (region.isEmpty()) null else WaveCover.lines(region, under.beads, under.covered, Booleans.difference(allPrinted[i - 1], under.covered),
                    contactInset(solidW, h) - Math.round(s.infillWallOverlap * solidW), Walls.spacing(solidW, h), solidW, solidW)
            }
            val coverArea = cover?.area ?: emptyList()
            val solidWhole = internalSolid
            if (coverArea.isNotEmpty()) {
                // a piece the cover does not reach stays as it is, to the point
                fun off(p: List<Polygon>) = Polygons.group(p).flatMap { (o, hs) -> val piece = listOf(o) + hs
                    if (Booleans.intersection(piece, coverArea).isEmpty()) piece else Booleans.difference(piece, coverArea) }
                internalSolid = off(internalSolid); sparseRegion = off(sparseRegion); topLeft = off(topRegion)
            }
            val sparseW = if (first) s.firstLayerWidthUm else s.sparseWidthUm
            // Sparse patterns. Each family of lines is spaced (families x bead spacing / density) so
            // the pattern holds the density whatever its family count.
            //  - rectilinear: one direction, turned 90 deg every layer
            //  - grid: two directions, 90 deg apart, on every layer
            //  - cubic: a lattice of cubes standing on a corner (body diagonal vertical), cut by the
            //    layer: three families 120 deg apart; each face plane crosses the layer on a line that
            //    moves z/sqrt(2) along its normal per unit of height, so the layers stack into tilted
            //    faces (plymeld's derivation from the geometry).
            //  - gyroid: curves, the gyroid surface's cross-section (Gyroid); no line of a layer crosses another; the
            //    "spacing" is its period, and the infill angle does not apply
            val (sparseFamilies, sparseAngles) = when (s.sparsePattern) {
                "rectilinear" -> 1 to listOf(solidAngle)
                "grid" -> 2 to listOf(sparseBase, sparseBase + 90)
                "cubic" -> 3 to List(3) { sparseBase + 120.0 * it }
                "gyroid" -> 1 to emptyList()
                else -> error("sparse infill pattern '${s.sparsePattern}' is not implemented yet (rectilinear, grid, cubic, gyroid)")
            }
            /** The pattern's spacing for beads [hh] high: line families' spacing, or the gyroid's period. */
            fun sparseStep(hh: Long): Long = if (s.sparsePattern == "gyroid") Gyroid.periodUm(Walls.spacing(sparseW, hh).toDouble(), s.sparseDensity)
                else Math.round(Walls.spacing(sparseW, hh) / s.sparseDensity * sparseFamilies)
            val sparseSpacing = sparseStep(h)
            // each family laid out from the object's center (patternCenter), cubic's also moving with height
            fun sparsePhasesAt(zUm: Long, spacing: Long): List<Double> =
                sparseAngles.map { a -> centered(a, spacing, sparseCenter, if (s.sparsePattern == "cubic") -zUm / Math.sqrt(2.0) else 0.0) }
            // A sparse pattern needs about one of its own cells to form; a piece narrower than that
            // only gets fragments (no fragmented toolpaths: runs under a millimeter along a hull's sides). Such a piece
            // gets ONE continuous loop half a line inside its edge: 2 line widths of plastic per mm,
            // which equals the pattern's own d x width exactly at one cell wide and is less than solid
            // below it. Too thin for even one loop: left as a gap between walls.
            // How narrow (an option): narrower than plan.layer.infill.narrow.cells cells (default 1).
            // (a gyroid's cell: half its period, the distance between its neighboring curves, as a family's line spacing)
            val narrowUm = sparseNarrowUm(s, sparseW, h)
            // Narrowness is judged LOCALLY: an opening by half that width keeps what is wide enough for
            // the pattern; only what it removes is narrow. Judging whole connected pieces instead would leave a wide area
            // joined to a thin strip (the Benchy's bow, 10 mm wide, joined to the strip around the deck at z 8.0-8.2) with
            // nothing but an edge loop.
            val (narrowSparse, wideSparse) = narrowSplit(sparseRegion, narrowUm)
            val narrowAll = narrowSparse.flatMap { (o, hs) -> listOf(o) + hs }
            val wideAll = wideSparse.flatMap { (o, hs) -> listOf(o) + hs }
            val topW = if (first) s.firstLayerWidthUm else s.topWidthUm
            // The layer's fills. Where two share an edge, one owns it: a wave overhang's cover (laid before the island's walls
            // and the others, its lines ending on what is supported), then the top (the face seen), then a bottom, a bridge over air, an internal bridge, internal solid, a narrow piece of sparse laid solid, sparse. The
            // owner lays its lines against the edge as against a wall's bead (bead contact, then the line-end overlap), the
            // other against the owner's beads as against a wall's: nothing lies twice beyond what a fill and a wall overlap
            // by plan, and the line ends meeting the owner's beads overlap them as line ends overlap a wall, so the gaps
            // between round caps are closed as they are at a wall.
            val narrowSolid = if (s.narrowFill == "solid") narrowAll else emptyList()
            val sparseFill = (if (s.narrowFill == "solid") wideAll else narrowAll + wideAll) + (if (coreLast[i] == i) coreRegion.getValue(i) else emptyList())
            val fills = listOf(bottomFill, airBridge, ib, internalSolid, narrowSolid, sparseFill, topLeft, coverArea)
            val fillWidth = longArrayOf(solidW, bw, bw, solidW, solidW, sparseW, topW, solidW)
            val owns = intArrayOf(5, 4, 3, 2, 1, 0, 6, 7)
            /**
             * The fills that own an edge fill [k] shares with them, each grown by its lines' reach past its edge ([reachUm]) and
             * [inset]: the area a line of [k] keeps its center out of to lie [inset] from their beads' edge. Null when no
             * fill beside it owns an edge.
             */
            fun ownersOf(k: Int): ((Long) -> List<Polygon>)? {
                if (fills[k].isEmpty()) return null
                val js = fills.indices.filter { it != k && owns[it] > owns[k] && fills[it].isNotEmpty() }
                if (js.isEmpty()) return null
                return { inset ->
                    var acc: List<Polygon> = emptyList()
                    for (j in js) Offset.offset(fills[j], reachUm(fillWidth[j], h, s.infillWallOverlap) + inset).let { g -> acc = if (acc.isEmpty()) g else Booleans.union(acc, g) }
                    acc
                }
            }
            cover?.lines?.forEachIndexed { k, xy -> paths.add(ToolPath(Feature.COVER, xy, false, solidW, h, sequence = k)) }
            if (bottomFill.isNotEmpty()) surface(bottomFill, Feature.BOTTOM, solidW, Walls.spacing(solidW, h), listOf(solidAngle), s.bottomPattern, ownersOf(0))
            // above the first layer, a layer whose undersides are not grown as wave overhangs lays an area hanging off one side
            // outward from its supported edge; a layer with waves bridges only what they leave, as the score by both ends picks
            if (airBridge.isNotEmpty()) bridgeEach(airBridge, airBelow, bw, h, paths, grow = Math.round(s.infillWallOverlap * bw), owners = ownersOf(1),
                outward = !first && !waveHere)
            if (ib.isNotEmpty()) {
                val support = Booleans.difference(allPrinted[i - 1], allSparse[i - 1])
                val across = whole?.sparseFamilies?.get(i - 1) ?: sparseFamilies(s, i - 1, layerTopsUm[i - 1], hs[i - 1], spanAngle(i - 1), spanBase[i - 1] ?: s.infillAngleDeg, sparseCenter)
                bridgeEach(ib, support, bw, h, paths, grow = Math.round(s.infillWallOverlap * bw), feature = Feature.INTERNAL_BRIDGE, families = across, owners = ownersOf(2))
            }
            // internal solid is hidden: plain lines, the fastest fill
            hatch(solidWhole, Feature.SOLID, solidW, Walls.spacing(solidW, h), listOf(solidAngle), beside = ownersOf(3), taken = coverArea)
            // The loop runs ALONGSIDE the wall, so it sits as a neighboring wall does: at bead contact.
            // (infill_wall_overlap is for line ENDS, which touch a wall only with their cap; along a
            // whole loop it would lay a double band the full length of the walls.) Half a line in would leave a crack on
            // both sides. A region too thin for a loop half a line in still gets none. Beside a fill that owns the edge, at bead contact with its beads.
            val loopInset = contactInset(sparseW, h)
            // or, with plan.layer.infill.narrow.fill = solid (an option), solid like internal solid infill
            if (s.narrowFill == "solid") hatch(narrowSolid, Feature.SOLID, solidW, Walls.spacing(solidW, h), listOf(solidAngle), beside = ownersOf(4))
            else if (narrowSparse.isNotEmpty()) {
                val beside = ownersOf(5)?.invoke(loopInset).orEmpty()
                for ((o, hs) in narrowSparse) if (Offset.offset(listOf(o) + hs, -sparseW / 2).isNotEmpty())
                    for (lp in Offset.offset(listOf(o) + hs, -loopInset).let { if (beside.isEmpty() || it.isEmpty()) it else Booleans.difference(it, beside) })
                        if (lp.size >= 3 && Math.abs(lp.signedAreaMm2()) > 0.01 && lp.perimeterMm() * 1000 >= shortestPieceUm(sparseW)) paths.add(ToolPath(Feature.SPARSE, seamAtBack(lp).xy, true, sparseW, h))
            }
            val sparseOwners = ownersOf(5)
            hatch(wideAll, Feature.SPARSE, sparseW, sparseSpacing, sparseAngles, phases = sparsePhasesAt(layerTopsUm[i], sparseSpacing), beside = sparseOwners)
            // the core: the group's shared sparse infill, the group's height thick, spaced for that bead
            if (coreLast[i] == i) {
                val hc = coreHeight.getValue(i)
                val coreSpacing = sparseStep(hc)
                hatch(coreRegion.getValue(i), Feature.SPARSE, sparseW, coreSpacing, sparseAngles, height = hc, phases = sparsePhasesAt(layerTopsUm[i], coreSpacing), beside = sparseOwners)
            }
            // the top surface at its usual angle even on a bridge laid all along (lines across the bridge allowed on its
            // finishing layers)
            surface(topLeft, Feature.TOP, topW, Walls.spacing(topW, h), listOf(usualAngle), s.topPattern, ownersOf(6))
            // the ground those lines and the walls leave bare, where a line fits: a line down it (FillGaps)
            FillGaps.lay(paths, listOf(FillGaps.Fill(Feature.COVER, coverArea, solidW), FillGaps.Fill(Feature.TOP, topLeft, topW), FillGaps.Fill(Feature.BOTTOM, bottomFill, solidW), FillGaps.Fill(Feature.BRIDGE, airBridge, bw),
                FillGaps.Fill(Feature.INTERNAL_BRIDGE, ib, bw), FillGaps.Fill(Feature.SOLID, internalSolid + narrowSolid, solidW)), sparseRegion, if (coreLast[i] >= 0) coreRegion.getValue(coreLast[i]) else emptyList(),
                effOutlines[i], s, h, first, omitted, waveCovered, asPrinted[i], allPrinted[i], gapSpotsWhole)
            // Ironing (ironing_type "top"): the layer's whole exposed top — this layer minus the next,
            // walls included, less the areas left out ([omit]) — shrunk by half a line (+ ironing_inset) so
            // the nozzle stays inside the edges. Other ironing types are not implemented.
            if (!first && s.ironingType != "none") {
                require(s.ironingType == "top") { "ironing_type '${s.ironingType}' is not implemented yet (only 'top')" }
                val above = if (i + 1 < n) allEff[i + 1] else emptyList()
                val exposedAll = if (above.isEmpty()) effOutlines[i] else Booleans.difference(effOutlines[i], above)
                val exposed = if (omitted.isEmpty() || exposedAll.isEmpty()) exposedAll else Booleans.difference(exposedAll, omitted)
                val region = if (exposed.isEmpty()) exposed else Offset.offset(exposed, -(s.nozzleDiameterUm / 2 + s.ironingInsetUm))
                if (region.isNotEmpty()) {
                    val fd = s.filamentDiameterMm
                    val ePerMm = s.ironingFlow * (s.ironingSpacingUm / 1000.0) * (h / 1000.0) / (Math.PI * fd * fd / 4) * s.flowRatio
                    val (segs, idx) = Hatch.indexed(region, s.ironingAngleDeg, s.ironingSpacingUm)
                    for (chain in plymeld.geom.Linker.link(segs, idx, region, 3 * s.ironingSpacingUm, breakAtSplits = true))
                        paths.add(ToolPath(Feature.IRONING, chain, false, s.nozzleDiameterUm, h, null, ePerMm))
                }
            }
            Built(paths, droppedHere)
            }
        }
        // the omitted areas' paths left out ([omit]), before the order is made (a path after one left out would be entered from
        // where that one ended)
        val built = if (omit == null) builtAll else builtAll.mapIndexed { i, b ->
            val areas = omit.getOrNull(i).orEmpty()
            if (areas.isEmpty()) b else {
                val groups = Polygons.group(areas)
                Built(b.paths.filter { p -> groups.none { (o, hs) -> Polygons.contains(o, p.xy[0], p.xy[1]) && hs.none { Polygons.contains(it, p.xy[0], p.xy[1]) } } }, b.dropped)
            }
        }
        for (i in 0 until n) {
            // the layer's print order from its built paths and where the head is (LayerCache): a layer under an unchanged one
            // starts where it did, so the whole stack below a change comes back as it was
            // the hidden core where this layer skips it: travels over it retract (overPlastic), so it is part of the key
            val open = if (coreLast[i] >= 0 && coreLast[i] != i) coreRegion.getValue(coreLast[i]) else emptyList()
            val kb = LayerCache.Builder("order").text(sk).text(i).text(hs[i]).text(layerTopsUm[i]).text(endX).text(endY).polys(effOutlines[i]).polys(asPrinted[i]).polys(open)
            for (p in built[i].paths) {
                kb.text(p.feature.ordinal).text(p.closed).text(p.widthUm).text(p.heightUm).text(p.ePerMmOverride).text(p.retractBefore).text(p.scarfUm).text(p.scarfStart).longs(p.xy)
                p.sequence.let { if (it >= 0) kb.text("sequence").text(it) }; p.flowShares?.let { fs -> kb.text("flow").longs(LongArray(fs.size) { fs[it].toRawBits() }) }
                p.widths?.let { kb.longs(it) }; p.overhangShare?.let { kb.longs(LongArray(it.size) { k -> it[k].toLong() }) }
            }
            val (orderedPaths, ex, ey) = LayerCache.get(kb.build(), { t: Triple<List<ToolPath>, Long, Long> -> LayerCache.bytesOfPaths(t.first) }, s) {
            var lastX = endX; var lastY = endY
            val first = i == 0
            val h = hs[i]
            val paths = built[i].paths
            // Order. Brim and support first, across the layer. Then ISLAND BY ISLAND (each separate
            // piece of the layer's outline): the nearest unvisited island next, and inside it the
            // feature groups in sequence, each nearest-first from where the last path ended. Printing
            // feature by feature across all islands would criss-cross every layer.
            val first3 = listOf(Feature.BRIM, Feature.SUPPORT, Feature.SUPPORT_INTERFACE)
            // a bridge's first two layers laid as waves together (wave.layers = "2"): its beads last, after the fill over the
            // supports, so nothing low near a support is laid once the beads stand at the peak (the fill over the
            // feet laid after them would put the head further under the second layer's peak than its nozzle height)
            // (and chevron fronts, wave.front = "chevron": their last ring lies right over the peak, as high over the strip on
            // the supports as the nozzle's height)
            // (and on request, plan.technique.bridge.wave.after_supported: the first lines attach to the strip already laid over
            // the supports, not to the supports' bare edge)
            val wavesLast = s.bridgeFirstLayerWave && (s.bridgeWaveLayers == 2 || s.bridgeWaveChevron || s.bridgeWaveAfterSupported) && bridgeAnchors.isNotEmpty() && i == bridgeAnchors.keys.min()
            val fills = listOf(Feature.WAVE, Feature.BOTTOM, Feature.BRIDGE, Feature.INTERNAL_BRIDGE, Feature.SOLID, Feature.SPARSE, Feature.TOP, Feature.IRONING)
            val inIsland = (if (s.innerWallsFirst) listOf(Feature.INNER_WALL, Feature.OUTER_WALL) else listOf(Feature.OUTER_WALL, Feature.INNER_WALL)) +
                (if (wavesLast) fills - Feature.WAVE + Feature.WAVE else fills)
            // A travel between two INTERNAL fill paths that stays inside the part — within the inner
            // edge of the outer wall — can only ooze where nothing is seen: no retraction, no lift (and over plastic this
            // layer lays: overPlastic, below).
            val hidden = if (first) emptyList() else Offset.offset(effOutlines[i], -s.outerWallWidthUm)
            val hiddenGroups = Polygons.group(hidden)
            val edges = hidden.flatMap { p -> (0 until p.size).map { e -> val j = (e + 1) % p.size; plymeld.geom.IntPoint(p.x(e), p.y(e)) to plymeld.geom.IntPoint(p.x(j), p.y(j)) } }
            fun insideHidden(x: Long, y: Long) = hiddenGroups.any { (o, hs) -> Polygons.contains(o, x, y) && hs.none { Polygons.contains(it, x, y) } }
            fun staysHidden(x0: Long, y0: Long, x1: Long, y1: Long): Boolean {
                if (!insideHidden(x0, y0) || !insideHidden(x1, y1)) return false
                val p0 = plymeld.geom.IntPoint(x0, y0); val p1 = plymeld.geom.IntPoint(x1, y1)
                return edges.none { (c, d) -> plymeld.geom.Segments.intersects(p0, p1, c, d) }
            }
            val interior = setOf(Feature.SPARSE, Feature.SOLID)
            // Ordering fills: a travel that will need a retraction costs, on top of its length, the
            // distance travel covers in the time of the retract and the de-retract (from the settings;
            // e.g. 500 mm/s x 2 x 0.8 mm / 30 mm/s = 26.7 mm). Plain nearest-first hops across holes, a retraction each.
            val retractCostUm = s.travelSpeed * (s.retractMm / s.retractSpeed + s.retractMm / s.deretractSpeed) * 1000
            // a travel no longer than hardware.filament.retract.travel.min never retracts (the writer's rule): ordered at its
            // length alone (Ordering's freeUm), and a path whose travel would retract is put beside a path ending that near it
            val minTravelUm = s.retractMinTravelMm * 1000
            val interiorExtra: ((Long, Long, Long, Long) -> Double)? =
                if (hidden.isEmpty()) null else { x0, y0, x1, y1 -> if (staysHidden(x0, y0, x1, y1)) 0.0 else retractCostUm }
            // Ordering walls (plan.mechanism.motion.no_retract_in_island): a travel between an island's wall runs that stays inside it and
            // crosses none of the layer's wall lines needs no retraction; one that would costs the same retraction-equivalent
            // distance as for fills, so the runs chain inside the island (nearest-first can take an island's center line
            // before its inner loop, a little further away, and the travel back to the loop then crosses the line)
            // unset (decided when sliced, RetractionDecision): the travels are marked as if on; the decision keeps or clears the marks
            val wallExtra: ((Long, Long, Long, Long) -> Double)? = if (first || s.noRetractInIsland == false) null else {
                val isl = Islands(effOutlines[i], paths)
                val f: (Long, Long, Long, Long) -> Double = { x0, y0, x1, y1 -> if (isl.clear(x0, y0, x1, y1) { true }) 0.0 else retractCostUm }
                f
            }
            val ordered = ArrayList<ToolPath>(paths.size)
            fun emit(g: List<ToolPath>) {
                if (g.isEmpty()) return
                // a waved bridge's beads in the order grown (one side from its anchor up to the middle, then the other): the
                // order is the technique (nearest-first laid the second side from the middle down)
                val o = if (s.bridgeFirstLayerWave && bridgeAnchors.isNotEmpty() && i == bridgeAnchors.keys.min() && g.all { it.feature == Feature.WAVE }) g
                    // a curved band's top laid uphill: its chains from the lowest start up, each as turned (low end first)
                    else if (g.all { !it.climbFrom.isNaN() }) g.sortedBy { it.climbFrom }
                    // a ring pattern's rings, a wave overhang's joined fronts, and its cover's lines, as generated, then the rest of the group ordered for travel from where they end
                    else if (g.any { it.sequence >= 0 }) {
                        val rings = g.filter { it.sequence >= 0 }.sortedBy { it.sequence }
                        val rest = g.filter { it.sequence < 0 }
                        if (rest.isEmpty()) rings else {
                            val t = rings.last(); val ex = if (t.closed) t.xy[0] else t.xy[t.xy.size - 2]; val ey = if (t.closed) t.xy[1] else t.xy[t.xy.size - 1]
                            rings + Ordering.order(rest, ex, ey)
                        }
                    }
                    // internal solid's travels priced as the other interior fills' (a travel that stays hidden needs no retraction);
                    // internal solid in one path is laid as planned: it is one sweep either way round
                    else if (g[0].feature == Feature.SOLID && g.size == 1) g
                    else if (g[0].feature in monotonic) Ordering.sweep(g, lastX, lastY, if (g[0].feature in interior) interiorExtra else null, freeUm = minTravelUm)
                    else Ordering.order(g, lastX, lastY, if (g.any { it.feature in interior }) interiorExtra
                        else if (g.all { it.feature == Feature.OUTER_WALL || it.feature == Feature.INNER_WALL }) wallExtra else null, freeUm = minTravelUm)
                ordered.addAll(o)
                val tail = o.last()
                if (tail.closed) { lastX = tail.xy[0]; lastY = tail.xy[1] } else { lastX = tail.xy[tail.xy.size - 2]; lastY = tail.xy[tail.xy.size - 1] }
            }
            for (f in first3) emit(paths.filter { it.feature == f })
            // islands: outers of the layer (smallest first, so a piece inside another's hole is found first)
            val islands = Polygons.group(asPrinted[i]).map { it.first }
            val boxes = islands.map { o -> LongArray(4).also { b -> b[0] = Long.MAX_VALUE; b[1] = Long.MAX_VALUE; b[2] = Long.MIN_VALUE; b[3] = Long.MIN_VALUE
                for (k in 0 until o.size) { b[0] = minOf(b[0], o.x(k)); b[1] = minOf(b[1], o.y(k)); b[2] = maxOf(b[2], o.x(k)); b[3] = maxOf(b[3], o.y(k)) } } }
            fun boxDist(b: LongArray, x: Long, y: Long) = Math.hypot(maxOf(b[0] - x, 0L, x - b[2]).toDouble(), maxOf(b[1] - y, 0L, y - b[3]).toDouble())
            val byIsland = HashMap<Int, MutableList<ToolPath>>()
            for (p in paths) {
                if (p.feature in first3 || p.afterLayer != null) continue
                val px = p.xy[0]; val py = p.xy[1]
                val k = islands.indices.firstOrNull { Polygons.contains(islands[it], px, py) }
                    ?: islands.indices.minByOrNull { boxDist(boxes[it], px, py) } ?: -1
                byIsland.getOrPut(k) { ArrayList() }.add(p)
            }
            // Walls CONTOUR BY CONTOUR: in an island with holes, each contour's walls (its outer wall
            // and the inner walls nearest it) are finished before the next contour's. Printing all
            // inner walls and then all outer walls crosses between contours twice per layer, each
            // time with a retraction.
            // One contour's walls. With inner walls first, the inner walls must END near the outer
            // wall's seam, where the outer wall starts: nearest-first from the nozzle ignores that, and
            // each arachne center line (an open path, not a loop at the seam) would leave a travel back across
            // the contour.
            // So the order is also built BACKWARDS from the seam (nearest-first, then
            // run in reverse), and of the two the one whose step onto the outer wall needs no retraction is kept where only
            // one of them does, else the cheaper (wallsBeforeOuter).
            // [specks]: the outer-wall specks lining this contour's outer wall (ToolPath.speck), laid right after it in the order
            // they lie along it from its seam, the way it printed, each entered from its nearer end (as
            // contours of their own, they would be reached whenever nearest the nozzle, most travels across a front face
            // starting or ending at one; laid nearest-first instead, the hops between neighboring specks cut across the
            // notches between them, outside the part)
            fun emitSpecks(outer: List<ToolPath>, specks: List<ToolPath>) {
                if (specks.isEmpty()) return
                val wall = outer.singleOrNull() ?: run { emit(specks); return }
                for (sp in specks.sortedBy { alongPath(wall, it.xy[0], it.xy[1]) }) {
                    val n = sp.xy.size
                    val fromEnd = !sp.closed && Math.hypot((sp.xy[n - 2] - lastX).toDouble(), (sp.xy[n - 1] - lastY).toDouble()) <
                        Math.hypot((sp.xy[0] - lastX).toDouble(), (sp.xy[1] - lastY).toDouble())
                    val q = if (fromEnd) sp.reversed() else sp
                    ordered.add(q)
                    if (q.closed) { lastX = q.xy[0]; lastY = q.xy[1] } else { lastX = q.xy[q.xy.size - 2]; lastY = q.xy[q.xy.size - 1] }
                }
            }
            fun emitContour(inner: List<ToolPath>, outer: List<ToolPath>, specks: List<ToolPath> = emptyList()) {
                if (!s.innerWallsFirst || outer.size != 1 || inner.size < 1 || inner.any { !it.closed && it.overhangShare != null }) {
                    for (f in inIsland.take(2)) { emit(if (f == Feature.OUTER_WALL) outer else inner); if (f == Feature.OUTER_WALL) emitSpecks(outer, specks) }
                    return
                }
                val sx = outer[0].xy[0]; val sy = outer[0].xy[1]
                fun endX(p: ToolPath) = if (p.closed) p.xy[0] else p.xy[p.xy.size - 2]
                fun endY(p: ToolPath) = if (p.closed) p.xy[1] else p.xy[p.xy.size - 1]
                // inner_outer_inner: the walls past the one beside the outer wall first, then the outer wall, then that one,
                // so the layer's first line, its un-retraction and the travel's arrival land on hidden walls and the outer wall
                // is still laid free. Fewer than three walls (no wall past the one beside the outer), or an outer wall that
                // hangs out past the layer below (Overhangs: where the overhang slow-down starts), lay inner first: the outer
                // wall then has a wall beside it to lean on
                val split = s.wallOrder == "inner_outer_inner" && outer[0].overhangShare == null && inner.any { it.wall >= 2 } && inner.any { it.wall == 1 }
                val before = if (split) inner.filter { it.wall != 1 } else inner
                val forward = Ordering.order(before, lastX, lastY, wallExtra, freeUm = minTravelUm)
                val backward = Ordering.order(before, sx, sy, wallExtra, freeUm = minTravelUm).asReversed().map { if (it.closed) it else it.reversed() }
                // a step onto the outer wall needs no retraction within retract.travel.min, or as a seam step (two outer widths
                // at most, marked below; not on the first layer, which marks none)
                val chosen = wallsBeforeOuter(forward, backward, lastX, lastY, sx, sy, maxOf(minTravelUm, if (first) 0.0 else 2.0 * s.outerWallWidthUm))
                // the inner wall laid just before the outer one, a loop, starts (and so ends) nearest the outer wall's start (an
                // inner wall's start is not seen): left at its own seam, the step onto the outer wall can be a travel of tens
                // of mm along the inside of the visible face
                val seq = chosen.mapIndexed { q, w -> if (q == chosen.size - 1 && w.closed) w.startingNear(sx, sy) else w }
                ordered.addAll(seq)
                lastX = endX(seq.last()); lastY = endY(seq.last())
                emit(outer)
                emitSpecks(outer, specks)
                // the wall beside the outer one, laid after it: each of its loops started at its point nearest where the outer
                // wall ended (an inner wall's start is not seen), so the head steps onto it, a line in, with no travel across
                // the contour (kept at its own seam, the step can be a travel of tens of mm and a retraction on the visible face)
                if (split) {
                    // where the head is: a scarfed loop ends at its ramp's end, not its start (Scarf.endOf)
                    val end = Scarf.endOf(ordered.last())
                    emit(inner.filter { it.wall == 1 }.map { if (it.closed) it.startingNear(end[0], end[1]) else it })
                }
            }
            fun emitWalls(ws: List<ToolPath>) {
                val allOuters = ws.filter { it.feature == Feature.OUTER_WALL }
                // a speck is not a contour of its own: it goes with the outer wall it lines (the nearest one that is not a speck),
                // and inner walls are grouped by the real outer walls only; an island of specks alone keeps them as its outers
                val outers = allOuters.filter { !it.speck }.ifEmpty { allOuters }
                val specks = allOuters.filter { it.speck && it !in outers }
                // inner walls no outer wall lies within the walls' depth of: an edge walled by inner walls alone (the line
                // between two parts of a layer printed apart, inside the model: BoundaryWalls), a contour of its own. Put with
                // the nearest outer wall's, they were laid among its inner walls, and the travel from them to the outer wall
                // crossed the walls laid between, a retraction and a restart on the visible face
                val depthUm = s.outerWallWidthUm + s.wallLoops.toLong() * maxOf(s.outerWallWidthUm, s.innerWallWidthUm)
                val lone = if (outers.isEmpty()) emptyList() else ws.filter { p -> p.feature == Feature.INNER_WALL && outers.none { distToPath(it, p.xy[0], p.xy[1]) <= depthUm } }
                if (lone.isNotEmpty()) {
                    val loneSet = lone.toHashSet()
                    val rest = ws.filter { it !in loneSet }
                    fun near(g: List<ToolPath>) = g.minOf { p -> Math.hypot((p.xy[0] - lastX).toDouble(), (p.xy[1] - lastY).toDouble()) }
                    if (near(lone) <= near(rest)) { emitContour(lone, emptyList()); emitWalls(rest) } else { emitWalls(rest); emitContour(lone, emptyList()) }
                    return
                }
                if (outers.size <= 1) { emitContour(ws.filter { it.feature == Feature.INNER_WALL }, outers, specks); return }
                val family = List(outers.size) { arrayListOf(outers[it]) }
                val members = ws.filter { it.feature == Feature.INNER_WALL || it in specks }
                val fam = IntArray(members.size) { k -> outers.indices.minBy { distToPath(outers[it], members[k].xy[0], members[k].xy[1]) } }
                // open inner lines that meet end to end within a travel that needs no retraction (retract.travel.min) go with one
                // contour, the longest one's: assigned each by its own nearest contour, a thin area's pieces between two contours
                // would be split between them and laid apart, each piece then reached by a retracted travel
                run {
                    val open = members.indices.filter { !members[it].closed && members[it].feature == Feature.INNER_WALL }
                    if (open.size < 2) return@run
                    val root = IntArray(members.size) { it }
                    fun find(a: Int): Int { var r = a; while (root[r] != r) r = root[r]; var b = a; while (root[b] != r) { val nb = root[b]; root[b] = r; b = nb }; return r }
                    fun endsOf(p: ToolPath) = longArrayOf(p.xy[0], p.xy[1], p.xy[p.xy.size - 2], p.xy[p.xy.size - 1])
                    val ends = open.map { endsOf(members[it]) }
                    for (a in open.indices) for (b in a + 1 until open.size) {
                        val ea = ends[a]; val eb = ends[b]
                        var near = false
                        for (u in 0..1) for (v in 0..1) if (Math.hypot((ea[2 * u] - eb[2 * v]).toDouble(), (ea[2 * u + 1] - eb[2 * v + 1]).toDouble()) <= minTravelUm) near = true
                        if (near) root[find(open[a])] = find(open[b])
                    }
                    val longest = HashMap<Int, Int>()
                    for (k in open) { val r = find(k); val cur = longest[r]; if (cur == null || polylineLength(members[k].xy) > polylineLength(members[cur].xy)) longest[r] = k }
                    for (k in open) fam[k] = fam[longest.getValue(find(k))]
                }
                for ((k, p) in members.withIndex()) family[fam[k]].add(p)
                val left = outers.indices.toMutableSet()
                while (left.isNotEmpty()) {
                    val f = left.minWith(compareBy<Int>({ family[it].minOf { p -> Math.hypot((p.xy[0] - lastX).toDouble(), (p.xy[1] - lastY).toDouble()) } }, { it }))
                    left.remove(f)
                    emitContour(family[f].filter { it.feature == Feature.INNER_WALL }, family[f].filter { it.feature == Feature.OUTER_WALL && it !in specks },
                        family[f].filter { it in specks })
                }
            }
            val todo = byIsland.keys.toMutableSet()
            while (todo.isNotEmpty()) {
                val k = todo.minWith(compareBy<Int>({ if (it < 0) 0.0 else boxDist(boxes[it], lastX, lastY) }, { it }))
                todo.remove(k)
                val mine = byIsland.getValue(k)
                // over a wave overhang's beads the fill is laid before any wall of its island (WaveCover): a loop partly over them is
                // laid whole, after it
                emit(mine.filter { it.feature == Feature.COVER })
                emitWalls(mine.filter { it.feature == Feature.OUTER_WALL || it.feature == Feature.INNER_WALL })
                // Fills: the monotonic fills (a bottom, internal solid, a top) are sweeps of their own, each across the
                // whole island; then bridges, internal bridges and sparse infill are ONE nearest-first group from where the
                // internal solid ended. Feature by feature, each group started wherever the last one ended and crossed the
                // island to reach its nearest path.
                for (f in inIsland.drop(2)) when (f) {
                    Feature.BRIDGE, Feature.INTERNAL_BRIDGE, Feature.SPARSE -> {}
                    // (a bridge's gap lines after the lines that hold them, each path as turned: FillGaps)
                    Feature.SOLID -> {
                        emit(mine.filter { it.feature == Feature.SOLID }); emit(mine.filter { it.feature in MIXED_FILLS && it.sequence < 0 })
                        val held = mine.filterTo(ArrayList()) { it.feature in MIXED_FILLS && it.sequence >= 0 }
                        while (held.isNotEmpty()) {
                            val next = held.minWith(compareBy({ it.sequence }, { Math.hypot((it.xy[0] - lastX).toDouble(), (it.xy[1] - lastY).toDouble()) }))
                            held.remove(next); emit(listOf(next))
                        }
                    }
                    else -> emit(mine.filter { it.feature == f })
                }
            }
            // a waved bridge's lines over its first layer (AfterLayer: second pass, Xs, span layer): after the whole layer, in their own order
            emit(paths.filter { it.afterLayer != null })
            // Mark hidden travels (see `hidden` above)
            if (hidden.isNotEmpty()) {
                // and it must not cross any outer wall actually planned on this layer (in thin features
                // the walls do not sit where the shrunk outline assumes: Benchy layer 160)
                class Loop(val pts: List<plymeld.geom.IntPoint>, val minX: Long, val minY: Long, val maxX: Long, val maxY: Long)
                val outerLoops = ordered.filter { it.feature == Feature.OUTER_WALL }.map { w ->
                    val pts = (0 until w.xy.size / 2).map { plymeld.geom.IntPoint(w.xy[2 * it], w.xy[2 * it + 1]) } + (if (w.closed) listOf(plymeld.geom.IntPoint(w.xy[0], w.xy[1])) else emptyList())
                    Loop(pts, pts.minOf { it.x }, pts.minOf { it.y }, pts.maxOf { it.x }, pts.maxOf { it.y })
                }
                fun crossesOuterWall(p0: plymeld.geom.IntPoint, p1: plymeld.geom.IntPoint): Boolean = outerLoops.any { l ->
                    maxOf(p0.x, p1.x) >= l.minX && minOf(p0.x, p1.x) <= l.maxX && maxOf(p0.y, p1.y) >= l.minY && minOf(p0.y, p1.y) <= l.maxY &&
                        (0 until l.pts.size - 1).any { e -> plymeld.geom.Segments.intersects(p0, p1, l.pts[e], l.pts[e + 1]) }
                }
                // Inner wall -> outer wall inside the part: the step from one seam onto the next. Its
                // ooze lands at the outer wall's own seam: no retraction.
                val outlineGroups = Polygons.group(effOutlines[i])
                val outlineEdges = effOutlines[i].flatMap { p -> (0 until p.size).map { e -> val j = (e + 1) % p.size; plymeld.geom.IntPoint(p.x(e), p.y(e)) to plymeld.geom.IntPoint(p.x(j), p.y(j)) } }
                fun insideOutline(x: Long, y: Long) = outlineGroups.any { (o, hs) -> Polygons.contains(o, x, y) && hs.none { Polygons.contains(it, x, y) } }
                fun ontoOuterWallInside(p0: plymeld.geom.IntPoint, p1: plymeld.geom.IntPoint): Boolean =
                    insideOutline(p0.x, p0.y) && insideOutline(p1.x, p1.y) &&
                        outlineEdges.none { (c, d) -> plymeld.geom.Segments.properCrossing(p0, p1, c, d) } &&
                        outerLoops.none { l -> (0 until l.pts.size - 1).any { e -> plymeld.geom.Segments.properCrossing(p0, p1, l.pts[e], l.pts[e + 1]) } }
                // and, the walls laid inner-outer-inner, the outer wall -> the wall beside it, laid next and started nearest the
                // outer wall's end: its ooze lands on that hidden wall, not where the outer wall ended
                for (k in 1 until ordered.size) {
                    val a = ordered[k - 1]; val b = ordered[k]
                    val seamStep = (a.feature == Feature.INNER_WALL && b.feature == Feature.OUTER_WALL) ||
                        (a.feature == Feature.OUTER_WALL && b.feature == Feature.INNER_WALL && b.wall == 1 && s.wallOrder == "inner_outer_inner")
                    if (!seamStep && (a.feature !in interior || b.feature !in interior)) continue
                    // where the head is: a scarfed loop ends at its ramp's end (Scarf.endOf)
                    val aEnd = Scarf.endOf(a)
                    val ax = aEnd[0]; val ay = aEnd[1]
                    val bx = b.xy[0]; val by = b.xy[1]
                    val p0 = plymeld.geom.IntPoint(ax, ay); val p1 = plymeld.geom.IntPoint(bx, by)
                    // a step between a wall and the outer one keeps its retraction unless it is a step, two line widths at most:
                    // in a narrow strip a longer step crosses the pocket's edge unretracted and draws strands
                    if (seamStep) { if (Math.hypot((bx - ax).toDouble(), (by - ay).toDouble()) > 2.0 * s.outerWallWidthUm || !ontoOuterWallInside(p0, p1)) continue }
                    else if (!staysHidden(ax, ay, bx, by) || crossesOuterWall(p0, p1)) continue
                    ordered[k] = b.withRetract(false)
                }
            }
            if (!first) { if (s.noRetractInIsland != false) keepInIsland(ordered, effOutlines[i]) else keepInIsland(ordered, effOutlines[i]) { it.speck } }
            ringSteps(ordered, effOutlines[i])
            // every travel those rules leave unretracted lies over plastic this layer lays: the hidden core is not laid on the
            // layers of its group before its last, so a travel over it there is over open air (DECISIONS 93)
            overPlastic(ordered, open)
            Triple(ordered.toList(), lastX, lastY)
            }
            endX = ex; endY = ey
            out.add(LayerPlanOut(i, layerTopsUm[i], hs[i], orderedPaths, open))
        }
        return out
    }

    /**
     * The walls a contour lays before its outer wall (inner walls first), as one of two orders of them: [forward], ordered from
     * the head at ([x], [y]), or [backward], ordered back from the outer wall's start ([sx], [sy]) and run in reverse. The one
     * whose step onto the outer wall needs no retraction (its last wall a loop, which is started nearest the outer wall's
     * start, or an open line ending within [freeStepUm] of it), where only one of them does: retracted, that step puts a
     * restart and its un-retraction on the outer wall's start, which this order keeps on hidden walls. Travel alone does not
     * tell them apart where the head is at the outer wall's start (a layer starting at the island the layer below ended
     * on): the two then differ by a few hundredths of a millimeter, while one steps back along the island to the start.
     * Otherwise the one with less travel (DECISIONS 87). [freeStepFirst] false: by travel alone (the control).
     */
    fun wallsBeforeOuter(forward: List<ToolPath>, backward: List<ToolPath>, x: Long, y: Long, sx: Long, sy: Long, freeStepUm: Double,
                         freeStepFirst: Boolean = true): List<ToolPath> {
        fun endX(p: ToolPath) = if (p.closed) p.xy[0] else p.xy[p.xy.size - 2]
        fun endY(p: ToolPath) = if (p.closed) p.xy[1] else p.xy[p.xy.size - 1]
        fun cost(seq: List<ToolPath>): Double {
            var px = x; var py = y; var t = 0.0
            for (p in seq) { t += Math.hypot((p.xy[0] - px).toDouble(), (p.xy[1] - py).toDouble()); px = endX(p); py = endY(p) }
            return t + Math.hypot((sx - px).toDouble(), (sy - py).toDouble())
        }
        fun freeStep(seq: List<ToolPath>): Boolean {
            val p = seq.lastOrNull() ?: return true
            return p.closed || Math.hypot((sx - endX(p)).toDouble(), (sy - endY(p)).toDouble()) <= freeStepUm
        }
        if (freeStepFirst && freeStep(backward) != freeStep(forward)) return if (freeStep(backward)) backward else forward
        return if (cost(backward) < cost(forward)) backward else forward
    }

    /**
     * Every travel of [ordered] (one layer's paths in print order) that the rules leave unretracted (the interior's hidden
     * travels, the seam step, a round ring's arcs' steps ([ringSteps]), [keepInIsland]'s, and a speck's hop) assumes the nozzle stays over plastic: what it oozes lands
     * on a line of this layer or is covered by one. Where it crosses [open], a region this layer lays nothing in (the hidden
     * core on the layers of its group before its last), it would draw a string over the open air between the layers' lines,
     * so it retracts as any travel ([ToolPath.retracted]). Over open air means any part of the straight travel, from
     * where the head is (a scarfed loop's ramp's end, Scarf.endOf) to the next path's start, inside [open]: plain
     * containment, no margin.
     */
    fun overPlastic(ordered: MutableList<ToolPath>, open: List<Polygon>) {
        if (open.isEmpty() || ordered.size < 2) return
        // the same reading as the string measure's (StringRisk): any piece of the travel inside the region
        val cover = plymeld.geom.SegmentCover(open)
        fun crosses(x0: Long, y0: Long, x1: Long, y1: Long) = cover.share(x0.toDouble(), y0.toDouble(), x1.toDouble(), y1.toDouble()) > 0.0
        for (k in 1 until ordered.size) {
            val b = ordered[k]
            if (b.retractBefore && !b.hopOnly) continue
            val a = ordered[k - 1]
            val ends = listOf(Scarf.endOf(a), if (a.closed) longArrayOf(a.xy[0], a.xy[1]) else longArrayOf(a.xy[a.xy.size - 2], a.xy[a.xy.size - 1]))
            if (ends.any { e -> crosses(e[0], e[1], b.xy[0], b.xy[1]) }) ordered[k] = b.retracted()
        }
    }

    /**
     * The step from one arc of a surface in round rings to the next of its group (SurfaceFill.backAndForth) is planned without a
     * retraction: where a surface laid in lines runs its link along the edge from line to line, an arc's step goes the same way
     * laying nothing. It keeps that only where a link would be laid and nothing is crossed: no longer than [ANCHOR_SPACINGS]
     * of the arcs' spacings (the arc before it may be left out of the layer; an arc laid wider over a bare spot beside it,
     * [FillGaps], is as wide as that spot takes, not as its ring: the narrower of the two is read), inside its island
     * ([outline]), and over none of the layer's walls ([Islands.clear]); elsewhere it is a travel like any other
     * ([ToolPath.retracted]). It crosses no bare spot a line would fit: those are filled before the layer is ordered, by
     * lines laid after the rings.
     */
    fun ringSteps(ordered: MutableList<ToolPath>, outline: List<Polygon>) {
        val steps = ordered.indices.filter { val p = ordered[it]; !p.retractBefore && p.sequence >= 0 && (p.feature == Feature.TOP || p.feature == Feature.BOTTOM) }
        if (steps.isEmpty()) return
        val isl = Islands(outline, ordered)
        for (k in steps) {
            val b = ordered[k]
            val a = ordered.getOrNull(k - 1)
            val x = a?.xy?.let { it[it.size - 2] } ?: 0L; val y = a?.xy?.let { it[it.size - 1] } ?: 0L
            if (a == null || a.feature != b.feature || Math.hypot((b.xy[0] - x).toDouble(), (b.xy[1] - y).toDouble()) > ANCHOR_SPACINGS * Walls.spacing(minOf(a.widthUm, b.widthUm), b.heightUm) ||
                !isl.clear(x, y, b.xy[0], b.xy[1]) { true }) ordered[k] = b.retracted()
        }
    }

    /** Paths that belong to no island of the layer: a travel to or from them leaves the island. */
    private val OUTSIDE_ISLANDS = setOf(Feature.BRIM, Feature.SUPPORT, Feature.SUPPORT_INTERFACE, Feature.TOWER, Feature.TOWER_BRIDGE)
    /**
     * Surfaces seen from above: ooze from a travel leaving or reaching them would show (plymeld's choice); and a wave
     * overhang's cover, over which the nozzle is not dragged from one line's end back to the next one's start.
     */
    private val KEEP_RETRACT = setOf(Feature.TOP, Feature.IRONING, Feature.COVER)

    /**
     * plan.mechanism.motion.no_retract_in_island: a travel that stays inside the island being printed needs no
     * retraction and no lift: retracting, lifting and restoring for each short run of a small island (an outer loop, an
     * inner loop, and a center line), for 1-2 mm moves that cross nothing, leaves a bead where each run starts. [ordered]: one layer's paths in print order; [outline]: the layer's outline (its islands
     * are its outer contours with their holes). A travel keeps its retraction when it: starts or ends outside an island,
     * or in two different ones; crosses the island's edge (a concave island, a hole); crosses a wall line already laid
     * on this layer, or an outer wall of the layer laid or not (the promise of every unretracted travel); or
     * leaves or reaches a top surface, ironing, or a wave overhang's cover ([KEEP_RETRACT]). [only]: the paths it may clear (all of them where the
     * switch is on or unset; only outer-wall specks where it is off).
     *
     * An outer-wall speck ([ToolPath.speck]) is entered by such a travel without a retraction WHATEVER the switch: a restart
     * for a 0.2 mm dot leaves a blob on a show face. So a cleared speck is not marked
     * [ToolPath.islandHidden]: the in-island decision's "off" side (IncrementalSlicer.decideRetraction) restores the
     * retraction of the marked paths only, and leaves the speck as it is. A real speck lies past its wall's loop, so the travel
     * to it crosses that wall and is rarely clear: reached from its own outer wall in its island, it is lifted over the wall
     * but not retracted ([ToolPath.hopOnly]; without the lift only 0 µm point-specks would be clear).
     * Elsewhere a speck retracts as any path (entered unretracted everywhere, travels crossed outer walls at
     * print height and the pre-print check refused them).
     * Every travel this leaves unretracted must also lie over plastic the layer lays ([overPlastic]: not over the hidden
     * core on a layer that skips it).
     */
    fun keepInIsland(ordered: MutableList<ToolPath>, outline: List<Polygon>, only: (ToolPath) -> Boolean = { true }) {
        if (ordered.size < 2 || outline.isEmpty()) return
        val isl = Islands(outline, ordered)
        for (k in 1 until ordered.size) {
            val b = ordered[k]
            if (!b.retractBefore || !only(b)) continue
            val a = ordered[k - 1]
            if (a.feature in OUTSIDE_ISLANDS || b.feature in OUTSIDE_ISLANDS || a.feature in KEEP_RETRACT || b.feature in KEEP_RETRACT) continue
            // where [a] ends: a loop at its seam, a scarfed loop at its ramp's end (a ring's scarfed outer wall
            // ends 10 mm past its seam, and the travel from there crossed it); a scarfed loop printed whole (a curved or
            // lowered layer) at its seam, so both must qualify
            val ends = listOf(Scarf.endOf(a), if (a.closed) longArrayOf(a.xy[0], a.xy[1]) else longArrayOf(a.xy[a.xy.size - 2], a.xy[a.xy.size - 1]))
            if (ends.all { e -> isl.clear(e[0], e[1], b.xy[0], b.xy[1]) { it.k < k || it.outer } }) ordered[k] = b.withRetract(false, island = !b.speck)
            // a speck reached from its own outer wall (or another speck of it: laid right after it) in the same island, its travel
            // crossing a wall: its last hop crosses that wall, as every route to it does (a speck lies past its wall's loop), so it
            // is lifted over it, but not retracted (the rule above served only 0 µm points)
            else if (b.speck && a.feature == Feature.OUTER_WALL && ends.all { e -> isl.sameIsland(e[0], e[1], b.xy[0], b.xy[1]) }) ordered[k] = b.withHop()
        }
    }

    /**
     * One layer's islands (its outline's outer contours with their holes) and wall lines ([paths]' outer and inner walls,
     * each with its index in [paths]), for travels that stay inside an island (plan.mechanism.motion.no_retract_in_island).
     */
    class Islands(outline: List<Polygon>, paths: List<ToolPath>) {
        /** A polyline (closed: back to its start) with its bounding box; [k]: its path's index, -1 for an island edge. */
        class Line(val k: Int, val outer: Boolean, xy: LongArray, closed: Boolean, /** half the line's width (µm): the bead the nozzle must not pass over; 0 for an island edge */ val halfWidthUm: Long = 0) {
            val pts = (0 until xy.size / 2).map { plymeld.geom.IntPoint(xy[2 * it], xy[2 * it + 1]) } + (if (closed) listOf(plymeld.geom.IntPoint(xy[0], xy[1])) else emptyList())
            val minX = pts.minOf { it.x }; val minY = pts.minOf { it.y }; val maxX = pts.maxOf { it.x }; val maxY = pts.maxOf { it.y }
            /**
             * Whether the travel p0 -> p1, less its first and last [LEAVE_UM] (leaving a line and reaching one is not passing over
             * it), comes within half the line's width of this line anywhere: the nozzle passing over the bead at print height
             * (a 12 mm travel from a hole's outer wall to its inner wall ran 0.02 mm off the wall it had just laid,
             * no proper crossing in the planner's coordinates, a crossing once written to a micron, and the check refused it).
             */
            fun grazedBy(p0: plymeld.geom.IntPoint, p1: plymeld.geom.IntPoint): Boolean {
                if (halfWidthUm <= 0) return false
                val dx = (p1.x - p0.x).toDouble(); val dy = (p1.y - p0.y).toDouble(); val len = Math.hypot(dx, dy)
                if (len <= 2 * LEAVE_UM) return false
                val ux = dx / len; val uy = dy / len
                val ax = p0.x + ux * LEAVE_UM; val ay = p0.y + uy * LEAVE_UM; val bx = p1.x - ux * LEAVE_UM; val by = p1.y - uy * LEAVE_UM
                val r = halfWidthUm.toDouble()
                if (maxOf(ax, bx) + r < minX || minOf(ax, bx) - r > maxX || maxOf(ay, by) + r < minY || minOf(ay, by) - r > maxY) return false
                fun d(px: Double, py: Double, qx: Double, qy: Double, x: Double, y: Double): Double {
                    val vx = qx - px; val vy = qy - py; val l2 = vx * vx + vy * vy
                    val t = if (l2 == 0.0) 0.0 else (((x - px) * vx + (y - py) * vy) / l2).coerceIn(0.0, 1.0)
                    return Math.hypot(x - px - t * vx, y - py - t * vy)
                }
                for (e in 0 until pts.size - 1) {
                    val sx = pts[e].x.toDouble(); val sy = pts[e].y.toDouble(); val tx = pts[e + 1].x.toDouble(); val ty = pts[e + 1].y.toDouble()
                    if (minOf(d(ax, ay, bx, by, sx, sy), d(ax, ay, bx, by, tx, ty), d(sx, sy, tx, ty, ax, ay), d(sx, sy, tx, ty, bx, by)) < r) return true
                }
                return false
            }
            /** Whether p0 -> p1 crosses this line at a point inside both (touching an end or a vertex is not crossing). */
            fun crossedBy(p0: plymeld.geom.IntPoint, p1: plymeld.geom.IntPoint) =
                maxOf(p0.x, p1.x) >= minX && minOf(p0.x, p1.x) <= maxX && maxOf(p0.y, p1.y) >= minY && minOf(p0.y, p1.y) <= maxY &&
                    (0 until pts.size - 1).any { e -> plymeld.geom.Segments.properCrossing(p0, p1, pts[e], pts[e + 1]) }
        }
        private val groups = Polygons.group(outline)
        private val edges = groups.map { (o, hs) -> (listOf(o) + hs).map { Line(-1, false, it.xy, true) } }
        val walls = paths.withIndex().filter { (_, p) -> p.feature == Feature.OUTER_WALL || p.feature == Feature.INNER_WALL }
            .map { (k, p) -> Line(k, p.feature == Feature.OUTER_WALL, p.xy, p.closed, p.widthUm / 2) }
        // each island's box, to pass over the islands a point is nowhere near
        private val boxes = groups.map { (o, _) -> o.bounds() }
        private fun groupOf(x: Long, y: Long) = groups.indices.firstOrNull { g -> val b = boxes[g]
            x >= b[0] && x <= b[2] && y >= b[1] && y <= b[3] && groups[g].let { (o, hs) -> Polygons.contains(o, x, y) && hs.none { Polygons.contains(it, x, y) } } } ?: -1
        /** Whether (x0, y0) and (x1, y1) lie in one island. */
        fun sameIsland(x0: Long, y0: Long, x1: Long, y1: Long): Boolean = groupOf(x1, y1).let { g -> g >= 0 && groupOf(x0, y0) == g }

        /** Whether the straight travel (x0, y0) -> (x1, y1) stays inside one island, crossing none of its edges and none of the [walls] that [counts]. */
        fun clear(x0: Long, y0: Long, x1: Long, y1: Long, counts: (Line) -> Boolean): Boolean {
            val g = groupOf(x1, y1)
            if (g < 0 || groupOf(x0, y0) != g) return false
            val p0 = plymeld.geom.IntPoint(x0, y0); val p1 = plymeld.geom.IntPoint(x1, y1)
            return edges[g].none { it.crossedBy(p0, p1) } && walls.none { counts(it) && (it.crossedBy(p0, p1) || it.grazedBy(p0, p1)) }
        }
        companion object {
            /** The travel's first and last stretch that leaving a line and reaching one take (µm): what the pre-print check allows too (GcodeCheck). */
            const val LEAVE_UM = 750L
        }
    }

    /** Shortest distance (µm) from (x, y) to a path's polyline (closing edge included when closed). */
    fun distToPath(p: ToolPath, x: Long, y: Long): Double {
        val xy = p.xy; val m = xy.size / 2
        var best = Double.POSITIVE_INFINITY
        val last = if (p.closed) m else m - 1
        for (k in 0 until last) {
            val j = (k + 1) % m
            val ax = xy[2 * k].toDouble(); val ay = xy[2 * k + 1].toDouble(); val vx = xy[2 * j] - ax; val vy = xy[2 * j + 1] - ay
            val l2 = vx * vx + vy * vy
            val t = if (l2 == 0.0) 0.0 else (((x - ax) * vx + (y - ay) * vy) / l2).coerceIn(0.0, 1.0)
            best = minOf(best, Math.hypot(x - ax - t * vx, y - ay - t * vy))
        }
        return best
    }

    /** How far along a path (µm from its first point, in print order; closing edge included when closed) the point of it nearest (x, y) lies. */
    fun alongPath(p: ToolPath, x: Long, y: Long): Double {
        val xy = p.xy; val m = xy.size / 2
        var best = Double.POSITIVE_INFINITY; var at = 0.0; var run = 0.0
        val last = if (p.closed) m else m - 1
        for (k in 0 until last) {
            val j = (k + 1) % m
            val ax = xy[2 * k].toDouble(); val ay = xy[2 * k + 1].toDouble(); val vx = xy[2 * j] - ax; val vy = xy[2 * j + 1] - ay
            val l2 = vx * vx + vy * vy
            val t = if (l2 == 0.0) 0.0 else (((x - ax) * vx + (y - ay) * vy) / l2).coerceIn(0.0, 1.0)
            val d = Math.hypot(x - ax - t * vx, y - ay - t * vy)
            if (d < best) { best = d; at = run + t * Math.sqrt(l2) }
            run += Math.sqrt(l2)
        }
        return at
    }

    /**
     * Whether a center line of one part is left out as a dot beside another part. [read] is the line the rule reads (as it
     * was joined with the stubs at junctions left out of it, CenterLine.withStubs: the rule's bounds were set on those
     * lines, and a stub run out and back makes a short line long enough to be laid), [laid] the line as it is laid;
     * [partOutline] the part's own outline, [otherParts] the object's other parts, [surface] the whole object's outline.
     *
     * A speck (an outer-wall line kept only because it lines the outline: along [partOutline], its own length, without
     * what its ends reach into the walls, CenterLine.reachUm, shorter than two of its widths) shorter than one of its widths,
     * where another part lies within one of its widths of its middle (this part a sliver in front of the other there), is
     * left out: a dot of one filament, stopped and restarted on the visible face every layer, stacks into a column of blobs,
     * and the part behind fills the outline there within less than a line. Only a sliver's: a speck that runs into a place
     * thinner than the narrowest line ([minBeadUm]; its narrowest point widened to that line). One as wide as its area all
     * along fills a short stretch of a band a line or more wide (between two walls, at a band's end): left out, it would
     * leave a hole as wide as the band. Nor one wider somewhere than two narrowest lines: it fills a patch, not a sliver
     * (an area too small for a loop, whose one line is all that is laid in it). Only on the object's surface (along
     * [surface]): a speck along a part's edge inside the object shows no dot, and nothing behind it fills its place. And
     * only one laid shorter than the outer wall's width ([outerWidthUm]): what it walls is then no longer than a line; one
     * laid longer, its own length short of its width only by what it reaches into the walls (in a part's acute corner
     * against another part, where the other part's walls lie well behind the outline), would leave the outline there bare
     * along more than a line, which the pre-print check refuses. [laidAtMostALine] false: any length laid (a test's
     * control).
     */
    fun leftOutAsDot(read: CenterLine, laid: CenterLine, partOutline: List<Polygon>, otherParts: List<Polygon>, surface: List<Polygon>,
                     minBeadUm: Long, outerWidthUm: Long, laidAtMostALine: Boolean = true): Boolean {
        val own = polylineLength(read.xy) - read.reachUm
        if (own >= read.maxWidthUm || read.widths.min() > minBeadUm || read.maxWidthUm > 2 * minBeadUm) return false
        if (laidAtMostALine && polylineLength(laid.xy) >= outerWidthUm) return false
        if (!Walls.alongOutline(read.xy, read.widths, partOutline) || !Walls.alongOutline(read.xy, read.widths, surface)) return false
        val m = read.xy.size / 4 * 2
        return near(otherParts, read.maxWidthUm)?.invoke(read.xy[m], read.xy[m + 1]) == true
    }

    /**
     * The shortest piece of a line [widthUm] wide that is laid with a start of its own (µm): two of its widths. A shorter one
     * is a blob, not a line: it is started, starved, and stopped in one place, and costs a travel.
     */
    internal fun shortestPieceUm(widthUm: Long): Long = 2 * widthUm

    /** Length (µm) of an open polyline (flat x y ...). */
    fun polylineLength(xy: LongArray): Double { var l = 0.0; for (k in 1 until xy.size / 2) l += Math.hypot((xy[2 * k] - xy[2 * k - 2]).toDouble(), (xy[2 * k + 1] - xy[2 * k - 1]).toDouble()); return l }

    /**
     * Whether a point (x, y in µm) has another part of the object within [reachUm] of it: lies inside [others] (on one layer,
     * the object's other parts: [paths]' otherParts) grown by [reachUm]. What "another part covers it" means wherever a
     * part's own lines are judged against the parts beside it: a speck of an outer wall in front of another part (left
     * out), and a closed outer wall's seam pressed against another part (hidden there, so a point seam:
     * plan.technique.scarf_seam.covered). Null when there is no other part.
     */
    fun near(others: List<Polygon>, reachUm: Long): ((Long, Long) -> Boolean)? {
        if (others.isEmpty()) return null
        val grown = plymeld.geom.Offset.offset(others, reachUm, plymeld.geom.Offset.Join.ROUND)
        if (grown.isEmpty()) return null
        val boxes = grown.map { it.bounds() }
        return { x, y ->
            var c = 0
            for (k in grown.indices) {
                val b = boxes[k]
                if (x >= b[0] && x <= b[2] && y >= b[1] && y <= b[3] && plymeld.geom.Polygons.contains(grown[k], x, y)) c++
            }
            c % 2 == 1
        }
    }

    /** Each layer's own height, from consecutive tops (tops are measured from the bed). */
    fun heights(layerTopsUm: LongArray): LongArray = LongArray(layerTopsUm.size) { if (it == 0) layerTopsUm[0] else layerTopsUm[it] - layerTopsUm[it - 1] }

    /** Rotates a loop so it starts at its back-most vertex (max y; ties by min x). */
    fun seamAtBack(p: Polygon): Polygon {
        var best = 0
        for (i in 1 until p.size) if (p.y(i) > p.y(best) || (p.y(i) == p.y(best) && p.x(i) < p.x(best))) best = i
        if (best == 0) return p
        val xy = LongArray(p.xy.size)
        for (i in 0 until p.size) { val k = (best + i) % p.size; xy[2 * i] = p.x(k); xy[2 * i + 1] = p.y(k) }
        return Polygon(xy)
    }
}
