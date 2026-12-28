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
 * grown at another spacing is not.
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
              controls: BooleanArray = BooleanArray(depths.size) { true }, band: Int = 1) =
        Waves(depths, band, 3, 5, params, s.waveLineAreaMm2, s.waveSpeed, s.nozzleDiameterUm, 30.0, s.flowRatio * s.bridgeFlow, 60.0, 5000.0, tempC, fanPct, controls)
    fun specOf(wv: Waves) = CalibrationSpec(0, "test", bands, h, w, 1.75,
        adhesion = PathValues(40.0, 5000.0, 1.0, 0.8), frame = PathValues(100.0, 5000.0, 1.0, 0.8),
        melt = null, flowRatio = 1.0, retractMm = 0.8, originXUm = 100_000, originYUm = 100_000, waves = wv)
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
        val shelfCells = ms.filter { it.zUm in own && (it.cell.startsWith("waves ") || it.cell.startsWith("as laid ") || it.cell == "wave shelf" || it.cell == "wave spine" || it.cell == "wave gauge") }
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
            waves = Waves(depths, 0, 3, 6, WaveFronts.overhangParams(s), s.waveLineAreaMm2, s.waveSpeed, s.nozzleDiameterUm, 30.0, 1.0, 60.0, 5000.0, SHELF_C, SHELF_FAN)) }
        r.isFailure shouldBe true
        // control: at 5-layer steps the same band has two, and is taken
        runCatching { CalibrationSpec(0, "test", bands, h, w, 1.75, adhesion = PathValues(40.0, 5000.0, 1.0, 0.8), frame = PathValues(100.0, 5000.0, 1.0, 0.8),
            melt = null, flowRatio = 1.0, retractMm = 0.8, originXUm = 0, originYUm = 0,
            waves = Waves(depths, 0, 3, 5, WaveFronts.overhangParams(s), s.waveLineAreaMm2, s.waveSpeed, s.nozzleDiameterUm, 30.0, 1.0, 60.0, 5000.0, SHELF_C, SHELF_FAN)) }.isSuccess shouldBe true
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
        val other = CalibrationPlate(specOf(waves(depths, WaveFronts.Params(p.spacingUm + 50, p.overlapUm, p.minNeckUm, p.minAreaMm2, beadUm = p.beadUm))))
        other.waveBeads().flatten().map(::key).sortedBy { it.toString() } shouldNotBe sliced.map(::key).sortedBy { it.toString() }
    }
})
