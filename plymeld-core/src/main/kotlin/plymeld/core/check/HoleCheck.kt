package plymeld.core.check

import plymeld.geom.Polygon

/**
 * The pre-print check's hole rule (ModelCheck): a spot of a layer's cross-section no line covers, closed in by its lines,
 * wider than the narrowest place a line is laid in. The bare-outline rule probes the outline; a hole inside the walls (a
 * lens laid as a loop and a line down its middle, the loop's turn and the line's end leaving 0.4 x 0.25 mm between them on
 * layer after layer) left the outline laid and passed.
 *
 * Read on a grid of [CELL_MM] cells over the band the walls lie in (within the depth of the layer's farthest wall line from
 * the outline, so a narrow island whole) and over the ground the solid fills lie on (surfaces, internal solid, bridges):
 * each line of the model a bead of its width from its plastic (ModelCheck.Seg.bead) round its center line; a wall line
 * wider by the fuzzy skin's thickness a side where fuzzy skin is on (its points move in and out by up to that).
 *
 * A spot is where a circle as wide as the narrowest place a line is laid in fits clear of every bead, and every place such a
 * circle can be moved to without crossing one ([circleMm]): ground joined to it only by a crack no line would be laid in is
 * another spot, so a hole beside a wide area is judged on its own. It is a hole only where it is wider than [limitMm]. A
 * spot whose circles touch what lies outside the cross-section is none: it is the outline's (the bare-outline rule's, a
 * first layer's drawn-in edge, a sharp tip past the outer loop's turn). Each other spot is judged by what bounds its circles
 * and by what lies over it:
 *  - under the open air (a circle of it whole outside the model a layer higher), it is a hole however wide it is, sparse
 *    infill beside it or not: the top of the model is laid solid ([widest]'s exposed);
 *  - wherever it lies, partly under the open air too, it is a hole when it is closed in by walls and solid fills' lines: its circles touch no sparse infill line
 *    (the gaps a sparse infill leaves, and the corners between it and the walls, are by design; a solid fill leaves none),
 *    and not the edge of the ground read (what lies deeper is sparse infill's), and it is narrower than the walls hand to
 *    infill (two inner lines): at least as wide, it is the infill region's (a stretch of it no line of a sparse infill
 *    crosses on this layer: a two-part ridge's foot, 1.85 mm wide between its walls, read as a hole).
 *
 * Not told apart: ground under more of the model at least two inner lines wide with no line on it, a patch of internal solid
 * left out as much as a hollow part's or a wide-spaced sparse infill's own ground. The file does not say which it is.
 */
internal object HoleCheck {
    /** The grid's cell (mm): plymeld's choice (a hole the narrowest line's width is a few cells across). */
    const val CELL_MM = 0.025
    /** The widest place left bare without being a hole (mm), where the walls lay a line in ground at least [floorMm] wide: that and the reading's own cell a side. */
    fun limitMm(floorMm: Double): Double = floorMm + 2 * CELL_MM
    /**
     * The circle moved through the bare ground (mm) to tell its spots apart: a cell over [floorMm]. The grid reads a passage by
     * the cells whose middles lie in it, so the circle goes through every passage as wide as it, through none two cells narrower,
     * and between the two as the passage lies on the grid. As wide as [limitMm], it was held up in a passage 0.25 mm wide, and
     * the gap past it, open to a sparse infill's line, read as a hole.
     */
    fun circleMm(floorMm: Double): Double = floorMm + CELL_MM
    /** The deepest band read (mm): plymeld's choice (time; a wall laid deeper is the band's edge there). */
    private const val DEPTH_MAX_MM = 5.0
    /** A tile's side (cells). */
    private const val T = 32

    /**
     * The widest hole: its width (mm, to about a cell; [orMore]: read no further than the walls hand to infill), its widest
     * point, its area (mm2), the kinds of line its widest point lies between.
     */
    class Hole(val widthMm: Double, val x: Double, val y: Double, val areaMm2: Double, val beside: List<String> = emptyList(), val orMore: Boolean = false)

