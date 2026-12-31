package plymeld.core.calibrate

import plymeld.core.Feature
import plymeld.core.LayerPlanOut
import plymeld.core.Planner
import plymeld.core.PurgeTower
import plymeld.core.PurgeTowers
import plymeld.core.Scarf
import plymeld.core.SupportFilaments
import plymeld.core.Supports
import plymeld.core.ToolPath
import plymeld.core.decide.Plan
import plymeld.geom.Polygon
import plymeld.gcode.KlipperWriter
import plymeld.model.Context
import plymeld.model.Resolver
import plymeld.model.Setup
import plymeld.model.SliceSettings
import plymeld.model.withObjectOn
import plymeld.program.Exact
import plymeld.program.Extrude
import plymeld.program.LayerStart
import plymeld.program.LiftTo
import plymeld.program.PrintObject
import plymeld.program.PrintProgram
import plymeld.program.SetFan
import plymeld.program.Step
import plymeld.program.ToolChange

/**
 * The support plate: how firmly support holds to the model above it, measured per pair of filaments. The gap on top of
 * support (plan.support.gap.top) and how closely the roof's lines lie (plan.support.interface.spacing) decide whether
 * support comes off clean, tears the model, or lets its underside droop; the plate lays the same small supported pad at
 * several of each, and the person grading says how each came off and how its underside looks ([SupportReading]).
 *
 * **The pads** ([SupportPad]): one row on one base. Each is a flat plate [SupportGeometry.thick] thick whose underside
 * hangs [SupportGeometry.clear] over the base, held at the back by a wall of its own that stands on the base, open on its
 * other three sides so its support is reached and pulled from the front. The pads go by roof spacing, touching first, and
 * within a spacing by gap, smallest first, a wider space between two spacings.
 *
 * **Laid as a slice lays it**: each pad with the base under it is planned as a model of its own by the slicer's planner
 * ([Planner]: its support generator, walls, fill, order), with the job's settings and only the pad's own gap and spacing in
 * place of the job's; each path is printed at the speed, acceleration, and flow the slicer's writer lays it at
 * ([KlipperWriter.laidAt]), by the settings of the filament that lays it. A second filament for the support or its roof
 * (plan.support.filament, plan.support.interface.filament) is laid by its own tool, purged into the slicer's purge tower
 * beside the plate at each change. Left out, as belonging to a whole job and not to a path: the brim; the minimum layer
 * time's slow-down; ironing; arcs, wipes, and routed travels (a plate's paths are written point by point as given).
 *
 * **The marks**: the base's front-left corner cut off ([PlateMarks]), and in front of each pad two raised labels: nearest
 * the pad its gap in mm ("0.2"), in front of it the space between its roof's lines ("=0.4"; "=0" the lines touching).
 *
 * The base's first layer prints at the first layer's values and temperature, its layers above at the machine's print speed,
 * heating to the part filament's print temperature, waited for before the pads. Lengths in µm, speeds mm/s, accelerations
 * mm/s².
 */

/** The support plate's layout (µm). plymeld's choices, not measured: the shapes only, no value under test. */
object SupportGeometry {
    /** A pad's width, and how far its underside reaches out from its wall: wide enough for several of the support body's lines, small enough to pull off by hand. */
    const val pad = 12_000L
    /** A pad's wall, behind its underside. */
    const val wall = 3_000L
    /** A pad's thickness. */
    const val thick = 2_000L
    /** From the base's top to the pads' undersides: room for a tool to grip the support by. */
    const val clear = 10_000L
    /** Between two pads, and between the last of one roof spacing and the first of the next. */
    const val gap = 5_000L
    const val groupGap = 9_000L
    /** The base around the pads and their labels; between a label and what is behind it. */
    const val margin = 3_000L
    const val labelGap = 1_500L
    /** The base's layers (the first included), and the labels' above it. */
    const val baseLayers = 4
    const val labelLayers = 2
}

/** What lays a part of the plate: a spool on a tool (0-based), the filament's key, and the settings its lines are laid with. */
class SupportRole(val spool: String, val tool: Int, val filament: String, val settings: SliceSettings) {
    val tempC: Int get() = settings.nozzleTempC
}

