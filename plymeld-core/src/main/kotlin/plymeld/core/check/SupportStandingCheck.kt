package plymeld.core.check

import plymeld.model.SliceSettings
import java.util.Locale

/**
 * The pre-print check's support-standing rule (ModelCheck): support is plastic like any other, and a support line laid
 * over nothing holds nothing up. Read from the g-code's support and interface lines, layer by layer from the bed up
 * (by height, so a support column laid before the model's layers beside it is read in its place):
 *
 *  - a point of a support line is held where its bead, across the line, lies over held support of the layer below (one
 *    whose top is this layer's bottom) or within the filament's overhang step past it ([Reach.stepMm]): each edge of the
 *    bead within the step past a held line's bead, the two edges not necessarily over the same line (a line laid in the
 *    groove between two lines rests on both); on the first layer (on the bed); or over the model: each edge within the
 *    side gap and the step of the model's cut under the layer, or its middle over a top of the model no further under
 *    the layer's bottom than the bottom gap puts it (support standing on the model across its gap): the gap is whole
 *    layers left out, so down to the first layer whose top lies at least the gap under the line, and half that layer more,
 *    the most a sloped top lies under the layer it is laid as. A line resting on unheld support is unheld;
 *  - a bridge: a stretch of a line unheld between two held stretches of the same run, no longer than the support's
 *    spacing ([Reach.bridgeMm]), counts as held: it spans the gap between the lines under it, as an interface line spans
 *    the body's.
 *
 * Read at each piece's middle, across the line, the rule reads a line's bead as the area reading (plymeld.core.SupportStanding)
 * reads every point of it, except along the line: a run's end may hang half a line further. A run's ends are not
 * joined round a closed loop, so a stretch unheld across a loop's start reads as two cantilevered ones (an under-read).
 * A layer read in warped space (a curved layer, a lifted bridge's frame) is not judged.
 *
 * Reported ([ModelCheck.Result.said], one line for the file it reads: the total, and the layer with the most), not
 * refused: the reading under-reads in places (a loop's start, above), so a refusal could refuse support that stands.
 */
object SupportStandingCheck {
    /**
     * What a support line may rest on, mm: [stepMm], the filament's overhang step (plymeld.model.Overhang.stepMm);
     * [bridgeMm], the longest stretch held at both ends that counts as held (plan.support.spacing, the gap between the
     * support's lines); [sideGapMm], the gap support keeps from the model's side (plan.support.gap.side, unset: a support
     * line); [bottomGapMm], the gap under support standing on the model (plymeld.core.Supports.Gap.bottom, its keptUm);
     * [topGapMm], the gap over support, which the support-clearance rule reads with the other two ([SupportClearanceCheck];
     * Supports.Gap.top; 0: none kept); [waveThickMm], how thick a wave overhang's bead is, which hangs under its own layer
     * (plymeld.core.Beyond.waveThickUm; asked only of a file with waves over support; 0: as thick as its layer).
     */
    class Reach(val stepMm: Double, val bridgeMm: Double, val sideGapMm: Double, val bottomGapMm: Double, val topGapMm: Double = 0.0, val waveThickMm: () -> Double = { 0.0 }) {
        companion object {
            /** The reach [s]'s values give, as the planner reads them. */
            fun of(s: SliceSettings) = Reach(s.overhang.stepMm, s.supportBaseSpacingUm / 1000.0, (s.supportXyUm ?: s.supportWidthUm) / 1000.0,
                plymeld.core.Supports.Gap.bottom(s).keptUm(s.layerHeightUm) / 1000.0,
                plymeld.core.Supports.Gap.top(s).keptUm(s.layerHeightUm) / 1000.0) { plymeld.core.Beyond.waveThickUm(s) / 1000.0 }
        }
    }

    /**
     * The rule's reading: [supportMm] of support and interface line in all, [unheldMm] of it on nothing, on [unheldLayers]
     * layers; the layer with the most ([worstZ], its [worstMm], the middles of its unheld pieces [worstPoints], x and y in
     * turn) and its longest unheld stretch ([stretch]: where it starts and ends, x0, y0, x1, y1,
     * its length; mm). [worstZ] NaN: nothing unheld.
     */
    class Reading(val supportMm: Double, val unheldMm: Double, val unheldLayers: Int, val worstZ: Double, val worstMm: Double, val stretch: DoubleArray,
                  val worstPoints: DoubleArray = DoubleArray(0))

