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
 * one of its outline's polygons all of whose points lie on the line, inside the model, [onLine], where the loops kept follow its
 * whole outline) by the depth of the loops it is to lose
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

    /** The model's cut on one flat layer ([whole]), read for whether a point (µm) lies inside it by more than [tolUm]: off its surface. */
    class Interior(whole: List<Polygon>, tolUm: Long) {
        private val deep = Polygons.group(Offset.offset(whole, -maxOf(tolUm, 1L)))
        fun holds(x: Long, y: Long): Boolean = deep.any { (o, hs) -> Polygons.contains(o, x, y) && hs.none { Polygons.contains(it, x, y) } }
    }

    /**
     * Where a point (µm, the object's frame) of a layer's outline lies on the line between bounded curved island [isl]'s layers
     * and the flat layers, inside the model: on the island's region's outline (within [tolUm], at least
     * CurvedCheck.ON_BOUND_MM), and held off the model's surface by [tolUm] by [flat], the model's cut on the flat layer at
     * the point's real height (null: none there). An island's layer lies lower than its warped height where it dips, so a
     * point of it is read on the flat layer at its real height there; the island's own surface, read so, can fall inside a
     * flat layer's cut where the model slopes, so only the region's outline can be the line. One definition: the walls lay
     * the line's walls by it ([extended]), and the pre-print check takes an inner wall along an outline for an outer one by it
     * (ModelCheck.Surface's innerEdge).
     */
    fun onLine(isl: plymeld.core.decide.CurvedIsland, x: Long, y: Long, tolUm: Long, flat: Interior?): Boolean =
        flat != null && isl.onBound(x / 1000.0, y / 1000.0, maxOf(plymeld.core.check.CurvedCheck.ON_BOUND_MM, tolUm / 1000.0)) && flat.holds(x, y)

    /**
     * [part] grown [stripUm] into [other] across each of its polygons that is boundary all round: every one of its points
     * [inside] the model, off its surface, on the line ([onLine]). [part] itself where none is. [other] null: wherever [part] is not (a
     * curved island's layers, whose cut beyond the line is of the warped model, not of what the flat layers print there).
     *
     * A polygon is grown only where the loops kept then follow its whole outline: the walls of the grown area are
     * the loops of an area [stripUm] wider all round, so the band beyond the polygon must lie whole in [other] (where the
     * model has a hole within it, the grown area's outline runs along the polygon's own there, and the loop laid along it,
     * left out with the rest of its loop, left that stretch unwalled), and the polygon must be an inner wall's width
     * ([lineUm]) wide everywhere (a narrower polygon holds no kept loop, and its outline was left unwalled). Such a polygon
     * keeps its full count all round, as one that meets the model's surface does. [tolUm]: what is no difference (the
     * slicing tolerance: the line between the two parts is one cut, split in two).
     */
    fun extended(part: List<Polygon>, other: List<Polygon>?, inside: (Long, Long) -> Boolean, stripUm: Long, lineUm: Long, tolUm: Long): List<Polygon> {
        if (stripUm <= 0 || part.isEmpty() || other?.isEmpty() == true) return part
        val strips = ArrayList<Polygon>()
        for ((o, hs) in Polygons.group(part)) {
            // (its piece of the part: narrower than a line somewhere, none of its polygons is grown)
            val wide by lazy(LazyThreadSafetyMode.NONE) { lineWide(listOf(o) + hs, lineUm, tolUm) }
            for (p in listOf(o) + hs) {
                if ((0 until p.size).any { !inside(p.x(it), p.y(it)) }) continue
                // the band beyond the polygon: outside an outer one, inside a hole
                val strip = if (p.isCcw()) Booleans.difference(Offset.offset(listOf(p), stripUm), listOf(p))
                    else listOf(p.reversed()).let { r -> Booleans.difference(r, Offset.offset(r, -stripUm)) }
                if (other != null && Offset.offset(Booleans.difference(strip, other), -tolUm).isNotEmpty()) continue
                if (!wide) continue
                strips += strip
            }
        }
        if (strips.isEmpty()) return part
        val grown = Booleans.unionPositive(strips)
        return Booleans.union(part, if (other == null) Booleans.difference(grown, part) else Booleans.intersection(grown, other))
    }

    /**
     * Whether a line [lineUm] wide fits everywhere in [area] (an outer polygon with its holes): what is lost from it shrunk
     * and grown back by half the line (its opening) is nowhere thicker than [tolUm] (a part narrower than the line, a
     * corner sharper than the miter limit keeps).
     */
    internal fun lineWide(area: List<Polygon>, lineUm: Long, tolUm: Long): Boolean {
        val r = lineUm / 2
        val opened = Offset.offset(Offset.offset(area, -r), r)
        return Offset.offset(Booleans.difference(area, opened), -tolUm).isEmpty()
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