/** One pad: its number (0-based; "pad 1" in the cells), the layers of air over its support, and the space between its roof's lines (µm; null = touching). */
class SupportPad(val index: Int, val gapLayers: Int, val spacingUm: Long?)

/**
 * The support plate's specification. [part], [body], [roof]: what lays the pads and the base, the support's body, and its
 * roof ([of] takes them from the setup). [gapLayers] x [spacingsUm]: every gap at every spacing (null = the roof's lines
 * touching, bead contact, as a slice lays it with plan.support.interface.spacing unset).
 */
class SupportSpec(
    val setup: Setup,
    val part: SupportRole, val body: SupportRole, val roof: SupportRole,
    val gapLayers: List<Int>, val spacingsUm: List<Long?>,
    val originXUm: Long = 0, val originYUm: Long = 0,
    /** The machine's bed levelling, run after its start template; null = none. */
    val levelGcode: String? = null,
) {
    private val g = SupportGeometry
    private val s get() = part.settings
    val layerUm: Long get() = s.layerHeightUm
    val firstLayerUm: Long get() = s.firstLayerHeightUm
    /** The pads: touching first, then each spacing; within one the gaps in order. */
    val pads: List<SupportPad> = spacingsUm.flatMap { sp -> gapLayers.map { sp to it } }.mapIndexed { k, (sp, gl) -> SupportPad(k, gl, sp) }
    /** The roof's layers a slice lays (plan.support.interface.top_layers). */
    val roofLayers: Int get() = s.supportInterfaceTop

    init {
        require(gapLayers.isNotEmpty() && spacingsUm.isNotEmpty()) { "the support plate needs at least one gap and one roof spacing" }
        require(gapLayers.all { it >= 1 }) { "a gap is at least one layer (${mm(layerUm)} mm): support laid against the model without one is one piece with it" }
        require(gapLayers.zipWithNext().all { (a, b) -> a < b }) { "the gaps are given smallest first, each once" }
        require(spacingsUm.filterNotNull().all { it > 0 }) { "a space between the roof's lines is above 0 (\"touching\" for none)" }
        require(spacingsUm.zipWithNext().all { (a, b) -> b != null && (a == null || a < b) }) { "the roof spacings are given closest first, each once (touching before any)" }
        require(roofLayers >= 1) { "the support plate measures the roof on top of support, and plan.support.interface.top_layers is 0: no roof is laid" }
        for (r in listOf(body, roof)) {
            require(r.spool == part.spool || r.tool != part.tool) { "'${r.filament}' is on the same tool as '${part.filament}': plymeld writes no filament changer, so the second filament needs a tool of its own" }
            require(r.settings.filamentDiameterMm == s.filamentDiameterMm) { "'${r.filament}' is ${r.settings.filamentDiameterMm} mm filament and '${part.filament}' ${s.filamentDiameterMm} mm: the plate prints with one diameter" }
        }
        require(body.spool == roof.spool || body.tool != roof.tool) { "'${roof.filament}' is on the same tool as '${body.filament}': plymeld writes no filament changer, so each filament needs a tool of its own" }
    }

    /** The layers from the base's top to the undersides, and the pads' own; the plate's. */
    val clearLayers: Int get() = Math.round(g.clear.toDouble() / layerUm).toInt()
    val padLayers: Int get() = maxOf(3, Math.round(g.thick.toDouble() / layerUm).toInt())
    /** The pads' first layer over their support (0-based). */
    val undersideLayer: Int get() = g.baseLayers + clearLayers
    val layers: Int get() = undersideLayer + padLayers
    /** Layer [layer]'s top (µm). */
    fun zTop(layer: Int): Long = firstLayerUm + layer * layerUm
    fun heightOf(layer: Int): Long = if (layer == 0) firstLayerUm else layerUm
    val baseTop: Long get() = zTop(g.baseLayers - 1)
    /** The pads' undersides (µm). */
    val undersideUm: Long get() = zTop(undersideLayer - 1)
    val topZ: Long get() = zTop(layers - 1)
    fun gapUm(p: SupportPad): Long = p.gapLayers * layerUm
    /** The roof's line pitch (µm) at [p]'s spacing: a line and the space, or touching lines' bead contact. */
    fun pitchUm(p: SupportPad): Long = s.supportWidthUm + (p.spacingUm ?: touchingUm)
    /** The space between touching lines as the settings count it (µm, below 0: the rounded beads overlap). */
    val touchingUm: Long get() = PlateFill.spacing(s.supportWidthUm, layerUm) - s.supportWidthUm

    fun gapLabel(p: SupportPad): String = PlateMarks.mm(gapUm(p) / 1000.0)
    fun spacingLabel(p: SupportPad): String = "=" + PlateMarks.mm((p.spacingUm ?: 0L) / 1000.0)

    /** Every pad's room along the row (µm): the pad's, or its widest label's. */
    val cellW: Long by lazy { maxOf(g.pad, pads.maxOf { maxOf(PlateMarks.labelWidth(gapLabel(it)), PlateMarks.labelWidth(spacingLabel(it))) }) }
    private val labelH: Long by lazy { pads.maxOf { maxOf(PlateMarks.labelHeight(gapLabel(it)), PlateMarks.labelHeight(spacingLabel(it))) } }
    /** The base's size (µm). */
    val baseW: Long get() = 2 * g.margin + pads.size * cellW + (pads.size - 1) * g.gap + (spacingsUm.size - 1) * (g.groupGap - g.gap)
    val baseD: Long get() = 2 * g.margin + 2 * (labelH + g.labelGap) + g.pad + g.wall
    /** Pad [p]'s underside before placing (µm: x0, y0, x1, y1), its wall behind it from y1. */
    fun underside(p: SupportPad): LongArray {
        val x0 = g.margin + p.index * (cellW + g.gap) + (p.index / gapLayers.size) * (g.groupGap - g.gap) + (cellW - g.pad) / 2
        val y0 = g.margin + 2 * (labelH + g.labelGap)
        return longArrayOf(x0, y0, x0 + g.pad, y0 + g.pad)
    }
    /** Pad [p]'s labels on the bed: its gap's nearest it, its spacing's in front, each centered on it. */
    fun labels(p: SupportPad): List<Polygon> {
        val u = underside(p); val cx = (u[0] + u[2]) / 2 + originXUm
        fun at(t: String, y: Long) = PlateMarks.label(t, cx - PlateMarks.labelWidth(t) / 2, y + originYUm)
        return at(gapLabel(p), g.margin + labelH + g.labelGap) + at(spacingLabel(p), g.margin)
    }

    /** What the base prints at: its first layer (the first layer's speed), its layers above (the machine's print speed), both held to the filament's maximum flow. */
    val adhesion: PathValues get() = PathValues(minOf(s.firstLayerSpeed, meltCap(s, s.firstLayerWidthUm, firstLayerUm)), s.defaultAccel, s.flowRatio, s.retractMm)
    val frame: PathValues get() = PathValues(minOf(s.hiddenSpeed, meltCap(s, s.outerWallWidthUm, layerUm)), s.defaultAccel, s.flowRatio, s.retractMm)

    /** The fastest a roof line is laid (mm/s): the interface's own speed, the bridge speed where it has none, held to the machine's print speed and the maximum flow of the filament that lays it. */
    val roofSpeed: Double get() = roof.settings.let { r ->
        val own = minOf(r.supportInterfaceSpeed ?: r.bridgeSpeed, r.hiddenSpeed)
        val v = if (r.speedFactor <= 1) own * r.speedFactor else minOf(own * r.speedFactor, r.hiddenSpeed)
        minOf(v, r.maxVolumetric / beadMm2(s.supportWidthUm, layerUm), r.speedMax ?: Double.POSITIVE_INFINITY) }

    /** Bead cross-section of a [w] µm line [h] µm high, mm² (the writer's bead model). */
    fun beadMm2(w: Long, h: Long): Double { val hm = h / 1000.0; return hm * (w / 1000.0 - hm * (1 - Math.PI / 4)) }
    private fun meltCap(r: SliceSettings, w: Long, h: Long) = r.maxVolumetric / (beadMm2(w, h) * r.flowRatio)

    /** The same plate placed with its front-left corner at ([x], [y]) µm on the bed. */
    fun at(x: Long, y: Long) = SupportSpec(setup, part, body, roof, gapLayers, spacingsUm, x, y, levelGcode)

    companion object {
        /**
         * The plate of [setup]'s object 0 (its filament the part's): the support's and the roof's filaments as a slice takes them
         * (SupportFilaments: plan.support.interface.filament, plan.support.filament, else the part's own).
         */
        fun of(setup: Setup, gapLayers: List<Int>, spacingsUm: List<Long?>, levelGcode: String?): SupportSpec {
            val own = setup.objects[0].spool
            // (the pairs are read with support on, as the pads are laid, whatever the config's switch says)
            val assign = SupportFilaments.of(withPads(setup), 0)
            fun role(id: String) = setup.spool(id).let { SupportRole(id, it.tool, it.material, padSettings(if (id == own) setup else setup.withObjectOn(0, id))) }
            val part = role(own)
            fun other(id: String?) = if (id == null || id == own) part else role(id)
            return SupportSpec(setup, part, other(assign?.support?.get(own)), other(assign?.iface?.get(own)), gapLayers, spacingsUm, levelGcode = levelGcode)
        }

        /**
         * The settings a pad is laid with: object 0's of [setup] with support on, standing on the model where the model is under it
         * (the base), and its flat underside held by it, not laid as a wave overhang; where the config leaves the seam undecided,
         * "back" with no scarf, as every slice before its seam decision has it. [gapUm] and [spacingUm], where given, are a pad's own.
         */
        fun padSettings(setup: Setup, gapUm: Long? = null, spacingUm: Long? = null): SliceSettings {
            var st = withPads(setup)
            gapUm?.let { st = put(st, "plan.support.gap.top.value", it / 1000.0) }
            spacingUm?.let { st = put(st, "plan.support.interface.spacing", it / 1000.0) }
            return SliceSettings.of(st, Context(0))
        }

        private fun put(st: Setup, id: String, v: Any): Setup = Plan.withObjectValue(st, id, st.objects.indices.map { if (it == 0) v else null }, "the support plate's pads")
        /** [setup] with what every pad is laid with, its own gap and spacing aside ([padSettings]). */
        private fun withPads(setup: Setup): Setup {
            var st = setup
            for ((id, v) in listOf("plan.support.enabled" to true, "plan.support.from_bed_only" to false, "plan.faces.under.wave_overhang" to false)) st = put(st, id, v)
            for ((id, v) in listOf("plan.seam" to "back", "plan.technique.scarf_seam.where" to "none")) if (Resolver.resolveOrNull(st, id, Context(0)) == null) st = put(st, id, v)
            return st
        }

        /**
         * The gaps measured by default, in whole layers: three in a row, the one a slice lays now in the middle (one layer, never
         * less than plan.support.gap.top.min; gap.top.value where it is set), or, where that is a single layer, from one layer up.
         */
        fun defaultGaps(s: SliceSettings): List<Int> = maxOf(1, Supports.Laying.of(s).topGapLayers(s.layerHeightUm) - 1).let { listOf(it, it + 1, it + 2) }

        /** The roof spacings measured by default: the lines touching (as a slice lays them with no spacing set), then one and two of the support line's width apart. */
        fun defaultSpacings(s: SliceSettings): List<Long?> = listOf(null, s.supportWidthUm, 2 * s.supportWidthUm)

        private fun mm(um: Long) = PlateMarks.mm(um / 1000.0)
    }
}

