package plymeld.core.calibrate

/**
 * Reads a calibration plate's g-code back and checks every cell against the plate's specification
 *: the cells each layer should have are
 * there, and each extrusion move's speed, acceleration, flow ratio, line width (as declared, and by its filament per
 * mm), temperature and part fan are the specification's. Its reference is the [CalibrationSpec], not the program the writer was given; it
 * parses the text the printer will run. Returns the problems (empty = the plate prints as specified).
 */
object CalibrationCheck {
    /**
     * An extrusion move; [widthMm]: the line width the g-code declares for its path (`; LINE_WIDTH:` / `;WIDTH:`), NaN if none;
     * [tempC]: the nozzle temperature last set (M104 or M109); [reachedC]: the temperature last waited for (M109), null once a
     * later M104 set another (so the nozzle may not be there yet).
     */
    private class Move(val cell: String, val zUm: Long, val lenMm: Double, val e: Double, val fMmMin: Double, val accel: Double, val tempC: Int?, val fanPct: Double, val layer: Int, val widthMm: Double,
                       val reachedC: Int? = null, val layerZUm: Long = zUm, val path: Path = Path())

    /** The path a move is of (extruding moves end to end, declared one width), by its moves' most plastic per mm. */
    private class Path { var mostPerMm = 0.0 }

    /**
     * The melt plate's read layer (0-based) for band [b], by the plate's own figures, not the specification's bands:
     * the bases, band 1's body [PlateGeometry.meltFirstBody] in whole layers ([PlateGeometry.meltBodyLayers]) and its read
     * layer; each later band two layers higher (a settling layer after its wait, then its read layer).
     */
    private fun meltReadLayerByRule(spec: CalibrationSpec, b: Int): Int = spec.baseLayers + PlateGeometry.meltBodyLayers(spec.layerUm) + 2 * b

    /**
     * The width (µm) a cell's lines are on the layer whose top is [zUm], by the specification: each tube's own on every layer
     * (their widths are the test); the melt strips the plate's own (now they vary by thickness, not width); every
     * other line the first layer's width on the first layer, the plate's own above it.
     */
    private fun widthUm(spec: CalibrationSpec, cell: String, zUm: Long): Long {
        val c = cell.removePrefix("adhesion:")
        return when {
            meltStrip(c) != null -> spec.widthUm
            c.startsWith("tube ") -> spec.tubes!!.widthsUm[c.removePrefix("tube ").toInt() - 1]
            // the wave beads the tool's bore wide (as the planner lays them), the controls' lines their own width
            c.startsWith("waves ") -> spec.waves!!.params.beadUm
            c.startsWith("as laid ") -> spec.waves!!.lineUm
            zUm == spec.layerUm -> spec.firstWidthUm
            else -> spec.widthUm
        }
    }

    /**
     * Melt strip [k]'s thickness (µm), worked out here from the tool's layer.height.max and the bore (the decision), not
     * from the generator's list: six strips, the thickest at the tool's layer.height.max, each next one in front a tenth of the bore
     * thinner.
     */
    private fun stripHeightUm(spec: CalibrationSpec, k: Int): Long = spec.melt!!.let { mt -> mt.maxHeightUm - Math.round((5 - k) * mt.boreUm / 10.0) }

    /** A melt strip's cell label ("melt 2.mid.3") as its band, surface, and strip (0-based), or null (not a strip). */
    private fun meltStrip(cell: String): IntArray? {
        val m = Regex("melt (\\d+)\\.(fast|mid|slow)\\.(\\d+)").matchEntire(cell.removePrefix("adhesion:")) ?: return null
        return intArrayOf(m.groupValues[1].toInt() - 1, MeltTerraces.SURFACES.indexOf(m.groupValues[2]), m.groupValues[3].toInt() - 1)
    }

    /** The plate's ordinary line width (mm) on the layer whose top is [zUm]: the first layer's on the first layer. */
    private fun lineW(spec: CalibrationSpec, zUm: Long) = (if (zUm == spec.layerUm) spec.firstWidthUm else spec.widthUm) / 1000.0

    fun check(spec: CalibrationSpec, given: String): List<String> {
        // the file's layers are the design's shifted up by the first layer's extra thickness (CalibrationPlate.shifted): read
        // back with every Z lowered by it, so each checker below finds the design's layers (the first layer's own thickness
        // stays in its filament per mm, expected at CalibrationSpec.firstLayerUm)
        val gcode = unshift(given, spec.firstLayerUm - spec.layerUm)
        val moves = parse(gcode, spec.tool)
        val problems = ArrayList<String>()
        fun bad(s: String) { if (problems.size < 50) problems += s }
        // by layer: every move at its own height but the melt strips, which stand on their floor at their own thickness
        // and belong to the layer they print on (their heights are [meltGeometry]'s), and the wave shelves' upper layers'
        // (a scarf seam's ramp there rises to its layer's top)
        val byLayer = moves.groupBy { if (meltStrip(it.cell) != null || it.cell.startsWith(Waves.SHELF_CELL)) it.layerZUm else it.zUm }
        val layers = (spec.topUm / spec.layerUm).toInt()
        val times by lazy { timed(gcode, parks = spec.minLayerTimeS > 0) }
        for ((z, ms) in byLayer) if (z % spec.layerUm != 0L || z <= 0 || z > spec.topUm) bad("${ms.size} extrusion move(s) at z ${z / 1000.0}, which is no layer of the plate (cells ${ms.map { it.cell }.distinct().joinToString()})")
        // the bands start above the bases (their first read layer on top of them)
        if (spec.bands.first().fromUm < spec.baseLayers * spec.layerUm) bad("band 1 starts at z ${spec.bands.first().fromUm / 1000.0}, inside the ${spec.baseLayers}-layer bases")
        for (layer in 0 until layers) {
            val z = (layer + 1) * spec.layerUm
            val here = byLayer[z].orEmpty()
            val want = buildList {
                // above the bands' top (the wave gauges' up-steps above the last band): the gauges only, worked out below
                if (z > spec.bands.last().readToUm) { spec.waves?.let { add("wave gauge") }; return@buildList }
                if (spec.ruler) add(if (layer == 0) "adhesion:post" else "post")
                // the bases' layers: the post and every family's base, nothing of the tests
                if (layer < spec.baseLayers) { for (p in spec.parts) if (p != Part.POST) add((if (layer == 0) "adhesion:" else "") + "base ${p.key}"); return@buildList }
                // the melt test: each step's body below its floor, the floor directly under its read layer, its strips on
                // that, nothing above
                spec.melt?.let { mt -> for (b in spec.bands.indices) for (s in 0 until 3) {
                    val read = spec.meltReadLayer(b)
                    if (layer < read - 1) add((if (layer == 0) "adhesion:" else "") + mt.bodyLabel(b, s))
                    else if (layer == read - 1) add((if (layer == 0) "adhesion:" else "") + mt.floorLabel(b, s))
                    else if (layer == read) for (k in 0 until mt.count) add(mt.label(b, s, k))
                } }
                if (spec.ledges != null) add(if (layer == 0) "adhesion:ledges" else "ledges")
                spec.strings?.let { st -> for (j in 1..st.posts) add((if (layer == 0) "adhesion:" else "") + "post $j") }
                spec.tubes?.let { tb -> if (layer < tb.layers) for (k in tb.widthsUm.indices) add((if (layer == 0) "adhesion:" else "") + "tube ${k + 1}") }
                spec.fit?.let { f ->
                    if (layer >= f.fromLayer && layer < f.fromLayer + f.blockLayers) add((if (layer == 0) "adhesion:" else "") + "fit block")
                    else if (layer < f.fromLayer) add((if (layer == 0) "adhesion:" else "") + "pedestal")
                    if (layer < f.pegLayers) add((if (layer == 0) "adhesion:" else "") + "peg")
                }
                if (spec.bridges != null) {
                    add(if (layer == 0) "adhesion:pier" else "pier")
                    if (layer > 0 && spec.bands.any { it.readToUm == z }) { add("deck 1"); add("deck 2") }
                }
                // the wave shelves: the spine below the shelves; the shelves' layers on the top of their band's read part,
                // worked out here from the band and the layer count: the first the spine, a waved shelf per reach and an as-laid one where it has a control, the rest
                // the spine and shelves as one, as a slice lays them (their outer walls at least; what else is [waveUpper]'s); the gauges from the base to their up-steps' top, the up-steps' steps of the gauge above the
                // shelves' underside; nothing else above the shelves
                spec.waves?.let { wv ->
                    val firstShelf = (spec.bands[wv.band].readToUm / spec.layerUm).toInt() - wv.shelfLayers
                    val pre = if (layer == 0) "adhesion:" else ""
                    // each pair's labels: raised on the base, as many layers as the other plates' labels
                    if (layer < spec.baseLayers + Waves.LABEL_LAYERS) for (k in 1..wv.reachesUm.size) add(pre + "wave label $k")
                    if (layer <= firstShelf) add(pre + "wave spine")
                    if (layer < firstShelf + Waves.UP_STEPS * wv.stepLayers) add(pre + "wave gauge")
                    if (layer == firstShelf) for (k in 1..wv.reachesUm.size) { add("waves $k"); if (wv.hasControl(k - 1)) add("as laid $k") }
                    else if (layer > firstShelf && layer < firstShelf + wv.shelfLayers) add(SHELF_OUTER)
                }
            }
            val have = here.map { it.cell }.distinct()
            for (c in want) if (c !in have) bad("layer $layer (z ${z / 1000.0}): no '$c' cell")
            // the writer's prime line on the first layer is no cell of the plate's (PrimeLine; its own rules place it)
            // (the wave shelves' upper layers: every feature a slice lays there, a cell each)
            val upper = SHELF_OUTER in want
            fun wanted(c: String) = c in want || (upper && c.startsWith(Waves.SHELF_CELL))
            for (c in have) if (!wanted(c) && !(layer == 0 && Part.isPrimeLine(c))) bad("layer $layer (z ${z / 1000.0}): a '$c' cell the specification does not have")
            val band = spec.readBand(z)
            // the wave shelves' layers: their cells at the shelves' own conditions (a slice's wave overhangs': the
            // filament's print temperature and part fan), whatever their band's; worked out from the layer count here
            val shelfConditions = spec.waves?.let { wv ->
                val firstShelf = (spec.bands[wv.band].readToUm / spec.layerUm).toInt() - wv.shelfLayers
                if (layer >= firstShelf && layer < firstShelf + wv.shelfLayers) wv else null
            }
            // (the gauges too, on those layers: they print with the shelves, after the switch)
            fun isShelfCell(c: String) = c == "wave spine" || c.startsWith(Waves.SHELF_CELL) || c == "wave gauge" || c.startsWith("waves ") || c.startsWith("as laid ")
            // the wave gauges and the ruler post alone on a layer: slowed for the minimum layer time as a slice slows one ([gaugeLayer])
            val alone = spec.waves?.job?.takeIf { j -> j.slowDownForCooling && layer > 0 && Waves.gaugesAlone(have) }
            if (alone != null) gaugeLayer(spec, alone, here, times.getOrElse(layer) { LayerTime() })?.let { bad("layer $layer (z ${z / 1000.0}): the wave gauges alone: $it") }
            for (mv in here) {
                if (!wanted(mv.cell)) continue      // reported above
                val sc = shelfConditions?.takeIf { isShelfCell(mv.cell) }
                // temperature and fan: the first layer's temperature and the fan off on the adhesion layer; the bases above it
                // heating toward band 0's, the fan off; the band's own in its read part
                if (layer == 0) {
                    if (mv.tempC != spec.firstTempC) bad("layer 0: '${mv.cell}' at ${mv.tempC} C, not ${spec.firstTempC} C (the first layer's temperature)"); if (mv.fanPct != 0.0) bad("layer 0: fan ${fmt(mv.fanPct)} %, not off")
                } else if (layer < spec.baseLayers) {
                    if (mv.tempC != spec.firstTempC && mv.tempC != spec.bands[0].tempC) bad("layer $layer: '${mv.cell}' at ${mv.tempC} C, neither the first layer's ${spec.firstTempC} C nor band 1's ${spec.bands[0].tempC} C (the bases heating toward it)")
                    if (mv.fanPct != 0.0) bad("layer $layer: fan ${fmt(mv.fanPct)} %, not off")
                } else if (sc != null) {
                    if (mv.tempC != sc.tempC) bad("the wave shelves (z ${z / 1000.0}): '${mv.cell}' at ${mv.tempC} C, not ${sc.tempC} C (a slice's wave overhangs')")
                    if (Math.abs(mv.fanPct - sc.fanPct) > 0.5) bad("the wave shelves (z ${z / 1000.0}): '${mv.cell}' at fan ${fmt(mv.fanPct)} %, not ${fmt(sc.fanPct)} % (a slice's wave overhangs')")
                } else if (band != null) {
                    if (mv.tempC != band.tempC) bad("band ${band.index} (z ${z / 1000.0}): '${mv.cell}' at ${mv.tempC} C, not ${band.tempC} C")
                    if (Math.abs(mv.fanPct - band.fanPct) > 0.5) bad("band ${band.index} (z ${z / 1000.0}): fan ${fmt(mv.fanPct)} %, not ${fmt(band.fanPct)} %")
                }
                // printed only once its temperature has been reached: a wait (M109) for it came after it was set (
                // on the melt plate a band's settling and read layers come after its wait). Settling layers on the filament
                // plate, and the bases above the first layer, print while the temperature changes: not read, not checked
                val wantC = if (layer == 0) spec.firstTempC else if (layer < spec.baseLayers) null else sc?.tempC ?: band?.tempC
                if (wantC != null && mv.tempC == wantC && mv.reachedC != wantC)
                    bad("z ${z / 1000.0} '${mv.cell}': printed before its temperature, $wantC C, was reached (no wait, M109, for it since it was set)")
                // the wave shelves' upper layers: a slice's lines, each feature by the job's settings
                if (mv.cell.startsWith(Waves.SHELF_CELL)) { shelfMove(spec, mv)?.let { bad("z ${z / 1000.0} '${mv.cell}': $it") }; continue }
                // flow ratio: filament per mm against the bead model
                val pv = if (alone == null) values(spec, mv.cell) else values(spec, mv.cell).let { PathValues(Double.NaN, it.accel, it.flowRatio, it.retractMm) }
                // its width: each melt strip's and each tube's own on every layer, the rest the first layer's on the first
                // layer; filament per mm the bead model's at that width and the layer's height
                val wantW = widthUm(spec, mv.cell, z)
                // its thickness: a melt strip's own, the first layer's on the first layer (CalibrationSpec.firstLayerUm), every other line the layer's
                val wantH = meltStrip(mv.cell)?.let { stripHeightUm(spec, it[2]) } ?: (if (z == spec.layerUm) spec.firstLayerUm else spec.layerUm)
                // a wave bead: its own section (plan.technique.wave_overhang.line.area), nothing to squash it against; less where its
                // strip is narrower than the spacing, or a link joins two fronts (waveStrips holds each front to its strip)
                val expectE = if (mv.cell.startsWith("waves ")) spec.waves!!.beadAreaMm2 / spec.filamentMm2 * pv.flowRatio
                    else MeltTerraces.bead(wantW, wantH) / spec.filamentMm2 * pv.flowRatio
                val offE = (mv.e / mv.lenMm - expectE).let { if (mv.cell.startsWith("waves ") && it < 0) 0.0 else Math.abs(it) }
                if (offE > expectE * 0.01 + 2e-5 / mv.lenMm) bad("z ${z / 1000.0} '${mv.cell}': ${fmt(mv.e / mv.lenMm, 5)} mm of filament per mm, not ${fmt(expectE, 5)} (a ${wantW / 1000.0} mm line ${wantH / 1000.0} mm thick, flow ratio ${pv.flowRatio})")
                if (Math.abs(mv.widthMm - wantW / 1000.0) > 5e-4 || mv.widthMm.isNaN()) bad("z ${z / 1000.0} '${mv.cell}': declared ${fmt(mv.widthMm, 3)} mm wide, not ${fmt(wantW / 1000.0, 3)}")
                if (Math.abs(mv.accel - pv.accel) > 0.5) bad("z ${z / 1000.0} '${mv.cell}': acceleration ${fmt(mv.accel)}, not ${fmt(pv.accel)}")
                if (!pv.speed.isNaN() && Math.abs(mv.fMmMin / 60 - pv.speed) > 1.0 / 60 + 1e-9) bad("z ${z / 1000.0} '${mv.cell}': ${fmt(mv.fMmMin / 60, 2)} mm/s, not ${fmt(pv.speed, 2)}")
            }
        }
        // every layer at least the minimum layer time: its moves at their feed rates (a lower bound) and its pause
        if (spec.minLayerTimeS > 0) {
            val short = times.map { it.total }.withIndex().filter { it.value < spec.minLayerTimeS - TIME_TOL }
            if (short.isNotEmpty()) bad("${short.size} layer(s) shorter than the minimum layer time ${fmt(spec.minLayerTimeS, 1)} s, e.g. layer ${short.first().index} at ${fmt(short.first().value, 1)} s")
        }
        return problems + geometry(spec, gcode) + baseFill(spec, gcode) + ringRetractions(spec, gcode)
    }

    /** The cell of the outer walls on the wave shelves' upper layers. */
    private const val SHELF_OUTER = Waves.SHELF_CELL + "outer wall"

