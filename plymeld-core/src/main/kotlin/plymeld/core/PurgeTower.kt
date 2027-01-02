package plymeld.core

import plymeld.geom.Offset
import plymeld.geom.Polygon
import plymeld.model.bridgeSpanMm

/**
 * Multi-color step 4 — the purge tower (plymeld's own design; the settings supply on/off,
 * position, width, purge volume per change — whatever file they were imported from, which is not
 * the same as the user having chosen them).
 *
 * A rectangular prism at ([xUm], [yUm]), [widthUm] along X, its depth along Y sized for the layer
 * with the most changes. Inside its outline wall, each change on a layer gets its own band of purge
 * lines (back and forth, [lineUm] wide, [firstLineUm] on the first layer, one bead spacing apart) long enough to hold
 * [purgeMm3]; the band printed with the NEW filament. Layer 0 is solid (adhesion). The tower stops at
 * the last layer with a change.
 *
 * Its lines turn from layer to layer as the object's solid infill does ([angleAt]): at [fillAngleDeg], 90 degrees further on the
 * next layer, so each layer's cross the ones under them and the plastic does not shrink the same way on every layer. An area as narrow as the
 * object's fills follow along its length (Planner.MAX_CONCENTRIC_LINES spacings) has its lines along it on every layer: crossed, it would be
 * mostly line ends. The lines end at the wall as the object's infill does, reaching into it by [wallOverlap] of their width, and
 * the lines of two bands, which share an edge, by half of that each.
 *
 * Two fills (plan.mechanism.purge.tower.fill), both with the wall and every band on every layer up to the top, all at the layer's own height:
 * - **solid** ([solid]): every band in lines over its whole depth, whether a change purges there or not. Nothing in it is a bridge.
 * - **sparse**: where nothing is purged, ribs, as follows.
 *
 * Every line of the tower is held: it lies over the tower's plastic under it, or is laid as a bridge between places that
 * are ([Feature.TOWER_BRIDGE]). A sparse tower's band is solid from its front edge as far as it needs to be, and ribs take the rest, up to the next solid:
 * - the ribs are a diamond grid, both diagonals on every layer, so what they shrink by pulls neither way, and at the same places on every layer, so
 *   each stands on the rib under it (or on solid). They are laid as rows of zigzags, one row's turns beside the next's, a bead spacing apart, where
 *   the two fuse: no rib crosses another, which would be laid twice there. From row to row the path turns along the side walls, so a
 *   layer of ribs is one path. Along every wall, and along either diagonal's rows, they meet at most [sparseSpacingUm] apart: a wall is one
 *   line wide, and with nothing beside it stands on its own line under it alone. Along a solid's edge the path runs beside its last line from rib
 *   to rib, where that stretch lies on solid or on the same one under it; else the ribs end at that line;
 * - a purge starts at the band's front edge on every layer, and the layers under it are solid at least as far as the purge reaches, over the
 *   thickness solid needs over ribs ([floorUm], the object's own rule for its top over sparse infill): a purge always lands on solid. Where what is under that solid is ribs, its lines over them are laid
 *   as bridges, from rib to rib and from wall to wall, along X on every layer: what holds them sets their direction, as it does an
 *   object's bridges', and a slanted one would end in the air where the solid does. So before purging resumes over ribs comes a floor on
 *   them, laid by the filament in hand, and the purge on top of it;
 * - a change starts on its band's longest line and lays the rest outward from it, one side and then the other ([Fill.outward]);
 * - a change lays what bridges last of all: its whole purge volume, the wall counted in it included, is on plastic before its
 *   first line over a gap, as the plastic right after a change is uneven.
 *
 * On a layer with a change the NEW filament lays the wall, after its purge lines (its first plastic goes inside the tower, not on its
 * edge), and it counts toward the purge volume.
 *
 * The first layer, in either, is the tower's hold on the plate: one solid sheet, [brimUm] wider than the tower on every side. A tower is thrown away, so nothing of it has to come off it, as an object's
 * brim does from the object: no loops, no row of their starts, and no join between them and the tower's wall to part. The tool in hand lays it, a wall
 * round its outside and the first layer's lines over all of it but what the layer's own changes purge into, which they then lay as on any layer; the tower's wall starts on the next layer, on it.
 *
 * Each side at least [minSideShare] of the tower's height (a tall, thin tower sways): a tower the purge alone would
 * leave narrower is widened, its bands deepened, and a band beyond its purge laid as ribs.
 */
