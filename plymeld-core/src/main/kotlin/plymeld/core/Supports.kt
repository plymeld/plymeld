package plymeld.core

import plymeld.geom.Booleans
import plymeld.geom.Hatch
import plymeld.geom.Offset
import plymeld.geom.Polygon
import plymeld.geom.Polygons

/**
 * Support: a sparse body straight down under a roof of interface, plymeld's one style ([generate]).
 *
 *  1. Overhang of layer i: its outline minus the layer below grown by the filament's step: how far a
 *     line may hang past the one below (plymeld.model.Overhang: a share of the outer wall's width), whatever the
 *     layer's height (a thinner layer holds a flatter face). Every overhang it finds is supported
 *     that anything could stand under: a strip is kept only where the overhang stacked over a column's
 *     width of height around it is at least that wide ([dropSpecks]; plan.support.column.width,
 *     unset = two support lines). A sloped face is a stack of thin per-layer strips, so it is
 *     judged as its stack, never strip by strip: an opening that judges each layer's strip, which on a slope is one
 *     layer's advance wide, would drop nearly every sloped overhang; a per-line filter would drop the interface under
 *     small faces and the columns under them. What this drops: specks (a narrow engraved groove's
 *     ceiling a fraction of a line wide) and faces narrower than a column, which get no support at all. A locked spot
 *     (a region's support = "always") is never filtered: every downward face in it is supported, however little each
 *     layer steps out and however narrow, wherever a column clears the model's side gap under it ([lateRoofs]); in a box
 *     of support = "where_needed" the overhang is what it is anywhere (the step, the speck filter), and supported
 *     whatever else the plan chose; a blocked box (support = "never") gets none.
 *  2. The faces support is judged by ([Faces]): the overhang's pieces joined across the layers as the speck filter
 *     stacks them, so a sloped face's per-layer strips are one face.
 *  3. The roof and the body under it, kept clear of the model as laid, over it, beside it, and under it ([generated]).
 *
 * Whether what is generated stands and holds is read by [SupportStanding].
 */
/** [walls]: outlines printed as support loops before the lines (the body's loop, half a line in from its edge). */
class LayerSupport(val base: List<Polygon>, val interfaceTop: List<Polygon>, val interfaceBottom: List<Polygon>, val walls: List<Polygon> = emptyList())

object Supports {
    /**
     * A box support is confined to or locked in (SupportPlan): x and y in the placed frame, z from
     * the object's bottom (as the layer tops are), all µm.
     */
    class Box(val x0: Long, val x1: Long, val y0: Long, val y1: Long, val z0: Long, val z1: Long) {
        fun polygon() = Polygon(longArrayOf(x0, y0, x1, y0, x1, y1, x0, y1))
        /**
         * Whether a layer from [bottom] to [top] (µm, from the object's bottom) prints a face of the box's height range:
         * the layer holding a face is the first whose material lies above it, up to one layer above the range (a flat
         * underside is a range of no height, z0 = z1, and the layer over it starts at or above it: without the layer's
         * own height as tolerance such a spot matched no layer, and the plan's support was silently not generated).
         */
        fun spans(bottom: Long, top: Long) = bottom - (top - bottom) < z1 && z0 < top
    }

    /**
     * Where support is generated: [chosen] boxes (null = everywhere, the switch locked on): an overhang outside every box
     * gets no support; [locked] boxes: every downward face in them gets support, whether or not it needs it (the
     * user's locked spots); [blocked] boxes: no support under any face in them (a region's support = "never", or, the
     * switch on, an overhang region wave overhangs lay: TechniquePlan.waves); [needed] boxes: the overhang in them is
     * supported as in a chosen box, over a blocked one too, and where its roof would lie within the side gap it starts lower
     * as a locked box's does ([lateRoofs]) (a region's support = "where_needed").
     */
    class Regions(val chosen: List<Box>?, val locked: List<Box>, val blocked: List<Box> = emptyList(), val needed: List<Box> = emptyList()) {
        val any: Boolean get() = chosen == null || chosen.isNotEmpty() || locked.isNotEmpty() || needed.isNotEmpty()
    }

    /**
     * The body's lines: at [angleDeg] (plan.support.angle), [pitchUm] apart ([Laying.bodyPitchUm]: plan.support.spacing plus
     * the support line's width; [Laying.grid] makes one), on Hatch's global phase, so every layer's lines lie on the same
     * lines. The planner lays the body's lines by it
     * ([lines]), and [generate] keeps the body's edge beside its roof on one of them: one definition for both.
     */
    class Grid(val angleDeg: Double, val pitchUm: Long) {
        init { require(pitchUm > 0) { "the support's line pitch must be positive (was $pitchUm µm)" } }
        /** The body's lines in [region], as Hatch.indexed gives them. */
        fun lines(region: List<Polygon>): Pair<LongArray, IntArray> = Hatch.indexed(region, angleDeg, pitchUm)
    }

    class Params(
        /** How far a layer may step out beyond the one below and hold (the filament's plymeld.model.Overhang.stepMm), µm. */
        val overhangStepUm: Long,
        /** The gap kept beside the model, from its side to the nearest support line's edge (plan.support.gap.side), µm ([Clearance]). */
        val xyGapUm: Long,
        /** The gap kept over support, to every part of the model above it, µm ([Gap.top]'s [Gap.keptUm]; [Clearance]). */
        val topGapUm: Long, val interfaceTopLayers: Int,
        val interfaceBottomLayers: Int, val onPlateOnly: Boolean, val lineWidthUm: Long,
        /** Where support is generated; null = everywhere, nothing locked (as before). */
        val regions: Regions? = null,
        /** Planned inserts, by the layer laid onto each: what that layer stands on there besides the layer below (no overhang over it). */
        val covered: Map<Int, List<Polygon>> = emptyMap(),
        /** The narrowest overhang supported, µm ([dropSpecks]; also the height it is stacked over); 0 = every overhang, as before. Needs the layer tops. */
        val minWidthUm: Long = 0,
        /** The body's lines ([Grid]): the planner lays them by it, and the body's edge beside its roof is kept on one. */
        val grid: Grid,
        /** The gap kept under support standing on the model, µm ([Gap.bottom]'s [Gap.keptUm]; [clearAboveModel]); 0 = laid onto it. */
        val bottomGapUm: Long = 0,
        /** The first layer's line width, µm. */
        val firstLineWidthUm: Long = lineWidthUm,
        /** By layer, what the model lays there outside its outline ([Beyond]): support keeps its gaps from it too. */
        val beyond: Map<Int, List<Polygon>> = emptyMap(),
        /** The gap between the interface's lines, µm (plan.support.interface.spacing); null: bead contact ([Laying.interfacePitchUm]). */
        val interfaceSpacingUm: Long? = null,
    )

    /**
     * How near support may be laid to the model: the one rule its roof, its body, and its foot on the model keep, on the
     * model as laid (the object's [outlines], and what it lays outside them: [Params.beyond]) and its layer tops ([tops],
     * µm), by [p]'s gaps. Of every line of support, the whole bead:
     *
     *  - beside it, on its own layer, the model is at least the side gap from the bead's edge;
     *  - over it, whatever part of the model lies straight above, not only the face it holds up, there are at least the top
     *    gap's empty layers: under a sloped face the model steps down beside each strip of roof, and what is a gap under its
     *    own strip can be less than one under the strip beside it;
     *  - under it, over the model it stands on, there are at least the bottom gap's.
     *
     * A gap over or under is counted on the layers as they are, whatever their heights: from a layer's top to the bottom of the
     * other. An area is kept clear in two ways, for the two ways lines are laid in it: [plastic], where no part of a bead may
     * lie (an area whose lines are laid half a line inside its edge: the body, by its loop), and [middles], where no line's
     * middle may run (an area whose lines run to its edge: the interface, and the body's loop itself), half a line more.
     */
    class Clearance(private val outlines: List<List<Polygon>>, private val tops: LongArray, private val p: Params) {
        private val n = outlines.size
        /** Layer [j]'s line width, µm. */
        fun widthUm(j: Int): Long = if (j == 0) p.firstLineWidthUm else p.lineWidthUm
        /** The lowest layer over layer [j] clear of it by the top gap: its bottom at least the gap over j's top; the layer count: none. */
        fun over(j: Int): Int = overRoof(tops, j, p.topGapUm)
        /** The highest layer under layer [k] that is clear of it by the top gap: a roof under k's faces starts there; -1: none. */
        fun roofUnder(k: Int): Int = roofUnder(tops, k, p.topGapUm)

        /** The model as laid on layer [j]. */
        private fun laid(j: Int): List<Polygon> = p.beyond[j]?.let { if (outlines[j].isEmpty()) it else Booleans.union(outlines[j], it) } ?: outlines[j]
        private val sides = List(n) { j -> lazy { Offset.offset(laid(j), p.xyGapUm) } }
        /** The model on layer [j] grown by the side gap. */
        fun beside(j: Int): List<Polygon> = sides[j].value
        /** The model on the layers over layer [j] nearer than the top gap. */
        private fun above(j: Int): List<Polygon> = union(j + 1 until over(j))
        private val plastics = List(n) { j -> lazy { above(j).let { if (it.isEmpty()) beside(j) else if (beside(j).isEmpty()) it else Booleans.union(beside(j), it) } } }
        /** Where no plastic of layer [j]'s support may lie, for the model beside it and over it. */
        fun plastic(j: Int): List<Polygon> = plastics[j].value
        private val centers = List(n) { j -> lazy {
            val side = laid(j).let { if (it.isEmpty()) it else Offset.offset(it, p.xyGapUm + widthUm(j) / 2) }
            val over = above(j).let { if (it.isEmpty()) it else Offset.offset(it, widthUm(j) / 2) }
            if (over.isEmpty()) side else if (side.isEmpty()) over else Booleans.union(side, over)
        } }
        /** Where the middle of no line of layer [j]'s support may run, for the model beside it and over it: [plastic] and half a line more. */
        fun middles(j: Int): List<Polygon> = centers[j].value

        /** The model on the layers under layer [j] whose tops lie from [fromUm] to less than [toUm] below its bottom. */
        fun under(j: Int, fromUm: Long, toUm: Long): List<Polygon> {
            if (j == 0) return emptyList()
            val bottom = tops[j - 1]
            return union((j - 1 downTo 0).takeWhile { bottom - tops[it] < toUm }.filter { bottom - tops[it] >= fromUm })
        }
        /** The model a line on layer [j] stands on across the bottom gap: the layers under it down to the first whose top is the gap under it. */
        fun standsOn(j: Int): List<Polygon> = if (j == 0) emptyList() else union(j - 1 downTo maxOf(0, roofUnder(tops, j, p.bottomGapUm)))
        private fun union(ks: Iterable<Int>): List<Polygon> {
            var acc: List<Polygon> = emptyList()
            for (k in ks) laid(k).let { if (it.isNotEmpty()) acc = if (acc.isEmpty()) it else Booleans.union(acc, it) }
            return acc
        }
    }

    /** Why a face support was wanted under, or a part of it, is not held up ([Bare]). */
    enum class Why {
        /** No line of support can be laid under it, or none that anything holds up: its column is nowhere clear of the model's side, or narrower than a line. */
        NARROW,
        /** It lies too low over the model: between the gap under it and the gap over what is below there is room for interface at most, no body to lay it on. */
        LOW,
        /** Support stands under a part of it, and none can under the rest: its column has no room for a body beside the model there, and nothing under it. */
        PART,
        /** It is narrower than a column of support everywhere ([dropSpecks]): none is wanted under it. (Read by the plan for a spot nothing is laid in, not by [generated].) */
        SMALL,
        /** None of its layers steps out further than the one below holds: none is needed under it. (Read by the plan, as [SMALL].) */
        HOLDS }

