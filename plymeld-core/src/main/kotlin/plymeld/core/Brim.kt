package plymeld.core

import plymeld.geom.Offset
import plymeld.geom.Polygon

/**
 * A brim's loops, an object's and the purge tower's: laid against the first layer as it is laid, its outline drawn in by
 * hardware.plate.first_layer.squish, not against the model's, and spaced as any two first-layer lines beside one another are,
 * walls and solid alike ([Walls.spacing]), so the loops fuse with one another and, with no gap asked for, with the wall they go round.
 */
object Brim {
    /**
     * How far outside the laid outline the first loop's middle lies, for lines [widthUm] wide and [hUm] high: with no [gapUm], a bead spacing
     * from the first wall's middle, which is half a line inside it; else the gap between the outline and the loop's edge.
     */
    fun firstUm(gapUm: Long, widthUm: Long, hUm: Long): Long = if (gapUm > 0) gapUm + widthUm / 2 else Walls.spacing(widthUm, hUm) - widthUm / 2

    /** The loops round [laid], holes left out: the first's middle [firstUm] outside it, the last's edge no further out than [reachUm]; innermost first. */
    fun loops(laid: List<Polygon>, firstUm: Long, reachUm: Long, widthUm: Long, hUm: Long): List<Polygon> {
        val outers = laid.filter { it.isCcw() }
        val out = ArrayList<Polygon>()
        var d = firstUm
        while (d <= reachUm - widthUm / 2) { out += Offset.offset(outers, d, Offset.Join.ROUND).filter { it.isCcw() }; d += Walls.spacing(widthUm, hUm) }
        return out
    }
}
