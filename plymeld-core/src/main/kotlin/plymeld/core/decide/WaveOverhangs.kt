package plymeld.core.decide

import plymeld.mesh.TriangleSoup
import java.util.Locale

/**
 * Wave overhangs as a way of laying an overhang region over air, beside support and as laid
 * (plan.faces.under.technique = "wave_overhang" lays them: the planner grows each flat layer's area over air from the
 * supported material beside it, WaveFronts). Per overhang region of support's survey ([Overhangs.survey]) the search
 * chooses support or the underside's own way: with wave overhangs on, a region they reach whole is laid with them, its
 * droop a share of as laid's ([droopShare]) and its beads' time counted; a region beyond their reach is weighed as laid.
 * The switch on (plan.support.enabled = true) gives support only to the regions nothing else lays: a region the waves reach
 * gets none. [reachMm] and [droopShare] are bundled placeholders until the filament plate's wave shelves measure them per filament (their sources say which).
 */
class WaveWay(
    /** plan.technique.wave_overhang.reach (mm): how far the fronts hold out from the material they grow from. */
    val reachMm: Double,
    /** plan.technique.wave_overhang.droop_share: the share of as laid's droop left under waves (0 = holds like support, 1 = no better than as laid). */
    val droopShare: Double,
    /** plan.technique.wave_overhang.spacing (mm) and .speed (mm/s): the beads' time over an area. */
    val spacingMm: Double, val speedMmS: Double,
    /** plan.technique.wave_overhang.neck.min (mm): the planner cuts an area over air narrower than this, and grows no front in it. */
    val neckMm: Double,
    /** plan.faces.under.from / .to (mm from the object's bottom): the layers the underside technique is laid on; null = no bound. */
    val fromMm: Double? = null, val toMm: Double? = null,
    /** Where the values came from, for the decision's facts. */
    val source: String = "",
) {
    init {
        require(reachMm > 0) { "plan.technique.wave_overhang.reach must be above 0 (was $reachMm mm)" }
        require(droopShare in 0.0..1.0) { "plan.technique.wave_overhang.droop_share must be from 0 to 1 (was $droopShare)" }
        require(spacingMm > 0 && speedMmS > 0) { "wave overhangs' spacing ($spacingMm mm) and speed ($speedMmS mm/s) must be positive" }
    }

    /** The beads' time over [areaMm2] (s): its area over the bead spacing, at the technique's speed (the quick estimate of any line fill). */
    fun timeS(areaMm2: Double): Double = areaMm2 / spacingMm / speedMmS

    val words: String get() = "wave overhangs (plan.faces.under.technique = \"wave_overhang\"): a region they reach whole, its farthest point over air at most " +
        "%s mm from the material they grow from (plan.technique.wave_overhang.reach) and every layer's area over air at least %s mm across (.neck.min), ".format(Locale.ROOT, Control.fmt(reachMm), Control.fmt(neckMm)) +
        "is laid with them, leaving %s of its droop (.droop_share), its beads at %s mm apart and %s mm/s (.spacing, .speed); a region beyond their reach is weighed as laid; %s"
            .format(Locale.ROOT, Control.fmt(droopShare), Control.fmt(spacingMm), Control.fmt(speedMmS), source)
}

