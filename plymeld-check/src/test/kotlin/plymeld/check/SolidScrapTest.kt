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
 * Internal solid is never laid as scraps: no path of it (a hatch's chain, a narrow piece's loop) shorter than two of its
 * line widths, and no strip narrower than a line's spacing crossed by the hatch. Such a strip is the shell's band beside
 * a steep face (Regions: the ellipsoid rule), a fraction of a line wide; hatched, it was a zigzag of line ends a fraction
 * of a millimeter each, and its pieces each a restart of their own. A hole such a scrap would have filled is filled by the
 * line beside it, swelling over it (FillGaps): each swell is needed (with the line straight there, a circle wider than the
 * narrowest place a line is laid in lies bare, by the tests' own geometry, [Bare]) and does it. Controls: the strip is there in the regions, a band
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
    fun segs(p: ToolPath): List<WallCoverage.Seg> { val m = p.xy.size / 2
        return (0 until (if (p.closed) m else m - 1)).map { k -> val j = (k + 1) % m; val w = p.widths.let { ws -> if (ws == null) p.widthUm.toDouble() else (ws[k] + ws[j]) / 2.0 }
            WallCoverage.Seg(p.xy[2 * k] / 1000.0, p.xy[2 * k + 1] / 1000.0, p.xy[2 * j] / 1000.0, p.xy[2 * j + 1] / 1000.0, w / 1000.0, "", 0, 0, 0.0, 0) } }
    /** Every place a hidden line (internal solid, the bridge under it, an inner wall) swells in [model], wider than most of its path: the widest circle left bare round it (mm) with the line straight there, and as planned. */
    fun swells(model: List<List<Polygon>>): List<Pair<Double, Double>> = Planner.plan(s, model, tops).flatMap { l -> l.paths.filter { it.feature in setOf(Feature.SOLID, Feature.INTERNAL_BRIDGE, Feature.INNER_WALL) && it.widths != null }.flatMap { p -> val own = p.widths!!.toList().groupingBy { it }.eachCount().maxBy { it.value }.key
        val ws = p.widths!!; val m = p.xy.size / 2
        // a swell's middle (no point next to it wider), and the line straight there: without the points the swell moves over
        (0 until m).filter { ws[it] > own + s.resolutionUm && ws[(it + 1) % m] < ws[it] && ws[(it + m - 1) % m] <= ws[it] }.map { k ->
            var a = k; var b = k; while (a > 0 && ws[a - 1] > own) a--; while (b < m - 1 && ws[b + 1] > own) b++
            val left = (0 until m).filter { it !in a..b }
            val straight = ToolPath(p.feature, LongArray(2 * left.size) { p.xy[2 * left[it / 2] + it % 2] }, p.closed, p.widthUm, p.heightUm, widths = LongArray(left.size) { minOf(ws[left[it]], own) })
            val x = p.xy[2 * k] / 1000.0; val y = p.xy[2 * k + 1] / 1000.0; val at = doubleArrayOf(x - 0.4, y - 0.4, x + 0.4, y + 0.4)
            val rest = l.paths.filter { it !== p }.flatMap(::segs)
            Bare.widest(rest + segs(straight), model[l.index], at).widthMm to Bare.widest(rest + segs(p), model[l.index], at).widthMm } } }
    /** Where the walls lay a line in ground this wide (mm). */
    val floor = (s.minFeatureUm + 2 * s.resolutionUm) / 1000.0
    /** The check's grid (HoleCheck.CELL_MM): its limit is a cell a side past the floor. */
    val CELL_MM = 0.025
    fun solid(model: List<List<Polygon>>) = Planner.plan(s, model, tops).flatMap { l -> l.paths.filter { it.feature == Feature.SOLID } }

    "a steep face's shell band narrower than a line's spacing is left out, not hatched across; no internal solid path is shorter than two line widths" {
        val spacing = Walls.spacing(s.solidWidthUm, 200)
        // control: at 0.2 mm a layer the band is there, internal solid narrower than a line's spacing everywhere
        val model = leaning(200)
        val inners = Planner.walls(s, model, tops).walls.map { it.inner }
        val band = Regions.classify(model, inners, s.topLayers, s.bottomLayers)[15].internalSolid
        band.sumOf { it.signedAreaMm2() } shouldBeGreaterThan 2.0
        Offset.offset(band, -spacing / 2).isEmpty() shouldBe true
        Planner.plan(s, model, tops)[15].paths.count { it.feature == Feature.SOLID } shouldBe 0
        for (slope in listOf(160L, 180L, 200L, 220L, 240L, 260L, 280L))
            solid(leaning(slope)).filter { lengthUm(it) < 2 * it.widthUm }.size shouldBe 0
        for (slope in listOf(260L, 280L)) swells(leaning(slope)).let { found ->
            println("a face leaning $slope um a layer: ${found.size} swells, bare without them at least ${found.minOf { it.first }} mm wide, with them at most ${found.maxOf { it.second }}")
            // (to one step of the reading)
            found.all { (without, with) -> without >= floor - 2 * Bare.STEP_MM && with <= floor + 2 * CELL_MM } shouldBe true
        }
        // a swelled line is declared as wide as its widest move is laid (the mean of its ends' widths): the check reads all its
        // moves against that. Control: some peak wider than any move
        val swelled = Planner.plan(s, leaning(280), tops).flatMap { it.paths }.filter { it.feature in setOf(Feature.SOLID, Feature.INTERNAL_BRIDGE) && it.widths != null }
        fun widestMove(p: ToolPath) = p.widths!!.let { ws -> (0 until if (p.closed) ws.size else ws.size - 1).maxOf { (ws[it] + ws[(it + 1) % ws.size]) / 2 } }
        swelled.filter { it.widthUm != widestMove(it) }.size shouldBe 0
        swelled.count { it.widths!!.max() > it.widthUm + s.resolutionUm } shouldBeGreaterThan 0
        // control: a band wider than a line's spacing keeps its loops along the faces
        solid(leaning(260)).count { it.closed } shouldBeGreaterThan 0
    }

    "a tapering prism's internal solid has no path shorter than two line widths: a hatch's stub at a corner, a corner piece's loop" {
        // prisms narrowing as they rise, their shell bands meeting at the corners: each of these laid a solid path 0.09 to
        // 0.75 mm long (a stub at a corner or a loop round a corner's speck)
        fun ngon(k: Int, r: Double) = Polygon(LongArray(2 * k) { i -> val a = 2 * Math.PI * (i / 2) / k + 0.1; Math.round(10_000.0 + r * if (i % 2 == 0) Math.cos(a) else Math.sin(a)) })
        val cases = listOf(5 to 140L, 5 to 240L, 5 to 300L, 5 to 320L, 6 to 120L)
        for ((k, slope) in cases) {
            val paths = solid(List(n) { j -> listOf(ngon(k, 9_000.0 - slope * j)) })
            // control: the prism has internal solid laid
            paths.size shouldBeGreaterThan 0
            paths.filter { lengthUm(it) < 2 * it.widthUm }.size shouldBe 0
        }
    }
})
