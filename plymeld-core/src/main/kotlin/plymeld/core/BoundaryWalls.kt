package plymeld.core

import plymeld.geom.Booleans
import plymeld.geom.Offset
import plymeld.geom.Polygon
import plymeld.geom.Polygons

/**
 * The walls of one part of a layer split along a boundary inside the model (a curved island a crease bounds: the island's
 * part and the flat layers' part, each walled apart, IncrementalSlicer): the layer's full wall count along the model's
 * surface, and fewer along the boundary between the two parts, where they never show and each part's fill only needs
 * bounding (plan.technique.curved.island.boundary.walls).
 *
 * Laid by the walls' own construction: the part is grown across each of its edges that is boundary all round ([extended]:
 * one of its outline's polygons all of whose points lie inside the model, off its surface) by the depth of the loops it is to lose
 * there ([stripUm]), walled as one area, and the loops and lines lying in the growth left out ([kept]). The loops that stay
 * there are the deepest of the count, the first with its outer edge on the boundary (where the other part's meets it), each
 * its usual spacing from the next, as the walls lay them everywhere; they are inner walls. A polygon that meets the model's surface (a boundary running out to the outline) keeps the full count all
 * round: its loops along the surface and along the boundary are one.
 */
internal object BoundaryWalls {
    /**
     * How far a part is grown across the boundary for [count] of its [loops] wall loops to lie inside it there (µm): the
     * outer edge of the first loop kept, as Walls lays the loops (the outer one's middle half its width in, each next a
     * spacing on); 0 where none is to go.
     */
    fun stripUm(loops: Int, count: Int, outerWidthUm: Long, innerWidthUm: Long, heightUm: Long): Long {
        val drop = loops - maxOf(count, 1)
        if (drop <= 0) return 0
        val so = Walls.spacing(outerWidthUm, heightUm); val si = Walls.spacing(innerWidthUm, heightUm)
        return outerWidthUm / 2 + so / 2 + (drop - 1) * si
    }

    /** Whether a point (µm) lies inside [whole] (the model's cut on a layer) by more than [tolUm]: off its surface. */
    fun interior(whole: List<Polygon>, tolUm: Long): (Long, Long) -> Boolean {
        val deep = Polygons.group(Offset.offset(whole, -maxOf(tolUm, 1L)))
        return { x, y -> deep.any { (o, hs) -> Polygons.contains(o, x, y) && hs.none { Polygons.contains(it, x, y) } } }
    }

    /**
     * [part] grown [stripUm] into [other] across each of its polygons that is boundary all round: every one of its points
     * [inside] the model, off its surface ([interior]). [part] itself where none is. [other] null: wherever [part] is not (a
     * curved island's layers, whose cut beyond the line is of the warped model, not of what the flat layers print there).
     */
    fun extended(part: List<Polygon>, other: List<Polygon>?, inside: (Long, Long) -> Boolean, stripUm: Long): List<Polygon> {
        if (stripUm <= 0 || part.isEmpty() || other?.isEmpty() == true) return part
        val strips = ArrayList<Polygon>()
        for (p in part) {
            if ((0 until p.size).any { !inside(p.x(it), p.y(it)) }) continue
            // the band beyond the polygon: outside an outer one, inside a hole
            strips += if (p.isCcw()) Booleans.difference(Offset.offset(listOf(p), stripUm), listOf(p))
                else listOf(p.reversed()).let { r -> Booleans.difference(r, Offset.offset(r, -stripUm)) }
        }
        if (strips.isEmpty()) return part
        val grown = Booleans.unionPositive(strips)
        return Booleans.union(part, if (other == null) Booleans.difference(grown, part) else Booleans.intersection(grown, other))
    }

    /**
     * [w], the walls of [part] grown by [extended], with what lies in the growth left out: the loops and center lines most
     * of whose points (up to 16, spread along them) lie outside [part], and the infill area beyond it.
     */
    fun kept(w: LayerWalls, part: List<Polygon>): LayerWalls {
        val groups = Polygons.group(part)
        fun inside(x: Long, y: Long) = groups.any { (o, hs) -> Polygons.contains(o, x, y) && hs.none { Polygons.contains(it, x, y) } }
        fun mostlyIn(xy: LongArray): Boolean {
            val n = xy.size / 2
            val k = minOf(n, 16)
            val hits = (0 until k).count { j -> val i = j * n / k; inside(xy[2 * i], xy[2 * i + 1]) }
            return 2 * hits > k
        }
        val walls = ArrayList<List<Polygon>>(); val widths = ArrayList<List<LongArray?>>()
        for ((d, level) in w.walls.withIndex()) {
            val keep = level.indices.filter { mostlyIn(level[it].xy) }
            walls += keep.map { level[it] }
            if (w.loopWidths.isNotEmpty()) widths += keep.map { w.widthsOf(d, it) }
        }
        while (walls.isNotEmpty() && walls.last().isEmpty()) { walls.removeAt(walls.size - 1); if (widths.size > walls.size) widths.removeAt(widths.size - 1) }
        val inner = if (w.inner.isEmpty()) w.inner else Booleans.intersection(w.inner, part)
        return LayerWalls(walls, inner, w.center.filter { mostlyIn(it.xy) }, widths)
    }
}