    /**
     * What is wrong with [mv], a line of the wave shelves' upper layers, by the job's settings ([Waves.job]), worked out here
     * from them and not from the plate's program; null = nothing. The features checked are the ones a slab has (walls, solid
     * and sparse infill, the top surface; another, such as ironing where the job asks for it, is not): a visible line (the
     * outer wall, the top surface) at the visible lines' speed and acceleration, an inner wall at the inner walls', a hidden
     * one at the machine's print speed and acceleration, the speed held to the filament's maximum flow for the width the g-code declares; the fills their
     * settings' width; the filament per mm the bead model's at the declared width, a wall of varying width at most that and
     * at least half of it, a solid fill's line down the ground its lines leave no less than the narrowest line's. The fill over the waves is their cover, at the cover's own speed and acceleration, solid fill's
     * width; another line may be as slow as the shelves' layers are over the waves ([overWaves]), where [waveUpper] looks for
     * it. Where the job slows short walls or short lines (motion.short_walls, motion.steady), or lays scarf
     * seams, a line may be slower, and a scarf's ramp thinner.
     */
    private fun shelfMove(spec: CalibrationSpec, mv: Move): String? {
        val job = spec.waves!!.job
        val feature = mv.cell.removePrefix(Waves.SHELF_CELL)
        val wall = feature == "outer wall" || feature == "inner wall"
        val cover = feature == COVER
        val visible = feature == "outer wall" || feature == "top surface"
        val inner = feature == "inner wall"
        val fillW = when (feature) { "internal solid infill" -> job.solidWidthUm; "sparse infill" -> job.sparseWidthUm; "top surface" -> job.topWidthUm; COVER -> job.solidWidthUm; else -> null }
        if (!wall && fillW == null) return null
        if (mv.widthMm.isNaN()) return "no declared width"
        // the strip of the spine left beside the cover, too narrow for lines across it, is filled with loops as wide as fill it
        val strip = upperLayer(spec, mv.layerZUm) == 1 && feature == "internal solid infill"
        // a line that fills ground a solid fill's lines leave (FillGaps) is as wide as that ground, from the narrowest line to the
        // widest the walls lay, declared at its widest: whether there is such ground where it lies, [gapLines] reads. Move by
        // move it lays the mean of its ends' widths, so its fullest move lays no less than the mean of its declared width and
        // the narrowest line's. A fill's path running on into such ground is declared at its fill's width, which the path is
        // laid at but for that stretch
        val mayNarrow = feature in SOLID_FILLS
        val ownWidth = fillW != null && Math.abs(mv.widthMm - fillW / 1000.0) <= 5e-4
        fun plastic(widthUm: Double) = MeltTerraces.bead(Math.round(widthUm), spec.layerUm) / spec.filamentMm2 * job.flowRatio
        val inGap = mayNarrow && !ownWidth && mv.path.mostPerMm >= 0.99 * plastic((mv.widthMm * 1000 + job.minBeadUm) / 2) && mv.widthMm >= job.minBeadUm / 1000.0 - 5e-4 && mv.widthMm <= job.maxBeadFor(job.innerWallWidthUm) / 1000.0 + 5e-4
        if (fillW != null && !inGap && Math.abs(mv.widthMm - fillW / 1000.0) > (if (strip) 0.5 * fillW / 1000.0 else 5e-4)) return "declared ${fmt(mv.widthMm, 3)} mm wide, not ${fmt(fillW / 1000.0, 3)} (the job's)"
        val area = MeltTerraces.bead(Math.round(mv.widthMm * 1000), spec.layerUm)
        val perMm = mv.e / mv.lenMm; val want = area / spec.filamentMm2 * job.flowRatio
        val nominal = if (feature == "outer wall") job.outerWallWidthUm else job.innerWallWidthUm
        val scarfs = feature == "outer wall" && job.scarf != "none"
        val slack = want * 0.01 + 2e-5 / mv.lenMm
        val least = if (scarfs) 0.0 else if (wall && Math.abs(mv.widthMm - nominal / 1000.0) > 5e-4) 0.5
            else if (inGap || (mayNarrow && ownWidth && mv.path.mostPerMm >= want * 0.99)) MeltTerraces.bead(job.minBeadUm, spec.layerUm) / area else 1.0
        if (perMm > want * (if (scarfs) maxOf(1.0, job.scarfFlow) else 1.0) + slack || perMm < want * least - slack)
            return "${fmt(perMm, 5)} mm of filament per mm, not ${fmt(want, 5)} (a ${fmt(mv.widthMm, 3)} mm line ${spec.layerUm / 1000.0} mm thick, flow ratio ${job.flowRatio})"
        val machine = job.hiddenSpeed
        fun held(own: Double) = minOf(if (job.speedFactor <= 1.0) own * job.speedFactor else minOf(own * job.speedFactor, maxOf(own, machine)),
            job.maxVolumetric / area, job.speedMax ?: Double.POSITIVE_INFINITY)
        val up = upperLayer(spec, mv.layerZUm)
        val v = held(if (cover) job.waveCoverSpeed else if (visible) job.visibleSpeed else if (inner) job.innerWallSpeed else machine)
        val slow = overWaves(job, up)?.let(::held)
        val slowed = (wall && job.shortWallLengthMm != null) || job.steadyShare != null || scarfs
        val tol = 1.0 / 60 + v * 0.002
        val at = mv.fMmMin / 60
        val slowHere = !cover && slow != null && Math.abs(at - slow) <= tol
        if (!slowHere && (at > v + tol || (!slowed && at < v - tol))) return "${fmt(at, 2)} mm/s, not ${fmt(v, 2)} (a ${if (cover) "wave cover's" else if (visible) "visible line's" else if (inner) "inner wall's" else "hidden line's"}, by the job's settings)"
        val usual = if (visible) job.visibleAccel else if (inner) job.innerWallAccel else job.defaultAccel
        val a = minOf(if (cover) job.waveCoverAccel else if (slowHere && up == 1) minOf(usual, job.waveCoverAccel) else usual, job.accelMax ?: Double.POSITIVE_INFINITY)
        if (Math.abs(mv.accel - a) > 0.5) return "acceleration ${fmt(mv.accel)}, not ${fmt(a)}"
        return null
    }

    /** The feature name of a wave overhang's cover in the shelves' cells. */
    private const val COVER = "wave overhang, cover"
    /** The fills of the shelves' upper layers that a line may fill a gap of (FillGaps). */
    private val SOLID_FILLS = setOf("internal solid infill", "top surface", COVER)
    /** Which layer above the wave shelves' first the one topping at [zUm] is (1 = right over the waves), from the band and the layer count. */
    private fun upperLayer(spec: CalibrationSpec, zUm: Long): Int { val wv = spec.waves!!
        return (zUm / spec.layerUm).toInt() - 1 - ((spec.bands[wv.band].readToUm / spec.layerUm).toInt() - wv.shelfLayers) }
    /** A slice's speed (mm/s) for a line over wave beads [up] layers above them: the cover's on the first, then a lifted bridge's listed steps past it, one a layer; null past the listed ones. */
    private fun overWaves(job: plymeld.model.SliceSettings, up: Int): Double? =
        if (up == 1) job.waveCoverSpeed else job.bridgeRampListed.map { minOf(it, job.bridgeSpeed) }.filter { it > job.waveCoverSpeed }.getOrNull(up - 2)

    /**
     * One layer's time by the g-code (s), accelerations left out: [wait], its dwells; [total], every move at its feed rate and
     * the dwells; and [direct], what the layer takes at the least without its wait: its lines ([lines]) and, between them and to the wait,
     * straight travels without their lifts or detours, as a slice's cooling counts a layer.
     */
    private class LayerTime { var total = 0.0; var wait = 0.0; var lines = 0.0; var travels = 0.0; val direct get() = lines + travels }

    /**
     * Each layer's [LayerTime]. The end g-code's moves are no part of the last layer: where every layer parks ([parks]: the plate has a minimum
     * layer time) it ends once the head has parked and waited after the plate's last line (its first travel from there, and the wait
     * before any other move), else with that line.
     */
    private fun timed(gcode: String, parks: Boolean): List<LayerTime> {
        val out = ArrayList<LayerTime>()
        var x = Double.NaN; var y = Double.NaN; var z = Double.NaN; var f = 0.0
        // the travel since the last line (or the layer's start): where it began, and its fastest feed rate (mm/min)
        var fromX = Double.NaN; var fromY = Double.NaN; var fast = 0.0
        fun travelled() { out.lastOrNull()?.let { if (fast > 0 && !fromX.isNaN()) it.travels += Math.hypot(x - fromX, y - fromY) / (fast / 60) }; fromX = x; fromY = y; fast = 0.0 }
        val all = gcode.lines(); val lastLine = all.indexOfLast { it.trim() == "; CELL END" }
        var parked = false
        for ((i, raw) in all.withIndex()) {
            if (!parks && lastLine in 0 until i) break
            val l = raw.trim()
            if (l.startsWith(";LAYER_CHANGE") || l.startsWith("; CHANGE_LAYER")) { travelled(); out += LayerTime(); continue }
            val c = l.substringBefore(';').trim(); if (c.isEmpty()) continue
            val ws = c.split(Regex("\\s+"))
            fun num(ch: Char) = ws.drop(1).firstOrNull { it.isNotEmpty() && it[0] == ch }?.substring(1)?.toDoubleOrNull()
            when (ws[0]) {
                "G0", "G1" -> {
                    if (parked) break
                    num('F')?.let { f = it }
                    val nx = num('X') ?: x; val ny = num('Y') ?: y; val nz = num('Z') ?: z
                    val across = nx != x || ny != y
                    if (out.isNotEmpty() && !x.isNaN() && f > 0) {
                        val s = Math.sqrt((nx - x) * (nx - x) + (ny - y) * (ny - y) + (if (z.isNaN()) 0.0 else (nz - z) * (nz - z))) / (f / 60)
                        out.last().total += s
                        if (across && (num('E') ?: 0.0) > 0) { travelled(); out.last().lines += s; fromX = nx; fromY = ny } else if (across) fast = maxOf(fast, f)
                    }
                    x = nx; y = ny; z = nz
                    if (fromX.isNaN()) { fromX = x; fromY = y }
                    if (across && num('E') == null && lastLine in 0 until i) parked = true
                }
                "G4" -> if (out.isNotEmpty()) { val s = (num('P') ?: 0.0) / 1000 + (num('S') ?: 0.0); out.last().total += s; out.last().wait += s; if (parked) break }
            }
        }
        travelled()
        return out
    }

    /** Each layer's time (s) by the g-code of a plate with a minimum layer time: every move at its feed rate (accelerations left out: a lower bound) plus its dwells; the end g-code's are not the last layer's. */
    fun layerTimes(gcode: String): List<Double> = timed(gcode, parks = true).map { it.total }
    /** Each layer's wait (s) by the g-code of a plate with a minimum layer time, as [layerTimes] counts it. */
    fun layerWaits(gcode: String): List<Double> = timed(gcode, parks = true).map { it.wait }

    /**
     * The plate's geometry as the g-code lays it, against [PlateGeometry] and the specification:
     *  - the post's notches (where the plate has a post): a gap in its front face exactly on each band's notch layers, as
     *    wide as the notch plus a line (the outer ring steps round it), short or long by band; no gap elsewhere;
     *  - the parts (the post and each family of tests, packed): every part's lines on every layer, widened by half
     *    their declared width, at least [PlateGeometry.familyGap] from every other part's;
     *  - the terraced melt test ([meltGeometry]);
     *  - the bases, the ledges, the bridges, the stringing ring, the tubes, the fit test
     *    (each its own function, below).
     */
    fun geometry(spec: CalibrationSpec, gcode: String): List<String> {
        val out = ArrayList<String>()
        fun bad(s: String) { if (out.size < 30) out += s }
        // [wd]: the line width the g-code declares for the segment's path
        class S(val cell: String, val x0: Double, val y0: Double, val x1: Double, val y1: Double, val flow: Double, val speed: Double, val wd: Double) { val len get() = Math.hypot(x1 - x0, y1 - y0) }
        val byZ = LinkedHashMap<Long, MutableList<S>>()
        run {
            var cell: String? = null; var x = Double.NaN; var y = Double.NaN; var z = 0.0; var f = 0.0; var wd = Double.NaN; var layerZ = 0L
            for (raw in gcode.lineSequence()) {
                val l = raw.trim()
                layerZOf(l)?.let { layerZ = it }
                if (l.startsWith("; CELL: ")) { cell = l.removePrefix("; CELL: "); wd = Double.NaN; continue }
                if (l == "; CELL END") { cell = null; continue }
                if (l.startsWith("; LINE_WIDTH:")) { wd = l.removePrefix("; LINE_WIDTH:").trim().toDouble(); continue }
                if (l.startsWith(";WIDTH:")) { wd = l.removePrefix(";WIDTH:").trim().toDouble(); continue }
                val c = l.substringBefore(';').trim(); if (!c.startsWith("G1")) continue
                val ws = c.split(Regex("\\s+"))
                fun num(ch: Char) = ws.drop(1).firstOrNull { it.isNotEmpty() && it[0] == ch }?.substring(1)?.toDoubleOrNull()
                num('F')?.let { f = it }; num('Z')?.let { z = it }
                val nx = num('X') ?: x; val ny = num('Y') ?: y; val e = num('E') ?: 0.0
                val cl = cell
                if (cl != null && e > 0 && !x.isNaN() && (nx != x || ny != y)) {
                    val len = Math.hypot(nx - x, ny - y)
                    // (the wave shelves' upper layers by their layer: a scarf seam's ramp rises to its top)
                    byZ.getOrPut(if (cl.startsWith(Waves.SHELF_CELL)) layerZ else Math.round(z * 1000)) { ArrayList() } += S(cl, x, y, nx, ny, f / 60 * e / len * spec.filamentMm2, f / 60, wd)
                }
                x = nx; y = ny
            }
        }
        // the parts packed: every part's lines, on every layer, widened by half their width, at least the families' gap
        // from every other part's
        // the extent of every part (bases included), of every cell (by its label, the adhesion layer's with the rest), and of
        // every part's test (its lines above its base), each line widened by half its declared width
        val boxes = LinkedHashMap<Part, DoubleArray>(); val cellBoxes = HashMap<String, DoubleArray>(); val testBoxes = HashMap<Part, DoubleArray>()
        fun grow(b: DoubleArray, sg: S) { val hw = if (sg.wd.isNaN()) 0.0 else sg.wd / 2
            b[0] = minOf(b[0], sg.x0 - hw, sg.x1 - hw); b[1] = minOf(b[1], sg.y0 - hw, sg.y1 - hw); b[2] = maxOf(b[2], sg.x0 + hw, sg.x1 + hw); b[3] = maxOf(b[3], sg.y0 + hw, sg.y1 + hw) }
        fun empty() = doubleArrayOf(Double.MAX_VALUE, Double.MAX_VALUE, -Double.MAX_VALUE, -Double.MAX_VALUE)
        for (segs in byZ.values) for (sg in segs) {
            // the prime line (laid by the writer) is no part of the plate: its own clearance rule places it
            if (Part.isPrimeLine(sg.cell)) continue
            val p = Part.ofCell(sg.cell); val c = sg.cell.removePrefix("adhesion:")
            grow(boxes.getOrPut(p) { empty() }, sg); grow(cellBoxes.getOrPut(c) { empty() }, sg)
            if (!c.startsWith("base ")) grow(testBoxes.getOrPut(p) { empty() }, sg)
        }
        run {
            val gap = PlateGeometry.familyGap / 1000.0
            val ps = boxes.keys.toList()
            for (i in ps.indices) for (j in i + 1 until ps.size) {
                val a = boxes.getValue(ps[i]); val b = boxes.getValue(ps[j])
                val apart = maxOf(b[0] - a[2], a[0] - b[2], b[1] - a[3], a[1] - b[3])
                if (apart < gap - 0.03) bad("the ${ps[i].title} (${box(a)}) and the ${ps[j].title} (${box(b)}) are ${fmt(apart, 2)} mm apart, not at least ${fmt(gap, 1)} (the gap between the plate's parts)")
            }
        }
        // the bridge row as the first layer lays it (front, back: every later layer's row must match it), and every deck
        // as laid, by band (which deck, its y range), for the check across layers below
        val bridgeRow = doubleArrayOf(Double.NaN, Double.NaN)
        val decksLaid = java.util.TreeMap<Int, MutableList<Pair<String, DoubleArray>>>()
        // the wave spine's front face as the layers below the shelves lay it, for the gauges and shelves above them, and what
        // each shelves' layer shows the next (the layers in the file's order, low to high)
        val waveSeen = WaveSeen()
        for ((zUm, segs) in byZ) {
            val zs = "z ${zUm / 1000.0}"
            // the post's front face: its outer ring's frontmost line (the notch steps back from it), its pieces and the gaps between them
            val lw = lineW(spec, zUm)
            val frontY = segs.filter { it.cell.endsWith("post") }.minOfOrNull { minOf(it.y0, it.y1) } ?: Double.NaN
            val front = segs.filter { it.cell.endsWith("post") && Math.abs(it.y0 - frontY) < 0.03 && Math.abs(it.y1 - frontY) < 0.03 }
                .map { minOf(it.x0, it.x1) to maxOf(it.x0, it.x1) }.sortedBy { it.first }
            val gaps = ArrayList<Double>()
            var reach = front.firstOrNull()?.second ?: Double.NaN
            for ((a, b) in front.drop(1)) { if (a > reach + 0.05) gaps += a - reach; reach = maxOf(reach, b) }
            val notch = PlateGeometry.notchAt(spec, zUm)
            if (!spec.ruler) { if (front.isNotEmpty()) bad("$zs: a ruler post on a plate that has none") }
            else if (front.isEmpty()) { if (zUm <= spec.bands.last().readToUm) bad("$zs: the post has no front face") }
            else if (notch == null && gaps.isNotEmpty()) bad("$zs: a gap of ${fmt(gaps.first(), 2)} mm in the post's front face where no band's notch is")
            else if (notch != null) {
                val want = PlateGeometry.notchWidth(notch) / 1000.0 + lw
                if (gaps.size != 1) bad("$zs: band ${notch.index + 1}'s notch: ${gaps.size} gaps in the post's front face, not 1")
                else if (Math.abs(gaps[0] - want) > 0.06) bad("$zs: band ${notch.index + 1}'s notch is ${fmt(gaps[0], 2)} mm across the front face, not ${fmt(want, 2)} (${if (want > 3) "long" else "short"})")
            }
            // the bases' layers hold no test (the bases are checked on their own, below)
            if (zUm <= spec.baseLayers * spec.layerUm) continue
            val ss = segs.map { Seg(it.cell, it.x0, it.y0, it.x1, it.y1, it.speed, zUm, it.flow, it.wd) }
            // above the bands' top only the wave gauges' steps up stand (shelves on the last band): the other tests end there
            if (spec.waves != null && zUm > spec.bandsTopUm) {
                ss.map { it.cell }.filter { it != "wave gauge" }.distinct().firstOrNull()?.let { bad("$zs: '$it' above the bands' top, where only the wave gauges stand") }
                waveGeometry(spec, zUm, ss, ::bad, waveSeen)
                continue
            }
            ledgeGeometry(spec, zUm, ss, ::bad)
            bridgeGeometry(spec, zUm, ss, ::bad, bridgeRow, decksLaid)
            ringGeometry(spec, zUm, ss, ::bad)
            tubeGeometry(spec, zUm, ss, ::bad)
            fitGeometry(spec, zUm, ss, ::bad)
            waveGeometry(spec, zUm, ss, ::bad, waveSeen)
        }
        // terraced decks: no deck of a lower band lies under a higher band's deck (every deck runs the whole row, so
        // overlapping in y is lying directly beneath it, inside its strip)
        for ((k, upper) in decksLaid) for ((j, lower) in decksLaid.headMap(k)) for ((un, u) in upper) for ((ln, lo) in lower) {
            if (minOf(u[1], lo[1]) - maxOf(u[0], lo[0]) > 0.01)
                bad("band ${k + 1}'s $un deck (y ${fmt(u[0], 2)}..${fmt(u[1], 2)}) lies over band ${j + 1}'s $ln deck (y ${fmt(lo[0], 2)}..${fmt(lo[1], 2)}): a deck beneath it within its strip")
        }
        meltGeometry(spec, byZ.mapValues { (z, v) -> v.map { Seg(it.cell, it.x0, it.y0, it.x1, it.y1, it.speed, z, it.flow, it.wd) } }, ::bad)
        meltClearance(spec, gcode, ::bad)
        if (spec.baseLayers > 0) baseGeometry(spec, byZ.mapValues { (_, v) -> v.map { Seg(it.cell, it.x0, it.y0, it.x1, it.y1) } }, testBoxes, cellBoxes, ::bad)
        return out
    }