/**
 * Builds the support plate's program from its [spec]. [without]: for the read-back check's controls only, which must catch
 * them: "gap" (pad 1 laid with a layer more gap than its label says), "spacing" (pad 1's roof at another spacing than its
 * label says), "labels" (pads 1 and 2's labels changed over), "chamfer" (none), "roofspeed" (every roof line half as fast
 * again), "roof" (no roof on the last pad), "firsttemp" (the base's first layer at the pads' temperature), "padwait" (no
 * wait for the pads' temperature before them), "rooffilament" (a second filament's roof laid by the part's tool).
 */
class SupportPlate(private val spec: SupportSpec, private val without: Set<String> = emptySet()) {
    private val g = SupportGeometry

    /** The base's outline (µm, on the bed). */
    fun outline(): Polygon = spec.let { s ->
        if ("chamfer" in without) PlateMarks.box(s.originXUm, s.originYUm, s.originXUm + s.baseW, s.originYUm + s.baseD)
        else PlateMarks.base(s.originXUm, s.originYUm, s.originXUm + s.baseW, s.originYUm + s.baseD) }

    /** Pad [p] as a slice of it is given: by layer from the bed, the base under it, then its wall, then the pad and its wall as one (on the bed). */
    fun model(p: SupportPad): List<List<Polygon>> {
        val u = spec.underside(p).let { longArrayOf(it[0] + spec.originXUm, it[1] + spec.originYUm, it[2] + spec.originXUm, it[3] + spec.originYUm) }
        val under = listOf(PlateMarks.box(u[0] - g.gap / 2, u[1] - g.labelGap, u[2] + g.gap / 2, u[3] + g.wall + g.margin))
        val wall = listOf(PlateMarks.box(u[0], u[3], u[2], u[3] + g.wall)); val pad = listOf(PlateMarks.box(u[0], u[1], u[2], u[3] + g.wall))
        return List(spec.layers) { if (it < g.baseLayers) under else if (it < spec.undersideLayer) wall else pad }
    }