    /**
     * A face support was wanted under and does not hold up, or the part of one it does not ([generated]): what of it is not
     * held by layer ([pieces]), the [whole] of it by layer, and [why].
     */
    class Bare(val pieces: Map<Int, List<Polygon>>, val why: Why, val whole: Map<Int, List<Polygon>> = pieces) {
        /** The face's bounds (µm): x0, y0, x1, y1. */
        fun bounds(): LongArray { val b = pieces.values.flatten().map { it.bounds() }
            return longArrayOf(b.minOf { it[0] }, b.minOf { it[1] }, b.maxOf { it[2] }, b.maxOf { it[3] }) }
        val areaMm2: Double get() = pieces.values.sumOf { ps -> ps.sumOf { it.signedAreaMm2() } }
    }

    /**
     * What [generated] lays: the support by [layers]; by layer, what of the faces it holds up ([faces]: what lies
     * over air there is support's, whatever else could lay it); and the faces wanted, and the parts of faces, it does not ([bare]).
     */
    class Generated(val layers: List<LayerSupport>, val faces: List<List<Polygon>>, val bare: List<Bare>)

    /** The lowest layer whose bottom lies at least [topGapUm] over the top of layer [j] ([Clearance.over]), by the layer [tops]; their count: none. */
    fun overRoof(tops: LongArray, j: Int, topGapUm: Long): Int { var k = j + 1; while (k < tops.size && tops[k - 1] - tops[j] < topGapUm) k++; return k }

    /** The highest layer whose top lies at least [topGapUm] under the bottom of layer [k] ([Clearance.roofUnder]), by the layer [tops]; -1: none. */
    fun roofUnder(tops: LongArray, k: Int, topGapUm: Long): Int { var j = k - 1; while (j >= 0 && tops[k - 1] - tops[j] < topGapUm) j--; return j }

    /**
     * The gap kept between support and the model where one lies over the other, so the two come apart: a line laid too close
     * over plastic fuses to it. One rule for both: on top of support, under the object it holds up ([top]), and under support
     * standing on the model ([bottom]). [setUm] (µm): the gap as set, rounded to whole layers; null = unset, one layer and
     * never less than [leastUm] (at 0.08 mm layers one layer is 0.08 mm, and support fused onto parts at 0.1 mm in another
     * slicer's print; 0.2 mm held). The gap's layers are left out, no line is squeezed into it.
     */
    class Gap(val setUm: Long?, val leastUm: Long) {
        /** The gap in whole layers [hUm] thick; 0 = touching (set so). */
        fun layers(hUm: Long): Int = setUm?.let { Math.round(it.toDouble() / hUm).toInt().coerceAtLeast(0) }
            ?: maxOf(1, Math.ceil(leastUm.toDouble() / hUm - 1e-9).toInt())

        /**
         * The gap as a height (µm) a stack of layers of any thickness is read by, a layer over the gap where its bottom lies at
         * least this far over the model: set, its whole layers at the settings' layer height [hUm]; unset, the least, and never
         * none (1 µm leaves out exactly the layer on the model's top). On layers all [hUm] thick, [layers] of them.
         */
        fun heightUm(hUm: Long): Long = if (setUm == null) maxOf(1L, leastUm) else layers(hUm) * hUm

        /**
         * The height (µm) from which empty layers count as the gap ([heightUm] less [FIT_UM]): layers following a surface are
         * fitted to its height, and one of them comes out a micrometer or two under the thickness the gap was meant for; a whole
         * layer more left empty for that would double the gap. Never below a layer's worth where there is a gap at all.
         */
        fun keptUm(hUm: Long): Long = heightUm(hUm).let { if (it <= 0) 0 else maxOf(1L, it - FIT_UM) }

        companion object {
            /** How far under a gap its empty layers may come out ([keptUm]), µm: layer heights fitted to a surface, rounded. plymeld's choice, not a measurement. */
            const val FIT_UM = 5L
            /** On top of support: plan.support.gap.top.value, plan.support.gap.top.min. */
            fun top(s: plymeld.model.SliceSettings) = Gap(s.supportTopZUm, s.supportTopZMinUm)
            /** Under support standing on the model: plan.support.gap.bottom.value, plan.support.gap.bottom.min. */
            fun bottom(s: plymeld.model.SliceSettings) = Gap(s.supportBottomZUm, s.supportBottomZMinUm)
        }
    }

    /**
     * How support's lines are laid, from the settings: what the planner lays the body, its loop and the interface by
     * ([Planner]), and what the search's estimate of support's plastic reads ([columnMm3], [loopMm3]): one definition.
     * The body's lines are [bodyPitchUm] apart (plan.support.spacing between lines [lineWidthUm] wide), the interface's
     * [interfacePitchUm] apart (plan.support.interface.spacing, unset = bead contact, a solid layer), [topGapLayers]
     * layers of air under the object (plan.support.gap.top), [interfaceTopLayers] layers of interface under that, and
     * the body's lowest [interfaceBottomLayers] layers laid as interface.
     */
    class Laying(val lineWidthUm: Long, val bodySpacingUm: Long, val interfaceSpacingUm: Long?, val interfaceTopLayers: Int, val interfaceBottomLayers: Int,
                 /** The gap on top of support ([Gap.top]). */
                 val topGap: Gap,
                 /** The gap under support standing on the model ([Gap.bottom]); 0: laid onto it. */
                 val bottomGap: Gap = Gap(0, 0)) {
        /** The body's line pitch (µm): the spacing between its lines and one line. */
        val bodyPitchUm: Long get() = bodySpacingUm + lineWidthUm

        /** The body's lines at [angleDeg] (plan.support.angle), [bodyPitchUm] apart ([Grid]). */
        fun grid(angleDeg: Double): Grid = Grid(angleDeg, bodyPitchUm)

        /** The interface's line pitch (µm) for lines [wUm] wide on a layer [hUm] thick: its spacing, unset bead contact (Walls.spacing), and one line. */
        fun interfacePitchUm(wUm: Long, hUm: Long): Long = interfacePitchUm(interfaceSpacingUm, wUm, hUm)

        /** The layers between support's top and the object at layers [hUm] thick ([Gap.layers]). */
        fun topGapLayers(hUm: Long): Int = topGap.layers(hUm)

        /** How much of a column [heightMm] tall between a face and the model's surface under it is left to support over the gap under it, at layers [layerMm] thick. */
        fun overModelMm(heightMm: Double, layerMm: Double): Double = maxOf(0.0, heightMm - bottomGap.layers(um(layerMm)) * layerMm)

        /** One line's plastic per mm (mm²) at layers [layerMm] thick: the writer's bead, h (w - h (1 - pi/4)) (Walls.spacing x h). */
        private fun beadMm2(layerMm: Double): Double = layerMm * Walls.spacing(lineWidthUm, um(layerMm)) / 1000.0
        private fun um(mm: Double) = Math.round(mm * 1000)

        /**
         * How a column of support [columnMm] tall (from what it stands on to the face it holds up) is laid at layers
         * [layerMm] thick (mm): the top gap, then the interface ([interfaceMm]), the bottom interface on what it stands on
         * ([bottomMm]), and the body between them ([bodyMm]). A column shorter than the gap lays nothing.
         */
        inner class Column(columnMm: Double, val layerMm: Double) {
            private val below = columnMm - topGapLayers(um(layerMm)) * layerMm
            val interfaceMm: Double = below.coerceIn(0.0, interfaceTopLayers * layerMm)
            val bottomMm: Double = (below - interfaceMm).coerceIn(0.0, interfaceBottomLayers * layerMm)
            val bodyMm: Double = maxOf(0.0, below - interfaceMm - bottomMm)
        }

        /**
         * The plastic (mm³) support lays in the column under [areaMm2] of downward face (its area seen from above), [columnMm]
         * tall, at layers [layerMm] thick ([Column]): the interface, top and bottom, at its pitch, and the body's lines at
         * theirs (each layer's plastic per area is one bead over the pitch). The body's loop is [loopMm3]'s.
         */
        fun columnMm3(areaMm2: Double, columnMm: Double, layerMm: Double): Double {
            val c = Column(columnMm, layerMm)
            val bead = beadMm2(layerMm)
            val itf = bead / (interfacePitchUm(lineWidthUm, um(layerMm)) / 1000.0)
            return areaMm2 * ((c.interfaceMm + c.bottomMm) * itf + c.bodyMm * bodyLayerMm(layerMm)) / layerMm
        }

        /**
         * The plastic (mm³) of [columnMm3]'s top interface that is not laid under [areaMm2] of sloped face (seen from above),
         * [lateralMm2] of it seen from the side: along the face's contour on every layer the interface's lines stop half a line
         * short of the strip under it, their beads reaching its edge ([Clearance.middles]). At most the interface itself.
         */
        fun contourMm3(areaMm2: Double, lateralMm2: Double, columnMm: Double, layerMm: Double): Double {
            val itf = beadMm2(layerMm) / (interfacePitchUm(lineWidthUm, um(layerMm)) / 1000.0)
            return itf / layerMm * minOf(lateralMm2 * lineWidthUm / 2000.0, areaMm2 * Column(columnMm, layerMm).interfaceMm)
        }

        /** One layer [layerMm] thick of the body's lines, per mm² of the body's area (mm³/mm²): one bead per body pitch. */
        private fun bodyLayerMm(layerMm: Double): Double = beadMm2(layerMm) / (bodyPitchUm / 1000.0)

        /**
         * The plastic (mm³) of the body's lines alone under [areaMm2], [heightMm] of body at layers [layerMm] thick: no top
         * gap, interface or loop. [columnMm3] lays its body by the same lines.
         */
        fun bodyMm3(areaMm2: Double, heightMm: Double, layerMm: Double): Double = areaMm2 * heightMm * bodyLayerMm(layerMm) / layerMm

        /**
         * The plastic (mm³) of the body's loop over [lateralMm2] of the body's side (its outline's length summed over the
         * height the body is laid, mm²) at layers [layerMm] thick: the loop, one bead around the body on every layer, less
         * the lines it takes the place of (the planner lays the lines a line in from the body's edge, [columnMm3] counts
         * them over the whole area).
         */
        fun loopMm3(lateralMm2: Double, layerMm: Double): Double =
            lateralMm2 / layerMm * beadMm2(layerMm) * (1 - lineWidthUm.toDouble() / bodyPitchUm)

        companion object {
            /** [Laying.interfacePitchUm] for the interface's spacing [spacingUm] (null: bead contact). */
            fun interfacePitchUm(spacingUm: Long?, wUm: Long, hUm: Long): Long = (spacingUm ?: (Walls.spacing(wUm, hUm) - wUm)) + wUm
            fun of(s: plymeld.model.SliceSettings) = Laying(s.supportWidthUm, s.supportBaseSpacingUm, s.supportInterfaceSpacingUm, s.supportInterfaceTop,
                s.supportInterfaceBottom, Gap.top(s), Gap.bottom(s))
        }
    }