    /**
     * How long a piece of a support line is read as one point (mm): a twentieth of a millimetre, finer than the step any
     * filament holds a line out by, a geometric resolution, not a print value. plymeld's choice.
     */
    private const val PIECE_MM = 0.05
    /** The file's rounding of X, Y, and Z (0.001 mm), a few times over (mm): the allowance on every reach. plymeld's choice. */
    private const val ROUND_MM = 0.005

    /** One layer's support lines cut into pieces: each piece's ends (x0, y0, x1, y1), half width, and its run. */
    private class Pieces(val z: Double, val h: Double, val xy: DoubleArray, val half: DoubleArray, val run: IntArray, val onModel: BooleanArray) {
        val size get() = half.size
        fun len(i: Int) = Math.hypot(xy[4 * i + 2] - xy[4 * i], xy[4 * i + 3] - xy[4 * i + 1])
    }

    /** [sf]'s support lines read by [r]; null when it lays none, or is read in warped space. */
    internal fun read(sf: ModelCheck.Surface, r: Reach): Reading? {
        val tol = ROUND_MM
        val layers = sf.layerLines
        if (layers.none { it.support.isNotEmpty() } || sf.thickness != null) return null
        // the layers' thicknesses by their tops (µm): the stack a line across the bottom gap is read down through
        val tops = HashMap<Long, Long>().apply { for (l in layers) merge(Math.round(l.z * 1000), Math.round(l.h * 1000), ::maxOf) }
        // each layer's pieces, and whether the bed or the model holds each (the layers in parallel)
        val per = plymeld.core.Parallel.map(layers.size) { k -> pieces(sf, k, r, tol, tops).also { if (it != null) sf.release(k) } }
        // bottom up by height: each layer's held stretches as a grid, by its top (µm)
        val heldAt = HashMap<Long, MutableList<DoubleArray>>()
        val grids = HashMap<Long, Pair<ModelCheck.Grid, DoubleArray>>()
        fun gridAt(key: Long): Pair<ModelCheck.Grid, DoubleArray>? = grids[key] ?: heldAt[key]?.let { segs ->
            Pair(ModelCheck.Grid(segs.map { doubleArrayOf(it[0], it[1], it[2], it[3]) }), DoubleArray(segs.size) { segs[it][4] }).also { grids[key] = it }
        }
        var all = 0.0; var unheld = 0.0; var layersUnheld = 0
        var worstZ = Double.NaN; var worstMm = 0.0; var stretch = DoubleArray(5); var worstPoints = DoubleArray(0)
        for (k in per.indices.filter { per[it] != null }.sortedBy { per[it]!!.z }) {
            val p = per[k]!!
            val below = gridAt(Math.round((p.z - p.h) * 1000))
            val reachMax = (below?.second?.maxOrNull() ?: 0.0) + r.stepMm + tol
            // both edges of the bead across the line within the step past a held bead below (not necessarily the same one)
            val held = BooleanArray(p.size) { i ->
                p.onModel[i] || below != null && edges(p.xy, i, p.half[i]).all { q -> below.first.nearest(q[0], q[1], reachMax, below.second) <= r.stepMm + tol }
            }
            // the bridges: a stretch unheld between two held ones of the same run, no longer than the support's spacing
            var i = 0
            while (i < p.size) {
                if (held[i]) { i++; continue }
                var e = i; var len = 0.0
                while (e < p.size && !held[e] && p.run[e] == p.run[i]) { len += p.len(e); e++ }
                val boundedBefore = i > 0 && p.run[i - 1] == p.run[i] && held[i - 1]
                val boundedAfter = e < p.size && p.run[e] == p.run[i] && held[e]
                if (boundedBefore && boundedAfter && len <= r.bridgeMm + tol) for (j in i until e) held[j] = true
                i = e
            }
            // what is left on nothing, and this layer's held stretches for the layer above
            var here = 0.0; var longest = DoubleArray(5); var points = 0
            i = 0
            while (i < p.size) {
                val e0 = i; var len = 0.0
                while (i < p.size && held[i] == held[e0] && p.run[i] == p.run[e0]) { len += p.len(i); i++ }
                all += len
                if (held[e0]) {
                    // one held segment a straight stretch: pieces of one line in a row, each continuing the one before in line
                    var s = e0
                    while (s < i) {
                        var t = s + 1
                        while (t < i && inLine(p, s, t)) t++
                        heldAt.getOrPut(Math.round(p.z * 1000)) { ArrayList() }.add(doubleArrayOf(p.xy[4 * s], p.xy[4 * s + 1], p.xy[4 * (t - 1) + 2], p.xy[4 * (t - 1) + 3], p.half[s]))
                        s = t
                    }
                } else {
                    here += len; points += i - e0
                    if (len > longest[4]) longest = doubleArrayOf(p.xy[4 * e0], p.xy[4 * e0 + 1], p.xy[4 * (i - 1) + 2], p.xy[4 * (i - 1) + 3], len)
                }
            }
            if (here > 0) {
                unheld += here; layersUnheld++
                if (here > worstMm) {
                    worstMm = here; worstZ = p.z; stretch = longest
                    worstPoints = DoubleArray(2 * points).also { pts -> var at = 0
                        for (j in 0 until p.size) if (!held[j]) { pts[at++] = (p.xy[4 * j] + p.xy[4 * j + 2]) / 2; pts[at++] = (p.xy[4 * j + 1] + p.xy[4 * j + 3]) / 2 } }
                }
            }
        }
        return Reading(all, unheld, layersUnheld, worstZ, worstMm, stretch, worstPoints)
    }