    /**
     * A tile's cells, a byte of flags each ([INSIDE], [COVERED], [SPARSE], [SEEN], [ROOM], [EXPOSED], [COUNTED]): a byte a cell, so a layer's band
     * (a two-part model's walls between its parts lie deep inside its outline: the band is most of the cross-section, a few
     * thousand tiles) is a few MB while every core reads a layer of its own.
     */
    private class Tile {
        val f = ByteArray(T * T)
        /** How far each cell lies from one not bare up and down its column (cells, up to the circle's own reach); null: a tile with none bare. */
        var g: ByteArray? = null
        /** Whether every cell is inside and under the lines of a solid fill or a wall ([ALL]), and whether any is bare ([ANY_BARE]): eight cells read at a time. */
        fun sum(): Long {
            var every = -1L; var some = 0L; var open = 0L
            for (k in 0 until T * T step 8) { val v = EIGHT.get(f, k) as Long; every = every and v; some = some or v; open = open or (v and (v ushr 1).inv()) }
            return (if (every and ONES * (INSIDE or COVERED) == ONES * (INSIDE or COVERED) && some and ONES * SPARSE == 0L) ALL else 0L) or (if (open and ONES != 0L) ANY_BARE else 0L)
        }
    }
    /** [Tile.sum]'s answers. */
    private const val ALL = 1L
    private const val ANY_BARE = 2L
    /** A byte array read eight bytes at a time, and a one in each of the eight. */
    private val EIGHT = java.lang.invoke.MethodHandles.byteArrayViewVarHandle(LongArray::class.java, java.nio.ByteOrder.nativeOrder())
    private const val ONES = 0x0101010101010101L
    /**
     * The tile every one lying whole under the lines, inside the cross-section, is replaced by once its row is read: a wide
     * solid fill is nearly all such tiles (a square 100 mm a side is 16 MB of cells). Never written to.
     */
    private val FULL = Tile().also { it.f.fill((INSIDE or COVERED).toByte()) }
    /** In the cross-section. */
    private const val INSIDE = 1
    /** Under a line's bead. */
    private const val COVERED = 2
    /** Under a sparse infill line's bead. */
    private const val SPARSE = 4
    /** Taken into a spot. */
    private const val SEEN = 8
    /** Bare, with room round it for a circle too wide to be left bare. */
    private const val ROOM = 16
    /** With a whole such circle round it under the open air. */
    private const val EXPOSED = 32
    /** Counted in the widest hole's area. */
    private const val COUNTED = 64
    private fun bare(f: Int) = f and (INSIDE or COVERED) == INSIDE

    /** Cell (i, j)'s index in its tile. */
    private fun at(i: Int, j: Int) = Math.floorMod(j, T) * T + Math.floorMod(i, T)

    /**
     * A layer's ground read: [nti] x [ntj] tiles from tile ([ti0], [tj0]) over the layer's own extent, a tile made only where
     * the walls' band and the solid fills are (an array of references, a few thousand; the cells are the tiles').
     */
    private class Raster(val ti0: Int, val tj0: Int, val nti: Int, val ntj: Int) {
        val tiles = arrayOfNulls<Tile>(nti * ntj)
        /** Whether a row of tiles has any. */
        val rowHas = BooleanArray(ntj)
        fun make(ti: Int, tj: Int) { val k = (tj - tj0) * nti + (ti - ti0); if (tiles[k] == null) { tiles[k] = Tile(); rowHas[tj - tj0] = true } }
        fun tile(ti: Int, tj: Int): Tile? { val a = ti - ti0; val b = tj - tj0; return if (a < 0 || b < 0 || a >= nti || b >= ntj) null else tiles[b * nti + a] }
        fun tileAt(i: Int, j: Int): Tile? = tile(Math.floorDiv(i, T), Math.floorDiv(j, T))
        /** Cells [i0, i1] of row [j] where a tile is: each one's flags xored with [x], then or'ed with [o]. */
        fun apply(i0: Int, i1: Int, j: Int, x: Int, o: Int) {
            if (i0 > i1) return
            val tj = Math.floorDiv(j, T); val off = Math.floorMod(j, T) * T
            for (ti in maxOf(Math.floorDiv(i0, T), ti0)..minOf(Math.floorDiv(i1, T), ti0 + nti - 1)) {
                val t = tile(ti, tj) ?: continue
                for (q in off + maxOf(i0, ti * T) - ti * T..off + minOf(i1, ti * T + T - 1) - ti * T) t.f[q] = ((t.f[q].toInt() xor x) or o).toByte()
            }
        }
    }

