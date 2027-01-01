package plymeld.core.check

import java.util.Locale

/**
 * The pre-print check's support-clearance rule (ModelCheck): support laid closer to the model than its gaps bonds to it, and
 * comes off with a piece of the model or not at all. Read from the g-code's lines alone, the model's and support's, each a
 * bead as wide as the file says, each move of a line of varying width as wide as its own plastic over its own length, on every
 * layer that lays support:
 *
 *  - beside: the model's nearest line on the same layer, from the edge of its bead to the edge of support's, is at least the
 *    side gap away ([SupportStandingCheck.Reach.sideGapMm]);
 *  - over: no line of the model lies over support's bead on a layer whose bottom is less than the top gap over support's top
 *    ([SupportStandingCheck.Reach.topGapMm]), whichever part of the model it belongs to;
 *  - under: none lies under it on a layer whose top is less than the bottom gap under support's bottom
 *    ([SupportStandingCheck.Reach.bottomGapMm]).
 *
 * A wave overhang's bead is round, as wide as it is thick, laid in the air: read as such ([SupportStandingCheck.Reach.waveThickMm]),
 * it hangs under its own layer, over support's bead by as much less, or, where it reaches down into support's layer, beside it.
 *
 * A gap set to 0 (support laid touching) is not judged. An object read in warped space (one with curved layers, a lifted
 * bridge's frame) is not judged on any of its layers, as by the support-standing rule: a height there is not the print's. Nor is
 * support judged beside the model where the model's lines may lie as far off its outline as the side gap (a fuzzy skin
 * that thick): the gap is kept from the outline, and the lines cannot tell a gap kept from one that was not; over and under it is, where support's
 * bead and the model's lie over each other by more than that. What is not judged is said ([unjudged]).
 *
 * Reported ([ModelCheck.Result.said], one line for the file it reads), not refused: such a file prints, its support only harder to
 * take off, and a value set in the config (a line wider than its outline, say) can bring the two closer than the planner
 * reads them.
 */
object SupportClearanceCheck {
    /** One side of the rule: how much support line is [shortMm] too close, on [layers] layers, and the [nearestMm] of it (its middle [x], [y], its layer's [z]); mm. */
    class Side(val shortMm: Double, val layers: Int, val nearestMm: Double, val x: Double, val y: Double, val z: Double) {
        companion object { val NONE = Side(0.0, 0, Double.NaN, Double.NaN, Double.NaN, Double.NaN) }
    }

    /** The rule's reading: [supportMm] of support and interface line in all, and what of it lies too close [beside], [over], and [under] it. */
    class Reading(val supportMm: Double, val beside: Side, val over: Side, val under: Side) {
        val shortMm: Double get() = beside.shortMm + over.shortMm + under.shortMm
    }

    /** How long a piece of a support line is read as one point (mm): a quarter of the narrowest line laid, a geometric resolution, not a print value. plymeld's choice. */
    private const val PIECE_MM = 0.1
    /** The file's rounding of X, Y, and Z (0.001 mm), a few times over (mm): the allowance on every distance. plymeld's choice. */
    private const val ROUND_MM = 0.005

    private const val BESIDE = 0; private const val OVER = 1; private const val UNDER = 2

    /** A layer's part of the reading: by side, the length too close, the nearest, and its middle. */
    private class Layer { val short = DoubleArray(3); val near = DoubleArray(3) { Double.MAX_VALUE }; val at = Array(3) { DoubleArray(2) } }

    /** Lines of the model near support: their moves, each one's [half] width, and its [ends] ([ModelCheck.Grid.nearestPlastic]); mm. */
    private class Lines(val grid: ModelCheck.Grid, val half: DoubleArray, val ends: DoubleArray) { val widest = half.max() }