    /** The two edges of piece [i]'s bead across its middle, [half] a width either side of its center line (x, y each). */
    private fun edges(xy: DoubleArray, i: Int, half: Double): List<DoubleArray> {
        val x0 = xy[4 * i]; val y0 = xy[4 * i + 1]; val x1 = xy[4 * i + 2]; val y1 = xy[4 * i + 3]
        val mx = (x0 + x1) / 2; val my = (y0 + y1) / 2
        val len = Math.hypot(x1 - x0, y1 - y0)
        if (len == 0.0) return listOf(doubleArrayOf(mx, my))
        val nx = -(y1 - y0) / len * half; val ny = (x1 - x0) / len * half
        return listOf(doubleArrayOf(mx + nx, my + ny), doubleArrayOf(mx - nx, my - ny))
    }

    /** Whether piece [t] continues piece [s]'s line: it starts where the one before it ends, in [s]'s direction. */
    private fun inLine(p: Pieces, s: Int, t: Int): Boolean {
        val a = 4 * s; val b = 4 * t; val c = 4 * (t - 1)
        if (Math.abs(p.xy[b] - p.xy[c + 2]) > 1e-9 || Math.abs(p.xy[b + 1] - p.xy[c + 3]) > 1e-9) return false
        val ux = p.xy[a + 2] - p.xy[a]; val uy = p.xy[a + 3] - p.xy[a + 1]
        val vx = p.xy[b + 2] - p.xy[b]; val vy = p.xy[b + 3] - p.xy[b + 1]
        val lu = Math.hypot(ux, uy); val lv = Math.hypot(vx, vy)
        return lu > 0 && lv > 0 && Math.abs(ux * vy - uy * vx) / (lu * lv) < 1e-6 && ux * vx + uy * vy > 0
    }

    /**
     * Layer [k]'s support lines cut into pieces no longer than [PIECE_MM], each marked where the bed or the model holds it
     * (its middle within the side gap and the step of the model's cut under the layer, or over a top of the model across the
     * bottom gap, [acrossGapMm] by the layers' thicknesses [tops]); null when the layer lays no support.
     */
    private fun pieces(sf: ModelCheck.Surface, k: Int, r: Reach, tol: Double, tops: Map<Long, Long>): Pieces? {
        val l = sf.layerLines[k]
        if (l.support.isEmpty()) return null
        fun count(s: ModelCheck.Seg) = maxOf(1, Math.ceil(Math.hypot(s.x1 - s.x0, s.y1 - s.y0) / PIECE_MM).toInt())
        val total = l.support.sumOf { count(it) }
        val a = DoubleArray(4 * total); val half = DoubleArray(total); val run = IntArray(total)
        var runs = 0; var at = 0
        for ((i, s) in l.support.withIndex()) {
            if (i == 0 || Math.abs(s.x0 - l.support[i - 1].x1) > 1e-6 || Math.abs(s.y0 - l.support[i - 1].y1) > 1e-6) runs++
            val n = count(s)
            for (j in 0 until n) {
                a[4 * at] = s.x0 + (s.x1 - s.x0) * j / n; a[4 * at + 1] = s.y0 + (s.y1 - s.y0) * j / n
                a[4 * at + 2] = s.x0 + (s.x1 - s.x0) * (j + 1) / n; a[4 * at + 3] = s.y0 + (s.y1 - s.y0) * (j + 1) / n
                half[at] = s.w / 2; run[at] = runs; at++
            }
        }
        val bottom = l.z - l.h
        val onBed = bottom < 1e-6
        val model = if (onBed) null else ModelCheck.Grid.ofLoops(sf.below(k))
        val side = r.sideGapMm + r.stepMm + tol
        val across = acrossGapMm(l, r, tops) + tol
        val onModel = BooleanArray(half.size) { i ->
            val mx = (a[4 * i] + a[4 * i + 2]) / 2; val my = (a[4 * i + 1] + a[4 * i + 3]) / 2
            model == null || edges(a, i, half[i]).all { q -> model.inside(q[0], q[1]) || model.nearest(q[0], q[1], side) <= side } ||
                sf.modelTopUnder(mx, my, bottom)?.let { top -> bottom - top <= across } == true
        }
        return Pieces(l.z, l.h, a, half, run, onModel)
    }