    /**
     * The terraced melt test (its read layer by thickness on a solid floor), from the
     * g-code's own lines, against figures this check works out itself, not the generator's
     * lists: the strips' thicknesses from the tool's layer.height.max and the bore ([stripHeightUm]), their width the plate's line
     * width, the FAST speed from the machine's print speed and the filament's expected maximum flow ([MeltTerraces.machineSpeed],
     * [MeltTerraces.centerFlow]: the lower of the machine's speed and the speed that runs a line of the middle thickness at that
     * flow), MID half of it, SLOW a quarter:
     *  - the steps' heights, from the bases, the layer height, and the user's 1 mm, not from the
     *    specification's bands ([meltReadLayerByRule]): band 1's read layer after its body (1 mm in whole layers, its top
     *    layer the floor) on the bases, each later band's two layers higher;
     *  - each strip at exactly its floor's top plus its own thickness and at no other height (one read layer); its filament
     *    per mm the bead model's for the plate's line width at that thickness (and declared that wide); its speed its
     *    surface's;
     *  - three surfaces left to right, level; each surface's strips front to back, thinnest at the front, as many lines as
     *    hold the FAST strip's flow [PlateGeometry.meltHoldS] (at least [MeltTerraces.MIN_LINES]), each
     *    [PlateGeometry.meltLineLen] long along X, one bead spacing for their thickness apart, the mean of the two between
     *    strips, every strip's lines starting and ending alike; terraced: each band's step behind the band before's;
     *  - nothing laid above a step's floor within its surfaces but its own strips;
     *  - the floor, on the layer directly under the read layer: its lines inside its two walls front to back (perpendicular
     *    to the strips'), one bead spacing apart (within 2 %), and under every strip line along its whole length (a floor
     *    line's or wall's center line within three quarters of a spacing of every point: a line left out fails it);
     *  - the bodies, on every layer between the bases and the floor: a grid of front-to-back and left-right lines about
     *    [PlateGeometry.pedestalPitch] apart (so never solid);
     *  - every move clear of the strips laid ([meltClearance], from the g-code's moves, travels included).
     */
    private fun meltGeometry(spec: CalibrationSpec, byZ: Map<Long, List<Seg>>, bad: (String) -> Unit) {
        val mt = spec.melt ?: return
        val n = 6
        val w = spec.widthUm / 1000.0
        val wantH = LongArray(n) { stripHeightUm(spec, it) }
        val fast = Math.min(mt.machineSpeed, mt.centerFlow / (MeltTerraces.bead(spec.widthUm, (wantH.first() + wantH.last()) / 2) * spec.flowRatio))
        val wantV = doubleArrayOf(fast, fast / 2, fast / 4)
        val len = PlateGeometry.meltLineLen / 1000.0
        val wantLines = maxOf(MeltTerraces.MIN_LINES, Math.ceil(PlateGeometry.meltHoldS * fast / len - 1e-9).toInt())
        fun spOf(hUm: Long) = w - hUm / 1000.0 * (1 - Math.PI / 4)
        val names = listOf("FAST", "MID", "SLOW")
        // each surface as its strips lay it (x0, y0, x1, y1), and its strips' lines (for the floor's coverage)
        val surfaces = LinkedHashMap<Pair<Int, Int>, DoubleArray>(); val stripLines = HashMap<Pair<Int, Int>, List<Seg>>()
        var prevBack = Double.NaN
        val bodyLayers = PlateGeometry.meltBodyLayers(spec.layerUm)
        for (b in spec.bands.indices) {
            val read = meltReadLayerByRule(spec, b)
            val floorTop = read * spec.layerUm
            val zs = "z ${floorTop / 1000.0}+"
            var stepFront = Double.MAX_VALUE; var stepBack = -Double.MAX_VALUE
            var heightOff = 0
            for (s in 0 until 3) {
                val name = "band ${b + 1}'s ${names[s]} surface"
                val box = doubleArrayOf(Double.MAX_VALUE, Double.MAX_VALUE, -Double.MAX_VALUE, -Double.MAX_VALUE)
                val all = ArrayList<Seg>()
                var lastY = Double.NaN; var lastSp = Double.NaN; var sx0 = Double.NaN; var sx1 = Double.NaN
                for (k in 0 until n) {
                    val cell = "melt ${b + 1}.${MeltTerraces.SURFACES[s]}.${k + 1}"
                    // its height: its floor's top plus its thickness, and no other
                    val want = floorTop + wantH[k]
                    val at = byZ.filter { (_, segs) -> segs.any { it.cell == cell } }.keys.sorted()
                    // (the first strip off its height on a step only: a step at the wrong height has every strip off)
                    if (at != listOf(want) && heightOff++ == 0) bad("$name's strip ${k + 1} at z ${at.joinToString { (it / 1000.0).toString() }}, not z ${want / 1000.0} (its floor's top ${floorTop / 1000.0} plus its " +
                        "${wantH[k] / 1000.0} mm thickness; the ${spec.baseLayers}-layer bases, band 1's ${bodyLayers}-layer body with its floor on top, each later band 2 layers higher)")
                    // its lines where it is (at its height, or the first it is at: its height is reported above)
                    val lines = byZ[if (want in at) want else at.firstOrNull() ?: want].orEmpty().filter { it.cell == cell && Math.abs(it.y1 - it.y0) < 1e-6 && it.len > len / 2 }
                    if (lines.isEmpty()) { bad("$name has no strip ${k + 1}"); continue }
                    all += lines
                    if (lines.size != wantLines) bad("$name's strip ${k + 1} has ${lines.size} lines, not $wantLines (${fmt(PlateGeometry.meltHoldS, 1)} s at ${fmt(fast, 1)} mm/s, ${fmt(len, 0)} mm a line, at least ${MeltTerraces.MIN_LINES})")
                    lines.firstOrNull { Math.abs(it.len - len) > 0.01 }?.let { bad("$name's strip ${k + 1} has a line ${fmt(it.len, 3)} mm long, not ${fmt(len, 0)}") }
                    // its bead: from its filament per mm (flow / speed: the bead's area times the flow ratio), against the bead
                    // model's for the plate's line width at the strip's thickness
                    val area = lines.map { it.flow / it.speed / spec.flowRatio }.average(); val wantA = MeltTerraces.bead(spec.widthUm, wantH[k])
                    if (Math.abs(area - wantA) > wantA * 0.01) bad("$name's strip ${k + 1} lays ${fmt(area, 4)} mm2 a mm by its filament, not ${fmt(wantA, 4)} (a ${fmt(w, 2)} mm line ${wantH[k] / 1000.0} mm thick)")
                    lines.firstOrNull { Math.abs(it.wd - w) > 5e-4 || it.wd.isNaN() }?.let { bad("$name's strip ${k + 1} is declared ${fmt(it.wd, 3)} mm wide, not ${fmt(w, 3)} (the plate's line width)") }
                    lines.firstOrNull { Math.abs(it.speed - wantV[s]) > 0.02 }?.let { bad("$name's strip ${k + 1} at ${fmt(it.speed, 2)} mm/s, not ${fmt(wantV[s], 2)} (FAST ${fmt(fast, 2)}${if (s == 0) "" else if (s == 1) " / 2" else " / 4"})") }
                    // its lines one bead spacing apart for its thickness; from the last strip's, the mean of the two spacings
                    val ys = lines.map { it.y0 }.sorted(); val sp = spOf(wantH[k])
                    for (i in 1 until ys.size) if (Math.abs(ys[i] - ys[i - 1] - sp) > 0.012) { bad("$name's strip ${k + 1}: lines $i and ${i + 1} are ${fmt(ys[i] - ys[i - 1], 3)} mm apart, not ${fmt(sp, 3)} (the bead spacing)"); break }
                    if (!lastY.isNaN()) {
                        val wantGap = (lastSp + sp) / 2
                        if (Math.abs(ys.first() - lastY - wantGap) > 0.012) bad("$name: strips $k and ${k + 1} are ${fmt(ys.first() - lastY, 3)} mm apart, not ${fmt(wantGap, 3)} (the mean of their spacings; strip ${k + 1} behind strip $k)")
                    }
                    lastY = ys.last(); lastSp = sp
                    val a = lines.minOf { minOf(it.x0, it.x1) }; val c = lines.maxOf { maxOf(it.x0, it.x1) }
                    if (sx0.isNaN()) { sx0 = a; sx1 = c } else if (Math.abs(a - sx0) > 0.03 || Math.abs(c - sx1) > 0.03) bad("$name's strip ${k + 1} runs x ${fmt(a, 2)}..${fmt(c, 2)}, not ${fmt(sx0, 2)}..${fmt(sx1, 2)} as its first strip")
                    box[0] = minOf(box[0], a - w / 2); box[2] = maxOf(box[2], c + w / 2)
                    box[1] = minOf(box[1], ys.first() - w / 2); box[3] = maxOf(box[3], ys.last() + w / 2)
                }
                if (box[0] > box[2]) continue
                surfaces[b to s] = box; stripLines[b to s] = all
                stepFront = minOf(stepFront, box[1]); stepBack = maxOf(stepBack, box[3])
            }
            // left to right FAST, MID, SLOW, level with each other
            for (s in 1 until 3) {
                val a = surfaces[b to s - 1] ?: continue; val c = surfaces[b to s] ?: continue
                if (c[0] <= a[2]) bad("$zs: band ${b + 1}'s ${names[s]} surface (x ${fmt(c[0], 2)}..) is not right of its ${names[s - 1]} surface (..x ${fmt(a[2], 2)})")
                if (Math.abs(c[1] - a[1]) > 0.03) bad("$zs: band ${b + 1}'s ${names[s]} surface starts at y ${fmt(c[1], 2)}, not level with its ${names[s - 1]} surface's ${fmt(a[1], 2)}")
            }
            // terraced: each band's step behind the band before's
            if (!prevBack.isNaN() && stepFront < prevBack - 0.03) bad("$zs: band ${b + 1}'s melt step starts at y ${fmt(stepFront, 2)}, in front of band $b's back (y ${fmt(prevBack, 2)}): not behind it")
            if (stepFront <= stepBack) prevBack = stepBack
            // its bodies from the bases' top to below the floor, its floor directly under the read layer, no higher
            for (s in 0 until 3) {
                for ((cell, want) in listOf("melt body ${b + 1}.${MeltTerraces.SURFACES[s]}" to ((spec.baseLayers + 1) until read).map { it * spec.layerUm },
                        "melt floor ${b + 1}.${MeltTerraces.SURFACES[s]}" to listOf(floorTop))) {
                    val zsOf = byZ.filter { (_, segs) -> segs.any { it.cell.removePrefix("adhesion:") == cell } }.keys.sorted()
                    if (zsOf != want) bad("'$cell' on layers at z ${zsOf.joinToString { (it / 1000.0).toString() }}, not ${if (want.isEmpty()) "none" else "z " + want.joinToString { (it / 1000.0).toString() }}" +
                        " (the body from the bases' top up to its floor, the floor the layer directly under the read layer)")
                }
            }
        }
        // one read layer: above a step's floor, within its surfaces, nothing but its own strips
        for ((key, box) in surfaces) {
            val floorTop = meltReadLayerByRule(spec, key.first) * spec.layerUm
            val own = "melt ${key.first + 1}."
            fun inside(x: Double, y: Double) = x > box[0] + 0.05 && x < box[2] - 0.05 && y > box[1] + 0.05 && y < box[3] - 0.05
            for ((z, segs) in byZ) {
                if (z <= floorTop) continue
                val over = segs.firstOrNull { !it.cell.startsWith(own) && (inside(it.x0, it.y0) || inside(it.x1, it.y1) || inside((it.x0 + it.x1) / 2, (it.y0 + it.y1) / 2)) } ?: continue
                bad("z ${z / 1000.0}: '${over.cell}' laid on band ${key.first + 1}'s ${names[key.second]} surface, above its floor (z ${floorTop / 1000.0}): one read layer only"); break
            }
        }
        val pitch = PlateGeometry.pedestalPitch / 1000.0
        for ((key, _) in surfaces) {
            val (b, s) = key
            val read = meltReadLayerByRule(spec, b)
            val name = "band ${b + 1}'s ${names[s]}"
            // the floor: perpendicular lines a bead spacing apart, under every strip line
            run {
                val z = read * spec.layerUm
                val mine = byZ[z].orEmpty().filter { it.cell == "melt floor ${b + 1}.${MeltTerraces.SURFACES[s]}" }
                if (mine.isEmpty()) { bad("z ${z / 1000.0}: no floor under $name surface (the grid instead?)"); return@run }
                val lw = lineW(spec, z); val sp = lw - spec.layerUm / 1000.0 * (1 - Math.PI / 4)
                val bx0 = mine.minOf { minOf(it.x0, it.x1) } - lw / 2; val bx1 = mine.maxOf { maxOf(it.x0, it.x1) } + lw / 2
                val by0 = mine.minOf { minOf(it.y0, it.y1) } - lw / 2; val by1 = mine.maxOf { maxOf(it.y0, it.y1) } + lw / 2
                val wall = lw / 2 + sp + 0.05
                val inner = mine.filter { minOf(it.x0, it.x1) > bx0 + wall && maxOf(it.x0, it.x1) < bx1 - wall && minOf(it.y0, it.y1) > by0 + wall && maxOf(it.y0, it.y1) < by1 - wall }
                inner.firstOrNull { it.len > 2.0 && Math.abs(it.x1 - it.x0) > 1e-6 }?.let { bad("z ${z / 1000.0}: $name floor has a ${fmt(it.len, 1)} mm line from (${fmt(it.x0, 2)}, ${fmt(it.y0, 2)}) not front to back (perpendicular to the strips' lines)") }
                val xs = inner.filter { it.len > 2.0 }.map { it.x0 }.sorted()
                if (xs.size < 2) { bad("z ${z / 1000.0}: $name floor has ${xs.size} front-to-back lines"); return@run }
                xs.zipWithNext { a, c -> c - a }.firstOrNull { Math.abs(it - sp) > sp * 0.02 }?.let { bad("z ${z / 1000.0}: $name floor's lines ${fmt(it, 3)} mm apart, not one bead spacing (${fmt(sp, 3)} mm): not solid") }
                // every strip line over it: along its whole length within three quarters of a spacing of a floor line's or wall's
                // center line (where the lines are a spacing apart no point is further than half of one, or about 0.7 of one in
                // the corners between line ends and the walls; a line left out leaves points a whole spacing from the nearest)
                val reach = sp * 0.75
                for (ln in stripLines[key].orEmpty()) {
                    val y = ln.y0
                    val cover = ArrayList<Pair<Double, Double>>()
                    // where each floor line (along X or Y) comes within [reach] of the strip line's height: an x range
                    for (f in mine) {
                        if (Math.abs(f.x1 - f.x0) < 1e-6) {
                            val dy = maxOf(0.0, minOf(f.y0, f.y1) - y, y - maxOf(f.y0, f.y1))
                            if (dy <= reach) Math.sqrt(reach * reach - dy * dy).let { hw -> cover += (f.x0 - hw) to (f.x0 + hw) }
                        } else if (Math.abs(f.y1 - f.y0) < 1e-6) {
                            val dy = Math.abs(f.y0 - y)
                            if (dy <= reach) Math.sqrt(reach * reach - dy * dy).let { hw -> cover += (minOf(f.x0, f.x1) - hw) to (maxOf(f.x0, f.x1) + hw) }
                        }
                    }
                    cover.sortBy { it.first }
                    var at = minOf(ln.x0, ln.x1); val end = maxOf(ln.x0, ln.x1)
                    for ((a, c) in cover) { if (a > at + 1e-6) break; at = maxOf(at, c) }
                    if (at < end - 1e-6) { bad("$name's strip line at y ${fmt(y, 3)} is over no floor from x ${fmt(at, 3)} (the floor at z ${z / 1000.0} does not cover it; ${cover.size} floor lines or walls reach it, the first x ${cover.firstOrNull()?.let { "${fmt(it.first, 3)}..${fmt(it.second, 3)}" } ?: "none"})"); break }
                }
            }
            // the bodies: on every layer above the bases (and the first) up to below the floor, the grid
            for ((z, segs) in byZ) {
                // the layers (not the strips' own heights between them)
                if (z % spec.layerUm != 0L || z <= spec.baseLayers * spec.layerUm || z <= spec.layerUm || z >= read * spec.layerUm) continue
                val zs = "z ${z / 1000.0}"
                val mine = segs.filter { it.cell == "melt body ${b + 1}.${MeltTerraces.SURFACES[s]}" }
                if (mine.isEmpty()) { bad("$zs: no $name body"); break }
                val lw = lineW(spec, z); val sp = lw - spec.layerUm / 1000.0 * (1 - Math.PI / 4)
                val bx0 = mine.minOf { minOf(it.x0, it.x1) } - lw / 2; val bx1 = mine.maxOf { maxOf(it.x0, it.x1) } + lw / 2
                val by0 = mine.minOf { minOf(it.y0, it.y1) } - lw / 2; val by1 = mine.maxOf { maxOf(it.y0, it.y1) } + lw / 2
                // the grid: lines further in than the body's two walls (their centers half a line and a spacing more in)
                val wall = lw / 2 + sp + 0.05
                val ys = mine.filter { Math.abs(it.x1 - it.x0) < 1e-6 && it.x0 > bx0 + wall && it.x0 < bx1 - wall && it.len > (by1 - by0) / 2 }.map { it.x0 }.sorted()
                val xs = mine.filter { Math.abs(it.y1 - it.y0) < 1e-6 && it.y0 > by0 + wall && it.y0 < by1 - wall && it.len > (bx1 - bx0) / 2 }.map { it.y0 }.sorted()
                for ((what, at) in listOf("front-to-back" to ys, "left-right" to xs)) {
                    if (at.isEmpty()) { bad("$zs: $name body has no $what lines"); break }
                    val off = at.zipWithNext { a, c -> c - a }.firstOrNull { Math.abs(it - pitch) > 0.25 }
                    if (off != null) { bad("$zs: $name body's $what lines ${fmt(off, 3)} mm apart, not about ${fmt(pitch, 1)} (a grid, never solid)"); break }
                }
            }
        }
    }