    /**
     * [sf]'s support lines read against [r]'s gaps; null when it lays none, or is read in warped space ([unjudged]). [moveMm]: how far
     * the model's lines may lie outside the outline support was kept from (the slicing tolerance, fuzzy skin), mm.
     */
    internal fun read(sf: ModelCheck.Surface, r: SupportStandingCheck.Reach, moveMm: Double): Reading? {
        val layers = sf.layerLines
        if (layers.none { it.support.isNotEmpty() } || sf.thickness != null) return null
        val tol = ROUND_MM + moveMm
        // by height: a support column laid before the model's layers beside it is read in its place
        val byZ = layers.indices.sortedBy { layers[it].z }
        val zs = DoubleArray(byZ.size) { layers[byZ[it]].z }
        /** The first layer, by height, whose top is at least [z]. */
        fun from(z: Double): Int { var a = 0; var b = zs.size; while (a < b) { val m = (a + b) ushr 1; if (zs[m] < z) a = m + 1 else b = m }; return a }
        val thickest = layers.maxOf { it.h }
        val wave = if (layers.any { l -> l.segs.any { it.wave } }) r.waveThickMm() else 0.0
        val per = plymeld.core.Parallel.map(layers.size) { k ->
            val l = layers[k]
            if (l.support.isEmpty()) return@map null
            val bottom = l.z - l.h
            val box = doubleArrayOf(l.support.minOf { minOf(it.x0, it.x1) }, l.support.minOf { minOf(it.y0, it.y1) }, l.support.maxOf { maxOf(it.x0, it.x1) }, l.support.maxOf { maxOf(it.y0, it.y1) })
            val halfMost = l.support.maxOf { it.w } / 2
            /** The model's lines on layer [m] that may come within [reach] of this layer's support. */
            fun model(m: Int, reach: Double, waves: Boolean = false): Lines? {
                val g = reach + halfMost
                fun wide(s: ModelCheck.Seg) = if (s.wave) maxOf(s.bead, wave) else s.bead
                val all = layers[m].segs
                val near = all.indices.filter { val s = all[it]; val q = g + wide(s) / 2
                    (!waves || s.wave) &&
                    maxOf(s.x0, s.x1) >= box[0] - q && minOf(s.x0, s.x1) <= box[2] + q && maxOf(s.y0, s.y1) >= box[1] - q && minOf(s.y0, s.y1) <= box[3] + q }
                if (near.isEmpty()) return null
                // a line's own end is round by its width; where the run carries on, by the narrower of the two moves that meet there
                val ends = DoubleArray(6 * near.size)
                for ((i, k) in near.withIndex()) for (e in 0..1) { val s = all[k]; val o = all.getOrNull(if (e == 0) k - 1 else k + 1)
                    val meets = o != null && o.run == s.run && (if (e == 0) o.x1 == s.x0 && o.y1 == s.y0 else o.x0 == s.x1 && o.y0 == s.y1)
                    val at = 6 * i + 3 * e
                    ends[at] = (if (meets) minOf(wide(s), wide(o)) else wide(s)) / 2
                    if (meets) { val away = if (e == 0) -1 else 1; ends[at + 1] = away * (o.x1 - o.x0); ends[at + 2] = away * (o.y1 - o.y0) } }
                return Lines(ModelCheck.Grid(near.map { val s = all[it]; doubleArrayOf(s.x0, s.y0, s.x1, s.y1) }), DoubleArray(near.size) { wide(all[near[it]]) / 2 }, ends)
            }
            // each layer of the model near enough to matter: which side of support it is on, and its distance (mm)
            class Near(val side: Int, val mm: Double, val lines: Lines)
            val nears = ArrayList<Near>()
            // (up to a layer whose bottom may still lie within the gap: a thick layer's top is as much higher)
            for (q in from(bottom - r.bottomGapMm - 1e-6) until from(l.z + r.topGapMm + maxOf(thickest, wave) + 1e-6)) {
                val m = byZ[q]; val o = layers[m]
                val up = o.z - o.h - l.z; val down = bottom - o.z
                // a wave bead on a layer over support's: from its own underside, and beside support where that lies lower than its top
                if (up >= -1e-6 && wave > o.h) { val hangs = o.z - wave - l.z
                    if (hangs < r.topGapMm - ROUND_MM) model(m, 0.0, waves = true)?.let { nears += Near(OVER, maxOf(0.0, hangs), it) }
                    if (hangs < -ROUND_MM && r.sideGapMm > tol) model(m, r.sideGapMm, waves = true)?.let { nears += Near(BESIDE, Double.NaN, it) } }
                if (up >= -1e-6 && up < r.topGapMm - ROUND_MM) model(m, 0.0)?.let { nears += Near(OVER, maxOf(0.0, up), it) }
                else if (down >= -1e-6 && down < r.bottomGapMm - ROUND_MM) model(m, 0.0)?.let { nears += Near(UNDER, maxOf(0.0, down), it) }
                else if (Math.abs(o.z - l.z) < 1e-6 && r.sideGapMm > tol) model(m, r.sideGapMm)?.let { nears += Near(BESIDE, Double.NaN, it) }
            }
            if (nears.isEmpty()) return@map null
            val out = Layer()
            for (s in l.support) {
                val len = Math.hypot(s.x1 - s.x0, s.y1 - s.y0)
                val n = maxOf(1, Math.ceil(len / PIECE_MM).toInt())
                for (i in 0 until n) {
                    val x = s.x0 + (s.x1 - s.x0) * (i + 0.5) / n; val y = s.y0 + (s.y1 - s.y0) * (i + 0.5) / n
                    var hit = 0
                    for (o in nears) {
                        val reach = (if (o.side == BESIDE) r.sideGapMm else 0.0) + s.w / 2
                        // from support's bead edge to the model's (below 0: over each other)
                        val apart = o.lines.grid.nearestPlastic(x, y, reach + o.lines.widest, o.lines.half, o.lines.ends) - s.w / 2
                        val mm = if (o.side == BESIDE) apart.takeIf { it < r.sideGapMm - tol } else o.mm.takeIf { apart < -tol }
                        if (mm == null) continue
                        // (a piece under or over several layers counts once)
                        if (hit and (1 shl o.side) == 0) out.short[o.side] += len / n
                        hit = hit or (1 shl o.side)
                        if (mm < out.near[o.side]) { out.near[o.side] = mm; out.at[o.side][0] = x; out.at[o.side][1] = y }
                    }
                }
            }
            out
        }
        fun side(i: Int): Side {
            val on = per.indices.filter { per[it] != null && per[it]!!.short[i] > 0 }
            if (on.isEmpty()) return Side.NONE
            val worst = on.minBy { per[it]!!.near[i] }
            return per[worst]!!.let { Side(on.sumOf { k -> per[k]!!.short[i] }, on.size, it.near[i], it.at[i][0], it.at[i][1], layers[worst].z) }
        }
        return Reading(layers.sumOf { l -> l.support.sumOf { Math.hypot(it.x1 - it.x0, it.y1 - it.y0) } }, side(BESIDE), side(OVER), side(UNDER))
    }