    /**
     * The roof's interface lines in [area], as Hatch.indexed gives them: at [angleDeg], [pitchUm] apart on Hatch's global phase,
     * and more of them in what lies beside none of those, the strips between two of the pitch's places that neither reaches: one line
     * through the middle of each, halfway along it, then through what that leaves. [area] is where a line's middle may run
     * ([Clearance.middles]), so a line [wUm] wide fits along any strip of it, and whether a strip narrower than the pitch gets one
     * would otherwise be the phase's luck. Such a line is laid only where it is at least as long as wide, and nowhere within
     * the pitch of another. The planner lays the roof by it, and [generated] reads by it what the roof holds.
     */
    fun interfaceLines(area: List<Polygon>, angleDeg: Double, pitchUm: Long, wUm: Long): Pair<LongArray, IntArray> {
        val (segs, lineOf) = Hatch.indexed(area, angleDeg, pitchUm)
        val pitch = pitchUm.toDouble()
        fun u(s: LongArray, i: Int) = Hatch.along(angleDeg, s[2 * i].toDouble(), s[2 * i + 1].toDouble())
        fun v(s: LongArray, i: Int) = Hatch.across(angleDeg, s[2 * i].toDouble(), s[2 * i + 1].toDouble())
        /** [set] but for what lies beside [lines]: as far along as each reaches, within the pitch of it. */
        fun missed(set: List<Polygon>, lines: LongArray): List<Polygon> {
            val beside = (0 until lines.size / 4).map { i -> Hatch.band(angleDeg, u(lines, 2 * i), u(lines, 2 * i + 1), v(lines, 2 * i) - pitch, v(lines, 2 * i) + pitch) }
            // (an edge's rounding is no strip)
            val left = if (beside.isEmpty()) set else Booleans.difference(set, Booleans.unionPositive(beside))
            return if (left.isEmpty()) left else Offset.offset(left, -EDGE_UM).let { if (it.isEmpty()) it else Booleans.intersection(left, Offset.offset(it, EDGE_UM)) }
        }
        var more = LongArray(0)
        var left = missed(area, segs)
        while (left.isNotEmpty()) {
            var now = LongArray(0)
            for ((o, hs) in Polygons.group(left)) {
                val piece = listOf(o) + hs
                var u0 = Double.MAX_VALUE; var u1 = -Double.MAX_VALUE
                for (i in 0 until o.size) { val at = u(o.xy, i); u0 = minOf(u0, at); u1 = maxOf(u1, at) }
                if (u1 - u0 < wUm) continue
                // across the strip halfway along it (a line at a right angle lies at -u), and along it from the middle of that
                val span = Math.ceil(u1 - u0).toLong() + 1
                val over = Hatch.lines(piece, angleDeg + 90, span, -(u0 + u1) / 2)
                val widest = (0 until over.size / 4).maxByOrNull { Math.abs(v(over, 2 * it + 1) - v(over, 2 * it)) } ?: continue
                val line = Hatch.lines(piece, angleDeg, 2 * pitchUm, (v(over, 2 * widest) + v(over, 2 * widest + 1)) / 2)
                // (beside a line of this round, in another strip: the next round's, in what that line leaves)
                for (i in 0 until line.size / 4) if (u(line, 2 * i + 1) - u(line, 2 * i) >= wUm && (0 until now.size / 4).none { q ->
                        Math.abs(v(now, 2 * q) - v(line, 2 * i)) < pitch && u(now, 2 * q) < u(line, 2 * i + 1) && u(now, 2 * q + 1) > u(line, 2 * i) }) now += line.copyOfRange(4 * i, 4 * i + 4)
            }
            if (now.isEmpty()) break
            more += now
            left = missed(left, now)
        }
        if (more.isEmpty()) return segs to lineOf
        return segs + more to lineOf + IntArray(more.size / 4) { Math.floor(v(more, 2 * it) / pitch).toInt() }
    }

    /**
     * Step 1: the overhang of each layer (empty for layer 0). With [Params.regions]: the overhang within the
     * chosen boxes and those of support = "where_needed" only, plus every downward face (the layer beyond the one below, no
     * step allowed) within a locked box;
     * [layerTopsUm] places each layer in the boxes' height ranges (needed then).
     */
    fun overhangs(outlines: List<List<Polygon>>, p: Params, layerTopsUm: LongArray? = null): List<List<Polygon>> =
        overhangsAndStacks(outlines, p, layerTopsUm, null, 0).byLayer

    /**
     * Each layer's overhang ([byLayer], as [overhangs]) and its downward faces stacked as the speck filter judges them
     * ([stacks]: [stackOf]; empty where the layer has no overhang, and everywhere when no stack was asked for).
     */
    class Overhangs(val byLayer: List<List<Polygon>>, val stacks: List<List<Polygon>>)

    /**
     * [overhangs], with the stacks of the downward faces ([stackOf]): the speck filter's own when it is on
     * ([Params.minWidthUm]), else stacked over [stackUm] of height by [stackTopsUm] (null or 0: none).
     */
    fun overhangsAndStacks(outlines: List<List<Polygon>>, p: Params, layerTopsUm: LongArray?, stackTopsUm: LongArray?, stackUm: Long): Overhangs {
        val n = outlines.size
        val rg = p.regions
        require(rg == null || layerTopsUm != null) { "support confined to regions needs the layer tops" }
        require(p.minWidthUm <= 0 || layerTopsUm != null) { "the support speck filter needs the layer tops" }
        val stackW = if (p.minWidthUm > 0) p.minWidthUm else stackUm
        val stackTops = if (p.minWidthUm > 0) layerTopsUm else stackTopsUm
        // what the layer stands on: the layer below, and a planned insert's cover where one is laid onto here
        fun below(i: Int) = p.covered[i]?.let { Booleans.union(outlines[i - 1], it) } ?: outlines[i - 1]
        val stacked = stackW > 0 && stackTops != null
        // each layer's overhang, and its downward faces (the layer beyond the one below, no step allowed), the speck
        // filter's stack; the layers are independent here
        val none = emptyList<Polygon>() to emptyList<Polygon>()
        val per = Parallel.map(n) { i ->
            if (i == 0 || outlines[i].isEmpty()) return@map none
            val under = below(i)
            val over = Booleans.difference(outlines[i], Offset.offset(under, p.overhangStepUm))
            val face = if (!stacked || over.isEmpty()) emptyList() else Booleans.difference(outlines[i], under)
            val chosenHere = rg?.chosen?.plus(rg.needed)?.filter { it.spans(layerTopsUm!![i - 1], layerTopsUm[i]) }?.map { it.polygon() }
            (if (chosenHere == null) over else if (chosenHere.isEmpty() || over.isEmpty()) emptyList() else Booleans.intersection(over, chosenHere)) to face
        }
        val raw = per.map { it.first }
        val faces = if (stacked) per.map { it.second } else null
        val stacks = if (faces != null && n > 1) stackOf(raw, faces, stackTops!!, stackW) else List(n) { emptyList() }
        val kept = if (p.minWidthUm > 0 && n > 1) within(raw, stacks) else raw
        return Overhangs(regions(outlines, p, layerTopsUm, kept, ::below), stacks)
    }

    /** Step 1's regions: the overhang [kept] by the speck filter, less the blocked boxes (but in a [Regions.needed] one), plus the locked spots' downward faces. */
    private fun regions(outlines: List<List<Polygon>>, p: Params, layerTopsUm: LongArray?, kept: List<List<Polygon>>, below: (Int) -> List<Polygon>): List<List<Polygon>> {
        val n = outlines.size
        val rg = p.regions
        if (rg == null || (rg.locked.isEmpty() && rg.blocked.isEmpty())) return kept
        // a blocked box (a region support is kept off): no overhang in it on the layers of its height range
        fun unblocked(i: Int, ov: List<Polygon>): List<Polygon> =
            if (ov.isEmpty() || i == 0) ov else unblocked(ov, rg, layerTopsUm!![i - 1], layerTopsUm[i])
        if (rg.locked.isEmpty()) return Parallel.map(n) { i -> unblocked(i, kept[i]) }
        // a locked spot: every downward face in it, filtered by nothing (a blocked box over it is refused before this)
        return Parallel.map(n) { i ->
            val k0 = unblocked(i, kept[i])
            if (i == 0 || outlines[i].isEmpty()) k0 else {
                val lockedHere = rg.locked.filter { it.spans(layerTopsUm!![i - 1], layerTopsUm[i]) }.map { it.polygon() }
                if (lockedHere.isEmpty()) k0 else {
                    val down = Booleans.intersection(Booleans.difference(outlines[i], below(i)), lockedHere)
                    if (down.isEmpty()) k0 else if (k0.isEmpty()) down else Booleans.union(k0, down)
                }
            }
        }
    }

    /** [set] on a layer from [bottom] to [top], less the blocked boxes of [rg] but where a [Regions.needed] box holds it. */
    private fun unblocked(set: List<Polygon>, rg: Regions, bottom: Long, top: Long): List<Polygon> {
        val blocked = rg.blocked.filter { it.spans(bottom, top) }.map { it.polygon() }
        if (blocked.isEmpty()) return set
        val needed = rg.needed.filter { it.spans(bottom, top) }.map { it.polygon() }
        return Booleans.difference(set, if (needed.isEmpty()) blocked else Booleans.difference(blocked, needed))
    }

    /**
     * Whether any overhang lies in [box], one of support = "where_needed": the generator's own step 1 ([overhangs] with
     * [p]) on that box alone; a sliver no wider than [CONTACT_UM] is the integer grid's rounding, not a face.
     */
    fun anyNeeded(outlines: List<List<Polygon>>, p: Params, layerTopsUm: LongArray, box: Box): Boolean {
        val ov = overhangs(outlines, p, layerTopsUm)
        val area = listOf(box.polygon())
        return (1 until ov.size).any { i -> ov[i].isNotEmpty() && box.spans(layerTopsUm[i - 1], layerTopsUm[i]) &&
            Offset.offset(Booleans.intersection(ov[i], area), -CONTACT_UM / 2).isNotEmpty() }
    }

    /**
     * The overhang pieces nothing could stand under, dropped (plan.support.column.width: no dabs of support under
     * specks): layer k's overhang is kept only where the downward faces ([faces]: each
     * layer beyond the one below, no step allowed; given for the layers whose overhang is not empty) of every layer
     * within [widthUm] of height above and below it, taken together, are at least [widthUm] across (their opening by
     * half that width). A sloped face's overhang is a comb of per-layer strips, each one layer's advance less the step
     * wide, with the step zones between them; its downward faces stacked over a column's width of height are the
     * face's own footprint, so a face flatter than the overhang limit is kept whole (judge the column, not the
     * strip). What never stacks up is dropped: a speck (a narrow engraved groove's ceiling a
     * fraction of a line wide, one layer), and a face narrower than [widthUm] everywhere, under which no column that
     * wide can be laid. The layers run in parallel; each result is a subset of its input.
     */
    fun dropSpecks(overhang: List<List<Polygon>>, faces: List<List<Polygon>>, layerTopsUm: LongArray, widthUm: Long): List<List<Polygon>> =
        within(overhang, stackOf(overhang, faces, layerTopsUm, widthUm))

    /** Each layer's [overhang] where its [stacks] lie ([dropSpecks]). */
    private fun within(overhang: List<List<Polygon>>, stacks: List<List<Polygon>>): List<List<Polygon>> =
        Parallel.map(overhang.size) { k -> val o = overhang[k]; if (o.isEmpty()) o else if (stacks[k].isEmpty()) emptyList() else Booleans.intersection(o, stacks[k]) }