    /** Pad [p]'s layers as the planner plans them, the base's included. */
    fun planned(p: SupportPad): List<LayerPlanOut> {
        val gap = spec.gapUm(p) + if ("gap" in without && p.index == 0) spec.layerUm else 0L
        // touching: the space between touching lines, which is what the setting left unset gives, whatever the config sets
        val spacing = if ("spacing" in without && p.index == 0) (if (p.spacingUm == null) spec.part.settings.supportWidthUm else null) else p.spacingUm
        val job = SupportSpec.padSettings(spec.setup, gap, spacing ?: spec.touchingUm)
        val model = model(p); val tops = LongArray(model.size) { spec.zTop(it) }
        val walls = Planner.walls(job, model, tops)
        return Planner.paths(job, model, walls, Planner.regions(job, walls), tops)
    }

    /** One spool's lines of one pad (or the labels) on a layer, each with its part fan (%). */
    private class Group(val role: SupportRole, val lines: List<Pair<Extrude, Double>>)

    private fun exactly(r: SupportRole, cell: String, at: KlipperWriter.LaidAt, speedTimes: Double = 1.0) =
        Exact(cell, DoubleArray(at.speeds.size) { at.speeds[it] * speedTimes }, at.accel, at.flowRatio, r.settings.retractMm)