    /**
     * The nozzle against the melt strips: they stand up to the tool's layer.height.max above their floor, above the
     * layer grid, and are the surface read. From the g-code's own moves (travels and Z moves included), every point of every
     * move after a strip is laid (sampled every 0.1 mm), against every strip bead laid before it whose center line is within
     * half its width of the nozzle's: the nozzle's height above the bead's top (its clearance) must be at least the tool's
     * lift ([MeltTerraces.liftUm]), except over the strip a printing move belongs to, and over the line a travel is leaving
     * (the line the nozzle has just laid), where it must not be below 0. So a travel dragged across a strip, or a strip printed
     * after a thicker one beside it, fails here.
     */
    private fun meltClearance(spec: CalibrationSpec, gcode: String, bad: (String) -> Unit) {
        val mt = spec.melt ?: return
        val lift = mt.liftUm / 1000.0
        class Bead(val x0: Double, val y0: Double, val x1: Double, val y1: Double, val hw: Double, val top: Double, val cell: String)
        val beads = ArrayList<Bead>()
        val grid = HashMap<Long, MutableList<Int>>()
        fun key(ix: Int, iy: Int) = ix.toLong() * 1_000_003L + iy
        fun lay(bd: Bead) {
            val i = beads.size; beads += bd
            for (ix in Math.floor(minOf(bd.x0, bd.x1) - bd.hw).toInt()..Math.floor(maxOf(bd.x0, bd.x1) + bd.hw).toInt())
                for (iy in Math.floor(minOf(bd.y0, bd.y1) - bd.hw).toInt()..Math.floor(maxOf(bd.y0, bd.y1) + bd.hw).toInt()) grid.getOrPut(key(ix, iy)) { ArrayList() } += i
        }
        val lines = gcode.lines()
        val lastCell = lines.indexOfLast { it.trim() == "; CELL END" }
        var cell: String? = null; var wd = Double.NaN
        var x = Double.NaN; var y = Double.NaN; var z = Double.NaN
        var leaving = -1          // the bead the nozzle has just laid (a travel may leave it at 0 clearance)
        for ((li, raw) in lines.withIndex()) {
            if (li > lastCell) break
            val l = raw.trim()
            if (l.startsWith("; CELL: ")) { cell = l.removePrefix("; CELL: "); continue }
            if (l == "; CELL END") { cell = null; continue }
            if (l.startsWith("; LINE_WIDTH:")) { wd = l.removePrefix("; LINE_WIDTH:").trim().toDouble(); continue }
            if (l.startsWith(";WIDTH:")) { wd = l.removePrefix(";WIDTH:").trim().toDouble(); continue }
            val c = l.substringBefore(';').trim()
            if (!c.startsWith("G1 ") && !c.startsWith("G0 ")) continue
            val ws = c.split(Regex("\\s+"))
            fun num(ch: Char) = ws.drop(1).firstOrNull { it.isNotEmpty() && it[0] == ch }?.substring(1)?.toDoubleOrNull()
            val nx = num('X') ?: x; val ny = num('Y') ?: y; val nz = num('Z') ?: z; val e = num('E') ?: 0.0
            val xy = !x.isNaN() && (nx != x || ny != y)
            val printing = e > 0 && xy
            if (beads.isNotEmpty() && !x.isNaN() && !z.isNaN() && (xy || nz != z)) {
                val d = Math.hypot(nx - x, ny - y)
                val steps = maxOf(1, Math.ceil(d / 0.1).toInt())
                for (t in 0..steps) {
                    val px = x + (nx - x) * t / steps; val py = y + (ny - y) * t / steps; val pz = z + (nz - z) * t / steps
                    val near = grid[key(Math.floor(px).toInt(), Math.floor(py).toInt())] ?: continue
                    for (i in near) {
                        val bd = beads[i]
                        if (segDist(px, py, bd.x0, bd.y0, bd.x1, bd.y1) >= bd.hw - 1e-6) continue
                        val need = if ((printing && bd.cell == cell) || (!printing && i == leaving)) 0.0 else lift
                        val clear = pz - bd.top
                        if (clear < need - 0.0015) {
                            bad("line ${li + 1}: ${if (printing) "printing '$cell'" else if (xy) "a travel" else "a Z move"} at (${fmt(px, 2)}, ${fmt(py, 2)}) z ${fmt(pz, 3)}, ${fmt(clear, 3)} mm above " +
                                "'${bd.cell}' (its top z ${fmt(bd.top, 3)}), not at least ${fmt(need, 2)} (${if (need > 0) "the travel lift over a strip already laid" else "never below the strip"})")
                            return
                        }
                    }
                }
            }
            if (printing) {
                val cl = cell
                if (cl != null && meltStrip(cl) != null) { lay(Bead(x, y, nx, ny, wd / 2, nz, cl)); leaving = beads.size - 1 } else leaving = -1
            } else if (xy) leaving = -1     // the travel has left it
            x = nx; y = ny; z = nz
        }
    }

    /**
     * The bases, from the g-code's own lines: on each base layer every family's base a rectangle
     * [PlateGeometry.baseMargin] wider than its test (the test's lines above the base, read from the g-code) on every side;
     * its front face whole on the first layer, and on every layer above it broken by exactly one notch, as wide as
     * [PlateGeometry.baseNotchW] plus a line (the outer ring steps round it) and [PlateGeometry.baseNotchIn] deep, standing in
     * front of the test's first item as the g-code lays it (the first ledge, span, tube, hole, ring post,
     * the melt test's FAST surface).
     */
    private fun baseGeometry(spec: CalibrationSpec, byZ: Map<Long, List<Seg>>, tests: Map<Part, DoubleArray>, cells: Map<String, DoubleArray>, bad: (String) -> Unit) {
        val m = PlateGeometry.baseMargin / 1000.0
        // where each test's first item stands across (x range), from its own lines
        fun cell(c: String) = cells[c]
        fun item(p: Part): Pair<Double, Double>? = when (p) {
            Part.MELT -> cell("melt 1.fast.1")?.let { it[0] to it[2] }
            Part.OVERHANGS -> cell("ledges")?.let { b -> val a = b[0] + PlateGeometry.ledgeEnd / 1000.0; a to a + PlateGeometry.ledgeLen / 1000.0 }
            Part.BRIDGES -> cell("pier")?.let { b -> val a = b[0] + PlateGeometry.pierW / 1000.0; a to a + spec.bridges!!.spansUm[0] / 1000.0 }
            Part.FIT -> cell("fit block")?.let { b -> val a = b[0] + PlateGeometry.fitWall / 1000.0; a to a + spec.fit!!.holesUm.max() / 1000.0 }
            Part.LINE_WIDTH -> cell("tube 1")?.let { it[0] to it[2] }
            Part.STRINGING -> cell("post 1")?.let { it[0] to it[2] }
            Part.WAVES -> cell("waves 1")?.let { it[0] to it[2] }
            Part.POST -> null
        }
        for (layer in 0 until spec.baseLayers) {
            val z = (layer + 1) * spec.layerUm
            val zs = "z ${z / 1000.0}"
            val lw = lineW(spec, z)
            val segs = byZ[z].orEmpty()
            for (p in spec.parts) {
                if (p == Part.POST) continue
                val mine = segs.filter { it.cell.removePrefix("adhesion:") == "base ${p.key}" }
                if (mine.isEmpty()) { bad("$zs: the ${p.title} has no base"); continue }
                val t = tests[p] ?: run { bad("the ${p.title} has a base but no test above it"); continue }
                val b = doubleArrayOf(mine.minOf { minOf(it.x0, it.x1) } - lw / 2, mine.minOf { minOf(it.y0, it.y1) } - lw / 2, mine.maxOf { maxOf(it.x0, it.x1) } + lw / 2, mine.maxOf { maxOf(it.y0, it.y1) } + lw / 2)
                val want = doubleArrayOf(t[0] - m, t[1] - m, t[2] + m, t[3] + m)
                if ((0..3).any { Math.abs(b[it] - want[it]) > 0.03 }) bad("$zs: the ${p.title}'s base is ${box(b)}, not ${box(want)} (its test and ${fmt(m, 0)} mm round it)")
                // its front face: the outer ring's frontmost line, its pieces and the gaps between them
                val frontY = mine.minOf { minOf(it.y0, it.y1) }
                val front = mine.filter { Math.abs(it.y0 - frontY) < 0.03 && Math.abs(it.y1 - frontY) < 0.03 }.map { minOf(it.x0, it.x1) to maxOf(it.x0, it.x1) }.sortedBy { it.first }
                val gaps = ArrayList<Pair<Double, Double>>()
                var reach = front.firstOrNull()?.second ?: Double.NaN
                for ((a, c) in front.drop(1)) { if (a > reach + 0.05) gaps += reach to a; reach = maxOf(reach, c) }
                if (layer == 0) { if (gaps.isNotEmpty()) bad("$zs: the ${p.title}'s base has ${gaps.size} gap(s) in its front face on its first layer, which is whole (a notch is cut only above it)"); continue }
                if (gaps.size != 1) { bad("$zs: the ${p.title}'s base has ${gaps.size} notches in its front face, not 1"); continue }
                val (g0, g1) = gaps[0]
                val wantW = PlateGeometry.baseNotchW / 1000.0 + lw
                if (Math.abs(g1 - g0 - wantW) > 0.06) bad("$zs: the ${p.title}'s base notch is ${fmt(g1 - g0, 2)} mm across its front face, not ${fmt(wantW, 2)}")
                // its depth: the frontmost base line across the notch's middle (where each line crosses it: the fill's lines are
                // diagonal)
                val mid = (g0 + g1) / 2
                val inner = mine.filter { minOf(it.x0, it.x1) <= mid && maxOf(it.x0, it.x1) >= mid }
                    .minOfOrNull { if (Math.abs(it.x1 - it.x0) < 1e-9) minOf(it.y0, it.y1) else it.y0 + (mid - it.x0) * (it.y1 - it.y0) / (it.x1 - it.x0) }
                if (inner == null || Math.abs(inner - frontY - PlateGeometry.baseNotchIn / 1000.0) > 0.03) bad("$zs: the ${p.title}'s base notch is ${inner?.let { fmt(it - frontY, 2) } ?: "?"} mm deep, not ${fmt(PlateGeometry.baseNotchIn / 1000.0, 1)}")
                val at = item(p)
                if (at == null || mid < at.first - 0.03 || mid > at.second + 0.03) bad("$zs: the ${p.title}'s base notch is at x ${fmt(mid, 2)}, not in front of its first item (x ${at?.let { "${fmt(it.first, 2)}..${fmt(it.second, 2)}" } ?: "not found"})")
            }
        }
    }

    /** How far apart (mm) [baseFill] samples a base's inside for coverage, in X and in Y. */
    private const val COVER_STEP = 0.25

    /**
     * The bases' fill, from the g-code's own paths
     * (a path: one `; CELL:` block), against figures this check works out itself: the bead spacing from the width the path
     * declares and the layer height (w - h(1 - pi/4)), the base's inside from its own innermost ring as printed. On every base
     * layer, every family's base:
     *  - first [PlateGeometry.frameWalls] closed outline rings (walls), each one bead spacing inside the one before; after them
     *    only lines (open paths, not walls);
     *  - every line at +-45 degrees, one angle on the whole layer and the other on the base's next layer (alternating); the
     *    joins between lines, along the inside's edge, the only other moves (along X or Y, as the base's edges run);
     *  - the lines one bead spacing apart, every one there between the first and the last (none missing);
     *  - in monotonic order: each run of joined lines steps one line at a time, every run on the layer the same way across the
     *    base, the first line at that end of the sweep, and no line printed when lines on both sides of it (beside it along its
     *    length) are printed already;
     *  - every line inside the innermost ring and nowhere nearer to it than a bead spacing (so none across the notch), every
     *    end and turn of the lines a bead spacing from it (up to sqrt 2 of one, at the inside's corners where the ring turns
     *    into the notch);
     *  - the inside covered: every point more than two bead spacings inside the innermost ring (sampled every [COVER_STEP] mm)
     *    within half a spacing of a line.
     * With the bases' front faces ([baseGeometry]) this is the notch: the rings round it above the first layer and nothing in
     * it, the first layer's rings whole and its inside covered.
     */
    fun baseFill(spec: CalibrationSpec, gcode: String): List<String> {
        if (spec.baseLayers <= 0) return emptyList()
        val out = ArrayList<String>()
        fun bad(s: String) { if (out.size < 30) out += s }
        class P(val type: String, val wd: Double, val xy: ArrayList<Double>) {
            val n get() = xy.size / 2
            fun closed() = n >= 4 && Math.abs(xy[0] - xy[xy.size - 2]) < 0.002 && Math.abs(xy[1] - xy[xy.size - 1]) < 0.002
        }
        // the bases' paths: z (µm) -> base cell -> its paths in print order
        val paths = HashMap<Long, LinkedHashMap<String, MutableList<P>>>()
        run {
            var cell: String? = null; var type = ""; var wd = Double.NaN; var x = Double.NaN; var y = Double.NaN; var z = 0.0
            var cur: P? = null; var curZ = 0L
            for (raw in gcode.lineSequence()) {
                val l = raw.trim()
                if (l.startsWith("; CELL: ")) { cell = l.removePrefix("; CELL: ").removePrefix("adhesion:"); cur = null; continue }
                if (l == "; CELL END") {
                    val c = cur; val cl = cell
                    if (c != null && cl != null && c.n >= 2) paths.getOrPut(curZ) { LinkedHashMap() }.getOrPut(cl) { ArrayList() } += c
                    cell = null; cur = null; continue
                }
                if (l.startsWith(";TYPE:")) { type = l.removePrefix(";TYPE:").trim(); continue }
                if (l.startsWith("; FEATURE:")) { type = l.removePrefix("; FEATURE:").trim(); continue }
                if (l.startsWith(";WIDTH:")) { wd = l.removePrefix(";WIDTH:").trim().toDouble(); continue }
                if (l.startsWith("; LINE_WIDTH:")) { wd = l.removePrefix("; LINE_WIDTH:").trim().toDouble(); continue }
                val c = l.substringBefore(';').trim(); if (!c.startsWith("G1")) continue
                val ws = c.split(Regex("\\s+"))
                fun num(ch: Char) = ws.drop(1).firstOrNull { it.isNotEmpty() && it[0] == ch }?.substring(1)?.toDoubleOrNull()
                num('Z')?.let { z = it }
                val nx = num('X') ?: x; val ny = num('Y') ?: y; val e = num('E') ?: 0.0
                val cl = cell
                if (cl != null && cl.startsWith("base ") && !x.isNaN() && (nx != x || ny != y)) {
                    if (e > 0) {
                        val p = cur ?: P(type, wd, ArrayList()).also { cur = it; curZ = Math.round(z * 1000); it.xy += x; it.xy += y }
                        p.xy += nx; p.xy += ny
                    } else cur?.let { c ->
                        // a travel inside the cell ends the path there (the next line printed is a path of its own)
                        if (c.n >= 2) paths.getOrPut(curZ) { LinkedHashMap() }.getOrPut(cl) { ArrayList() } += c
                        cur = null
                    }
                }
                x = nx; y = ny
            }
        }
        val h = spec.layerUm / 1000.0
        val lastAngle = HashMap<String, Double>()
        for (layer in 0 until spec.baseLayers) {
            val zUm = (layer + 1) * spec.layerUm
            val zs = "z ${zUm / 1000.0}"
            for (part in spec.parts) {
                if (part == Part.POST) continue
                val name = "base ${part.key}"
                val ps = paths[zUm]?.get(name) ?: continue          // a base that is not there: baseGeometry reports it
                val title = "the ${part.title}'s base"
                val sp = ps.first().wd - h * (1 - Math.PI / 4)
                fun isWall(t: String) = t.endsWith("wall", ignoreCase = true)
                // the outline rings first, each a bead spacing inside the one before (their extents); then lines only
                val nRings = ps.indexOfFirst { !(isWall(it.type) && it.closed()) }.let { if (it < 0) ps.size else it }
                if (nRings != PlateGeometry.frameWalls) bad("$zs: $title starts with $nRings outline ring(s), not ${PlateGeometry.frameWalls}")
                val fill = ps.drop(nRings)
                if (fill.any { isWall(it.type) || it.closed() }) bad("$zs: $title has a ring after its lines (its outline rings first, then only lines)")
                if (nRings == 0) continue
                fun ext(q: P) = doubleArrayOf((0 until q.n).minOf { q.xy[2 * it] }, (0 until q.n).minOf { q.xy[2 * it + 1] }, (0 until q.n).maxOf { q.xy[2 * it] }, (0 until q.n).maxOf { q.xy[2 * it + 1] })
                for (i in 1 until nRings) {
                    val a = ext(ps[i - 1]); val b = ext(ps[i])
                    if ((0..3).any { k -> Math.abs((b[k] - a[k]) * (if (k < 2) 1 else -1) - sp) > 0.01 }) bad("$zs: $title's ring ${i + 1} is not one bead spacing (${fmt(sp, 3)} mm) inside ring $i (${box(a)}; ${box(b)})")
                }
                val lines = fill.filter { !it.closed() && !isWall(it.type) }
                if (lines.isEmpty()) { bad("$zs: $title has no lines inside its rings"); continue }
                // the lines: every diagonal move; moves along X or Y are the joins along the inside's edge; nothing else
                class L(val v: Double, val lo: Double, val hi: Double, val path: Int, val angle: Double)
                val ls = ArrayList<L>(); val angles = java.util.TreeSet<Double>()
                var stray = 0
                for ((pi, q) in lines.withIndex()) for (j in 0 until q.n - 1) {
                    val x0 = q.xy[2 * j]; val y0 = q.xy[2 * j + 1]; val x1 = q.xy[2 * j + 2]; val y1 = q.xy[2 * j + 3]
                    val dx = x1 - x0; val dy = y1 - y0
                    if (Math.abs(dx) <= 0.002 || Math.abs(dy) <= 0.002) continue
                    val a = when { Math.abs(dx - dy) / Math.sqrt(2.0) < 0.005 -> 45.0; Math.abs(dx + dy) / Math.sqrt(2.0) < 0.005 -> 135.0; else -> Double.NaN }
                    if (a.isNaN()) { if (stray++ == 0) bad("$zs: $title has a line at ${fmt(Math.toDegrees(Math.atan2(dy, dx)), 1)} degrees (from x ${fmt(x0, 2)}, y ${fmt(y0, 2)}), not +-45"); continue }
                    angles += a
                    val r = Math.toRadians(a); val ux = Math.cos(r); val uy = Math.sin(r)
                    val u0 = ux * x0 + uy * y0; val u1 = ux * x1 + uy * y1
                    ls += L(-uy * x0 + ux * y0, minOf(u0, u1), maxOf(u0, u1), pi, a)
                }
                if (angles.isEmpty()) { bad("$zs: $title has no diagonal lines"); continue }
                if (angles.size > 1) bad("$zs: $title has lines at ${angles.joinToString(" and ") { fmt(it, 0) }} degrees on one layer, not one angle")
                val angle = angles.first()
                lastAngle[name]?.let { if (it == angle) bad("$zs: $title's lines at ${fmt(angle, 0)} degrees, as on the layer below: not alternating") }
                lastAngle[name] = angle
                val mine = ls.filter { it.angle == angle }
                // one bead spacing apart, none missing: the lines' distinct offsets across, each the next's neighbor
                val across = ArrayList<Double>()
                for (v in mine.map { it.v }.sorted()) if (across.isEmpty() || v - across.last() > 0.01) across += v
                for (i in 1 until across.size) {
                    val g = across[i] - across[i - 1]
                    if (Math.abs(g - sp) > 0.005) { bad("$zs: $title's lines ${i} and ${i + 1} (of ${across.size}) are ${fmt(g, 3)} mm apart, not one bead spacing (${fmt(sp, 3)} mm)"); break }
                }
                fun kOf(v: Double): Int {
                    val at = across.binarySearch(v); if (at >= 0) return at
                    val ins = -at - 1
                    return when { ins == 0 -> 0; ins == across.size -> ins - 1; v - across[ins - 1] < across[ins] - v -> ins - 1; else -> ins }
                }
                val ks = mine.map { kOf(it.v) }
                // monotonic: each run steps one line at a time, all runs the same way, from the end of the sweep
                var dir = 0
                for (i in 1 until mine.size) if (mine[i].path == mine[i - 1].path) {
                    val d = ks[i] - ks[i - 1]
                    if (Math.abs(d) != 1) { bad("$zs: $title's run of lines steps from line ${ks[i - 1] + 1} to line ${ks[i] + 1} (of ${across.size}), not to the next"); break }
                    if (dir == 0) dir = d else if (d != dir) { bad("$zs: $title's runs of lines go both ways across it (not monotonic)"); break }
                }
                if (dir != 0 && ks.first() != (if (dir > 0) 0 else across.size - 1)) bad("$zs: $title's first line is line ${ks.first() + 1} of ${across.size}, not at the end of the sweep (not monotonic)")
                val printed = HashMap<Int, MutableList<L>>()
                for ((i, ln) in mine.withIndex()) {
                    fun beside(k: Int) = printed[k]?.maxOfOrNull { minOf(it.hi, ln.hi) - maxOf(it.lo, ln.lo) } ?: 0.0
                    val below = beside(ks[i] - 1); val above = beside(ks[i] + 1)
                    if (below > 0.05 && above > 0.05) { bad("$zs: $title's line ${ks[i] + 1} (of ${across.size}, ${fmt(ln.hi - ln.lo, 2)} mm long, from u ${fmt(ln.lo, 2)}) is printed after the lines on both sides of it (beside it for ${fmt(below, 2)} and ${fmt(above, 2)} mm: not monotonic)"); break }
                    printed.getOrPut(ks[i]) { ArrayList() } += ln
                }
                // inside the innermost ring as printed (closed: its last point is its first)
                val ring = ps[nRings - 1]
                val rx = DoubleArray(ring.n - 1) { ring.xy[2 * it] }; val ry = DoubleArray(ring.n - 1) { ring.xy[2 * it + 1] }
                fun inside(x: Double, y: Double): Boolean {
                    var c = false; var j = rx.size - 1
                    for (i in rx.indices) { if ((ry[i] > y) != (ry[j] > y) && x < (rx[j] - rx[i]) * (y - ry[i]) / (ry[j] - ry[i]) + rx[i]) c = !c; j = i }
                    return c
                }
                fun dist(x: Double, y: Double): Double {
                    var d = Double.MAX_VALUE; var j = rx.size - 1
                    for (i in rx.indices) { d = minOf(d, segDist(x, y, rx[j], ry[j], rx[i], ry[i])); j = i }
                    return d
                }
                run {
                    for (q in lines) {
                        for (j in 0 until q.n) {
                            val x = q.xy[2 * j]; val y = q.xy[2 * j + 1]; val d = dist(x, y); val inn = inside(x, y)
                            if (!inn || d < sp - 0.01 || d > sp * Math.sqrt(2.0) + 0.01) {
                                bad("$zs: $title has a line's end or turn at x ${fmt(x, 2)}, y ${fmt(y, 2)}, ${fmt(d, 3)} mm ${if (inn) "inside" else "outside"} its innermost ring, not one bead spacing (${fmt(sp, 3)} mm; up to sqrt 2 of one at its inside corners) inside it")
                                return@run
                            }
                        }
                        for (j in 0 until q.n - 1) {
                            val x0 = q.xy[2 * j]; val y0 = q.xy[2 * j + 1]; val x1 = q.xy[2 * j + 2]; val y1 = q.xy[2 * j + 3]
                            val steps = Math.ceil(Math.hypot(x1 - x0, y1 - y0) / 0.5).toInt()
                            for (t in 1 until steps) {
                                val x = x0 + (x1 - x0) * t / steps; val y = y0 + (y1 - y0) * t / steps
                                if (!inside(x, y) || dist(x, y) < sp - 0.01) {
                                    bad("$zs: $title has a line through x ${fmt(x, 2)}, y ${fmt(y, 2)}, ${if (inside(x, y)) "${fmt(dist(x, y), 3)} mm from" else "outside"} its innermost ring (lines stay a bead spacing, ${fmt(sp, 3)} mm, inside it; nothing in the notch)")
                                    return@run
                                }
                            }
                        }
                    }
                }
                // the inside covered: sampled points more than two spacings inside the ring, each within half a spacing of a line
                val byK = HashMap<Int, MutableList<L>>()
                for ((i, ln) in mine.withIndex()) byK.getOrPut(ks[i]) { ArrayList() } += ln
                val r = Math.toRadians(angle); val ux = Math.cos(r); val uy = Math.sin(r)
                var tested = 0; var missed = 0; var firstMiss: String? = null
                var y = ry.min() + COVER_STEP / 2
                while (y < ry.max()) {
                    var x = rx.min() + COVER_STEP / 2
                    while (x < rx.max()) {
                        if (inside(x, y) && dist(x, y) > 2 * sp) {
                            tested++
                            val v = -uy * x + ux * y; val u = ux * x + uy * y; val k = kOf(v)
                            val near = Math.abs(v - across[k]) <= sp / 2 + 0.01 && byK[k]?.any { u >= it.lo - 0.01 && u <= it.hi + 0.01 } == true
                            if (!near) { missed++; if (firstMiss == null) firstMiss = "x ${fmt(x, 2)}, y ${fmt(y, 2)}" }
                        }
                        x += COVER_STEP
                    }
                    y += COVER_STEP
                }
                if (tested == 0) bad("$zs: $title has no inside more than two bead spacings within its rings to cover")
                else if (missed > 0) bad("$zs: $title's inside is not covered: $missed of $tested points (every ${fmt(COVER_STEP, 2)} mm, more than two bead spacings inside its innermost ring) over half a spacing from any line, the first at $firstMiss")
            }
        }
        return out
    }

