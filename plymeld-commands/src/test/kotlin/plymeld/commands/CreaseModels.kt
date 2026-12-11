package plymeld.commands

/**
 * Round models whose top meets a crease, for the curved islands bounded at one (CurvedIslandCreaseTest), each a profile
 * turned about a vertical axis at ([CX], [CY]) as triangles (x, y, z of three corners):
 * - [cupStand]: the catalog's stand with a spherical cup (plymeld-check's Models.cupStand, the same profile, built here as
 *   the commands' tests cannot read the catalog): a solid round stand with a spherical cup in its top, a flat rim round the
 *   cup and an outer side at 45 deg widening to the bottom. Its cup steepens to its rim (33 deg on the stand [heightMm] 20
 *   at any scale), where it meets the flat rim at a crease, and the rim meets the outer side at another.
 * - [domedBlock]: a convex cap of a sphere on a round block, meeting the block's flat top at [baseDeg] (a crease), with a
 *   flat rim round it.
 */
object CreaseModels {
    const val CX = 60.0
    const val CY = 60.0

    /** [cupStand]'s cup radius at its rim (mm), for a stand [heightMm] tall at [scale]. */
    fun cupRimRadius(heightMm: Double, scale: Double): Double {
        val r = 218.3 / 2 * scale; val depth = (heightMm - 2.0) * scale
        return Math.sqrt(2 * r * depth - depth * depth)
    }

    /**
     * The stand of plymeld-check's Models.cupStand: [heightMm] tall, the cup a sphere 218.3 mm across sunk in to leave a floor
     * 2 mm thick, a flat rim 3 mm wide, an outer side at 45 deg; every length times [scale]. Tessellated in [around] steps
     * round the axis and [cupRings] rings down the cup; [edgeMm] (when given) instead: the cup's edges about that long, down
     * it and round it at its rim (a mesh exported finely).
     */
    fun cupStand(heightMm: Double, scale: Double, around: Int = 256, cupRings: Int = CUP_RINGS, edgeMm: Double? = null): List<DoubleArray> {
        val r = 218.3 / 2 * scale; val floor = 2.0 * scale; val rim = 3.0 * scale; val h = heightMm * scale
        val rimR = cupRimRadius(heightMm, scale)
        val topR = rimR + rim; val bottomR = topR + h
        val rimAngle = Math.asin(rimR / r)
        val rings = if (edgeMm == null) cupRings else maxOf(1, Math.ceil(r * rimAngle / edgeMm).toInt())
        val cup = (rings - 1 downTo 0).map { k -> val a = rimAngle * k / rings; r * Math.sin(a) to floor + r - r * Math.cos(a) }
        val n = if (edgeMm == null) around else Math.ceil(2 * Math.PI * rimR / edgeMm).toInt()
        return revolve(listOf(0.0 to 0.0, bottomR to 0.0, topR to h, rimR to h) + cup, n)
    }
    private const val CUP_RINGS = 120

    /**
     * A round block [blockR] across its radius and [blockH] tall, its flat top carrying a convex cap of a sphere [baseR] in
     * radius at its base, meeting the flat top at [baseDeg] from level (the sphere's slope at the cap's edge).
     */
    fun domedBlock(blockR: Double, blockH: Double, baseR: Double, baseDeg: Double): List<DoubleArray> {
        val a = Math.toRadians(baseDeg)
        val rs = baseR / Math.sin(a)
        val rings = 48
        // the cap's rings from its edge up to its peak on the axis
        val cap = (0..rings).map { k -> val t = a * (rings - k) / rings; rs * Math.sin(t) to blockH + rs * (Math.cos(t) - Math.cos(a)) }
        return revolve(listOf(0.0 to 0.0, blockR to 0.0, blockR to blockH) + cap)
    }

    /** [profile] (radius, z), from the axis round to it, turned about ([CX], [CY]) in [n] steps. */
    fun revolve(profile: List<Pair<Double, Double>>, n: Int = 256): List<DoubleArray> {
        require(profile.first().first == 0.0 && profile.last().first == 0.0) { "the profile runs from the axis round to it" }
        val tris = ArrayList<DoubleArray>()
        fun pt(q: Pair<Double, Double>, k: Int) = doubleArrayOf(CX + q.first * Math.cos(2 * Math.PI * k / n), CY + q.first * Math.sin(2 * Math.PI * k / n), q.second)
        for (m in 0 until profile.size - 1) {
            val a = profile[m]; val b = profile[m + 1]
            for (k in 0 until n) { val j = (k + 1) % n
                if (a.first > 0) tris += pt(a, k) + pt(a, j) + pt(b, j)
                if (b.first > 0) tris += pt(a, k) + pt(b, j) + pt(b, k) }
        }
        return tris
    }
}
