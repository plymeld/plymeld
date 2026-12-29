package plymeld.core

import plymeld.geom.Hatch
import plymeld.geom.PointLocator
import plymeld.geom.Polygon

/**
 * Bridge direction (bridge_angle = 0 means "auto"): plymeld's own search. For each candidate
 * angle (every 5°), hatch the bridge region and score it by the SHARE of line length that is
 * anchored at BOTH ends — an end is anchored when the point one probe distance beyond it, along
 * the line, lies on material of the layer below. Unanchored length counts against the angle.
 * Ties go to the angle whose LONGEST line is shortest: the longest unsupported span is the one
 * that sags. Not the anchored LENGTH: it differs between angles by hatching noise alone, so a
 * region anchored all round would never tie and the pick would be arbitrary (on the hole block an arbitrary angle lays
 * lines too far apart along the edges to link, a retraction each). Where undersides are laid as bridges, an area no line
 * over air spans (one hanging off one side) is laid outward from its supported edge, each line anchored at one end ([best]).
 */
object Bridges {
    /** One family of sparse lines below: direction (deg), spacing, and grid offset (µm), as Hatch lays them. */
    class Family(val angleDeg: Double, val spacingUm: Long, val offsetUm: Double = 0.0)

    /**
     * Direction for an INTERNAL bridge over sparse infill: the angle whose
     * LONGEST UNSUPPORTED SPAN is shortest. A strand is held where it crosses a sparse line below
     * (the families' lines lie on Hatch's global grid, so the crossings are exact) and at an end that
     * lands on material ([below], probed one [probeUm] beyond, as [bestAngle]); between supports it
     * sags. Ties: the shorter mean span. Crossings alone would run a narrow strip (2.4 mm wide) along its length
     * (spans of a grid's cells) where across it every strand spans 2.4 mm wall to wall.
     */
    fun internalAngle(bridge: List<Polygon>, below: List<Polygon>, families: List<Family>, spacingUm: Long, probeUm: Long): Double? {
        if (families.isEmpty()) return null
        val under = PointLocator(below)
        fun supported(x: Double, y: Double): Boolean = under.contains(Math.round(x), Math.round(y))
        var bestA: Double? = null; var bestWorst = Double.POSITIVE_INFINITY; var bestMean = Double.POSITIVE_INFINITY
        var a = 0.0
        while (a < 180.0) {
            val segs = Hatch.lines(bridge, a, spacingUm)
            var worst = 0.0; var sum = 0.0; var count = 0
            for (i in segs.indices step 4) {
                val x0 = segs[i].toDouble(); val y0 = segs[i + 1].toDouble(); val x1 = segs[i + 2].toDouble(); val y1 = segs[i + 3].toDouble()
                val len = Math.hypot(x1 - x0, y1 - y0)
                if (len == 0.0) continue
                val ux = (x1 - x0) / len; val uy = (y1 - y0) / len
                val sup = ArrayList<Double>()
                if (supported(x0 - ux * probeUm, y0 - uy * probeUm)) sup.add(0.0)
                if (supported(x1 + ux * probeUm, y1 + uy * probeUm)) sup.add(len)
                for (f in families) {
                    val r = Math.toRadians(f.angleDeg); val nx = -Math.sin(r); val ny = Math.cos(r)
                    val du = nx * ux + ny * uy                      // how fast the line's grid coordinate changes along the strand
                    if (Math.abs(du) < 1e-9) continue
                    val v0 = nx * x0 + ny * y0; val v1 = v0 + du * len
                    val lo = Math.ceil((Math.min(v0, v1) - f.offsetUm) / f.spacingUm).toLong(); val hi = Math.floor((Math.max(v0, v1) - f.offsetUm) / f.spacingUm).toLong()
                    for (k in lo..hi) sup.add((k * f.spacingUm + f.offsetUm - v0) / du)
                }
                sup.sort()
                // the longest stretch between supports; a free end counts from the end
                var prev = 0.0; var longest = 0.0
                for (t in sup) { longest = maxOf(longest, t - prev); prev = t }
                longest = maxOf(longest, len - prev)
                worst = maxOf(worst, longest); sum += longest; count++
            }
            val mean = if (count > 0) sum / count else Double.POSITIVE_INFINITY
            if (count > 0 && (worst < bestWorst - 1.0 || (Math.abs(worst - bestWorst) <= 1.0 && mean < bestMean))) { bestA = a; bestWorst = worst; bestMean = mean }
            a += 5.0
        }
        return bestA
    }

    /**
     * The bridge direction for [bridge] over [below]. [outward]: an area hanging off one side is laid outward from its
     * supported edge ([best]); where undersides are laid as bridges (plan.faces.under.technique = "as_laid", or a layer
     * outside the wave overhangs' heights). Off, the score by both ends decides alone, as for the bridges the wave overhangs
     * leave and for spans by design (a layer following an underside over the bed's hollow, a lifted bridge).
     */
    fun bestAngle(bridge: List<Polygon>, below: List<Polygon>, spacingUm: Long, probeUm: Long, outward: Boolean = false): Double =
        best(bridge, PointLocator(below), spacingUm, probeUm, outward).first

    /**
     * Whether [bridge] is a SPAN: at its best angle every line lands on [below] at both ends (bridging
     * stays for a span between two printed supports; an underside hanging off one side is never bridged, it gets wave
     * overhangs, support, or nothing).
     */
    fun spanned(bridge: List<Polygon>, below: List<Polygon>, spacingUm: Long, probeUm: Long): Boolean = spanned(bridge, PointLocator(below), spacingUm, probeUm)