    fun program(): PrintProgram {
        val s = spec.part.settings
        val writers = listOf(spec.part, spec.body, spec.roof).distinctBy { it.spool }.associate { it.spool to KlipperWriter(it.settings, emptyMap(), "") }
        val byLayer = List(spec.layers) { ArrayList<Group>() }
        for (i in 0 until g.labelLayers) {
            val layer = g.baseLayers + i
            byLayer[layer] += Group(spec.part, spec.pads.flatMap { p ->
                val of = if ("labels" in without && p.index < 2 && spec.pads.size > 1) 1 - p.index else p.index
                val from = spec.underside(spec.pads[of])[0]; val dx = spec.underside(p)[0] - from
                val glyphs = spec.labels(spec.pads[of]).map { q -> Polygon(LongArray(q.xy.size) { q.xy[it] + if (it % 2 == 0) dx else 0L }) }
                val pv = spec.frame; val ex = Exact(labelCell(p), doubleArrayOf(pv.speed), pv.accel, pv.flowRatio, pv.retractMm)
                filled(glyphs, layer, s.outerWallWidthUm, ex, "Outer wall", "Top surface").map { it to s.fanMinPct }
            })
        }
        for (p in spec.pads) {
            val layers = planned(p)
            for (layer in g.baseLayers until spec.layers) {
                val l = layers[layer]
                fun roleOf(t: ToolPath) = when (t.feature) { Feature.SUPPORT -> spec.body; Feature.SUPPORT_INTERFACE -> if ("rooffilament" in without) spec.part else spec.roof; else -> spec.part }
                val kept = l.paths.withIndex().filter { (_, t) -> t.feature != Feature.IRONING && !("roof" in without && t.feature == Feature.SUPPORT_INTERFACE && p.index == spec.pads.lastIndex) }
                for ((spool, ts) in kept.groupBy { roleOf(it.value).spool }) {
                    val role = roleOf(ts.first().value); var before = -2
                    byLayer[layer] += Group(role, ts.flatMap { (at, t) ->
                        val pieces = Scarf.extrudes(t, l.topZUm, role.tool)
                        val times = if ("roofspeed" in without && t.feature == Feature.SUPPORT_INTERFACE) 1.5 else 1.0
                        // reached from another pad, or past a line laid by another filament: not the travel it was planned with
                        val moved = before != at - 1; before = at
                        pieces.zip(writers.getValue(spool).laidAt(pieces)).mapIndexed { k, (e, how) ->
                            val laid = e.withExact(exactly(role, padCell(p, t.feature.label), how, times))
                            (if (k == 0 && moved) laid.withRetract(true) else laid) to how.fanPct }
                    })
                }
            }
        }
        return assemble(byLayer, writers)
    }

