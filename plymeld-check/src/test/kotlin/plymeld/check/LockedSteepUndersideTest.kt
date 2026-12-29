package plymeld.check

import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.doubles.plusOrMinus
import io.kotest.matchers.doubles.shouldBeGreaterThan
import io.kotest.matchers.doubles.shouldBeLessThan
import io.kotest.matchers.shouldBe
import plymeld.core.LayerSupport
import plymeld.core.SupportStanding
import plymeld.core.Supports
import plymeld.geom.Booleans
import plymeld.geom.Offset
import plymeld.geom.Polygon

/**
 * A locked support spot (a region's support = "always") over a steep underside (Supports.generate's late roofs): each
 * layer steps out so little that under the top gap its face still lies within the side gap of the model under it. Its
 * support starts lower, where its column is clear of the gap: it is laid under the whole underside, keeps the side gap,
 * and stands. Controls: the same underside with support on and no locked spot gets none (each step is within the
 * filament's overhang step); a ledge narrower than the side gap over a straight wall gets none in a locked spot either
 * (no column is ever clear of the gap), a wider one does. A box of support = "where_needed" ([Supports.Regions.needed])
 * supports its overhang alone, starting lower in the same way.
 */
class LockedSteepUndersideTest : StringSpec({
    fun u(v: Double) = Math.round(v * 1000)
    fun sq(x0: Double, y0: Double, x1: Double, y1: Double) = Polygon(longArrayOf(u(x0), u(y0), u(x1), u(y0), u(x1), u(y1), u(x0), u(y1)))
    fun area(set: List<Polygon>) = if (set.isEmpty()) 0.0 else Booleans.unionPositive(set).sumOf { it.signedAreaMm2() }
    // layers of 0.08 mm; lines 0.4 mm wide, the side gap one line, the top gap 0.2 mm in whole layers (3)
    val h = 80L; val n = 100
    val tops = LongArray(n) { (it + 1) * h }
    val from = 40; val to = 80
    /** A 10 x 10 mm post whose side at x = 10 steps out [step] mm a layer on layers [from] until [to]. */
    fun ramp(step: Double) = List(n) { j -> listOf(sq(0.0, 0.0, 10.0 + step * (j - from + 1).coerceIn(0, to - from), 10.0)) }
    fun ledge(width: Double) = List(n) { j -> listOf(sq(0.0, 0.0, if (j < from) 10.0 else 10.0 + width, 10.0)) }
    val spot = Supports.Box(u(9.0), u(16.0), u(-1.0), u(11.0), tops[from - 1] - 2 * h, tops[to] + h)
    fun params(regions: Supports.Regions?, sideGap: Long = 400) = Supports.Params(overhangStepUm = 140, xyGapUm = sideGap, topGapLayers = 3, interfaceTopLayers = 2, interfaceBottomLayers = 0,
        onPlateOnly = false, lineWidthUm = 400, regions = regions, minWidthUm = 800, grid = Supports.Grid(0.0, 2000 + 400))
    fun gen(model: List<List<Polygon>>, regions: Supports.Regions?, sideGap: Long = 400) = Supports.generate(model, LongArray(n) { h }, params(regions, sideGap), tops)
    val locked = Supports.Regions(emptyList(), listOf(spot))
    fun total(g: List<LayerSupport>) = g.sumOf { area(SupportStanding.laid(it, 400)) }

    "a steep underside in a locked spot is supported under its whole width, clear of the model by the side gap, and the support stands; control: with no locked spot it gets none" {
        for (step in listOf(0.03, 0.065, 0.1)) {
            val model = ramp(step)
            total(gen(model, null)) shouldBe 0.0
            val g = gen(model, locked)
            val laid = g.map { SupportStanding.laid(it, 400) }
            // on the bed, everything past the side gap of the post, out to the underside's edge
            val edge = 10.0 + step * (to - from)
            laid[0].maxOf { it.bounds()[2] }.toDouble() shouldBe (u(edge).toDouble() plusOrMinus 20.0)
            laid[0].minOf { it.bounds()[0] }.toDouble() shouldBe (u(10.4).toDouble() plusOrMinus 20.0)
            // up beside the underside itself, not only a stump under its lowest face
            val top = laid.indexOfLast { it.isNotEmpty() }
            (top > from) shouldBe true
            // never within the side gap of the model on its layer
            for (j in laid.indices) if (laid[j].isNotEmpty()) area(Booleans.intersection(laid[j], Offset.offset(model[j], 390))) shouldBeLessThan 0.01
            val reading = SupportStanding.read(g, model, tops, SupportStanding.Params(stepUm = 140, sideGapUm = 400, lineWidthUm = 400, spacingUm = 2000))
            g.sumOf { area(it.interfaceTop) } shouldBeGreaterThan 1.0
            SupportStanding.interfaceUnheldShare(g, reading) shouldBeLessThan 0.02
        }
    }

    "a ledge within the side gap of a straight wall gets no support in a locked spot; control: a wider one does" {
        total(gen(ledge(0.3), locked)) shouldBe 0.0
        total(gen(ledge(2.0), locked)) shouldBeGreaterThan 10.0
    }

    "a box of support = where_needed supports the overhang alone, from lower where that is what clears the side gap; controls: a step within the limit gets none, and a chosen box none either where the gap takes the roof" {
        val needed = Supports.Regions(emptyList(), emptyList(), emptyList(), listOf(spot)); val chosen = Supports.Regions(listOf(spot), emptyList())
        // each layer within the overhang step (0.14 mm): the face holds itself up
        total(gen(ramp(0.1), needed)) shouldBe 0.0
        Supports.anyNeeded(ramp(0.1), params(needed), tops, spot) shouldBe false
        // past it, with a side gap of 1 mm (TEST VALUE): under the top gap the roof lies within the gap on both its layers
        val model = ramp(0.16)
        Supports.anyNeeded(model, params(needed, 1000), tops, spot) shouldBe true
        total(gen(model, chosen, 1000)) shouldBe 0.0
        val g = gen(model, needed, 1000)
        total(g) shouldBeGreaterThan 10.0
        for (j in g.indices) { val l = SupportStanding.laid(g[j], 400); if (l.isNotEmpty()) area(Booleans.intersection(l, Offset.offset(model[j], 990))) shouldBeLessThan 0.01 }
        // where the roof clears the gap right under the top gap, the two are one
        total(gen(ledge(4.0), needed)) shouldBe (total(gen(ledge(4.0), chosen)) plusOrMinus 1e-6)
        // a blocked box over it (a region wave overhangs lay) gives way to it
        total(gen(ledge(4.0), Supports.Regions(emptyList(), emptyList(), listOf(spot), listOf(spot)))) shouldBeGreaterThan 10.0
        total(gen(ledge(4.0), Supports.Regions(listOf(spot), emptyList(), listOf(spot)))) shouldBe 0.0
    }

    "a locked spot's level underside is supported as one chosen by its need: nothing starts lower there" {
        val inLocked = gen(ledge(4.0), locked); val inChosen = gen(ledge(4.0), Supports.Regions(listOf(spot), emptyList()))
        fun apart(a: List<Polygon>, b: List<Polygon>) = area(Booleans.difference(a, b)) + area(Booleans.difference(b, a))
        for (j in inLocked.indices) {
            apart(inLocked[j].interfaceTop, inChosen[j].interfaceTop) shouldBe 0.0
            apart(inLocked[j].walls, inChosen[j].walls) shouldBe 0.0
            apart(inLocked[j].base, inChosen[j].base) shouldBe 0.0
        }
        total(inChosen) shouldBeGreaterThan 10.0
    }
})
