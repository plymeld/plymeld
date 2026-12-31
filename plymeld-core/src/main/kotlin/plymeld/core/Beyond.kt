package plymeld.core

import plymeld.geom.Booleans
import plymeld.geom.Offset
import plymeld.geom.Polygon
import plymeld.geom.Polygons
import plymeld.model.SliceSettings

/**
 * What the model lays outside its layers' outlines, where support lies near it: the generator keeps support's gaps from the
 * model as laid ([Supports.Clearance], [Supports.Params.beyond]), not from its outlines alone.
 *
 *  - A line in a place narrower than itself: a fin or an edge thinner than the narrowest line is laid as one line of that
 *    width (Walls' center lines), its bead reaching past the outline on both sides.
 *  - A wave overhang's beads: laid in the air with nothing to squash them against, each as thick as it is wide
 *    ([waveThickUm]), so on thin layers they hang down past the layers under their own.
 */
object Beyond {
    /** The narrowest strip (µm, twice this) read as laid outside an outline: less is the beads' round joins as polygons. A geometric tolerance. */
    private const val SLIVER_UM = 5L
    /** How far (µm) support may come under a gap before it is laid again: the offsets' rounding, a geometric tolerance. */
    private const val NEAR_UM = 10L

    /** How thick (µm) a wave overhang's bead is: round, its section plan.technique.wave_overhang.line.area. */
    fun waveThickUm(s: SliceSettings): Long = Math.round(2000 * Math.sqrt(s.waveLineAreaMm2 / Math.PI))

    /** What [walls]' lines lay outside [outline] on one layer, of those within one of [boxes] (x0, y0, x1, y1; null: all). */
    private fun thin(outline: List<Polygon>, walls: List<LayerWalls>, boxes: List<LongArray>?): List<Polygon> {
        val beads = ArrayList<Polygon>()
        for (w in walls) for (c in w.center) Walls.eachBead(c.xy.size / 2, false, SLIVER_UM, { c.xy[2 * it] }, { c.xy[2 * it + 1] }, { (c.widths[it] + c.widths[it + 1]) / 4 },
            { x0, y0, x1, y1, r -> if (boxes == null || boxes.any { b -> maxOf(x0, x1) + r >= b[0] && minOf(x0, x1) - r <= b[2] && maxOf(y0, y1) + r >= b[1] && minOf(y0, y1) - r <= b[3] }) 2 else 0 }) { if (it != null) beads += it }
        if (beads.isEmpty()) return beads
        val out = Booleans.difference(Booleans.unionPositive(beads), outline)
        // (the beads' joints smoothed: their raggedness, another on each layer, would add up in the body going down past them)
        return if (out.isEmpty()) out else Booleans.unionPositive(Offset.offset(Offset.offset(out, -SLIVER_UM, Offset.Join.ROUND), SLIVER_UM, Offset.Join.ROUND)
            .map { it.douglasPeucker(SLIVER_UM) }.filter { it.size >= 3 && it.signedArea2() != 0L })
    }

    /**
     * What the support [gen], made with [Supports.Params.beyond] of [p], must be made again to keep its gaps from: that and all
     * else the model lays outside its outlines, where something of it not known yet lies nearer to [gen] than a gap; null:
     * nothing does. Only the lines beside the support are looked at until one is too near; then all are taken, so that each
     * further turn has only waves to add, no more than there are faces, and the turns end. [walls]: every
     * part's walls, each layer by layer (empty: not known, their lines not read); [waves]: by layer, the area the
     * beads of its wave overhangs cover, given what [gen] holds up.
     */
    fun near(gen: Supports.Generated, printed: List<List<Polygon>>, tops: LongArray, p: Supports.Params, waveThickUm: () -> Long, walls: List<List<LayerWalls>>,
             waves: (Int) -> List<Polygon>): Map<Int, List<Polygon>>? {
        val n = printed.size
        // (to the edges of the beads: an interface's area is where its lines' middles run, half a line inside them)
        val laid = Parallel.map(n) { j -> val s = gen.layers[j]; val middles = s.walls + s.base + s.interfaceTop + s.interfaceBottom
            if (middles.isEmpty()) middles else Offset.offset(Booleans.unionPositive(middles), (if (j == 0) p.firstLineWidthUm else p.lineWidthUm) / 2, Offset.Join.ROUND) }
        if (laid.all { it.isEmpty() }) return null
        val boxes = laid.map { ps -> ps.filter { it.isCcw() }.map { val b = it.bounds(); val r = p.xyGapUm; longArrayOf(b[0] - r, b[1] - r, b[2] + r, b[3] + r) } }
        /** The layers whose support must keep off what is laid on layer [m]: over it, beside it, and under it. */
        fun around(m: Int): IntRange {
            var hi = m; while (hi + 1 < n && Supports.roofUnder(tops, hi + 1, p.bottomGapUm) < m) hi++
            return Supports.roofUnder(tops, m, p.topGapUm) + 1..hi
        }
        val waved = List(n) { i -> if (i == 0) emptyList() else waves(i) }
        fun touches(a: LongArray, b: LongArray) = a[0] <= b[2] && b[0] <= a[2] && a[1] <= b[3] && b[1] <= a[3]
        /** By layer, what the model lays outside its outlines, near the support alone ([all] false), and not known yet. */
        fun fresh(all: Boolean): List<List<Polygon>> {
            fun near(m: Int) = if (all) null else around(m).flatMap { boxes[it] }
            val found = Parallel.map(n) { m ->
                val here = near(m)
                if (here?.isEmpty() == true || walls.isEmpty()) emptyList() else thin(printed[m], walls.map { it[m] }, here)
            }.map { ArrayList(it) }
            for (i in maxOf(1, laid.indexOfFirst { it.isNotEmpty() }) until n) {
                val area = waved[i]
                if (area.isEmpty()) continue
                // on its own layer, and on those under it that its beads hang into
                val thick = waveThickUm()
                var j = i + 1
                while (j > 0 && (j > i || tops[j - 1] > tops[i] - thick)) { j--; val here = near(j)
                    found[j].addAll(Polygons.group(area).filter { (o, _) -> val b = o.bounds(); here == null || here.any { touches(it, b) } }.flatMap { (o, hs) -> listOf(o) + hs }) }
            }
            return Parallel.map(n) { m -> if (found[m].isEmpty()) emptyList() else {
                val laidThere = Booleans.unionPositive(found[m])
                p.beyond[m]?.let { k -> Booleans.difference(laidThere, Offset.offset(k, NEAR_UM)) } ?: laidThere } }
        }
        val some = fresh(all = false)
        val tooNear = (0 until n).any { m -> some[m].isNotEmpty() && around(m).any { j -> laid[j].isNotEmpty() &&
            Booleans.intersection(laid[j], if (j == m) Offset.offset(some[m], p.xyGapUm - NEAR_UM) else Offset.offset(some[m], -SLIVER_UM)).isNotEmpty() } }
        if (!tooNear) return null
        val more = fresh(all = true)
        if (more.all { it.isEmpty() }) return null
        return (0 until n).filter { more[it].isNotEmpty() || p.beyond[it] != null }.associateWith { m -> Booleans.unionPositive(more[m] + p.beyond[m].orEmpty()) }
    }
}
