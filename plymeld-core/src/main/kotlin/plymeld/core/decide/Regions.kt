package plymeld.core.decide

import java.util.Locale

/**
 * A region of an object (`plan.object.<key>.region.<key>`), selected by geometry, never by index: a box in the model's own
 * coordinates ([box]: x0, x1, y0, y1, z0, z1 mm), a height range as printed ([fromMm], [toMm], from the object's bottom), the
 * lines it holds by the faces they lay ([facing]), or several of these together; a line is in it where every one given holds.
 * The values set under it apply to the lines in it: the motion caps ([speedMax], [accelMax]; Schema.REGION_VALUES); and its
 * support rule ([support]: [ALWAYS], every downward face in it supported, [WHERE_NEEDED], those too steep to hold themselves
 * up, or [NEVER], none; null = the object's own rule).
 */
class Region(val key: String, val box: DoubleArray?, val fromMm: Double?, val toMm: Double?, val facing: Set<Coordination.Facing>?,
             val speedMax: Double?, val accelMax: Double?, val source: String, val support: String? = null,
             /**
              * The object's section left open (`model.object.<key>.section`, faces = "open"): not a region of values but the box
              * the object's lines are laid in, posed and carried to the slice as a region is (SectionClip).
              */
             val section: Boolean = false) {
    companion object {
        const val ALWAYS = "always"
        const val WHERE_NEEDED = "where_needed"
        const val NEVER = "never"
        /** The support rules that lock support on: a requirement each, [ALWAYS] the stronger where two regions overlap (it holds every face the other does). */
        val LOCKS_ON = listOf(ALWAYS, WHERE_NEEDED)

        /** How close (mm) a level face lies to the height two regions share to be on it ([conflictPosed]): the model file's own rounding, a geometric tolerance. */
        private const val LEVEL_MM = 1e-3

        /**
         * Two regions of [regions] that hold the same faces with opposite support rules, one locking support on ([LOCKS_ON]) and one
         * keeping it off, in words; null where none do. Read in the object's pose when it is known ([posed]: the posed model's
         * parts); before that ([posed] null) only what is so in every pose is said: two boxes sharing volume, or two height
         * ranges overlapping. Regions that only touch hold no face together, unless a level face looking down lies on the
         * height they share.
         */
        fun conflict(regions: List<Region>, pose: Pose?, posed: List<plymeld.mesh.TriangleSoup>?): String? {
            val on = regions.filter { it.support in LOCKS_ON }; val off = regions.filter { it.support == NEVER }
            if (on.isEmpty() || off.isEmpty()) return null
            fun words(a: Region, b: Region, where: String) = "region '${a.key}' (${a.source}) locks support on (support = \"${a.support}\"), and region '${b.key}' (${b.source}) keeps it off, over the same faces$where: move one, or drop one rule"
            if (pose == null || posed == null) {
                for (a in on) for (b in off) if (a.overlapsInEveryPose(b)) return words(a, b, "")
                return null
            }
            val bs = posed.map { it.bounds() }
            val bounds = doubleArrayOf(bs.minOf { it[0] }, bs.minOf { it[1] }, bs.minOf { it[2] }, bs.maxOf { it[3] }, bs.maxOf { it[4] }, bs.maxOf { it[5] })
            val onP = on.map { it to it.posed(pose, bounds).region }; val offP = off.map { it to it.posed(pose, bounds).region }
            for ((a, ra) in onP) for ((b, rb) in offP) {
                if (!ra.overlaps(rb)) continue
                val from = maxOf(ra.fromMm, rb.fromMm); val to = minOf(ra.toMm, rb.toMm)
                if (to - from > 1e-9) return words(a, b, "")
                // they share a height and no more: the same faces only where a level one lies on it
                if (levelFaceAt(posed, bounds, from, maxOf(ra.x0, rb.x0), minOf(ra.x1, rb.x1), maxOf(ra.y0, rb.y0), minOf(ra.y1, rb.y1)))
                    return words(a, b, " (a level face looking down lies on the height they share, %s mm above the object's bottom)".format(Locale.ROOT, Control.fmt(from)))
            }
            return null
        }

        /** Whether a level face of [posed] looking down over air lies at height [zMm] within x [x0]..[x1], y [y0]..[y1] (all from the posed object's corner and bottom, [bounds]). */
        private fun levelFaceAt(posed: List<plymeld.mesh.TriangleSoup>, bounds: DoubleArray, zMm: Double, x0: Double, x1: Double, y0: Double, y1: Double): Boolean {
            val soup = CurvedDepth.merged(posed)
            val c = soup.coords
            fun um(v: Double) = plymeld.geom.Units.mm(v)
            val box = listOf(plymeld.geom.Polygon(longArrayOf(um(x0), um(y0), um(x1), um(y0), um(x1), um(y1), um(x0), um(y1))))
            val at = (0 until soup.count).filter { i -> val o = 9 * i
                (0 until 3).all { Math.abs(c[o + 3 * it + 2] - bounds[2] - zMm) < LEVEL_MM } &&
                    // looking down: its corners run clockwise seen from above
                    plymeld.geom.Polygon(LongArray(6) { k -> um(c[o + 3 * (k / 2) + k % 2] - bounds[k % 2]) }).let { t -> t.signedArea2() < 0 && plymeld.geom.Booleans.intersection(listOf(t.reversed()), box).isNotEmpty() }
            }
            if (at.isEmpty()) return false
            // a face another part covers is not over air: no face support is laid under
            val covered = Cavities.manifoldShells(soup).takeIf { ids -> ids.toSet().size > 1 }?.let { Cavities.coveredShare(soup, it) } ?: return true
            return at.any { covered[it] < 1f }
        }
    }

    /** Whether this region and [o] hold the same part of the object however it is posed: both boxes alone, sharing volume, or both height ranges alone, overlapping. */
    private fun overlapsInEveryPose(o: Region): Boolean {
        fun open(a0: Double, a1: Double, b0: Double, b1: Double) = minOf(a1, b1) - maxOf(a0, b0) > 1e-9
        val ranges = fromMm != null || toMm != null || o.fromMm != null || o.toMm != null
        if (box != null && o.box != null) return !ranges && (0 until 3).all { open(box[2 * it], box[2 * it + 1], o.box[2 * it], o.box[2 * it + 1]) }
        if (box != null || o.box != null) return false
        val inf = Double.POSITIVE_INFINITY
        return open(fromMm ?: 0.0, toMm ?: inf, o.fromMm ?: 0.0, o.toMm ?: inf)
    }

    init {
        require(box != null || fromMm != null || toMm != null || facing != null) {
            "region '$key' ($source) selects nothing: give it a box (min and max), a height range (from, to), or the faces (facing)" }
        require(box == null || (box[0] < box[1] && box[2] < box[3] && box[4] < box[5])) {
            "region '$key' ($source): each of the box's min must be below its max (x %s..%s, y %s..%s, z %s..%s)".format(Locale.ROOT,
                *box!!.map { Control.fmt(it) }.toTypedArray()) }
        require(fromMm == null || toMm == null || fromMm < toMm) { "region '$key' ($source): from (${Control.fmt(fromMm!!)} mm) must be below to (${Control.fmt(toMm!!)} mm)" }
        require(section || speedMax != null || accelMax != null || support != null) {
            "region '$key' ($source) sets nothing for the lines in it: give it a value (${plymeld.config.Schema.REGION_VALUES.joinToString { "region.$key.${it.removePrefix("plan.")}" }}) or a support rule (region.$key.support)" }
        require(support == null || support == NEVER || support in LOCKS_ON) { "region '$key' ($source): support is \"always\", \"where_needed\", or \"never\", not \"$support\"" }
        require(support == null || facing == null) {
            "region '$key' ($source): a support rule holds the region's downward faces, so facing is not read with it; give the support rule a region of its own" }
        require(speedMax == null || speedMax > 0) { "region '$key' ($source): speed.max must be above 0" }
        require(accelMax == null || accelMax > 0) { "region '$key' ($source): acceleration.max must be above 0" }
    }

    /** What selects it, in words. */
    val words: String get() = listOfNotNull(
        box?.let { b -> "x %s..%s, y %s..%s, z %s..%s mm in the model's own coordinates".format(Locale.ROOT, *b.map { Control.fmt(it) }.toTypedArray()) },
        if (fromMm == null && toMm == null) null else "printed from %s to %s".format(Locale.ROOT, fromMm?.let { Control.fmt(it) + " mm" } ?: "the bottom", toMm?.let { Control.fmt(it) + " mm" } ?: "the top"),
        facing?.let { f -> "the lines of its " + f.joinToString { it.words } }).joinToString("; ")

    /**
     * The region in a pose (its rotation; the posed model's bounding box is [bounds], as TriangleSoup.bounds gives it): its box
     * turned with the model, as the bounding box of the turned corners, from the posed model's corner and bottom, cut to the
     * height range; with no box, everything at those heights. Refused when the region lies outside the posed object.
     */
    fun posed(pose: Pose, bounds: DoubleArray): Posed {
        val inf = Double.POSITIVE_INFINITY
        var x0 = -inf; var x1 = inf; var y0 = -inf; var y1 = inf; var z0 = -inf; var z1 = inf
        if (box != null) {
            val r = pose.r
            x0 = inf; x1 = -inf; y0 = inf; y1 = -inf; z0 = inf; z1 = -inf
            for (c in 0 until 8) {
                val x = if (c and 1 == 0) box[0] else box[1]; val y = if (c and 2 == 0) box[2] else box[3]; val z = if (c and 4 == 0) box[4] else box[5]
                val px = r[0] * x + r[1] * y + r[2] * z + pose.t[0]; val py = r[3] * x + r[4] * y + r[5] * z + pose.t[1]; val pz = r[6] * x + r[7] * y + r[8] * z + pose.t[2]
                x0 = minOf(x0, px - bounds[0]); x1 = maxOf(x1, px - bounds[0]); y0 = minOf(y0, py - bounds[1]); y1 = maxOf(y1, py - bounds[1]); z0 = minOf(z0, pz - bounds[2]); z1 = maxOf(z1, pz - bounds[2])
            }
        }
        fromMm?.let { z0 = maxOf(z0, it) }
        toMm?.let { z1 = minOf(z1, it) }
        val w = bounds[3] - bounds[0]; val d = bounds[4] - bounds[1]; val h = bounds[5] - bounds[2]
        require(x0 < w && x1 > 0 && y0 < d && y1 > 0 && z0 <= h && z1 >= 0 && z0 <= z1) {
            "region '$key' ($source, $words) lies outside the object in pose '${pose.label}' (%s x %s x %s mm): it holds no line".format(Locale.ROOT,
                Control.fmt(w), Control.fmt(d), Control.fmt(h)) }
        // within the object (nothing beyond it is the object's): an unbounded side is the object's own
        require(!section || z0 <= 1e-6) { "$source: a section left open starts at the model's bottom (its box's lowest side at or below it; here %s mm above): what is under it would not be printed. A slice from higher up is a section with faces = \"closed\"".format(Locale.ROOT, Control.fmt(z0)) }
        return Posed(key, Coordination.Volume.Region(maxOf(z0, 0.0), minOf(z1, h), maxOf(x0, 0.0), minOf(x1, w), maxOf(y0, 0.0), minOf(y1, d)),
            facing, speedMax, accelMax, source, support, section)
    }

    /** The region in its object's pose: [region] from the posed object's corner and bottom, within the object's bounds. */
    class Posed(val key: String, val region: Coordination.Volume.Region, val facing: Set<Coordination.Facing>?, val speedMax: Double?, val accelMax: Double?, val source: String,
                val support: String? = null, val section: Boolean = false) {
        override fun equals(other: Any?) = other is Posed && key == other.key && region == other.region && facing == other.facing && speedMax == other.speedMax && accelMax == other.accelMax &&
            support == other.support && section == other.section
        override fun hashCode() = key.hashCode() * 31 + region.hashCode()
        override fun toString() = "region '$key'"
    }
}