    /** The layers in print order: on each, the tool in hand first, then a change (and its purge) to each other filament the layer needs. */
    private fun assemble(byLayer: List<List<Group>>, writers: Map<String, KlipperWriter>): PrintProgram {
        val s = spec.part.settings; val setup = spec.setup
        val roles = listOf(spec.part, spec.body, spec.roof).distinctBy { it.spool }
        val order = ArrayList<List<SupportRole>>(); var last = spec.part
        for (gs in byLayer) { val need = roles.filter { r -> gs.any { it.role.spool == r.spool } }
            val here = need.filter { it.spool == last.spool } + need.filter { it.spool != last.spool }
            order += here; here.lastOrNull()?.let { last = it } }
        val changes = IntArray(spec.layers); last = spec.part
        for ((i, rs) in order.withIndex()) for (r in rs) if (r.spool != last.spool) { changes[i]++; last = r }
        val b = outline().bounds()
        val obj = PrintObject("support_plate", doubleArrayOf(b[0] / 1e3, b[1] / 1e3, b[2] / 1e3, b[1] / 1e3, b[2] / 1e3, b[3] / 1e3, b[0] / 1e3, b[3] / 1e3), (b[0] + b[2]) / 2e3, (b[1] + b[3]) / 2e3)
        val tower: PurgeTower? = if (changes.all { it == 0 }) null
            else PurgeTowers.beside(setup, 0, s, "the support plate", obj, changes, LongArray(spec.layers) { spec.zTop(it) })
        val drop = (Resolver.resolveOrNull(setup, "hardware.filament.temperature.idle_drop", Context(0))?.value as Number?)?.toInt()?.takeIf { it > 0 }

        val steps = ArrayList<Step>()
        spec.levelGcode?.let { steps += plymeld.program.Custom("bed levelling (hardware.machine.<key>.gcode.level)", it) }
        val part = spec.part; val firstC = if ("firsttemp" in without) part.tempC else s.nozzleTempFirstC
        steps += FirstLayerTemperature.start(part.tool, firstC)
        var fan = 0.0
        fun lay(e: Extrude, pct: Double) { if (pct != fan) { steps += SetFan(pct); fan = pct }; steps += e }
        var hand = part
        fun towerLines(ps: List<ToolPath>, layer: Int) {
            for (p in ps) {
                val e = Extrude(p.feature.label, p.xy, p.closed, spec.zTop(layer), p.widthUm, p.heightUm, hand.tool)
                if (layer == 0) { val a = spec.adhesion
                    lay(e.withExact(Exact(TOWER, doubleArrayOf(minOf(a.speed, tower!!.firstLayerSpeed ?: a.speed)), a.accel, a.flowRatio, a.retractMm)), 0.0) }
                else { val at = writers.getValue(hand.spool).laidAt(listOf(e)).single(); lay(e.withExact(exactly(hand, TOWER, at)), hand.settings.fanMinPct) }
            }
        }
        for (layer in 0 until spec.layers) {
            // the pads at the print temperature from their first line: where the base's first layer was at another, the head parked in
            // front of the base while it is waited for
            if (layer == g.baseLayers && firstC != part.tempC && "padwait" !in without)
                steps += FirstLayerTemperature.waitParked(part.tool, part.tempC, spec.baseTop + s.zHopUm, spec.originXUm + spec.baseW / 2, spec.originYUm - PlateGeometry.parkFront)
            steps += LayerStart(layer, spec.zTop(layer), spec.heightOf(layer))
            if (layer < g.baseLayers) {
                if (layer == 1) steps += FirstLayerTemperature.heatToward(part.tool, firstC, part.tempC)
                val pv = if (layer == 0) spec.adhesion else spec.frame
                val ex = Exact(baseCell(layer), doubleArrayOf(pv.speed), pv.accel, pv.flowRatio, pv.retractMm)
                for (e in filled(listOf(outline()), layer, if (layer == 0) s.firstLayerWidthUm else s.outerWallWidthUm, ex, "Outer wall", if (layer == 0) "Bottom surface" else "Internal solid infill"))
                    lay(e, if (layer == 0) 0.0 else s.fanMinPct)
            }
            val here = tower?.takeIf { layer <= it.top }?.layer(layer, changes[layer]); var k = 0; var based = here == null
            fun towerBase() { if (!based) { towerLines(here!!.base, layer); based = true } }
            for (r in order[layer]) {
                if (r.spool != hand.spool) {
                    towerBase()
                    steps += ToolChange(r.tool, r.spool, r.tempC, hand.tool, drop?.let { hand.tempC - it })
                    hand = r
                    here?.purges?.get(k)?.let { towerLines(it, layer) }; k++
                }
                for (gr in byLayer[layer]) if (gr.role.spool == r.spool) for ((e, pct) in gr.lines) lay(e, pct)
            }
            towerBase()
        }
        steps += LiftTo(spec.topZ + s.zHopUm)
        return PrintProgram(steps, listOf(obj), exact = true)
    }

