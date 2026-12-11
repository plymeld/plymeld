package plymeld.core.decide

import plymeld.mesh.ShiftWarp

/**
 * A curved island: a cap's island printed in its own layers with the shifted warp. Above [startMm] (above the object's
 * bottom) the island's area ([cells] of the grid) is taken out of the flat layers and printed in its own layers,
 * [layerMm] thick in warped space, up to [topMm]; its layers dip by [dip] (per grid cell, mm), phased in over the band,
 * so on the cap they follow the top.
 * The grid: [nx] x [ny] cells of [cellMm] from ([x0], [y0]), from the posed object's corner (its least x and y, mm), the
 * frame a plan locks it in; the slicer [placed] it on the bed.
 */
class CurvedIsland(val capId: Int, val startMm: Double, val topMm: Double, val layerMm: Double,
                   val x0: Double, val y0: Double, val cellMm: Double, val nx: Int, val ny: Int,
                   /** The island's cells (i * ny + j). */
                   val cells: IntArray,
                   /** The dip per island cell, in [cells]' order (mm). */
                   val dip: DoubleArray,
                   /**
                    * The dip over a window of the grid round the island (CurvedRegions.Island.window: first cell [fi0], [fj0], [fwx] x
                    * [fwy] cells; [fdip] per cell (i - fi0) * fwy + (j - fj0)): what [dipAt] reads, so the island's edge has a dip on
                    * both sides.
                    */
                   val fi0: Int, val fj0: Int, val fwx: Int, val fwy: Int, val fdip: DoubleArray,
                   /** What a plan calls it (plan.object.<key>.island.<key>) and the point on its cap it names it by (from the corner, mm). */
                   val key: String = "", val seedXMm: Double = Double.NaN, val seedYMm: Double = Double.NaN,
                   /**
                    * It holds a part taller than its cap (CurvedRegions.Island.shared, stage 6): its layers print that part's column level up
                    * to [topMm], where the flat layers land a layer and go on; its loops leave the flat layers up to there only.
                    */
                   val shared: Boolean = false,
                   /**
                    * The stair-step its own layers remove from its top by the survey's measure (CurvedRegions.Island.gainMm3, mm³):
                    * zero or below, they step more than flat layers there (taken only when a plan locks it with no start); NaN = not
                    * measured.
                    */
                   val gainMm3: Double = Double.NaN,
                   /**
                    * It is bounded (CurvedRegions.Island.bounded: by a crease of the top, or where the top lies deeper than the
                    * nozzle's height under its top, which its layers cannot follow): more of the top above its start lies beside
                    * it, printed in flat layers, so a layer's loop may run partly in it and partly outside. Its layers then take
                    * what of each layer lies in its [region] ([islandPart]), the flat layers the rest ([flatPart]), each with walls
                    * along the line between them. False: it holds whole loops ([holds]), nothing of the top above its start beside it.
                    */
                   val bounded: Boolean = false,
                   /** Its region's outline, for a bounded one (µm from its frame's corner; [region]). */
                   val outline: List<LongArray> = emptyList()) {
    /**
     * For each cell of the grid grown by one all round ((i + 1) * (ny + 2) + j + 1), whether it or a cell next to it is the
     * island's: what [covers] reads, one lookup a point (a pose search asks it of every sloped face under every plan). It
     * depends on the cells alone, so a [placed] copy shares it; built on first use.
     */
    private var nearCache: BooleanArray? = null
    private fun near(): BooleanArray = nearCache ?: BooleanArray((nx + 2) * (ny + 2)).also { m ->
        for (a in cells) { val i = a / ny; val j = a % ny; for (di in 0..2) for (dj in 0..2) m[(i + di) * (ny + 2) + j + dj] = true }
        nearCache = m
    }

    /** Whether (x, y) lies in the island's area (its cell, or one next to it: the grid's cells are coarser than a wall). */
    fun covers(x: Double, y: Double): Boolean {
        val i = Math.floor((x - x0) / cellMm).toInt(); val j = Math.floor((y - y0) / cellMm).toInt()
        if (i < -1 || i > nx || j < -1 || j > ny) return false
        return near()[(i + 1) * (ny + 2) + j + 1]
    }

    /**
     * Whether loop [lp] (µm) is the island's: most of its points (up to 16 of them, spread along it) in its area. The slicer
     * takes such loops out of the flat layers above the start and prints them in the island's own; the check judges each
     * layer against its own (the flat layers without them, the island's with them only).
     */
    fun holds(lp: plymeld.geom.Polygon): Boolean {
        val n = lp.size
        if (n == 0) return false
        val step = maxOf(1, n / 16)
        var inside = 0; var all = 0
        var i = 0
        while (i < n) { all++; if (covers(lp.x(i) / 1000.0, lp.y(i) / 1000.0)) inside++; i += step }
        return inside * 2 > all
    }

    /**
     * The dip at (x, y): bilinear over the cell centers of the dip's window (0 beyond it, which no point of the island's area
     * reaches). Over the island's cells alone, blended with 0 beyond its edge, its layers tilted there as steeply as the dip
     * over half a cell (52-62 deg at a 3 mm cap's rim: the check's slope rule).
     */
    fun dipAt(x: Double, y: Double): Double {
        val fx = (x - x0) / cellMm - 0.5 - fi0; val fy = (y - y0) / cellMm - 0.5 - fj0
        val i = Math.floor(fx).toInt(); val j = Math.floor(fy).toInt()
        val u = fx - i; val v = fy - j
        fun at(ii: Int, jj: Int): Double = if (ii in 0 until fwx && jj in 0 until fwy) fdip[ii * fwy + jj] else 0.0
        return (1 - u) * (1 - v) * at(i, j) + u * (1 - v) * at(i + 1, j) + (1 - u) * v * at(i, j + 1) + u * v * at(i + 1, j + 1)
    }

    /**
     * The steepest slope of the dip as [dipAt] reads it (degrees): the slope of the island's top layer, where it follows the dip
     * whole (a layer lower down follows a share of it, less steep). Exact: in a cell the bilinear dip's slope in x varies only
     * with y and its slope in y only with x, so it is steepest at one of the cell's corners, where it is the differences along
     * the cell's two edges meeting there.
     */
    fun maxSlopeDeg(): Double {
        var g = 0.0
        for (i in 0 until fwx - 1) for (j in 0 until fwy - 1) {
            val a = fdip[i * fwy + j]; val b = fdip[(i + 1) * fwy + j]; val c = fdip[i * fwy + j + 1]; val d = fdip[(i + 1) * fwy + j + 1]
            g = maxOf(g, Math.hypot(b - a, c - a), Math.hypot(b - a, d - b), Math.hypot(d - c, c - a), Math.hypot(d - c, d - b))
        }
        return Math.toDegrees(Math.atan(g / cellMm))
    }

    /**
     * The island's own layer height in warped space over [spanMm] (its start as printed, the flat top under the plan's start,
     * to its top): the span in equal layers, as near [layerMm] as keeps every layer at least [minLayerMm] where it dips most
     * (1 - dip / span of its height) and at most [maxLayerMm] where it does not dip; null when no whole number of layers does.
     * (Layers of [layerMm] with what is left on top would leave a remainder layer, dipped, far thinner than any other.)
     * The layers' tops are put on the grid when sliced ([plymeld.geom.Units.STEP_MM]), so one may come out up to a step
     * thinner or thicker than planned: every layer is kept that much over [minLayerMm] where it dips most, and under
     * [maxLayerMm].
     */
    fun ownLayerMm(spanMm: Double, minLayerMm: Double, maxLayerMm: Double): Double? {
        val counts = layerCounts(spanMm, dip.maxOrNull() ?: 0.0, minLayerMm, maxLayerMm) ?: return null
        return spanMm / Math.round(spanMm / layerMm).toInt().coerceIn(counts)
    }

    /** The island with its grid moved by ([dx], [dy]): from the object's corner to where the object's corner is placed. */
    fun placed(dx: Double, dy: Double) = CurvedIsland(capId, startMm, topMm, layerMm, x0 + dx, y0 + dy, cellMm, nx, ny, cells, dip, fi0, fj0, fwx, fwy, fdip, key, seedXMm, seedYMm, shared, gainMm3, bounded, outline)
        .also { it.nearCache = near() }

    /**
     * Its region, for a bounded island ([bounded]; µm, in its frame): [outline] (CurvedRegions.creaseOutline: its cells'
     * outline moved onto the crease, grown by half a cell), placed with it.
     */
    fun region(): List<plymeld.geom.Polygon> = regionCache ?: run {
        val bx = Math.round(x0 * 1000); val by = Math.round(y0 * 1000)
        outline.map { r -> plymeld.geom.Polygon(LongArray(r.size) { if (it % 2 == 0) r[it] + bx else r[it] + by }) }.also { regionCache = it }
    }
    private var regionCache: List<plymeld.geom.Polygon>? = null
    /** Its region's outline as segments (x0, y0, x1, y1, mm), for [onBound]. */
    private val boundGrid by lazy { plymeld.core.check.ModelCheck.Grid(region().flatMap { p -> (0 until p.size).map { i -> val q = (i + 1) % p.size
        doubleArrayOf(p.x(i) / 1000.0, p.y(i) / 1000.0, p.x(q) / 1000.0, p.y(q) / 1000.0) } }) }

    /**
     * What of a layer's loops [loops] (µm, one layer's, holes in them) is the island's: the loops it holds ([holds]); for a bounded
     * one, what of them lies in its [region].
     */
    fun islandPart(loops: List<plymeld.geom.Polygon>): List<plymeld.geom.Polygon> =
        if (!bounded) loops.filter { holds(it) } else if (loops.isEmpty()) loops else plymeld.geom.Booleans.intersection(loops, region())

    /** What of a layer's loops [loops] is the flat layers' where the island's layers print ([islandPart]'s rest). */
    fun flatPart(loops: List<plymeld.geom.Polygon>): List<plymeld.geom.Polygon> =
        if (!bounded) loops.filterNot { holds(it) } else if (loops.isEmpty()) loops else plymeld.geom.Booleans.difference(loops, region())

    /**
     * The dip its layers are held at beside its cells, where they no longer follow the top (mm): the deepest of its dip's
     * window (the nozzle's height where its top was trimmed, CurvedRegions). There its layers are level, and their real top
     * is [topMm] less it.
     */
    val heldDipMm: Double by lazy { fdip.maxOrNull() ?: 0.0 }

    /** The real height (mm above the object's bottom) of warped height [zwMm] where the dip is held ([heldDipMm]), its layers starting at [startMm] as printed. */
    fun heldRealMm(zwMm: Double, startMm: Double): Double =
        if (topMm <= startMm) zwMm else zwMm - heldDipMm * ((zwMm - startMm) / (topMm - startMm)).coerceIn(0.0, 1.0)

    /**
     * For a bounded island: what of a flat layer's part beside it ([flat], µm: the layer's cut less the island's [region],
     * [flatPart]) its own layers take, the island's part of that layer being [island] ([islandPart]). The flat part between
     * the line and the top rising beside it narrows to nothing over a few layers, a sliver too thin for its walls (broken
     * into crumbs of loops, each laid after a retraction); so its slivers narrower than [widthUm] ([sliverUm]) that touch the
     * island's part go to the island, by the multi-color rule (FilamentAreas.handOverSlivers, the flat part the only giver),
     * and the line steps out across them. A piece of the flat part touching the island's part more than half of which is
     * that thin goes whole: as the top rises across the band its width wavers about [widthUm] round the line, and handing
     * only its thin stretches would leave the rest in short pieces, each walled as a loop of its own. Not a piece lying
     * mostly under the model at the island's lowest real top ([over]: the model's cut just above [topMm] less [heldDipMm]):
     * the island's layers do not reach the top there.
     */
    fun handed(flat: List<plymeld.geom.Polygon>, island: List<plymeld.geom.Polygon>, widthUm: Long, over: List<plymeld.geom.Polygon>): List<plymeld.geom.Polygon> {
        if (!bounded || flat.isEmpty() || island.isEmpty() || widthUm <= 0) return emptyList()
        fun area(p: List<plymeld.geom.Polygon>) = plymeld.core.FilamentAreas.area(p)
        fun reached(piece: List<plymeld.geom.Polygon>) = over.isEmpty() || 2 * area(plymeld.geom.Booleans.intersection(piece, over)) <= area(piece)
        val whole = plymeld.geom.Polygons.group(flat).map { (o, hs) -> listOf(o) + hs }.filter { piece ->
            2 * area(plymeld.core.FilamentAreas.thinPart(piece, widthUm)) > area(piece) && plymeld.core.FilamentAreas.touches(piece, island) && reached(piece) }.flatten()
        val rest = if (whole.isEmpty()) flat else plymeld.geom.Booleans.difference(flat, whole)
        val out = plymeld.core.FilamentAreas.handOverSlivers(mapOf(FLAT to rest, ISLAND to island), widthUm, gives = { it == FLAT }, takes = { reached(it) })
        val kept = out.getValue(FLAT)
        val slivers = if (kept.size == rest.size && area(kept) == area(rest)) emptyList() else plymeld.geom.Booleans.difference(rest, kept)
        return if (whole.isEmpty()) slivers else if (slivers.isEmpty()) whole else plymeld.geom.Booleans.union(whole, slivers)
    }

    /** For a bounded island: whether (x, y) (mm) lies within [tolMm] of its region's outline (the line between its layers and the flat ones). */
    fun onBound(x: Double, y: Double, tolMm: Double): Boolean = bounded && boundGrid.nearest(x, y, tolMm) <= tolMm

    override fun toString() = "island '%s' at (%.2f, %.2f): own layers from %.2f to %.2f mm, %.3f mm thick%s".format(java.util.Locale.ROOT, key, seedXMm, seedYMm, startMm, topMm, layerMm, if (bounded) BOUNDED_WORDS else "")

    /** Its warp, with the object's bottom at [bottomMm]. */
    fun warp(bottomMm: Double): ShiftWarp = warp(bottomMm + startMm, bottomMm + topMm)

    /** Its warp from [startAbsMm] (where its layers begin, as laid) to [topAbsMm], both above the bed. */
    fun warp(startAbsMm: Double, topAbsMm: Double): ShiftWarp =
        ShiftWarp(startAbsMm, topAbsMm, cellMm, window(), doubleArrayOf(x0 + (fi0 + 0.5) * cellMm, y0 + (fj0 + 0.5) * cellMm)) { x, y -> dipAt(x, y) }

    /** The box the dip is read over (x0, y0, x1, y1, mm), with a cell round it: beyond it the dip is 0. */
    fun window(): DoubleArray = doubleArrayOf(x0 + (fi0 - 1) * cellMm, y0 + (fj0 - 1) * cellMm, x0 + (fi0 + fwx + 1) * cellMm, y0 + (fj0 + fwy + 1) * cellMm)

    /**
     * A plan's lock on an island (plan.object.<key>.island.<key>): a point on its cap ([xMm], [yMm], from the posed object's
     * corner), and optionally its start (from the object's bottom) and its own layer height; unset, the survey's best ([resolve]).
     */
    class Lock(val key: String, val xMm: Double, val yMm: Double, val startMm: Double? = null, val layerMm: Double? = null)

    companion object {
        /** A plan file writes lengths to 1e-6 mm: an island read back may miss its bounds by that (an island at the tool's thickest layer did). */
        const val PLAN_PRECISION_MM = 1e-6

        /**
         * The whole numbers of own layers an island [spanMm] tall that dips at most [dipMm] may print ([ownLayerMm]): each layer
         * at most [maxLayerMm] where it does not dip and at least [minLayerMm] where it dips most (1 - dip / span of its
         * height), both a grid step inside ([plymeld.geom.Units.STEP_MM]: the layers' tops are put on the grid when sliced);
         * null when none.
         */
        fun layerCounts(spanMm: Double, dipMm: Double, minLayerMm: Double, maxLayerMm: Double): IntRange? {
            val factor = 1.0 - dipMm / spanMm
            if (factor <= 0) return null
            val lo = maxOf(1, Math.ceil(spanMm / (maxLayerMm - plymeld.geom.Units.STEP_MM) - 1e-9).toInt())
            val hi = Math.floor(spanMm * factor / (minLayerMm + plymeld.geom.Units.STEP_MM) + 1e-9).toInt()
            return if (lo > hi) null else lo..hi
        }

        /**
         * Whether every span from [spanMm] up has a whole number of own layers ([layerCounts]): the room between the fewest and
         * the most layers is at least one layer, which grows with the span. A plan's start is printed from the flat top at or
         * under it, a little lower, so the survey takes a start only where this holds.
         */
        fun layersFitFrom(spanMm: Double, dipMm: Double, minLayerMm: Double, maxLayerMm: Double): Boolean =
            (spanMm - dipMm) / (minLayerMm + plymeld.geom.Units.STEP_MM) - spanMm / (maxLayerMm - plymeld.geom.Units.STEP_MM) >= 1.0

        /** The island the shifted survey found for a cap ([r]: the survey; [island]: its result; [p]: its head). */
        fun of(r: CurvedRegions.Result, island: CurvedRegions.Island, p: CurvedRegions.Params, layerMm: Double = island.layerMm,
               key: String = "", seedXMm: Double = Double.NaN, seedYMm: Double = Double.NaN): CurvedIsland {
            val cells = island.cells
            val dip = DoubleArray(cells.size) { q -> minOf(island.topMm - island.surface[q], p.nozzleHeightMm).coerceAtLeast(0.0) }
            // round the island the dilated surface keeps falling: its dip there held to the island's own deepest (a band shorter
            // than the window's dip was refused by the warp; a minimum keeps the slope within its bound)
            val fdip = DoubleArray(island.field.size) { q -> minOf(island.topMm - island.field[q], p.nozzleHeightMm, island.dipMm).coerceAtLeast(0.0) }
            // the survey's grid starts at the surveyed object's corner, so from the corner it starts at 0
            return CurvedIsland(island.cap.id, island.startMm, island.topMm, layerMm, 0.0, 0.0, r.cellMm, r.nx, r.ny, cells, dip,
                island.window[0], island.window[1], island.window[2], island.window[3], fdip, key, seedXMm, seedYMm, island.shared, island.gainMm3, island.bounded, island.outline)
        }

        /**
         * Whether a flat layer whose top is [topMm] lies at or under an island's start [startMm] (the same frame, mm): to the µm,
         * with one µm to spare, as a start the survey reads off the model's single-precision heights may lie a fraction of a µm
         * under the flat layer it starts on. The slice and the pre-print check both find the island's start (the flat layer its
         * layers begin on) with this one rule: read apart, they could take different flat layers, and the check would judge
         * the island's lines against a warp other than the one they were laid on.
         */
        fun atOrUnderStart(topMm: Double, startMm: Double): Boolean = Math.round(topMm * 1000) <= Math.round(startMm * 1000) + 1

        /** How a bounded island ([bounded]) is said wherever it is described: the plan's locked islands and its decision alike. */
        const val BOUNDED_WORDS = ", bounded at a crease of the top or where its layers stop following it (the top beyond in flat layers)"

        /** The keys of the flat layers' part and the island's in [handed]'s hand-over. */
        private const val FLAT = "flat"
        private const val ISLAND = "island"

        /**
         * What one of an island's layers takes of the slivers the flat layers hand it ([hand]: per flat layer, null for none;
         * the flat layers' tops [tops], µm above the object's bottom): those of the flat layers whose middles lie in its real
         * thickness, from [botMm] to [topMm] where its dip is held ([heldRealMm]), or, with none there, of the flat layer
         * holding its middle. Each sliver is printed once: by the flat layers under the first island layer taking it, by the
         * island's above. The slicer and the pre-print check alike.
         */
        fun handedOn(hand: (Int) -> List<plymeld.geom.Polygon>?, tops: LongArray, botMm: Double, topMm: Double): List<plymeld.geom.Polygon> {
            val lo = botMm * 1000; val hi = topMm * 1000
            val spanned = tops.indices.filter { li -> val mid = ((if (li == 0) 0L else tops[li - 1]) + tops[li]) / 2.0; mid > lo && mid <= hi }
            val from = spanned.ifEmpty { tops.indices.firstOrNull { tops[it] >= (lo + hi) / 2 }?.let { listOf(it) }.orEmpty() }
            val all = from.mapNotNull { hand(it) }
            return when (all.size) { 0 -> emptyList(); 1 -> all[0]; else -> plymeld.geom.Booleans.unionPositive(all.flatten()) }
        }

        /**
         * The width (µm) under which a flat layer's part beside a bounded island goes to the island ([handed]): the walls it
         * lays across itself, its full count along the model's surface (plan.layer.walls) and its walls along the line
         * (plan.technique.curved.island.boundary.walls), the outer wall's width and each inner one's spacing; narrower, its
         * walls from the two sides run into each other. At least the width under which any area of one filament goes to a
         * neighbor (SliceSettings.sliverHandOverUm). The slicer and the pre-print check read it alike.
         */
        fun sliverUm(s: plymeld.model.SliceSettings): Long {
            val loops = maxOf(s.wallLoops, 1)
            return maxOf(s.sliverHandOverUm, s.outerWallWidthUm + (loops - 1 + minOf(maxOf(s.islandBoundaryWalls, 1), loops)) * plymeld.core.Walls.spacing(s.innerWallWidthUm, s.layerHeightUm))
        }

        /**
         * The islands [locks] name on the object of [parts] (as posed): each the cap holding its point (or a cell next to it),
         * from its start (unless locked, the survey's best: the start whose own layers remove the most stair-step from its top,
         * or, where none removes any, the one that steps least, its loss kept in [gainMm3]), in its own layer height (the thinnest
         * that keeps every layer at least the tool's thinnest unless locked, within it and [maxLayerMm]). Refused
         * (IllegalArgumentException, saying why) when the point is on no cap, its start is locked under the first layer's top
         * ([CurvedRegions.Params.minStartMm]), the cap has no island within the tool's layers, or two islands share ground.
         */
        fun resolve(parts: List<plymeld.mesh.TriangleSoup>, locks: List<Lock>, p: CurvedRegions.Params, soupLayerMm: Double, maxLayerMm: Double,
                    /** The survey of [parts] with [p], when the caller has made it (the decision, one for every candidate); null = made here. */
                    survey: CurvedRegions.Result? = null): List<CurvedIsland> {
            if (locks.isEmpty()) return emptyList()
            fun f(v: Double) = "%.2f".format(java.util.Locale.ROOT, v)
            val r = survey ?: CurvedRegions.survey(CurvedDepth.merged(parts), p, withBands = false)
            val out = locks.map { l ->
                val at = "island '${l.key}' at (${f(l.xMm)}, ${f(l.yMm)})"
                val cap = capOf(r, l) ?: throw IllegalArgumentException("$at: no cap holds that point (a top sloping %.0f to %.1f deg, under the nozzle angle by the survey's margin, joined where the top is continuous): ".format(java.util.Locale.ROOT, CurvedRegions.FLAT_DEG, p.surveyDeg) +
                    (nearCells(r, l).firstOrNull()?.let { a -> r.top[a].takeIf { !it.isNaN() }?.let { "the top there is at ${f(it)} mm, flat or steeper" } } ?: "it is outside the object's footprint") +
                    "; the points are from the posed object's corner")
                // a start under the first layer's top has no flat layer to stand on: refused here, in the plan, with the reason
                // (the survey's own starts are scanned no lower: Params.minStartMm)
                require(l.startMm == null || l.startMm >= p.minStartMm - PLAN_PRECISION_MM) {
                    "$at: its start (${f(l.startMm!!)} mm) is under the first layer's top (${f(p.minStartMm)} mm, plan.mechanism.adhesion.first_layer.height): an island stands on a flat layer; start it at ${f(p.minStartMm)} mm or higher" }
                // with no start, the survey's best, even where its own layers step more than flat ones (the lock asks for it; its
                // plan's facts say by how much: [gainMm3]); within the tool's thinnest and thickest layers, or refused
                val s = if (l.startMm != null) CurvedRegions.islandAt(r, p, cap, l.startMm, soupLayerMm) else CurvedRegions.bestIsland(r, p, cap, soupLayerMm, maxLayerMm, acceptLoss = true)
                if (s !is CurvedRegions.Island) throw IllegalArgumentException("$at: its cap (z ${f(cap.zLoMm)} to ${f(cap.zHiMm)} mm) has no island" + (if (l.startMm != null) " from ${f(l.startMm)} mm" else "") + ": $s")
                require(!s.layerMm.isInfinite()) { "$at: from ${f(s.startMm)} mm its layers would dip by ${f(s.dipMm)} mm, more than the ${f(s.topMm - s.startMm)} mm to its top: start it lower" }
                // the dilated surface is held within the nozzle angle at every cell's corners (CurvedRegions.limitCorners), so
                // read bilinearly nowhere steeper: refused only when that did not settle
                val steepest = of(r, s, p).maxSlopeDeg()
                require(steepest <= p.angleDeg + 1e-6) { "$at: its top layer would be %.2f deg steep, over the nozzle angle (%.0f deg): its surface could not be held within it".format(java.util.Locale.ROOT, steepest, p.angleDeg) }
                withLayer(r, s, p, l, at, maxLayerMm)
            }
            for (a in out.indices) for (b in a + 1 until out.size) {
                require(out[a].capId != out[b].capId) { "islands '${out[a].key}' and '${out[b].key}' name the same cap" }
                val sa = out[a].cells.toHashSet()
                require(out[b].cells.none { it in sa }) { "islands '${out[a].key}' and '${out[b].key}' share ground (their areas overlap): one column takes one warp; islands sharing ground are not planned yet" }
            }
            return out
        }

        /** The cells round lock [l]'s point in survey [r], its own first, then the four beside it, then the corners. */
        private fun nearCells(r: CurvedRegions.Result, l: Lock): List<Int> {
            val i = Math.floor(l.xMm / r.cellMm).toInt(); val j = Math.floor(l.yMm / r.cellMm).toInt()
            return (-1..1).flatMap { di -> (-1..1).map { dj -> i + di to j + dj } }.sortedBy { (a, b) -> Math.abs(a - i) + Math.abs(b - j) }
                .filter { (a, b) -> a in 0 until r.nx && b in 0 until r.ny }.map { (a, b) -> a * r.ny + b }
        }

        /** The cap of survey [r] holding lock [l]'s point (or a cell next to it), or null. */
        private fun capOf(r: CurvedRegions.Result, l: Lock): CurvedRegions.Cap? = nearCells(r, l).firstNotNullOfOrNull { a -> r.caps.firstOrNull { c -> a in c.cells } }

        /**
         * Survey island [s] (of [r], made with [p]) as lock [l]'s, in its own layer height: the lock's, else the island's (the
         * thinnest that keeps every layer at least the tool's thinnest); refused when thinner than that where it dips most or
         * thicker than [maxLayerMm].
         */
        private fun withLayer(r: CurvedRegions.Result, s: CurvedRegions.Island, p: CurvedRegions.Params, l: Lock, at: String, maxLayerMm: Double): CurvedIsland {
            fun f(v: Double) = "%.2f".format(java.util.Locale.ROOT, v)
            val layer = l.layerMm ?: s.layerMm
            // where they dip most its layers are 1 - dip / (top - start) of their height: at least the tool's thinnest there (a
            // locked height may be finer than the flat layers', the survey's default floor)
            val need = p.minLayerMm / (1.0 - s.dipMm / (s.topMm - s.startMm))
            require(layer >= need - PLAN_PRECISION_MM) { "$at: its own layers %.3f mm thick would be thinner than the tool's thinnest (%.3f mm) where they dip most (%s mm): at least %.3f mm from %s mm"
                .format(java.util.Locale.ROOT, layer, p.minLayerMm, f(s.dipMm), need, f(s.startMm)) }
            require(layer <= maxLayerMm + PLAN_PRECISION_MM) { "$at: its own layers %.3f mm thick are thicker than the tool's thickest (%.3f mm)".format(java.util.Locale.ROOT, layer, maxLayerMm) +
                (if (l.layerMm == null) " (the thinnest that keeps every layer at least the tool's thinnest from ${f(s.startMm)} mm): lock a lower start" else "") }
            return of(r, s, p, layer, l.key, l.xMm, l.yMm)
        }
    }
}