    /** The rows of tiles each of [segs] reaches ([reach]: its first and last), of [ntj] from row [tj0]: row b's are [at] from(b) until from(b + 1), in their order. */
    private class Rows(segs: List<ModelCheck.Seg>, tj0: Int, ntj: Int, reach: (ModelCheck.Seg, IntArray) -> Unit) {
        private val start = IntArray(ntj + 1)
        val at: IntArray
        fun from(b: Int) = start[b]
        init {
            val o = IntArray(2)
            for (s in segs) { reach(s, o); for (b in maxOf(0, o[0] - tj0)..minOf(ntj - 1, o[1] - tj0)) start[b + 1]++ }
            for (b in 0 until ntj) start[b + 1] += start[b]
            at = IntArray(start[ntj]); val next = start.copyOf()
            for ((i, s) in segs.withIndex()) { reach(s, o); for (b in maxOf(0, o[0] - tj0)..minOf(ntj - 1, o[1] - tj0)) at[next[b]++] = i }
        }
    }

    /** A stack of cell keys in a primitive array (a spot can be a whole infill region's hundreds of thousands of cells). */
    private class LongStack {
        var a = LongArray(256); var size = 0
        fun push(v: Long) { if (size == a.size) a = a.copyOf(size * 2); a[size++] = v }
        fun pop(): Long = a[--size]
        operator fun get(i: Int) = a[i]
        fun clear() { size = 0 }
        fun copy() = LongStack().also { it.a = a.copyOf(maxOf(size, 1)); it.size = size }
    }