    /** [outlines] filled solid on [layer] in [lw] µm lines, the angle turning by layer so neighbors cross. */
    private fun filled(outlines: List<Polygon>, layer: Int, lw: Long, ex: Exact, ring: String, line: String): List<Extrude> {
        val h = spec.heightOf(layer); val z = spec.zTop(layer)
        val (rings, lines) = PlateFill.fill(outlines, lw, h, if (layer % 2 == 0) 45.0 else 135.0)
        return rings.map { Extrude(ring, it, true, z, lw, h, tool = spec.part.tool, exact = ex) } + lines.map { Extrude(line, it, false, z, lw, h, tool = spec.part.tool, exact = ex) }
    }

    /** The plate's g-code: the machine's start and end, everything between exactly as specified. [pressureAdvance]: by tool. */
    fun gcode(version: String, pressureAdvance: Map<Int, Double> = emptyMap()): String =
        java.io.StringWriter().also { KlipperWriter(spec.part.settings, spec.setup.foreignTemplateVars, version, toolHeat = plymeld.core.ToolHeats.of(spec.setup), pressureAdvance = pressureAdvance).write(program(), it) }.toString()

    companion object {
        /** The cells: the base's layers, a pad's labels, a pad's lines of a feature, the purge tower's. */
        fun baseCell(layer: Int) = if (layer == 0) "adhesion:base" else "base ${layer + 1}"
        fun labelCell(p: SupportPad) = "label ${p.index + 1}"
        fun padCell(p: SupportPad, feature: String) = "pad ${p.index + 1} ${feature.lowercase()}"
        const val TOWER = "purge tower"
    }
}
