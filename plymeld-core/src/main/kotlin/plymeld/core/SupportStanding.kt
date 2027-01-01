package plymeld.core

import plymeld.geom.Booleans
import plymeld.geom.Offset
import plymeld.geom.Polygon
import plymeld.geom.Polygons

/**
 * Whether generated support stands and holds, read on its areas, layer by layer from the bed up. Support is plastic like
 * any other: what a layer of it lays must rest on something laid on the layer below, within the filament's overhang step,
 * as a layer of the model must; and the interface under a face chosen for support must stand, or it holds nothing up.
 *
 *  - Laid: what a layer of support lays ([laid]): its loops grown by half a line, its body (the lines' area), and its
 *    top and bottom interface.
 *  - Held: on the first layer, everything laid (it is on the bed). On layer j, what is laid within the overhang step of what
 *    is held on layer j - 1 (support read bottom up: a piece resting on support that stands on nothing stands on
 *    nothing), or within the side gap and the step of the model's outline on the layer below (with a bottom gap, on the
 *    layers down to the one the gap leaves support standing on).
 *  - A bridge: a piece of laid area left unheld that touches held area in two places, as far apart, measured along the
 *    line between them, as the piece is long that way, and no longer than the body's spacing, counts as held: it spans
 *    the gap between two things that hold it, as an interface line spans the body's lines.
 *
 * Read on areas, the bridge rule under-reads: an unheld piece is judged whole, so a lace of interface over many tips,
 * each line of which crosses a tip within the spacing, reads as one piece longer than the spacing and unheld; a piece
 * held all round (a hole in held area) touches it in one place and reads unheld. It over-reads where the body's area
 * stands for its lines: the body counts as laid over its whole area, not only where its lines run. The pre-print check
 * reads the g-code's lines instead (plymeld.core.check.SupportStandingCheck).
 *
 * [holding]: per face chosen for support (Supports.Faces), the share of its footprint with held interface under it (read
 * less the side gap of the model, where support is kept off by rule, when the outlines are given).
 *
 * A reference for the generator (Supports), so it shares none of its rules with it: what is laid, the bridge rule, and the
 * zone kept clear of the model are read here from the settings alone, and the generator has its own of each. Where the two
 * disagree, one of them is wrong, and a test that reads one by the other shows it.
 */
object SupportStanding {
    /**
     * [stepUm]: how far a layer may step out beyond the one below and hold (the filament's plymeld.model.Overhang.stepMm);
     * [sideGapUm]: the gap kept between support and the model's side (plan.support.gap.side); [lineWidthUm]: the support's
     * line width (plan.support.line.width); [spacingUm]: the body's line spacing (plan.support.spacing), the longest
     * piece read as a bridge; [bottomGapUm]: the gap kept between support and the model's top it stands on
     * (Supports.Gap.bottom, its keptUm; 0: support stands on the model's layer right below it).
     */
    class Params(val stepUm: Long, val sideGapUm: Long, val lineWidthUm: Long, val spacingUm: Long, val bottomGapUm: Long = 0)

    /** One layer's reading: what it [laid], the part of it [held], and the rest, [unheld]. */
    class Layer(val laid: List<Polygon>, val held: List<Polygon>, val unheld: List<Polygon>) {
        val laidMm2: Double get() = areaMm2(laid)
        val unheldMm2: Double get() = areaMm2(unheld)
    }

    /**
     * How close (µm) held area must lie to an unheld piece to touch it ([bridged]): within the integer grid's rounding of
     * the Booleans that split them, a geometric tolerance, not a print value. plymeld's choice.
     */
    private const val CONTACT_UM = 10L
    /** Chord tolerance (µm) of the step's round offset: the offset's own default, a geometric tolerance. */
    private const val ARC_TOL_UM = 5L

    /** What layer support [ls] lays, lines [lineWidthUm] wide: its loops grown by half a line, its body, its interfaces. */
    fun laid(ls: LayerSupport, lineWidthUm: Long): List<Polygon> {
        val loops = if (ls.walls.isEmpty()) emptyList() else Offset.offset(ls.walls, lineWidthUm / 2, Offset.Join.ROUND)
        val all = loops + ls.base + ls.interfaceTop + ls.interfaceBottom
        return if (all.isEmpty()) all else Booleans.unionPositive(all)
    }