    /**
     * The speck filter's stack ([dropSpecks]), for each layer whose [overhang] is not empty: the downward faces ([faces])
     * of every layer within [widthUm] of height above and below it, taken together, opened by half that width. A sloped
     * face's per-layer strips lie in one piece of it. The layers run in parallel.
     */
    fun stackOf(overhang: List<List<Polygon>>, faces: List<List<Polygon>>, layerTopsUm: LongArray, widthUm: Long): List<List<Polygon>> {
        val n = overhang.size
        val out = arrayOfNulls<List<Polygon>>(n)
        val half = widthUm / 2
        java.util.stream.IntStream.range(0, n).parallel().forEach { k ->
            if (overhang[k].isEmpty()) { out[k] = emptyList(); return@forEach }
            var lo = k; while (lo > 0 && layerTopsUm[k] - layerTopsUm[lo - 1] <= widthUm) lo--
            var hi = k; while (hi + 1 < n && layerTopsUm[hi + 1] - layerTopsUm[k] <= widthUm) hi++
            var stack: List<Polygon> = faces[k]
            for (j in lo..hi) if (j != k && faces[j].isNotEmpty()) stack = Booleans.union(stack, faces[j])
            out[k] = Offset.offset(Offset.offset(stack, -half), half)
        }
        return out.map { it!! }
    }

    /**
     * The faces support is judged by: each layer's overhang pieces ([overhang]), joined across the layers as the speck
     * filter stacks them ([stackOf]: the downward faces within [stackUm] of height, together, opened by half that
     * width): pieces of the layers within that height that lie in one piece of a layer's stack are one face. A sloped
     * face's per-layer slivers are one face; a piece outside every stack (a locked spot's speck) is its own. [generate]
     * tells what of each face it holds by it; [SupportStanding.holding] reads how much of each face is held.
     */
    class Faces(overhang: List<List<Polygon>>, stacks: List<List<Polygon>>, tops: LongArray, stackUm: Long) {
        private val pieces = overhang.map { set -> Polygons.group(set).map { (o, hs) -> listOf(o) + hs } }
        private val boxes = pieces.map { ps -> ps.map { it[0].bounds() } }
        private val first = IntArray(overhang.size + 1).also { f -> for (k in overhang.indices) f[k + 1] = f[k] + pieces[k].size }
        private val parent = IntArray(first[overhang.size]) { it }
        /** How many pieces there are, over every layer (a face is one or more of them). */
        val size get() = parent.size

        /** The face of piece [a] (its id: [id]): the lowest id of the pieces joined with it. */
        fun find(a: Int): Int {
            var x = a
            while (parent[x] != x) { parent[x] = parent[parent[x]]; x = parent[x] }
            return x
        }
        private fun join(a: Int, b: Int) { val ra = find(a); val rb = find(b); if (ra != rb) parent[maxOf(ra, rb)] = minOf(ra, rb) }
        private fun overlap(a: LongArray, b: LongArray) = a[0] <= b[2] && b[0] <= a[2] && a[1] <= b[3] && b[1] <= a[3]

        /** Layer [k]'s overhang pieces, each an outer and its holes. */
        fun pieces(k: Int): List<List<Polygon>> = pieces[k]
        /** The id of layer [k]'s piece [i] (of [pieces]), as [find] takes it. */
        fun id(k: Int, i: Int): Int = first[k] + i

        /** The pieces of layers [from]..[to] that meet [set] (bounds [box]), joined; the face of the first, or -1. */
        private fun meet(set: List<Polygon>, box: LongArray, from: Int, to: Int): Int {
            var face = -1
            for (k in maxOf(0, from)..to) for ((i, pc) in pieces[k].withIndex()) {
                if (!overlap(boxes[k][i], box) || Booleans.intersection(pc, set).isEmpty()) continue
                val id = first[k] + i
                if (face < 0) face = id else join(face, id)
            }
            return face
        }

        init {
            val n = overhang.size
            for (k in 0 until n) {
                if (pieces[k].isEmpty() || stacks[k].isEmpty()) continue
                var hi = k; while (hi + 1 < n && tops[hi + 1] - tops[k] <= stackUm) hi++
                for ((o, hs) in Polygons.group(stacks[k])) meet(listOf(o) + hs, o.bounds(), k, hi)
            }
        }

        /** The face of a roof [piece] laid under the overhang of layers [from]..[to]: the faces it meets, joined; -1: none. */
        fun of(piece: List<Polygon>, from: Int, to: Int): Int = meet(piece, piece[0].bounds(), from, to)
    }

    /**
     * Support under every overhang kept (step 1), plymeld's one style: a roof of interface under each face, and under it
     * a sparse body that goes straight down to the bed or the model.
     *
     *  - The roof: under the overhang of layer k, after the top gap ([Clearance.roofUnder]), on the
     *    [Params.interfaceTopLayers] layers below that, the layer's downward area (its outline beyond the layer below, no
     *    step allowed) where its overhang is kept (within the step of the kept strip), less what is too near the model
     *    ([Clearance.plastic]). A sloped face's per-layer pieces then join into one ribbon per layer, with no step-wide slits
     *    between them. Its interface lines run half a line further in from the model ([Clearance.middles]): their beads
     *    reach the ribbon's edge. A ribbon too narrow for a line's middle there is laid as body.
     *  - The body: S[j], all support on layer j, is the roof on j and everything support covers on layer j + 1, less the
     *    model on j grown by the side gap: the faces' footprints projected straight down until they meet the model or the
     *    bed. The body is S[j] less the roof: a loop half a line in from its edge ([LayerSupport.walls]) and the area
     *    inside the loop ([LayerSupport.base]) the planner lays lines in on the body's [Grid], one phase for every
     *    layer, so each body line lies on the same line of the layer below. Each interface layer rests on the body or the
     *    interface under it: on a slope the new outer strip of each roof layer lies over the body, which under a face is
     *    the face's whole footprint.
     *  - The body's edge beside the roof lies on a line of the grid ([onGrid]): where the roof takes the body's edge a
     *    layer at a time (the body narrowing upward, an underside sloping along the lines), the loop is centered on the
     *    grid line at or inside where the edge would be, over a line or the loop of the body below, and what lies between
     *    it and the roof is laid as interface with the roof, crossing the lines below a spacing apart. Left between two
     *    lines, the loop would lie over the gap between two lines of the layer below, held along one edge only.
     *  - A piece of body too narrow for its loop lays nothing; where such a piece lies beside the roof on its layer, it
     *    is laid as interface with the roof (a slope's body narrows to nothing toward its top, and the roof layer above
     *    would hang over a piece nothing lays).
     *  - Bottom interface: the body's lowest [Params.interfaceBottomLayers] layers on the bed, and on the model.
     *  - [Params.onPlateOnly]: support read from the bed up, kept only over what is kept on the layer below: what stands
     *    on the model (or in its side gap) goes, with everything over it.
     *  - Support standing on the model keeps the bottom gap over it ([clearAboveModel]).
     *  - Only the roof that stands is laid. A strip of it stands on its footing: a body that stands itself, all the way down
     *    ([Feet]), or the model where no gap is kept over it, within the step of it ([holds]), as a line of the model over the one
     *    below; the bed; or the model across the bottom gap, straight over it (nothing is bonded across a gap, so nothing
     *    hangs past it). The interface over it stands on it within that same footing's reach ([Footing]), never by leaning on the strip
     *    beside it: under a slope each layer's strip would lean on the last one's, up from one scrap of body, a sheet two layers
     *    thick over nothing. What does not stand is not laid, and the body under it goes with it. Interface laid over the model
     *    across the gap goes too where no body stands under any of its face ([Faces]): it would hang there by itself.
     *  - What else of the support rests on nothing is taken away with what lies on it ([floating]), and the roof is
     *    read again, until nothing is.
     *  - So a face may be held in part: what of it is not held, and why, is told ([told], [Bare]).
     *
     *  - A locked spot's faces, or a [Regions.needed] box's overhang, whose roof would lie within the side gap of the model under them (a steep underside) get it
     *    lower, where their column first clears the gap ([lateRoofs]).
     *
     * Deterministic: the same input gives the same output.
     */
    fun generated(outlines: List<List<Polygon>>, heightsUm: LongArray, p: Params, layerTopsUm: LongArray? = null): Generated {
        val n = outlines.size
        if (n < 2) return Generated(List(n) { LayerSupport(emptyList(), emptyList(), emptyList()) }, List(n) { emptyList() }, emptyList())
        val tops = layerTopsUm ?: LongArray(n).also { var z = 0L; for (j in 0 until n) { z += heightsUm[j]; it[j] = z } }
        val clear = Clearance(outlines, tops, p)
        // the faces are stacked as the speck filter stacks them: over the column's width of height, else two support lines
        val stackUm = if (p.minWidthUm > 0) p.minWidthUm else 2 * p.lineWidthUm
        val oh = overhangsAndStacks(outlines, p, layerTopsUm, tops, stackUm)
        val overhang = oh.byLayer
        val faces = Faces(overhang, oh.stacks, tops, stackUm)
        // the area each layer's overhang wants roof under: the kept strip, and the downward area within the step of it
        // (the step zone beside the layer below), kept to the regions the strip is kept to
        val wanted = Parallel.map<List<Polygon>?>(n) { k ->
            if (k == 0 || overhang[k].isEmpty()) return@map null
            val under = p.covered[k]?.let { Booleans.union(outlines[k - 1], it) } ?: outlines[k - 1]
            val zone = inRegions(k, Booleans.intersection(Booleans.difference(outlines[k], under), Offset.offset(overhang[k], p.overhangStepUm)), p, layerTopsUm)
            if (zone.isEmpty()) overhang[k] else Booleans.union(overhang[k], zone)
        }
        // each layer's roof, in pieces, with the highest layer it holds up; the locked spots' faces whose roof starts
        // lower among them
        val late = lateRoofs(outlines, p, layerTopsUm, wanted, clear)
        val roofs = Parallel.map(n) { j ->
            // the layers whose roof starts here or on one of the interface's layers above this one
            var to = (if (j + p.interfaceTopLayers < n) clear.over(j + p.interfaceTopLayers) else n) - 1
            var r: List<Polygon> = emptyList()
            for (k in clear.over(j)..to) wanted[k]?.let { r = if (r.isEmpty()) it else Booleans.union(r, it) }
            if (late != null) for (t in j..minOf(n - 1, j + p.interfaceTopLayers - 1)) late[t]?.let { l ->
                r = if (r.isEmpty()) l.area else Booleans.union(r, l.area)
                to = maxOf(to, l.highest)
            }
            (if (r.isEmpty()) emptyList() else Polygons.group(Booleans.difference(r, clear.plastic(j))).map { (o, hs) -> listOf(o) + hs }) to to
        }
        // the faces they meet are joined as they are read ([Faces.of]): one layer after another
        val pieces = Array<MutableList<RoofPiece>>(n) { j -> roofs[j].first.mapTo(ArrayList()) { RoofPiece(it, Booleans.difference(it, clear.middles(j)), faces.of(it, clear.over(j), roofs[j].second)) } }
        val low = HashSet<Int>()
        // what hung over nothing where it was laid, by layer ([floating]): taken away
        val away = Array<List<Polygon>>(n) { emptyList() }
        while (true) {
            val laid = lay(pieces, outlines, tops, p, clear).let { ls -> if (away.all { it.isEmpty() }) ls else ls.mapIndexed { j, l -> without(l, away[j], clear.widthUm(j)) } }
            val feet = Feet(laid, clear, p)
            // bottom up, what of each roof piece stands on a body, and what on the model across the gap ([Footing])
            val bodied = BooleanArray(faces.size)
            var body: List<Polygon> = emptyList(); var onBody = Footing.NONE; var onModel = Footing.NONE
            val loose = arrayOfNulls<List<Polygon>>(n)
            for (j in 0 until n) {
                val standing = ArrayList<Polygon>(); val footed = ArrayList<Polygon>()
                val bodyBelow = body; val bodyFooting = onBody; val modelFooting = onModel
                val onBelow by lazy { bodyFooting.up(holds(bodyBelow, p.overhangStepUm), p.overhangStepUm) }
                val byBody by lazy { if (j == 0 || p.bottomGapUm > 0) onBelow else (onBelow + holds(outlines[j - 1], p.overhangStepUm)).let { if (it.isEmpty()) it else Booleans.unionPositive(it) } }
                val byModel by lazy { if (j == 0 || p.bottomGapUm == 0L || p.onPlateOnly) emptyList() else modelFooting.up(clear.standsOn(j), p.overhangStepUm) }
                val nearModel by lazy { holds(clear.standsOn(j), p.overhangStepUm) }
                if (pieces[j].isNotEmpty()) {
                    val near = if (p.bottomGapUm > 0) nearUnder(j, 0, clear, p) else emptyList()
                    for (rp in pieces[j]) {
                        var here = if (p.onPlateOnly && rp.lines.isNotEmpty()) laid[j].all.let { if (it.isEmpty()) it else Booleans.intersection(rp.lines, it) } else rp.lines
                        if (here.isNotEmpty() && near.isNotEmpty()) here = Booleans.difference(here, near)
                        if (here.isNotEmpty() && away[j].isNotEmpty()) here = Booleans.difference(here, away[j])
                        rp.here = here
                        rp.onBody = if (here.isEmpty() || j == 0) here else if (byBody.isEmpty()) byBody else Booleans.intersection(here, byBody)
                        rp.onModel = if (here.isEmpty() || byModel.isEmpty()) emptyList() else Booleans.intersection(if (rp.onBody.isEmpty()) here else Booleans.difference(here, rp.onBody), byModel)
                        // (with only the gap between it and the model: what keeps it from standing is that no body fits)
                        if (rp.face >= 0 && p.bottomGapUm > 0 && !p.onPlateOnly && here.isNotEmpty() && rp.onBody.isEmpty() && nearModel.isNotEmpty() && Booleans.intersection(here, nearModel).isNotEmpty()) low += rp.face
                        standing.addAll(rp.onBody); footed.addAll(rp.onModel)
                        if (rp.face >= 0 && rp.onBody.isNotEmpty()) bodied[faces.find(rp.face)] = true
                    }
                }
                // the body laid as interface beside the roof stands on what stands below it, on the model across the gap as the
                // roof does, but not on the bed (a body narrower than a line everywhere, in a narrow hole, would otherwise hold a roof
                // up as interface layer after layer); what stands on neither is taken away
                if (laid[j].slivers.isNotEmpty()) Booleans.intersection(laid[j].slivers, laid[j].support.interfaceTop).let { sl ->
                    if (sl.isEmpty()) return@let
                    if (onBelow.isNotEmpty()) standing.addAll(Booleans.intersection(sl, onBelow))
                    if (byModel.isNotEmpty()) footed.addAll(Booleans.intersection(sl, byModel))
                    if (j > 0) (byBody + byModel).let { if (it.isEmpty()) sl else edgeless(Booleans.difference(sl, Booleans.unionPositive(it))) }.let { if (it.isNotEmpty()) loose[j] = it }
                }
                // what holds the next layer's roof up: the body that stands, and the roof that does, as far as its own footing reaches
                body = feet.standing(j, standing)
                onBody = if (standing.isEmpty()) Footing.NONE else Footing(standing, if (j == 0) holds(standing, p.overhangStepUm) else byBody)
                onModel = if (footed.isEmpty()) Footing.NONE else Footing(footed, byModel)
            }
            // what of the roof does not stand goes, and with it the body under it; the roof over the model goes with a face no
            // body stands under anywhere (its interface alone would hang there)
            var less = false
            for (j in 0 until n) pieces[j] = pieces[j].mapNotNullTo(ArrayList()) { rp ->
                val held = rp.face >= 0 && bodied[faces.find(rp.face)]
                val stands = if (held) rp.onBody + rp.onModel else rp.onBody
                if (rp.here.isEmpty()) { if (held) rp else null.also { less = true } }
                else if (stands.isEmpty()) null.also { less = true }
                else edgeless(Booleans.difference(rp.here, Booleans.unionPositive(stands))).let { off -> if (off.isEmpty()) rp else { less = true; rp.less(off, clear.middles(j), clear.widthUm(j)) } }
            }
            if (less) continue
            // what of the rest floats goes, and the roof is read again on what is left of it (each round takes away area not
            // yet taken, so the rounds end)
            val floats = floating(laid, away, p, clear).mapIndexed { j, fl -> (fl + loose[j].orEmpty()).let { if (it.isEmpty()) it else if (away[j].isEmpty()) Booleans.unionPositive(it) else Booleans.difference(Booleans.unionPositive(it), away[j]) } }
            if (floats.any { it.isNotEmpty() }) { for (j in 0 until n) if (floats[j].isNotEmpty()) away[j] = Booleans.unionPositive(away[j] + floats[j]); continue }
            return told(laid.mapIndexed { j, l -> lined(l.support, j, tops, p, clear) }, outlines, overhang, wanted, late?.withIndex()?.mapNotNull { (j, l) -> l?.let { j to it } }?.toMap(java.util.TreeMap()).orEmpty(), tops, faces, bodied, low, p, clear)
        }
    }