    /**
     * The widest spot that is a hole where it is too wide ([limitMm]), a circle [overMm] wide moved through it, of the layer cut [loops] (µm) its lines [segs] leave; [edges]: the cut's outline
     * (mm); null: none. [infillMinMm]: the narrowest area the walls hand to infill (two inner lines): a spot at least that
     * wide is the infill region's (a stretch of it no infill line crosses on this layer: a sparse infill's gaps are as wide
     * as its spacing). [exposed]: the part of the cut under the open air (µm: [loops] less the model a layer higher), where a
     * spot is a hole however wide it is, sparse infill beside it or not; empty: none, or the model's top is not laid solid.
     */
    fun widest(loops: List<Polygon>, segs: List<ModelCheck.Seg>, edges: ModelCheck.Grid, fuzzMm: Double, overMm: Double, infillMinMm: Double = Double.MAX_VALUE,
               exposed: List<Polygon> = emptyList()): Hole? {
        val walls = segs.filter { !it.infill }
        if (walls.isEmpty() || loops.isEmpty()) return null
        val c = CELL_MM
        // the band's depth: the farthest a wall line's bead reaches in from the outline. An end with an edge nearer than the
        // depth so far less its bead leaves it as it is: read within that first (most ends; the search's cost, and the boxed
        // keys of its lookups, go as its radius squared)
        var depth = 0.0
        for (s in walls) for (e in 0..1) {
            val x = if (e == 0) s.x0 else s.x1; val y = if (e == 0) s.y0 else s.y1
            val within = depth - s.bead / 2 - fuzzMm
            if (within > 0 && edges.nearest(x, y, within) <= within) continue
            depth = maxOf(depth, minOf(edges.nearest(x, y, DEPTH_MAX_MM), DEPTH_MAX_MM) + s.bead / 2 + fuzzMm)
        }
        depth += 2 * c
        // the tiles within the depth of an outline edge, on a grid of tiles over the layer's own extent (its outline and the
        // depth round it)
        val span = c * T
        var x0 = Double.MAX_VALUE; var y0 = Double.MAX_VALUE; var x1 = -Double.MAX_VALUE; var y1 = -Double.MAX_VALUE
        for (p in loops) for (i in 0 until p.size) { val x = p.x(i) / 1000.0; val y = p.y(i) / 1000.0; x0 = minOf(x0, x); x1 = maxOf(x1, x); y0 = minOf(y0, y); y1 = maxOf(y1, y) }
        val ti0 = Math.floor((x0 - depth) / span).toInt(); val tj0 = Math.floor((y0 - depth) / span).toInt()
        val r = Raster(ti0, tj0, Math.floor((x1 + depth) / span).toInt() - ti0 + 1, Math.floor((y1 + depth) / span).toInt() - tj0 + 1)
        for (p in loops) for (i in 0 until p.size) {
            val ax = p.x(i) / 1000.0; val ay = p.y(i) / 1000.0; val bx = p.x((i + 1) % p.size) / 1000.0; val by = p.y((i + 1) % p.size) / 1000.0
            for (ti in Math.floor((minOf(ax, bx) - depth) / span).toInt()..Math.floor((maxOf(ax, bx) + depth) / span).toInt())
                for (tj in Math.floor((minOf(ay, by) - depth) / span).toInt()..Math.floor((maxOf(ay, by) + depth) / span).toInt())
                    r.make(ti, tj)
        }
        // the ground round each solid fill's line, out to where a piece is as wide as the walls hand to infill (no hole): the
        // tiles made a row at a time below. A capsule wider by half a tile, cut at the row's middle, takes in every tile of
        // the row the ground reaches
        val solid = segs.filter { it.infill && !it.sparse && it.bead > 0 }
        val round = (if (infillMinMm == Double.MAX_VALUE) 0.0 else infillMinMm) + span / 2
        val solidRows = Rows(solid, tj0, r.ntj) { s, o -> val rad = s.bead / 2 + round
            o[0] = Math.floor((minOf(s.y0, s.y1) - rad) / span).toInt(); o[1] = Math.floor((maxOf(s.y0, s.y1) + rad) / span).toInt() }
        val lineRows = Rows(segs, tj0, r.ntj) { s, o -> val rad = s.bead / 2 + (if (s.infill) 0.0 else fuzzMm)
            o[0] = Math.floor((minOf(s.y0, s.y1) - rad) / span).toInt(); o[1] = Math.floor((maxOf(s.y0, s.y1) + rad) / span).toInt() }
        // inside: row by row, the cut's crossings (each edge, one array, in the rows it spans)
        fun rowsOf(ps: List<Polygon>) = HashMap<Int, ArrayList<DoubleArray>>().also { rowEdges ->
          for (p in ps) for (i in 0 until p.size) {
            val ax = p.x(i) / 1000.0; val ay = p.y(i) / 1000.0; val bx = p.x((i + 1) % p.size) / 1000.0; val by = p.y((i + 1) % p.size) / 1000.0
            if (ay == by) continue
            val e = doubleArrayOf(ax, ay, bx, by)
            for (j in Math.ceil(minOf(ay, by) / c - 0.5).toInt()..Math.floor(maxOf(ay, by) / c - 0.5).toInt()) {
                val yc = (j + 0.5) * c
                if ((ay > yc) != (by > yc)) rowEdges.getOrPut(j) { ArrayList() } += e
            }
          } }
        val insideRows = rowsOf(loops)
        // where a circle just too wide lies whole under the open air
        val openRows = if (exposed.isEmpty()) null else plymeld.geom.Offset.offset(exposed, -Math.round(overMm * 500), plymeld.geom.Offset.Join.ROUND).let { if (it.isEmpty()) null else rowsOf(it) }
        val out = DoubleArray(2)
        for (b in 0 until r.ntj) {
            for (q in solidRows.from(b) until solidRows.from(b + 1)) {
                val s = solid[solidRows.at[q]]
                if (!plymeld.core.IslandCheck.capsuleSpan(s.x0, s.y0, s.x1, s.y1, s.bead / 2 + round, (b + tj0 + 0.5) * span, out)) continue
                for (ti in maxOf(ti0, Math.floor(out[0] / span).toInt())..minOf(ti0 + r.nti - 1, Math.floor(out[1] / span).toInt())) r.make(ti, b + tj0)
            }
            if (!r.rowHas[b]) continue
            for (j in (b + tj0) * T until (b + tj0) * T + T) {
                for ((rows, flag) in listOf(insideRows to INSIDE, openRows to EXPOSED)) {
                    val es = rows?.get(j) ?: continue
                    val yc = (j + 0.5) * c
                    val xs = DoubleArray(es.size) { k -> val e = es[k]; e[0] + (yc - e[1]) / (e[3] - e[1]) * (e[2] - e[0]) }
                    xs.sort()
                    var k = 0
                    while (k + 1 < xs.size) {
                        r.apply(Math.ceil(xs[k] / c - 0.5).toInt(), Math.floor(xs[k + 1] / c - 0.5).toInt(), j, flag, 0)
                        k += 2
                    }
                }
            }
            // the lines' beads
            for (q in lineRows.from(b) until lineRows.from(b + 1)) {
                val s = segs[lineRows.at[q]]
                val rad = s.bead / 2 + (if (s.infill) 0.0 else fuzzMm)
                if (rad <= 0) continue
                val add = if (s.sparse) COVERED or SPARSE else COVERED
                for (j in maxOf((b + tj0) * T, Math.floor((minOf(s.y0, s.y1) - rad) / c - 0.5).toInt())..minOf((b + tj0) * T + T - 1, Math.ceil((maxOf(s.y0, s.y1) + rad) / c - 0.5).toInt())) {
                    if (!plymeld.core.IslandCheck.capsuleSpan(s.x0, s.y0, s.x1, s.y1, rad, (j + 0.5) * c, out)) continue
                    r.apply(Math.ceil(out[0] / c - 0.5).toInt(), Math.floor(out[1] / c - 0.5).toInt(), j, 0, add)
                }
            }
            for (k in b * r.nti until (b + 1) * r.nti) { val tile = r.tiles[k] ?: continue
                val s = tile.sum()
                if (s and ALL != 0L) r.tiles[k] = FULL else if (s and ANY_BARE != 0L) tile.g = ByteArray(T * T) }
        }
        // the bare cells with room round them: no cell that is not bare as near as half the width to be left (between the
        // cells' middles). First how far each lies from one up and down its column, then along the rows, the nearest of those
        val half2 = (overMm / (2 * c)) * (overMm / (2 * c)) + 1e-9; val reach = Math.floor(Math.sqrt(half2)).toInt() + 1
        for (a in 0 until r.nti) columns(r, a, reach)
        // the columns' reach that leaves room at each distance along the row
        val need = IntArray(reach) { d -> (0..reach).first { e -> d * d + e * e > half2 } }
        for (b in 0 until r.ntj) rooms(r, b, need)
        // the spots, each read once: its cells, kept only while it may be a hole (an infill region's spot is most of the band),
        // those under the open air on their own
        var best: Hole? = null; var bestCells = LongStack()
        val spot = Spot(r, half2, openRows != null)
        val most = if (infillMinMm == Double.MAX_VALUE) Int.MAX_VALUE else Math.ceil(infillMinMm / (2 * c)).toInt()
        /**
         * Takes [hole] for the widest where it is: as wide as the farthest its cells lie from one not bare, searched no further than
         * the walls hand to infill (that wide it is infill's, unless [air]).
         */
        fun judge(hole: LongStack, air: Boolean) {
            var far = 0.0; var far2 = 0L; var fx = 0; var fy = 0; var orMore = false
            for (k in 0 until hole.size) {
                val i = (hole[k] shr 32).toInt(); val j = (hole[k] and 0xffffffffL).toInt()
                val d = nearestOut(i, j, most, far2) { pi, pj -> val t = r.tileAt(pi, pj); t != null && bare(t.f[at(pi, pj)].toInt()) }
                if (d > far) { far = d; far2 = Math.round(d * d); fx = i; fy = j }
                if (d > most) { orMore = true; break }
            }
            val width = 2 * minOf(far, most.toDouble()) * c
            if (!air && width >= infillMinMm || width <= (best?.widthMm ?: 0.0)) return
            best = Hole(width, (fx + 0.5) * c, (fy + 0.5) * c, 0.0, orMore = orMore); bestCells = hole.copy()
        }
        for (b in 0 until r.ntj) for (a in 0 until r.nti) {
            val tile = r.tiles[b * r.nti + a] ?: continue
            if (tile.g == null) continue
            val ti = a + ti0; val tj = b + tj0
            for (q in 0 until T * T) {
                val fq = tile.f[q].toInt()
                if (fq and ROOM == 0 || fq and SEEN != 0) continue
                spot.read(ti * T + q % T, tj * T + q / T)
                if (spot.outside) continue
                // what of it lies under the open air, however it is bounded; and all of it, where it is closed in: a closed hole the
                // layer above covers in part is as wide as it is, not as its uncovered part
                if (spot.under.size > 0) judge(spot.under, true)
                if (!spot.open && spot.cells.size > spot.under.size) judge(spot.cells, false)
            }
        }
        // the widest one's ground: what its circles cover
        var n = 0
        for (k in 0 until bestCells.size) { val i = (bestCells[k] shr 32).toInt(); val j = (bestCells[k] and 0xffffffffL).toInt()
            for (dj in -reach..reach) for (di in -reach..reach) { if (di * di + dj * dj > half2) continue
                val t = r.tileAt(i + di, j + dj) ?: continue; val q = at(i + di, j + dj); val f = t.f[q].toInt()
                if (bare(f) && f and COUNTED == 0) { t.f[q] = (f or COUNTED).toByte(); n++ } } }
        // the lines the widest circle touches (to two cells: the circle's reading and the lines')
        return best?.let { h -> Hole(h.widthMm, h.x, h.y, n * c * c, segs.filter { s ->
            val dx = s.x1 - s.x0; val dy = s.y1 - s.y0; val l2 = dx * dx + dy * dy
            val u = if (l2 == 0.0) 0.0 else (((h.x - s.x0) * dx + (h.y - s.y0) * dy) / l2).coerceIn(0.0, 1.0)
            Math.hypot(s.x0 + u * dx - h.x, s.y0 + u * dy - h.y) - s.bead / 2 - (if (s.infill) 0.0 else fuzzMm) <= h.widthMm / 2 + 2 * c
        }.map { it.feature }.distinct().sorted(), h.orMore) }
    }
    private fun cellKey(i: Int, j: Int) = (i.toLong() shl 32) or (j.toLong() and 0xffffffffL)