    /** The distance (mm) from ([px], [py]) to the segment ([ax], [ay])-([bx], [by]). */
    private fun segDist(px: Double, py: Double, ax: Double, ay: Double, bx: Double, by: Double): Double {
        val vx = bx - ax; val vy = by - ay; val l2 = vx * vx + vy * vy
        val t = if (l2 == 0.0) 0.0 else (((px - ax) * vx + (py - ay) * vy) / l2).coerceIn(0.0, 1.0)
        return Math.hypot(px - ax - t * vx, py - ay - t * vy)
    }

    /** A line of the g-code: [flow] its volumetric flow (mm³/s), [wd] the width its path declares (NaN where not read). */
    private class Seg(val cell: String, val x0: Double, val y0: Double, val x1: Double, val y1: Double, val speed: Double = Double.NaN, val zUm: Long = 0,
                      val flow: Double = Double.NaN, val wd: Double = Double.NaN) { val len get() = Math.hypot(x1 - x0, y1 - y0) }

    /**
     * The overhang ledges on the layer at [zUm], from the g-code's outermost lines: how far each ledge's front
     * stands out of the spine's own front (measured between the ledges, on the same layer) against what this
     * check works out itself: in a band's read part, [i] layers in, [i] times its share of the outer wall's
     * width (so each layer hangs exactly one share past the one below); elsewhere flush.
     */
    private fun ledgeGeometry(spec: CalibrationSpec, zUm: Long, segs: List<Seg>, bad: (String) -> Unit) {
        val lg = spec.ledges ?: return
        val zs = "z ${zUm / 1000.0}"
        val mine = segs.filter { it.cell.endsWith("ledges") && Math.abs(it.y1 - it.y0) < 1e-6 }
        if (mine.isEmpty()) { bad("$zs: no overhang spine"); return }
        val w = lineW(spec, zUm)
        val x0 = mine.minOf { minOf(it.x0, it.x1) } - w / 2
        val len = PlateGeometry.ledgeLen / 1000.0; val gap = PlateGeometry.ledgeGap / 1000.0; val end = PlateGeometry.ledgeEnd / 1000.0
        val cells = lg.shares.indices.map { k -> (x0 + end + k * (len + gap)).let { it to it + len } }
        // the frontmost line crossing the middle of [a, b] (a flush front is one long line)
        fun frontAt(a: Double, b: Double) = ((a + b) / 2).let { m -> mine.filter { s -> minOf(s.x0, s.x1) <= m && maxOf(s.x0, s.x1) >= m }.minOfOrNull { it.y0 } }
        // the spine's own front: in the gaps between the ledges
        val spine = (0 until cells.size - 1).mapNotNull { k -> frontAt(cells[k].second + 0.3, cells[k + 1].first - 0.3) }.minOrNull()
            ?: run { bad("$zs: the overhang spine has no front between its ledges"); return }
        val band = spec.readBand(zUm)
        val i = band?.let { (zUm - it.fromUm) / spec.layerUm } ?: 0
        for ((k, c) in cells.withIndex()) {
            val want = Math.round(i * lg.shares[k] * spec.widthUm) / 1000.0
            val front = frontAt(c.first + 0.3, c.second - 0.3) ?: run { bad("$zs: ledge ${k + 1} has no front"); continue }
            val got = spine - front
            if (Math.abs(got - want) > 0.012) bad("$zs: ledge ${k + 1} (share ${lg.shares[k]}) stands ${fmt(got, 3)} mm out of the spine, not ${fmt(want, 3)} (${i} layer(s) into ${band?.let { "band ${it.index + 1}" } ?: "no read band"})")
        }
    }