    /**
     * What support [laid] comes to: under each face a body stands under ([bodied]), what of it is held and what is not; every other
     * face whole, too [low] over the model or with no room. A face is held by the planner's own rule for a layer over what is
     * under it: within the overhang step of the roof's beads, on the layers its interface is laid on ([beads]: the lines laid, not
     * the area they are laid in), or of the model or the bed no further under it than the gap over a roof. The strip along a wall that support
     * keeps the side gap from is not support's to hold: between the wall the face starts from and the nearest bead of the roof beside
     * it, no further than twice the gap, it spans and is held with them.
     */
    private fun told(laid: List<LayerSupport>, outlines: List<List<Polygon>>, overhang: List<List<Polygon>>, wanted: List<List<Polygon>?>, late: Map<Int, LateRoof>,
                     tops: LongArray, faces: Faces, bodied: BooleanArray, low: Set<Int>, p: Params, clear: Clearance): Generated {
        val n = laid.size
        val isLow = low.mapTo(HashSet()) { faces.find(it) }
        val beads = List(n) { j -> lazy { beads(laid[j], j, tops, p, clear) } }
        fun roofFrom(j: Int): List<Polygon> = (j downTo maxOf(0, j - p.interfaceTopLayers + 1)).flatMap { beads[it].value }
        class Told(val held: List<Polygon>, val whole: List<Pair<Int, List<Polygon>>>, val bare: List<Pair<Int, List<Polygon>>>, val holds: BooleanArray)
        val by = Parallel.map(n) { k ->
            val held = ArrayList<Polygon>(); val whole = ArrayList<Pair<Int, List<Polygon>>>(); val bare = ArrayList<Pair<Int, List<Polygon>>>()
            val holds = BooleanArray(faces.pieces(k).size)
            if (overhang[k].isEmpty()) return@map Told(held, whole, bare, holds)
            val under = p.covered[k]?.let { Booleans.union(outlines[k - 1], it) } ?: outlines[k - 1]
            val top = clear.roofUnder(k)
            val ground by lazy { (if (top < 0) emptyList() else roofFrom(top)) +
                late.filter { (t, l) -> clear.over(t) <= k && k <= l.highest }.flatMap { (t, l) -> roofFrom(t).let { if (it.isEmpty()) it else Booleans.intersection(Booleans.unionPositive(it), l.area) } } }
            // (and an edge's rounding: a strip of a sloped face past the step can be as thin as that)
            val reach by lazy { holds(ground, p.overhangStepUm + EDGE_UM) }
            /** The strip of layer k's wanted area a [piece] of its overhang belongs to: with the step zone beside the layer below. */
            fun strip(piece: List<Polygon>) = wanted[k]?.let { Booleans.intersection(it, Offset.offset(piece, p.overhangStepUm + CONTACT_UM)) } ?: piece
            for ((i, piece) in faces.pieces(k).withIndex()) {
                val f = faces.find(faces.id(k, i))
                if (!bodied[f]) { val s = strip(piece); whole += f to s; bare += f to s; continue }
                var off = if (reach.isEmpty()) piece else Booleans.difference(piece, reach)
                // the bed or the model no further under it than the gap a roof keeps holds it as a roof does: no support fits there
                if (off.isNotEmpty() && top < 0) off = emptyList()
                if (off.isNotEmpty()) (top until k).flatMap { within(outlines[it], off, 2 * p.overhangStepUm) }.let { if (it.isNotEmpty()) off = Booleans.difference(off, holds(it, p.overhangStepUm)) }
                // within the step of the layer below it holds itself (a locked spot's face, wanted whatever its step)
                if (off.isNotEmpty() && p.regions?.locked?.isNotEmpty() == true) within(under, off, 2 * p.overhangStepUm).let { if (it.isNotEmpty()) off = Booleans.difference(off, Offset.offset(it, p.overhangStepUm)) }
                if (off.isNotEmpty()) {
                    val gap = Booleans.intersection(off, clear.beside(top))
                    if (gap.isNotEmpty()) {
                        // (the roof beside it: of a face rising from the wall, on the layers up to the side gap higher)
                        val beside = ground + (top + 1 until n).takeWhile { tops[it] - tops[top] <= p.xyGapUm }.flatMap { beads[it].value }
                        val both = within(under, gap, 3 * p.xyGapUm) + within(beside, gap, 3 * p.xyGapUm)
                        val spans = if (both.isEmpty()) both else Offset.offset(Offset.offset(both, p.xyGapUm), -p.xyGapUm)
                        // (from the gap on to that bead, which lies up to the lines' pitch inside the roof's edge)
                        if (spans.isNotEmpty()) Polygons.group(Booleans.intersection(off, spans)).map { (o, hs) -> listOf(o) + hs }
                            .filter { Booleans.intersection(it, gap).isNotEmpty() }.flatten().let { if (it.isNotEmpty()) off = Booleans.difference(off, it) }
                    }
                }
                whole += f to strip(piece)
                val on = if (off.isEmpty()) piece else Booleans.difference(piece, off)
                held.addAll(on); holds[i] = on.isNotEmpty()
                if (off.isNotEmpty()) { bare += f to strip(off).let { s -> if (reach.isEmpty()) s else Booleans.difference(s, reach) } }
            }
            Told(held, whole, bare, holds)
        }
        val bare = java.util.TreeMap<Int, java.util.TreeMap<Int, ArrayList<Polygon>>>(); val whole = HashMap<Int, java.util.TreeMap<Int, ArrayList<Polygon>>>()
        for (k in 0 until n) for ((f, s) in by[k].bare) bare.getOrPut(f) { java.util.TreeMap() }.getOrPut(k) { ArrayList() }.addAll(s)
        for (k in 0 until n) for ((f, s) in by[k].whole) if (f in bare) whole.getOrPut(f) { java.util.TreeMap() }.getOrPut(k) { ArrayList() }.addAll(s)
        val some = BooleanArray(faces.size); for (k in 0 until n) for ((i, _) in faces.pieces(k).withIndex()) if (by[k].holds[i]) some[faces.find(faces.id(k, i))] = true
        return Generated(laid, by.map { it.held }, bare.map { (f, ps) -> Bare(ps, if (some[f]) Why.PART else if (f in isLow) Why.LOW else Why.NARROW, whole.getValue(f)) })
    }