    /** A spot read from one of its cells ([read]): [half2], the circle's radius squared (cells); [air]: whether any of the layer lies under the open air. */
    private class Spot(private val r: Raster, half2: Double, private val air: Boolean) {
        /** All its cells, kept only while it may be closed in; and those a whole circle round which lies under the open air. */
        val cells = LongStack(); val under = LongStack()
        /** Touching ground outside the cross-section (read of an open spot only where it lies under the open air); touching a sparse infill's line or the edge of the ground read. */
        var outside = false; private set
        var open = false; private set
        private val stack = LongStack(); private val rim = LongStack()
        // what a circle round a cell with one beside it that has no room touches: as far as its own edge, and a cell on
        private val nearI: IntArray; private val nearJ: IntArray
        init {
            val touch = Math.sqrt(half2) + 1.5; val ring = touch.toInt()
            val near = (-ring..ring).flatMap { dj -> (-ring..ring).filter { di -> di * di + dj * dj <= touch * touch }.map { it to dj } }
            nearI = IntArray(near.size) { near[it].first }; nearJ = IntArray(near.size) { near[it].second }
        }

        fun read(i0: Int, j0: Int) {
            outside = false; open = false
            cells.clear(); stack.clear(); under.clear(); rim.clear()
            val f = r.tileAt(i0, j0)!!.f; val q = at(i0, j0); f[q] = (f[q].toInt() or SEEN).toByte(); stack.push(cellKey(i0, j0))
            while (stack.size > 0) {
                val ck = stack.pop(); val edge = spread(ck)
                if (outside) continue
                // an open spot is a hole only where it lies under the open air: whether it touches ground outside too is read
                // once it is known to, below
                if (open) { if (edge && air) rim.push(ck); continue }
                cells.push(ck)
                if (edge) touching(ck)
            }
            if (under.size > 0) for (k in 0 until rim.size) { if (outside) break; touching(rim[k]) }
            if (open || outside) cells.clear()
        }