    /**
     * [support] (one per layer, as [outlines], the model's outline on each layer, and [layerTopsUm], each layer's top
     * from the object's bottom) read layer by layer from the bed up.
     */
    fun read(support: List<LayerSupport>, outlines: List<List<Polygon>>, layerTopsUm: LongArray, p: Params): List<Layer> {
        val n = support.size
        require(outlines.size == n && layerTopsUm.size == n) { "${support.size} layers of support, ${outlines.size} of outline, ${layerTopsUm.size} layer tops" }
        val out = ArrayList<Layer>(n)
        var heldBelow: List<Polygon> = emptyList()
        for (j in 0 until n) {
            val laid = laid(support[j], p.lineWidthUm)
            if (laid.isEmpty()) { out.add(Layer(laid, laid, laid)); heldBelow = laid; continue }
            if (j == 0) { out.add(Layer(laid, laid, emptyList())); heldBelow = laid; continue }
            val reach = ArrayList<Polygon>()
            if (heldBelow.isNotEmpty()) reach.addAll(Offset.offset(heldBelow, p.stepUm, Offset.Join.ROUND, arcTolerance = ARC_TOL_UM))
            val model = modelUnder(outlines, layerTopsUm, j, p.bottomGapUm)
            if (model.isNotEmpty()) reach.addAll(Offset.offset(model, p.sideGapUm + p.stepUm, Offset.Join.ROUND, arcTolerance = ARC_TOL_UM))
            var held = if (reach.isEmpty()) emptyList() else Booleans.intersection(laid, Booleans.unionPositive(reach))
            var unheld = if (held.isEmpty()) laid else Booleans.difference(laid, held)
            if (unheld.isNotEmpty() && held.isNotEmpty()) {
                val spans = bridged(unheld, held, p.spacingUm)
                if (spans.isNotEmpty()) { held = Booleans.unionPositive(held + spans); unheld = Booleans.difference(laid, held) }
            }
            out.add(Layer(laid, held, unheld))
            heldBelow = held
        }
        return out
    }

    /**
     * The model under layer [j]'s support: the outline of the layer below, and with a bottom gap the outlines of the
     * layers below that down to the first whose top lies at least the gap under layer j's bottom (what support over the
     * gap stands on), together.
     */
    private fun modelUnder(outlines: List<List<Polygon>>, tops: LongArray, j: Int, gapUm: Long): List<Polygon> {
        val bottom = tops[j - 1]
        val acc = ArrayList<Polygon>()
        var k = j - 1
        while (k >= 0) {
            acc.addAll(outlines[k])
            if (bottom - tops[k] >= gapUm) break
            k--
        }
        return if (acc.isEmpty()) acc else Booleans.unionPositive(acc)
    }

    /**
     * The pieces of [unheld] that bridge between two places of [held] ([read]'s bridge rule): each piece touching held
     * area (within [CONTACT_UM]) in two places whose nearest points lie at least as far apart as the piece reaches along
     * the line through them, and no further than [spanUm].
     */
    internal fun bridged(unheld: List<Polygon>, held: List<Polygon>, spanUm: Long): List<Polygon> {
        val out = ArrayList<Polygon>()
        for ((o, hs) in Polygons.group(unheld)) {
            val piece = listOf(o) + hs
            val near = Booleans.intersection(held, Offset.offset(piece, CONTACT_UM))
            val contacts = Polygons.group(near).map { (co, chs) -> listOf(co) + chs }
            if (contacts.size < 2) continue
            var spans = false
            loop@ for (a in contacts.indices) for (b in a + 1 until contacts.size) {
                val q = nearest(contacts[a], contacts[b])
                val d = Math.hypot(q[2] - q[0], q[3] - q[1])
                if (d <= 0.0 || d > spanUm + 2 * CONTACT_UM) continue
                val ux = (q[2] - q[0]) / d; val uy = (q[3] - q[1]) / d
                var lo = Double.MAX_VALUE; var hi = -Double.MAX_VALUE
                for (pg in piece) for (i in 0 until pg.size) { val t = pg.x(i) * ux + pg.y(i) * uy; lo = minOf(lo, t); hi = maxOf(hi, t) }
                val length = hi - lo
                if (length <= spanUm && d >= length - 2 * CONTACT_UM) { spans = true; break@loop }
            }
            if (spans) out.addAll(piece)
        }
        return out
    }