    /**
     * What of the rule was not read for [sf]'s support, and why, in the words the check says it by; null where all of it was, or no
     * support is laid. [r] and [moveMm] as [read] takes them.
     */
    internal fun unjudged(sf: ModelCheck.Surface, r: SupportStandingCheck.Reach, moveMm: Double): String? = when {
        sf.layerLines.none { it.support.isNotEmpty() } -> null
        sf.thickness != null -> "support: what it rests on and its gaps from the model were not checked: with curved layers or a lifted bridge the object is read in warped space, where a height is not the print's"
        r.sideGapMm > 0 && r.sideGapMm <= ROUND_MM + moveMm -> "support: its gap of ${f(r.sideGapMm, 3)} mm beside the model was not checked: the model's lines may lie up to " +
            "${f(moveMm, 3)} mm off its outline (the fuzzy skin's thickness and the slicing tolerance), as far as the gap; over and under the model it was, where the two lie over each other by more than that"
        else -> null
    }

    /** The rule's words for [reading] by [r], or null when nothing is too close. */
    internal fun said(reading: Reading, r: SupportStandingCheck.Reach): String? {
        if (reading.shortMm <= 0.0) return null
        fun part(s: Side, what: String) = if (s.shortMm <= 0) null else
            "${f(s.shortMm, 1)} mm $what (on ${s.layers} layer(s); the nearest ${f(maxOf(0.0, s.nearestMm), 3)} mm, at ${f(s.x, 2)}, ${f(s.y, 2)} on the layer at z ${f(s.z, 3)})"
        val parts = listOfNotNull(
            part(reading.over, "with less than ${f(r.topGapMm, 3)} mm of empty layers between it and the model over it"),
            part(reading.beside, "less than ${f(r.sideGapMm, 3)} mm beside the model, edge to edge"),
            part(reading.under, "with less than ${f(r.bottomGapMm, 3)} mm of empty layers between it and the model under it"))
        return "support: laid closer to the model than its gaps, so it may not come off cleanly: of its ${f(reading.supportMm, 1)} mm of lines, " + parts.joinToString("; ")
    }

    /**
     * The layer of the first side found too close ([said]'s order) drawn into [imagesDir] (unless another rule drew that
     * layer): the model's outline on it, its lines, and the nearest place marked, framed on it.
     */
    internal fun picture(sf: ModelCheck.Surface, reading: Reading, problem: String, imagesDir: java.nio.file.Path) {
        val s = listOf(reading.over, reading.beside, reading.under).firstOrNull { it.shortMm > 0 } ?: return
        val k = sf.layerLines.indexOfFirst { Math.abs(it.z - s.z) < 1e-6 && it.support.isNotEmpty() }
        if (k < 0) return
        val layer = sf.layerLines[k]
        val file = imagesDir.resolve("z%07.3f.png".format(Locale.ROOT, layer.z))
        if (java.nio.file.Files.exists(file)) return
        val lines = (layer.segs + layer.support).map { doubleArrayOf(it.x0, it.y0, it.x1, it.y1, it.w, if (it.wall) 1.0 else 0.0) }
        ModelCheckPlot.write(file, problem, sf.loops(k), lines, emptyList(), listOf(doubleArrayOf(s.x, s.y)), s.x, s.y, "support line too close to the model")
    }

    private fun f(v: Double, d: Int) = String.format(Locale.ROOT, "%.${d}f", v)
}