/** Which overhang regions wave overhangs reach whole ([WaveWay]). */
object WaveReach {
    /**
     * Why wave overhangs do not lay region [r] of the posed model [p] (bounds [b]) whole at layers [layerMm] thick, or null
     * when they do. They lay it when:
     *
     * - it lies within the layers the underside technique is laid on ([WaveWay.fromMm], [WaveWay.toMm]);
     * - its box is at least [WaveWay.neckMm] across both ways (the planner cuts a narrower area over air and grows nothing in it);
     * - each sloped face's area over air on a layer ([OverhangRegion.advanceMinMm], [OverhangRegion.advanceMaxMm]: the layer's
     *   height over the face's slope) is at least the neck across and within the reach;
     * - each reading of the region's layer over air ([Cantilever.readings]: its lowest layer above the first, and each level
     *   face of it higher up, [areas] the model's cross-sections there) is anchored on one side only (a span between two
     *   supports stays a bridge either way), its farthest point at least the neck and at most the reach from the section below.
     *
     * Read on the region's box, as support's survey and the cantilever check read it: what lies within the box at those
     * heights is the region's.
     */
    fun whyNot(p: TriangleSoup, b: DoubleArray, r: OverhangRegion, layerMm: Double, w: WaveWay, areas: (Collection<Double>) -> Map<Double, Cantilever.Area> = { Cantilever.areas(p, it) }): String? {
        val g = r.region
        if (w.fromMm != null && g.fromMm < w.fromMm - 1e-9) return "it starts below plan.faces.under.from (%s mm)".format(Locale.ROOT, Control.fmt(w.fromMm))
        if (w.toMm != null && g.toMm > w.toMm + 1e-9) return "it ends above plan.faces.under.to (%s mm)".format(Locale.ROOT, Control.fmt(w.toMm))
        if (minOf(g.x1 - g.x0, g.y1 - g.y0) < w.neckMm - 1e-9) return "it is narrower than the waves' narrowest area over air, %s mm (plan.technique.wave_overhang.neck.min)".format(Locale.ROOT, Control.fmt(w.neckMm))
        if (!r.advanceMinMm.isNaN() && r.advanceMinMm < w.neckMm - 1e-9)
            return "a sloped face's area over air on a layer is %.2f mm across, under the waves' narrowest, %s mm (plan.technique.wave_overhang.neck.min)".format(Locale.ROOT, r.advanceMinMm, Control.fmt(w.neckMm))
        if (!r.advanceMaxMm.isNaN() && r.advanceMaxMm > w.reachMm + 1e-9)
            return "a sloped face steps out %.2f mm a layer, past the waves' reach, %s mm (plan.technique.wave_overhang.reach)".format(Locale.ROOT, r.advanceMaxMm, Control.fmt(w.reachMm))
        if (layerMm <= 0) return null
        val reads = Cantilever.readings(r, layerMm).filter { layerMm > 0 && it.fromMm >= layerMm - 1e-9 }
        if (reads.isEmpty()) return null
        val at = areas(reads.flatMap { listOf(Cantilever.belowZ(b, it, layerMm), Cantilever.layerZ(b, it, layerMm)) })
        for (g1 in reads) {
            val reach = Cantilever.reach(at.getValue(Cantilever.layerZ(b, g1, layerMm)), at.getValue(Cantilever.belowZ(b, g1, layerMm)), b, g1) ?: continue
            val where = reach.layerWords(g)
            if (reach.reachMm.isInfinite()) return "$where has nothing under it to grow from"
            if (reach.bridged) return "$where is a span between two supports (a bridge either way)"
            if (reach.reachMm > w.reachMm + 1e-9) return "$where reaches %.1f mm over air, past the waves' reach, %s mm (plan.technique.wave_overhang.reach)".format(Locale.ROOT, reach.reachMm, Control.fmt(w.reachMm))
            if (reach.reachMm < w.neckMm - 1e-9) return "$where reaches %.2f mm over air, under the waves' narrowest area, %s mm (plan.technique.wave_overhang.neck.min)".format(Locale.ROOT, reach.reachMm, Control.fmt(w.neckMm))
        }
        return null
    }

    /**
     * [regions] (one plan's survey) with what wave overhangs do with each ([OverhangRegion.withWaves]): [layerOf] the layer
     * height each is read at. A region the waves reach whole is still not theirs where its box overlaps the box of a region
     * they do not reach, at its heights: support is confined to and kept out of boxes (plymeld.core.Supports.Regions), which
     * cannot tell the two apart, so both get support.
     */
    fun of(p: TriangleSoup, b: DoubleArray, regions: List<OverhangRegion>, layerOf: (OverhangRegion) -> Double, w: WaveWay): List<OverhangRegion> {
        // every reading's cross-sections in one sweep of the model (Cantilever.areas keeps them by model and height)
        val wanted = regions.flatMap { r -> val h = layerOf(r); Cantilever.readings(r, h).filter { h > 0 && it.fromMm >= h - 1e-9 }.flatMap { listOf(Cantilever.belowZ(b, it, h), Cantilever.layerZ(b, it, h)) } }
        val cut = if (wanted.isEmpty()) emptyMap() else Cantilever.areas(p, wanted)
        val why = regions.map { r -> whyNot(p, b, r, layerOf(r), w) { zs -> zs.associateWith { cut[it] ?: Cantilever.areas(p, listOf(it)).getValue(it) } } }
        return regions.mapIndexed { i, r ->
            val no = why[i] ?: regions.indices.firstOrNull { j -> j != i && why[j] != null && r.region.overlaps(regions[j].region) }
                ?.let { j -> "its box overlaps ${regions[j].id}'s, which the waves do not reach (support's boxes cannot tell the two apart)" }
            if (no == null) r.withWaves(true, "wave overhangs reach it whole: laid with them, ${Control.fmt(w.droopShare)} of its droop left (plan.technique.wave_overhang.droop_share), " +
                "their beads %.0f s".format(Locale.ROOT, w.timeS(r.areaMm2)), w.timeS(r.areaMm2))
            else r.withWaves(false, "wave overhangs do not reach it whole: $no", 0.0)
        }
    }
}