class PurgeTower(
    val xUm: Long, val yUm: Long, val widthUm: Long, val purgeMm3: Double,
    val lineUm: Long,
    /** The most the ribs lie apart, center to center: the span the lines laid over them bridge, a line's width more. */
    val sparseSpacingUm: Long, private val changesPerLayer: IntArray, private val layerTopsUm: LongArray,
    /** How thick the solid under a purge is laid over ribs (plan.layer.top.thickness, as the object's over its sparse infill): at least this, in whole layers; 0 = one layer. */
    val floorUm: Long = 0,
    /** Each side at least this share of the tower's height (0 = no minimum). */
    val minSideShare: Double = 0.0,
    /** How much further than the tower its first layer reaches on every side (plan.mechanism.purge.tower.brim.width; 0 = no further). */
    val brimUm: Long = 0,
    /**
     * The line width of the tower's first layer: the first layer's, as the object's (its hold on the bed). At [lineUm] the
     * tower's first layer was laid narrower and with less plastic per millimeter than the object's beside it.
     */
    val firstLineUm: Long = lineUm,
    /** The fastest the tower's first layer is laid (mm/s; plan.mechanism.purge.tower.first_layer.speed); null = no cap of its own. */
    val firstLayerSpeed: Double? = null,
    /** Every band in lines over its whole depth on every layer (plan.mechanism.purge.tower.fill = solid); false: ribs where nothing is purged. */
    val solid: Boolean = false,
    /** The direction of the lines of the first layer (degrees from X; plan.layer.infill.angle, as the object's solid infill); the next layer's are 90 degrees from it. */
    val fillAngleDeg: Double,
    /** How far a line's end reaches into the wall beside it, a share of its width (plan.layer.infill.wall_overlap, as the object's infill). */
    val wallOverlap: Double,
) {
    private val hs = Planner.heights(layerTopsUm)
    /** Layers the tower is printed on: 0 .. the last layer with a change (empty when there is none). */
    val top: Int = changesPerLayer.indexOfLast { it > 0 }
    /** The line width of layer [i]: [firstLineUm] on the first, [lineUm] above. */
    fun lineAt(i: Int): Long = if (i == 0) firstLineUm else lineUm
    private fun spacing(hUm: Long, wUm: Long = lineUm) = Walls.spacing(wUm, hUm)
    /** Cross-section (mm²) of a bead [wUm] wide and [hUm] high: the same bead model as every path. */
    private fun bead(hUm: Long, wUm: Long = lineUm): Double { val h = hUm / 1000.0; val w = wUm / 1000.0; return h * (w - h * (1 - Math.PI / 4)) }
    private val bands: Int = Math.max(1, changesPerLayer.maxOrNull() ?: 0)

    /**
     * From the tower's outline, front and back, to its bands: half a line (the wall's middle) and half a bead spacing, the least of
     * any layer's, so the line beside the wall lies a bead spacing from it or nearer, and fuses with it as with the line on its other side.
     */
    val edgeUm: Long = if (top < 0) lineUm else (0..top).minOf { i -> (lineAt(i) + spacing(hs[i], lineAt(i))) / 2 }

    /** The direction of the lines of layer [i] (degrees from X): the object's solid infill's rule, [fillAngleDeg] and 90 degrees further on every other layer. */
    fun angleAt(i: Int): Double = fillAngleDeg + 90.0 * (i % 2)

    /**
     * Lines laid back and forth: the points (x, y, µm from the tower's corner), their width, and their volume (mm³). [longest]: which
     * point the first of the longest lines starts at.
     */
    private class Fill(val pts: List<Double>, val widthUm: Long, val mm3: Double, val longest: Int) {
        /** The whole of it outward from its longest line: from there on to the end, then from there back over what is before it. */
        fun outward(): List<List<Double>> = listOf(pts.drop(2 * longest), pts.take(2 * longest + 2).chunked(2).reversed().flatten()).filter { it.size >= 4 }
    }

    /**
     * The part of a band from [n] to [f] (µm from the tower's front) filled with lines at [angleDeg], [w] wide and [hUm] high, a bead spacing
     * apart or the little more or less that fills it evenly, each as much wider or narrower; back and forth, one path. [front] and [back]: the
     * wall, or ribs, are beside that edge, not lines like these. Slanted, it starts in one corner of the part and ends in the
     * opposite one, and a line turns or bends to either of the others, so all four are filled. [down]: from the last line to the first; [flip]: each from its other end;
     * slanted, the lines run so that the first of the longest starts at the end away from the corner beside it, whatever [flip] is.
     */
    private fun fill(n: Double, f: Double, hUm: Long, w: Long, angleDeg: Double, front: Boolean, back: Boolean, down: Boolean = false, flip: Boolean = false): Fill {
        val l = edgeUm.toDouble(); val r = (widthUm - edgeUm).toDouble(); val sp = spacing(hUm, w).toDouble()
        val narrow = Planner.MAX_CONCENTRIC_LINES * sp + 1
        val a = Math.toRadians(if (f - n <= narrow) 0.0 else if (r - l <= narrow) 90.0 else angleDeg)
        val c = Math.cos(a); val s = Math.sin(a)
        val slanted = Math.abs(c) > 1e-9 && Math.abs(s) > 1e-9
        // where the lines' ends may lie: short of the edge as an infill line's end is of a wall's, or half as far into what is beside it
        val atWall = Math.max(0.0, Planner.contactInset(w, hUm) - wallOverlap * w); val atLines = Math.max(0.0, Planner.contactInset(w, hUm) - wallOverlap * w / 2)
        val box = doubleArrayOf(l + atWall, n + (if (front) atWall else atLines), r - atWall, f - (if (back) atWall else atLines))
        val across = (r - l) * Math.abs(s) + (f - n) * Math.abs(c)
        val count = Math.max(1, Math.round(across / sp).toInt()); val pitch = across / count
        val mx = (l + r) / 2; val my = (n + f) / 2
        /** The lines, in the order they are laid: how far across from the middle, and from where to where along it. */
        val rows = ArrayList<DoubleArray>()
        for (q in 0 until count) {
            val v = ((if (down) count - 1 - q else q) + 0.5) * pitch - across / 2
            val x = mx - s * v; val y = my + c * v
            var t0 = Double.NEGATIVE_INFINITY; var t1 = Double.POSITIVE_INFINITY
            if (Math.abs(c) > 1e-9) { val p = (box[0] - x) / c; val o = (box[2] - x) / c; t0 = maxOf(t0, minOf(p, o)); t1 = minOf(t1, maxOf(p, o)) }
            if (Math.abs(s) > 1e-9) { val p = (box[1] - y) / s; val o = (box[3] - y) / s; t0 = maxOf(t0, minOf(p, o)); t1 = minOf(t1, maxOf(p, o)) }
            // a line across a corner, shorter than it is wide, is a dab
            if (t1 > t0 && (!slanted || t1 - t0 >= w)) rows += doubleArrayOf(v, t0, t1)
        }
        val pts = ArrayList<Double>()
        fun at(v: Double, t: Double) { pts += mx - s * v + c * t; pts += my + c * v + s * t }
        // the corners, as the lines: across, along. The first and the last, and between them the two by which a line turns into the next, or,
        // where the turn there is at the lines' other ends, to which the nearest line bends at its end
        val corners = if (!slanted) emptyList() else listOf(0 to 1, 2 to 1, 2 to 3, 0 to 3)
            .map { (p, o) -> doubleArrayOf(-s * (box[p] - mx) + c * (box[o] - my), c * (box[p] - mx) + s * (box[o] - my)) }.sortedBy { if (down) -it[0] else it[0] }
        // the first of the longest (to the grid's step, as lines from edge to edge are all as long)
        val most = rows.maxOfOrNull { it[2] - it[1] } ?: 0.0; val first = rows.indexOfFirst { it[2] - it[1] > most - 1 }
        /** Whether the [q]th laid runs towards its higher end. */
        fun ahead(q: Int) = if (!slanted || first < 0) (q % 2 == 0) != flip else ((q - first) % 2 == 0) == (corners[1][1] > (rows[first][1] + rows[first][2]) / 2)
        var longest = 0
        val turns = HashMap<Int, DoubleArray>(); val bends = HashMap<Pair<Int, Boolean>, DoubleArray>()
        if (slanted) for (m in corners.subList(1, 3)) {
            val q = (0 until rows.size - 1).firstOrNull { (m[0] - rows[it][0]) * (m[0] - rows[it + 1][0]) < 0 } ?: continue
            val high = m[1] > (rows[q][1] + rows[q][2]) / 2
            if (ahead(q) == high) turns[q] = m
            else bends[(if (Math.abs(m[0] - rows[q][0]) < Math.abs(m[0] - rows[q + 1][0])) q else q + 1) to high] = m
        }
        if (slanted && rows.isNotEmpty()) corners[0].let { at(it[0], it[1]) }
        for ((q, row) in rows.withIndex()) {
            val (v, t0, t1) = row; val back = minOf(pitch, (t1 - t0) / 2)
            fun end(high: Boolean, leaving: Boolean) {
                val m = bends[q to high]
                if (m == null) { at(v, if (high) t1 else t0); return }
                if (leaving) at(m[0], m[1])
                at(v, if (high) t1 - back else t0 + back)
                if (!leaving) at(m[0], m[1])
            }
            end(!ahead(q), true)
            if (q == first) longest = pts.size / 2 - 1
            end(ahead(q), false)
            turns[q]?.let { at(it[0], it[1]) }
        }
        if (slanted && rows.isNotEmpty()) corners[3].let { at(it[0], it[1]) }
        val mm = (1 until pts.size / 2).sumOf { Math.hypot(pts[2 * it] - pts[2 * it - 2], pts[2 * it + 1] - pts[2 * it - 1]) } / 1000
        val width = w + Math.round(pitch - sp)
        return Fill(pts, width, mm * bead(hUm, width), longest)
    }

    private val depths = HashMap<List<Any>, Double>()
    /** How deep a band's lines must reach from its front edge to hold [mm3] on layer [i]: whole bead spacings, each more of them holding more. */
    private fun purgeDepth(mm3: Double, i: Int): Double {
        if (mm3 <= 0) return 0.0
        val h = hs[i]; val w = lineAt(i); val angle = angleAt(i)
        return depths.getOrPut(listOf(mm3, h, w, angle)) {
            val sp = spacing(h, w).toDouble()
            var m = Math.max(1, Math.floor(mm3 / (sp * (widthUm - 2 * edgeUm) * h / 1e9)).toInt())
            while (fill(0.0, m * sp, h, w, angle, front = false, back = false).mm3 < mm3) m++
            m * sp
        }
    }

    /** Band depth for the purge alone: the most any purge needs (thinner prints need more lines). */
    private val purgeBandUm: Long = when {
        top < 0 -> 0
        else -> Math.ceil((0..top).maxOf { i -> if (changesPerLayer[i] > 0) purgeDepth(purgeMm3, i) else 0.0 }).toLong()
            .coerceAtLeast(spacing(hs[0], firstLineUm))
    }
    /** The least side ([minSideShare] of the tower's height). */
    val minSideUm: Long = if (top < 0) 0 else Math.round(minSideShare * layerTopsUm[top])
    /** Band depth: the purge's, deepened so the tower is at least [minSideUm] deep. */
    private val bandUm: Long = if (top < 0) 0 else maxOf(purgeBandUm, Math.ceil((minSideUm - 2 * edgeUm).toDouble() / bands).toLong())
    val depthUm: Long = bands * bandUm + 2 * edgeUm

    companion object {
        /**
         * How far apart a sparse tower's ribs may lie, by [setup]'s settings ([st], the print's own): each way, so far that both ways together are as dense as the
         * sparse infill (plan.layer.infill.density), and no further than the print's filaments bridge (hardware.filament.bridge.span.max) and a line more, as
         * the lines laid over them are bridges.
         */
        fun ribSpacingUm(setup: plymeld.model.Setup, st: plymeld.model.SliceSettings): Long {
            val spanUm = setup.bridgeSpanMm()?.let { Math.round(it * 1000) }
            return Math.round(2 * Walls.spacing(st.sparseWidthUm, st.layerHeightUm) / st.sparseDensity).let { if (spanUm == null) it else minOf(it, spanUm + st.nozzleDiameterUm) }
        }

        /**
         * The tower as near square as its purge lines allow (the width from
         * the purge volume per change and the layer heights, which set the area each layer needs): the
         * smallest width whose depth is no greater. A square holds that area inside the shortest outline
         * wall, and is the least slender across its narrowest side, where a tall tower would sway.
         */
        fun square(xUm: Long, yUm: Long, purgeMm3: Double, lineUm: Long, sparseSpacingUm: Long, changesPerLayer: IntArray, layerTopsUm: LongArray,
                   floorUm: Long = 0, minSideShare: Double = 0.0, brimUm: Long = 0,
                   firstLineUm: Long = lineUm, firstLayerSpeed: Double? = null, solid: Boolean = false,
                   fillAngleDeg: Double, wallOverlap: Double): PurgeTower {
            fun at(w: Long) = PurgeTower(xUm, yUm, w, purgeMm3, lineUm, sparseSpacingUm, changesPerLayer, layerTopsUm, floorUm, minSideShare, brimUm, firstLineUm, firstLayerSpeed, solid,
                fillAngleDeg, wallOverlap)
            var lo = 3 * lineUm; var hi = lo
            while (at(hi).depthUm > hi) hi *= 2                 // the depth only falls as the width grows
            while (hi - lo > 1) { val mid = (lo + hi) / 2; if (at(mid).depthUm > mid) lo = mid else hi = mid }
            return at(hi)
        }
    }
    /** The tower's outline. */
    private val outline: Polygon = Polygon(longArrayOf(xUm, yUm, xUm + widthUm, yUm, xUm + widthUm, yUm + depthUm, xUm, yUm + depthUm))
    /** The outline [um] further out (further in, below 0), its corners round as far out. */
    private fun grown(um: Long): Polygon = Offset.offset(listOf(outline), um, Offset.Join.ROUND).filter { it.isCcw() }.maxBy { it.signedArea() }
    /** The tower's footprint, its first layer's (for collision and bed checks). */
    val footprint: Polygon = if (brimUm <= 0) outline else grown(brimUm)

    /**
     * The first layer but for what its changes purge into: a wall round the outside of it, from the middle of its longest side, not a corner, where it is pulled up most; then its
     * lines as the object's solid infill is laid (the same lines, linked and swept the same way), against the wall and against the purges' lines beside them alike.
     */
    private fun sheet(): List<ToolPath> {
        val w = firstLineUm; val h = hs[0]; val sp = spacing(h, w)
        val ring = grown(brimUm - w / 2)
        val e = (0 until ring.size).maxBy { ((it + 1) % ring.size).let { j -> Math.hypot((ring.x(j) - ring.x(it)).toDouble(), (ring.y(j) - ring.y(it)).toDouble()) } }
        val xy = LongArray(2 * ring.size + 2)
        xy[0] = (ring.x(e) + ring.x((e + 1) % ring.size)) / 2; xy[1] = (ring.y(e) + ring.y((e + 1) % ring.size)) / 2
        for (k in 1..ring.size) { val v = (e + k) % ring.size; xy[2 * k] = ring.x(v); xy[2 * k + 1] = ring.y(v) }
        val purged = if (changesPerLayer[0] == 0) emptyList() else
            listOf(Polygon(longArrayOf(xUm + edgeUm, yUm + edgeUm, xUm + widthUm - edgeUm, yUm + edgeUm, xUm + widthUm - edgeUm, yUm + edgeUm + changesPerLayer[0] * bandUm, xUm + edgeUm, yUm + edgeUm + changesPerLayer[0] * bandUm)))
        val inside = plymeld.geom.Booleans.difference(listOf(grown(brimUm - w)), purged)
        // nothing narrower than half a line, as in the object's fills
        val area = Offset.offset(Offset.offset(inside, -w / 4), w / 4 + Math.round(wallOverlap * w) - Planner.contactInset(w, h))
        val (segs, of) = plymeld.geom.Hatch.indexed(area, angleAt(0), sp).let { (s, k) -> plymeld.geom.Hatch.throughGrazes(s, k, area, w) }
        val chains = plymeld.geom.Linker.link(segs, of, area, Planner.ANCHOR_SPACINGS * sp, breakAtSplits = true)
        return listOf(ToolPath(Feature.TOWER, xy, true, w, h)) + Ordering.sweep(chains.map { ToolPath(Feature.TOWER, it, false, w, h) }, xy[0], xy[1])
    }

    /** [base]: printed by the tool in hand at the layer's first visit (before its first change) or at its end; [purges]: one group per change, in change order, printed by the NEW tool. */
    class Layer(val base: List<ToolPath>, val purges: List<List<ToolPath>>)

    /** Layer [i] as [plan] lays it with every change's whole purge in the tower; [changes]: its changes, the tower's own count. */
    fun layer(i: Int, changes: Int): Layer {
        require(i in 0..top) { "layer $i is above the tower (top $top)" }
        require(changes == changesPerLayer[i]) { "$changes changes on layer $i, where the tower was sized for ${changesPerLayer[i]}" }
        return whole.layer(i)
    }
    private val whole by lazy { plan() }

    /**
     * The tower's layers with what each change purges into it. [needs]: by layer, what each of its changes still has to purge here (mm³)
     * after what went into the object's own infill (plan.mechanism.purge.into); null = the whole purge, every change.
     * Every layer's at once: how far a layer is solid depends on the purge that comes after it.
     */
    fun plan(needs: List<List<Double>>? = null): Plan {
        if (needs != null) for (i in 0..top) require(needs[i].size == changesPerLayer[i]) { "${needs[i].size} purge needs for ${changesPerLayer[i]} changes on layer $i" }
        return Plan(needs)
    }

    /** One band's layer, by depth from the band's front edge (µm): solid as far as [solidUm], on solid as far as [heldUm] and over ribs from there; ribs beyond. */
    private class Band(val solidUm: Double) { var heldUm = solidUm }

    // the grid the ribs lie on, from wall to wall (their middles): [turns] half zigzags of [turnUm] each across the width, an odd number, so a row
    // ends where the next one begins, and [rows] rows of [rowUm] each, as near 45 degrees as comes out even; along either a rib returns every two
    private val turns: Int = Math.ceil(2.0 * (widthUm - lineUm) / sparseSpacingUm).toInt().let { it + 1 - it % 2 }
    private val turnUm: Double = (widthUm - lineUm).toDouble() / turns
    private val rows: Int = Math.max(1, Math.ceil((depthUm - lineUm) / turnUm - 1e-6).toInt())
    private val rowUm: Double = (depthUm - lineUm).toDouble() / rows
    /** Solid on every layer: asked for, or ribs so dense that their rows would lie a line apart and touch all along. */
    private val whollySolid = solid || top >= 0 && minOf(turnUm, rowUm) < 2 * spacing(hs.minOrNull()!!)

    /**
     * Where a layer has ribs, from [n] to [f] (µm from the tower's front): where a path may run beside the wall, or the last line of the solid, at that edge.
     * Laid by who lays band [owner]. [nearHeld], [farHeld]: a path may run along that edge from rib to rib, as what is under it there is solid or the same.
     */
    private class Ribs(val owner: Int, val n: Double, val f: Double) { var nearHeld = true; var farHeld = true }

    /**
     * The paths of [r]'s ribs on a layer [h] high: the rows of zigzags back and forth, from one to the next along the side wall. Each turn is flat, half a bead spacing
     * short of the line between its row and the next, or where the ribs' area ends; a flat there over nothing is left out, and the ribs run on to the edge of the line beside them.
     */
    private fun ribPaths(r: Ribs, h: Long): List<List<Double>> {
        val w = lineUm; val sp = spacing(h, w).toDouble(); val half = w / 2.0
        val xl = half + sp; val xr = widthUm - half - sp; val on = sp - half
        val out = ArrayList<List<Double>>(); var pts = ArrayList<Double>()
        fun end() { if ((1 until pts.size / 2).sumOf { q -> Math.hypot(pts[2 * q] - pts[2 * q - 2], pts[2 * q + 1] - pts[2 * q - 1]) } >= w) out += pts; pts = ArrayList() }      // one shorter than it is wide is a dab
        fun lo(q: Int) = maxOf(half + q * rowUm + sp / 2, r.n)
        fun hi(q: Int) = minOf(half + (q + 1) * rowUm - sp / 2, r.f)
        // where a row meets the side wall, short of or past the line between it and the next: from there to there the path runs along the wall
        val turn = sp * rowUm / turnUm
        for (q in 0 until rows) {
            val y0 = half + q * rowUm
            val lo = lo(q); val hi = hi(q)
            if (hi <= lo) { end(); continue }
            // the row's points from the left wall to the right: each rib's ends, cut at the walls
            val row = ArrayList<DoubleArray>()
            for (p in 0 until turns) {
                val x0 = half + p * turnUm; val up = (p + q) % 2 == 0
                fun x(y: Double) = x0 + (if (up) y - y0 else y0 + rowUm - y) * turnUm / rowUm
                fun y(x: Double) = (x - x0).let { if (up) y0 + it * rowUm / turnUm else y0 + rowUm - it * rowUm / turnUm }
                val a = if (up) lo else hi; val b = if (up) hi else lo
                if (p == 0 && x(a) > xl) row += doubleArrayOf(xl, a)
                // a rib all beyond the wall's line: the row meets the wall at the level it ends or starts at there
                if (x(b) <= xl) { if (p == 0) row += doubleArrayOf(xl, b); continue }
                if (x(a) >= xr) { if (p == turns - 1) row += doubleArrayOf(xr, a); continue }
                row += if (x(a) < xl) doubleArrayOf(xl, y(xl)) else doubleArrayOf(x(a), a)
                row += if (x(b) > xr) doubleArrayOf(xr, y(xr)) else doubleArrayOf(x(b), b)
                if (p == turns - 1 && x(b) < xr) row += doubleArrayOf(xr, b)
            }
            if (q % 2 == 1) row.reverse()
            // beside a row that lies outside the ribs' area, as much of the run along the wall to it as lies within
            if (q > 0 && hi(q - 1) <= lo(q - 1)) maxOf(r.n, y0 - turn).let { if (it < row[0][1]) row.add(0, doubleArrayOf(row[0][0], it)) }
            if (q < rows - 1 && hi(q + 1) <= lo(q + 1)) minOf(r.f, y0 + rowUm + turn).let { if (it > row.last()[1]) row += doubleArrayOf(row.last()[0], it) }
            for ((k, at) in row.withIndex()) {
                val from = row.getOrNull(k - 1)
                if (from != null && from[1] == at[1] && Math.abs(from[0] - at[0]) > w && (!r.nearHeld && at[1] == r.n || !r.farHeld && at[1] == r.f)) {
                    // over nothing between the two ribs: each on to the edge of the line beside it
                    val dy = if (at[1] == r.n) -on else on
                    fun past(p: DoubleArray, inner: DoubleArray?) { if (inner != null && inner[1] != p[1]) { val t = dy / (p[1] - inner[1]); pts += p[0] + (p[0] - inner[0]) * t; pts += p[1] + dy } }
                    past(from, row.getOrNull(k - 2)); end(); past(at, row.getOrNull(k + 1))
                }
                pts += at[0]; pts += at[1]
            }
        }
        end()
        return out
    }

    /** The tower's layers ([plan]). */
    inner class Plan internal constructor(private val needs: List<List<Double>>?) {
        private val columns: List<List<Band>> = (0 until (if (top < 0) 0 else bands)).map(::column)
        private val ribs: List<List<Ribs>> = ribsByLayer()

        /** Whether layer [i]'s first change lays the wall, in its purge: not on the first layer, which has none of its own ([sheet]). */
        private fun wallInPurge(i: Int) = i > 0 && changesPerLayer[i] > 0

        /** The wall's own plastic on layer [i] (mm³). */
        private fun wallMm3(i: Int): Double = lineAt(i).let { w -> 2.0 * ((widthUm - w) + (depthUm - w)) / 1000.0 * bead(hs[i], w) }

        /** Band [k]'s layers: from the top down how far each is solid, then from the bed up what of that lies over ribs. */
        private fun column(k: Int): List<Band> {
            val purge = DoubleArray(top + 1) { i -> if (k >= changesPerLayer[i]) 0.0 else
                // the wall this change lays counts toward its purge
                purgeDepth((needs?.get(i)?.get(k) ?: purgeMm3) - (if (wallInPurge(i) && k == 0) wallMm3(i) else 0.0), i) }
            val out = ArrayList<Band>()
            for (i in 0..top) {
                val sp = spacing(hs[i], lineAt(i)).toDouble()
                // as far as this purge, and those this layer is the floor of: the next layer's, and any with less than a floor's thickness between
                var reach = purge[i]; var j = i + 1
                while (j <= top && (j == i + 1 || layerTopsUm[j - 1] - layerTopsUm[i] < floorUm)) reach = maxOf(reach, purge[j++])
                // the first layer solid all over (the tower's hold on the bed), and a solid tower's every layer; else in whole lines, and a strip left
                // beyond them too short for a rib (one shorter than it is wide is a dab) solid too
                fun deep(um: Double) = if (i == 0 || whollySolid || um > 0 && bandUm - um < 2 * lineUm) bandUm.toDouble() else um
                var solid = deep(Math.ceil(reach / sp - 1e-6) * sp)
                val u = out.lastOrNull()
                // the first layer of a floor a line further, so on the next the ribs' path along the solid's edge has solid under it
                if (u != null && solid > u.solidUm + 1 && solid < bandUm) solid = deep(solid + sp)
                out += Band(solid).also { b ->
                    // a line only part of which lies on the solid is a bridge
                    if (u != null && solid > u.solidUm + 1) b.heldUm = Math.floor((u.solidUm + 1) / sp) * sp
                }
            }
            return out
        }

        /** Every layer's solid, from and to (µm from the tower's front), bands solid up to the next one's as one; at the walls without an end. */
        private fun solids(i: Int): List<DoubleArray> {
            val out = ArrayList<DoubleArray>()
            for (k in 0 until bands) columns[k][i].solidUm.takeIf { it > 0 }?.let { d ->
                val y0 = (edgeUm + k * bandUm).toDouble(); val to = if (k == bands - 1 && d >= bandUm) Double.POSITIVE_INFINITY else y0 + d
                if (out.isNotEmpty() && out.last()[1] >= y0 - 1) out.last()[1] = to else out += doubleArrayOf(if (k == 0) Double.NEGATIVE_INFINITY else y0, to)
            }
            return out
        }

        /** Every layer's ribs: between its solids, whatever bands those are of; laid with the band they begin in. */
        private fun ribsByLayer(): List<List<Ribs>> {
            val out = ArrayList<List<Ribs>>()
            for (i in 0..top) {
                val sp = spacing(hs[i], lineAt(i)).toDouble(); val here = ArrayList<Ribs>()
                var n = lineUm / 2 + sp; var owner = 0; var open = columns[0][i].solidUm == 0.0
                fun close(f: Double) { if (open && f > n) here += Ribs(owner, n, f); open = false }
                for (k in 0 until bands) {
                    val y0 = (edgeUm + k * bandUm).toDouble(); val d = columns[k][i].solidUm
                    if (d > 0) close(y0 - sp / 2)
                    if (d < bandUm && !open) { open = true; owner = k; if (k > 0 || d > 0) n = y0 + d + sp / 2 }
                }
                close(depthUm - lineUm / 2 - sp)
                if (i > 0) { val solid = solids(i - 1); val under = out[i - 1]
                    for (r in here) {
                        fun on(y: Double) = solid.any { y >= it[0] + sp / 2 - 1 && y <= it[1] - sp / 2 + 1 }
                        r.nearHeld = on(r.n) || under.any { Math.abs(it.n - r.n) < 1 && it.nearHeld }
                        r.farHeld = on(r.f) || under.any { Math.abs(it.f - r.f) < 1 && it.farHeld }
                    } }
                out += here
            }
            return out
        }

        fun layer(i: Int): Layer {
            require(i in 0..top) { "layer $i is above the tower (top $top)" }
            val w = lineAt(i)
            val half = w / 2
            val changes = changesPerLayer[i]
            val wall = ToolPath(Feature.TOWER, longArrayOf(xUm + half, yUm + half, xUm + widthUm - half, yUm + half,
                xUm + widthUm - half, yUm + depthUm - half, xUm + half, yUm + depthUm - half), true, w, hs[i])
            /**
             * Band [k]'s solid from [from] to [to], µm from its front edge; [turn]: from which side of it, and which end of its lines. [changed]: right
             * after a change, outward from its longest line, in two paths where that is not at its edge.
             */
            fun lines(k: Int, b: Band, from: Double, to: Double, feature: Feature, angleDeg: Double, turn: Int = 0, changed: Boolean = false): List<ToolPath> {
                if (to <= from) return emptyList()
                val y0 = (edgeUm + k * bandUm).toDouble()
                // beside ribs, and beside the sheet round the first layer's purges, it reaches past its edge as into a wall, so nothing between the two is left bare
                val last = if (to >= bandUm) k == bands - 1 || i == 0 && k == changes - 1 else to == b.solidUm
                val fl = fill(y0 + from, y0 + to, hs[i], w, angleDeg, front = k == 0 && from == 0.0, back = last, down = turn >= 2, flip = turn % 2 == 1)
                return (if (changed) fl.outward() else listOf(fl.pts)).map { pts ->
                    ToolPath(feature, LongArray(pts.size) { Math.round(pts[it]) + (if (it % 2 == 0) xUm else yUm) }, false, fl.widthUm, hs[i]) }
            }
            /** The ribs laid with band [k]. */
            fun ribs(k: Int): List<ToolPath> = ribs[i].filter { it.owner == k }.flatMap { ribPaths(it, hs[i]) }
                .map { pts -> ToolPath(Feature.TOWER, LongArray(pts.size) { Math.round(pts[it]) + (if (it % 2 == 0) xUm else yUm) }, false, w, hs[i]) }
            /**
             * What is laid with band [k] on plastic: its solid, a change's whole purge in it, and the ribs up to the next solid. Right after a change ([changed]) it starts on the solid's
             * longest line: a nozzle back from the dock may be short of its first plastic, which is then missing thinly along that line, not all in a corner,
             * where the lines are shortest. Which line and which end of it takes turns layer by layer and change by change, so that is not in one place every time.
             */
            fun held(k: Int, b: Band, changed: Boolean): List<ToolPath> = lines(k, b, 0.0, b.heldUm, Feature.TOWER, angleAt(i), (i + k) % 4, changed) + ribs(k)
            /** Its solid over ribs, as bridges: laid after everything else of the change. */
            fun bridges(k: Int, b: Band): List<ToolPath> = lines(k, b, b.heldUm, b.solidUm, Feature.TOWER_BRIDGE, 0.0)
            // the wall a change lays (the first on a layer) is laid after all of the change's that lies on plastic: a nozzle
            // just back from the dock lays its first, uneven plastic inside the tower, not on its edge (every change starting the wall at
            // one corner would pile a blob there each time). And before its bridges: it is part of the purge, which ends before them
            val wallInPurge = wallInPurge(i)
            val purges = (0 until changes).map { k ->
                val b = columns[k][i]
                held(k, b, changed = true) + (if (wallInPurge && k == 0) listOf(wall) else emptyList()) + bridges(k, b)
            }
            if (i == 0) return Layer(sheet(), purges)
            val idle = (changes until bands).flatMap { k -> columns[k][i].let { held(k, it, changed = false) + bridges(k, it) } }
            return Layer((if (wallInPurge) emptyList() else listOf(wall)) + idle, purges)
        }
    }
}
