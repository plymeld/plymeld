package plymeld.check

import io.kotest.assertions.withClue
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.collections.shouldNotBeEmpty
import io.kotest.matchers.ints.shouldBeGreaterThan
import io.kotest.matchers.doubles.plusOrMinus
import io.kotest.matchers.shouldBe
import io.kotest.matchers.shouldNotBe
import plymeld.core.Feature
import plymeld.core.Planner
import plymeld.core.WaveFronts
import plymeld.core.calibrate.CalibrationCheck
import plymeld.core.calibrate.CalibrationPlate
import plymeld.core.calibrate.CalibrationSpec
import plymeld.core.calibrate.PathValues
import plymeld.core.calibrate.PlateGeometry
import plymeld.core.calibrate.Waves
import plymeld.geom.Polygon
import plymeld.geom.Booleans
import plymeld.model.Context
import plymeld.model.SliceSettings

/**
 * The filament plate's wave shelves (Waves): the plate as generated passes its read-back check, which catches the waved
 * shelves laid as laid, the gauges left uncut, their up-steps as wide as their steps down or left out, a control laid where
 * the spec gives none, and the plate read against shelves of other reaches (a reference independent of the plate: the
 * check's own figures); with every shelf's control, none, or some; and the waved shelves' beads are the ones a slice lays
 * for the same spine and shelves (the planner's wave overhang, through the one generator), with the control that a plate
 * grown at another spacing is not, laid path by path as the slice's g-code lays them (order, direction, joins, filament, speed,
 * acceleration, retractions, and lifts), with the control that fronts all laid the same way are not; and the layers above them are the ones a slice lays over those beads: the same paths
 * in the same order and direction, at the speeds (slow over the waves), accelerations, and filament the g-code of a sliced
 * model gives them, the travels between them retracted and lifted alike, their fill crossing from layer to layer
 * and their loops' starts off the shelves, with the control that concentric rings are not.
 */
