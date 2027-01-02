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
 * lines (back and forth along X, [lineUm] wide, [firstLineUm] on the first layer, one bead spacing apart) long enough to hold
 * [purgeMm3]; the band printed with the NEW filament. Layer 0 is solid (adhesion). The tower stops at
 * the last layer with a change.
 *
 * Two fills (plan.mechanism.purge.tower.fill):
 * - **solid** ([solid]): every layer up to the top prints every band in purge lines over its whole depth, whether a change
 *   purges there or not, and the wall, all at the layer's own height. Nothing in it is bridged, skipped, or thicker than the layer.
 * - **sparse**: where nothing is purged, the wall and ribs, as follows.
 *
 * Every line of the tower is held: it lies over the tower's plastic under it, or is laid as a bridge between places that
 * are ([Feature.TOWER_BRIDGE]). A band is solid from its front edge as far as it needs to be, and ribs from there to its
 * far edge:
 * - the ribs run at 45 degrees to the walls, at most [sparseSpacingUm] apart along either direction, at the same places on every
 *   layer, so each stands on the rib under it (or on solid), and all four walls are met by one that often: a wall is one
 *   line wide, and with nothing beside it stands on its own line under it alone. Each rib is joined to the next by a line along
 *   the band's edge, one bead spacing from the wall or the lines beside it, so the two fuse; only where that line lies on solid or
 *   on the same one under it. An end not joined runs on to the wall's inner edge, as a purge line's does;
 * - a purge starts at the band's front edge on every layer, and the layer of the band before it is solid at least as far as
 *   the purge reaches: a purge always lands on solid. Where what is under that solid is ribs, its lines over them are laid
 *   as bridges, from rib to rib and from wall to wall. So the last layer before purging resumes over ribs is a roof on
 *   them, laid by the filament in hand, and the purge comes on top of it;
 * - a change lays what bridges last of all: its whole purge volume, the wall counted in it included, is on plastic before its
 *   first line over a gap, as the plastic right after a change is uneven.
 *
 * Two layouts of the sparse fill (a solid tower is laid on every layer):
 * - **banded**: every layer up to the top prints the wall and every band.
 * - **compact** (default): each band is a column with its own top. A column is printed only when a
 *   change purges into it, and between two changes on as few layers as leave no gap taller than
 *   [maxGapUm] (the nozzle's max layer height), counted back from the upper change. Anything printed over a
 *   gap is extruded at the gap's height, so it lies on the column's layer before it. The wall is printed only on a layer the tower is visited;
 *   on a change the NEW filament lays it after its purge lines (its first plastic goes inside the tower, not on its
 *   edge), and it counts toward the purge volume. A layer without a change and without a column due is not visited at all; the
 *   tower's last layer is laid in every column, so the wall there has something beside it. A solid tower's wall is laid the same way.
 *
 * On the first layer, in either, the wall follows the brim at once, by the tool that laid it, as an object's does: it fuses with
 * a brim still warm, not with one that lay a tool change long.
 *
 * Each side at least [minSideShare] of the tower's height (a tall, thin tower sways): a tower the purge alone would
 * leave narrower is widened, its bands deepened, and a band beyond its purge laid as ribs. A brim
 * [brimUm] wide around it on the first layer, laid before the tower, for its hold on the bed, its inner loop reaching
 * [brimOverlapUm] into the tower's outline so the two fuse.
 */
class PurgeTower(
    val xUm: Long, val yUm: Long, val widthUm: Long, val purgeMm3: Double,
    val lineUm: Long,
    /** The most the ribs lie apart, center to center: the span the lines laid over them bridge, a line's width more. */
    val sparseSpacingUm: Long, private val changesPerLayer: IntArray, layerTopsUm: LongArray,
    val compact: Boolean = false, val maxGapUm: Long = Long.MAX_VALUE,
    /** Each side at least this share of the tower's height (0 = no minimum). */
    val minSideShare: Double = 0.0,
    /** The brim around the tower's first layer, its width (0 = none). */
    val brimUm: Long = 0,
    /** The brim's line width on the first layer. */
    val brimLineUm: Long = lineUm,
    /** How far the brim's inner loop reaches into the tower's outline, so the two fuse (0 = they only touch). */
    val brimOverlapUm: Long = 0,
    /**
     * The line width of the tower's first layer: the first layer's, as the object's (its hold on the bed). At [lineUm] the
     * tower's first layer was laid narrower and with less plastic per millimeter than the object's beside it.
     */
    val firstLineUm: Long = lineUm,
    /** The fastest the tower's first layer, its brim included, is laid (mm/s; plan.mechanism.purge.tower.first_layer.speed); null = no cap of its own. */
    val firstLayerSpeed: Double? = null,
    /** Every band in purge lines over its whole depth on every layer (plan.mechanism.purge.tower.fill = solid); false: ribs where nothing is purged. */
    val solid: Boolean = false,
) {
    private val hs = Planner.heights(layerTopsUm)
    /** Layers the tower is printed on: 0 .. the last layer with a change (empty when there is none). */
    val top: Int = changesPerLayer.indexOfLast { it > 0 }
    /** The line width of layer [i]: [firstLineUm] on the first, [lineUm] above. */
    fun lineAt(i: Int): Long = if (i == 0) firstLineUm else lineUm
    private fun spacing(hUm: Long, wUm: Long = lineUm) = Walls.spacing(wUm, hUm)
    /** Cross-section (mm²) of a bead [wUm] wide and [hUm] high: the same bead model as every path. */
    private fun bead(hUm: Long, wUm: Long = lineUm): Double { val h = hUm / 1000.0; val w = wUm / 1000.0; return h * (w - h * (1 - Math.PI / 4)) }
    /** Lines across the inside of the outline wall (its width less a [wUm] line each side) holding [mm3] at height [hUm]. */
    private fun linesFor(mm3: Double, hUm: Long, wUm: Long = lineUm): Int = Math.ceil(mm3 / ((widthUm - 2 * wUm) / 1000.0 * bead(hUm, wUm))).toInt()
    /** Lines one purge needs on layer [i] at that layer's own height and line width (banded layout). */
    fun purgeLines(i: Int): Int = linesFor(purgeMm3, hs[i], lineAt(i))
    private val bands: Int = Math.max(1, changesPerLayer.maxOrNull() ?: 0)

    /** Per layer 0..top: the height each band is printed at (0 = not printed), and the wall's. */
    private val bandH = Array(top + 1) { LongArray(bands) }
    private val wallH = LongArray(top + 1)
    init {
        /**
         * The layers band [k] is printed on in the compact layout: the first, its changes', and between two of those as few as
         * keep every gap within [maxGapUm], counted back from the upper one; and the tower's last. So a purge after a gap is as thick as it may
         * be, on few lines, and the solid it needs under it is small and thin; counted up from the lower one, the purge would be
         * what the gap leaves over, as thin as a layer, and need a wide floor under it a whole gap thick.
         */
        fun printed(k: Int): BooleanArray {
            val on = BooleanArray(top + 1) { it == 0 || it == top || k < changesPerLayer[it] }
            var upper = top
            for (i in top - 1 downTo 0) {
                if (!on[i]) continue
                var at = upper; for (j in upper - 1 downTo i + 1) if (layerTopsUm[at] - layerTopsUm[j - 1] > maxGapUm) { on[j] = true; at = j }
                upper = i
            }
            return on
        }
        val on = if (compact && !solid) List(bands, ::printed) else null
        val colTop = LongArray(bands); var wallTop = 0L
        for (i in 0..top) {
            val z = layerTopsUm[i]
            var visit = false
            for (k in 0 until bands) {
                if (on == null || on[k][i]) {
                    bandH[i][k] = z - colTop[k]
                    require(bandH[i][k] <= maxGapUm) { "purge tower: layer $i leaves a %.2f mm gap over column $k, above the %.2f mm limit".format(java.util.Locale.ROOT, bandH[i][k] / 1e3, maxGapUm / 1e3) }
                    colTop[k] = z; visit = true
                }
            }
            if (visit) { wallH[i] = z - wallTop; wallTop = z }
        }
    }

    /**
     * From the tower's outline, front and back, to its bands: half a line (the wall's middle) and half a bead spacing, the least of
     * any layer's, so the line beside the wall lies a bead spacing from it or nearer, and fuses with it as with the line on its other side.
     */
    val edgeUm: Long = if (top < 0) lineUm else (0..top).filter { wallH[it] > 0 }.minOf { i -> (lineAt(i) + spacing(maxOf(wallH[i], bandH[i].max()), lineAt(i))) / 2 }

    /** Band depth for the purge alone: the most any purge needs (thinner prints need more lines). */
    private val purgeBandUm: Long = when {
        top < 0 -> 0
        !compact && !solid -> (0..top).maxOf { purgeLines(it) * spacing(hs[it], lineAt(it)) }
        else -> (0..top).maxOf { i -> (0 until changesPerLayer[i]).maxOfOrNull { k -> linesFor(purgeMm3, bandH[i][k], lineAt(i)) * spacing(bandH[i][k], lineAt(i)) } ?: 0L }
            .coerceAtLeast(spacing(hs[0], firstLineUm))
    }
    /** The least side ([minSideShare] of the tower's height). */
    val minSideUm: Long = if (top < 0) 0 else Math.round(minSideShare * layerTopsUm[top])
    /** Band depth: the purge's, deepened so the tower is at least [minSideUm] deep. */
    private val bandUm: Long = if (top < 0) 0 else maxOf(purgeBandUm, Math.ceil((minSideUm - 2 * edgeUm).toDouble() / bands).toLong())
    val depthUm: Long = bands * bandUm + 2 * edgeUm

    companion object {
        /**
         * How far apart a sparse tower's ribs may lie, center to center, by [setup]'s settings ([st], the print's own): the sparse
         * infill's spacing, no further than the print's filaments bridge (hardware.filament.bridge.span.max) and a line more, as
         * the lines laid over them are bridges.
         */
        fun ribSpacingUm(setup: plymeld.model.Setup, st: plymeld.model.SliceSettings): Long {
            val spanUm = setup.bridgeSpanMm()?.let { Math.round(it * 1000) }
            return Math.round(Walls.spacing(st.sparseWidthUm, st.layerHeightUm) / st.sparseDensity * (if (st.sparsePattern == "grid") 2 else 1))
                .let { if (spanUm == null) it else minOf(it, spanUm + st.nozzleDiameterUm) }
        }

        /**
         * The tower as near square as its purge lines allow (the width from
         * the purge volume per change and the layer heights, which set the area each layer needs): the
         * smallest width whose depth is no greater. A square holds that area inside the shortest outline
         * wall, and is the least slender across its narrowest side, where a tall tower would sway.
         */
        fun square(xUm: Long, yUm: Long, purgeMm3: Double, lineUm: Long, sparseSpacingUm: Long, changesPerLayer: IntArray, layerTopsUm: LongArray,
                   compact: Boolean = false, maxGapUm: Long = Long.MAX_VALUE, minSideShare: Double = 0.0, brimUm: Long = 0, brimLineUm: Long = lineUm, brimOverlapUm: Long = 0,
                   firstLineUm: Long = lineUm, firstLayerSpeed: Double? = null, solid: Boolean = false): PurgeTower {
            fun at(w: Long) = PurgeTower(xUm, yUm, w, purgeMm3, lineUm, sparseSpacingUm, changesPerLayer, layerTopsUm, compact, maxGapUm, minSideShare, brimUm, brimLineUm, brimOverlapUm, firstLineUm, firstLayerSpeed, solid)
            var lo = 3 * lineUm; var hi = lo
            while (at(hi).depthUm > hi) hi *= 2                 // the depth only falls as the width grows
            while (hi - lo > 1) { val mid = (lo + hi) / 2; if (at(mid).depthUm > mid) lo = mid else hi = mid }
            return at(hi)
        }
    }
    /** The tower's outline. */
    private val outline: Polygon = Polygon(longArrayOf(xUm, yUm, xUm + widthUm, yUm, xUm + widthUm, yUm + depthUm, xUm, yUm + depthUm))
    /** The brim's loops, outermost last: a first-layer line each, one spacing apart, out to [brimUm]. */
    private val brimLoops: List<Polygon> = if (brimUm <= 0 || top < 0) emptyList() else {
        val sp = Walls.spacing(brimLineUm, hs[0])
        val out = ArrayList<Polygon>()
        // the inner loop reaches [brimOverlapUm] into the tower's outline: a loop that only touches the tower's wall
        // can hold the bed while the tower lifts off it
        var d = brimLineUm / 2 - brimOverlapUm
        while (d <= brimUm - brimLineUm / 2) { out += Offset.offset(listOf(outline), d, Offset.Join.ROUND).filter { it.isCcw() }; d += sp }
        out
    }
    /** The tower's footprint, its brim included (for collision and bed checks). */
    val footprint: Polygon = if (brimUm <= 0) outline else
        Offset.offset(listOf(outline), brimUm, Offset.Join.ROUND).filter { it.isCcw() }.maxBy { it.signedArea() }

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

    /**
     * One column's layer: its first [purge] lines the change's, [lines] in all [pitch] µm apart from the front edge and [widthUm] wide, those from
     * [bridgeFrom] on over ribs; solid as far as [solidUm]; the ribs beyond, each of [joined] joined to the next.
     */
    private class Band(val purge: Int, val lines: Int, val pitch: Double, val widthUm: Long, val solidUm: Long) { var bridgeFrom = lines; val joined = HashSet<Int>() }

    /** The ribs' spacing along either side: [sparseSpacingUm] or the little less that divides the width inside the walls evenly, so every purge line over them crosses as many. */
    private val ribUm: Double = (widthUm - 2 * lineUm).let { it / maxOf(1.0, Math.ceil(it.toDouble() / sparseSpacingUm)) }

    /**
     * The ribs of a column's layer, within the rectangle [l]..[r] by [n]..[f] (µm from the tower's corner, each a bead spacing
     * [sp] from the middle of the line beside it): rib j where x - y = [u] of j, from its entry, on the left or near edge, to its exit,
     * on the right or far one. From one to the next the entries run down the left edge and along the near one, the exits along the far and down the right.
     *
     * A rib that would meet a side wall between this band and the next ends just short of the wall in either: one leaving by the far
     * edge within a bead spacing of the right wall's turns into that corner, and one entering by the near edge beside the left
     * wall out of the corner there, where the band has no solid ([low]) before it.
     */
    private inner class Ribs(val l: Double, val r: Double, val n: Double, val f: Double, val sp: Double, val low: Boolean) {
        private fun u(j: Int) = lineUm + (j + 0.5) * ribUm - depthUm / 2.0
        private fun lo(j: Int) = maxOf(n, l - u(j))
        private fun hi(j: Int) = minOf(f, r - u(j))
        val on: List<Int> = if (r <= l || f <= n) emptyList() else
            (Math.floor((l - f - u(0)) / ribUm).toInt()..Math.ceil((r - n - u(0)) / ribUm).toInt()).filter { hi(it) > lo(it) }
        /** Rib [j] from its entry to its exit: x, y, x, y ... */
        fun rib(j: Int): List<Double> {
            val u = u(j); val a = lo(j); val b = hi(j); val back = minOf(sp, (b - a) / 2)
            return (if (low && a == n && n + u - l < sp) listOf(l, n, a + back + u, a + back) else listOf(a + u, a)) +
                (if (b == f && r - f - u < sp) listOf(b - back + u, b - back, r, f) else listOf(b + u, b))
        }
        /** From rib [j]'s end to the next's: at their exits where j is even, at their entries where it is odd; by the corner where they end on two edges. */
        fun join(j: Int): List<Double> {
            val exits = j % 2 == 0
            val (a, b) = listOf(j, j + 1).map { q -> rib(q).let { if (exits) it.takeLast(2) else it.take(2) } }
            return a + (if (exits && a[0] < r && b[1] < f) listOf(r, f) else if (!exits && a[1] > n && b[0] > l) listOf(l, n) else emptyList()) + b
        }
    }
    /** Column [k]'s ribs beyond [solidUm] at height [hUm], laid [w] wide. */
    private fun ribsOf(k: Int, solidUm: Long, hUm: Long, w: Long): Ribs {
        val sp = spacing(hUm, w).toDouble(); val y0 = (edgeUm + k * bandUm).toDouble()
        return Ribs(w / 2 + sp, widthUm - w / 2 - sp, y0 + solidUm + sp / 2, y0 + bandUm - sp / 2, sp, solidUm == 0L)
    }

    /** The tower's layers ([plan]). */
    inner class Plan internal constructor(private val needs: List<List<Double>>?) {
        private val columns: List<Array<Band?>> = (0 until (if (top < 0) 0 else bands)).map(::column)

        /** Whether layer [i]'s first change lays the wall, in its purge: not on the first layer, where it follows the brim, nor in the banded layout. */
        private fun wallInPurge(i: Int) = (compact || solid) && i > 0 && changesPerLayer[i] > 0

        /** The wall's own plastic on layer [i] (mm³). */
        private fun wallMm3(i: Int): Double = lineAt(i).let { w -> if (wallH[i] <= 0) 0.0 else 2.0 * ((widthUm - w) + (depthUm - w)) / 1000.0 * bead(wallH[i], w) }

        /** Column [k]'s layers: from the top down how far each is solid, then from the bed up what of that lies over ribs. */
        private fun column(k: Int): Array<Band?> {
            val out = arrayOfNulls<Band>(top + 1)
            var next = 0.0                                          // how far the purge on the column's next layer reaches
            for (i in top downTo 0) {
                val h = bandH[i][k]
                if (h <= 0) continue
                val w = lineAt(i); val sp = spacing(h, w)
                val n = if (k >= changesPerLayer[i]) 0 else {
                    // the wall this change lays counts toward its purge
                    val need = (needs?.get(i)?.get(k) ?: purgeMm3) - (if (wallInPurge(i) && k == 0) wallMm3(i) else 0.0)
                    linesFor(Math.max(0.0, need), h, w)
                }
                var lines = n; var pitch = sp.toDouble()
                /** At least as far as [um]: whole lines a spacing apart, or where the last would pass the band's far edge, one fewer spread over the band, each as much wider, so they fuse as closely. */
                fun solid(um: Double) {
                    lines = maxOf(n, Math.ceil(um / sp - 1e-6).toInt())
                    if (lines * sp > bandUm) { lines = maxOf(n, 1, (bandUm / sp).toInt()); pitch = bandUm.toDouble() / lines }
                }
                // the first layer solid all over (the tower's hold on the bed), and a solid tower's every layer; else as far as this purge and the next reach
                solid(if (i == 0 || this@PurgeTower.solid) bandUm.toDouble() else maxOf((n * sp).toDouble(), next))
                // a strip left beyond it too short for a rib (one shorter than it is wide is a dab): solid too
                if (lines > 0 && bandUm - lines * pitch < 2 * w) solid(bandUm.toDouble())
                out[i] = Band(n, lines, pitch, w + maxOf(0L, Math.round(pitch - sp)), Math.round(lines * pitch))
                next = n * pitch
            }
            var below: Band? = null
            for (i in 0..top) {
                val b = out[i] ?: continue
                below?.let { u ->
                    b.bridgeFrom = (0 until b.lines).firstOrNull { (it + 1) * b.pitch > u.solidUm + 1 } ?: b.lines
                    val sp = spacing(bandH[i][k], lineAt(i)); val s = ribsOf(k, b.solidUm, bandH[i][k], lineAt(i))
                    val onSolid = edgeUm + k * bandUm + u.solidUm + 1 - sp / 2.0      // a line this far back or less lies on the solid under it
                    for (j in s.on) if (j + 1 in s.on) {
                        // the line joining them: on that solid, or on the same one under it; along the near edge, which moves with the
                        // solid, the same only where the solid ends where it did
                        val ys = s.join(j).filterIndexed { q, _ -> q % 2 == 1 }
                        val near = j % 2 != 0 && ys.last() == s.n
                        if (ys.max() <= onSolid || j in u.joined && (!near || s.n <= onSolid || b.solidUm == u.solidUm)) b.joined += j
                    }
                }
                below = b
            }
            return out
        }

        fun layer(i: Int): Layer {
            require(i in 0..top) { "layer $i is above the tower (top $top)" }
            val w = lineAt(i)
            val half = w / 2
            val changes = changesPerLayer[i]
            val wall = if (wallH[i] > 0) ToolPath(Feature.TOWER, longArrayOf(xUm + half, yUm + half, xUm + widthUm - half, yUm + half,
                xUm + widthUm - half, yUm + depthUm - half, xUm + half, yUm + depthUm - half), true, w, wallH[i]) else null
            val x0 = xUm + w; val x1 = xUm + widthUm - w
            /** Column [k]'s lines from the [from]th up to the [to]th, back and forth; from the last down with [down], the first from the left (or the right with [fromRight]). */
            fun lines(k: Int, b: Band, from: Int, to: Int, feature: Feature, down: Boolean = false, fromRight: Boolean = false): ToolPath? {
                if (to <= from) return null
                val y0 = yUm + edgeUm + k * bandUm
                val pts = LongArray(4 * (to - from))
                for (j in 0 until to - from) {
                    val y = y0 + Math.round(((if (down) to - 1 - j else from + j) + 0.5) * b.pitch)
                    val right = (j % 2 == 0) != fromRight                       // laid from left to right
                    pts[4 * j] = if (right) x0 else x1; pts[4 * j + 1] = y; pts[4 * j + 2] = if (right) x1 else x0; pts[4 * j + 3] = y
                }
                return ToolPath(feature, pts, false, b.widthUm, bandH[i][k])
            }
            /** Column [k]'s ribs beyond its solid: paths back and forth over the ones joined; an end not joined runs on to the inner edge of the line beside it. */
            fun ribs(k: Int, b: Band): List<ToolPath> {
                val s = ribsOf(k, b.solidUm, bandH[i][k], w)
                val on = spacing(bandH[i][k], w) - half
                val out = ArrayList<ToolPath>(); var pts = ArrayList<Double>()
                for (j in s.on) {
                    val rib = s.rib(j).chunked(2).let { if (j % 2 == 0) it else it.reversed() }
                    val way = if (j % 2 == 0) 1 else -1                        // laid from its entry to its exit, or back
                    fun past(p: List<Double>, by: Double) = listOf(p[0] + by, p[1] + by)
                    if (pts.isEmpty()) pts += past(rib.first(), -way * on.toDouble()) else pts += rib.first()
                    for (p in rib.subList(1, rib.size - 1)) pts += p
                    if (j in b.joined) { pts += rib.last(); s.join(j).let { q -> pts += q.subList(2, q.size - 2) }; continue }
                    pts += past(rib.last(), way * on.toDouble())
                    val xy = LongArray(pts.size) { Math.round(pts[it]) + (if (it % 2 == 0) xUm else yUm) }; pts = ArrayList()
                    // a rib across a corner, shorter than it is wide and joined to none, is a dab
                    if ((1 until xy.size / 2).sumOf { q -> Math.hypot((xy[2 * q] - xy[2 * q - 2]).toDouble(), (xy[2 * q + 1] - xy[2 * q - 1]).toDouble()) } >= w) out += ToolPath(Feature.TOWER, xy, false, w, bandH[i][k])
                }
                return out
            }
            /** What column [k] gets on plastic beside its purge: the rest of its solid, and its ribs. */
            fun held(k: Int, b: Band): List<ToolPath> = listOfNotNull(lines(k, b, b.purge, maxOf(b.purge, b.bridgeFrom), Feature.TOWER)) + ribs(k, b)
            /** Its solid over ribs, as bridges: laid after everything else of the change. */
            fun bridges(k: Int, b: Band): List<ToolPath> = listOfNotNull(lines(k, b, maxOf(b.purge, b.bridgeFrom), b.lines, Feature.TOWER_BRIDGE))
            // the wall a change lays (the first on a layer) is laid after all of the change's that lies on plastic: a nozzle
            // just back from the dock lays its first, uneven plastic inside the tower, not on its edge (every change starting the wall at
            // one corner would pile a blob there each time). And before its bridges: it is part of the purge, which ends before them
            val wallInPurge = wallInPurge(i)
            val purges = (0 until changes).map { k ->
                val b = columns[k][i]!!
                // where the change starts: one of its purge's four corners, turning layer by layer and change by change, so the
                // first plastic of a nozzle back from the dock does not land on one spot every time
                val turn = (i + k) % 4
                listOfNotNull(lines(k, b, 0, b.purge, Feature.TOWER, down = turn >= 2, fromRight = turn % 2 == 1)) + held(k, b) +
                    (if (wallInPurge && k == 0) listOfNotNull(wall) else emptyList()) + bridges(k, b)
            }
            val idle = (changes until bands).flatMap { k -> columns[k][i]?.let { held(k, it) + bridges(k, it) }.orEmpty() }
            // the brim, on the first layer before anything of the tower, innermost first; then the wall, by the same tool at once
            val brim = if (i == 0) brimLoops.map { ToolPath(Feature.BRIM, it.xy, true, brimLineUm, hs[0]) } else emptyList()
            return Layer(brim + (if (wallInPurge) emptyList() else listOfNotNull(wall)) + idle, purges)
        }
    }
}
