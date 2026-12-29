package plymeld.core

import plymeld.geom.Booleans
import plymeld.geom.Hatch
import plymeld.geom.Offset
import plymeld.geom.Polygon
import plymeld.geom.Polygons

/**
 * A wave overhang's cover: the fill of the layer right over its beads. The beads are a sheet one layer thick, held at the
 * edge it was grown from and nowhere else, so the first lines over it are laid as over an unsupported sheet, not as the solid
 * infill or top surface they would otherwise be: straight lines across the fronts, each from what is supported out toward the
 * free edge, one beside the last, at the technique's own speed and acceleration (plan.technique.wave_overhang.cover.speed,
 * .acceleration), and before the walls of its island ([Planner]).
 *
 * **Direction**, per connected piece: at right angles to the fronts under it, their directions averaged by length (a front's
 * direction has no sense, so each counts by twice its angle). A line that starts on nothing at either end (beside a post the
 * waves grow all round, or round a corner from the edge they grow from) is not laid in that direction: what those lines would
 * have filled is taken as pieces of their own, each by its own fronts, held by the cover already laid beside it as well as by
 * what is supported. Fronts with no main direction (all round a post) take the direction a bridge hanging off one side is
 * laid in ([Bridges.bestAngle]).
 */
object WaveCover {
    /** How many times a piece whose lines start on nothing is taken again by its own fronts' direction; what is left is laid as it comes. */
    private const val MAX_TURNS = 6
    /** The least share of the fronts' length that must agree on a direction for it to be one; under it they run all round. */
    private const val NO_DIRECTION = 0.01
    /** The widest gap the kernel's grid may leave between two fills of one layer that share an edge (µm). */
    private const val HAIRLINE_UM = 5L

    /**
     * The part of [fills] (a layer's solid, sparse, and top areas) over [covered], what a wave overhang covers on the layer
     * below, and [reachUm] on from it over what is supported, for the lines to start on. Slivers narrower than [sliverUm] over
     * the beads are not covered: the walls lie over the beads there.
     */
    fun area(fills: List<Polygon>, covered: List<Polygon>, reachUm: Long, sliverUm: Long): List<Polygon> {
        if (fills.isEmpty() || covered.isEmpty()) return emptyList()
        // fills side by side are one piece: closed over the grid's hairlines between them
        val whole = Offset.offset(Offset.offset(fills, HAIRLINE_UM), -HAIRLINE_UM)
        val over = opened(Booleans.intersection(whole, covered), sliverUm)
        return if (over.isEmpty()) over else Booleans.intersection(Offset.offset(over, reachUm), whole)
    }

    private fun opened(p: List<Polygon>, widthUm: Long): List<Polygon> =
        if (p.isEmpty()) p else Offset.offset(p, -widthUm / 2).let { if (it.isEmpty()) it else Offset.offset(it, widthUm / 2) }

    /** A layer's cover: its [lines] in the order to lay them, each from its supported end, and the [area] they fill. */
    class Laid(val lines: List<LongArray>, val area: List<Polygon>)

    /**
     * The cover's lines over [region] ([area]): [beads] and [covered]
     * the waves' under it, [supported] what else the layer below holds up. A line's center keeps [insetUm] inside the region's
     * edge; lines [spacingUm] apart, [widthUm] wide, none shorter than [leastUm]. A line that lies on what is supported all
     * along (beside the sheet, where [region] reaches round its corner) covers nothing: it is left out, and its ground is not
     * the cover's.
     */
    fun lines(region: List<Polygon>, beads: List<WaveFronts.Bead>, covered: List<Polygon>, supported: List<Polygon>,
              insetUm: Long, spacingUm: Long, widthUm: Long, leastUm: Long): Laid {
        val out = ArrayList<LongArray>()
        val beside = ArrayList<Polygon>()
        val sheet = Polygons.group(covered)
        fun on(groups: List<Pair<Polygon, List<Polygon>>>, x: Long, y: Long) = groups.any { (o, hs) -> Polygons.contains(o, x, y) && hs.none { Polygons.contains(it, x, y) } }

        /** Whether [l] crosses the sheet anywhere, looked at every line width. */
        fun covers(l: LongArray): Boolean {
            val n = Math.ceil(Math.hypot((l[2] - l[0]).toDouble(), (l[3] - l[1]).toDouble()) / widthUm).toInt().coerceAtLeast(2)
            return (0..n).any { k -> on(sheet, l[0] + (l[2] - l[0]) * k / n, l[1] + (l[3] - l[1]) * k / n) }
        }

        fun lay(piece: List<Polygon>, room: List<Polygon>, laid: List<Polygon>, turn: Int) {
            val angle = across(piece, beads) ?: Bridges.bestAngle(piece, supported, spacingUm, widthUm, outward = true)
            val (segs, lineOf) = Hatch.indexed(room, angle, spacingUm).let { (sg, ix) -> Hatch.throughGrazes(sg, ix, room, widthUm) }
            if (lineOf.isEmpty()) return
            val held = Polygons.group(laid)
            fun starts(x: Long, y: Long) = !on(sheet, x, y) || (held.isNotEmpty() && on(held, x, y))
            // each line from its held end; one held at neither is left for the next turn
            val kept = ArrayList<Line>(); val left = ArrayList<Line>()
            for (k in lineOf.indices) {
                val l = LongArray(4) { segs[4 * k + it] }
                if (!covers(l)) { beside += Line(l, lineOf[k], true).strip(spacingUm, insetUm); continue }
                val a = starts(l[0], l[1]); val b = starts(l[2], l[3])
                if (a || b) kept += Line(if (a) l else longArrayOf(l[2], l[3], l[0], l[1]), lineOf[k], a) else left += Line(l, lineOf[k], true)
            }
            if (kept.isEmpty() && left.isEmpty()) return
            if (kept.isEmpty() || turn >= MAX_TURNS) { kept += left; left.clear() }
            for (block in blocks(kept, angle)) for (l in block) if (l.lengthUm >= leastUm) out += l.xy
            if (left.isEmpty()) return
            val done = Booleans.unionPositive(kept.map { it.strip(spacingUm) })
            val rest = opened(Booleans.difference(Booleans.intersection(room, Booleans.unionPositive(left.map { it.strip(spacingUm) })), Offset.offset(done, insetUm)), widthUm / 2)
            // held: the cover laid, as far out as a line's end keeps from it
            val now = laid + Offset.offset(done, insetUm + widthUm / 2)
            for ((o, hs) in Polygons.group(rest)) lay(listOf(o) + hs, listOf(o) + hs, now, turn + 1)
        }

        // the pieces from left to right, then front to back, whatever order the outlines came in
        for ((o, hs) in Polygons.group(region).sortedWith(compareBy({ it.first.bounds()[0] }, { it.first.bounds()[1] }))) {
            val piece = listOf(o) + hs
            val room = Offset.offset(piece, -insetUm)
            if (room.isNotEmpty()) lay(piece, room, emptyList(), 0)
        }
        // what the lines left out would have filled, wide enough for a line
        val back = if (beside.isEmpty()) emptyList() else opened(Booleans.intersection(region, Booleans.unionPositive(beside)), widthUm / 2)
        return Laid(out, if (back.isEmpty()) region else Booleans.difference(region, back))
    }