    /** Layer [j]'s roof lines in [area] ([interfaceLines]), and how far apart they are laid (µm). */
    private fun roofLines(area: List<Polygon>, j: Int, tops: LongArray, p: Params, clear: Clearance): Pair<LongArray, Long> {
        val w = clear.widthUm(j); val pitch = Laying.interfacePitchUm(p.interfaceSpacingUm, w, tops[j] - if (j > 0) tops[j - 1] else 0L)
        return interfaceLines(area, p.grid.angleDeg + 90, pitch, w).first to pitch
    }

    /** Layer [j]'s support [ls] with no roof where no line of it is laid ([interfaceLines]): that holds nothing. */
    private fun lined(ls: LayerSupport, j: Int, tops: LongArray, p: Params, clear: Clearance): LayerSupport {
        if (ls.interfaceTop.isEmpty()) return ls
        val segs = roofLines(ls.interfaceTop, j, tops, p, clear).first
        val of = Polygons.group(ls.interfaceTop).map { (o, hs) -> listOf(o) + hs }
        val kept = of.filter { pc -> val b = pc[0].bounds(); (0 until segs.size / 4).any { i ->
            val x = (segs[4 * i] + segs[4 * i + 2]) / 2; val y = (segs[4 * i + 1] + segs[4 * i + 3]) / 2
            x in b[0]..b[2] && y in b[1]..b[3] && pc.count { Polygons.contains(it, x, y) } % 2 == 1 } }
        return if (kept.size == of.size) ls else LayerSupport(ls.base, kept.flatten(), ls.interfaceBottom, ls.walls)
    }

    /**
     * What layer [j]'s support [ls] lays under a face, as beads: the roof's lines ([interfaceLines]), with what lies between two of
     * them side by side where a spacing is set (the face's lines bridge it, as the interface's bridge the body's), the body's loop, and
     * its lines. The interface's own area says where lines may run, not that one does.
     */
    private fun beads(ls: LayerSupport, j: Int, tops: LongArray, p: Params, clear: Clearance): List<Polygon> {
        val w = clear.widthUm(j)
        fun MutableList<Polygon>.line(n: Int, closed: Boolean, xy: LongArray, from: Int = 0) =
            Walls.eachBead(n, closed, ARC_TOL_UM, { xy[from + 2 * it] }, { xy[from + 2 * it + 1] }, { w / 2 }, { _, _, _, _, _ -> 2 }) { if (it != null) add(it) }
        fun MutableList<Polygon>.lines(segs: LongArray) { for (i in 0 until segs.size / 4) line(2, false, segs, 4 * i) }
        val roof = ArrayList<Polygon>(); val body = ArrayList<Polygon>()
        if (ls.interfaceTop.isNotEmpty()) {
            val (segs, pitch) = roofLines(ls.interfaceTop, j, tops, p, clear)
            roof.lines(segs)
            if (roof.isNotEmpty() && pitch > w) Offset.offset(Offset.offset(Booleans.unionPositive(roof), (pitch - w) / 2 + CONTACT_UM), -(pitch - w) / 2 - CONTACT_UM).let { roof += it }
        }
        for (loop in ls.walls) body.line(loop.size, true, loop.xy)
        if (ls.base.isNotEmpty()) body.lines(p.grid.lines(ls.base).first)
        return (roof + body).let { if (it.isEmpty()) it else Booleans.unionPositive(it) }
    }

    /** What of [set] lies in the box round [about] grown by [byUm]. */
    private fun within(set: List<Polygon>, about: List<Polygon>, byUm: Long): List<Polygon> {
        if (set.isEmpty() || about.isEmpty()) return emptyList()
        val b = about.map { it.bounds() }
        val x0 = b.minOf { it[0] } - byUm; val y0 = b.minOf { it[1] } - byUm; val x1 = b.maxOf { it[2] } + byUm; val y1 = b.maxOf { it[3] } + byUm
        return Booleans.intersection(Booleans.unionPositive(set), listOf(Polygon(longArrayOf(x0, y0, x1, y0, x1, y1, x0, y1))))
    }

    /** [set] without what is no wider than twice [EDGE_UM]. */
    private fun edgeless(set: List<Polygon>): List<Polygon> = if (set.isEmpty()) set else Offset.offset(set, -EDGE_UM).let { if (it.isEmpty()) it else Offset.offset(it, EDGE_UM + CONTACT_UM) }

    /**
     * A layer's [roof] that stands, and how far its footing, the body or the model under it, [reach]es: its overhang step. The
     * interface over it stands on it only within that same reach ([up]): a strip never stands by leaning on the strip beside it,
     * or each layer's would step out from the last one's, a sheet over nothing.
     */
    private class Footing(val roof: List<Polygon>, val reach: List<Polygon>) {
        /** What stands on the layer above: on a footing of its own there ([fresh]), or on this roof, within its footing's reach. */
        fun up(fresh: List<Polygon>, stepUm: Long): List<Polygon> {
            val on = if (roof.isEmpty() || reach.isEmpty()) emptyList() else Booleans.intersection(holds(roof, stepUm), reach)
            return if (on.isEmpty()) fresh else if (fresh.isEmpty()) on else Booleans.unionPositive(fresh + on)
        }
        companion object { val NONE = Footing(emptyList(), emptyList()) }
    }

    /**
     * What of the support [laid] rests on nothing, by layer, read from the bed up over what is found held: laid neither within the
     * step of support held on the layer below (what lies on support that rests on nothing rests on nothing too) or of the
     * model across the bottom gap, nor by a line of the body with its foot on the model ([Feet]: read by its middle), nor
     * as a bridge no longer than the body's spacing ([bridged]). Edges no wider than twice [EDGE_UM] are not told.
     */
    private fun floating(laid: List<Laid>, away: Array<List<Polygon>>, p: Params, clear: Clearance): List<List<Polygon>> {
        val span = maxOf(0L, p.grid.pitchUm - p.lineWidthUm)
        var below: List<Polygon> = emptyList()
        return laid.indices.map { j ->
            val ls = laid[j].support; val w = clear.widthUm(j)
            // the interface beside the model with its lines' outer halves: there its area is cut to where their middles run ([Clearance.middles])
            val itf = ls.interfaceTop + ls.interfaceBottom
            val edge = if (itf.isEmpty() || clear.middles(j).isEmpty()) emptyList() else
                Booleans.intersection(Booleans.intersection(Offset.offset(Booleans.unionPositive(itf), w / 2), clear.middles(j)), laid[j].all)
                    .let { if (it.isEmpty() || away[j].isEmpty()) it else Booleans.difference(it, away[j]) }
            val all = plastic(ls, w).let { if (edge.isEmpty()) it else Booleans.unionPositive(it + edge) }
            if (j == 0 || all.isEmpty()) { below = all; return@map emptyList() }
            val reach = ArrayList(holds(below, p.overhangStepUm))
            val model = clear.standsOn(j)
            if (model.isNotEmpty()) {
                reach.addAll(holds(model, p.overhangStepUm))
                val feet = Booleans.intersection(Booleans.unionPositive(ls.walls + ls.interfaceBottom + ls.base), holds(model, p.xyGapUm + p.overhangStepUm))
                if (feet.isNotEmpty()) reach.addAll(Offset.offset(feet, w / 2, Offset.Join.ROUND))
            }
            var held = if (reach.isEmpty()) reach else Booleans.intersection(all, Booleans.unionPositive(reach))
            var rest = if (held.isEmpty()) all else Booleans.difference(all, held)
            if (rest.isNotEmpty() && held.isNotEmpty()) bridged(rest, held, span).let { if (it.isNotEmpty()) { held = Booleans.unionPositive(held + it); rest = Booleans.difference(all, held) } }
            below = held
            edgeless(rest)
        }
    }

    /**
     * What layer support [ls] lays, its lines [w] wide: its loops grown by half a line, its body, its interfaces. The
     * generator's own, like [bridged].
     */
    private fun plastic(ls: LayerSupport, w: Long): List<Polygon> {
        val loops = if (ls.walls.isEmpty()) emptyList() else Offset.offset(ls.walls, w / 2, Offset.Join.ROUND)
        val all = loops + ls.base + ls.interfaceTop + ls.interfaceBottom
        return if (all.isEmpty()) all else Booleans.unionPositive(all)
    }

    /**
     * The pieces of [unheld] that bridge between two places of [held] ([floating]): each piece touching held
     * area (within [CONTACT_UM]) in two places whose nearest points lie at least as far apart as the piece reaches along
     * the line through them, and no further than [spanUm]. The generator's own: [SupportStanding], which it is tested by, has another
     * (SupportBridgeRuleTest holds each to the same pieces).
     */
    internal fun bridged(unheld: List<Polygon>, held: List<Polygon>, spanUm: Long): List<Polygon> {
        val out = ArrayList<Polygon>()
        for ((o, hs) in Polygons.group(unheld)) {
            val piece = listOf(o) + hs
            val near = Booleans.intersection(held, Offset.offset(piece, CONTACT_UM))
            val contacts = Polygons.group(near).map { (co, chs) -> listOf(co) + chs }
            if (contacts.size < 2) continue
            var spans = false
            loop@ for (a in contacts.indices) for (b in a + 1 until contacts.size) {
                val q = nearest(contacts[a], contacts[b])
                val d = Math.hypot(q[2] - q[0], q[3] - q[1])
                if (d <= 0.0 || d > spanUm + 2 * CONTACT_UM) continue
                val ux = (q[2] - q[0]) / d; val uy = (q[3] - q[1]) / d
                var lo = Double.MAX_VALUE; var hi = -Double.MAX_VALUE
                for (pg in piece) for (i in 0 until pg.size) { val t = pg.x(i) * ux + pg.y(i) * uy; lo = minOf(lo, t); hi = maxOf(hi, t) }
                val length = hi - lo
                if (length <= spanUm && d >= length - 2 * CONTACT_UM) { spans = true; break@loop }
            }
            if (spans) out.addAll(piece)
        }
        return out
    }

