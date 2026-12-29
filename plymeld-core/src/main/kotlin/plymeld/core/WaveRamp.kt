package plymeld.core

import plymeld.model.SliceSettings
import plymeld.program.Extrude
import plymeld.program.Step

/**
 * The flat layers over a wave overhang, laid slowly over its beads and back to the usual speeds over a few layers: the layer
 * right over the beads at its cover's speed (plan.technique.wave_overhang.cover.speed) and acceleration
 * (.cover.acceleration), its walls over the beads as its fill ([WaveCover], whose lines are at both by their feature); each
 * layer after it at an arched bridge's next speed over air (plan.technique.bridge.ramp_speeds, ramp_growth: the ones above the
 * cover's), at the usual acceleration. A segment is over the beads where its middle lies within a bead's width of one; the
 * nearest wave layer below decides, and the rest of the layer is at its usual speeds. [layers]: the planned layers with their
 * paths. A slice's layers and the filament plate's wave shelves are both laid with it.
 */
class WaveRamp(val layers: List<LayerPlanOut>) {
    private val beads: Map<Int, List<ToolPath>> = layers.associate { l -> l.index to l.paths.filter { it.feature == Feature.WAVE } }.filterValues { it.isNotEmpty() }

    /** [out], layer [index]'s steps, with each segment over the wave beads of the layers below at its speed and acceleration. */
    fun lay(index: Int, st: SliceSettings, out: MutableList<Step>) {
        // no beads (the surface technique off): nothing to ramp over, and its values are not read (a setup without them has none)
        if (beads.isEmpty()) return
        val ramp = speeds(st)
        val below = (1..ramp.size).mapNotNull { d -> beads[index - d]?.let { d to it } }
        if (below.isEmpty()) return
        val grids = below.map { (d, paths) -> d to SegmentGrid(paths, st.nozzleDiameterUm) }
        for (i in out.indices) {
            val e = out[i] as? Extrude ?: continue
            // the cover's lines, over the beads and onto what they start from, at the cover's values throughout
            if (e.feature == Feature.COVER.label) continue
            // a wave bead is laid beside the last one, over air, whatever lies further below: its own speed
            if (e.feature == Feature.WAVE.label) continue
            // ironing's own speed where that is the lower
            val most = if (e.feature == Feature.IRONING.label) st.ironingSpeed else Double.POSITIVE_INFINITY
            val m = e.xy.size / 2
            val over = IntArray(if (e.closed) m else m - 1) { k ->
                val j = (k + 1) % m
                val mx = (e.xy[2 * k] + e.xy[2 * j]) / 2; val my = (e.xy[2 * k + 1] + e.xy[2 * j + 1]) / 2
                grids.firstOrNull { it.second.near(mx, my) }?.first ?: 0
            }
            if (over.all { it == 0 }) continue
            val slow = e.withSegmentSpeeds(DoubleArray(over.size) { k -> if (over[k] == 0) Double.NaN else minOf(ramp[over[k] - 1], most) })
            // its own acceleration where that is the lower already
            val own = if (e.feature in VISIBLE || (e.feature == Feature.INNER_WALL.label && st.innerWallsAsVisible)) st.visibleAccel else st.defaultAccel
            out[i] = if (over.none { it == 1 } || st.waveCoverAccel >= own) slow else slow.withAccelMax(DoubleArray(over.size) { k -> if (over[k] == 1) st.waveCoverAccel else Double.NaN })
        }
    }

    /** The segments of [paths], bucketed on a grid of [reachUm] cells: whether a point lies within [reachUm] of one. */
    private class SegmentGrid(paths: List<ToolPath>, private val reachUm: Long) {
        private val cells = HashMap<Long, MutableList<LongArray>>()
        private fun key(cx: Long, cy: Long) = cx * 1_000_003L + cy
        init {
            for (p in paths) {
                val m = p.xy.size / 2
                val count = if (p.closed) m else m - 1
                for (k in 0 until count) {
                    val j = (k + 1) % m
                    val seg = longArrayOf(p.xy[2 * k], p.xy[2 * k + 1], p.xy[2 * j], p.xy[2 * j + 1])
                    val x0 = Math.floorDiv(minOf(seg[0], seg[2]) - reachUm, reachUm); val x1 = Math.floorDiv(maxOf(seg[0], seg[2]) + reachUm, reachUm)
                    val y0 = Math.floorDiv(minOf(seg[1], seg[3]) - reachUm, reachUm); val y1 = Math.floorDiv(maxOf(seg[1], seg[3]) + reachUm, reachUm)
                    for (cx in x0..x1) for (cy in y0..y1) cells.getOrPut(key(cx, cy)) { ArrayList() } += seg
                }
            }
        }
        fun near(x: Long, y: Long): Boolean {
            val list = cells[key(Math.floorDiv(x, reachUm), Math.floorDiv(y, reachUm))] ?: return false
            val r2 = reachUm.toDouble() * reachUm
            return list.any { s ->
                val dx = (s[2] - s[0]).toDouble(); val dy = (s[3] - s[1]).toDouble()
                val len2 = dx * dx + dy * dy
                val t = if (len2 == 0.0) 0.0 else (((x - s[0]) * dx + (y - s[1]) * dy) / len2).coerceIn(0.0, 1.0)
                val px = s[0] + t * dx - x; val py = s[1] + t * dy - y
                px * px + py * py <= r2
            }
        }
    }

    companion object {
        /** The features laid at the visible lines' acceleration (the writer's). */
        private val VISIBLE = setOf(Feature.OUTER_WALL.label, Feature.TOP.label, Feature.BOTTOM.label)

        /** The speeds over the beads by layer above them (mm/s): the cover's, then an arched bridge's ramp from there, each faster than the cover's. */
        fun speeds(st: SliceSettings): List<Double> = listOf(st.waveCoverSpeed) + st.bridgeRamp(st.waveCoverSpeed).filter { it > st.waveCoverSpeed }
    }
}