    /** The direction (degrees, 0 to 179, whole) across the fronts of [beads] over [piece]; null where they have no main direction, or none lies there. */
    fun across(piece: List<Polygon>, beads: List<WaveFronts.Bead>): Double? {
        val box = piece[0].bounds()
        var cos = 0.0; var sin = 0.0; var total = 0.0
        for (b in beads) {
            val n = b.xy.size / 2
            for (k in 0 until (if (b.closed) n else n - 1)) {
                val j = (k + 1) % n
                val mx = (b.xy[2 * k] + b.xy[2 * j]) / 2; val my = (b.xy[2 * k + 1] + b.xy[2 * j + 1]) / 2
                if (mx < box[0] || mx > box[2] || my < box[1] || my > box[3]) continue
                if (!Polygons.contains(piece[0], mx, my) || (1 until piece.size).any { Polygons.contains(piece[it], mx, my) }) continue
                val dx = (b.xy[2 * j] - b.xy[2 * k]).toDouble(); val dy = (b.xy[2 * j + 1] - b.xy[2 * k + 1]).toDouble()
                val len = Math.hypot(dx, dy)
                if (len == 0.0) continue
                cos += (dx * dx - dy * dy) / len; sin += 2 * dx * dy / len; total += len
            }
        }
        if (total == 0.0 || Math.hypot(cos, sin) < NO_DIRECTION * total) return null
        return Math.floorMod(Math.round(Math.toDegrees(Math.atan2(sin, cos)) / 2 + 90), 180L).toDouble()
    }

    /** A line of the cover on scanline [line], laid as [xy] runs; [forward]: the way its scanline does. */
    private class Line(val xy: LongArray, val line: Int, val forward: Boolean) {
        val lengthUm: Double get() = Math.hypot((xy[2] - xy[0]).toDouble(), (xy[3] - xy[1]).toDouble())
        /** The ground it fills, [spacingUm] wide, and [pastUm] past either end. */
        fun strip(spacingUm: Long, pastUm: Long = 0): Polygon {
            val dx = (xy[2] - xy[0]).toDouble(); val dy = (xy[3] - xy[1]).toDouble(); val l = Math.hypot(dx, dy)
            val ex = Math.round(dx / l * pastUm); val ey = Math.round(dy / l * pastUm)
            // half a line, and a grid unit so strips side by side meet
            val nx = Math.round(-dy / l * (spacingUm / 2.0 + 1)); val ny = Math.round(dx / l * (spacingUm / 2.0 + 1))
            return Polygon(longArrayOf(xy[0] - ex - nx, xy[1] - ey - ny, xy[2] + ex - nx, xy[3] + ey - ny, xy[2] + ex + nx, xy[3] + ey + ny, xy[0] - ex + nx, xy[1] - ey + ny))
        }
    }

    /** [lines] in blocks of lines side by side, all laid one way (the two sides of a post each a block), each block from its first line to its last. */
    private fun blocks(lines: List<Line>, angle: Double): List<List<Line>> {
        val out = ArrayList<ArrayList<Line>>()
        fun u(l: Line, k: Int) = Hatch.along(angle, l.xy[2 * k].toDouble(), l.xy[2 * k + 1].toDouble())
        for (l in lines) {
            val a = minOf(u(l, 0), u(l, 1)); val b = maxOf(u(l, 0), u(l, 1))
            val block = out.firstOrNull { q -> q.last().let { p -> p.line == l.line - 1 && p.forward == l.forward && minOf(u(p, 0), u(p, 1)) < b && maxOf(u(p, 0), u(p, 1)) > a } }
            if (block != null) block += l else out += arrayListOf(l)
        }
        return out
    }
}