    /** The nearest points of two polygon sets' boundaries: ax, ay, bx, by (µm). */
    private fun nearest(a: List<Polygon>, b: List<Polygon>): DoubleArray {
        var best = Double.MAX_VALUE; val r = DoubleArray(4)
        fun from(s: List<Polygon>, t: List<Polygon>, swap: Boolean) {
            for (p in s) for (i in 0 until p.size) {
                val px = p.x(i).toDouble(); val py = p.y(i).toDouble()
                for (q in t) for (k in 0 until q.size) {
                    val ax = q.x(k).toDouble(); val ay = q.y(k).toDouble()
                    val bx = q.x((k + 1) % q.size).toDouble(); val by = q.y((k + 1) % q.size).toDouble()
                    val dx = bx - ax; val dy = by - ay; val l2 = dx * dx + dy * dy
                    val u = if (l2 == 0.0) 0.0 else (((px - ax) * dx + (py - ay) * dy) / l2).coerceIn(0.0, 1.0)
                    val cx = ax + u * dx; val cy = ay + u * dy
                    val d = Math.hypot(px - cx, py - cy)
                    if (d < best) {
                        best = d
                        if (swap) { r[0] = cx; r[1] = cy; r[2] = px; r[3] = py } else { r[0] = px; r[1] = py; r[2] = cx; r[3] = cy }
                    }
                }
            }
        }
        from(a, b, false); from(b, a, true)
        return r
    }

    /** Layer support [l] less [away] ([floating]): no bead of its lines, [w] wide, reaches into it. */
    private fun without(l: Laid, away: List<Polygon>, w: Long): Laid {
        if (away.isEmpty()) return l
        fun less(set: List<Polygon>, by: Long) = if (set.isEmpty()) set else Booleans.difference(set, if (by == 0L) away else Offset.offset(away, by))
        val ls = l.support
        return Laid(LayerSupport(less(ls.base, w), less(ls.interfaceTop, 0), less(ls.interfaceBottom, 0), less(ls.walls, w / 2)), less(l.slivers, 0), l.all)
    }

    /** The support [generated] lays, by layer. */
    fun generate(outlines: List<List<Polygon>>, heightsUm: LongArray, p: Params, layerTopsUm: LongArray? = null): List<LayerSupport> =
        generated(outlines, heightsUm, p, layerTopsUm).layers

    /** A roof starting on a layer for faces further up ([lateRoofs]): its [area], and the [highest] layer of the faces it is for. */
    private class LateRoof(val area: List<Polygon>, val highest: Int)

    /**
     * The roofs of the locked spots' faces that start lower than the top gap under their face, by the layer they start on;
     * null where there is none. A steep underside steps out so little a layer that right under the top gap each face still
     * lies within the side gap of the model under it, where no support may be laid. In a locked spot such a face keeps its
     * column: it goes straight down until a line of interface is clear of the side gap ([Clearance.middles]), and its roof
     * starts there. What meets the model on the way down is dropped, and so is what is still within the side gap under the spot's lowest face: beside a wall
     * that goes on straight down the column would never clear it. So a locked spot's face gets no support only where no
     * column clears the side gap between the spot's highest face and its lowest, or the whole of the column is too narrow
     * to be laid. In a box of support = "where_needed" ([Regions.needed]) the faces are the ones the generator wants roof
     * under there ([wanted]), and the same holds of them.
     */
    private fun lateRoofs(outlines: List<List<Polygon>>, p: Params, layerTopsUm: LongArray?, wanted: List<List<Polygon>?>, clear: Clearance): Array<LateRoof?>? {
        val locked = p.regions?.locked.orEmpty(); val needed = p.regions?.needed.orEmpty()
        if (locked.isEmpty() && needed.isEmpty()) return null
        val n = outlines.size
        val out = arrayOfNulls<LateRoof>(n)
        for ((q, box) in (locked + needed).withIndex()) {
            val area = listOf(box.polygon())
            val faces = arrayOfNulls<List<Polygon>>(n)
            for (k in 1 until n) {
                if (outlines[k].isEmpty() || !box.spans(layerTopsUm!![k - 1], layerTopsUm[k])) continue
                if (q >= locked.size) { faces[k] = wanted[k]?.let { Booleans.intersection(it, area) }?.ifEmpty { null }; continue }
                val under = p.covered[k]?.let { Booleans.union(outlines[k - 1], it) } ?: outlines[k - 1]
                faces[k] = Booleans.intersection(Booleans.difference(outlines[k], under), area).ifEmpty { null }
            }
            val lowest = faces.indexOfFirst { it != null }
            if (lowest < 0) continue
            // top down: what no line may yet hold up on the layer above, and the faces whose roof would start on this one
            var waiting: List<Polygon> = emptyList(); var highest = -1
            for (j in n - 1 downTo maxOf(0, clear.roofUnder(lowest))) {
                // (all of it given, [generate] leaving out what is too near: the strip beside the first line is its bead's)
                if (waiting.isNotEmpty() && Booleans.difference(waiting, clear.middles(j)).isNotEmpty())
                    out[j] = out[j]?.let { LateRoof(Booleans.union(it.area, waiting), maxOf(it.highest, highest)) } ?: LateRoof(waiting, highest)
                for (k in clear.over(j) until if (j + 1 < n) clear.over(j + 1) else n) faces[k]?.let { fresh ->
                    highest = if (waiting.isEmpty()) k else maxOf(highest, k)
                    waiting = if (waiting.isEmpty()) fresh else Booleans.union(waiting, fresh)
                }
                if (waiting.isNotEmpty()) waiting = Booleans.intersection(waiting, clear.middles(j)).let { if (it.isEmpty() || outlines[j].isEmpty()) it else Booleans.difference(it, outlines[j]) }
            }
        }
        return if (out.all { it == null }) null else out
    }

    /**
     * Which of the body [laid] stands, read bottom up, a layer after another ([standing]): a piece of body holds a roof up
     * only where it is held up itself, all the way down. On the first layer every piece stands, on the bed; above it, one
     * that reaches within the step of a piece of body, or of a roof, that stands on the layer below; and one with its foot
     * on the model: the middle of its loop within the side gap and the step of the model across the bottom gap
     * ([Clearance.standsOn]), as near as the side gap lets a foot come to a slope. Beside a wall steeper than that a body
     * that starts in the air, where the room beside the wall first takes a line, stands on nothing.
     */
    private class Feet(laid: List<Laid>, private val clear: Clearance, private val p: Params) {
        private class Piece(val lines: List<Polygon>, val area: List<Polygon>, val reach: List<Polygon>)
        private val bodies: List<List<Piece>> = Parallel.map(laid.size) { j ->
            val ls = laid[j].support
            val area = plastic(LayerSupport(ls.base, emptyList(), ls.interfaceBottom, ls.walls), clear.widthUm(j))
            if (area.isEmpty()) emptyList() else {
                val lines = Booleans.unionPositive(ls.walls + ls.interfaceBottom + ls.base)
                Polygons.group(area).map { (o, hs) -> val a = listOf(o) + hs; Piece(Booleans.intersection(lines, a), a, holds(a, p.overhangStepUm)) }
            }
        }
        /** By layer, the pieces of the layer below each piece reaches. */
        private val over: List<List<List<Int>>> = Parallel.map(laid.size) { j -> if (j == 0) emptyList() else bodies[j].map { a ->
            bodies[j - 1].indices.filter { i -> val r = bodies[j - 1][i].reach; !apart(a.area, r) && Booleans.intersection(a.area, r).isNotEmpty() } } }
        private var stood = BooleanArray(0)

        private fun apart(a: List<Polygon>, b: List<Polygon>): Boolean {
            fun box(set: List<Polygon>) = set.map { it.bounds() }.let { bs -> longArrayOf(bs.minOf { it[0] }, bs.minOf { it[1] }, bs.maxOf { it[2] }, bs.maxOf { it[3] }) }
            val q = box(a); val r = box(b)
            return q[0] > r[2] || r[0] > q[2] || q[1] > r[3] || r[1] > q[3]
        }

        /** The body of layer [j] that stands, the layers asked in turn from the first; [roof]: the roof that stands on the layer below, for the next call. */
        fun standing(j: Int, roof: List<Polygon>): List<Polygon> {
            val foot by lazy { holds(clear.standsOn(j), p.xyGapUm + p.overhangStepUm) }
            val onRoof by lazy { holds(roofBelow, p.overhangStepUm) }
            val here = BooleanArray(bodies[j].size) { i -> val b = bodies[j][i]
                j == 0 || over[j][i].any { stood[it] } || onRoof.isNotEmpty() && Booleans.intersection(b.area, onRoof).isNotEmpty() ||
                    foot.isNotEmpty() && Booleans.intersection(b.lines, foot).isNotEmpty() }
            stood = here; roofBelow = roof
            return bodies[j].filterIndexed { i, _ -> here[i] }.flatMap { it.area }
        }
        private var roofBelow: List<Polygon> = emptyList()
    }

    /** Half the width (µm) of an edge of support [floating] leaves, though nothing lies under it: a geometric tolerance, not a print value; plymeld's choice. */
    private const val EDGE_UM = 10L

    /**
     * A piece of a layer's roof, the part of it its interface lines run in ([lines]), and the [face] its overhang belongs to
     * ([Faces.of]). Read in [generated]: what of the lines' area is laid ([here]), and of that what stands on a body
     * ([onBody]) and what else on the model across the gap ([onModel]).
     */
    private class RoofPiece(val piece: List<Polygon>, val lines: List<Polygon>, val face: Int) {
        var here: List<Polygon> = emptyList(); var onBody: List<Polygon> = emptyList(); var onModel: List<Polygon> = emptyList()
        /** This piece less [off]: its lines, and beside the model, where no line's middle may run ([middles]), the half line [w] / 2 their beads reach. */
        fun less(off: List<Polygon>, middles: List<Polygon>, w: Long): RoofPiece {
            val left = Booleans.difference(lines, off)
            val rim = if (left.isEmpty() || middles.isEmpty()) emptyList() else Booleans.intersection(Booleans.intersection(piece, middles), Offset.offset(left, w / 2))
            return RoofPiece(if (rim.isEmpty()) left else Booleans.union(left, rim), left, face)
        }
    }

    /** One layer of [lay]: its [support], the [slivers] of body laid as interface in it, and [all] the support on it (S). */
    private class Laid(val support: LayerSupport, val slivers: List<Polygon>, val all: List<Polygon>)

    /**
     * How close (µm) a piece of body too narrow for its loop must lie to the roof to be laid with it ([generate]): the
     * body is the support less the roof, so the two share an edge, to within the integer grid's rounding of the Booleans
     * that split them. A geometric tolerance, not a print value.
     */
    private const val CONTACT_UM = 10L
    /** Chord tolerance (µm) of the step's round offset: the offset's own default, a geometric tolerance. */
    private const val ARC_TOL_UM = 5L

    /** [set], a part of layer [k]'s downward area, kept to the boxes support is confined to ([Params.regions]) on that layer. */
    private fun inRegions(k: Int, set: List<Polygon>, p: Params, layerTopsUm: LongArray?): List<Polygon> {
        val rg = p.regions ?: return set
        if (set.isEmpty()) return set
        val bottom = layerTopsUm!![k - 1]; val top = layerTopsUm[k]
        val locked = rg.locked.filter { it.spans(bottom, top) }.map { it.polygon() }
        var s = set
        rg.chosen?.let { ch ->
            val here = (ch + rg.needed).filter { it.spans(bottom, top) }.map { it.polygon() } + locked
            s = if (here.isEmpty()) emptyList() else Booleans.intersection(s, here)
        }
        return if (s.isEmpty()) s else unblocked(s, rg, bottom, top)
    }