    /**
     * The bridges on the layer at [zUm], from the g-code's own lines: the piers (clustered by x) each
     * [PlateGeometry.pierW] wide, the first at the post's left edge, the gaps between them the specification's
     * spans in order; the row (piers and decks together) as deep as this check works out for the terraces (a
     * deck depth per band at the front and at the back, [PlateGeometry.deckGap] between the innermost two), the
     * same row on every layer as on the first ([row]: front, back; NaN until the first layer sets it). On a deck
     * layer (band k's top read layer) each deck's lines running from the first pier's left edge to the last one's
     * right edge (so nothing holds them between), as many as this check works out for a deck about
     * [PlateGeometry.deckAbout] deep, exactly the bead spacing apart; the front deck k deck depths behind the row's
     * front, the back deck k deck depths in front of its back; every pier in pieces leaving exactly those two
     * strips (elsewhere one piece the row's depth). Each deck as laid goes into [laid] by band, for the check that
     * no lower band's deck lies under a higher one's.
     */
    private fun bridgeGeometry(spec: CalibrationSpec, zUm: Long, segs: List<Seg>, bad: (String) -> Unit,
                               row: DoubleArray, laid: MutableMap<Int, MutableList<Pair<String, DoubleArray>>>) {
        val br = spec.bridges ?: return
        val zs = "z ${zUm / 1000.0}"
        val w = lineW(spec, zUm); val h = spec.layerUm / 1000.0
        val sp = w - h * (1 - Math.PI / 4)
        // a deck's depth, by this check: decks are laid in the plate's own lines (never on the first layer)
        val w0 = spec.widthUm / 1000.0; val sp0 = w0 - h * (1 - Math.PI / 4)
        val lines = maxOf(2, Math.floor((PlateGeometry.deckAbout / 1000.0 - w0) / sp0 + 1e-9).toInt() + 1)
        val deckD = (lines - 1) * sp0 + w0
        val piers = segs.filter { it.cell.endsWith("pier") }
        if (piers.isEmpty()) { bad("$zs: no piers"); return }
        // clusters along x: a new pier where the next segment starts more than a millimetre past the last one's reach
        val clusters = ArrayList<DoubleArray>()
        for (s in piers.sortedBy { minOf(it.x0, it.x1) }) {
            val a = minOf(s.x0, s.x1); val b = maxOf(s.x0, s.x1)
            val last = clusters.lastOrNull()
            if (last != null && a <= last[1] + 1.0) last[1] = maxOf(last[1], b) else clusters += doubleArrayOf(a, b)
        }
        val edges = clusters.map { doubleArrayOf(it[0] - w / 2, it[1] + w / 2) }
        if (edges.size != br.spansUm.size + 1) { bad("$zs: ${edges.size} piers, not ${br.spansUm.size + 1}"); return }
        val pw = PlateGeometry.pierW / 1000.0
        for ((k, e) in edges.withIndex()) if (Math.abs(e[1] - e[0] - pw) > 0.03) bad("$zs: pier ${k + 1} is ${fmt(e[1] - e[0], 2)} mm wide, not ${fmt(pw, 2)}")
        for (k in br.spansUm.indices) {
            val gap = edges[k + 1][0] - edges[k][1]
            if (Math.abs(gap - br.spansUm[k] / 1000.0) > 0.03) bad("$zs: span ${k + 1} (between piers ${k + 1} and ${k + 2}) is ${fmt(gap, 2)} mm, not ${fmt(br.spansUm[k] / 1000.0, 2)}")
        }
        // the row: everything the piers and decks lay, front to back; as deep as the terraces make it, where the first layer put it
        val rowSegs = segs.filter { it.cell.endsWith("pier") || it.cell.startsWith("deck ") }
        val py0 = rowSegs.minOf { minOf(it.y0, it.y1) } - w / 2; val py1 = rowSegs.maxOf { maxOf(it.y0, it.y1) } + w / 2
        val wantDepth = 2 * spec.bands.size * deckD + PlateGeometry.deckGap / 1000.0
        if (Math.abs(py1 - py0 - wantDepth) > 0.03) bad("$zs: the bridge row is ${fmt(py1 - py0, 2)} mm deep, not ${fmt(wantDepth, 2)} (${spec.bands.size} bands' deck strips of ${fmt(deckD, 3)} mm at the front and the back, ${fmt(PlateGeometry.deckGap / 1000.0, 1)} mm between)")
        if (row[0].isNaN()) { row[0] = py0; row[1] = py1 }
        else if (Math.abs(py0 - row[0]) > 0.03 || Math.abs(py1 - row[1]) > 0.03) bad("$zs: the bridge row spans y ${fmt(py0, 2)}..${fmt(py1, 2)}, not ${fmt(row[0], 2)}..${fmt(row[1], 2)} as on the first layer")
        // nothing between the piers but the decks themselves: anything else there would hold a deck up
        for (k in br.spansUm.indices) {
            val a = edges[k][1]; val b = edges[k + 1][0]
            val under = segs.filter { !it.cell.startsWith("deck ") && (it.x0 + it.x1) / 2 > a && (it.x0 + it.x1) / 2 < b && (it.y0 + it.y1) / 2 > py0 && (it.y0 + it.y1) / 2 < py1 }
            if (under.isNotEmpty()) bad("$zs: ${under.size} line(s) of '${under.first().cell}' in span ${k + 1}, under where the decks bridge")
        }
        // the deck strips this layer must leave (band k's top read layer: strip k from the front and from the back)
        val band = spec.bands.firstOrNull { it.readToUm == zUm }?.index
        val strips = band?.let { k -> listOf(py0 + k * deckD to py0 + (k + 1) * deckD, py1 - (k + 1) * deckD to py1 - k * deckD) }
        // every pier in pieces: the row less this layer's deck strips (one piece the row's depth elsewhere), by its own lines
        val wantPieces = if (strips == null) listOf(py0 to py1)
            else listOf(py0 to strips[0].first, strips[0].second to strips[1].first, strips[1].second to py1).filter { it.second - it.first > 0.01 }
        for ((k, e) in edges.withIndex()) {
            val mine = piers.filter { minOf(it.x0, it.x1) >= e[0] - 0.01 && maxOf(it.x0, it.x1) <= e[1] + 0.01 }.sortedBy { minOf(it.y0, it.y1) }
            // pieces along y: a new one where a line starts more than a millimetre past the last one's reach
            val pieces = ArrayList<DoubleArray>()
            for (s in mine) {
                val a = minOf(s.y0, s.y1); val b = maxOf(s.y0, s.y1)
                val last = pieces.lastOrNull()
                if (last != null && a <= last[1] + 1.0) last[1] = maxOf(last[1], b) else pieces += doubleArrayOf(a, b)
            }
            val got = pieces.map { (it[0] - w / 2) to (it[1] + w / 2) }
            val ok = got.size == wantPieces.size && got.zip(wantPieces).all { (g, wnt) -> Math.abs(g.first - wnt.first) <= 0.03 && Math.abs(g.second - wnt.second) <= 0.03 }
            if (!ok) { bad("$zs: pier ${k + 1} lies at y ${got.joinToString { "${fmt(it.first, 2)}..${fmt(it.second, 2)}" }}, not ${wantPieces.joinToString { "${fmt(it.first, 2)}..${fmt(it.second, 2)}" }}${band?.let { " (band ${it + 1}'s deck strips left free)" } ?: " (the whole row)"}"); break }
        }
        if (band == null || strips == null) return
        val runFrom = edges.first()[0] + w / 2; val runTo = edges.last()[1] - w / 2
        for (d in 1..2) {
            val name = if (d == 1) "front" else "back"
            val deck = segs.filter { it.cell == "deck $d" && Math.abs(it.y1 - it.y0) < 1e-6 && Math.abs(it.len - (runTo - runFrom)) < 0.05 }
            val ys = deck.map { it.y0 }.sorted()
            if (ys.size != lines) { bad("$zs: deck $d has ${ys.size} lines across the whole row, not $lines"); continue }
            for (i in 1 until ys.size) if (Math.abs(ys[i] - ys[i - 1] - sp) > 0.012) { bad("$zs: deck $d's lines ${i} and ${i + 1} are ${fmt(ys[i] - ys[i - 1], 3)} mm apart, not ${fmt(sp, 3)}"); break }
            if (deck.any { Math.abs(minOf(it.x0, it.x1) - runFrom) > 0.03 || Math.abs(maxOf(it.x0, it.x1) - runTo) > 0.03 }) bad("$zs: deck $d's lines do not run from the first pier to the last")
            val got = doubleArrayOf(ys.first() - w / 2, ys.last() + w / 2)
            val want = strips[d - 1]
            if (Math.abs(got[0] - want.first) > 0.03 || Math.abs(got[1] - want.second) > 0.03)
                bad("$zs: band ${band + 1}'s $name deck (deck $d) lies at y ${fmt(got[0], 2)}..${fmt(got[1], 2)}, not its terrace strip ${fmt(want.first, 2)}..${fmt(want.second, 2)} (strip ${band + 1} from the $name)")
            laid.getOrPut(band) { ArrayList() } += name to got
        }
    }

    /**
     * The stringing ring on the layer at [zUm], from the g-code's own lines: one more post than the hops, each round and
     * [PlateGeometry.ringPost] across (its outermost line plus half a line), every two neighbors (the last and post 1 too) a post
     * and [PlateGeometry.ringPostGap] apart center to center, so every gap is the same; the posts numbered counter-clockwise round
     * the ring's middle; the open gap (from the last post back to post 1) the frontmost gap.
     */
    private fun ringGeometry(spec: CalibrationSpec, zUm: Long, segs: List<Seg>, bad: (String) -> Unit) {
        val st = spec.strings ?: return
        if (zUm <= spec.baseLayers * spec.layerUm) return
        val zs = "z ${zUm / 1000.0}"
        val w = lineW(spec, zUm)
        val ringPost = PlateGeometry.ringPost / 1000.0; val pitch = (PlateGeometry.ringPost + PlateGeometry.ringPostGap) / 1000.0
        val centers = ArrayList<DoubleArray>()
        for (j in 0 until st.posts) {
            val ss = segs.filter { it.cell.removePrefix("adhesion:") == "post ${j + 1}" }
            if (ss.isEmpty()) { bad("$zs: the stringing ring has no post ${j + 1}"); return }
            val cx = (ss.minOf { minOf(it.x0, it.x1) } + ss.maxOf { maxOf(it.x0, it.x1) }) / 2; val cy = (ss.minOf { minOf(it.y0, it.y1) } + ss.maxOf { maxOf(it.y0, it.y1) }) / 2
            val d = 2 * (ss.maxOf { s -> maxOf(Math.hypot(s.x0 - cx, s.y0 - cy), Math.hypot(s.x1 - cx, s.y1 - cy)) } + w / 2)
            if (Math.abs(d - ringPost) > 0.03) bad("$zs: stringing post ${j + 1} is ${fmt(d, 3)} mm across, not ${fmt(ringPost, 3)}")
            centers += doubleArrayOf(cx, cy)
        }
        val n = centers.size
        val mx = centers.sumOf { it[0] } / n; val my = centers.sumOf { it[1] } / n
        for (j in 0 until n) {
            val a = centers[j]; val b = centers[(j + 1) % n]
            val gap = Math.hypot(b[0] - a[0], b[1] - a[1]) - ringPost
            val name = if (j == n - 1) "the open gap (post $n to post 1)" else "hop ${j + 1} (post ${j + 1} to post ${j + 2})"
            if (Math.abs(gap - PlateGeometry.ringPostGap / 1000.0) > 0.03) bad("$zs: the stringing ring's $name is ${fmt(gap, 2)} mm, not ${fmt(PlateGeometry.ringPostGap / 1000.0, 2)} (centers ${fmt(pitch, 2)} apart)")
            if ((a[0] - mx) * (b[1] - my) - (a[1] - my) * (b[0] - mx) <= 0) bad("$zs: stringing post ${(j + 1) % n + 1} is not the next counter-clockwise after post ${j + 1}")
        }
        // the open gap at the front: its middle the frontmost of the gaps' middles
        val mids = (0 until n).map { j -> (centers[j][1] + centers[(j + 1) % n][1]) / 2 }
        if (mids.indexOf(mids.min()) != n - 1) bad("$zs: the stringing ring's open gap (post $n to post 1) is not at its front")
    }

    /**
     * The line-width tubes on the layer at [zUm], from the g-code's own lines: each tube's line a square whose
     * center line is [PlateGeometry.tube] less its own width (so its outside is [PlateGeometry.tube] whatever the
     * width: the line's width, read from where it is laid), in a row from the first tube [PlateGeometry.tubeGap] apart,
     * their fronts in line.
     */
    private fun tubeGeometry(spec: CalibrationSpec, zUm: Long, segs: List<Seg>, bad: (String) -> Unit) {
        val tb = spec.tubes ?: return
        if (zUm > tb.layers * spec.layerUm) return
        val zs = "z ${zUm / 1000.0}"
        val size = PlateGeometry.tube / 1000.0; val gap = PlateGeometry.tubeGap / 1000.0
        var x0 = Double.NaN; var y0 = Double.NaN
        for (k in tb.widthsUm.indices) {
            val wk = tb.widthsUm[k] / 1000.0
            val mine = segs.filter { it.cell.removePrefix("adhesion:") == "tube ${k + 1}" }
            if (mine.isEmpty()) { bad("$zs: no tube ${k + 1}"); continue }
            val cx0 = mine.minOf { minOf(it.x0, it.x1) }; val cx1 = mine.maxOf { maxOf(it.x0, it.x1) }
            val cy0 = mine.minOf { minOf(it.y0, it.y1) }; val cy1 = mine.maxOf { maxOf(it.y0, it.y1) }
            if (Math.abs(cx1 - cx0 - (size - wk)) > 0.02 || Math.abs(cy1 - cy0 - (size - wk)) > 0.02)
                bad("$zs: tube ${k + 1}'s line runs ${fmt(cx1 - cx0, 3)} x ${fmt(cy1 - cy0, 3)} mm, not ${fmt(size - wk, 3)} square (${fmt(size, 1)} outside, a ${fmt(wk, 3)} mm line)")
            // the row: from the first tube's left edge, a tube and the gap each, the fronts in line
            if (x0.isNaN()) { x0 = cx0 - wk / 2 - k * (size + gap); y0 = cy0 - wk / 2 }
            if (Math.abs(cx0 - wk / 2 - (x0 + k * (size + gap))) > 0.03 || Math.abs(cy0 - wk / 2 - y0) > 0.03)
                bad("$zs: tube ${k + 1} starts at x ${fmt(cx0 - wk / 2, 2)}, y ${fmt(cy0 - wk / 2, 2)}, not ${fmt(x0 + k * (size + gap), 2)}, ${fmt(y0, 2)} (in the row, ${fmt(gap, 1)} mm apart)")
        }
    }

    /**
     * The fit block and peg on the layer at [zUm], from the g-code's own lines: each hole's size, as the line
     * closest to where its center should be (worked out from the block's own outline and [PlateGeometry]'s
     * spacing) less half a line (the wall line runs outside the hole's edge), the specification's hole; the peg's size, as its outermost line plus half a line,
     * the specification's peg. As drawn: a hole or peg off by a fit's worth (0.1 mm) is caught.
     */
    /**
     * The wave shelves, from the g-code's own lines, on every layer of the test above the bases: the spine as deep as
     * [PlateGeometry.waveSpineD], in a piece per pair below the shelves (each pair an object of its own), the next pair
     * [PlateGeometry.wavePairGap] right of a pair's control (or, a pair without one, its gauge) on the shelves' first layer;
     * each pair's labels where they go (waveLabels);
     * a gauge per reach from the base to its up-steps' top, its back face in the plane of its shelves' free edges
     * ([Waves.reachesUm] in front of the spine's front face, found on the layers below the shelves), [PlateGeometry.gaugeW]
     * wide below the shelves' underside and [PlateGeometry.gaugeUpW] above it ([Waves.UP_STEPS] steps), its front cut back
     * [PlateGeometry.notchDepth] on every other step of [Waves.stepLayers] layers each way from the shelves' underside (the
     * first step each way cut), as many whole steps down as stand on the base; on the shelves' first layer each reach's
     * waved shelf and, where the spec gives it one ([Waves.controls]), its control, reaching as far out as the reach and
     * [PlateGeometry.shelfW] wide, the gauge between them centered in its room (a pair without a control: the gauge a
     * [PlateGeometry.shelfGap] right of its waved shelf, and no control laid), the control's lines all along y (outward
     * from the spine) and reaching two of their widths onto it; on the layers above, the spine and shelves as a slice lays
     * them ([waveUpper]).
     */
    private fun waveGeometry(spec: CalibrationSpec, zUm: Long, segs: List<Seg>, bad: (String) -> Unit, seen: WaveSeen) {
        val wv = spec.waves ?: return
        val zs = "z ${zUm / 1000.0}"
        val layer = (zUm / spec.layerUm).toInt() - 1
        val firstShelf = (spec.bands[wv.band].readToUm / spec.layerUm).toInt() - wv.shelfLayers
        val gaugeEnd = firstShelf + Waves.UP_STEPS * wv.stepLayers
        if (layer >= maxOf(gaugeEnd, firstShelf + wv.shelfLayers)) return
        val w = lineW(spec, zUm)
        val reaches = wv.reachesUm.map { it / 1000.0 }
        val gw = PlateGeometry.gaugeW / 1000.0; val gu = PlateGeometry.gaugeUpW / 1000.0; val nd = PlateGeometry.notchDepth / 1000.0
        // the spine's front face, on the layers it is laid on its own (up to the shelves' first); the gauges above it read against the
        // spine's front face as the layers below found it (the gauges are checked layer by layer, low to high)
        if (layer <= firstShelf) {
            val spine = segs.filter { it.cell.removePrefix("adhesion:") == "wave spine" }
            if (spine.isEmpty()) { bad("$zs: the wave shelves have no spine"); return }
            val front = spine.minOf { minOf(it.y0, it.y1) } - w / 2; val back = spine.maxOf { maxOf(it.y0, it.y1) } + w / 2
            val sd = PlateGeometry.waveSpineD / 1000.0
            if (Math.abs(back - front - sd) > 0.03) bad("$zs: the wave spine is ${fmt(back - front, 2)} mm deep, not ${fmt(sd, 2)}")
            if (layer < firstShelf) {
                seen.front = front
                // the spine in a piece per pair, each pair an object of its own: its lines, along x, leave a gap between pairs
                var pieces = 0; var end = Double.NEGATIVE_INFINITY
                for (s in spine.sortedBy { minOf(it.x0, it.x1) }) { if (minOf(s.x0, s.x1) > end + w + 0.5) pieces++; end = maxOf(end, maxOf(s.x0, s.x1)) }
                if (pieces != reaches.size) bad("$zs: the wave spine in $pieces piece(s), not ${reaches.size} (one per pair)")
            }
        }
        val front = seen.front
        // the gauges, clustered along x (each a gauge's width; the shelves' pairs further apart)
        val clusters = ArrayList<MutableList<Seg>>()
        if (layer < gaugeEnd && !front.isNaN()) {
            val gs = segs.filter { it.cell.removePrefix("adhesion:") == "wave gauge" }
            for (s in gs.sortedBy { minOf(it.x0, it.x1) }) {
                val last = clusters.lastOrNull()
                if (last != null && minOf(s.x0, s.x1) <= last.maxOf { maxOf(it.x0, it.x1) } + 1.0) last += s else clusters += mutableListOf(s)
            }
            if (clusters.size != reaches.size) { bad("$zs: ${clusters.size} wave gauges, not ${reaches.size}"); return }
            // the step this layer is in: down from the shelves' underside (1 = the step right under it) or up from it (1 = the
            // step right above it), cut when odd, within the whole steps; above the underside the gauge narrower
            val up = layer >= firstShelf
            val steps = (firstShelf - spec.baseLayers) / wv.stepLayers
            val j = if (up) (layer - firstShelf) / wv.stepLayers + 1 else (firstShelf - 1 - layer) / wv.stepLayers + 1
            val cut = (up || j <= steps) && j % 2 == 1
            val wantW = if (up) gu else gw
            for ((k, c) in clusters.withIndex()) {
                val b = doubleArrayOf(c.minOf { minOf(it.x0, it.x1) } - w / 2, c.minOf { minOf(it.y0, it.y1) } - w / 2, c.maxOf { maxOf(it.x0, it.x1) } + w / 2, c.maxOf { maxOf(it.y0, it.y1) } + w / 2)
                val wantBack = front - reaches[k]; val wantFront = wantBack - gw + (if (cut) nd else 0.0)
                val where = "step $j ${if (up) "up" else "down"} from the shelves' underside"
                if (Math.abs(b[2] - b[0] - wantW) > 0.03) bad("$zs: wave gauge ${k + 1} is ${fmt(b[2] - b[0], 2)} mm wide, not ${fmt(wantW, 2)} ($where${if (up) ": narrower above it, the shoulder its 0" else ""})")
                if (Math.abs(b[3] - wantBack) > 0.03) bad("$zs: wave gauge ${k + 1}'s back face at y ${fmt(b[3], 2)}, not ${fmt(wantBack, 2)} (the plane of its shelves' free edges, ${fmt(reaches[k], 2)} mm in front of the spine)")
                if (Math.abs(b[1] - wantFront) > 0.03) bad("$zs: wave gauge ${k + 1}'s front face at y ${fmt(b[1], 2)}, not ${fmt(wantFront, 2)} ($where${if (cut) ", cut ${fmt(nd, 1)} mm" else ", whole"})")
            }
        }
        if (layer < firstShelf) {
            // the labels' rows in front of the deepest pair's gauge, the frontmost (its back face the furthest forward)
            if (layer >= spec.baseLayers && layer < spec.baseLayers + Waves.LABEL_LAYERS && clusters.size == reaches.size) {
                val gFront = clusters.minOf { c -> c.maxOf { maxOf(it.y0, it.y1) } } + w / 2 - gw
                for ((k, c) in clusters.withIndex())
                    waveLabels(spec, k, c.minOf { minOf(it.x0, it.x1) } - w / 2, c.maxOf { maxOf(it.x0, it.x1) } + w / 2, gFront, w, segs, zs, bad)
            }
            return
        }
        if (layer > firstShelf) { if (layer < firstShelf + wv.shelfLayers && !front.isNaN()) waveUpper(spec, segs, zs, bad, seen); return }
        val sw = PlateGeometry.shelfW / 1000.0
        val room = 2 * PlateGeometry.shelfGap / 1000.0 + gw
        for (k in reaches.indices) {
            val waved = segs.filter { it.cell == "waves ${k + 1}" }; val ctl = segs.filter { it.cell == "as laid ${k + 1}" }
            if (!wv.hasControl(k) && ctl.isNotEmpty()) bad("$zs: as-laid shelf ${k + 1} laid (${ctl.size} line(s)), but the plate gives shelf ${k + 1} (${fmt(reaches[k], 2)} mm) no control")
            if (waved.isEmpty()) continue     // reported by the cells' check
            val bw = wv.params.beadUm / 1000.0; val lu = wv.lineUm / 1000.0
            fun extent(ss: List<Seg>, hw: Double) = doubleArrayOf(ss.minOf { minOf(it.x0, it.x1) } - hw, ss.minOf { minOf(it.y0, it.y1) } - hw, ss.maxOf { maxOf(it.x0, it.x1) } + hw, ss.maxOf { maxOf(it.y0, it.y1) } + hw)
            val a = extent(waved, bw / 2)
            seen.shelves["waved shelf ${k + 1}"] = doubleArrayOf(a[0], a[2], reaches[k])
            val tol = 0.05
            waveStrips(wv, k, front, waved, zs, bad)
            if (Math.abs(front - a[1] - reaches[k]) > tol) bad("$zs: waved shelf ${k + 1} reaches ${fmt(front - a[1], 2)} mm in front of the spine, not ${fmt(reaches[k], 2)}")
            if (Math.abs(a[2] - a[0] - sw) > tol) bad("$zs: waved shelf ${k + 1} is ${fmt(a[2] - a[0], 2)} mm wide, not ${fmt(sw, 2)}")
            // the pair's right end: its control's, or (none) its gauge's
            var right = Double.NaN
            if (!wv.hasControl(k)) {
                // the gauge a gap right of the waved shelf
                if (clusters.size == reaches.size) {
                    val g = clusters[k]; val gx = g.minOf { minOf(it.x0, it.x1) } - w / 2
                    val wantX = a[2] + PlateGeometry.shelfGap / 1000.0 + (gw - gu) / 2
                    if (Math.abs(gx - wantX) > tol) bad("$zs: wave gauge ${k + 1} starts at x ${fmt(gx, 2)}, not ${fmt(wantX, 2)} (a gap right of its waved shelf, no control beside it)")
                    right = g.maxOf { maxOf(it.x0, it.x1) } + w / 2 + (gw - gu) / 2
                }
            } else if (ctl.isNotEmpty()) {
                val c = extent(ctl, lu / 2)
                seen.shelves["as-laid shelf ${k + 1}"] = doubleArrayOf(c[0], c[2], reaches[k])
                right = c[2]
                if (Math.abs(front - c[1] - reaches[k]) > tol) bad("$zs: as-laid shelf ${k + 1} reaches ${fmt(front - c[1], 2)} mm in front of the spine, not ${fmt(reaches[k], 2)}")
                if (Math.abs(c[2] - c[0] - sw) > tol) bad("$zs: as-laid shelf ${k + 1} is ${fmt(c[2] - c[0], 2)} mm wide, not ${fmt(sw, 2)}")
                if (Math.abs(c[0] - a[2] - room) > tol) bad("$zs: as-laid shelf ${k + 1} starts ${fmt(c[0] - a[2], 2)} mm right of its waved shelf, not ${fmt(room, 2)} (the gauge and a gap each side)")
                if (Math.abs(c[3] - (front + 2 * lu)) > tol) bad("$zs: as-laid shelf ${k + 1}'s lines reach ${fmt(c[3] - front, 2)} mm onto the spine, not ${fmt(2 * lu, 2)} (two of their widths)")
                val across = ctl.filter { Math.abs(it.x1 - it.x0) > 0.01 && Math.abs(it.y1 - it.y0) > lu }
                if (across.isNotEmpty()) bad("$zs: as-laid shelf ${k + 1} has ${across.size} line(s) not along y (outward from the spine)")
                // the gauge's up-step (narrower) centered between the two shelves, so its shoulder stands out alike on both sides
                if (clusters.size == reaches.size) {
                    val g = clusters[k]; val mid = (g.minOf { minOf(it.x0, it.x1) } + g.maxOf { maxOf(it.x0, it.x1) }) / 2
                    if (Math.abs(mid - (a[2] + c[0]) / 2) > tol) bad("$zs: wave gauge ${k + 1}'s middle at x ${fmt(mid, 2)}, not ${fmt((a[2] + c[0]) / 2, 2)} (centered between its shelves)")
                }
            }
            // the next pair a group's gap away: its waved shelf starts that far right of this pair's control (or gauge)
            if (k + 1 < reaches.size && !right.isNaN()) {
                val next = segs.filter { it.cell == "waves ${k + 2}" }
                if (next.isNotEmpty()) {
                    val gap = extent(next, bw / 2)[0] - right; val want = PlateGeometry.wavePairGap / 1000.0
                    if (Math.abs(gap - want) > tol) bad("$zs: wave pair ${k + 2} starts ${fmt(gap, 2)} mm right of pair ${k + 1}, not ${fmt(want, 2)} (the plate's gap between groups, so each pair reads as one)")
                }
            }
        }
    }

    /** What the wave test's lower layers show the ones above: the spine's front face (y), each shelf's x range and reach, and each shelf's fill's direction (degrees, 0 to 180; NaN: no one direction) on the layer below. */
    private class WaveSeen { var front = Double.NaN; val shelves = LinkedHashMap<String, DoubleArray>(); val fillDeg = HashMap<String, Double>() }

    /** A path of a layer's lines end to end: one cell, one declared width. */
    private class Run(val segs: List<Seg>) { val cell get() = segs[0].cell }

    /**
     * What is wrong with the lines of a solid fill not laid at their fill's width among [mine], a layer of the shelves above
     * the waves: such a line fills ground the fill's own lines leave (FillGaps), so it lies in a gap. Read from where the
     * lines lie, each a bead of the width its own plastic gives:
     *  - no such move is wider than the room between its neighbors where it lies, each neighbor overlapped by no more than two
     *    lines side by side overlap, but as narrow as the narrowest line laid where the ground there is no narrower than a line
     *    is laid in (plan.layer.walls.feature.min). A move narrower than its path's own lines, in a path mostly those, steps from
     *    them into such ground: it may lie over a wall by as much as they do where they end (Planner.reachUm:
     *    plan.layer.infill.wall_overlap);
     *  - a path laid at another width for most of its length lies in ground no wider than the widest line, when every such path
     *    is taken away: lines of another width side by side are a fill of that width, not lines in its gaps;
     *  - a path declared at another width than its fill's lays that somewhere.
     * The strip of the spine left beside the cover ([up] 1, internal solid) is filled with loops as wide as fill it: not read.
     * Returns the lines of the paths laid at their fill's width for most of their length.
     */
    private fun gapLines(spec: CalibrationSpec, mine: List<Seg>, up: Int, zs: String, bad: (String) -> Unit): Set<Seg> {
        val job = spec.waves!!.job; val hMm = spec.layerUm / 1000.0
        val flank = hMm * (1 - Math.PI / 4)
        fun bead(g: Seg) = g.flow / g.speed / job.flowRatio / hMm + flank
        // two moves' ends and a section's plastic as the g-code rounds them, and the outlines' own tolerance
        val tol = 2 * job.resolutionUm / 1000.0 + 0.005
        fun wantOf(cell: String) = when (cell.removePrefix(Waves.SHELF_CELL)) { "top surface" -> job.topWidthUm; "internal solid infill", COVER -> job.solidWidthUm; else -> null }?.let { it / 1000.0 }
        val runs = ArrayList<Run>()
        run { var now = ArrayList<Seg>()
            for (g in mine) { val l = now.lastOrNull()
                if (l != null && (l.cell != g.cell || l.wd != g.wd || Math.hypot(l.x1 - g.x0, l.y1 - g.y0) > 0.002)) { runs += Run(now); now = ArrayList() }
                now += g }
            if (now.isNotEmpty()) runs += Run(now) }
        fun other(g: Seg): Boolean { val w = wantOf(g.cell) ?: return false; return Math.abs(bead(g) - w) > w * 0.01 + 2e-5 * spec.filamentMm2 / g.len / hMm }
        fun read(r: Run) = r.cell.removePrefix(Waves.SHELF_CELL) in SOLID_FILLS && !(up == 1 && r.cell.endsWith("internal solid infill"))
        val gaps = runs.filter { r -> read(r) && r.segs.filter(::other).sumOf { it.len } > r.segs.sumOf { it.len } / 2 }.toSet()
        /**
         * The room about the middle of move [k] of [r] between the lines beside it, but [without]'s and the path's own next to it
         * (within twice the move's width along it), each lain over by [over], a wall by [overWall].
         */
        fun room(r: Run, k: Int, without: Set<Run>, over: Double = 0.0, overWall: Double = over): Double {
            val g = r.segs[k]; val x = (g.x0 + g.x1) / 2; val y = (g.y0 + g.y1) / 2; val near = 2 * bead(g)
            val own = HashSet<Seg>().also { it += g }
            for (way in listOf(1, -1)) { var s = g.len / 2; var j = k + way; while (j in r.segs.indices && s < near) { own += r.segs[j]; s += r.segs[j].len; j += way } }
            var d = Double.MAX_VALUE
            for (q in runs) if (q !in without) for (o in q.segs) if (o !in own) d = minOf(d, segDist(x, y, o.x0, o.y0, o.x1, o.y1) - bead(o) / 2 + (if (q.cell.endsWith(" wall")) overWall else over))
            return 2 * d
        }
        val widest = job.maxBeadFor(job.innerWallWidthUm) / 1000.0
        for (r in runs) { if (!read(r)) continue
            val w = wantOf(r.cell)!!; val at = r.segs.indices.filter { other(r.segs[it]) }
            fun say(g: Seg, what: String) = bad("$zs '${r.cell}': a line ${fmt(bead(g), 3)} mm wide by its plastic at ${fmt((g.x0 + g.x1) / 2, 2)}, ${fmt((g.y0 + g.y1) / 2, 2)}, not ${fmt(w, 3)} (the job's), $what")
            if (at.isEmpty()) { if (Math.abs(r.segs[0].wd - w) > 5e-4) bad("$zs '${r.cell}': declared ${fmt(r.segs[0].wd, 3)} mm wide, not ${fmt(w, 3)} (the job's), and laid at that nowhere"); continue }
            val ends = plymeld.core.Planner.reachUm(Math.round(w * 1000), spec.layerUm, job.infillWallOverlap) / 1000.0
            /** How far move [k] may lie over a wall beside it. */
            fun intoWall(k: Int) = if (r !in gaps && bead(r.segs[k]) < w) maxOf(ends, flank) else flank
            /** The widest line move [k] may be where it lies (a line wider than its ground by the flanks its neighbors take). */
            fun most(k: Int): Double { val a = room(r, k, emptySet(), flank, intoWall(k)); return if (a + tol >= job.minFeatureUm / 1000.0 + flank) maxOf(a, job.minBeadUm / 1000.0) else a }
            at.firstOrNull { bead(r.segs[it]) > most(it) + tol }?.let { say(r.segs[it], "in no gap as wide: ${fmt(room(r, it, emptySet()), 3)} mm between the lines beside it") }
            if (r in gaps) at.firstOrNull { room(r, it, gaps) > widest + tol }?.let { say(r.segs[it], "in no gap of the fill's: ${fmt(room(r, it, gaps), 3)} mm between lines of the job's widths") }
        }
        return runs.filter { it !in gaps }.flatMapTo(HashSet()) { it.segs }
    }

    /**
     * A layer of the wave shelves above their first, from the g-code's own lines, as a slice lays a spine and shelves (never
     * concentric rings to the middle, one like the other): the outer walls run round each shelf and the spine as one, so
     * they stand at the shelf's free edge and sides as its first layer laid them and at the spine's back; over each shelf the
     * room inside the walls is filled with lines, crossing the fill on the layer below where both run one way (a pattern
     * with no one direction is not compared); and no more wall loops start on a shelf than the job has walls (rings to the
     * middle, each starting at its own corner, stack their starts into a ridge).
     */
    private fun waveUpper(spec: CalibrationSpec, segs: List<Seg>, zs: String, bad: (String) -> Unit, seen: WaveSeen) {
        val job = spec.waves!!.job
        val mine = segs.filter { it.cell.startsWith(Waves.SHELF_CELL) }
        val outer = mine.filter { it.cell == SHELF_OUTER }
        if (outer.isEmpty()) return     // reported by the cells' check
        val hw = job.outerWallWidthUm / 2000.0; val tol = 0.05; val sd = PlateGeometry.waveSpineD / 1000.0
        val back = outer.maxOf { maxOf(it.y0, it.y1) } + hw
        // (fuzzed walls stand off their outline by the job's own thickness: not measured)
        val plain = job.fuzzySkin == "none"
        if (plain && Math.abs(back - seen.front - sd) > tol) bad("$zs: the shelves' walls reach ${fmt(back - seen.front, 2)} mm behind the spine's front, not ${fmt(sd, 2)}: they do not run round the spine")
        // the lines as paths: a new one where a line does not start where the last ended, or the cell changes
        val loops = ArrayList<Seg>()
        run {
            var start: Seg? = null; var last: Seg? = null
            fun end() { val a = start; val b = last; if (a != null && b != null && a.cell.endsWith(" wall") && Math.hypot(a.x0 - b.x1, a.y0 - b.y1) < 0.002) loops += a }
            for (g in mine) { val l = last; if (l == null || l.cell != g.cell || Math.hypot(l.x1 - g.x0, l.y1 - g.y0) > 0.002) { end(); start = g }; last = g }
            end()
        }
        // the room inside a shelf's walls for a fill, by the job's wall count
        val sp = (job.innerWallWidthUm - spec.layerUm * (1 - Math.PI / 4)) / 1000.0
        val walled = 2 * hw + job.wallLoops * sp
        val up = upperLayer(spec, mine[0].zUm)
        val ownLines = gapLines(spec, mine, up, zs, bad)
        // over the waves every line as slow as a slice lays it there; clear of the spine's edge and the free edge, where a line
        // may lie over the beads in part only
        val slow = overWaves(job, up)?.let { v -> minOf(v * minOf(job.speedFactor, 1.0), job.speedMax ?: Double.POSITIVE_INFINITY) }
        val clear = 2 * job.nozzleDiameterUm / 1000.0
        for ((name, b) in seen.shelves) {
            val tip = seen.front - b[2]
            fun on(x: Double, y: Double) = x > b[0] - tol && x < b[1] + tol && y < seen.front && y > tip - tol
            val here = outer.filter { on((it.x0 + it.x1) / 2, (it.y0 + it.y1) / 2) }
            if (here.isEmpty()) { bad("$zs: $name has no outer wall over it"); continue }
            if (plain) {
                val y = here.minOf { minOf(it.y0, it.y1) } - hw; val x0 = here.minOf { minOf(it.x0, it.x1) } - hw; val x1 = here.maxOf { maxOf(it.x0, it.x1) } + hw
                if (Math.abs(y - tip) > tol) bad("$zs: $name's walls reach ${fmt(seen.front - y, 2)} mm in front of the spine, not ${fmt(b[2], 2)}")
                if (Math.abs(x0 - b[0]) > tol || Math.abs(x1 - b[1]) > tol) bad("$zs: $name's walls stand at x ${fmt(x0, 2)}..${fmt(x1, 2)}, not ${fmt(b[0], 2)}..${fmt(b[1], 2)} as its first layer")
            }
            val starts = loops.count { on(it.x0, it.y0) }
            if (starts > job.wallLoops) bad("$zs: $starts wall loops start on $name, more than the job's ${job.wallLoops} walls (rings, not a slice's walls and fill)")
            fun middle(g: Seg) = (g.x0 + g.x1) / 2 to (g.y0 + g.y1) / 2
            if (slow != null && job.speedFactor <= 1.0) mine.filter { g -> val (x, y) = middle(g); on(x, y) && y < seen.front - clear && !g.cell.endsWith("ironing") && g.speed > slow * 1.002 + 1.0 / 60 }.let { fast ->
                if (fast.isNotEmpty()) bad("$zs: ${fast.size} line(s) over $name at up to ${fmt(fast.maxOf { it.speed }, 1)} mm/s, not ${fmt(slow, 1)} as a slice lays the layer $up above wave beads") }
            if (minOf(b[1] - b[0], b[2]) <= 2 * walled) continue
            val fill = mine.filter { g -> !g.cell.endsWith(" wall") && !g.cell.endsWith("ironing") && on((g.x0 + g.x1) / 2, (g.y0 + g.y1) / 2) }
            if (fill.isEmpty()) { bad("$zs: $name has no fill inside its walls"); continue }
            // the fill's direction: the one most of its length runs in, seven tenths at least (the lines' joins at their ends are the rest)
            val byDeg = fill.groupBy { (Math.round(Math.toDegrees(Math.atan2(it.y1 - it.y0, it.x1 - it.x0))) + 360).toInt() % 180 }.mapValues { (_, v) -> v.sumOf { it.len } }
            val main = byDeg.maxBy { it.value }.key
            val share = byDeg.filter { (d, _) -> apart(d.toDouble(), main.toDouble()) <= 3 }.values.sum() / byDeg.values.sum()
            val deg = if (share >= 0.7) main.toDouble() else Double.NaN
            val below = seen.fillDeg[name]
            // (rings, as a concentric top or bottom's, have no direction of their own to cross with)
            val rings = job.topPattern.startsWith("concentric") || job.bottomPattern.startsWith("concentric")
            if (!rings && below != null && !deg.isNaN() && !below.isNaN() && apart(deg, below) < 30)
                bad("$zs: $name's fill runs at ${fmt(deg, 0)} deg over fill at ${fmt(below, 0)} deg: the two layers' lines do not cross")
            seen.fillDeg[name] = deg
            if (up != 1) continue
            // right over the waves the fill is their cover: lines straight out from the spine, each from there toward the free
            // edge, all of them before any wall of the shelf and its piece of the spine; a line down the ground they leave bare
            // ([gapLines]) lies as the ground does, after them
            val inner = fill.filter { g -> middle(g).second < seen.front - clear }
            inner.filter { !it.cell.endsWith(COVER) }.let { if (it.isNotEmpty()) bad("$zs: ${it.size} line(s) of '${it[0].cell}' over the waves of $name, not their cover") }
            val cover = fill.filter { it.cell.endsWith(COVER) }
            val (own, gaps) = cover.partition { it in ownLines }
            if (cover.isNotEmpty() && own.isEmpty()) bad("$zs: no line of the cover over $name is laid at the job's width")
            if (own.isNotEmpty() && gaps.isNotEmpty() && mine.indexOf(gaps.first()) < mine.indexOf(own.last())) bad("$zs: a line down a gap in the cover over $name is laid before the cover's own lines")
            own.count { it.y1 >= it.y0 || Math.abs(it.x1 - it.x0) > 0.02 * it.len + 0.002 }.let { if (it > 0) bad("$zs: $it of the cover's line(s) over $name do not run straight out from the spine toward the free edge") }
            val firstWall = mine.indexOfFirst { g -> g.cell.endsWith(" wall") && on((g.x0 + g.x1) / 2, (g.y0 + g.y1) / 2) }
            if (cover.isNotEmpty() && firstWall in 0 until mine.indexOf(cover.last())) bad("$zs: walls over $name are laid before its cover")
        }
    }
    /** The angle between two directions (degrees, 0 to 90). */
    private fun apart(a: Double, b: Double): Double = Math.abs(a - b).let { minOf(it, 180 - it) }

    /**
     * Waved shelf [k]'s fronts, its lines across its width out from the spine's front face ([front]), from the g-code: each
     * carries the plastic of the strip it adds, from the front before it (the first from its overlap with the spine): the
     * bead's section for a strip one spacing wide, no more on a narrower one. And, in the order laid, each front further out
     * than the last (it leans on it) and laid the other way, as a slice lays them, joined or separate.
     */
    private fun waveStrips(wv: Waves, k: Int, front: Double, waved: List<Seg>, zs: String, bad: (String) -> Unit) {
        val spacing = wv.params.spacingUm / 1000.0
        var last = front + wv.params.overlapUm / 1000.0 + wv.params.beadUm / 2000.0
        // the g-code's rounding of a line's plastic is far below this; the kernel rounds a front's place to a few hundredths
        val fronts = waved.filter { Math.abs(it.x1 - it.x0) > PlateGeometry.shelfW / 2000.0 }
        fronts.zipWithNext().firstOrNull { (a, b) -> b.y0 + b.y1 >= a.y0 + a.y1 }?.let { (a, b) ->
            bad("$zs: waved shelf ${k + 1}'s front ${fmt(front - (b.y0 + b.y1) / 2, 2)} mm out is laid after the one ${fmt(front - (a.y0 + a.y1) / 2, 2)} mm out: a front leans on the one before it") }
        fronts.zipWithNext().count { (a, b) -> (a.x1 > a.x0) == (b.x1 > b.x0) }.takeIf { it > 0 }?.let { bad("$zs: waved shelf ${k + 1} has $it front(s) laid the same way as the one before, not back and forth as a slice lays them") }
        for (s in fronts.sortedByDescending { it.y0 + it.y1 }) {
            val y = (s.y0 + s.y1) / 2; val strip = last - y; last = y
            val want = wv.beadAreaMm2 * minOf(1.0, strip / spacing); val got = s.flow / s.speed
            if (Math.abs(got - want) > wv.beadAreaMm2 * 0.1)
                bad("$zs: waved shelf ${k + 1}'s front ${fmt(front - y, 2)} mm out lays ${fmt(got, 3)} mm2 a mm on a strip ${fmt(strip, 2)} mm wide, not ${fmt(want, 3)} (${fmt(wv.beadAreaMm2, 3)} on ${fmt(spacing, 2)} mm)")
        }
    }

    /**
     * Wave pair [k]'s labels on the layer at [zs], from the g-code: its gauge's x range ([gx0], [gx1]) and the deepest gauge's uncut front face
     * ([gFront]), the frontmost, found on the layer; in front of that, a [PlateGeometry.waveLabelGap] from it, a row of the marks,
     * [Waves.WAVED] centered where the waved shelf stands ([PlateGeometry.shelfGap] and half a [PlateGeometry.shelfW] left
     * of the gauge) and [Waves.CONTROL] where the control does (as far right; a pair without a control has none); a gap
     * in front of that row, the pair's reach centered on the gauge. The glyphs are [PlateMarks]'s for the text; every line
     * of the cell must lie inside them (grown by half a line, [w]) and every glyph must hold a line, so a label showing
     * another reach, the marks swapped, or a [Waves.CONTROL] where there is no control is caught.
     */
    private fun waveLabels(spec: CalibrationSpec, k: Int, gx0: Double, gx1: Double, gFront: Double, w: Double, segs: List<Seg>, zs: String, bad: (String) -> Unit) {
        val wv = spec.waves!!
        val cell = "wave label ${k + 1}"
        val mine = segs.filter { it.cell.removePrefix("adhesion:") == cell }
        if (mine.isEmpty()) return                      // reported with the cells
        fun um(v: Double) = Math.round(v * 1000)
        val rh = (wv.reachesUm.indices.map { wv.reachText(it) } + Waves.WAVED + Waves.CONTROL).maxOf { PlateMarks.labelHeight(it) } / 1000.0
        val gap = PlateGeometry.waveLabelGap / 1000.0; val sw = PlateGeometry.shelfW / 1000.0; val sg = PlateGeometry.shelfGap / 1000.0
        val marksY = gFront - gap - rh; val reachY = marksY - gap - rh
        fun centered(text: String, cx: Double, y: Double) = PlateMarks.label(text, um(cx) - PlateMarks.labelWidth(text) / 2, um(y))
        val text = wv.reachText(k)
        val glyphs = centered(text, (gx0 + gx1) / 2, reachY) + centered(Waves.WAVED, gx0 - sg - sw / 2, marksY) +
            (if (wv.hasControl(k)) centered(Waves.CONTROL, gx1 + sg + sw / 2, marksY) else emptyList())
        val grown = plymeld.geom.Offset.offset(glyphs, Math.round(w * 500))
        val strokes = plymeld.geom.Offset.offset(glyphs, 10).filter { it.signedArea2() > 0 }
        fun inside(p: plymeld.geom.Polygon, x: Double, y: Double): Boolean {
            var c = false; val px = x * 1000; val py = y * 1000
            for (i in 0 until p.size) { val j = (i + 1) % p.size
                val xi = p.x(i).toDouble(); val yi = p.y(i).toDouble(); val xj = p.x(j).toDouble(); val yj = p.y(j).toDouble()
                if ((yi > py) != (yj > py) && px < (xj - xi) * (py - yi) / (yj - yi) + xi) c = !c }
            return c
        }
        fun along(s: Seg): List<Pair<Double, Double>> {
            val n = maxOf(1, Math.ceil(s.len / 0.2).toInt())
            return (0..n).map { i -> (s.x0 + (s.x1 - s.x0) * i / n) to (s.y0 + (s.y1 - s.y0) * i / n) }
        }
        val stray = mine.firstOrNull { s -> along(s).any { (x, y) -> grown.none { p -> inside(p, x, y) } } }
        val empty = strokes.indexOfFirst { p -> mine.none { s -> inside(p, (s.x0 + s.x1) / 2, (s.y0 + s.y1) / 2) } }
        if (stray != null || empty >= 0) bad("$zs: '$cell': not the labels '$text' (on its gauge), '${Waves.WAVED}' (its waved shelf)${if (wv.hasControl(k)) ", and '${Waves.CONTROL}' (its control)" else " (no control: no '${Waves.CONTROL}')"} where they go (" +
            (if (stray != null) "a line at ${fmt(stray.x0, 2)}, ${fmt(stray.y0, 2)}-${fmt(stray.x1, 2)}, ${fmt(stray.y1, 2)} outside them" else "a stroke of them not printed") + ")")
    }

    private fun fitGeometry(spec: CalibrationSpec, zUm: Long, segs: List<Seg>, bad: (String) -> Unit) {
        val f = spec.fit ?: return
        val zs = "z ${zUm / 1000.0}"
        val w = lineW(spec, zUm)
        val block = segs.filter { it.cell.removePrefix("adhesion:") == "fit block" }
        if (zUm > f.fromLayer * spec.layerUm && zUm <= (f.fromLayer + f.blockLayers) * spec.layerUm) {
            if (block.isEmpty()) { bad("$zs: no fit block"); return }
            val bx0 = block.minOf { minOf(it.x0, it.x1) } - w / 2; val by0 = block.minOf { minOf(it.y0, it.y1) } - w / 2; val by1 = block.maxOf { maxOf(it.y0, it.y1) } + w / 2
            val maxHole = f.holesUm.max() / 1000.0; val wall = PlateGeometry.fitWall / 1000.0
            for (k in f.holesUm.indices) {
                val cx = bx0 + wall + k * (maxHole + wall) + maxHole / 2; val cy = (by0 + by1) / 2
                // the hole's wall line runs half a line outside its edge
                val near = block.minOfOrNull { s -> Math.hypot((s.x0 + s.x1) / 2 - cx, (s.y0 + s.y1) / 2 - cy) } ?: continue
                val d = 2 * (near - w / 2)
                if (Math.abs(d - f.holesUm[k] / 1000.0) > 0.03) bad("$zs: hole ${k + 1} is ${fmt(d, 3)} mm across, not ${fmt(f.holesUm[k] / 1000.0, 3)}")
            }
        }
        val peg = segs.filter { it.cell.removePrefix("adhesion:") == "peg" }
        if (zUm <= f.pegLayers * spec.layerUm) {
            if (peg.isEmpty()) { bad("$zs: no peg"); return }
            val cx = (peg.minOf { minOf(it.x0, it.x1) } + peg.maxOf { maxOf(it.x0, it.x1) }) / 2; val cy = (peg.minOf { minOf(it.y0, it.y1) } + peg.maxOf { maxOf(it.y0, it.y1) }) / 2
            val far = peg.maxOf { s -> maxOf(Math.hypot(s.x0 - cx, s.y0 - cy), Math.hypot(s.x1 - cx, s.y1 - cy)) }
            val d = 2 * (far + w / 2)
            if (Math.abs(d - f.pegUm / 1000.0) > 0.03) bad("$zs: the peg is ${fmt(d, 3)} mm across, not ${fmt(f.pegUm / 1000.0, 3)}")
        }
    }

    /**
     * The stringing ring's hops, layer by layer (above the adhesion layer): the posts visited in order, 1 to the last, each
     * once (so the open gap, from the last back to post 1, is never crossed between them); and before each post after the
     * first exactly one retraction before its first line, of its hop's length (hop k's before post k + 1). Read from the
     * g-code text: a post's cell begins before its travel and retraction.
     */
    fun ringRetractions(spec: CalibrationSpec, gcode: String): List<String> {
        val st = spec.strings ?: return emptyList()
        val out = ArrayList<String>()
        fun bad(s: String) { if (out.size < 20) out += s }
        val lines = gcode.lines()
        var layer = -1
        val order = ArrayList<Int>()
        fun endLayer() { if (order.isNotEmpty() && order != (1..st.posts).toList()) bad("layer $layer: the stringing ring's posts in the order ${order.joinToString()}, not 1 to ${st.posts}"); order.clear() }
        for ((i, l) in lines.withIndex()) {
            if (l.startsWith(";LAYER_CHANGE") || l.startsWith("; CHANGE_LAYER")) { endLayer(); layer++; continue }
            val m = Regex("; CELL: post (\\d+)").matchEntire(l.trim()) ?: continue
            val post = m.groupValues[1].toInt()
            if (post in order) { if (order.last() != post) bad("layer $layer: back to stringing post $post after post ${order.last()}"); continue }
            order += post
            if (post == 1) continue
            val want = st.lengthsMm[post - 2]
            val pulls = ArrayList<Double>()
            for (j in i + 1 until lines.size) {
                val c = lines[j].substringBefore(';').trim()
                if (Regex("G1 X[-0-9.]+ Y[-0-9.]+ E[0-9.]+.*").matches(c)) break
                Regex("G1 E-([0-9.]+).*").matchEntire(c)?.let { pulls += it.groupValues[1].toDouble() }
            }
            if (pulls.size != 1 || Math.abs(pulls[0] - want) > 1e-3)
                bad("layer $layer: before stringing post $post (hop ${post - 1}), retraction(s) ${pulls.joinToString { fmt(it, 3) }} mm, not one of ${fmt(want, 3)} mm")
        }
        endLayer()
        return out
    }

    /**
     * Whether a cell is the plate's frame (read for nothing) above the first layer, by its label alone: a base, a melt body or
     * floor, a pier, a pedestal, the ruler post. On the first layer they are "adhesion:" cells.
     */
    fun isFrameCell(label: String): Boolean = label.startsWith("base ") || label.startsWith("melt body ") || label.startsWith("melt floor ") || label == "pier" ||
        label == "pedestal" || label == "post" || label == "wave spine" || label == "wave gauge" || label.startsWith("wave label ")

    /**
     * The frame's motion by the g-code alone (the visible-line cap does not apply to a calibration plate): every frame
     * move above the first layer ([isFrameCell]) at the machine's print speed
     * [printVelocity] (mm/s) held to the filament's maximum flow [maxFlow] (mm³/s), and at the machine's acceleration [accel]
     * (mm/s²). The flow cap is worked out per cell from the filament the g-code feeds per mm of its lines ([filamentDiameterMm]),
     * not from the plate's bead model or its specification's frame values, so a frame written at another speed fails here
     * whatever the specification says; on a layer of the wave gauges alone (Waves.gaugesAlone) no faster than that (it is slowed for the minimum
     * layer time). Also fails when the g-code has no frame moves at all (absence is not a pass).
     */
    fun frameMotion(gcode: String, tool: Int, printVelocity: Double, accel: Double, maxFlow: Double, filamentDiameterMm: Double): List<String> {
        val area = Math.PI * filamentDiameterMm * filamentDiameterMm / 4
        val all = parse(gcode, tool)
        val moves = all.filter { isFrameCell(it.cell) }
        // the layers the wave gauges stand alone on: slowed for the layer's time, held to that by [check] (a speed never faster here)
        val alone = if (all.none { it.cell == "wave gauge" }) emptySet() else all.groupBy { it.layer }.filterValues { ms -> Waves.gaugesAlone(ms.map { it.cell }) }.keys
        if (moves.isEmpty()) return listOf("the frame: no frame moves above the first layer (no base, body, pier, pedestal, post, or marker cell)")
        val problems = ArrayList<String>()
        for ((cell, mvs) in moves.groupBy { it.cell }) {
            // the line's cross-section as fed (mm²: filament per mm x the filament's area), over all the cell's lines
            val fed = mvs.sumOf { it.e } / mvs.sumOf { it.lenMm } * area
            val want = Math.min(printVelocity, maxFlow / fed)
            val tol = Math.max(1.0 / 60 + 1e-9, want * 0.002)
            mvs.firstOrNull { val v = it.fMmMin / 60; if (it.layer in alone) v > want + tol else Math.abs(v - want) > tol }?.let {
                problems += "the frame: z ${it.zUm / 1000.0} '$cell' at ${fmt(it.fMmMin / 60, 2)} mm/s, not ${fmt(want, 2)} (the machine's print speed ${fmt(printVelocity, 2)}" +
                    (if (want < printVelocity) ", held to the filament's maximum flow ${fmt(maxFlow, 2)} mm3/s for a ${fmt(fed, 4)} mm2 line" else "") + ")"
            }
            mvs.firstOrNull { Math.abs(it.accel - accel) > 0.5 }?.let { problems += "the frame: z ${it.zUm / 1000.0} '$cell' at ${fmt(it.accel)} mm/s2, not the machine's ${fmt(accel)}" }
        }
        return problems
    }

    /**
     * The first layer's motion by the g-code alone (every move of a calibration plate within the filament's maximum
     * flow, the first layer included; a 3.5 mm³/s TPU's first layer had run 7.3 at the configured 80 mm/s): every first-layer
     * move ("adhesion:" cells) no faster than the configured first-layer speed [firstLayerSpeed] (mm/s), and its flow (its
     * speed times the cross-section the g-code feeds, from [filamentDiameterMm]) within [maxFlow] (mm³/s). Fails when the
     * g-code has no first-layer moves at all.
     */
    fun firstLayerFlow(gcode: String, tool: Int, firstLayerSpeed: Double, maxFlow: Double, filamentDiameterMm: Double): List<String> {
        val area = Math.PI * filamentDiameterMm * filamentDiameterMm / 4
        val moves = parse(gcode, tool).filter { it.cell.startsWith("adhesion:") }
        if (moves.isEmpty()) return listOf("the first layer: no first-layer moves (no 'adhesion:' cell)")
        val problems = ArrayList<String>()
        for ((cell, mvs) in moves.groupBy { it.cell }) {
            mvs.firstOrNull { it.fMmMin / 60 > firstLayerSpeed + 1.0 / 60 + 1e-9 }?.let {
                problems += "the first layer: '$cell' at ${fmt(it.fMmMin / 60, 2)} mm/s, past the configured first-layer speed ${fmt(firstLayerSpeed, 2)}"
            }
            mvs.firstOrNull { it.fMmMin / 60 * it.e / it.lenMm * area > maxFlow * 1.002 + 1e-6 }?.let {
                problems += "the first layer: '$cell' at ${fmt(it.fMmMin / 60 * it.e / it.lenMm * area, 2)} mm3/s (${fmt(it.fMmMin / 60, 2)} mm/s), past the filament's maximum flow ${fmt(maxFlow, 2)} mm3/s"
            }
        }
        return problems
    }

    /**
     * What is wrong with a layer that holds the wave gauges and the ruler post alone, its lines [here] and its time [time] by the g-code, against
     * the rule a slice slows a short layer by (null = nothing): its lines slowed first, evenly, the wait only for what
     * slowing cannot give. So every line runs at one speed, no faster than the frame's and no slower than the
     * filament's slowest ([job]'s) where that is below the frame's; the layer takes the minimum layer time; it waits only with
     * its lines at the slowest speed; and lines slower than the frame's leave the layer no longer than the minimum.
     */
    private fun gaugeLayer(spec: CalibrationSpec, job: plymeld.model.SliceSettings, here: List<Move>, time: LayerTime): String? {
        val fast = spec.frame.speed; val least = minOf(job.slowDownMinSpeed, fast); val min = spec.minLayerTimeS
        val v0 = here.minOf { it.fMmMin } / 60; val v1 = here.maxOf { it.fMmMin } / 60
        val tol = 1.0 / 60 + 1e-9       // a feed rate is a whole number of mm/min
        fun at(v: Double) = "${fmt(v, 2)} mm/s"
        return when {
            v1 - v0 > tol -> "lines at ${at(v0)} to ${at(v1)}, not one speed"
            v1 > fast + tol -> "${at(v1)}, faster than the frame's ${at(fast)}"
            v0 < least - tol -> "${at(v0)}, slower than the filament's slowest, ${at(least)}"
            time.total < min - TIME_TOL -> "${fmt(time.total, 2)} s with its wait, shorter than the minimum layer time, ${fmt(min, 2)} s"
            time.wait > TIME_TOL && v1 > least + tol -> "a wait of ${fmt(time.wait, 2)} s with the lines at ${at(v1)}, not slowed to the filament's slowest, ${at(least)}, first"
            v0 < fast - tol && time.direct > min + TIME_TOL + time.lines * tol / v0 -> "${at(v0)}, slower than the minimum layer time, ${fmt(min, 2)} s, asks (${fmt(time.direct, 2)} s without a wait)"
            else -> null
        }
    }
    /** How far (s) a layer's time by the g-code may lie from the time asked: its feed rates, places, and waits are rounded. */
    private const val TIME_TOL = 0.05

    /** The values a cell prints with, by the specification. */
    private fun values(spec: CalibrationSpec, cell: String): PathValues = when {
        cell in setOf("adhesion:post", "adhesion:ledges", "adhesion:pier") -> spec.adhesion
        cell.startsWith("adhesion:melt body ") || cell.startsWith("adhesion:melt floor ") -> spec.adhesion
        cell.startsWith("melt body ") || cell.startsWith("melt floor ") -> spec.frame
        meltStrip(cell) != null -> spec.melt!!.let { mt -> PathValues(mt.speeds[meltStrip(cell)!![1]], mt.accel, spec.flowRatio, spec.retractMm) }
        cell == "ledges" -> spec.ledges!!.let { PathValues(it.speed, it.accel, spec.flowRatio, spec.retractMm) }
        cell == "pier" -> spec.frame
        cell == "pedestal" -> spec.frame
        cell == "adhesion:pedestal" -> spec.adhesion
        cell.startsWith("adhesion:post ") || cell.startsWith("adhesion:tube ") || cell == "adhesion:fit block" || cell == "adhesion:peg" -> spec.adhesion
        cell == "fit block" || cell == "peg" -> spec.fit!!.let { PathValues(it.speed, it.accel, spec.flowRatio, spec.retractMm) }
        cell.startsWith("tube ") -> spec.tubes!!.let { PathValues(it.speed, it.accel, spec.flowRatio, spec.retractMm) }
        cell.startsWith("post ") -> spec.strings!!.let { PathValues(it.speed, it.accel, spec.flowRatio, it.retractBefore(cell.removePrefix("post ").toInt() - 1, spec.retractMm)) }
        cell.startsWith("adhesion:base ") -> spec.adhesion
        cell.startsWith("base ") -> spec.frame
        cell.startsWith("deck ") -> spec.bridges!!.let { PathValues(it.speed, it.accel, it.flows[cell.removePrefix("deck ").toInt() - 1], spec.retractMm) }
        cell == "adhesion:wave spine" || cell == "adhesion:wave gauge" || cell.startsWith("adhesion:wave label ") -> spec.adhesion
        cell == "wave spine" || cell == "wave gauge" || cell.startsWith("wave label ") -> spec.frame
        // a wave bead at its own section and speed (flow ratio 1: its filament per mm is the bead's section)
        cell.startsWith("waves ") -> spec.waves!!.let { PathValues(it.waveSpeed, it.accel, 1.0, spec.retractMm) }
        cell.startsWith("as laid ") -> spec.waves!!.let { PathValues(it.lineSpeed, it.accel, it.lineFlow, spec.retractMm) }
        cell == "post" -> spec.frame
        else -> error("no cell '$cell' in the specification")
    }

    /**
     * Extrusion moves inside cells (`; CELL: <label>` .. `; CELL END`) with the state they ran in.
     * Extrusion outside a cell is the machine's own start and end templates (a prime line), except
     * between the first cell and the last: that is a path the specification does not have, and it is
     * returned under the cell name "(none)". Relative extrusion (M83), as plymeld writes.
     */
    /** [gcode] with every Z (the moves' and the layer comments') lowered by [shiftUm] µm; unchanged when it is 0. */
    fun unshift(gcode: String, shiftUm: Long): String {
        if (shiftUm == 0L) return gcode
        fun z(v: String) = String.format(java.util.Locale.ROOT, "%.3f", v.toDouble() - shiftUm / 1000.0).trimEnd('0').trimEnd('.')
        val move = Regex("""^(G[01]\b[^;]*?\sZ)(-?\d*\.?\d+)""")
        val layer = Regex("""^(;Z:|; Z_HEIGHT:)\s*(-?\d*\.?\d+)""")
        return gcode.lineSequence().joinToString("\n") { l ->
            move.find(l)?.let { m -> l.replaceRange(m.range, m.groupValues[1] + z(m.groupValues[2])) }
                ?: layer.find(l)?.let { m -> l.replaceRange(m.range, m.groupValues[1] + z(m.groupValues[2])) } ?: l
        }
    }

    private fun parse(gcode: String, tool: Int): List<Move> {
        val inCells = ArrayList<Move>()
        val outside = ArrayList<Pair<Int, Move>>()     // (cells seen before it, move)
        var cellsClosed = 0
        var cell: String? = null
        var x = Double.NaN; var y = Double.NaN; var zUm = 0L
        var f = 0.0; var accel = Double.NaN; var fan = 0.0
        val temps = HashMap<Int, Int>()
        // by tool: the temperature last waited for (M109), dropped when an M104 sets another
        val reached = HashMap<Int, Int>()
        var curTool = 0
        var layer = -1
        var layerZUm = 0L
        var width = Double.NaN
        var path = Path(); var pathWidth = Double.NaN; var pathOpen = false
        for (raw in gcode.lineSequence()) {
            val line = raw.trim()
            if (line.startsWith(";LAYER_CHANGE") || line.startsWith("; CHANGE_LAYER")) { layer++; continue }
            // the layer's own height (its top), as the layer change states it: a move may print at its own height on it
            layerZOf(line)?.let { layerZUm = it; continue }
            if (line.startsWith("; CELL: ")) { cell = line.removePrefix("; CELL: ").trim(); width = Double.NaN; continue }
            if (line == "; CELL END") { cell = null; cellsClosed++; continue }
            // the width the g-code declares for the path that follows (a cell's own: none carried over from the last cell)
            when {
                line.startsWith("; LINE_WIDTH:") -> { width = line.removePrefix("; LINE_WIDTH:").trim().toDouble(); continue }
                line.startsWith(";WIDTH:") -> { width = line.removePrefix(";WIDTH:").trim().toDouble(); continue }
            }
            val code = line.substringBefore(';').trim()
            if (code.isEmpty()) continue
            val words = code.split(Regex("\\s+"))
            fun num(letter: Char) = words.drop(1).firstOrNull { it.isNotEmpty() && it[0] == letter }?.substring(1)?.toDouble()
            when (words[0]) {
                "G0", "G1" -> {
                    num('F')?.let { f = it }
                    val nx = num('X') ?: x; val ny = num('Y') ?: y
                    num('Z')?.let { zUm = Math.round(it * 1000) }
                    val e = num('E') ?: 0.0
                    val len = if (x.isNaN()) 0.0 else Math.hypot(nx - x, ny - y)
                    if (len > 0 && e <= 0) pathOpen = false
                    if (e > 0 && len > 0) {
                        if (!pathOpen || width != pathWidth) { path = Path(); pathWidth = width; pathOpen = true }
                        path.mostPerMm = maxOf(path.mostPerMm, e / len)
                        val mv = Move(cell ?: "(none)", zUm, len, e, f, accel, temps[tool], fan, layer, width, reached[tool], layerZUm, path)
                        if (cell != null) inCells += mv else outside += cellsClosed to mv
                    }
                    x = nx; y = ny
                }
                "M204" -> num('S')?.let { accel = it }
                "SET_VELOCITY_LIMIT" -> words.firstOrNull { it.startsWith("ACCEL=") }?.let { accel = it.removePrefix("ACCEL=").toDouble() }
                "M104", "M109" -> { val t = num('T')?.toInt() ?: curTool; num('S')?.let { c ->
                    temps[t] = c.toInt()
                    if (words[0] == "M109") reached[t] = c.toInt() else if (reached[t] != c.toInt()) reached.remove(t)
                } }
                "M106" -> fan = (num('S') ?: 255.0) / 255 * 100
                "M107" -> fan = 0.0
                else -> if (words[0].length >= 2 && words[0][0] == 'T' && words[0].substring(1).all { it.isDigit() }) curTool = words[0].substring(1).toInt()
            }
        }
        // outside every cell but after the first one closed and before the last one closed: inside the plate
        return inCells + outside.filter { (closed, _) -> closed in 1 until cellsClosed }.map { it.second }
    }

    /** A layer change's stated height (µm), from `;Z:` or `; Z_HEIGHT:`, or null (not such a line). */
    private fun layerZOf(line: String): Long? = when {
        line.startsWith(";Z:") -> line.removePrefix(";Z:")
        line.startsWith("; Z_HEIGHT:") -> line.removePrefix("; Z_HEIGHT:")
        else -> null
    }?.trim()?.toDoubleOrNull()?.let { Math.round(it * 1000) }

    private fun box(b: DoubleArray) = "x ${fmt(b[0], 1)}..${fmt(b[2], 1)}, y ${fmt(b[1], 1)}..${fmt(b[3], 1)}"

    private fun fmt(v: Double, d: Int = 0) = String.format(java.util.Locale.ROOT, "%.${d}f", v)
}
