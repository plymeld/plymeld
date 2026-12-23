package plymeld.check

import io.kotest.assertions.withClue
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.collections.shouldNotBeEmpty
import io.kotest.matchers.ints.shouldBeGreaterThan
import io.kotest.matchers.shouldBe
import io.kotest.matchers.shouldNotBe
import plymeld.core.Feature
import plymeld.core.Planner
import plymeld.core.WaveFronts
import plymeld.core.calibrate.CalibrationCheck
import plymeld.core.calibrate.CalibrationPlate
import plymeld.core.calibrate.CalibrationSpec
import plymeld.core.calibrate.PathValues
import plymeld.core.calibrate.Waves
import plymeld.geom.Polygon
import plymeld.geom.Booleans
import plymeld.model.Context
import plymeld.model.SliceSettings

/**
 * The filament plate's wave shelves (Waves): the plate as generated passes its read-back check, which catches the waved
 * shelves laid as laid, the gauges left uncut, and the plate read against shelves of other depths (a reference independent of
 * the plate: the check's own figures); and the waved shelves' beads are the ones a slice lays for the same spine and shelves
 * (the planner's wave overhang, through the one generator), with the control that a plate grown at another spacing is not.
 */
class WaveShelvesTest : StringSpec({
    // wave overhangs on (the test plan lays undersides as laid), support off (the planner grows waves whatever their reach)
    val setup = testSetup("plan.mechanism.adhesion.prime.enabled" to false, "plan.faces.under.technique" to "wave_overhang")
    val s = SliceSettings.of(setup, Context(0))
    val h = 200L; val w = 440L
    val bands = CalibrationSpec.bands(195, 205, 5, 50.0 to 100.0, h, 2_400, 600)
    fun waves(depths: LongArray, params: WaveFronts.Params = WaveFronts.overhangParams(s)) =
        Waves(depths, 1, 3, 5, params, s.waveLineAreaMm2, s.waveSpeed, s.nozzleDiameterUm, 30.0, s.flowRatio * s.bridgeFlow, 60.0, 5000.0)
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

    "control: the plate read against shelves of other depths is caught" {
        CalibrationCheck.check(specOf(waves(longArrayOf(4_000, 8_000, 13_000))), text).any { it.contains("in front of the spine") } shouldBe true
    }

    "too few gauge steps under the shelves is refused" {
        // band 1's top three layers: 13 layers up less 3, two steps of 5 layers; at 6-layer steps, one
        val r = runCatching { CalibrationSpec(0, "test", bands, h, w, 1.75, adhesion = PathValues(40.0, 5000.0, 1.0, 0.8), frame = PathValues(100.0, 5000.0, 1.0, 0.8),
            melt = null, flowRatio = 1.0, retractMm = 0.8, originXUm = 0, originYUm = 0,
            waves = Waves(depths, 0, 3, 6, WaveFronts.overhangParams(s), s.waveLineAreaMm2, s.waveSpeed, s.nozzleDiameterUm, 30.0, 1.0, 60.0, 5000.0)) }
        r.isFailure shouldBe true
        // control: at 5-layer steps the same band has two, and is taken
        runCatching { CalibrationSpec(0, "test", bands, h, w, 1.75, adhesion = PathValues(40.0, 5000.0, 1.0, 0.8), frame = PathValues(100.0, 5000.0, 1.0, 0.8),
            melt = null, flowRatio = 1.0, retractMm = 0.8, originXUm = 0, originYUm = 0,
            waves = Waves(depths, 0, 3, 5, WaveFronts.overhangParams(s), s.waveLineAreaMm2, s.waveSpeed, s.nozzleDiameterUm, 30.0, 1.0, 60.0, 5000.0)) }.isSuccess shouldBe true
    }

    "the waved shelves' beads are the ones a slice of the same spine and shelves lays (control: another spacing's are not)" {
        val (shelves, spine) = plate.waveInputs()
        fun placed(b: LongArray) = Polygon(longArrayOf(b[0] + 100_000, b[1] + 100_000, b[2] + 100_000, b[1] + 100_000, b[2] + 100_000, b[3] + 100_000, b[0] + 100_000, b[3] + 100_000))
        val wv = spec.waves!!
        val first = wv.firstLayer(bands, h)
        val n = first + wv.shelfLayers
        val tops = LongArray(n) { (it + 1) * h }
        // the spine from the bed; on the shelves' layers the spine and the waved shelves as one outline
        val withShelves = Booleans.unionPositive(listOf(placed(spine)) + shelves.map(::placed))
        val model = List(n) { j -> if (j < first) listOf(placed(spine)) else withShelves }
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