    /** The support [generate] lays under the roof [pieces] (each layer's): S top down, then the roof, the body, its loop. */
    private fun lay(pieces: Array<MutableList<RoofPiece>>, outlines: List<List<Polygon>>, tops: LongArray, p: Params, clear: Clearance): List<Laid> {
        val n = outlines.size
        val roof = Array(n) { j -> pieces[j].flatMap { it.piece } }
        val roofLines = Array(n) { j -> pieces[j].flatMap { it.lines } }
        // S top down: the roof on each layer and everything on the layer above, less the model grown by the side gap (what
        // lies over a layer nearer than the top gap lies over the layer above it too, or is that layer: S there is clear of it)
        val s = arrayOfNulls<List<Polygon>>(n)
        var above: List<Polygon> = emptyList()
        for (j in n - 1 downTo 0) {
            val carried = if (above.isEmpty()) above else Booleans.difference(above, clear.beside(j))
            above = if (carried.isEmpty()) roof[j] else if (roof[j].isEmpty()) carried else Booleans.union(carried, roof[j])
            s[j] = above
        }
        // from the bed only: bottom up, kept only over what is kept below (S on a layer reaches past S on the layer under it
        // only over the model and its side gap there: what rests on the model goes, with everything over it; allowing the
        // step would let the support creep in over the model a step a layer)
        if (p.onPlateOnly) for (j in 1 until n) {
            val sj = s[j]!!
            if (sj.isEmpty()) continue
            val under = s[j - 1]!!
            s[j] = if (under.isEmpty()) emptyList() else Booleans.intersection(sj, under)
        }
        return Parallel.map(n) { j ->
            val sj = s[j]!!
            if (sj.isEmpty()) return@map Laid(LayerSupport(emptyList(), emptyList(), emptyList()), emptyList(), sj)
            val w = clear.widthUm(j)
            val top = if (roofLines[j].isEmpty() || !p.onPlateOnly) roofLines[j] else Booleans.intersection(roofLines[j], sj)
            var body = if (top.isEmpty()) sj else Booleans.difference(sj, top)
            // bottom interface: the body's lowest layers on the bed, and over the model's outline on the layers just below
            var bottom: List<Polygon> = emptyList()
            val ib = p.interfaceBottomLayers
            if (ib > 0 && body.isNotEmpty()) {
                if (j < ib) { bottom = body; body = emptyList() }
                else {
                    var on: List<Polygon> = emptyList()
                    for (k in j - ib until j) if (outlines[k].isNotEmpty()) on = if (on.isEmpty()) outlines[k] else Booleans.union(on, outlines[k])
                    if (on.isNotEmpty()) {
                        val b = Booleans.intersection(body, on)
                        if (b.isNotEmpty()) { bottom = b; body = Booleans.difference(body, on) }
                    }
                }
            }
            if (bottom.isNotEmpty()) bottom = Booleans.difference(bottom, clear.middles(j))
            val free = if (body.isEmpty()) body else Offset.offset(body, -w / 2)
            // the loop's edge beside the roof on a line of the grid
            val loops = onGrid(free, top, p.grid, w)
            // a piece of body too narrow for its loop, or left off the loop by the grid, beside the roof: laid as interface with it
            var slivers: List<Polygon> = emptyList()
            if (top.isNotEmpty() && body.isNotEmpty()) {
                val laidBody = if (loops.isEmpty()) loops else Offset.offset(loops, w / 2, Offset.Join.ROUND)
                val rest = if (laidBody.isEmpty()) body else Booleans.difference(body, laidBody)
                if (rest.isNotEmpty()) {
                    val touch = Offset.offset(top, CONTACT_UM)
                    slivers = Polygons.group(rest).map { (o, hs) -> listOf(o) + hs }.filter { Booleans.intersection(it, touch).isNotEmpty() }.flatten()
                        .let { if (it.isEmpty()) it else Booleans.difference(it, clear.middles(j)) }
                }
            }
            val itf = if (slivers.isEmpty()) top else Booleans.union(top, slivers)
            // the lines' area: a line inside the body's edge, half a line inside its loop where the grid moved the loop
            val base = if (body.isEmpty()) body else if (loops === free) Offset.offset(body, -w) else if (loops.isEmpty()) loops else Offset.offset(loops, -w / 2)
            Laid(clearAboveModel(j, LayerSupport(base, itf, bottom, loops), tops, clear, p), slivers, sj)
        }
    }

    /**
     * The body's loop line [loops] (half a line in from the body's edge) with its edges beside the roof [top] on lines of
     * the body's [grid] ([generate]): across the grid's lines, in each band between two lines next to each other, the part
     * of [loops] that does not span the band from line to line (at a place along the lines where the band's width is not
     * all loop area) is left off where that part touches the roof's edge (the body's edge, half a line [w] out from the
     * loop, meets the roof; to within [CONTACT_UM]) and the roof lies across the lines from it, at the same place along
     * them, within the band or half a line past it. Its edge then lies on the line at or inside where it was, and so the
     * loop is centered on that line, over the same line of the body below or the loop on it. An edge running across the
     * lines is not moved, nor an edge along them whose band meets the roof only at its end (the roof beyond the body along
     * the lines): a loop across the lines is held on each line, bridging the spacing between, as an interface line is.
     * The rest of the loop line, away from the roof, is as it was (a body going straight down has its loop on the loop
     * below). [loops] itself where nothing moves.
     */
    private fun onGrid(loops: List<Polygon>, top: List<Polygon>, grid: Grid, w: Long): List<Polygon> {
        if (loops.isEmpty() || top.isEmpty()) return loops
        val touch = Offset.offset(top, w / 2 + CONTACT_UM)
        val near = Booleans.intersection(loops, touch)
        if (near.isEmpty()) return loops
        val a = grid.angleDeg; val pitch = grid.pitchUm.toDouble()
        var u0 = Double.MAX_VALUE; var u1 = -Double.MAX_VALUE
        for (pg in loops) for (i in 0 until pg.size) { val u = Hatch.along(a, pg.x(i).toDouble(), pg.y(i).toDouble()); u0 = minOf(u0, u); u1 = maxOf(u1, u) }
        var v0 = Double.MAX_VALUE; var v1 = -Double.MAX_VALUE
        for (pg in near) for (i in 0 until pg.size) { val v = Hatch.across(a, pg.x(i).toDouble(), pg.y(i).toDouble()); v0 = minOf(v0, v); v1 = maxOf(v1, v) }
        // the band's ends a line's width past the loop line's, so the area outside it at either end is one piece of the band
        u0 -= w; u1 += w
        val reach = w / 2.0 + CONTACT_UM
        val off = ArrayList<Polygon>()
        for (k in Math.floor(v0 / pitch).toLong()..Math.floor(v1 / pitch).toLong()) {
            val lo = k * pitch; val hi = (k + 1) * pitch
            /** The band's columns (from line to line) over the places along the lines each piece of [set] reaches. */
            fun columns(set: List<Polygon>) = Polygons.group(set).map { (o, _) ->
                var c0 = Double.MAX_VALUE; var c1 = -Double.MAX_VALUE
                for (i in 0 until o.size) { val u = Hatch.along(a, o.x(i).toDouble(), o.y(i).toDouble()); c0 = minOf(c0, u); c1 = maxOf(c1, u) }
                Hatch.band(a, c0, c1, lo, hi)
            }
            val band = listOf(Hatch.band(a, u0, u1, lo, hi))
            val inBand = Booleans.intersection(loops, band)
            if (inBand.isEmpty()) continue
            // where along the lines the band is not loop area from line to line: the columns of each piece of the band
            // outside the loop line
            val shadows = columns(Booleans.difference(band, loops))
            val short = if (shadows.isEmpty()) emptyList() else Booleans.intersection(inBand, shadows)
            if (short.isEmpty()) continue
            // where along the lines the roof lies across them from the band: its columns, the roof within the band or the
            // reach of its loop past it
            val roofHere = Booleans.intersection(top, listOf(Hatch.band(a, u0, u1, lo - reach, hi + reach)))
            if (roofHere.isEmpty()) continue
            val beside = columns(roofHere)
            for ((o, hs) in Polygons.group(short)) {
                val pc = listOf(o) + hs
                if (Booleans.intersection(pc, touch).isEmpty()) continue
                off.addAll(Booleans.intersection(pc, beside))
            }
        }
        if (off.isEmpty()) return loops
        return Booleans.difference(loops, off)
    }

    /**
     * What holds a roof piece up ([generate]): [under], what the layer below lays (its body where its loop is laid, its
     * interface, and the model), grown by [stepUm], the filament's overhang step: a piece held as a layer of the model is,
     * stepping out no further than that beyond what is under it. The step is less the offset's chord tolerance, so a
     * piece exactly a step beyond the one below does not stand by the rounding of the offset's arcs.
     */
    private fun holds(under: List<Polygon>, stepUm: Long): List<Polygon> {
        if (under.isEmpty()) return under
        val reach = stepUm - ARC_TOL_UM
        return if (reach > 0) Offset.offset(under, reach, Offset.Join.ROUND, arcTolerance = ARC_TOL_UM) else Booleans.normalize(under)
    }

    /** The model under layer [j]'s support nearer than the bottom gap, grown so that no line's middle [insideUm] inside an area's edge comes too near it. */
    private fun nearUnder(j: Int, insideUm: Long, clear: Clearance, p: Params): List<Polygon> =
        clear.under(j, 0, p.bottomGapUm).let { if (it.isEmpty()) it else Offset.offset(it, clear.widthUm(j) / 2 + insideUm) }

    /**
     * Layer [j]'s support [ls] kept the bottom gap above the model it stands on ([Clearance], [Params.bottomGapUm]; without
     * it, support is laid straight onto the model's top, an ironed show surface included): it is left out over every model
     * layer whose top lies less than the gap below the layer's bottom, every line's whole bead. The
     * [Params.interfaceBottomLayers] layers of support just above the gap become bottom interface, as on the bed.
     */
    private fun clearAboveModel(j: Int, ls: LayerSupport, tops: LongArray, clear: Clearance, p: Params): LayerSupport {
        if (p.bottomGapUm <= 0 || j == 0 || ls.base.isEmpty() && ls.interfaceTop.isEmpty() && ls.interfaceBottom.isEmpty() && ls.walls.isEmpty()) return ls
        val near = nearUnder(j, 0, clear, p)
        fun cut(set: List<Polygon>, near: List<Polygon>) = if (set.isEmpty() || near.isEmpty()) set else Booleans.difference(set, near)
        // the body's lines end half a line inside its loop, which runs along the cut
        val base = if (ls.base.isEmpty()) ls.base else cut(ls.base, nearUnder(j, clear.widthUm(j) / 2, clear, p))
        val top = cut(ls.interfaceTop, near); var bottom = cut(ls.interfaceBottom, near); val walls = cut(ls.walls, near)
        // bottom interface: support over the model just under the gap (the next interfaceBottomLayers layers' worth of height)
        var rest = base
        if (p.interfaceBottomLayers > 0 && rest.isNotEmpty()) {
            val h = tops[j] - tops[j - 1]
            val onModel = clear.under(j, p.bottomGapUm, p.bottomGapUm + p.interfaceBottomLayers * h)
            if (onModel.isNotEmpty()) {
                val itf = Booleans.intersection(rest, onModel)
                if (itf.isNotEmpty()) { bottom = if (bottom.isEmpty()) itf else Booleans.union(bottom, itf); rest = Booleans.difference(rest, onModel) }
            }
        }
        return LayerSupport(rest, top, bottom, walls)
    }
}
