package plymeld.core

import plymeld.geom.Offset
import plymeld.geom.Polygon

/**
 * A brim's loops, an object's and the purge tower's: laid against the first layer as it is laid, its outline drawn in by
 * hardware.plate.first_layer.squish, not against the model's, and spaced as any two first-layer lines beside one another are,
 * walls and solid alike ([Walls.spacing]), so the loops fuse with one another and, with no gap asked for, with the wall they go round.
 *
 * A loop's two ends are where it holds its neighbors least, and a brim is pulled up hardest at the outline's corners. So the
 * loops' starts are spread evenly round the perimeter, each loop's on from the last one's by an equal share of it, and none lies at a corner: in a row at one place
 * they would be a line to tear along.
 */
object Brim {
    /**
     * How far outside the laid outline the first loop's middle lies, for lines [widthUm] wide and [hUm] high: with no [gapUm], a bead spacing
     * from the first wall's middle, which is half a line inside it; else the gap between the outline and the loop's edge.
     */
    fun firstUm(gapUm: Long, widthUm: Long, hUm: Long): Long = if (gapUm > 0) gapUm + widthUm / 2 else Walls.spacing(widthUm, hUm) - widthUm / 2

    /**
     * The loops round [laid], holes left out: the first's middle [firstUm] outside it, the last's edge no further out than [reachUm]; innermost first; each from
     * its own start ([starts]). [cornerDeg]: the least turn of the outline that is a corner (plan.technique.corner_seam.corner_angle); null: none is.
     */
    fun loops(laid: List<Polygon>, firstUm: Long, reachUm: Long, widthUm: Long, hUm: Long, cornerDeg: Double?): List<Polygon> {
        val outers = laid.filter { it.isCcw() }
        val rings = ArrayList<Pair<Long, List<Polygon>>>()
        var d = firstUm
        while (d <= reachUm - widthUm / 2) { rings += d to Offset.offset(outers, d, Offset.Join.ROUND).filter { it.isCcw() }; d += Walls.spacing(widthUm, hUm) }
        return starts(outers, rings, widthUm, cornerDeg)
    }

    /** The places of [p]'s turns of [cornerDeg] or more, over two line widths as a seam's corner is read ([Seams.turns]). */
    private fun corners(p: Polygon, widthUm: Long, cornerDeg: Double?): List<DoubleArray> = if (cornerDeg == null || p.size < 3) emptyList() else
        Seams.turns(p, 2.0 * widthUm).let { t -> t.indices.filter { Math.abs(t[it]) >= cornerDeg }.map { doubleArrayOf(p.x(it).toDouble(), p.y(it).toDouble()) } }

    /**
     * Every ring's loops ([rings]: how far outside [outers] each lies, and its loops), each from its start. Of a loop, what lies round a corner of the outline, or
     * within a line's width of there or of a corner of its own, is left out, unless the starts would then lie nearer one another than a line is wide; the rest is counted from the same side on every loop, and the start of the k-th of n rings lies (k + 1/2) / n of it along.
     * Where loops join or part from one ring to the next and that would bring a start nearer than half a share to one of the ring before, it is moved on by half shares.
     */
    private fun starts(outers: List<Polygon>, rings: List<Pair<Long, List<Polygon>>>, widthUm: Long, cornerDeg: Double?): List<Polygon> {
        if (rings.isEmpty()) return emptyList()
        val at = outers.flatMap { corners(it, widthUm, cornerDeg) }
        val from = outers[0].let { doubleArrayOf(it.x(0).toDouble(), it.y(0).toDouble()) }
        val out = ArrayList<Polygon>(); var before = emptyList<DoubleArray>()
        for ((k, ring) in rings.withIndex()) {
            val (d, loops) = ring
            val reach = Math.hypot(d.toDouble(), widthUm.toDouble()) + 1              // a corner this near: the loop here goes round it, or runs within a line's width past it
            val here = ArrayList<DoubleArray>()
            for (p in loops) {
                val own = corners(p, widthUm, cornerDeg)
                // the loop in pieces of half a line's width or less: where each starts, its edge, and whether a start may lie there
                class Piece(val edge: Int, val x: Double, val y: Double, val dx: Double, val dy: Double, val free: Boolean) { val len = Math.hypot(dx, dy) }
                val all = ArrayList<Piece>()
                for (e in 0 until p.size) {
                    val x0 = p.x(e).toDouble(); val y0 = p.y(e).toDouble(); val x1 = p.x((e + 1) % p.size).toDouble(); val y1 = p.y((e + 1) % p.size).toDouble()
                    val n = Math.max(1, Math.ceil(Math.hypot(x1 - x0, y1 - y0) / (widthUm / 2.0)).toInt())
                    for (j in 0 until n) {
                        val x = x0 + (x1 - x0) * j / n; val y = y0 + (y1 - y0) * j / n; val dx = (x1 - x0) / n; val dy = (y1 - y0) / n
                        fun near(c: DoubleArray, r: Double) = minOf(Math.hypot(x - c[0], y - c[1]), Math.hypot(x + dx - c[0], y + dy - c[1])) <= r
                        all += Piece(e, x, y, dx, dy, at.none { near(it, reach) } && own.none { near(it, widthUm.toDouble()) })
                    }
                }
                // round an outline so small that the starts would lie nearer one another than a line is wide, anywhere
                val room = all.filter { it.free }.sumOf { it.len } >= rings.size * widthUm
                fun free(q: Piece) = q.free || !room
                val first = all.indices.minBy { Math.hypot(all[it].x - from[0], all[it].y - from[1]) }
                val length = all.filter(::free).sumOf { it.len }; val share = length / rings.size
                /** The piece and how far along it, [um] of the free length from [first]. */
                fun place(um: Double): Pair<Piece, Double> {
                    var left = um % length; var last = all.first(::free)
                    for (j in all.indices) { val q = all[(first + j) % all.size]; if (!free(q)) continue; if (left <= q.len) return q to left / q.len; left -= q.len; last = q }
                    return last to 1.0
                }
                fun xy(a: Pair<Piece, Double>) = doubleArrayOf(a.first.x + a.first.dx * a.second, a.first.y + a.first.dy * a.second)
                fun apart(a: DoubleArray) = before.minOfOrNull { Math.hypot(a[0] - it[0], a[1] - it[1]) } ?: Double.MAX_VALUE
                val tries = (0 until 2 * rings.size).map { place((k + 0.5) * share + it * share / 2) }
                val start = tries.firstOrNull { apart(xy(it)) >= Math.hypot(share / 2, (d - rings[maxOf(0, k - 1)].first).toDouble()) } ?: tries.maxBy { apart(xy(it)) }
                val s = xy(start).let { longArrayOf(Math.round(it[0]), Math.round(it[1])) }
                here += doubleArrayOf(s[0].toDouble(), s[1].toDouble())
                // from there round, the point itself a vertex once
                val pts = ArrayList<Long>(); pts += s[0]; pts += s[1]
                for (j in 1..p.size) { val v = (start.first.edge + j) % p.size; if (p.x(v) != s[0] || p.y(v) != s[1]) { pts += p.x(v); pts += p.y(v) } }
                out += Polygon(pts.toLongArray())
            }
            before = here
        }
        return out
    }
}
