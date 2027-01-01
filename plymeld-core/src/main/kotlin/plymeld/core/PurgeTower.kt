package plymeld.core

import plymeld.geom.Offset
import plymeld.geom.Polygon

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
 * Every line of the tower is held: it lies over the tower's plastic under it, or is laid as a bridge between places that
 * are ([Feature.TOWER_BRIDGE]). A band is solid from its front edge as far as it needs to be, and ribs from there to its
 * far edge:
 * - the ribs run along Y, across the purge lines, at most [sparseSpacingUm] apart, at the same places on every layer, so each
 *   stands on the rib under it (or on solid). They are joined at the band's far edge, always the same pairs, and at the near
 *   end only where the joining line lies on solid or on the one under it;
 * - a purge starts at the band's front edge on every layer, and the layer of the band before it is solid at least as far as
 *   the purge reaches: a purge always lands on solid. Where what is under that solid is ribs, its lines over them are laid
 *   as bridges, from rib to rib and from wall to wall. So the last layer before purging resumes over ribs is a roof on
 *   them, laid by the filament in hand, and the purge comes on top of it;
 * - a change lays what bridges last of all: its whole purge volume, the wall counted in it included, is on plastic before its
 *   first line over a gap, as the plastic right after a change is uneven.
 *
 * Two layouts:
 * - **banded**: every layer up to the top prints the wall and every band.
 * - **compact** (default): each band is a column with its own top. A column is printed only when a
 *   change purges into it, and between two changes on as few layers as leave no gap taller than
 *   [maxGapUm] (the nozzle's max layer height), counted back from the upper change. Anything printed over a
 *   gap is extruded at the gap's height, so it lies on the column's layer before it. The wall is printed only on a layer the tower is visited;
 *   on a change the NEW filament lays it after its purge lines (its first plastic goes inside the tower, not on its
 *   edge), and it counts toward the purge volume. A layer without a change and without a column due is not visited at all.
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
         * keep every gap within [maxGapUm], counted back from the upper one. So a purge after a gap is as thick as it may
         * be, on few lines, and the solid it needs under it is small and thin; counted up from the lower one, the purge would be
         * what the gap leaves over, as thin as a layer, and need a wide floor under it a whole gap thick. Above the band's last
         * change, where no purge follows, counted up.
         */
        fun printed(k: Int): BooleanArray {
            val on = BooleanArray(top + 1) { it == 0 || k < changesPerLayer[it] }
            var upper = top + 1
            for (i in top downTo 0) {
                if (!on[i]) continue
                if (upper > top) { var at = i; for (j in i + 1 until top) if (layerTopsUm[j + 1] - layerTopsUm[at] > maxGapUm) { on[j] = true; at = j } }
                else { var at = upper; for (j in upper - 1 downTo i + 1) if (layerTopsUm[at] - layerTopsUm[j - 1] > maxGapUm) { on[j] = true; at = j } }
                upper = i
            }
            return on
        }
        val on = if (compact) List(bands, ::printed) else null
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

    /** Band depth for the purge alone: the most any purge needs (thinner prints need more lines). */
    private val purgeBandUm: Long = when {
        top < 0 -> 0
        !compact -> (0..top).maxOf { purgeLines(it) * spacing(hs[it], lineAt(it)) }
        else -> (0..top).maxOf { i -> (0 until changesPerLayer[i]).maxOfOrNull { k -> linesFor(purgeMm3, bandH[i][k], lineAt(i)) * spacing(bandH[i][k], lineAt(i)) } ?: 0L }
            .coerceAtLeast(spacing(hs[0], firstLineUm))
    }
    /** The least side ([minSideShare] of the tower's height). */
    val minSideUm: Long = if (top < 0) 0 else Math.round(minSideShare * layerTopsUm[top])
    /** Band depth: the purge's, deepened so the tower is at least [minSideUm] deep. */
    private val bandUm: Long = if (top < 0) 0 else maxOf(purgeBandUm, Math.ceil((minSideUm - 2 * lineUm).toDouble() / bands).toLong())
    val depthUm: Long = bands * bandUm + 2 * lineUm

    companion object {
        /**
         * The tower as near square as its purge lines allow (the width from
         * the purge volume per change and the layer heights, which set the area each layer needs): the
         * smallest width whose depth is no greater. A square holds that area inside the shortest outline
         * wall, and is the least slender across its narrowest side, where a tall tower would sway.
         */
        fun square(xUm: Long, yUm: Long, purgeMm3: Double, lineUm: Long, sparseSpacingUm: Long, changesPerLayer: IntArray, layerTopsUm: LongArray,
                   compact: Boolean = false, maxGapUm: Long = Long.MAX_VALUE, minSideShare: Double = 0.0, brimUm: Long = 0, brimLineUm: Long = lineUm, brimOverlapUm: Long = 0,
                   firstLineUm: Long = lineUm, firstLayerSpeed: Double? = null): PurgeTower {
            fun at(w: Long) = PurgeTower(xUm, yUm, w, purgeMm3, lineUm, sparseSpacingUm, changesPerLayer, layerTopsUm, compact, maxGapUm, minSideShare, brimUm, brimLineUm, brimOverlapUm, firstLineUm, firstLayerSpeed)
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
        // the inner loop reaches [brimOverlapUm] into the tower's outline: a loop that only touches the tower's wall, laid by
        // another tool before it, can hold the bed while the tower lifts off it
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
     * One column's layer: its first [purge] lines the change's, [lines] in all [pitch] µm apart from the front edge, those from
     * [bridgeFrom] on over ribs; solid as far as [solidUm]; the ribs beyond joined at their near ends too where [joined].
     */
    private class Band(val purge: Int, val lines: Int, val pitch: Double, val solidUm: Long) { var bridgeFrom = lines; var joined = true }

    /** The tower's layers ([plan]). */
    inner class Plan internal constructor(private val needs: List<List<Double>>?) {
        private val columns: List<Array<Band?>> = (0 until (if (top < 0) 0 else bands)).map(::column)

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
                    // the wall this change lays (compact: the first change on a layer) counts toward its purge
                    val need = (needs?.get(i)?.get(k) ?: purgeMm3) - (if (compact && k == 0) wallMm3(i) else 0.0)
                    linesFor(Math.max(0.0, need), h, w)
                }
                var lines = n; var pitch = sp.toDouble()
                /** At least as far as [um]: whole lines a spacing apart, or where the last would pass the band's far edge, one fewer spread over the band. */
                fun solid(um: Double) {
                    lines = maxOf(n, Math.ceil(um / sp - 1e-6).toInt())
                    if (lines * sp > bandUm) { lines = maxOf(n, 1, (bandUm / sp).toInt()); pitch = bandUm.toDouble() / lines }
                }
                // the first layer solid all over (the tower's hold on the bed); above it, as far as this purge and the next reach
                solid(if (i == 0) bandUm.toDouble() else maxOf((n * sp).toDouble(), next))
                // a strip left beyond it too short for a rib (one shorter than it is wide is a dab): solid too
                if (lines > 0 && bandUm - lines * pitch < 2 * w) solid(bandUm.toDouble())
                out[i] = Band(n, lines, pitch, Math.round(lines * pitch))
                next = n * pitch
            }
            var below: Band? = null
            for (i in 0..top) {
                val b = out[i] ?: continue
                below?.let { u ->
                    b.bridgeFrom = (0 until b.lines).firstOrNull { (it + 1) * b.pitch > u.solidUm + 1 } ?: b.lines
                    b.joined = b.solidUm + lineUm <= u.solidUm || b.solidUm == u.solidUm && u.joined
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
                val y0 = yUm + lineUm + k * bandUm
                val pts = LongArray(4 * (to - from))
                for (j in 0 until to - from) {
                    val y = y0 + Math.round(((if (down) to - 1 - j else from + j) + 0.5) * b.pitch)
                    val right = (j % 2 == 0) != fromRight                       // laid from left to right
                    pts[4 * j] = if (right) x0 else x1; pts[4 * j + 1] = y; pts[4 * j + 2] = if (right) x1 else x0; pts[4 * j + 3] = y
                }
                return ToolPath(feature, pts, false, w, bandH[i][k])
            }
            /** Column [k]'s ribs beyond its solid: one path back and forth, or pairs joined at the far edge alone. */
            fun ribs(k: Int, b: Band): List<ToolPath> {
                val near = yUm + lineUm + k * bandUm + b.solidUm + half; val far = yUm + lineUm + (k + 1) * bandUm - half
                if (far <= near) return emptyList()
                val inside = x1 - x0
                val count = maxOf(1L, Math.ceil(inside.toDouble() / sparseSpacingUm).toLong()).toInt()
                fun x(j: Int) = x0 + Math.round((j + 0.5) * inside / count)
                return (0 until count).chunked(if (b.joined) count else 2).map { js ->
                    ToolPath(Feature.TOWER, js.flatMap { j -> if (j % 2 == 0) listOf(x(j), near, x(j), far) else listOf(x(j), far, x(j), near) }.toLongArray(), false, w, bandH[i][k]) }
            }
            /** What column [k] gets on plastic beside its purge: the rest of its solid, and its ribs. */
            fun held(k: Int, b: Band): List<ToolPath> = listOfNotNull(lines(k, b, b.purge, maxOf(b.purge, b.bridgeFrom), Feature.TOWER)) + ribs(k, b)
            /** Its solid over ribs, as bridges: laid after everything else of the change. */
            fun bridges(k: Int, b: Band): List<ToolPath> = listOfNotNull(lines(k, b, maxOf(b.purge, b.bridgeFrom), b.lines, Feature.TOWER_BRIDGE))
            // the wall a change lays (compact: the first on a layer) is laid after all of the change's that lies on plastic: a nozzle
            // just back from the dock lays its first, uneven plastic inside the tower, not on its edge (every change starting the wall at
            // one corner would pile a blob there each time). And before its bridges: it is part of the purge, which ends before them
            val wallInPurge = compact && changes > 0
            val purges = (0 until changes).map { k ->
                val b = columns[k][i]!!
                // where the change starts: one of its purge's four corners, turning layer by layer and change by change, so the
                // first plastic of a nozzle back from the dock does not land on one spot every time
                val turn = (i + k) % 4
                listOfNotNull(lines(k, b, 0, b.purge, Feature.TOWER, down = turn >= 2, fromRight = turn % 2 == 1)) + held(k, b) +
                    (if (wallInPurge && k == 0) listOfNotNull(wall) else emptyList()) + bridges(k, b)
            }
            val idle = (changes until bands).flatMap { k -> columns[k][i]?.let { held(k, it) + bridges(k, it) }.orEmpty() }
            // the brim, on the first layer before anything of the tower, innermost first
            val brim = if (i == 0) brimLoops.map { ToolPath(Feature.BRIM, it.xy, true, brimLineUm, hs[0]) } else emptyList()
            return Layer(brim + (if (wallInPurge) emptyList() else listOfNotNull(wall)) + idle, purges)
        }
    }
}