    /**
     * As above, [below]'s points looked up in a locator the caller keeps for its other pieces. The best score is 1 only where
     * some angle's lines are ALL held at both ends, so an angle is left at its first line that is not and the search at the
     * first angle whose lines all are: the score of every other angle is not needed. (One line a micron long among two
     * kilometers of lines would score within the comparison's 1e-9 of 1; an area that large is scored in full.)
     */
    fun spanned(bridge: List<Polygon>, below: PointLocator, spacingUm: Long, probeUm: Long): Boolean {
        val boxes = bridge.filter { it.size > 0 }.map { it.bounds() }
        if (boxes.isEmpty()) return false
        val across = Math.hypot((boxes.maxOf { it[2] } - boxes.minOf { it[0] }).toDouble(), (boxes.maxOf { it[3] } - boxes.minOf { it[1] }).toDouble())
        if (across * (across / spacingUm + 2) > 1e9) return best(bridge, below, spacingUm, probeUm, false).second >= 1.0 - 1e-9
        var a = 0.0
        while (a < 180.0) {
            if (allHeld(Hatch.lines(bridge, a, spacingUm), below, probeUm)) return true
            a += 5.0
        }
        return false
    }

    /** Whether [segs] holds a line and every one of its lines lands on [below] at both ends, one probe beyond them. */
    private fun allHeld(segs: LongArray, below: PointLocator, probeUm: Long): Boolean {
        var any = false
        for (i in segs.indices step 4) {
            val x0 = segs[i].toDouble(); val y0 = segs[i + 1].toDouble(); val x1 = segs[i + 2].toDouble(); val y1 = segs[i + 3].toDouble()
            val len = Math.hypot(x1 - x0, y1 - y0)
            if (len == 0.0) continue
            val ux = (x1 - x0) / len; val uy = (y1 - y0) / len
            if (!below.contains(Math.round(x0 - ux * probeUm), Math.round(y0 - uy * probeUm))) return false
            if (!below.contains(Math.round(x1 + ux * probeUm), Math.round(y1 + uy * probeUm))) return false
            any = true
        }
        return any
    }

    /**
     * The best angle and its score (the share of line length anchored at both ends, unanchored counting against it).
     *
     * [outward]: an area hanging off one side (a CANTILEVER: at no angle does a line over air land on [below] at both ends) is
     * laid outward from its supported edge instead: the angle with the largest share of its lines over air anchored at one end
     * at least, ties going to the shortest longest line as above. Scored by both ends, such an area's only lines anchored at
     * both ends are those lying on its anchor (the region reaches into the material around it), so its pick followed the
     * supported edge's direction, every line over air landing on nothing at either end. A line is over air when its middle
     * is not on [below]. An area with nothing under it at any end at any angle keeps the score by both ends.
     */
    internal fun best(bridge: List<Polygon>, below: PointLocator, spacingUm: Long, probeUm: Long, outward: Boolean): Pair<Double, Double> {
        var bestA = 0.0; var bestScore = Double.NEGATIVE_INFINITY; var bestMaxLen = Double.POSITIVE_INFINITY
        // outward from the supported edge: the share of the lines over air anchored at one end at least, per angle
        var oneA = 0.0; var oneShare = Double.NEGATIVE_INFINITY; var oneMaxLen = Double.POSITIVE_INFINITY
        // whether a line over air lands on [below] at both ends at some angle (a span), and at one end at some angle
        var spansAir = false; var holdsAir = false
        fun supported(x: Double, y: Double): Boolean = below.contains(Math.round(x), Math.round(y))
        var a = 0.0
        while (a < 180.0) {
            val segs = Hatch.lines(bridge, a, spacingUm)
            var anchored = 0.0; var total = 0.0; var maxLen = 0.0
            var airOne = 0.0; var airTotal = 0.0; var airMaxLen = 0.0
            for (i in segs.indices step 4) {
                val x0 = segs[i].toDouble(); val y0 = segs[i + 1].toDouble(); val x1 = segs[i + 2].toDouble(); val y1 = segs[i + 3].toDouble()
                val len = Math.hypot(x1 - x0, y1 - y0)
                if (len == 0.0) continue
                val ux = (x1 - x0) / len; val uy = (y1 - y0) / len
                val a0 = supported(x0 - ux * probeUm, y0 - uy * probeUm)
                val a1 = supported(x1 + ux * probeUm, y1 + uy * probeUm)
                anchored += if (a0 && a1) len else -len
                total += len; maxLen = maxOf(maxLen, len)
                if (!supported((x0 + x1) / 2, (y0 + y1) / 2)) {
                    if (a0 && a1) spansAir = true
                    if (a0 || a1) { holdsAir = true; airOne += len }
                    airTotal += len; airMaxLen = maxOf(airMaxLen, len)
                }
            }
            if (total == 0.0) { a += 5.0; continue }
            val score = anchored / total
            if (score > bestScore + 1e-9 || (Math.abs(score - bestScore) <= 1e-9 && maxLen < bestMaxLen)) {
                bestScore = score; bestA = a; bestMaxLen = maxLen
            }
            if (airTotal > 0) {
                val share = airOne / airTotal
                if (share > oneShare + 1e-9 || (Math.abs(share - oneShare) <= 1e-9 && airMaxLen < oneMaxLen)) { oneShare = share; oneA = a; oneMaxLen = airMaxLen }
            }
            a += 5.0
        }
        return (if (outward && !spansAir && holdsAir) oneA else bestA) to bestScore
    }
}