        /** Takes the cells beside [ck] with room into the spot; whether any beside it has none. */
        private fun spread(ck: Long): Boolean {
            val i = (ck shr 32).toInt(); val j = (ck and 0xffffffffL).toInt()
            val f = r.tileAt(i, j)!!.f; val here = at(i, j); val li = here % T; val lj = here / T
            if (f[here].toInt() and EXPOSED != 0) under.push(ck)
            var edge = false
            if (li > 0 && li < T - 1 && lj > 0 && lj < T - 1) for (d in 0 until 8) { // (all its neighbors in its own tile)
                val nq = here + DJ[d] * T + DI[d]; val nf = f[nq].toInt()
                if (nf and ROOM == 0) edge = true
                else if (nf and SEEN == 0) { f[nq] = (nf or SEEN).toByte(); stack.push(cellKey(i + DI[d], j + DJ[d])) }
            } else for (d in 0 until 8) {
                val nt = r.tileAt(i + DI[d], j + DJ[d]); val nq = at(i + DI[d], j + DJ[d]); val nf = nt?.f?.get(nq)?.toInt() ?: 0
                if (nf and ROOM == 0) edge = true
                else if (nf and SEEN == 0) { nt!!.f[nq] = (nf or SEEN).toByte(); stack.push(cellKey(i + DI[d], j + DJ[d])) }
            }
            return edge
        }

