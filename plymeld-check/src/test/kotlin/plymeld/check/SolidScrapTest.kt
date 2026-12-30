package plymeld.check

import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.doubles.shouldBeGreaterThan
import io.kotest.matchers.ints.shouldBeGreaterThan
import io.kotest.matchers.shouldBe
import plymeld.core.Feature
import plymeld.core.Planner
import plymeld.core.Regions
import plymeld.core.ToolPath
import plymeld.core.Walls
import plymeld.geom.Offset
import plymeld.geom.Polygon
import plymeld.model.SliceSettings

/**
 * Internal solid is not laid as scraps: no path of it (a hatch's chain, a narrow piece's loop) shorter than two of its
 * line widths, but a dab where leaving it out leaves a hole (a circle wider than the narrowest place a line is laid in,
 * read by the tests' own geometry, [Bare]: FillGaps), and no strip narrower than a line's spacing crossed by the hatch. Such a strip is the shell's band beside
 * a steep face (Regions: the ellipsoid rule), a fraction of a line wide; hatched, it was a zigzag of line ends a fraction
 * of a millimeter each, and its pieces each a restart of their own. Controls: the strip is there in the regions, a band
 * wider than a line's spacing keeps its loops, and each prism has internal solid laid; without the rules each case below
 * lays a short path.
 */
class SolidScrapTest : StringSpec({
    val s = SliceSettings.of(testSetup())
    val n = 40
    val tops = LongArray(n) { 200L * (it + 1) }
    /** A 20 mm block whose +x and +y sides lean in by [slopeUm] a layer. */
    fun leaning(slopeUm: Long) = List(n) { j -> val e = 20_000 - slopeUm * j; listOf(Polygon(longArrayOf(0, 0, e, 0, e, e, 0, e))) }
    fun lengthUm(p: ToolPath): Double {
        val m = p.xy.size / 2
        var l = (1 until m).sumOf { Math.hypot((p.xy[2 * it] - p.xy[2 * it - 2]).toDouble(), (p.xy[2 * it + 1] - p.xy[2 * it - 1]).toDouble()) }
        if (p.closed) l += Math.hypot((p.xy[0] - p.xy[2 * m - 2]).toDouble(), (p.xy[1] - p.xy[2 * m - 1]).toDouble())
        return l
    }
    fun solid(model: List<List<Polygon>>) = Planner.plan(s, model, tops).flatMap { l -> l.paths.filter { it.feature == Feature.SOLID } }
    fun segs(p: ToolPath): List<WallCoverage.Seg> { val m = p.xy.size / 2
        return (0 until (if (p.closed) m else m - 1)).map { k -> val j = (k + 1) % m; val w = p.widths.let { ws -> if (ws == null) p.widthUm.toDouble() else (ws[k] + ws[j]) / 2.0 }
            WallCoverage.Seg(p.xy[2 * k] / 1000.0, p.xy[2 * k + 1] / 1000.0, p.xy[2 * j] / 1000.0, p.xy[2 * j + 1] / 1000.0, w / 1000.0, "", 0, 0, 0.0, 0) } }
    /** The internal solid paths shorter than two line widths, and those of them whose ground, left bare, would hold no circle wider than the narrowest place a line is laid in. */
    fun scraps(model: List<List<Polygon>>): Pair<Int, Int> {
        var short = 0; var needless = 0
        for (l in Planner.plan(s, model, tops)) for (p in l.paths) if (p.feature == Feature.SOLID && lengthUm(p) < 2 * p.widthUm) {
            short++
            val b = segs(p); val at = doubleArrayOf(b.minOf { minOf(it.x0, it.x1) } - 0.2, b.minOf { minOf(it.y0, it.y1) } - 0.2, b.maxOf { maxOf(it.x0, it.x1) } + 0.2, b.maxOf { maxOf(it.y0, it.y1) } + 0.2)
            // (to one step of the reading)
            if (Bare.widest(l.paths.filter { it !== p }.flatMap { segs(it) }, model[l.index], at).widthMm < (s.minFeatureUm + 2 * s.resolutionUm) / 1000.0 - 2 * Bare.STEP_MM) needless++
        }
        return short to needless
    }

    "a steep face's shell band narrower than a line's spacing is left out, not hatched across; no internal solid path is shorter than two line widths but where a hole would be left" {
        val spacing = Walls.spacing(s.solidWidthUm, 200)
        // control: at 0.2 mm a layer the band is there, internal solid narrower than a line's spacing everywhere
        val model = leaning(200)
        val inners = Planner.walls(s, model, tops).walls.map { it.inner }
        val band = Regions.classify(model, inners, s.topLayers, s.bottomLayers)[15].internalSolid
        band.sumOf { it.signedAreaMm2() } shouldBeGreaterThan 2.0
        Offset.offset(band, -spacing / 2).isEmpty() shouldBe true
        Planner.plan(s, model, tops)[15].paths.count { it.feature == Feature.SOLID } shouldBe 0
        for (slope in listOf(160L, 180L, 200L, 220L, 240L, 260L, 280L))
            scraps(leaning(slope)).let { (short, needless) -> println("a face leaning $slope um a layer: $short short internal solid paths, $needless not needed"); needless shouldBe 0 }
        // control: a band wider than a line's spacing keeps its loops along the faces
        solid(leaning(260)).count { it.closed } shouldBeGreaterThan 0
    }

    "a tapering prism's internal solid has no path shorter than two line widths but where a hole would be left: no hatch's stub at a corner, no corner piece's loop" {
        // prisms narrowing as they rise, their shell bands meeting at the corners: each of these laid a solid path 0.09 to
        // 0.75 mm long (a stub at a corner or a loop round a corner's speck)
        fun ngon(k: Int, r: Double) = Polygon(LongArray(2 * k) { i -> val a = 2 * Math.PI * (i / 2) / k + 0.1; Math.round(10_000.0 + r * if (i % 2 == 0) Math.cos(a) else Math.sin(a)) })
        val cases = listOf(5 to 140L, 5 to 240L, 5 to 300L, 5 to 320L, 6 to 120L)
        for ((k, slope) in cases) {
            val paths = solid(List(n) { j -> listOf(ngon(k, 9_000.0 - slope * j)) })
            // control: the prism has internal solid laid
            paths.size shouldBeGreaterThan 0
            scraps(List(n) { j -> listOf(ngon(k, 9_000.0 - slope * j)) }).let { (short, needless) -> println("$k sides narrowing $slope um a layer: $short short internal solid paths, $needless not needed"); needless shouldBe 0 }
        }
    }
})