    /**
     * How far under the bottom of layer [l] the model's top may lie and still carry a line across the bottom gap (mm): down
     * through the layers under it until their tops lie at least the gap below, and half the layer reached more (a layer is
     * the model's cut at its middle, so a sloped top lies up to half of it lower). [tops]: each layer's thickness by its top
     * (µm); a layer the file does not hold (nothing printed there) is read as thick as [l].
     */
    private fun acrossGapMm(l: ModelCheck.LayerLines, r: Reach, tops: Map<Long, Long>): Double {
        val bottom = Math.round((l.z - l.h) * 1000); val gap = Math.round(r.bottomGapMm * 1000)
        val own = maxOf(1L, Math.round(l.h * 1000))
        fun thickness(top: Long) = tops[top]?.takeIf { it > 0 } ?: own
        var top = bottom
        while (bottom - top < gap) top -= thickness(top)
        return (bottom - top + thickness(top) / 2.0) / 1000
    }

    /** The rule's words for [reading] by [r], or null when nothing stands on nothing. */
    internal fun said(reading: Reading, r: Reach): String? {
        if (reading.unheldMm <= 0.0) return null
        val s = reading.stretch
        return "support: ${f(reading.unheldMm, 1)} mm of its ${f(reading.supportMm, 1)} mm of lines rest on nothing " +
            "(no support, model, or bed under them within the filament's overhang step, ${f(r.stepMm, 2)} mm, read from the bed up; " +
            "a stretch held at both ends no longer than the support's spacing, ${f(r.bridgeMm, 2)} mm, counts as held), on ${reading.unheldLayers} layer(s); " +
            "the most on the layer at z ${f(reading.worstZ, 3)} (${f(reading.worstMm, 1)} mm), its longest stretch ${f(s[4], 2)} mm from " +
            "${f(s[0], 2)}, ${f(s[1], 2)} to ${f(s[2], 2)}, ${f(s[3], 2)}"
    }

    /**
     * The layer with the most support on nothing drawn into [imagesDir] (unless another rule drew that layer): its unheld
     * pieces marked (every fifth, a quarter of a millimetre apart), framed on where its longest stretch starts.
     */
    internal fun picture(sf: ModelCheck.Surface, reading: Reading, problem: String, imagesDir: java.nio.file.Path) {
        if (reading.worstZ.isNaN()) return
        val k = sf.layerLines.indexOfFirst { Math.abs(it.z - reading.worstZ) < 1e-6 && it.support.isNotEmpty() }
        if (k < 0) return
        val layer = sf.layerLines[k]
        val file = imagesDir.resolve("z%07.3f.png".format(Locale.ROOT, layer.z))
        if (java.nio.file.Files.exists(file)) return
        val s = reading.stretch
        val w = reading.worstPoints
        val pts = (0 until w.size / 2 step 5).map { i -> doubleArrayOf(w[2 * i], w[2 * i + 1]) }
        val lines = (layer.segs + layer.support).map { doubleArrayOf(it.x0, it.y0, it.x1, it.y1, it.w, if (it.wall) 1.0 else 0.0) }
        ModelCheckPlot.write(file, problem, sf.loops(k) + sf.below(k), lines, emptyList(), pts, s[0], s[1], "support line resting on nothing")
    }

    private fun f(v: Double, d: Int) = String.format(Locale.ROOT, "%.${d}f", v)
}