        /** What the circle round cell [ck] touches: [open], [outside]. */
        private fun touching(ck: Long) {
            val i = (ck shr 32).toInt(); val j = (ck and 0xffffffffL).toInt()
            for (k in nearI.indices) {
                val v = r.tileAt(i + nearI[k], j + nearJ[k])?.f?.get(at(i + nearI[k], j + nearJ[k]))?.toInt()
                if (v == null || v and SPARSE != 0) open = true else if (v and INSIDE == 0) { outside = true; return }
            }
        }
    }

    /** How far each cell of column [a] of tiles lies from one not bare up and down its own column, up to [reach] ([Tile.g]). */
    private fun columns(r: Raster, a: Int, reach: Int) {
        val run = IntArray(T)
        for (b in 0 until r.ntj) { val t = r.tiles[b * r.nti + a]; val g = t?.g
            if (g == null) run.fill(0) else for (j in 0 until T) { onward(t.f, j * T, run, reach); for (i in 0 until T) g[j * T + i] = run[i].toByte() } }
        run.fill(0)
        for (b in r.ntj - 1 downTo 0) { val t = r.tiles[b * r.nti + a]; val g = t?.g
            if (g == null) run.fill(0) else for (j in T - 1 downTo 0) { onward(t.f, j * T, run, reach); for (i in 0 until T) g[j * T + i] = minOf(run[i], g[j * T + i].toInt()).toByte() } }
    }
    /** [run], how many cells in a row are bare up to the last row read, a row on: the one at [off] of a tile's flags [f]. */
    private fun onward(f: ByteArray, off: Int, run: IntArray, reach: Int) {
        // (a cell's first bit is [INSIDE], its second [COVERED]: 1 for a bare one, 0 for any other)
        for (i in 0 until T) { val v = f[off + i].toInt(); run[i] = minOf(reach, run[i] + 1) * (v and (v shr 1).inv() and 1) }
    }

