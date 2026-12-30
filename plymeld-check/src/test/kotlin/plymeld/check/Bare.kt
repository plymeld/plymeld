package plymeld.check

import plymeld.geom.Polygon
import java.util.Locale

/**
 * The ground a layer's lines leave bare inside the model's cut, read by the tests' own geometry: at each point, how far the
 * nearest line's edge and the model's outline lie, from the g-code's lines and the mesh's cut alone (no grid of cells, no
 * code of the pre-print check's or the planner's).
 */
internal object Bare {
    /** The step between the points read (mm): the tests'. */
    const val STEP_MM = 0.01

    class Spot(val widthMm: Double, val x: Double, val y: Double) { override fun toString() = String.format(Locale.ROOT, "%.3f mm at %.2f, %.2f", widthMm, x, y) }

    /** The largest circle in bare ground with its middle in the window [at] (x0, y0, x1, y1), read on points [STEP_MM] apart: [segs] each as wide as its plastic, its ends round. */
    fun widest(segs: List<WallCoverage.Seg>, section: List<Polygon>, at: DoubleArray): Spot {
        val near = segs.filter { maxOf(it.x0, it.x1) > at[0] - 1 && minOf(it.x0, it.x1) < at[2] + 1 && maxOf(it.y0, it.y1) > at[1] - 1 && minOf(it.y0, it.y1) < at[3] + 1 }
        var best = Spot(0.0, Double.NaN, Double.NaN)
        var y = at[1]
        while (y <= at[3]) {
            var x = at[0]
            while (x <= at[2]) {
                var clear = Double.MAX_VALUE; var inside = false
                for (q in section) for (i in 0 until q.size) {
                    val ax = q.x(i) / 1000.0; val ay = q.y(i) / 1000.0; val bx = q.x((i + 1) % q.size) / 1000.0; val by = q.y((i + 1) % q.size) / 1000.0
                    if ((ay > y) != (by > y) && x < ax + (y - ay) / (by - ay) * (bx - ax)) inside = !inside
                    clear = minOf(clear, distance(x, y, ax, ay, bx, by))
                }
                if (inside) for (s in near) { clear = minOf(clear, distance(x, y, s.x0, s.y0, s.x1, s.y1) - s.w / 2); if (clear <= best.widthMm / 2) break }
                if (inside && 2 * clear > best.widthMm) best = Spot(2 * clear, x, y)
                x += STEP_MM
            }
            y += STEP_MM
        }
        return best
    }

    /** From a point to a segment. */
    fun distance(x: Double, y: Double, ax: Double, ay: Double, bx: Double, by: Double): Double {
        val dx = bx - ax; val dy = by - ay; val l2 = dx * dx + dy * dy
        val u = if (l2 == 0.0) 0.0 else (((x - ax) * dx + (y - ay) * dy) / l2).coerceIn(0.0, 1.0)
        return Math.hypot(x - ax - u * dx, y - ay - u * dy)
    }

    /**
     * [g] with every move of [features] on the layer at [z] whose line's middle passes within [rMm] of ([x], [y]) left out, a
     * travel in its place: the lines laid over that spot taken away (a control). Extrusion relative (M83); an arc is read as
     * its chord.
     */
    fun withoutLinesOver(g: String, z: Double, x: Double, y: Double, rMm: Double, features: Set<String>): String {
        var px = Double.NaN; var py = Double.NaN; var feature = ""; var at = Double.NaN
        return g.lineSequence().joinToString("\n") { l ->
            if (l.startsWith(";Z:")) at = l.substringAfter(':').trim().toDouble()
            if (l.startsWith(";TYPE:")) feature = l.substringAfter(':').trim()
            val ws = l.substringBefore(';').trim().split(' ')
            if (ws[0] !in setOf("G0", "G1", "G2", "G3")) return@joinToString l
            fun num(c: Char) = ws.firstOrNull { it.length > 1 && it[0] == c }?.substring(1)?.toDoubleOrNull()
            val nx = num('X') ?: px; val ny = num('Y') ?: py; val ax = px; val ay = py
            px = nx; py = ny
            val over = feature in features && Math.abs(at - z) < 1e-6 && (num('E') ?: 0.0) > 0 && !ax.isNaN() && (nx != ax || ny != ay) && distance(x, y, ax, ay, nx, ny) <= rMm
            if (over) ws.filter { it[0] !in "EIJ" }.joinToString(" ").replaceFirst(Regex("^G[23]"), "G1") else l
        }
    }
}
