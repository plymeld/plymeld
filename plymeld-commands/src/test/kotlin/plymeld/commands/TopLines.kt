package plymeld.commands

/**
 * What a slice lays on top, read from its g-code alone (straight moves, relative extrusion: the tests' machine writes no
 * arcs): over a grid of [cellMm] cells, the extruded line with the highest Z in each cell, its feature (";TYPE:") and
 * whether its Z varies along the move; and the extent of the lines laid in a curved island's own layers
 * (plymeld.program.LayerStart.ISLAND_MARK). Lines are sampled every [STEP_MM] along each move.
 */
class TopLines(gcode: String, val cellMm: Double) {
    /** The topmost line over a cell: where it was sampled (x, y, z), its feature, and whether its Z varies along its move. */
    class Top(val x: Double, val y: Double, val z: Double, val feature: String, val varies: Boolean)

    /** Per cell (i * 1_000_000 + j, from the bed's corner), the topmost line there. */
    val tops = HashMap<Long, Top>()

    /** The points sampled on lines laid in an island's own layers (x, y pairs). */
    val islandPoints = ArrayList<DoubleArray>()

    init {
        var x = 0.0; var y = 0.0; var z = 0.0; var feature = ""; var island = false
        for (line in gcode.lineSequence()) {
            if (line.startsWith(";TYPE:")) { feature = line.substring(6).trim(); continue }
            if (line.startsWith(";LAYER_CHANGE")) { island = false; continue }
            if (line.startsWith(plymeld.program.LayerStart.ISLAND_MARK)) { island = true; continue }
            if (line.startsWith(";")) continue
            val code = line.substringBefore(';').trim()
            if (!(code.startsWith("G1 ") || code.startsWith("G0 "))) continue
            var nx = x; var ny = y; var nz = z; var e = 0.0
            for (w in code.split(' ')) if (w.length > 1) when (w[0]) {
                'X' -> nx = w.substring(1).toDouble(); 'Y' -> ny = w.substring(1).toDouble()
                'Z' -> nz = w.substring(1).toDouble(); 'E' -> e = w.substring(1).toDouble()
            }
            val len = Math.hypot(nx - x, ny - y)
            if (e > 0 && len > 0) {
                val varies = Math.abs(nz - z) > 1e-4
                val steps = maxOf(1, Math.ceil(len / STEP_MM).toInt())
                for (k in 0..steps) {
                    val t = k.toDouble() / steps
                    val px = x + (nx - x) * t; val py = y + (ny - y) * t; val pz = z + (nz - z) * t
                    if (island) islandPoints += doubleArrayOf(px, py)
                    val key = Math.floor(px / cellMm).toLong() * 1_000_000 + Math.floor(py / cellMm).toLong()
                    val o = tops[key]
                    if (o == null || pz >= o.z - 1e-6) tops[key] = Top(px, py, pz, feature, varies)
                }
            }
            x = nx; y = ny; z = nz
        }
    }

    companion object {
        const val STEP_MM = 0.1
        /** The features a finished top surface is laid as. */
        val TOP_FEATURES = setOf("Top surface", "Ironing")
    }
}