    /** Marks the cells of row [b] of tiles with [ROOM]: at each distance along the row a column's cells bare as far as [need] says. */
    private fun rooms(r: Raster, b: Int, need: IntArray) {
        val reach = need.size; val row = IntArray(r.nti * T + 2 * reach)
        var a0 = 0
        // each run of tiles with bare cells, read alone: nothing past its ends is bare
        while (a0 < r.nti) {
            if (r.tiles[b * r.nti + a0]?.g == null) { a0++; continue }
            var a1 = a0; while (a1 + 1 < r.nti && r.tiles[b * r.nti + a1 + 1]?.g != null) a1++
            val end = reach + (a1 - a0 + 1) * T
            for (d in 0 until reach) row[end + d] = 0
            for (j in 0 until T) {
                for (a in a0..a1) { val g = r.tiles[b * r.nti + a]!!.g!!; val to = reach + (a - a0) * T; for (i in 0 until T) row[to + i] = g[j * T + i].toInt() }
                for (a in a0..a1) roomy(row, reach + (a - a0) * T, need, r.tiles[b * r.nti + a]!!.f, j * T)
            }
            a0 = a1 + 1
        }
    }
    /** [rooms], a tile's row: its columns' reach in [row] from [from], its flags in [f] from [off]. */
    private fun roomy(row: IntArray, from: Int, need: IntArray, f: ByteArray, off: Int) {
        cell@ for (i in 0 until T) {
            val at = from + i
            if (row[at] < need[0]) continue
            for (d in 1 until need.size) if (row[at - d] < need[d] || row[at + d] < need[d]) continue@cell
            f[off + i] = (f[off + i].toInt() or ROOM).toByte()
        }
    }

    private val DI = intArrayOf(1, -1, 0, 0, 1, 1, -1, -1)
    private val DJ = intArrayOf(0, 0, 1, -1, 1, -1, 1, -1)

    /**
     * The distance (cells, between centers) from cell (i, j) to the nearest cell not [inPiece], searched out to [limit]; one whose
     * square is [enough2] or less may be any such cell's, not the nearest's: the search ends there.
     */
    internal inline fun nearestOut(i: Int, j: Int, limit: Int, enough2: Long = 0L, inPiece: (Int, Int) -> Boolean): Double {
        var best2 = Long.MAX_VALUE
        var k = 1
        while (k <= limit) {
            for (dj in -k..k) {
                val step = if (dj == -k || dj == k) 1 else 2 * k
                var di = -k
                while (di <= k) {
                    if (!inPiece(i + di, j + dj)) { val d2 = di.toLong() * di + dj.toLong() * dj; if (d2 < best2) best2 = d2 }
                    di += step
                }
            }
            if (best2 <= enough2 || best2 != Long.MAX_VALUE && k.toLong() * k >= best2) break
            k++
        }
        return if (best2 == Long.MAX_VALUE) (limit + 1).toDouble() else Math.sqrt(best2.toDouble())
    }
}