    /** The nearest points of two polygon sets' boundaries: ax, ay, bx, by (µm). */
    private fun nearest(a: List<Polygon>, b: List<Polygon>): DoubleArray {
        var best = Double.MAX_VALUE; val r = DoubleArray(4)
        fun from(s: List<Polygon>, t: List<Polygon>, swap: Boolean) {
            for (p in s) for (i in 0 until p.size) {
                val px = p.x(i).toDouble(); val py = p.y(i).toDouble()
                for (q in t) for (k in 0 until q.size) {
                    val ax = q.x(k).toDouble(); val ay = q.y(k).toDouble()
                    val bx = q.x((k + 1) % q.size).toDouble(); val by = q.y((k + 1) % q.size).toDouble()
                    val dx = bx - ax; val dy = by - ay; val l2 = dx * dx + dy * dy
                    val u = if (l2 == 0.0) 0.0 else (((px - ax) * dx + (py - ay) * dy) / l2).coerceIn(0.0, 1.0)
                    val cx = ax + u * dx; val cy = ay + u * dy
                    val d = Math.hypot(px - cx, py - cy)
                    if (d < best) {
                        best = d
                        if (swap) { r[0] = cx; r[1] = cy; r[2] = px; r[3] = py } else { r[0] = px; r[1] = py; r[2] = cx; r[3] = cy }
                    }
                }
            }
        }
        from(a, b, false); from(b, a, true)
        return r
    }

    /** The share of [support]'s top interface area that [reading] (its [read]) finds unheld; 0 where none is laid. */
    fun interfaceUnheldShare(support: List<LayerSupport>, reading: List<Layer>): Double {
        var all = 0.0; var unheld = 0.0
        for (j in support.indices) {
            val top = support[j].interfaceTop
            if (top.isEmpty()) continue
            all += areaMm2(top)
            if (reading[j].unheld.isNotEmpty()) unheld += areaMm2(Booleans.intersection(top, reading[j].unheld))
        }
        return if (all == 0.0) 0.0 else unheld / all
    }

    /**
     * How much of each face is held: for each face of [faces] (by its id, Supports.Faces.find), the share of its footprint
     * (its overhang pieces, every layer's) with held top interface under it at the top gap: under a piece of layer k's
     * overhang, on layer [roofUnder] (k), the highest the top gap leaves it (-1: none), the beads of the part of [support]'s
     * top interface [reading] finds held: its lines' middles run to its area's edge, so its beads lie half of [lineWidthUm]
     * past it. With the model's [outlines] given, the footprint is read less the model on that layer grown by [sideGapUm]
     * (plan.support.gap.side), where support is kept off by rule: the first strip of an underside rising from a wall lies
     * within the side gap of the wall under it, and no support may be laid there (without the outlines, that strip reads
     * unheld). Null: nothing of the face's footprint is left to read, so nothing is said of how much of it is held.
     */
    fun holding(faces: Supports.Faces, layers: Int, support: List<LayerSupport>, reading: List<Layer>, lineWidthUm: Long, roofUnder: (Int) -> Int,
                outlines: List<List<Polygon>>? = null, sideGapUm: Long = 0): Map<Int, Double?> {
        val area = HashMap<Int, Double>(); val held = HashMap<Int, Double>()
        for (k in 0 until layers) for ((i, piece) in faces.pieces(k).withIndex()) {
            val face = faces.find(faces.id(k, i))
            val t = roofUnder(k)
            val pc = if (outlines == null || t < 0 || outlines[t].isEmpty()) piece else Booleans.difference(piece, Offset.offset(outlines[t], sideGapUm))
            area.merge(face, if (pc.isEmpty()) 0.0 else areaMm2(pc), Double::plus)
            val roof = if (t < 0 || pc.isEmpty() || support[t].interfaceTop.isEmpty() || reading[t].held.isEmpty()) emptyList()
                else Booleans.intersection(support[t].interfaceTop, reading[t].held)
            held.merge(face, if (roof.isEmpty()) 0.0 else areaMm2(Booleans.intersection(pc, Offset.offset(roof, lineWidthUm / 2, Offset.Join.ROUND))), Double::plus)
        }
        return area.keys.sorted().associateWith { f -> val a = area.getValue(f); if (a <= 0.0) null else held.getValue(f) / a }
    }

    private fun areaMm2(set: List<Polygon>) = set.sumOf { it.signedAreaMm2() }
}