class WaveShelvesTest : StringSpec({
    // wave overhangs on (the test plan lays undersides as laid), support off (the planner grows waves whatever their reach)
    val setup = testSetup("plan.mechanism.adhesion.prime.enabled" to false, "plan.faces.under.technique" to "wave_overhang")
    val s = SliceSettings.of(setup, Context(0))
    val h = 200L; val w = 440L
    val bands = CalibrationSpec.bands(195, 205, 5, 50.0 to 100.0, h, 2_400, 600)
    // the shelves' own conditions (a slice's wave overhangs'), unlike their band's (band 2: 200 C, fan 100 %), so the plate
    // switches to them for the shelves
    val SHELF_C = 203; val SHELF_FAN = 70.0
    // every shelf with its control unless [controls] says otherwise (the plates' own default is none: tested below)
    fun waves(depths: LongArray, params: WaveFronts.Params = WaveFronts.overhangParams(s), tempC: Int = SHELF_C, fanPct: Double = SHELF_FAN,
              controls: BooleanArray = BooleanArray(depths.size) { true }, band: Int = 1, job: SliceSettings = s, layers: Int = 3) =
        Waves(depths, band, layers, 5, params, s.waveLineAreaMm2, s.waveSpeed, s.nozzleDiameterUm, 30.0, s.flowRatio * s.bridgeFlow, job, plymeld.gcode.KlipperWriter(job, emptyMap(), "").accelOfFeature(Feature.WAVE.label), tempC, fanPct, controls)
    fun specOf(wv: Waves, firstLayerUm: Long = h) = CalibrationSpec(0, "test", bands, h, w, 1.75,
        adhesion = PathValues(40.0, 5000.0, 1.0, 0.8), frame = PathValues(100.0, 5000.0, 1.0, 0.8),
        melt = null, flowRatio = 1.0, retractMm = 0.8, originXUm = 100_000, originYUm = 100_000, waves = wv, firstLayerUm = firstLayerUm)
    val depths = longArrayOf(4_000, 8_000, 12_000)
    val spec = specOf(waves(depths))
    val plate = CalibrationPlate(spec)
    val text = plate.gcode(s, setup.foreignTemplateVars, "test")

    "the plate as generated passes its check, with a waved and an as-laid shelf per depth and a gauge of whole steps" {
        CalibrationCheck.check(spec, text).shouldBeEmpty()
        for (k in 1..depths.size) { text.contains("; CELL: waves $k") shouldBe true; text.contains("; CELL: as laid $k") shouldBe true }
        // band 2's top three read layers: from layer 25 (its read part to z 5.6 mm, 28 layers, less 3); its gauge
        // from the bed (no bases here) to there in steps of 5 layers: 5 whole steps
        spec.waves!!.firstLayer(bands, h) shouldBe 25
        spec.waves!!.steps(bands, h, 0) shouldBe 5
    }

    "control: the waved shelves laid as laid are caught" {
        CalibrationCheck.check(spec, CalibrationPlate(spec, without = setOf("nowaves")).gcode(s, setup.foreignTemplateVars, "test")).shouldNotBeEmpty()
    }

    "control: the gauges left uncut are caught" {
        CalibrationCheck.check(spec, CalibrationPlate(spec, without = setOf("gaugeflat")).gcode(s, setup.foreignTemplateVars, "test"))
            .any { it.contains("wave gauge") } shouldBe true
    }

    /** Each extruding move of [g] (mm, on the bed): its cell, the layer's z (µm), its ends, and the temperature and fan (%) it ran at. */
    class Mv(val cell: String, val zUm: Long, val x0: Double, val y0: Double, val x1: Double, val y1: Double, val tempC: Int?, val fanPct: Double)
    fun moves(g: String): List<Mv> {
        val out = ArrayList<Mv>()
        var cell = ""; var z = 0L; var x = 0.0; var y = 0.0; var t: Int? = null; var fan = 0.0
        for (raw in g.lines()) {
            val l = raw.trim()
            if (l.startsWith("; CELL: ")) { cell = l.removePrefix("; CELL: "); continue }
            if (l == "; CELL END") { cell = ""; continue }
            val c = l.substringBefore(';').trim()
            fun v(ch: Char) = Regex("(?:^|\\s)$ch(-?[0-9.]+)").find(c)?.groupValues?.get(1)?.toDouble()
            when {
                c.startsWith("M104") || c.startsWith("M109") -> v('S')?.let { t = Math.round(it).toInt() }
                c.startsWith("M106") -> v('S')?.let { fan = it * 100 / 255 }
                c.startsWith("M107") -> fan = 0.0
                c.startsWith("G1 ") || c.startsWith("G0 ") -> {
                    v('Z')?.let { z = Math.round(it * 1000) }
                    val nx = v('X') ?: x; val ny = v('Y') ?: y; val e = v('E')
                    if (e != null && e > 0 && (nx != x || ny != y) && cell.isNotEmpty()) out += Mv(cell, z, x, y, nx, ny, t, fan)
                    x = nx; y = ny
                }
            }
        }
        return out
    }
    /** The x range (mm) of [cell]'s moves in [ms] (the lines' centers). */
    fun xRange(ms: List<Mv>, cell: String) = ms.filter { it.cell == cell }.let { c -> c.minOf { minOf(it.x0, it.x1) } to c.maxOf { maxOf(it.x0, it.x1) } }

    "the gauges read up too: above the shelves' underside narrower (the shoulder their 0), two steps; controls: as wide, or ending at the underside, are caught" {
        val wv = spec.waves!!
        val first = wv.firstLayer(bands, h)
        Waves.UP_STEPS shouldBe Waves.MIN_STEPS
        wv.gaugeEnd(bands, h) shouldBe first + Waves.UP_STEPS * wv.stepLayers
        // the gauges' widths below and above the underside, from the g-code: one gauge's x extent on a layer
        val ms = moves(text)
        fun width(z: Long): Double { val g = ms.filter { it.cell == "wave gauge" && it.zUm == z }.sortedBy { minOf(it.x0, it.x1) }
            val first1 = g.takeWhile { minOf(it.x0, it.x1) <= minOf(g[0].x0, g[0].x1) + 2.5 }
            return first1.maxOf { maxOf(it.x0, it.x1) } - first1.minOf { minOf(it.x0, it.x1) } }
        val below = width(first * h); val above = width((first + 1) * h)
        withClue("below $below, above $above") { (below - above) shouldBe (1.0 plusOrMinus 0.01) }
        // the up-steps rise above the shelves' top (3 layers) to their own: 10 layers above the underside
        ms.filter { it.cell == "wave gauge" }.maxOf { it.zUm } shouldBe (first + Waves.UP_STEPS * wv.stepLayers) * h
        for ((c, what) in listOf("gaugewide" to "narrower above it", "gaugedown" to "wave gauges, not"))
            withClue(c) { CalibrationCheck.check(spec, CalibrationPlate(spec, without = setOf(c)).gcode(s, setup.foreignTemplateVars, "test")).any { it.contains(what) } shouldBe true }
    }

    "controls can be left out: none (the plates' default), or some; a control laid where the spec gives none is caught" {
        val none = specOf(waves(depths, controls = BooleanArray(depths.size)))
        val noneText = CalibrationPlate(none).gcode(s, setup.foreignTemplateVars, "test")
        CalibrationCheck.check(none, noneText).shouldBeEmpty()
        for (k in 1..depths.size) { noneText.contains("; CELL: waves $k") shouldBe true; noneText.contains("; CELL: as laid $k") shouldBe false }
        // narrower: each pair the waved shelf and its gauge only
        val b0 = CalibrationPlate(spec).bounds(); val b1 = CalibrationPlate(none).bounds()
        withClue("all ${b0.toList()}, none ${b1.toList()}") { ((b0[2] - b0[0]) - (b1[2] - b1[0])) shouldBe depths.size * (PlateGeometry.shelfGap + PlateGeometry.shelfW) }
        // some: a control at 8 mm only
        val some = specOf(waves(depths, controls = booleanArrayOf(false, true, false)))
        val someText = CalibrationPlate(some).gcode(s, setup.foreignTemplateVars, "test")
        CalibrationCheck.check(some, someText).shouldBeEmpty()
        someText.contains("; CELL: as laid 2") shouldBe true
        someText.contains("; CELL: as laid 1") shouldBe false; someText.contains("; CELL: as laid 3") shouldBe false
        // controls: every control laid where the spec gives some none; the plate with controls read as one without
        for (sp in listOf(none, some)) withClue(sp.waves!!.controls.toList()) {
            CalibrationCheck.check(sp, CalibrationPlate(sp, without = setOf("wavecontrol")).gcode(s, setup.foreignTemplateVars, "test")).any { it.contains("no control") } shouldBe true
        }
        CalibrationCheck.check(none, text).any { it.contains("no control") } shouldBe true
        // a pair without a control has no C: its W swapped for a C is caught
        CalibrationCheck.check(none, CalibrationPlate(none, without = setOf("wavemark")).gcode(s, setup.foreignTemplateVars, "test")).any { it.contains("'wave label 1': not the labels") } shouldBe true
    }

    "the shelves on the plate's last band: the gauges' up-steps rise above the bands' top, the plate that much taller, and it passes its check" {
        val top = specOf(waves(depths, band = bands.size - 1))
        top.topUm shouldBe (top.waves!!.gaugeEnd(bands, h) * h)
        withClue("${top.topUm} over ${top.bandsTopUm}") { (top.topUm > top.bandsTopUm) shouldBe true }
        val g = CalibrationPlate(top).gcode(s, setup.foreignTemplateVars, "test")
        CalibrationCheck.check(top, g).shouldBeEmpty()
        // above the bands' top only the gauges
        moves(g).filter { it.zUm > top.bandsTopUm }.map { it.cell.removePrefix("adhesion:") }.toSet() shouldBe setOf("wave gauge")
    }

    "the pairs read as groups: each pair on a spine piece of its own, its shelves and gauge close together, more than three times that gap between pairs (control: as close, one spine)" {
        fun gaps(g: String): Pair<List<Double>, List<Double>> {
            val ms = moves(g)
            val first = spec.waves!!.firstLayer(bands, h)
            val shelfZ = (first + 1) * h; val gaugeZ = first * h
            val within = ArrayList<Double>(); val between = ArrayList<Double>()
            // the gauges on the layer under the shelves, clustered along x
            val gs = ms.filter { it.cell == "wave gauge" && it.zUm == gaugeZ }.sortedBy { minOf(it.x0, it.x1) }
            val clusters = ArrayList<MutableList<Mv>>()
            for (m in gs) { val last = clusters.lastOrNull(); if (last != null && minOf(m.x0, m.x1) <= last.maxOf { maxOf(it.x0, it.x1) } + 1.0) last += m else clusters += mutableListOf(m) }
            clusters.size shouldBe depths.size
            val atShelf = ms.filter { it.zUm == shelfZ }
            for (k in 1..depths.size) {
                val wv = xRange(atShelf, "waves $k"); val c = xRange(atShelf, "as laid $k")
                val g0 = clusters[k - 1].minOf { minOf(it.x0, it.x1) }; val g1 = clusters[k - 1].maxOf { maxOf(it.x0, it.x1) }
                // edge to edge, the lines' centers each half a line in from them (the same line on both sides of a gap: no correction)
                within += g0 - wv.second; within += c.first - g1
                if (k < depths.size) between += xRange(atShelf, "waves ${k + 1}").first - c.second
            }
            return within to between
        }
        val (within, between) = gaps(text)
        withClue("within ${within}, between $between") { between.all { b -> b > 3 * within.max() } shouldBe true }
        // each pair on a spine piece of its own: on the gauges' layer the spine's lines leave a gap between each pair and the next
        fun spinePieces(g: String): Int {
            val gaugeZ = spec.waves!!.firstLayer(bands, h) * h
            val sp = moves(g).filter { it.cell == "wave spine" && it.zUm == gaugeZ }.map { minOf(it.x0, it.x1) to maxOf(it.x0, it.x1) }.sortedBy { it.first }
            var n = 0; var end = Double.NEGATIVE_INFINITY
            for ((a, b) in sp) { if (a > end + 1.0) n++; end = maxOf(end, b) }
            return n
        }
        spinePieces(text) shouldBe depths.size
        // control: the pairs as close as a pair's own: the gaps between no wider than within, and the check catches it
        val close = CalibrationPlate(spec, without = setOf("wavepairgap")).gcode(s, setup.foreignTemplateVars, "test")
        val (w2, b2) = gaps(close)
        withClue("within $w2, between $b2") { b2.all { b -> b > 3 * w2.max() } shouldBe false }
        spinePieces(close) shouldBe 1
        CalibrationCheck.check(spec, close).any { it.contains("wave pair 2 starts") } shouldBe true
    }

    "every pair is labeled on the base in front of it: its reach, W before the waved shelf, C before the control (controls: left out, swapped, another reach)" {
        val ms = moves(text)
        val atShelf = ms.filter { it.zUm == (spec.waves!!.firstLayer(bands, h) + 1) * h }
        for (k in 1..depths.size) {
            val lb = ms.filter { it.cell == "adhesion:wave label $k" || it.cell == "wave label $k" }
            withClue("pair $k's labels") { lb.shouldNotBeEmpty() }
            // within the pair's width (its waved shelf's left edge to its control's right), in front of its gauge
            val a = xRange(atShelf, "waves $k").first - 0.5; val b = xRange(atShelf, "as laid $k").second + 0.5
            withClue("pair $k's labels within x $a..$b") { lb.all { minOf(it.x0, it.x1) >= a && maxOf(it.x0, it.x1) <= b } shouldBe true }
            val gaugeFront = ms.filter { it.cell == "wave gauge" }.minOf { minOf(it.y0, it.y1) }
            lb.all { maxOf(it.y0, it.y1) < gaugeFront } shouldBe true
        }
        for ((c, what) in listOf("wavelabel" to "no 'wave label 1' cell", "wavemark" to "'wave label 1': not the labels", "wavereach" to "'wave label 1': not the labels"))
            withClue(c) { CalibrationCheck.check(spec, CalibrationPlate(spec, without = setOf(c)).gcode(s, setup.foreignTemplateVars, "test")).any { it.contains(what) } shouldBe true }
    }

    "the shelves print at their own conditions (a slice's wave overhangs'), the band's around them; control: at the band's is caught" {
        val ms = moves(text)
        val own = spec.waves!!.ownLayers(bands, h).map { (it + 1) * h }.toSet()
        val shelfCells = ms.filter { it.zUm in own && (it.cell.startsWith("waves ") || it.cell.startsWith("as laid ") || it.cell.startsWith("wave shelf ") || it.cell == "wave spine" || it.cell == "wave gauge") }
        shelfCells.shouldNotBeEmpty()
        withClue(shelfCells.map { "${it.cell} ${it.tempC} ${it.fanPct}" }.distinct()) { shelfCells.all { it.tempC == SHELF_C && Math.abs(it.fanPct - SHELF_FAN) < 0.5 } shouldBe true }
        // the post beside them on the same layers, and the layer after, at the band's (200 C, fan 100 %)
        val post = ms.filter { it.cell == "post" && (it.zUm in own || it.zUm == own.max() + h) }
        post.shouldNotBeEmpty()
        post.filter { it.zUm in own }.all { it.tempC == 200 && Math.abs(it.fanPct - 100.0) < 0.5 } shouldBe true
        CalibrationCheck.check(spec, CalibrationPlate(spec, without = setOf("waveband")).gcode(s, setup.foreignTemplateVars, "test")).any { it.contains("the wave shelves (z") } shouldBe true
        // shelves whose conditions are their band's: no switch, and the plate still passes
        val same = specOf(waves(depths, tempC = 200, fanPct = 100.0))
        CalibrationCheck.check(same, CalibrationPlate(same).gcode(s, setup.foreignTemplateVars, "test")).shouldBeEmpty()
    }

    "control: the plate read against shelves of other reaches is caught" {
        CalibrationCheck.check(specOf(waves(longArrayOf(4_000, 8_000, 13_000))), text).any { it.contains("in front of the spine") } shouldBe true
    }

    "too few gauge steps under the shelves is refused" {
        // band 1's top three layers: 13 layers up less 3, two steps of 5 layers; at 6-layer steps, one
        val r = runCatching { CalibrationSpec(0, "test", bands, h, w, 1.75, adhesion = PathValues(40.0, 5000.0, 1.0, 0.8), frame = PathValues(100.0, 5000.0, 1.0, 0.8),
            melt = null, flowRatio = 1.0, retractMm = 0.8, originXUm = 0, originYUm = 0,
            waves = Waves(depths, 0, 3, 6, WaveFronts.overhangParams(s), s.waveLineAreaMm2, s.waveSpeed, s.nozzleDiameterUm, 30.0, 1.0, s, 5000.0, SHELF_C, SHELF_FAN)) }
        r.isFailure shouldBe true
        // control: at 5-layer steps the same band has two, and is taken
        runCatching { CalibrationSpec(0, "test", bands, h, w, 1.75, adhesion = PathValues(40.0, 5000.0, 1.0, 0.8), frame = PathValues(100.0, 5000.0, 1.0, 0.8),
            melt = null, flowRatio = 1.0, retractMm = 0.8, originXUm = 0, originYUm = 0,
            waves = Waves(depths, 0, 3, 5, WaveFronts.overhangParams(s), s.waveLineAreaMm2, s.waveSpeed, s.nozzleDiameterUm, 30.0, 1.0, s, 5000.0, SHELF_C, SHELF_FAN)) }.isSuccess shouldBe true
    }

    "a waved shelf's joined fronts are one path, separate ones a path each, with no retraction between fronts either way (control: all laid the same way, a retraction per front)" {
        val p = WaveFronts.overhangParams(s)
        val apart = specOf(waves(depths, WaveFronts.Params(p.spacingUm, p.overlapUm, p.minNeckUm, p.minAreaMm2, beadUm = p.beadUm, joined = false)))
        val each = CalibrationPlate(apart).gcode(s, setup.foreignTemplateVars, "test")
        /** Shelf 1's waves in [g]: their paths, and the retractions from the first's start to the control's. */
        fun count(g: String): Pair<Int, Int> {
            val part = g.substring(g.indexOf("; CELL: waves 1\n"), g.indexOf("; CELL: as laid 1\n"))
            return Regex("; CELL: waves 1\n").findAll(part).count() to Regex("(?m)^G1 .*E-[0-9.]+").findAll(part).count()
        }
        // 4 mm out at a 0.35 mm spacing after the first front's 0.3 mm: 12 fronts
        val (one, inside) = count(text); val (many, between) = count(each)
        one shouldBe 1; many shouldBe 12
        val oneWay = CalibrationPlate(apart, without = setOf("wavesoneway")).gcode(s, setup.foreignTemplateVars, "test")
        val (alone, each2) = count(oneWay)
        alone shouldBe 12
        withClue("the retractions: joined $inside, separate $between, all one way $each2") { (inside <= 1) shouldBe true; (between <= 1) shouldBe true; (each2 >= 11) shouldBe true }
        CalibrationCheck.check(apart, oneWay).any { it.contains("laid the same way as the one before") } shouldBe true
        CalibrationCheck.check(apart, each).shouldBeEmpty()
    }

    "each waved front lays its strip's plastic; control: read against another spacing, whose strips would carry less, is caught" {
        val p = WaveFronts.overhangParams(s)
        val wider = specOf(waves(depths, WaveFronts.Params(p.spacingUm + 60, p.overlapUm, p.minNeckUm, p.minAreaMm2, beadUm = p.beadUm, joined = p.joined)))
        CalibrationCheck.check(wider, text).any { it.contains("on a strip") } shouldBe true
        CalibrationCheck.check(spec, text).none { it.contains("on a strip") } shouldBe true
    }

    "the waved shelves' beads are the ones a slice of the same spine and shelves lays (control: another spacing's are not)" {
        val (shelves, spine) = plate.waveInputs()
        fun placed(b: LongArray) = Polygon(longArrayOf(b[0] + 100_000, b[1] + 100_000, b[2] + 100_000, b[1] + 100_000, b[2] + 100_000, b[3] + 100_000, b[0] + 100_000, b[3] + 100_000))
        val wv = spec.waves!!
        val first = wv.firstLayer(bands, h)
        val n = first + wv.shelfLayers
        val tops = LongArray(n) { (it + 1) * h }
        // the spine's pieces from the bed; on the shelves' layers the pieces and the waved shelves as one outline each pair
        val withShelves = Booleans.unionPositive(spine.map(::placed) + shelves.map(::placed))
        val model = List(n) { j -> if (j < first) spine.map(::placed) else withShelves }
        val layers = Planner.plan(s, model, tops)
        val sliced = layers[first].paths.filter { it.feature == Feature.WAVE }.map { it.xy }
        fun key(xy: LongArray): List<Long> {
            val pts = (0 until xy.size / 2).map { xy[2 * it] to xy[2 * it + 1] }
            val a = pts.flatMap { listOf(it.first, it.second) }; val b = pts.reversed().flatMap { listOf(it.first, it.second) }
            return if (a.toString() <= b.toString()) a else b
        }
        val laid = plate.waveBeads().flatten()
        withClue("the slice lays waves on the shelves' first layer") { sliced.size shouldBeGreaterThan 0 }
        withClue("${laid.size} beads on the plate, ${sliced.size} in the slice") { laid.map(::key).sortedBy { it.toString() } shouldBe sliced.map(::key).sortedBy { it.toString() } }
        // control: the plate grown at another spacing lays other beads
        val p = WaveFronts.overhangParams(s)
        val other = CalibrationPlate(specOf(waves(depths, WaveFronts.Params(p.spacingUm + 50, p.overlapUm, p.minNeckUm, p.minAreaMm2, beadUm = p.beadUm, joined = p.joined))))
        other.waveBeads().flatten().map(::key).sortedBy { it.toString() } shouldNotBe sliced.map(::key).sortedBy { it.toString() }
    }

    /** The shelves, each with its control, back to the spine's back (x0, y0, x1, y1, on the plate). */
    val shelfBoxes = depths.indices.flatMap { k -> listOf(true, false).map { waved -> val (a, b) = plate.shelfX(k, waved); longArrayOf(a, plate.shelfTip(k), b, plate.waveSpineY + PlateGeometry.waveSpineD) } }
    /**
     * The g-code of a job that slices the spine and shelves as a model (a mesh of boxes, through the incremental slicer: the
     * planner, the slow layers over the waves, and the writer), with [setup]'s settings but the plate's two differences: no
     * cooling slow-down (a whole job's) and no arcs (an exact program writes none).
     */
    fun slicedModel(vararg extra: Pair<String, Any>): String {
        val wv = spec.waves!!; val z0 = wv.firstLayer(bands, h) * h; val z1 = z0 + wv.shelfLayers * h
        val c = ArrayList<Float>()
        fun box(b: LongArray, lo: Long, hi: Long) {
            val v = listOf(0 to 1, 2 to 1, 2 to 3, 0 to 3).flatMap { (i, j) -> listOf(lo, hi).map { zz -> floatArrayOf((b[i] + 100_000) / 1000f, (b[j] + 100_000) / 1000f, zz / 1000f) } }
            // corners 0, 2, 4, 6 at the bottom (counterclockwise from above), 1, 3, 5, 7 over them
            for (t in listOf(0, 4, 2, 0, 6, 4, 1, 3, 5, 1, 5, 7, 0, 2, 3, 0, 3, 1, 2, 4, 5, 2, 5, 3, 4, 6, 7, 4, 7, 5, 6, 0, 1, 6, 1, 7)) v[t].forEach(c::add)
        }
        plate.waveInputs().second.forEach { box(it, 0, z1) }
        shelfBoxes.forEach { box(it, z0, z1) }
        val soup = plymeld.mesh.TriangleSoup(c.toFloatArray(), c.size / 9)
        return java.io.StringWriter().also { plymeld.core.IncrementalSlicer(listOf(soup), "test").slice(testSetup("plan.mechanism.adhesion.prime.enabled" to false,
            "plan.faces.under.technique" to "wave_overhang", "hardware.machine.tm.firmware.arcs" to false, "hardware.filament.test-pla.cooling.slowdown.enabled" to false, *extra), it) }.toString()
    }
    /** The layers of the spine and shelves as a slice plans them (the whole model planned, as a job is, not the plate's own call); [slicedUpper]: those above the shelves' first, low to high. */
    fun slicedModelLayers(): List<plymeld.core.LayerPlanOut> {
        val boxes = shelfBoxes
        fun placed(b: LongArray) = Polygon(longArrayOf(b[0] + 100_000, b[1] + 100_000, b[2] + 100_000, b[1] + 100_000, b[2] + 100_000, b[3] + 100_000, b[0] + 100_000, b[3] + 100_000))
        val spine = plate.waveInputs().second.map(::placed)
        val both = Booleans.unionPositive(spine + boxes.map(::placed))
        val wv = spec.waves!!; val first = wv.firstLayer(bands, h); val n = first + wv.shelfLayers
        return Planner.plan(s, List(n) { if (it < first) spine else both }, LongArray(n) { (it + 1) * h })
    }
    fun slicedUpper(): List<plymeld.core.LayerPlanOut> = slicedModelLayers().takeLast(spec.waves!!.shelfLayers - 1)
    /**
     * One path as a file lays it: its feature, its points (mm) in the order laid, each segment's feed rate (mm/min) and acceleration,
     * its filament, and whether the travel into it retracted and lifted (the first path's on a layer, reached from whatever
     * was printed before the layer, left out: null).
     */
    data class Laid(val feature: String, val pts: List<String>, val f: List<String>, val accel: List<String>, val e: List<String>, val retracted: Boolean?, val lifted: Boolean?, val width: String)
    /** The paths of the layer whose top is [zMm] in [g], in order; [cells]: only those in cells starting so (a plate), else all. */
    fun laid(g: String, zMm: String, cells: String?): List<Laid> {
        val out = ArrayList<Laid>()
        var z = ""; var feature = ""; var f = ""; var a = ""; var x = ""; var y = ""; var cell = ""
        var pts = ArrayList<String>(); var es = ArrayList<String>(); var pf = ArrayList<String>(); var pa = ArrayList<String>(); var pc = false; var pfe = ""; var width = ""; var pw = ""
        var pulled = false; var up = false; var pr = false; var pl = false
        fun end() { if (pts.isNotEmpty() && pc) out += Laid(pfe, pts, pf, pa, es, if (out.isEmpty()) null else pr, if (out.isEmpty()) null else pl, pw); pts = ArrayList(); es = ArrayList(); pf = ArrayList(); pa = ArrayList() }
        for (raw in g.lineSequence()) {
            val l = raw.trim()
            if (l.startsWith("; CELL: ")) { end(); cell = l.removePrefix("; CELL: ") }
            Regex("^; FEATURE: (.*)|^;TYPE:(.*)").find(l)?.let { feature = it.groupValues[1] + it.groupValues[2] }
            Regex("^(?:;WIDTH:|; LINE_WIDTH:) ?(.*)").find(l)?.let { width = it.groupValues[1].trim() }
            Regex("^(?:;Z:|; Z_HEIGHT: ?)(.*)").find(l)?.let { end(); z = it.groupValues[1].trim() }
            Regex("ACCEL=(\\S+)|^M204 S(\\S+)").find(l)?.let { a = it.groupValues[1] + it.groupValues[2] }
            val c = l.substringBefore(';').trim(); if (!c.startsWith("G1 ")) continue
            fun v(ch: Char) = Regex(" $ch(-?[0-9.]+)").find(c)?.groupValues?.get(1)
            v('F')?.let { f = it }
            if (v('E')?.startsWith("-") == true) pulled = true
            v('Z')?.let { zz -> if (z.isNotEmpty() && zz.toDouble() > z.toDouble() + 1e-6) up = true }
            val nx = v('X') ?: x; val ny = v('Y') ?: y; val e = v('E')
            if (e != null && !e.startsWith("-") && (nx != x || ny != y)) {
                if (pts.isEmpty()) { pts.add("$x $y"); pfe = feature; pw = width; pc = z == zMm && (cells == null || cell.startsWith(cells)); pr = pulled; pl = up; pulled = false; up = false }
                pts.add("$nx $ny"); es.add(e); pf.add(f); pa.add(a)
            } else if (nx != x || ny != y || c.contains(" Z") || e != null) end()
            x = nx; y = ny
        }
        end()
        return out
    }

    "the waves are laid as a slice lays them, joined and separate: each shelf's paths in the same order and direction, joins, filament, speed, acceleration, retractions, and lifts (control: fronts all laid the same way are not)" {
        for (fronts in listOf("joined", "separate")) withClue(fronts) {
            val base = arrayOf<Pair<String, Any>>("plan.mechanism.adhesion.prime.enabled" to false, "plan.faces.under.technique" to "wave_overhang", "plan.technique.wave_overhang.fronts" to fronts)
            val js = SliceSettings.of(testSetup(*base), Context(0))
            val wv = waves(depths, WaveFronts.overhangParams(js), controls = BooleanArray(depths.size), job = js); val sp = specOf(wv)
            val p = CalibrationPlate(sp)
            // the whole model planned as a job is, the shelves' first layer written by the writer's own rules, no cooling slow-down
            val model = p.shelfModel(); val first = wv.firstLayer(bands, h)
            val layer = Planner.plan(js, model, LongArray(model.size) { (it + 1) * h })[first]
            val plain = SliceSettings.of(testSetup(*base, "hardware.machine.tm.firmware.arcs" to false, "hardware.filament.test-pla.cooling.slowdown.enabled" to false), Context(0))
            val steps = ArrayList<plymeld.program.Step>()
            steps += plymeld.program.LayerStart(0, layer.topZUm - h, h)
            steps += plymeld.program.Extrude("Inner wall", longArrayOf(50_000, 50_000, 60_000, 50_000), false, layer.topZUm - h, w, h)
            steps += plymeld.program.LayerStart(1, layer.topZUm, h); for (q in layer.paths) steps += plymeld.core.Scarf.extrudes(q, layer.topZUm, 0)
            val slice = java.io.StringWriter().also { plymeld.gcode.KlipperWriter(plain, setup.foreignTemplateVars, "test")
                .write(plymeld.program.PrintProgram(steps, listOf(plymeld.program.PrintObject("t", doubleArrayOf(0.0, 0.0, 1.0, 0.0, 1.0, 1.0), 0.5, 0.5))), it) }.toString()
            val z = java.math.BigDecimal(layer.topZUm).movePointLeft(3).stripTrailingZeros().toPlainString()
            // a shelf's own paths, the travel into its first (from elsewhere on the layer) left out
            fun own(ps: List<Laid>) = ps.mapIndexed { i, l -> if (i == 0) l.copy(retracted = null, lifted = null) else l }
            val sliced = laid(slice, z, null).filter { it.feature == "Wave overhang" }
            fun of(g: String, k: Int) = own(laid(g, z, "waves ${k + 1}"))
            val g = p.gcode(js, setup.foreignTemplateVars, "test")
            val oneWay = CalibrationPlate(sp, without = setOf("wavesoneway")).gcode(js, setup.foreignTemplateVars, "test")
            for (k in depths.indices) withClue("shelf ${k + 1}") {
                val (a, b) = p.shelfX(k, true).let { (a, b) -> (a + 100_000) / 1000.0 to (b + 100_000) / 1000.0 }
                val want = own(sliced.filter { l -> l.pts.first().substringBefore(' ').toDouble() in a..b })
                want.size shouldBe (if (fronts == "joined") 1 else Math.ceil((depths[k] - wv.params.firstUm).toDouble() / wv.params.spacingUm).toInt() + 1)
                of(g, k) shouldBe want
                of(oneWay, k) shouldNotBe want
            }
            CalibrationCheck.check(sp, g).shouldBeEmpty()
        }
    }

    "the layers above the waves are a slice's of the same spine and shelves: the same paths in the same order and direction, speeds, accelerations, filament, and travels retracted and lifted (controls: rings to the middle, no cover, and usual speeds over the waves are not)" {
        val up = slicedUpper()
        up.size shouldBe 2
        // the slice's g-code for those layers: an ordinary program, slowed over the waves as the slicer slows a job's layers
        // (WaveRamp; the next test reads a whole sliced mesh), the writer's own rules on every line, no cooling slow-down
        // (a whole job's) and no arcs (an exact program writes none)
        val plain = SliceSettings.of(testSetup("plan.mechanism.adhesion.prime.enabled" to false, "plan.faces.under.technique" to "wave_overhang",
            "hardware.machine.tm.firmware.arcs" to false, "hardware.filament.test-pla.cooling.slowdown.enabled" to false), Context(0))
        val steps = ArrayList<plymeld.program.Step>()
        // a layer below them, so none is read as the object's first
        steps += plymeld.program.LayerStart(0, up[0].topZUm - h, h)
        steps += plymeld.program.Extrude("Inner wall", longArrayOf(50_000, 50_000, 60_000, 50_000), false, up[0].topZUm - h, w, h)
        val ramp = plymeld.core.WaveRamp(slicedModelLayers())
        for ((i, l) in up.withIndex()) { steps += plymeld.program.LayerStart(i + 1, l.topZUm, h)
            val out = ArrayList<plymeld.program.Step>(); for (p in l.paths) out += plymeld.core.Scarf.extrudes(p, l.topZUm, 0); ramp.lay(l.index, plain, out); steps += out }
        val slice = java.io.StringWriter().also { plymeld.gcode.KlipperWriter(plain, setup.foreignTemplateVars, "test")
            .write(plymeld.program.PrintProgram(steps, listOf(plymeld.program.PrintObject("t", doubleArrayOf(0.0, 0.0, 1.0, 0.0, 1.0, 1.0), 0.5, 0.5))), it) }.toString()
        val others = listOf("shelfrings", "shelfcover", "shelfspeed").associateWith { CalibrationPlate(spec, without = setOf(it)).gcode(s, setup.foreignTemplateVars, "test") }
        for ((i, l) in up.withIndex()) {
            val z = java.math.BigDecimal(l.topZUm).movePointLeft(3).stripTrailingZeros().toPlainString()
            val want = laid(slice, z, null); val have = laid(text, z, "wave shelf ")
            withClue("z $z: the slice lays walls and a fill") { want.map { it.feature }.toSet().size shouldBeGreaterThan 2 }
            // some travels retract and some stay hidden inside the part, so the comparison tells them apart
            want.drop(1).map { it.retracted }.toSet() shouldBe setOf(true, false)
            have shouldBe want
        }
    }

    "a sliced mesh of the spine and shelves lays the layers over its waves as the plate does: the cover first, straight out, and every line there at the same speeds and accelerations (control: the usual speeds are not)" {
        val slice = slicedModel()
        val fast = CalibrationPlate(spec, without = setOf("shelfspeed")).gcode(s, setup.foreignTemplateVars, "test")
        val front = (plate.waveSpineY + 100_000) / 1000.0
        /** The lines well over the waves in [ps] (in front of the spine and short of the edges by a line and a half): feature, speed (mm/s), and acceleration. */
        fun over(ps: List<Laid>): Set<Triple<String, Double, String>> = ps.flatMap { p -> p.pts.zipWithNext().mapIndexedNotNull { k, (a, b) ->
            val x = (a.substringBefore(' ').toDouble() + b.substringBefore(' ').toDouble()) / 2; val y = (a.substringAfter(' ').toDouble() + b.substringAfter(' ').toDouble()) / 2
            if (y < front - 0.7 && shelfBoxes.any { x > (it[0] + 100_000) / 1000.0 && x < (it[2] + 100_000) / 1000.0 && y > (it[1] + 100_000) / 1000.0 + 0.7 }) Triple(p.feature, p.f[k].toDouble() / 60, p.accel[k]) else null } }.toSet()
        for ((z, v) in listOf("5.4" to 4.0, "5.6" to 6.0)) withClue("z $z") {
            val sliced = laid(slice, z, null); val plated = laid(text, z, "wave shelf ")
            over(sliced) shouldBe over(plated)
            over(sliced).map { it.second }.toSet() shouldBe setOf(v)
            over(laid(fast, z, "wave shelf ")) shouldNotBe over(sliced)
        }
        over(laid(slice, "5.4", null)) shouldBe setOf(Triple("Wave overhang, cover", 4.0, "3000"), Triple("Inner wall", 4.0, "3000"), Triple("Outer wall", 4.0, "3000"))
        for (ps in listOf(laid(slice, "5.4", null), laid(text, "5.4", "wave shelf "))) {
            val cover = ps.withIndex().filter { it.value.feature == "Wave overhang, cover" }
            // the cover's own lines, all at one width; a line down a gap they leave is as wide as the gap
            val own = cover.groupBy { it.value.width }.maxBy { it.value.size }.value
            (own.size > 6 * 5) shouldBe true
            own.forEach { (_, p) -> p.pts.size shouldBe 2; p.pts[0].substringBefore(' ') shouldBe p.pts[1].substringBefore(' '); (p.pts[0].substringAfter(' ').toDouble() > p.pts[1].substringAfter(' ').toDouble() + 3) shouldBe true }
            // a line down a gap lies past the cover's lines beside it, over the waves: it runs outward too, its end no nearer the
            // spine (the larger y) than its start; control: the same lines the other way round do not
            val gaps = cover.map { it.value }.filter { it.width != own[0].value.width }
            fun outward(p: List<String>) = p.last().substringAfter(' ').toDouble() <= p.first().substringAfter(' ').toDouble()
            (gaps.size > 0) shouldBe true
            withClue(gaps.map { it.pts }) { gaps.all { outward(it.pts) } shouldBe true; gaps.none { outward(it.pts.reversed()) } shouldBe true }
            // each pair is one island: its cover before its walls, so a pair's first path is a cover's
            for (k in depths.indices) { val a = (plate.shelfX(k, true).first + 100_000 - PlateGeometry.waveSpineEnd) / 1000.0; val b = (plate.shelfX(k, false).second + 100_000 + PlateGeometry.waveSpineEnd) / 1000.0
                val laidThere = cover.filter { (_, p) -> p.pts.first().substringBefore(' ').toDouble() in a..b }.map { it in own }
                withClue("pair ${k + 1}: the lines down a gap after the cover's own") { laidThere shouldBe laidThere.sortedDescending() }
                val mine = ps.filter { p -> p.pts.first().substringBefore(' ').toDouble() in a..b }.map { it.feature }
                withClue("pair ${k + 1}: $mine") { mine.lastIndexOf("Wave overhang, cover") shouldBe mine.count { it == "Wave overhang, cover" } - 1; mine.any { it.endsWith("wall") } shouldBe true } }
        }
    }

    "the layer over the waves is checked for its cover and its slow lines: an ordinary fill, and the features' own speeds, are caught" {
        fun problems(c: String) = CalibrationCheck.check(spec, CalibrationPlate(spec, without = setOf(c)).gcode(s, setup.foreignTemplateVars, "test"))
        problems("shelfcover").let { ps -> withClue(ps) { ps.any { it.contains("not their cover") } shouldBe true } }
        problems("shelfspeed").let { ps -> withClue(ps) { ps.any { it.contains("above wave beads") } shouldBe true } }
    }

    "a layer of the wave gauges alone is slowed for the minimum layer time as a slice's short layers are, then waits, whatever the time, the shelves, and the end g-code; controls: at the frame's speed, below the slowest speed, slower than the time asks, and cut short, are caught" {
        val frame = 100.0; val end = "G1 Z{max_layer_z + 10} F600\nG1 X150 Y150\nG4 P500\nM104 S0"
        // what the time asks lies above the slowest speed, at it, or below it, by the minimum layer time and the shelves
        val seen = HashSet<String>()
        for (least in listOf(20.0, 1.0)) {
            val job = SliceSettings.of(testSetup("plan.mechanism.adhesion.prime.enabled" to false, "plan.faces.under.technique" to "wave_overhang",
                "hardware.filament.test-pla.cooling.speed.min" to "$least mm/s", "hardware.machine.tm.gcode.end" to end), Context(0))
            // every count of shelves alone on the plate; the band's, and the slow filament's, at fewer
            for (n in 1..5) for (minS in listOf(0.0, 0.5, 3.0, 6.0, 60.0)) for (alone in listOf(true, false)) if ((alone && least == 20.0) || (n in setOf(1, 4) && minS in setOf(3.0, 6.0))) withClue("$n shelves, at least $minS s, no slower than $least mm/s, ${if (alone) "alone" else "in band 2, with the post"}") {
                val reaches = LongArray(n) { 4_000L + 2_000L * it }
                // the shelves alone on the plate, as --tests waves makes it (one band, no post, a base), or in the second of three bands
                val bs = if (alone) Waves.aloneTopUm(3 * h, 2_400, 600, h, 3, 3, 5).let { listOf(plymeld.core.calibrate.Band(0, SHELF_C, SHELF_FAN, 3 * h, it, it)) } else bands
                fun specAt(minS: Double) = CalibrationSpec(0, "test", bs, h, w, 1.75, adhesion = PathValues(40.0, 5000.0, 1.0, 0.8), frame = PathValues(frame, 5000.0, 1.0, 0.8),
                    melt = null, flowRatio = 1.0, retractMm = 0.8, originXUm = 100_000, originYUm = 100_000,
                    waves = waves(reaches, controls = BooleanArray(n), band = if (alone) 0 else 1, job = job),
                    minLayerTimeS = minS, travelSpeed = job.travelSpeed, baseLayers = if (alone) 3 else 0, ruler = !alone)
                val sp = specAt(minS)
                fun gcode(vararg c: String, of: CalibrationSpec = sp) = CalibrationPlate(of, without = c.toSet()).gcode(job, setup.foreignTemplateVars, "test")
                val g = gcode()
                CalibrationCheck.check(sp, g).shouldBeEmpty()
                // the speeds (mm/s) of each layer above the shelves (the gauges, and the post beside them)
                fun speeds(g: String): List<Set<Double>> = (sp.waves!!.firstLayer(bs, h) + sp.waves!!.shelfLayers until (sp.topUm / h).toInt()).map { i ->
                    laid(g, java.math.BigDecimal((i + 1) * h).movePointLeft(3).stripTrailingZeros().toPlainString(), "")
                        .also { it.shouldNotBeEmpty() }.flatMap { p -> p.f.map { it.toDouble() / 60 } }.toSet() }
                val vs = speeds(g)
                vs.shouldNotBeEmpty()
                for (v in vs) { v.size shouldBe 1; (v.single() >= least - 0.01 && v.single() <= frame + 0.01) shouldBe true
                    seen += if (v.single() > frame - 0.01) "as fast as the frame" else if (v.single() < least + 0.01) "as slow as allowed" else "between" }
                if (minS == 0.0) vs.forEach { it.single() shouldBe (frame plusOrMinus 0.01) }
                if (minS == 60.0 && least == 20.0) vs.forEach { it.single() shouldBe (least plusOrMinus 0.01) }
                // on every such layer, the last too, which the end g-code's moves and wait must not lengthen
                fun caught(what: String, g: String) = CalibrationCheck.check(sp, g).let { ps -> withClue("$what: $ps") { ps.count { it.contains("the wave gauges alone") } shouldBe vs.size } }
                if (minS > 0) caught("below the slowest", gcode("gaugeslow"))
                if (minS >= 3.0) {
                    speeds(gcode("gaugefast")).forEach { it.single() shouldBe (frame plusOrMinus 0.01) }
                    caught("at the frame's speed, waiting after", gcode("gaugefast"))
                    caught("neither slowed nor waited for", gcode("gaugeshort"))
                    if (least == 1.0) caught("slowed for twice the time", gcode(of = specAt(2 * minS)))
                }
            }
        }
        seen shouldBe setOf("as fast as the frame", "as slow as allowed", "between")
    }

    "the shelves' upper layers cross and stack no starts on them; controls: rings to the middle, and one layer's fill over the same, are caught" {
        // each path's lines on each shelf above the waves: the fill's own direction, and the walls' starts
        val up = slicedUpper()
        fun deg(l: plymeld.core.LayerPlanOut): Double { val f = l.paths.filter { it.feature == Feature.SOLID || it.feature == Feature.TOP || it.feature == Feature.COVER }
            withClue("a solid fill, a cover, or a top surface on z ${l.topZUm}") { f.shouldNotBeEmpty() }
            val sums = HashMap<Long, Double>()
            for (p in f) for (k in 0 until p.xy.size / 2 - 1) { val dx = (p.xy[2 * k + 2] - p.xy[2 * k]).toDouble(); val dy = (p.xy[2 * k + 3] - p.xy[2 * k + 1]).toDouble()
                sums.merge((Math.round(Math.toDegrees(Math.atan2(dy, dx))) + 360) % 180, Math.hypot(dx, dy), Double::plus) }
            return sums.maxBy { it.value }.key.toDouble() }
        // the cover straight out from the spine (90 deg), the top at the job's own direction
        deg(up[0]) shouldBe (90.0 plusOrMinus 1.0)
        Math.abs(deg(up[0]) - deg(up[1])) shouldBe (45.0 plusOrMinus 1.0)
        // where the plate's wall loops start over the shelves (in front of the spine), layer by layer: none; rings start there every time
        fun starts(g: String): Int = up.sumOf { l -> laid(g, java.math.BigDecimal(l.topZUm).movePointLeft(3).stripTrailingZeros().toPlainString(), "wave shelf ")
            .count { it.feature.endsWith("wall") && it.pts.first().substringAfter(' ').toDouble() < (plate.waveSpineY + 100_000) / 1000.0 } }
        starts(text) shouldBe 0
        val rings = CalibrationPlate(spec, without = setOf("shelfrings")).gcode(s, setup.foreignTemplateVars, "test")
        starts(rings) shouldBeGreaterThan 2 * 6 * s.wallLoops
        CalibrationCheck.check(spec, rings).let { ps -> withClue(ps) { ps.any { it.contains("wall loops start on") } shouldBe true; ps.any { it.contains("no fill inside its walls") } shouldBe true } }
        val parallel = CalibrationPlate(spec, without = setOf("shelfparallel")).gcode(s, setup.foreignTemplateVars, "test")
        CalibrationCheck.check(spec, parallel).let { ps -> withClue(ps) { ps.any { it.contains("do not cross") } shouldBe true } }
    }

    "a shelf line at another speed, another filament, or another width than the job's is caught" {
        val lines = text.lines()
        val at = lines.indexOfFirst { it.trim() == "; CELL: wave shelf wave overhang, cover" }
        withClue("the layer above the waves has their cover") { (at > 0) shouldBe true }
        val end = (at until lines.size).first { lines[it].trim() == "; CELL END" }
        fun altered(how: (String) -> String) = lines.mapIndexed { i, l -> if (i in at..end) how(l) else l }.joinToString("\n")
        val lay = Regex("^G1 X\\S+ Y\\S+ E(\\S+)$")
        val feed = (at..end).last { Regex("^G1 F\\S+$").matches(lines[it]) && lay.matches(lines[it + 1]) }
        CalibrationCheck.check(spec, lines.mapIndexed { i, l -> if (i == feed) "G1 F600" else l }.joinToString("\n")).any { it.contains("'wave shelf wave overhang, cover'") && it.contains("mm/s, not") } shouldBe true
        CalibrationCheck.check(spec, altered { l -> lay.matchEntire(l)?.let { l.substringBefore(" E") + " E" + "%.5f".format(java.util.Locale.ROOT, it.groupValues[1].toDouble() * 1.1) } ?: l }).any { it.contains("'wave shelf wave overhang, cover'") && it.contains("filament per mm") } shouldBe true
        CalibrationCheck.check(spec, altered { l -> if (l.contains("WIDTH:")) l.substringBefore("WIDTH:") + "WIDTH: 0.6" else l }).any { it.contains("'wave shelf wave overhang, cover'") && it.contains("the job's") } shouldBe true
    }

    "a whole cover or solid layer of the shelves at another width than the job's is caught, declared so, laid so, or both; a line down a gap of it is not (control)" {
        val lay = Regex("^G1 X\\S+ Y\\S+ E(\\S+)$")
        // shelves of two more layers: solid ones between the cover and the top
        val deep = specOf(waves(depths, layers = 5)); val deepText = CalibrationPlate(deep).gcode(s, setup.foreignTemplateVars, "test")
        CalibrationCheck.check(deep, deepText).shouldBeEmpty()
        /** The plate [text] with every line of [cell] declared [declared] mm wide and laid with the plastic of a [laid] mm line, for its own [own] mm (null: as it is); how many lines that is. */
        fun at(text: String, cell: String, own: Double, declared: Double?, laid: Double?): Pair<String, Int> {
            var on = false; var n = 0
            fun area(w: Double) = (h / 1000.0) * (w - (h / 1000.0) * (1 - Math.PI / 4))
            val out = text.lines().joinToString("\n") { l ->
                if (l.startsWith("; CELL")) on = l.trim() == "; CELL: $cell"
                if (!on) l else if (l.contains("WIDTH:") && declared != null) l.substringBefore("WIDTH:") + "WIDTH: $declared"
                else lay.matchEntire(l)?.let { n++; if (laid == null) l else l.substringBefore(" E") + " E" + "%.5f".format(java.util.Locale.ROOT, it.groupValues[1].toDouble() * area(laid) / area(own)) } ?: l }
            return out to n
        }
        CalibrationCheck.check(spec, text).shouldBeEmpty()
        s.solidWidthUm shouldBe 420L
        for ((of, feature, w) in listOf(Triple(spec to text, "wave overhang, cover", s.solidWidthUm), Triple(spec to text, "top surface", s.topWidthUm), Triple(deep to deepText, "internal solid infill", s.solidWidthUm))) for ((by, how) in listOf(0.08 to "both", 0.08 to "declared", 0.08 to "laid", -0.06 to "both")) {
            val other = w / 1000.0 + by; val declared = if (how == "laid") null else other; val laid = if (how == "declared") null else other
            val (g, n) = at(of.second, "wave shelf $feature", w / 1000.0, declared, laid)
            n shouldBeGreaterThan 20
            withClue("$feature declared $declared, laid $laid") { CalibrationCheck.check(of.first, g).any { "'wave shelf $feature'" in it && "(the job's)" in it || "filament per mm" in it } shouldBe true }
        }
        // the plate does lay lines at other widths there, down gaps of its fills, and they pass (above)
        val widths = laid(text, "5.4", "wave shelf ").filter { it.feature == "Wave overhang, cover" }.map { it.width }.toSet()
        println("the cover's widths: $widths")
        widths.size shouldBeGreaterThan 1
    }

    "a stretch of a path narrower than the job's line needs a gap to lie in, wherever in the path it is; controls: narrow moves across a neighbor between its own lines, and a long narrow step over a neighbor to a line down a gap, are caught" {
        val deep = specOf(waves(depths, layers = 5)); val deepText = CalibrationPlate(deep).gcode(s, setup.foreignTemplateVars, "test")
        val lay = Regex("^G1 X(\\S+) Y(\\S+) E(\\S+)$")
        fun area(w: Double) = (h / 1000.0) * (w - (h / 1000.0) * (1 - Math.PI / 4))
        fun f(v: Double) = "%.3f".format(java.util.Locale.ROOT, v)
        /** The plate [text] with the middle one of the lines over 3 mm long in [cell], [own] mm wide, with a like line beside it to its left, laid by [how] (its start, its end, a point by how far along it and how far to its side toward a neighbor, and a move there of a width). */
        fun bent(text: String, cell: String, own: Double, beside: Double, how: (move: (Double, Double, Double) -> String) -> String): String {
            val lines = text.lines(); var on = false; var x = Double.NaN; var y = Double.NaN; var layer = 0
            class Line(val layer: Int, val at: Int, val x0: Double, val y0: Double, val x1: Double, val y1: Double, val e: Double) { val len = Math.hypot(x1 - x0, y1 - y0) }
            val long = ArrayList<Line>()
            for ((i, l) in lines.withIndex()) {
                if (l.startsWith("; CHANGE_LAYER") || l.startsWith(";LAYER_CHANGE")) layer++
                if (l.startsWith("; CELL")) on = l.trim() == "; CELL: $cell"
                val nx = Regex("^G1 .*X(-?[0-9.]+)").find(l)?.groupValues?.get(1)?.toDouble() ?: x; val ny = Regex("^G1 .*Y(-?[0-9.]+)").find(l)?.groupValues?.get(1)?.toDouble() ?: y
                lay.matchEntire(l)?.let { m -> if (on) Line(layer, i, x, y, nx, ny, m.groupValues[3].toDouble()).let { q -> if (q.len > 3.0) long += q } }
                x = nx; y = ny
            }
            val sided = long.filter { q -> val mx = (q.x0 + q.x1) / 2 - (q.y1 - q.y0) / q.len * beside; val my = (q.y0 + q.y1) / 2 + (q.x1 - q.x0) / q.len * beside
                long.any { o -> o.layer == q.layer && o !== q && Math.abs((mx - o.x0) * (o.y1 - o.y0) - (my - o.y0) * (o.x1 - o.x0)) / o.len < 0.05 && ((mx - o.x0) * (o.x1 - o.x0) + (my - o.y0) * (o.y1 - o.y0)) / o.len in 0.0..o.len } }
            sided.size shouldBeGreaterThan 10
            val q = sided[sided.size / 2]; val ux = (q.x1 - q.x0) / q.len; val uy = (q.y1 - q.y0) / q.len
            var px = q.x0; var py = q.y0
            val made = how { along, aside, w -> val nx = q.x0 + ux * along * q.len - uy * aside; val ny = q.y0 + uy * along * q.len + ux * aside
                val e = q.e / q.len * area(w) / area(own) * Math.hypot(nx - px, ny - py); px = nx; py = ny
                "G1 X${f(nx)} Y${f(ny)} E${"%.5f".format(java.util.Locale.ROOT, e)}" }
            return lines.mapIndexed { i, l -> if (i == q.at) made else l }.joinToString("\n")
        }
        for ((of, feature, w) in listOf(Triple(spec to text, "wave overhang, cover", s.solidWidthUm / 1000.0), Triple(spec to text, "top surface", s.topWidthUm / 1000.0), Triple(deep to deepText, "internal solid infill", s.solidWidthUm / 1000.0))) {
            val next = w - (h / 1000.0) * (1 - Math.PI / 4); val narrow = w - 0.06
            fun said(how: ((Double, Double, Double) -> String) -> String) = CalibrationCheck.check(of.first, bent(of.second, "wave shelf $feature", w, next, how)).filter { "'wave shelf $feature'" in it && "in no gap as wide" in it }
            withClue(feature) {
                // the same line in the same pieces, each its own width: nothing to say
                said { m -> listOf(m(0.3, 0.0, w), m(0.5, 0.0, w), m(0.7, 0.0, w), m(1.0, 0.0, w)).joinToString("\n") }.shouldBeEmpty()
                said { m -> listOf(m(0.3, 0.0, w), m(0.5, next, narrow), m(0.7, 0.0, narrow), m(1.0, 0.0, w)).joinToString("\n") }.size shouldBeGreaterThan 0
                said { m -> listOf(m(0.3, 0.0, w), m(0.8, next, narrow), m(0.9, next, narrow - 0.03)).joinToString("\n") }.size shouldBeGreaterThan 0
            }
        }
    }

    "the shelves' upper layers follow the job's settings, whatever they are, and pass the check; read against another job's, they do not" {
        val base = arrayOf<Pair<String, Any>>("plan.mechanism.adhesion.prime.enabled" to false, "plan.faces.under.technique" to "wave_overhang")
        fun job(vararg v: Pair<String, Any>) = plymeld.core.calibrate.Waves.jobOf(testSetup(*base, *v))
        val jobs = linkedMapOf(
            "scarf seams at corners" to job("plan.seam" to "corners", "plan.technique.scarf_seam.enabled" to true, "plan.technique.scarf_seam.where" to "all", "plan.technique.scarf_seam.length" to "10 mm"),
            "one wall" to job("plan.layer.walls.thickness" to "0.42 mm"),
            "four walls, the outer first, of one width" to job("plan.layer.walls.thickness" to "1.77 mm", "plan.layer.walls.order" to "outer_first", "plan.layer.walls.style" to "fixed_width"),
            "three walls of varying width" to job("plan.layer.walls.thickness" to "1.32 mm", "plan.layer.walls.style" to "variable_width"),
            "walls to the middle" to job("plan.layer.walls.thickness" to "6 mm"),
            "a concentric top" to job("plan.layer.top.pattern" to "concentric-outside-in"),
            "one top and one bottom layer" to job("plan.layer.top.thickness" to "0.2 mm", "plan.layer.bottom.thickness" to "0.2 mm"),
            "an ironed top" to job("plan.faces.flat_top.technique" to "ironing"),
            "fuzzy sides" to job("plan.faces.side.technique" to "fuzzy_skin"),
            "short walls slowed, lines held steady" to job("plan.mechanism.motion.short_walls.length" to "40 mm", "plan.mechanism.motion.short_walls.speed" to "20 mm/s", "plan.mechanism.motion.steady.share" to "90%"),
            "support on, undersides as laid" to job("plan.support.enabled" to true, "plan.faces.under.technique" to "as_laid"),
            "no seam decided" to job("plan.seam" to Unset, "plan.technique.scarf_seam.enabled" to Unset))
        /** The extruding lines and their speeds in the shelves' upper cells of [g]. */
        fun shelfLines(g: String): List<String> { var on = false; return g.lines().filter { l -> if (l.startsWith("; CELL: ")) on = l.startsWith("; CELL: wave shelf "); on && (l.startsWith("G1 F") || l.startsWith("G1 ") && l.contains(" E")) } }
        val plain = shelfLines(text)
        // what does not reach the layers above the waves (support, the undersides' technique), or is what the plain job has (a back seam)
        val alike = setOf("support on, undersides as laid", "no seam decided")
        for ((what, j) in jobs) withClue(what) {
            // with a first layer as thick as the rest, and thicker (every layer above it then shifted up)
            for (first in listOf(h, 280L)) {
                val sp = specOf(waves(depths, job = j), first); val g = CalibrationPlate(sp).gcode(j, setup.foreignTemplateVars, "test")
                CalibrationCheck.check(sp, g).shouldBeEmpty()
                // the setting reaches the shelves: what the plate lays there differs from the plain job's
                if (first == h) { if (what in alike) shelfLines(g) shouldBe plain else shelfLines(g) shouldNotBe plain }
                if (what == "an ironed top") g.contains("; CELL: wave shelf ironing") shouldBe true
                if (what == "scarf seams at corners") shelfLines(g).any { it.contains(" X") && it.contains(" Z") && it.contains(" E") } shouldBe true
            }
        }
        // control: a plate of these settings read against a job whose visible lines are slower
        CalibrationCheck.check(specOf(waves(depths, job = job("plan.mechanism.motion.visible.speed" to "90 mm/s"))), text).any { it.contains("'wave shelf outer wall'") && it.contains("mm/s, not 90") } shouldBe true
    }
})
